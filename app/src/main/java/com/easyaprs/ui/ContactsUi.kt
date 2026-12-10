package com.easyaprs.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.aprs.Geo
import com.easyaprs.ax25.Ax25Address
import com.easyaprs.data.Contact
import com.easyaprs.data.ContactStore
import com.easyaprs.data.Station
import com.easyaprs.ui.theme.RxGreen
import kotlinx.coroutines.delay

/** Add a contact ([initial] == null, optionally with [presetCallsign]) or edit/delete an existing one. */
@Composable
fun ContactDialog(initial: Contact?, presetCallsign: String? = null, onDismiss: () -> Unit) {
    var call by remember { mutableStateOf(initial?.callsign ?: presetCallsign.orEmpty()) }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var note by remember { mutableStateOf(initial?.note.orEmpty()) }
    var allSsids by remember { mutableStateOf(initial?.allSsids ?: true) }
    var notify by remember { mutableStateOf(initial?.notifyWhenHeard ?: true) }
    val parsed = Ax25Address.parse(call)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial != null) "Edit contact" else "Save contact") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = call,
                    onValueChange = { call = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' }.take(9) },
                    label = { Text("Callsign") },
                    singleLine = true,
                    isError = call.isNotEmpty() && parsed == null,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(30) },
                    label = { Text("Name or nickname") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(100) },
                    label = { Text("Note (optional)") },
                )
                SwitchLine("Match any SSID", allSsids) { allSsids = it }
                Text(
                    "Recognise ${parsed?.call ?: "this callsign"} whatever SSID it uses (-7 handheld, -9 car…).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchLine("Notify when heard", notify) { notify = it }
                if (initial != null) {
                    TextButton(onClick = {
                        AppGraph.contacts.delete(initial.callsign)
                        onDismiss()
                    }) { Text("Delete contact", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null,
                onClick = {
                    AppGraph.contacts.upsert(
                        Contact(parsed!!.text, name, note, allSsids, notify, isService = initial?.isService ?: false),
                        initial?.callsign,
                    )
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** The most recently heard station that matches [contact], if any. */
fun heardStation(contact: Contact, stations: Collection<Station>): Station? =
    stations.filter { !it.isObject && ContactStore.find(listOf(contact), it.name) != null }.maxByOrNull { it.lastHeardMs }

@Composable
fun ContactList(onOpenConversation: (String) -> Unit, onShowOnMap: (String) -> Unit) {
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    val stations by AppGraph.repository.stations.collectAsStateWithLifecycle()
    val radio by AppGraph.radio.state.collectAsStateWithLifecycle()
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Contact?>(null) }
    var adding by remember { mutableStateOf(false) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(10_000)
            value = System.currentTimeMillis()
        }
    }
    val myPosition = effectivePosition(settings, radio)

    val rows = contacts.filter { !it.isService }.map { it to heardStation(it, stations.values) }
    val recentCutoff = now - 60 * 60_000L
    val sorted = rows.filter { (it.second?.lastHeardMs ?: 0) >= recentCutoff }.sortedByDescending { it.second!!.lastHeardMs } +
        rows.filter { (it.second?.lastHeardMs ?: 0) < recentCutoff }.sortedBy { it.first.name.ifBlank { it.first.callsign }.lowercase() }
    val services = contacts.filter { it.isService }.sortedBy { it.name.lowercase() }
    val servicesMissing = AppGraph.contacts.missingServices().isNotEmpty() && contacts.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
        if (sorted.isEmpty() && services.isEmpty()) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "No contacts yet. Tap + to add one, or tap the star on a station or in a conversation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
                TextButton(onClick = { AppGraph.contacts.addMissingServices() }) { Text("Add APRS service bots") }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                if (sorted.isEmpty()) {
                    item(key = "no-people") {
                        Text(
                            "No personal contacts yet. Tap + to add one, or the star on a station.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(sorted, key = { it.first.callsign }) { (contact, heard) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenConversation(contact.callsign) }
                            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(contact.name.ifBlank { contact.callsign }, fontWeight = FontWeight.Bold)
                            val sub = listOfNotNull(contact.callsign.takeIf { contact.name.isNotBlank() }, contact.note.ifBlank { null })
                            if (sub.isNotEmpty()) {
                                Text(sub.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            val heardText = heard?.let { st ->
                                val distance = if (myPosition != null && st.position != null) {
                                    " · ${Format.distance(Geo.distanceKm(myPosition, st.position))} " +
                                        Geo.compassPoint(Geo.bearingDeg(myPosition, st.position))
                                } else {
                                    ""
                                }
                                val alias = if (st.name != contact.callsign) " as ${st.name}" else ""
                                "Heard ${Format.ago(st.lastHeardMs, now)}$alias$distance"
                            } ?: "Not heard yet"
                            val recent = heard != null && now - heard.lastHeardMs < 30 * 60_000L
                            Text(
                                heardText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (recent) RxGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (heard?.position != null) {
                            IconButton(onClick = { onShowOnMap(heard.name) }) {
                                Icon(Icons.Filled.LocationOn, contentDescription = "Show ${heard.name} on the map")
                            }
                        }
                        IconButton(onClick = { editing = contact }) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit ${contact.callsign}")
                        }
                    }
                    HorizontalDivider()
                }
                if (services.isNotEmpty() || servicesMissing) {
                    item(key = "services-header") {
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)) {
                            Text("APRS services", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(
                                "Automated stations on the internet. Replies need an iGate in range. Most answer HELP.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider()
                    }
                }
                items(services, key = { "svc-" + it.callsign }) { svc ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenConversation(svc.callsign) }
                            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${svc.callsign} · ${svc.name}", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(svc.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { editing = svc }) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit ${svc.callsign}")
                        }
                    }
                    HorizontalDivider()
                }
                if (servicesMissing) {
                    item(key = "services-restore") {
                        TextButton(onClick = { AppGraph.contacts.addMissingServices() }, modifier = Modifier.padding(start = 8.dp)) {
                            Text("Restore missing service bots")
                        }
                    }
                }
                item(key = "fab-space") { Spacer(Modifier.height(88.dp)) }
            }
        }
        FloatingActionButton(
            onClick = { adding = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add contact")
        }
    }

    if (adding) ContactDialog(initial = null, onDismiss = { adding = false })
    editing?.let { c -> ContactDialog(initial = c, onDismiss = { editing = null }) }
}
