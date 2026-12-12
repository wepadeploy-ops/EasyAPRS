package com.easyaprs

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.easyaprs.data.RadioLink
import com.easyaprs.usb.UsbSerialTnc
import com.easyaprs.service.Notifier
import com.easyaprs.service.RadioService
import com.easyaprs.ui.AppRoot
import com.easyaprs.ui.theme.EasyAprsTheme

class MainActivity : ComponentActivity() {
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true) AppGraph.radio.refreshLastKnownLocation()
            if (startAfterPermission && (hasPermission(Manifest.permission.RECORD_AUDIO) ||
                    AppGraph.settings.settings.value.radioLink != RadioLink.SOUND_CARD)
            ) {
                RadioService.start(this)
            }
            startAfterPermission = false
        }
    private var startAfterPermission = false

    /** Conversation to open, set when the app is launched from a message notification. */
    private var openConversation by mutableStateOf<String?>(null)

    /** Set when the app is opened from an emergency request notification. */
    private var openEms by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val autoStart = savedInstanceState == null && shouldAutoStart(intent)
        handleUsbIntent(intent)
        handleNotificationIntent(intent)
        if (autoStart) startRadio() else requestMissingPermissions()
        setContent {
            EasyAprsTheme {
                AppRoot(
                    onStartRadio = ::startRadio,
                    onRestartRadio = ::restartRadio,
                    onStopRadio = { RadioService.stop(this) },
                    openConversation = openConversation,
                    onOpenConversationHandled = { openConversation = null },
                    openEms = openEms,
                    onOpenEmsHandled = { openEms = false },
                )
            }
        }
    }

    private fun handleNotificationIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(Notifier.EXTRA_OPEN_EMS, false) == true) {
            intent.removeExtra(Notifier.EXTRA_OPEN_EMS)
            openEms = true
        }
        val peer = intent?.getStringExtra(Notifier.EXTRA_OPEN_CONVERSATION) ?: return
        // Consume it, so recreating the activity (e.g. on rotation) doesn't reopen the conversation.
        intent.removeExtra(Notifier.EXTRA_OPEN_CONVERSATION)
        openConversation = peer
    }

    override fun onResume() {
        super.onResume()
        AppGraph.radio.refreshLastKnownLocation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Opening an app that is already open is not an "app opened" auto start; plugging in or the
        // restart notification still is.
        val autoStart = shouldAutoStart(intent, appOpened = false)
        handleUsbIntent(intent)
        handleNotificationIntent(intent)
        if (autoStart) startRadio()
    }

    /** Whether this launch should start the radio by itself, following the auto-start settings. */
    private fun shouldAutoStart(intent: Intent?, appOpened: Boolean = true): Boolean {
        if (AppGraph.radio.state.value.running) return false
        val s = AppGraph.settings.settings.value
        return when {
            intent?.getBooleanExtra(Notifier.EXTRA_START_RADIO, false) == true -> {
                intent.removeExtra(Notifier.EXTRA_START_RADIO)
                true
            }
            intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED ->
                (s.autoStartOnUsb && isForRadioLink(intent, s.radioLink)) || (appOpened && s.autoStartOnOpen)
            else -> appOpened && s.autoStartOnOpen
        }
    }

    /** A serial adapter starts the radio only when it is the radio link, and the sound card only when it isn't. */
    private fun isForRadioLink(intent: Intent, link: RadioLink): Boolean {
        val dev = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return true
        return UsbSerialTnc.isSerial(dev) == (link == RadioLink.KISS_USB)
    }

    private fun handleUsbIntent(intent: Intent?) {
        // Opening the app from the "USB device attached" prompt grants USB permission.
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && AppGraph.radio.state.value.running) {
            AppGraph.radio.connectUsb()
        }
    }

    private fun startRadio() {
        AppGraph.notifier.cancelStartRadioPrompt()
        val needsMic = AppGraph.settings.settings.value.radioLink == RadioLink.SOUND_CARD
        if (!needsMic || hasPermission(Manifest.permission.RECORD_AUDIO)) {
            RadioService.start(this)
        } else {
            startAfterPermission = true
            requestMissingPermissions()
        }
    }

    /** Applies a new radio link: the service restarts so it runs with the right type (microphone or device). */
    private fun restartRadio() {
        if (!AppGraph.radio.state.value.running) return
        RadioService.stop(this)
        window.decorView.postDelayed({ startRadio() }, 800)
    }

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun requestMissingPermissions() {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(::hasPermission)
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }
}
