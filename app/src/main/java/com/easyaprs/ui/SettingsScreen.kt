package com.easyaprs.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.core.content.ContextCompat
import com.easyaprs.BuildConfig
import com.easyaprs.data.RadioLink
import com.easyaprs.kiss.BleKiss
import com.easyaprs.radio.RadioState
import com.easyaprs.usb.UsbSerialTnc
import android.hardware.usb.UsbManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.Features
import com.easyaprs.CrashReporter
import com.easyaprs.data.AppSettings
import com.easyaprs.data.BeaconMode
import com.easyaprs.data.EmsState
import com.easyaprs.data.PttMode
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(onStartRadio: () -> Unit, onRestartRadio: () -> Unit = {}) {
    val s by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val radio by AppGraph.radio.state.collectAsStateWithLifecycle()
    val update: ((AppSettings) -> AppSettings) -> Unit = AppGraph.settings::update
    val context = LocalContext.current
    val sections = remember { OpenSections(context.getSharedPreferences("ui_state", Context.MODE_PRIVATE)) }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val anyOpen = sections.open.isNotEmpty()
            TextButton(onClick = { if (anyOpen) sections.collapseAll() else sections.expandAll(ALL_SECTIONS) }) {
                Text(if (anyOpen) "Collapse all" else "Expand all")
            }
        }

        // ---- Station --------------------------------------------------------------------------
        Section(
            "Station",
            listOf(s.myCall.ifBlank { "No callsign set" }, s.path.ifBlank { "direct" }).joinToString(" · "),
            sections,
        ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = s.callsign,
                onValueChange = { v -> update { it.copy(callsign = v.uppercase().filter(Char::isLetterOrDigit).take(6)) } },
                label = { Text("Callsign") },
                singleLine = true,
                isError = s.callsign.isNotEmpty() && !s.canTransmit,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.weight(2f),
            )
            IntField("SSID", s.ssid, 0..15, Modifier.weight(1f)) { v -> update { it.copy(ssid = v) } }
        }
        Hint("Your licensed callsign is required to transmit. SSID 9 is usual for mobiles, 7 for handhelds, 0 for home stations.")

        Text("Symbol", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(Symbols.choices) { c ->
                FilterChip(
                    selected = s.symbolTable == c.table && s.symbolCode == c.code,
                    onClick = { update { it.copy(symbolTable = c.table, symbolCode = c.code) } },
                    label = { Text("${Symbols.glyph(c.table, c.code)} ${c.label}") },
                )
            }
        }
        OutlinedTextField(
            value = s.comment,
            onValueChange = { v -> update { it.copy(comment = v.filter { c -> c != '|' && c != '~' }.take(43)) } },
            label = { Text("Beacon comment") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.path,
            onValueChange = { v -> update { it.copy(path = v.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' || c == ',' }) } },
            label = { Text("Digipeater path") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            modifier = Modifier.fillMaxWidth(),
        )
        Hint("WIDE1-1,WIDE2-1 suits mobiles in most areas. Leave empty for direct only.")
        }

        // ---- Beacon ---------------------------------------------------------------------------
        Section(
            "Position beacon",
            when {
                !s.beaconEnabled -> "Off"
                s.useFixedPosition -> "Fixed position, every ${s.fixedIntervalMin} min"
                s.beaconMode == BeaconMode.FIXED -> "GPS, every ${s.fixedIntervalMin} min"
                else -> "GPS, SmartBeaconing"
            },
            sections,
        ) {
        SwitchRow("Send position beacons", s.beaconEnabled) { v -> update { it.copy(beaconEnabled = v) } }
        SwitchRow("Use a fixed position instead of GPS", s.useFixedPosition) { v -> update { it.copy(useFixedPosition = v) } }
        if (s.useFixedPosition) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DecimalField("Latitude", s.fixedLat, -90.0..90.0, Modifier.weight(1f)) { v -> update { it.copy(fixedLat = v) } }
                DecimalField("Longitude", s.fixedLon, -180.0..180.0, Modifier.weight(1f)) { v -> update { it.copy(fixedLon = v) } }
            }
            radio.myPosition?.let { p ->
                OutlinedButton(onClick = { update { it.copy(fixedLat = p.lat, fixedLon = p.lon) } }) { Text("Use current GPS position") }
            }
        } else {
            ChoiceRow(
                "Interval",
                listOf(BeaconMode.SMART to "SmartBeaconing", BeaconMode.FIXED to "Fixed"),
                s.beaconMode,
            ) { v -> update { it.copy(beaconMode = v) } }
        }
        if (s.useFixedPosition || s.beaconMode == BeaconMode.FIXED) {
            IntField("Every (minutes)", s.fixedIntervalMin, 1..120, Modifier.fillMaxWidth()) { v -> update { it.copy(fixedIntervalMin = v) } }
            Hint("Please don't beacon a fixed station more often than every 10 minutes.")
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntField("Fast speed km/h", s.smartFastSpeedKmh, 10..300, Modifier.weight(1f)) { v -> update { it.copy(smartFastSpeedKmh = v) } }
                IntField("Fast rate (s)", s.smartFastRateSec, 30..1800, Modifier.weight(1f)) { v -> update { it.copy(smartFastRateSec = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntField("Slow speed km/h", s.smartSlowSpeedKmh, 1..50, Modifier.weight(1f)) { v -> update { it.copy(smartSlowSpeedKmh = v) } }
                IntField("Slow rate (min)", s.smartSlowRateMin, 1..120, Modifier.weight(1f)) { v -> update { it.copy(smartSlowRateMin = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntField("Min turn °", s.smartMinTurnAngle, 5..90, Modifier.weight(1f)) { v -> update { it.copy(smartMinTurnAngle = v) } }
                IntField("Turn slope", s.smartTurnSlope, 0..1000, Modifier.weight(1f)) { v -> update { it.copy(smartTurnSlope = v) } }
                IntField("Turn time (s)", s.smartMinTurnTimeSec, 5..300, Modifier.weight(1f)) { v -> update { it.copy(smartMinTurnTimeSec = v) } }
            }
        }
        SwitchRow("Include altitude", s.includeAltitude) { v -> update { it.copy(includeAltitude = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { AppGraph.radio.beaconNow() },
                enabled = radio.running && s.canTransmit && !radio.transmitting,
            ) { Text("Send beacon now") }
            Text(
                when {
                    !s.canTransmit -> "Set your callsign first"
                    !radio.running -> "Start the radio to send"
                    radio.transmitting -> "Transmitting…"
                    radio.lastBeaconMs > 0 -> "Last sent ${Format.time(radio.lastBeaconMs)}"
                    else -> "Not sent yet"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Why a beacon could not be sent (e.g. no GPS fix yet) would otherwise only show on the Activity tab.
        radio.message?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        }

        // ---- Radio interface ------------------------------------------------------------------
        val links = listOf(
            RadioLink.SOUND_CARD to "USB sound card (CM108)",
            RadioLink.KISS_BLUETOOTH to "Bluetooth KISS TNC",
            RadioLink.KISS_USB to "USB KISS TNC",
            RadioLink.KISS_TCP to "KISS over TCP/IP",
        )
        Section(
            "Radio interface",
            buildString {
                append(links.first { it.first == s.radioLink }.second)
                when (s.radioLink) {
                    RadioLink.SOUND_CARD -> if (s.pttMode == PttMode.VOX) append(", VOX") else append(", GPIO${s.gpioPin}")
                    RadioLink.KISS_BLUETOOTH -> s.kissBtName.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                    RadioLink.KISS_USB -> append(" · ${s.kissUsbName.ifBlank { "automatic" }}, ${s.kissUsbBaud} baud")
                    RadioLink.KISS_TCP -> s.kissHost.takeIf { it.isNotBlank() }?.let { append(" · $it:${s.kissPort}") }
                }
            },
            sections,
        ) {
        ChoiceRow(
            "Connection",
            links,
            s.radioLink,
        ) { v ->
            if (v != s.radioLink) {
                update { it.copy(radioLink = v) }
                onRestartRadio()
            }
        }
        when (s.radioLink) {
            RadioLink.SOUND_CARD -> SoundCardSettings(s, radio, update, onStartRadio)
            RadioLink.KISS_BLUETOOTH -> BluetoothTncSettings(s, radio, update, onRestartRadio)
            RadioLink.KISS_USB -> UsbTncSettings(s, radio, update, onRestartRadio)
            RadioLink.KISS_TCP -> TcpTncSettings(s, radio, update, onRestartRadio)
        }
        }

        // ---- Automatic start ------------------------------------------------------------------
        Section(
            "Automatic start",
            listOfNotNull(
                "on app open".takeIf { s.autoStartOnOpen },
                "on plug-in".takeIf { s.autoStartOnUsb },
                "stop on unplug".takeIf { s.autoStopOnUnplug },
                "after restart".takeIf { s.autoStartOnBoot },
            ).joinToString(", ").ifEmpty { "Off" }.replaceFirstChar { it.uppercase() },
            sections,
        ) {
        SwitchRow("Start the radio when the app opens", s.autoStartOnOpen) { v -> update { it.copy(autoStartOnOpen = v) } }
        SwitchRow("Start the radio when the interface is plugged in", s.autoStartOnUsb) { v -> update { it.copy(autoStartOnUsb = v) } }
        if (s.autoStartOnUsb) {
            Hint("When Android asks which app to open for the USB device, choose EasyAPRS and tick \"Always\". From then on, plugging in opens the app and starts the radio.")
        }
        SwitchRow("Stop the radio when the interface is unplugged", s.autoStopOnUnplug) { v -> update { it.copy(autoStopOnUnplug = v) } }
        SwitchRow("Offer to start after the phone restarts", s.autoStartOnBoot) { v -> update { it.copy(autoStartOnBoot = v) } }
        if (s.autoStartOnBoot) {
            Hint("Android doesn't let apps turn on the microphone by themselves at start-up, so after a restart a notification appears: one tap starts the radio.")
        }
        Hint("Position beacons start with the radio when \"Send position beacons\" is on.")
        }

        // ---- Stations -------------------------------------------------------------------------
        val keepFor = listOf(1 to "1 hour", 6 to "6 hours", 24 to "24 hours", 72 to "3 days", 168 to "7 days")
        Section(
            "Heard stations",
            "Kept for " + (keepFor.firstOrNull { it.first == s.stationRetentionHours }?.second ?: "${s.stationRetentionHours} hours"),
            sections,
        ) {
        ChoiceRow(
            "Keep stations for",
            keepFor,
            s.stationRetentionHours,
        ) { v -> update { it.copy(stationRetentionHours = v) } }
        Hint("Heard stations are saved on the phone and survive restarts. Stations not heard for longer than this are removed from the list and the map.")
        var confirmClear by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { confirmClear = true }) { Text("Clear station list") }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Clear station list?") },
                text = { Text("All heard stations will be removed from the list and the map. Contacts and messages are kept.") },
                confirmButton = {
                    TextButton(onClick = {
                        AppGraph.repository.clearStations()
                        confirmClear = false
                    }) { Text("Clear") }
                },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
            )
        }
        }

        // ---- Messaging ------------------------------------------------------------------------
        Section("Messaging", "${s.msgRetries} attempts, first retry after ${s.msgRetryIntervalSec} s", sections) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IntField("Max attempts", s.msgRetries, 1..10, Modifier.weight(1f)) { v -> update { it.copy(msgRetries = v) } }
            IntField("Retry after (s)", s.msgRetryIntervalSec, 10..600, Modifier.weight(1f)) { v -> update { it.copy(msgRetryIntervalSec = v) } }
        }
        Hint("Each retry waits longer than the last: ${s.msgRetryIntervalSec}s, ${s.msgRetryIntervalSec * 2}s, ${s.msgRetryIntervalSec * 3}s…")
        }

        // ---- Web page -------------------------------------------------------------------------
        val web by AppGraph.web.status.collectAsStateWithLifecycle()
        Section(
            "Web page",
            when {
                !s.webEnabled -> "Off"
                web.urls.isNotEmpty() -> "On · ${web.urls.first()}"
                else -> "On · port ${s.webPort}"
            },
            sections,
        ) {
        SwitchRow("Manage from a browser on the same Wi-Fi", s.webEnabled) { v -> update { it.copy(webEnabled = v) } }
        if (s.webEnabled) {
            LaunchedEffect(Unit) { AppGraph.web.refreshUrls(s.webPort) }
            when {
                web.error != null -> Text(web.error!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                web.urls.isEmpty() -> Text("Running, but the phone has no Wi-Fi address. Connect to Wi-Fi.", style = MaterialTheme.typography.bodyMedium)
                else -> {
                    Text("Open in a browser:", style = MaterialTheme.typography.labelLarge)
                    web.urls.forEach { url ->
                        SelectionContainer { Text(url, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
                    }
                }
            }
            var code by remember { mutableStateOf(AppGraph.web.auth.code) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Access code", style = MaterialTheme.typography.labelLarge)
                    Text(code.chunked(4).joinToString(" "), style = MaterialTheme.typography.headlineSmall)
                }
                OutlinedButton(onClick = {
                    AppGraph.web.newCode()
                    code = AppGraph.web.auth.code
                }) { Text("New code") }
            }
            IntField("Port", s.webPort, 1024..65535, Modifier.width(140.dp)) { v -> update { it.copy(webPort = v) } }
            Hint(
                "Anyone with the code on this network can read your messages and transmit as ${s.myCall.ifBlank { "your callsign" }}. " +
                    "The connection is not encrypted, so only use it on a network you trust. New code signs out every browser. " +
                    "The page works while the app is running; keep the radio on so Android doesn't close it in the background.",
            )
        }
        }

        // ---- Emergency messages (hidden while Features.EMERGENCY_MESSAGES is false) ----------------
        if (Features.EMERGENCY_MESSAGES) {
        val emsRequests by AppGraph.ems.requests.collectAsStateWithLifecycle()
        val emsWaiting = emsRequests.count { it.state == EmsState.PENDING }
        Section(
            "Emergency messages",
            if (!s.emsEnabled) "Off" else "On" + if (emsWaiting > 0) " · $emsWaiting waiting" else "",
            sections,
        ) {
            SwitchRow("Public page for emergency and welfare messages", s.emsEnabled) { v -> update { it.copy(emsEnabled = v) } }
            if (s.emsEnabled) {
                LaunchedEffect(Unit) { AppGraph.web.refreshUrls(s.webPort) }
                when {
                    web.error != null -> Text(web.error!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    web.urls.isEmpty() -> Text("Running, but the phone has no Wi-Fi address. Connect to Wi-Fi or turn on the hotspot.", style = MaterialTheme.typography.bodyMedium)
                    else -> {
                        Text("Give people this address:", style = MaterialTheme.typography.labelLarge)
                        web.urls.forEach { url ->
                            SelectionContainer { Text("$url/ems", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
                        }
                    }
                }
                if (!s.canTransmit) Text("Set your callsign first: the page can't accept messages without it.", color = MaterialTheme.colorScheme.error)
                Text(
                    if (emsWaiting > 0) "$emsWaiting waiting for your approval in Messages → Emergency." else "Requests appear in Messages → Emergency.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Hint(
                "Anyone on the same Wi-Fi, or on this phone's hotspot, can open the page without a code and write an emergency or " +
                    "welfare message (English or Spanish) to a cell phone, an email address or a callsign. Nothing is transmitted until " +
                    "you approve it; it is then sent through the SMS or EMAIL-2 gateway, or directly to the station (the SMS gateway " +
                    "only delivers to numbers opted in at aprs.wiki). As control " +
                    "operator you are responsible for this third-party traffic: no business messages. Uses the web page port (${s.webPort}).",
            )
        }

        }

        // ---- About ----------------------------------------------------------------------------
        Section("About", "EasyAPRS ${BuildConfig.VERSION_NAME} · GPL v3", sections) {
        Text(
            "EasyAPRS ${BuildConfig.VERSION_NAME}\nFree software under the GNU General Public License v3 or later.\n" +
                "Map data © OpenStreetMap contributors.",
            style = MaterialTheme.typography.bodySmall,
        )
        var report by remember { mutableStateOf<String?>(null) }
        OutlinedButton(onClick = { report = CrashReporter.lastReport() ?: "No error report saved." }) {
            Text("Last error report")
        }
        report?.let { r ->
            if (r.startsWith("No error")) {
                Hint(r)
            } else {
                ErrorReportDialog(r, onDismiss = { report = null })
            }
        }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SoundCardSettings(
    s: AppSettings,
    radio: RadioState,
    update: ((AppSettings) -> AppSettings) -> Unit,
    onStartRadio: () -> Unit,
) {
    Text(
        when {
            radio.usbDevice == null -> "No CM108 interface detected."
            radio.pttReady -> "${radio.usbDevice}: PTT ready"
            else -> "${radio.usbDevice}: waiting for USB permission"
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    ChoiceRow(
        "PTT",
        listOf(PttMode.CM108_GPIO to "CM108 GPIO", PttMode.VOX to "VOX / none"),
        s.pttMode,
    ) { v -> update { it.copy(pttMode = v) } }
    if (s.pttMode == PttMode.CM108_GPIO) {
        ChoiceRow("GPIO pin", (1..4).map { it to "GPIO$it" }, s.gpioPin) { v -> update { it.copy(gpioPin = v) } }
        Hint("Most CM108 interfaces (DMK URI, Digirig Lite, AIOC, many homebrew boards) use GPIO3.")
    } else {
        Hint("With VOX, phone notification sounds can key the radio. Turn on Do Not Disturb while operating.")
    }
    SliderRow("TX delay", s.txDelayMs.toFloat(), 100f..1000f, "${s.txDelayMs} ms") { v -> update { it.copy(txDelayMs = (v / 10).roundToInt() * 10) } }
    SliderRow("TX tail", s.txTailMs.toFloat(), 20f..300f, "${s.txTailMs} ms") { v -> update { it.copy(txTailMs = (v / 10).roundToInt() * 10) } }
    SliderRow("TX audio level", s.txLevel, 0.05f..1f, "${(s.txLevel * 100).roundToInt()} %") { v -> update { it.copy(txLevel = v) } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (radio.running) {
            Button(onClick = { AppGraph.radio.sendTestTone() }, enabled = s.canTransmit && !radio.transmitting) { Text("Test TX (3 s)") }
            OutlinedButton(onClick = { AppGraph.radio.connectUsb() }) { Text("Rescan USB") }
        } else {
            OutlinedButton(onClick = onStartRadio) { Text("Start radio to test") }
        }
    }
    Hint("Test TX keys the radio and sends AFSK idle tones. Raise the level until the deviation is about 3.5 kHz, or just below where the audio distorts.")
}

@Composable
private fun KissStatus(radio: RadioState) {
    if (!radio.running) {
        Text("Connects when the radio is started.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text(
        radio.kissStatus ?: "Not connected",
        style = MaterialTheme.typography.bodyMedium,
        color = if (radio.kissConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
    if (radio.kissConnected) {
        Text(
            "Received from the TNC: ${radio.kissRxFrames} packets (${radio.kissRxBytes} bytes)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A Bluetooth device as shown in the lists; [le] when it is reached over Bluetooth LE. */
private data class BtDevice(val name: String, val address: String, val le: Boolean)

@SuppressLint("MissingPermission")
private fun pairedDevices(context: Context): List<BtDevice> = try {
    context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
        .map { BtDevice(it.name ?: it.address, it.address, le = it.type == BluetoothDevice.DEVICE_TYPE_LE) }
        .sortedBy { it.name.lowercase() }
} catch (_: SecurityException) {
    emptyList()
}

@Composable
private fun BluetoothTncSettings(
    s: AppSettings,
    radio: RadioState,
    update: ((AppSettings) -> AppSettings) -> Unit,
    onRestartRadio: () -> Unit,
) {
    val context = LocalContext.current
    fun granted() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    var hasPermission by remember { mutableStateOf(granted()) }
    var refresh by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        hasPermission = ok
        refresh++
    }
    fun choose(d: BtDevice) {
        if (d.address != s.kissBtAddress || d.le != s.kissBtLe) {
            update { it.copy(kissBtAddress = d.address, kissBtName = d.name, kissBtLe = d.le) }
            onRestartRadio()
        }
    }
    KissStatus(radio)
    if (!hasPermission) {
        Hint("EasyAPRS needs the Nearby devices permission to talk to a Bluetooth TNC.")
        Button(onClick = { launcher.launch(Manifest.permission.BLUETOOTH_CONNECT) }) { Text("Allow Bluetooth") }
        return
    }
    val devices = remember(refresh) { pairedDevices(context) }
    Text("Paired devices", style = MaterialTheme.typography.labelLarge)
    if (devices.isEmpty()) {
        Hint("No paired devices. For a classic Bluetooth TNC, pair it first in Android's Bluetooth settings, then come back.")
    }
    devices.forEach { d -> BtDeviceRow(d, s, if (d.le) "Bluetooth LE" else null) { choose(d) } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { refresh++ }) { Text("Refresh list") }
        if (radio.running) OutlinedButton(onClick = onRestartRadio) { Text("Reconnect") }
    }
    BleDevices(s, devices) { choose(it) }
    Hint(
        "For TNCs and radios with a built-in KISS TNC: classic Bluetooth (Serial Port Profile), such as Mobilinkd or " +
            "BTECH UV-Pro / VR-N76, or the Bluetooth LE KISS standard. Turn on KISS mode on the radio. The TNC keys the " +
            "radio and sets audio levels itself.",
    )
}

/** Finds Bluetooth LE TNCs: these usually don't need pairing, so Android's paired list doesn't have them. */
@Composable
private fun BleDevices(s: AppSettings, paired: List<BtDevice>, onChoose: (BtDevice) -> Unit) {
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val found = remember { mutableStateMapOf<String, BleKiss.Found>() }
    fun start() {
        found.clear()
        error = null
        scanning = true
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) start() else error = "EasyAPRS can't look for devices without this permission. You can allow it in Android's app settings."
    }
    if (scanning) {
        DisposableEffect(Unit) {
            val stop = BleKiss.scan(
                context,
                onFound = { f ->
                    // The name and the service can arrive in different packets: keep what is already known.
                    val old = found[f.address]
                    found[f.address] = f.copy(name = f.name ?: old?.name, isTnc = f.isTnc || old?.isTnc == true)
                },
                onError = {
                    error = it
                    scanning = false
                },
            )
            onDispose { stop() }
        }
        LaunchedEffect(Unit) {
            delay(BLE_SCAN_MS)
            scanned = true
            scanning = false
        }
    }

    Text("Bluetooth LE devices nearby", style = MaterialTheme.typography.labelLarge)
    // TNCs first; the rest by name, for devices that don't announce the KISS service.
    val nearby = found.values
        .filter { it.isTnc || it.name != null }
        .sortedWith(compareByDescending<BleKiss.Found> { it.isTnc }.thenBy { it.name?.lowercase() ?: "" }.thenBy { it.address })
    val chosen = BtDevice(s.kissBtName, s.kissBtAddress, le = true)
    if (s.kissBtLe && s.kissBtAddress.isNotEmpty() && paired.none { it.le && it.address == s.kissBtAddress } &&
        nearby.none { it.address == s.kissBtAddress }
    ) {
        BtDeviceRow(chosen, s, "Bluetooth LE") {}
    }
    nearby.forEach { f ->
        BtDeviceRow(BtDevice(f.name ?: f.address, f.address, le = true), s, if (f.isTnc) "KISS TNC" else null) {
            onChoose(BtDevice(f.name ?: f.address, f.address, le = true))
        }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    if (scanned && !scanning && error == null && nearby.none { it.isTnc }) {
        Hint(
            "No KISS TNC found. Check that it is on, that KISS over Bluetooth LE is turned on, and that no other phone or app " +
                "is connected to it." + if (nearby.isNotEmpty()) " If yours is in the list without the KISS TNC mark, you can still try it." else "",
        )
    }
    OutlinedButton(
        onClick = {
            when {
                scanning -> scanning = false
                BleKiss.canScan(context) -> start()
                else -> launcher.launch(BleKiss.scanPermission)
            }
        },
    ) { Text(if (scanning) "Scanning… tap to stop" else "Scan for Bluetooth LE") }
    if (Build.VERSION.SDK_INT < 31) Hint("On this Android version, scanning also needs Location to be turned on.")
}

private const val BLE_SCAN_MS = 15_000L

@Composable
private fun BtDeviceRow(d: BtDevice, s: AppSettings, kind: String?, onClick: () -> Unit) {
    val selected = d.address == s.kissBtAddress && d.le == s.kissBtLe
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(d.name.ifBlank { d.address })
            Text(
                listOfNotNull(kind, d.address).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UsbTncSettings(
    s: AppSettings,
    radio: RadioState,
    update: ((AppSettings) -> AppSettings) -> Unit,
    onRestartRadio: () -> Unit,
) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    // The status changes when a device is plugged in or out while the radio runs: list again then too.
    val choices = remember(refresh, radio.kissStatus, s.kissUsbId) {
        val plugged = UsbSerialTnc.ports(context.getSystemService(UsbManager::class.java)).map { it.id to it.name }
            .distinctBy { it.first }
        val missing = (s.kissUsbId to "${s.kissUsbName} (not plugged in)")
            .takeIf { (id, _) -> id.isNotEmpty() && plugged.none { it.first == id } }
        listOf("" to "Automatic (the only one plugged in)") + plugged + listOfNotNull(missing)
    }
    KissStatus(radio)
    Text("USB serial device", style = MaterialTheme.typography.labelLarge)
    choices.forEach { (id, name) ->
        Row(
            Modifier
                .fillMaxWidth()
                .selectable(
                    selected = id == s.kissUsbId,
                    onClick = {
                        if (id != s.kissUsbId) {
                            update { it.copy(kissUsbId = id, kissUsbName = if (id.isEmpty()) "" else name) }
                            onRestartRadio()
                        }
                    },
                    role = Role.RadioButton,
                )
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = id == s.kissUsbId, onClick = null)
            Text(name, Modifier.padding(start = 8.dp))
        }
    }
    if (choices.size == 1) Hint("No USB serial device found. Plug in the TNC or radio (with a USB-C OTG adapter if needed).")
    ChoiceRow("Baud rate", UsbSerialTnc.BAUD_RATES.map { it to it.toString() }, s.kissUsbBaud) { v ->
        if (v != s.kissUsbBaud) {
            update { it.copy(kissUsbBaud = v) }
            onRestartRadio()
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { refresh++ }) { Text("Refresh list") }
        if (radio.running) OutlinedButton(onClick = onRestartRadio) { Text("Reconnect") }
    }
    Hint(
        "For TNCs and radios with a KISS TNC on USB, or a serial TNC on a USB adapter (CDC-ACM, FTDI, CP210x, CH34x, " +
            "Prolific). Turn on KISS mode on the TNC or radio first, and set the same baud rate here (devices with " +
            "their own USB port often ignore it). The TNC keys the radio and sets audio levels itself.",
    )
    Hint(
        "Not for sound-card interfaces such as the Digirig: opening their serial port can key the radio. Use \"USB " +
            "sound card\" for those.",
    )
}

@Composable
private fun TcpTncSettings(
    s: AppSettings,
    radio: RadioState,
    update: ((AppSettings) -> AppSettings) -> Unit,
    onRestartRadio: () -> Unit,
) {
    KissStatus(radio)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = s.kissHost,
            onValueChange = { v -> update { it.copy(kissHost = v.trim().take(253)) } },
            label = { Text("Host or IP address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.weight(2f),
        )
        IntField("Port", s.kissPort, 1..65535, Modifier.weight(1f)) { v -> update { it.copy(kissPort = v) } }
    }
    if (radio.running) {
        Button(onClick = onRestartRadio, enabled = s.kissHost.isNotBlank()) { Text("Connect with these settings") }
    }
    Hint("For Direwolf (KISS port 8001 by default), a network TNC, or a radio that offers KISS over Wi-Fi. Both devices must be on the same network.")
}

@Composable
private fun Section(
    title: String,
    summary: String,
    sections: OpenSections,
    content: @Composable ColumnScope.() -> Unit,
) {
    val open = title in sections.open
    val arrow by animateFloatAsState(if (open) 180f else 0f, label = "arrow")
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = if (open) "Collapse" else "Expand", role = Role.Button) { sections.toggle(title) }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                if (!open && summary.isNotBlank()) {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.rotate(arrow))
        }
        HorizontalDivider()
        AnimatedVisibility(open) {
            Column(
                Modifier.padding(top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

private val ALL_SECTIONS = listOf(
    "Station", "Position beacon", "Radio interface", "Automatic start", "Heard stations", "Messaging", "Web page",
    "Emergency messages", "About",
).filter { Features.EMERGENCY_MESSAGES || it != "Emergency messages" }

/** Which settings sections are expanded; remembered across tab switches and app restarts. */
private class OpenSections(private val prefs: SharedPreferences) {
    var open by mutableStateOf(prefs.getStringSet(KEY, null)?.toSet() ?: emptySet())
        private set

    fun toggle(title: String) = save(if (title in open) open - title else open + title)
    fun expandAll(titles: List<String>) = save(titles.toSet())
    fun collapseAll() = save(emptySet())

    private fun save(value: Set<String>) {
        open = value
        prefs.edit().putStringSet(KEY, value).apply()
    }

    private companion object {
        const val KEY = "settings_open_sections"
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChoiceRow(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(options) { (value, text) ->
                FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(text) })
            }
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: String, onChange: (Float) -> Unit) {
    Column {
        Row {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelLarge)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range)
    }
}

/** Integer field that only saves values inside [range], while letting the user type freely. */
@Composable
private fun IntField(label: String, value: Int, range: IntRange, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = text.toIntOrNull()
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t.filter(Char::isDigit).take(5)
            text.toIntOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        isError = parsed == null || parsed !in range,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

@Composable
private fun DecimalField(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    modifier: Modifier = Modifier,
    onChange: (Double) -> Unit,
) {
    var text by remember { mutableStateOf(if (value == 0.0) "" else String.format(Locale.US, "%.5f", value)) }
    val parsed = text.toDoubleOrNull()
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t.filter { it.isDigit() || it == '.' || it == '-' }.take(11)
            text.toDoubleOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        isError = text.isNotEmpty() && (parsed == null || parsed !in range),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.width(160.dp),
    )
}
