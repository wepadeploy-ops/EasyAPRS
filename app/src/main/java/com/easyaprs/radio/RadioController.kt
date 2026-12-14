package com.easyaprs.radio

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.easyaprs.aprs.AprsEncoder
import com.easyaprs.aprs.AprsMessage
import com.easyaprs.aprs.AprsPacket
import com.easyaprs.aprs.AprsParser
import com.easyaprs.aprs.Geo
import com.easyaprs.aprs.Position
import com.easyaprs.aprs.SmartBeaconing
import com.easyaprs.audio.AudioIo
import com.easyaprs.ax25.Ax25Address
import com.easyaprs.ax25.Ax25Frame
import com.easyaprs.data.AppSettings
import com.easyaprs.data.AprsRepository
import com.easyaprs.data.BeaconMode
import com.easyaprs.data.Bulletin
import com.easyaprs.data.ChatMessage
import com.easyaprs.data.ContactStore
import com.easyaprs.data.Direction
import com.easyaprs.data.MsgStatus
import com.easyaprs.data.PttMode
import com.easyaprs.data.RadioLink
import com.easyaprs.kiss.BleKiss
import com.easyaprs.kiss.KissConnections
import com.easyaprs.kiss.KissTnc
import com.easyaprs.data.SettingsStore
import com.easyaprs.modem.AfskDemodulator
import com.easyaprs.modem.AfskModulator
import com.easyaprs.service.Notifier
import com.easyaprs.service.RadioService
import com.easyaprs.usb.Cm108Ptt
import com.easyaprs.usb.UsbSerialTnc
import com.easyaprs.CrashReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

data class RadioState(
    val running: Boolean = false,
    val audioInput: String? = null,
    val usbDevice: String? = null,
    val pttReady: Boolean = false,
    /** For a KISS TNC link: its name and connection state (null for the sound card). */
    val kissStatus: String? = null,
    val kissConnected: Boolean = false,
    /** Received from the TNC since it connected; tells a silent TNC from data that can't be read. */
    val kissRxBytes: Long = 0,
    val kissRxFrames: Long = 0,
    val rxLevel: Float = 0f,
    val dcd: Boolean = false,
    val transmitting: Boolean = false,
    val message: String? = null,
    val myPosition: Position? = null,
    val mySpeedKmh: Double? = null,
    val myCourse: Double? = null,
    val lastBeaconMs: Long = 0L,
)

/**
 * The radio session: USB PTT, audio receive and demodulation, the transmit queue with CSMA and a PTT
 * watchdog, position beacons and APRS message delivery with retries and acks.
 */
class RadioController(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val repo: AprsRepository,
    private val contacts: ContactStore,
    private val notifier: Notifier,
) {
    companion object {
        const val SAMPLE_RATE = 48000
        /** Experimental APZxxx destination identifying this software. */
        const val TOCALL = "APZEAP"
        const val ACTION_USB_PERMISSION = "com.easyaprs.USB_PERMISSION"
        private const val TAG = "EasyAPRS"
        private const val MAX_TX_MS = 10_000L
        private const val SLOT_MS = 100L
        private const val PERSIST = 63
        private const val MAX_TEST_TONE_MS = 5000
    }

    /** Last line of defence: an exception escaping a background coroutine is reported instead of crashing the app. */
    private val errorHandler = CoroutineExceptionHandler { _, e -> reportError("background task", e) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + errorHandler)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(RadioState())
    val state: StateFlow<RadioState> = _state.asStateFlow()

    private val settings: AppSettings get() = settingsStore.settings.value
    private val usbManager = context.getSystemService(UsbManager::class.java)
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val audio = AudioIo(context)
    private val modulator = AfskModulator(SAMPLE_RATE)

    @Volatile private var running = false
    @Volatile private var transmitting = false
    @Volatile private var channelBusy = false
    @Volatile private var ptt: Cm108Ptt? = null

    @Volatile private var rxGeneration = 0
    private var rxThread: Thread? = null
    @Volatile private var rxInputId = -1

    private var txQueue = Channel<TxJob>(Channel.UNLIMITED)
    private val jobs = mutableListOf<Job>()

    @Volatile private var lastLocation: Location? = null
    @Volatile private var lastBeaconMs = 0L
    @Volatile private var lastBeaconHeading: Double? = null
    private val lastAckSent = ConcurrentHashMap<String, Long>()
    private val messageNextDue = ConcurrentHashMap<Long, Long>()

    private sealed interface TxJob {
        class Packet(val frame: Ax25Frame) : TxJob
        class TestTone(val ms: Int) : TxJob
    }

    // ---- lifecycle ------------------------------------------------------------------------------

    fun start() {
        if (running) return
        running = true
        _state.update { it.copy(running = true, message = null) }
        startLink()
        startLocation()
        val queue = Channel<TxJob>(Channel.UNLIMITED)
        txQueue = queue
        jobs += scope.launch(Dispatchers.IO) { txLoop(queue) }
        jobs += scope.launch { beaconLoop() }
        jobs += scope.launch { messageLoop() }
    }

    fun stop() {
        if (!running) return
        running = false
        txQueue.close()
        jobs.forEach { it.cancel() }
        jobs.clear()
        stopLink()
        stopLocation()
        lastBeaconMs = 0L
        _state.update {
            RadioState(myPosition = it.myPosition, mySpeedKmh = it.mySpeedKmh, myCourse = it.myCourse)
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    // ---- radio link: sound card or KISS TNC -----------------------------------------------------

    /** The link the running session uses; a settings change takes effect when the radio restarts. */
    @Volatile private var activeLink = RadioLink.SOUND_CARD
    @Volatile private var kiss: KissTnc? = null

    /** Device name of the USB serial TNC in use, to recognise it when it is unplugged. */
    @Volatile private var kissUsbDevice: String? = null

    /** The USB device whose permission was already asked for, so reconnecting doesn't ask again and again. */
    @Volatile private var kissUsbAsked: String? = null

    private val usesSoundCard: Boolean get() = activeLink == RadioLink.SOUND_CARD

    private fun startLink() {
        val s = settings
        activeLink = s.radioLink
        if (usesSoundCard) {
            registerUsbReceiver()
            audio.audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            connectUsb()
            startRx()
            return
        }
        val (name, connector) = when (s.radioLink) {
            RadioLink.KISS_TCP -> {
                if (s.kissHost.isBlank()) {
                    notify("Enter the KISS TNC's address in Settings")
                    return
                }
                "KISS TCP ${s.kissHost}:${s.kissPort}" to { KissConnections.tcp(s.kissHost, s.kissPort) }
            }
            RadioLink.KISS_USB -> {
                kissUsbDevice = null
                kissUsbAsked = null
                registerUsbReceiver()
                "USB TNC" to {
                    UsbSerialTnc.connect(
                        usbManager,
                        s.kissUsbId,
                        s.kissUsbBaud,
                        onPermissionNeeded = { dev ->
                            if (kissUsbAsked != dev.deviceName) {
                                kissUsbAsked = dev.deviceName
                                requestUsbPermission(dev)
                            }
                        },
                        onOpened = { dev -> kissUsbDevice = dev.deviceName },
                    )
                }
            }
            else -> {
                if (s.kissBtAddress.isBlank()) {
                    notify("Choose the Bluetooth TNC in Settings")
                    return
                }
                if (Build.VERSION.SDK_INT >= 31 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                ) {
                    notify("Allow Nearby devices (Bluetooth) in Settings to use the TNC")
                    return
                }
                val tncName = s.kissBtName.ifBlank { s.kissBtAddress }
                if (s.kissBtLe) {
                    "Bluetooth LE TNC $tncName" to { BleKiss.connect(context, s.kissBtAddress) }
                } else {
                    "Bluetooth TNC $tncName" to { KissConnections.bluetooth(context, s.kissBtAddress) }
                }
            }
        }
        val tnc = KissTnc(
            name = name,
            connector = connector,
            onFrame = { frame ->
                flashReceive()
                handleFrame(frame)
            },
            onStatus = { connected, text -> _state.update { it.copy(kissStatus = text, kissConnected = connected) } },
            onReceived = { bytes, frames -> _state.update { it.copy(kissRxBytes = bytes, kissRxFrames = frames) } },
        )
        kiss = tnc
        tnc.start()
    }

    private fun stopLink() {
        if (usesSoundCard) {
            stopRx()
            unregisterUsbReceiver()
            audio.audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
            disconnectPtt(null)
        } else {
            if (activeLink == RadioLink.KISS_USB) unregisterUsbReceiver()
            kiss?.stop()
            kiss = null
            _state.update { it.copy(kissStatus = null, kissConnected = false) }
        }
    }

    /** With a TNC there is no audio level to show: light RX briefly for each frame instead. */
    private fun flashReceive() {
        _state.update { it.copy(dcd = true) }
        mainHandler.removeCallbacks(clearReceive)
        mainHandler.postDelayed(clearReceive, 400)
    }

    private val clearReceive = Runnable { _state.update { it.copy(dcd = false) } }

    /** Whether something can be sent right now: PTT for the sound card, a connected TNC otherwise. */
    private fun canSend(s: AppSettings) = if (usesSoundCard) pttAvailable(s) else kiss?.connected == true

    /** Releases PTT immediately, whatever state the radio is in. Used by the crash handler. */
    fun emergencyPttOff() {
        ptt?.setPtt(false, settings.gpioPin)
    }

    private fun reportError(where: String, e: Throwable) {
        CrashReporter.recordNonFatal(where, e)
        try {
            ptt?.setPtt(false, settings.gpioPin)
        } catch (t: Throwable) {
            Log.w(TAG, "Could not release PTT", t)
        }
        notify("Error in $where: ${e.javaClass.simpleName}${e.message?.let { " ($it)" } ?: ""}")
    }

    private fun notify(message: String) {
        Log.i(TAG, message)
        _state.update { it.copy(message = message) }
    }

    // ---- USB / PTT ------------------------------------------------------------------------------

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            try {
                handleUsbBroadcast(intent)
            } catch (e: Exception) {
                reportError("USB", e)
            }
        }
    }

    private fun handleUsbBroadcast(intent: Intent) {
        when (intent.action) {
            ACTION_USB_PERMISSION -> {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    connectUsb()
                } else {
                    notify(
                        if (usesSoundCard) {
                            "USB permission denied: PTT is not available"
                        } else {
                            "USB permission denied. To be asked again, unplug the TNC and plug it back in."
                        },
                    )
                }
            }
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> mainHandler.postDelayed({ if (running) connectUsb() }, 500)
            UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                val dev = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                if (dev != null && activeLink == RadioLink.KISS_USB && dev.deviceName == kissUsbDevice) {
                    // The reader notices the broken link and waits for the device to come back.
                    kissUsbDevice = null
                    notify("USB TNC unplugged")
                    if (settings.autoStopOnUnplug) RadioService.stop(context)
                }
                if (dev != null && dev.deviceName == ptt?.device?.deviceName) {
                    disconnectPtt("USB interface unplugged")
                    if (settings.autoStopOnUnplug) RadioService.stop(context)
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = audioDevicesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = audioDevicesChanged()
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun unregisterUsbReceiver() {
        try {
            context.unregisterReceiver(usbReceiver)
        } catch (e: IllegalArgumentException) {
            // not registered
        }
    }

    /**
     * Uses a USB device that was plugged in or allowed. Sound card: looks for the CM108 interface, asks
     * for USB permission if needed, and claims its HID interface. USB TNC: reconnects right away.
     */
    fun connectUsb() {
        if (!usesSoundCard) {
            if (activeLink == RadioLink.KISS_USB) kiss?.retryNow()
            return
        }
        try {
            connectUsbUnsafe()
        } catch (e: Exception) {
            reportError("USB connect", e)
        }
    }

    /** The answer arrives as [ACTION_USB_PERMISSION]. */
    private fun requestUsbPermission(dev: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        usbManager.requestPermission(dev, PendingIntent.getBroadcast(context, 0, intent, flags))
    }

    private fun connectUsbUnsafe() {
        if (ptt != null && ptt?.device != null) return
        val dev = Cm108Ptt.findDevice(usbManager)
        if (dev == null) {
            _state.update { it.copy(usbDevice = null, pttReady = false) }
            return
        }
        _state.update { it.copy(usbDevice = Cm108Ptt.describe(dev)) }
        if (!usbManager.hasPermission(dev)) {
            requestUsbPermission(dev)
            return
        }
        val p = Cm108Ptt(usbManager)
        if (p.open(dev)) {
            p.setPtt(false, settings.gpioPin)
            ptt = p
            _state.update { it.copy(pttReady = true) }
        } else {
            notify("Could not open the USB interface for PTT")
        }
    }

    private fun disconnectPtt(reason: String?) {
        ptt?.let {
            it.setPtt(false, settings.gpioPin)
            it.close()
        }
        ptt = null
        _state.update { it.copy(pttReady = false, usbDevice = if (reason != null) null else it.usbDevice) }
        if (reason != null) notify(reason)
    }

    // ---- receive --------------------------------------------------------------------------------

    private fun startRx() {
        val generation = ++rxGeneration
        val t = Thread({ rxLoop(generation) }, "aprs-rx")
        rxThread = t
        t.start()
    }

    private fun stopRx() {
        rxGeneration++
        rxThread?.join(1500)
        rxThread = null
    }

    private fun audioDevicesChanged() {
        if (!running) return
        mainHandler.removeCallbacks(restartRxIfNeeded)
        mainHandler.postDelayed(restartRxIfNeeded, 800)
    }

    private val restartRxIfNeeded = Runnable {
        if (running && (audio.usbInput()?.id ?: -1) != rxInputId) {
            stopRx()
            startRx()
        }
    }

    private fun describe(d: AudioDeviceInfo): String = when (d.type) {
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB: ${d.productName}"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone"
        else -> d.productName.toString()
    }

    private fun rxLoop(generation: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rec = audio.openRecorder(SAMPLE_RATE)
        if (rec == null) {
            notify("Could not open the audio input (is microphone permission granted?)")
            return
        }
        rxInputId = audio.usbInput()?.id ?: -1
        val demod = AfskDemodulator(SAMPLE_RATE) { frame -> handleFrame(frame) }
        try {
            rec.startRecording()
            val buf = ShortArray(SAMPLE_RATE / 50) // 20 ms
            var level = 0f
            var blocks = 0
            while (running && generation == rxGeneration) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) {
                    notify("Audio input error ($n)")
                    break
                }
                if (n == 0) continue
                var peak = 0
                for (i in 0 until n) {
                    val v = abs(buf[i].toInt())
                    if (v > peak) peak = v
                }
                level = max(peak / 32768f, level * 0.85f)
                if (!transmitting) demod.process(buf, n)
                channelBusy = demod.dcd
                if (++blocks % 5 == 0) {
                    val input = rec.routedDevice?.let(::describe)
                    _state.update { it.copy(rxLevel = level, dcd = channelBusy, audioInput = input ?: it.audioInput) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "RX loop failed", e)
            notify("Audio input stopped: ${e.message}")
        } finally {
            try {
                rec.stop()
            } catch (e: IllegalStateException) {
                // already stopped
            }
            rec.release()
            _state.update { it.copy(rxLevel = 0f, dcd = false) }
        }
    }

    private fun handleFrame(bytes: ByteArray) {
        val frame = Ax25Frame.decode(bytes) ?: return
        val packet = AprsParser.parse(frame)
        val s = settings
        val mine = s.callsign.isNotEmpty() && packet != null && packet.source.equals(s.myCall, ignoreCase = true)
        repo.addPacket(Direction.RX, frame.toTnc2(), packet, updateStation = !mine)
        if (packet != null && !mine) {
            handleAprs(packet, s)
            notifyIfContact(packet)
        }
    }

    private val contactLastNotified = ConcurrentHashMap<String, Long>()

    /** "Dave is on the air" when a saved contact is heard, at most every 30 minutes per callsign. */
    private fun notifyIfContact(p: AprsPacket) {
        val call = p.source.uppercase()
        val contact = contacts.find(call) ?: return
        if (!contact.notifyWhenHeard) return
        val now = System.currentTimeMillis()
        if (now - (contactLastNotified[call] ?: 0L) < 30 * 60_000L) return
        contactLastNotified[call] = now
        val me = _state.value.myPosition
        val where = if (me != null && p.position != null) {
            val km = Geo.distanceKm(me, p.position)
            String.format(Locale.US, " · %.1f km %s", km, Geo.compassPoint(Geo.bearingDeg(me, p.position)))
        } else {
            ""
        }
        val detail = listOfNotNull(p.comment.ifBlank { null }, p.status).firstOrNull()?.let { " · $it" } ?: ""
        notifier.contactHeard(call, "${contact.name.ifBlank { call }} is on the air", "$call$where$detail")
    }

    private fun handleAprs(p: AprsPacket, s: AppSettings) {
        val m = p.message ?: return
        val now = System.currentTimeMillis()
        val from = p.source.uppercase()
        val toMe = s.callsign.isNotEmpty() && m.addressee.equals(s.myCall, ignoreCase = true)
        when (m.kind) {
            AprsMessage.Kind.BULLETIN -> repo.addBulletin(Bulletin(repo.newId(), from, m.id ?: "", m.text, now, false))
            AprsMessage.Kind.MESSAGE -> if (toMe) {
                // Every copy is acknowledged (the sender may have missed our earlier ack), but at most every 5 s.
                if (m.id != null) sendAck(from, m.id, s)
                if (!repo.isDuplicateIncoming(from, m.id, m.text, 30 * 60_000L)) {
                    repo.addMessage(ChatMessage(repo.newId(), from, false, m.text, m.id, now, MsgStatus.RECEIVED, read = false))
                    val unread = repo.messages.value.filter { !it.outgoing && !it.read && it.peer == from }.sortedBy { it.timeMs }
                    notifier.messagesReceived(from, ContactStore.label(contacts.contacts.value, from), unread.map { it.text })
                }
            }
            AprsMessage.Kind.ACK -> if (toMe && m.id != null) repo.markReply(from, m.id, MsgStatus.ACKED)
            AprsMessage.Kind.REJ -> if (toMe && m.id != null) repo.markReply(from, m.id, MsgStatus.REJECTED)
        }
    }

    private fun sendAck(to: String, id: String, s: AppSettings) {
        if (!s.canTransmit) return
        val key = "$to/$id"
        val now = System.currentTimeMillis()
        if (now - (lastAckSent[key] ?: 0L) < 5000) return
        lastAckSent[key] = now
        transmitInfo(AprsEncoder.ack(to, id))
    }

    // ---- transmit -------------------------------------------------------------------------------

    private fun pttAvailable(s: AppSettings) = s.pttMode == PttMode.VOX || ptt != null

    /** Queues an APRS info field for transmission from our callsign via the configured path. */
    fun transmitInfo(info: String): Boolean {
        val s = settings
        if (!running) {
            notify("Start the radio first")
            return false
        }
        if (!s.canTransmit) {
            notify("Set a valid callsign in Settings to transmit")
            return false
        }
        val frame = Ax25Frame(
            dest = Ax25Address(TOCALL),
            source = Ax25Address(s.callsign.uppercase(), s.ssid),
            digis = s.digipeaterPath(),
            info = info.toByteArray(Charsets.UTF_8),
        )
        return txQueue.trySend(TxJob.Packet(frame)).isSuccess
    }

    /** Keys the radio and sends HDLC flags, for checking PTT and setting the TX audio level. */
    fun sendTestTone(ms: Int = 3000): Boolean {
        if (!running) {
            notify("Start the radio first")
            return false
        }
        if (!usesSoundCard) {
            notify("Test TX is for sound-card interfaces; a TNC sets its own levels")
            return false
        }
        if (!settings.canTransmit) {
            notify("Set a valid callsign in Settings to transmit")
            return false
        }
        return txQueue.trySend(TxJob.TestTone(ms.coerceAtMost(MAX_TEST_TONE_MS))).isSuccess
    }

    private suspend fun txLoop(queue: Channel<TxJob>) {
        for (job in queue) {
            // One failed transmission must not stop the queue (or the app).
            try {
                transmit(job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError(if (job is TxJob.TestTone) "test transmit" else "transmit", e)
            }
        }
    }

    private suspend fun transmit(job: TxJob) {
        val s = settings
        if (!usesSoundCard) {
            transmitKiss(job)
            return
        }
        if (!pttAvailable(s)) {
            notify("No PTT: the CM108 interface is not connected. Nothing was sent.")
            return
        }
        waitForClearChannel()
        val samples = when (job) {
            is TxJob.Packet -> modulator.modulate(listOf(job.frame.encode()), s.txDelayMs, s.txTailMs, s.txLevel.toDouble())
            is TxJob.TestTone -> modulator.idleSignal(job.ms, s.txLevel.toDouble())
        }
        val ok = keyAndPlay(samples, s)
        if (ok && job is TxJob.Packet) {
            repo.addPacket(Direction.TX, job.frame.toTnc2(), AprsParser.parse(job.frame), updateStation = false)
        }
    }

    /** The TNC does its own channel access and keying: hand it the frame. */
    private suspend fun transmitKiss(job: TxJob) {
        if (job !is TxJob.Packet) {
            notify("Test TX is for sound-card interfaces; a TNC sets its own levels")
            return
        }
        val tnc = kiss
        if (tnc == null || !tnc.connected) {
            notify("The KISS TNC is not connected. Nothing was sent.")
            return
        }
        if (!tnc.send(job.frame.encode())) {
            notify("Could not send to the KISS TNC")
            return
        }
        repo.addPacket(Direction.TX, job.frame.toTnc2(), AprsParser.parse(job.frame), updateStation = false)
        // The TNC doesn't report when it keys up: light TX briefly so a send is visible.
        transmitting = true
        _state.update { it.copy(transmitting = true) }
        delay(500)
        transmitting = false
        _state.update { it.copy(transmitting = false) }
    }

    /** p-persistent CSMA: wait while the channel is busy, then send with probability 64/256 per slot. */
    private suspend fun waitForClearChannel() {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (!channelBusy && Random.nextInt(256) <= PERSIST) return
            delay(SLOT_MS)
        }
    }

    private fun keyAndPlay(samples: ShortArray, s: AppSettings): Boolean {
        val usePtt = s.pttMode == PttMode.CM108_GPIO
        transmitting = true
        _state.update { it.copy(transmitting = true) }
        // Hard limit on key-down time, whatever happens to playback.
        val watchdog = scope.launch {
            delay(MAX_TX_MS)
            ptt?.setPtt(false, s.gpioPin)
            notify("TX watchdog released PTT")
        }
        try {
            if (usePtt && ptt?.setPtt(true, s.gpioPin) != true) {
                notify("PTT command failed")
                return false
            }
            val ok = audio.playBlocking(samples, SAMPLE_RATE)
            if (!ok) notify("Audio output failed")
            return ok
        } finally {
            if (usePtt) ptt?.setPtt(false, s.gpioPin)
            watchdog.cancel()
            transmitting = false
            _state.update { it.copy(transmitting = false) }
        }
    }

    // ---- beacons --------------------------------------------------------------------------------

    private class Fix(val position: Position, val speedKmh: Double, val heading: Double?, val altitudeFt: Int?)

    private fun currentFix(s: AppSettings): Fix? {
        if (s.useFixedPosition) {
            if (s.fixedLat == 0.0 && s.fixedLon == 0.0) return null
            return Fix(Position(s.fixedLat, s.fixedLon), 0.0, null, null)
        }
        val loc = lastLocation ?: return null
        if (System.currentTimeMillis() - loc.time > 5 * 60_000L) return null
        return Fix(
            Position(loc.latitude, loc.longitude),
            if (loc.hasSpeed()) loc.speed * 3.6 else 0.0,
            if (loc.hasBearing()) loc.bearing.toDouble() else null,
            if (loc.hasAltitude()) (loc.altitude * 3.28084).roundToInt() else null,
        )
    }

    fun beaconNow(): Boolean {
        val s = settings
        val fix = currentFix(s)
        if (fix == null) {
            notify(if (s.useFixedPosition) "Enter your fixed position in Settings" else "No GPS position yet")
            return false
        }
        return sendBeacon(s, fix)
    }

    private fun sendBeacon(s: AppSettings, fix: Fix): Boolean {
        val moving = fix.speedKmh >= 3.0 && fix.heading != null
        val info = AprsEncoder.position(
            lat = fix.position.lat,
            lon = fix.position.lon,
            symbolTable = s.symbolTable,
            symbolCode = s.symbolCode,
            comment = s.comment,
            courseDeg = if (moving) fix.heading!!.roundToInt() else null,
            speedKnots = if (moving) fix.speedKmh / 1.852 else null,
            altitudeFt = if (s.includeAltitude) fix.altitudeFt else null,
        )
        if (!transmitInfo(info)) return false
        lastBeaconMs = System.currentTimeMillis()
        lastBeaconHeading = fix.heading
        _state.update { it.copy(lastBeaconMs = lastBeaconMs) }
        return true
    }

    private suspend fun beaconLoop() {
        while (true) {
            delay(1000)
            try {
                beaconTick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError("beacon", e)
                delay(30_000) // don't report the same failure every second
            }
        }
    }

    private fun beaconTick() {
        val s = settings
        if (!s.beaconEnabled || !s.canTransmit || !canSend(s)) return
        val fix = currentFix(s) ?: return
        val now = System.currentTimeMillis()
        val due = when {
            lastBeaconMs == 0L -> true
            s.useFixedPosition || s.beaconMode == BeaconMode.FIXED -> now - lastBeaconMs >= s.fixedIntervalMin * 60_000L
            else -> SmartBeaconing.shouldBeacon(s.smartParams, now, lastBeaconMs, fix.speedKmh, fix.heading, lastBeaconHeading)
        }
        if (due) sendBeacon(s, fix)
    }

    // ---- messages -------------------------------------------------------------------------------

    /**
     * Adds an outgoing message; it is sent (and retried until acked) while the radio is running.
     * Returns its local id, or null when the text was empty.
     */
    fun sendMessage(peer: String, text: String): Long? {
        val clean = AprsEncoder.sanitizeMessage(text).trim()
        if (clean.isEmpty()) return null
        val id = repo.newId()
        repo.addMessage(
            ChatMessage(id, peer.uppercase(), true, clean, settingsStore.nextMessageId(), System.currentTimeMillis(), MsgStatus.QUEUED),
        )
        if (!running) notify("Message queued: it will be sent when the radio is started")
        return id
    }

    fun resendMessage(localId: Long) {
        messageNextDue.remove(localId)
        repo.updateMessage(localId) { it.copy(status = MsgStatus.QUEUED, attempts = 0) }
    }

    fun sendBulletin(line: String, text: String): Boolean {
        val clean = AprsEncoder.sanitizeMessage(text).trim()
        if (clean.isEmpty()) return false
        if (!transmitInfo(AprsEncoder.bulletin(line, clean))) return false
        repo.addBulletin(Bulletin(repo.newId(), settings.myCall, line, clean, System.currentTimeMillis(), true))
        return true
    }

    private suspend fun messageLoop() {
        while (true) {
            delay(1000)
            try {
                messageTick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError("message delivery", e)
                delay(30_000)
            }
        }
    }

    private fun messageTick() {
        val s = settings
        if (!s.canTransmit || !canSend(s)) return
        val now = System.currentTimeMillis()
        for (m in repo.messages.value) {
            if (!m.outgoing || (m.status != MsgStatus.QUEUED && m.status != MsgStatus.SENT)) continue
            if (now < (messageNextDue[m.localId] ?: 0L)) continue
            if (m.attempts >= s.msgRetries) {
                repo.updateMessage(m.localId) { it.copy(status = MsgStatus.FAILED) }
                messageNextDue.remove(m.localId)
                continue
            }
            if (transmitInfo(AprsEncoder.message(m.peer, m.text, m.msgId))) {
                repo.updateMessage(m.localId) { it.copy(status = MsgStatus.SENT, attempts = it.attempts + 1) }
                // Back off: interval, 2x interval, 3x interval...
                messageNextDue[m.localId] = now + s.msgRetryIntervalSec * 1000L * (m.attempts + 1)
            }
        }
    }

    // ---- location -------------------------------------------------------------------------------

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onLocation(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun onLocation(loc: Location) {
        val prev = lastLocation
        // Prefer a recent GPS fix over a network fix.
        if (loc.provider == LocationManager.NETWORK_PROVIDER && prev?.provider == LocationManager.GPS_PROVIDER &&
            loc.time - prev.time < 30_000
        ) return
        lastLocation = loc
        _state.update {
            it.copy(
                myPosition = Position(loc.latitude, loc.longitude),
                mySpeedKmh = if (loc.hasSpeed()) loc.speed * 3.6 else null,
                myCourse = if (loc.hasBearing()) loc.bearing.toDouble() else null,
            )
        }
    }

    /** Shows the last known position on the map even before the radio is started. */
    @SuppressLint("MissingPermission")
    fun refreshLastKnownLocation() {
        if (!hasLocationPermission() || lastLocation != null) return
        val lm = locationManager ?: return
        val last = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { lm.allProviders.contains(it) }
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        last?.let(::onLocation)
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!hasLocationPermission()) return
        val lm = locationManager ?: return
        refreshLastKnownLocation()
        try {
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locationListener, Looper.getMainLooper())
            }
            if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 15_000L, 0f, locationListener, Looper.getMainLooper())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Location updates unavailable", e)
        }
    }

    private fun stopLocation() {
        locationManager?.removeUpdates(locationListener)
    }
}
