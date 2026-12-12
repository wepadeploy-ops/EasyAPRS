package com.easyaprs.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.aprs.Geo
import com.easyaprs.aprs.Position
import com.easyaprs.data.AppSettings
import com.easyaprs.data.Contact
import com.easyaprs.data.ContactStore
import com.easyaprs.data.Direction
import com.easyaprs.data.PacketEntry
import com.easyaprs.data.RadioLink
import com.easyaprs.data.Station
import com.easyaprs.radio.RadioState
import com.easyaprs.ui.theme.RxGreen
import com.easyaprs.ui.theme.TxRed
import kotlinx.coroutines.delay
import java.util.Locale

/** Our position: the fixed position from Settings when enabled, otherwise the latest GPS fix. */
fun effectivePosition(settings: AppSettings, radio: RadioState): Position? =
    if (settings.useFixedPosition && (settings.fixedLat != 0.0 || settings.fixedLon != 0.0)) {
        Position(settings.fixedLat, settings.fixedLon)
    } else {
        radio.myPosition
    }

@Composable
fun ActivityScreen(
    onStartRadio: () -> Unit,
    onStopRadio: () -> Unit,
    onMessageStation: (String) -> Unit,
    focusStation: String?,
    onFocusHandled: () -> Unit,
) {
    val radio by AppGraph.radio.state.collectAsStateWithLifecycle()
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val stations by AppGraph.repository.stations.collectAsStateWithLifecycle()
    val packets by AppGraph.repository.packets.collectAsStateWithLifecycle()
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    var focus by remember { mutableStateOf<FocusRequest?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var listTab by rememberSaveable { mutableIntStateOf(0) }
    var contactDialogFor by remember { mutableStateOf<String?>(null) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(10_000)
            value = System.currentTimeMillis()
        }
    }

    val myPosition = effectivePosition(settings, radio)
    val sorted = stations.values.sortedByDescending { it.lastHeardMs }

    // "Show on map" from the Contacts list.
    LaunchedEffect(focusStation) {
        val name = focusStation ?: return@LaunchedEffect
        stations[name]?.position?.let { focus = FocusRequest(it) }
        selected = name
        listTab = 0
        onFocusHandled()
    }

    Column(Modifier.fillMaxSize()) {
        RadioStatusCard(radio, settings, onStartRadio, onStopRadio)
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1.1f)
                // osmdroid draws tiles beyond its own bounds; without clipping they paint over the rest of the screen.
                .clipToBounds(),
        ) {
            StationMap(
                stations = sorted.filter { it.position != null },
                myPosition = myPosition,
                myCall = settings.myCall,
                mySymbolTable = settings.symbolTable,
                mySymbolCode = settings.symbolCode,
                labelFor = { ContactStore.shortLabel(contacts, it) },
                focus = focus,
                modifier = Modifier.fillMaxSize(),
            )
            SmallFloatingActionButton(
                onClick = { myPosition?.let { focus = FocusRequest(it) } },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
            ) {
                Icon(Icons.Filled.LocationOn, contentDescription = "Centre on my position")
            }
        }
        TabRow(selectedTabIndex = listTab) {
            Tab(selected = listTab == 0, onClick = { listTab = 0 }, text = { Text("Stations (${stations.size})") })
            Tab(selected = listTab == 1, onClick = { listTab = 1 }, text = { Text("Packets (${packets.size})") })
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            if (listTab == 0) {
                StationList(
                    stations = sorted,
                    contacts = contacts,
                    myPosition = myPosition,
                    now = now,
                    selected = selected,
                    onSelect = { st ->
                        selected = if (selected == st.name) null else st.name
                        st.position?.let { focus = FocusRequest(it) }
                    },
                    onMessage = onMessageStation,
                    onContact = { contactDialogFor = it },
                )
            } else {
                PacketLog(packets)
            }
        }
    }

    contactDialogFor?.let { call ->
        ContactDialog(
            initial = ContactStore.find(contacts, call),
            presetCallsign = call,
            onDismiss = { contactDialogFor = null },
        )
    }
}

@Composable
private fun RadioStatusCard(radio: RadioState, settings: AppSettings, onStart: () -> Unit, onStop: () -> Unit) {
    Surface(tonalElevation = 2.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            // Line 1: who/what on the left, the buttons on the right.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (radio.running) "On air · ${settings.myCall.ifEmpty { "no callsign" }}" else "Radio off",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusLine(radio, settings),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (radio.running) {
                    OutlinedButton(onClick = { AppGraph.radio.beaconNow() }, enabled = settings.canTransmit) { Text("Beacon") }
                    Spacer(Modifier.width(4.dp))
                    Button(onClick = onStop) { Text("Stop") }
                } else {
                    Button(onClick = onStart) { Text("Start") }
                }
            }
            // Line 2: RX level meter, with the RX/TX lights under the buttons.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (radio.running) {
                    LinearProgressIndicator(
                        progress = { radio.rxLevel.coerceIn(0f, 1f) },
                        modifier = Modifier.weight(1f),
                        color = if (radio.rxLevel > 0.9f) TxRed else MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.width(12.dp))
                Indicator("RX", radio.dcd, RxGreen)
                Spacer(Modifier.width(4.dp))
                Indicator("TX", radio.transmitting, TxRed)
            }
            if (!settings.canTransmit) {
                Text(
                    "Receive only: set your callsign in Settings to transmit",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            radio.message?.let { msg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = { AppGraph.radio.clearMessage() }) { Text("OK") }
                }
            }
        }
    }
}

private fun statusLine(radio: RadioState, settings: AppSettings): String {
    if (settings.radioLink != RadioLink.SOUND_CARD) {
        return radio.kissStatus ?: when (settings.radioLink) {
            RadioLink.KISS_TCP -> "KISS TNC over TCP/IP"
            RadioLink.KISS_USB -> "USB KISS TNC"
            else -> "Bluetooth KISS TNC"
        }
    }
    val usb = radio.usbDevice?.let { if (radio.pttReady) "$it · PTT ready" else "$it · no PTT yet" }
        ?: if (settings.pttMode.name == "VOX") "VOX mode" else "No CM108 interface found"
    if (!radio.running) return usb
    val input = radio.audioInput ?: "audio starting…"
    return "$usb · RX: $input"
}

@Composable
private fun Indicator(label: String, active: Boolean, color: Color) {
    val shape = RoundedCornerShape(4.dp)
    Text(
        label,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = if (active) Color.White else MaterialTheme.colorScheme.outline,
        modifier = Modifier
            .background(if (active) color else Color.Transparent, shape)
            .border(1.dp, if (active) color else MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun StationList(
    stations: List<Station>,
    contacts: List<Contact>,
    myPosition: Position?,
    now: Long,
    selected: String?,
    onSelect: (Station) -> Unit,
    onMessage: (String) -> Unit,
    onContact: (String) -> Unit,
) {
    if (stations.isEmpty()) {
        EmptyHint("No stations heard yet. Start the radio to listen.")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(stations, key = { it.name }) { st ->
            val contact = if (st.isObject) null else ContactStore.find(contacts, st.name)
            StationRow(
                st = st,
                contact = contact,
                myPosition = myPosition,
                now = now,
                expanded = st.name == selected,
                onClick = { onSelect(st) },
                onMessage = { onMessage(st.name) },
                onContact = { onContact(st.name) },
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun StationRow(
    st: Station,
    contact: Contact?,
    myPosition: Position?,
    now: Long,
    expanded: Boolean,
    onClick: () -> Unit,
    onMessage: () -> Unit,
    onContact: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (st.position == null) {
            // No position heard yet: a grey pin instead of a symbol.
            Box(Modifier.width(36.dp)) {
                Icon(
                    Icons.Filled.LocationOn,
                    contentDescription = "Position unknown",
                    tint = MaterialTheme.colorScheme.outline,
                )
            }
        } else {
            Text(Symbols.glyph(st.symbolTable, st.symbolCode), fontSize = 22.sp, modifier = Modifier.width(36.dp))
        }
        Column(Modifier.weight(1f)) {
            // The callsign has a line to itself, so nothing else can squeeze it.
            val name = contact?.name?.takeIf { it.isNotBlank() }
            Text(
                if (name != null) "$name · ${st.name}" else st.name,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val distance = if (myPosition != null && st.position != null) {
                val d = Geo.distanceKm(myPosition, st.position)
                "${Format.distance(d)} ${Geo.compassPoint(Geo.bearingDeg(myPosition, st.position))} · "
            } else {
                ""
            }
            Text(
                distance + Format.ago(st.lastHeardMs, now),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            val line = listOfNotNull(st.micEStatus, st.comment.ifBlank { null }, st.status).joinToString(" · ")
            if (line.isNotEmpty()) {
                Text(line, style = MaterialTheme.typography.bodySmall, maxLines = if (expanded) 4 else 1, overflow = TextOverflow.Ellipsis)
            }
            if (expanded) StationDetails(st)
        }
        if (!st.isObject) {
            IconButton(onClick = onContact) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = if (contact != null) "Edit contact ${st.name}" else "Save ${st.name} as a contact",
                    tint = if (contact != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                )
            }
            IconButton(onClick = onMessage) { Icon(Icons.Filled.Email, contentDescription = "Message ${st.name}") }
        }
    }
}

@Composable
private fun StationDetails(st: Station) {
    val lines = buildList {
        st.position?.let { add(String.format(Locale.US, "%.5f, %.5f", it.lat, it.lon)) }
        val motion = listOfNotNull(
            st.speedKnots?.let { String.format(Locale.US, "%.0f km/h", it * 1.852) },
            st.courseDeg?.let { "$it°" },
            st.altitudeFt?.let { String.format(Locale.US, "%.0f m", it / 3.28084) },
        )
        if (motion.isNotEmpty()) add(motion.joinToString(" · "))
        if (st.path.isNotEmpty()) add("Path: " + st.path.joinToString(","))
        add("${st.packetCount} packet(s)")
    }
    lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun PacketLog(packets: List<PacketEntry>) {
    if (packets.isEmpty()) {
        EmptyHint("Decoded packets will appear here.")
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { AppGraph.repository.clearPackets() }) { Text("Clear") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(packets, key = { it.id }) { p ->
                Text(
                    "${Format.time(p.timeMs)} ${if (p.direction == Direction.TX) "TX" else "RX"} ${p.tnc2}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = if (p.direction == Direction.TX) TxRed else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
fun EmptyHint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
    }
}
