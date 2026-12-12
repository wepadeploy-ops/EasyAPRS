package com.easyaprs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.data.EmsFormat
import com.easyaprs.data.EmsKind
import com.easyaprs.data.EmsProgress
import com.easyaprs.data.EmsRequest
import com.easyaprs.data.EmsState
import com.easyaprs.data.EmsText

private val EmergencyRed = Color(0xFFFF6B6B)

/** The operator's queue of requests from the public emergency message page. */
@Composable
fun EmsQueue() {
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val requests by AppGraph.ems.requests.collectAsStateWithLifecycle()
    val messages by AppGraph.repository.messages.collectAsStateWithLifecycle()
    val web by AppGraph.web.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { AppGraph.web.refreshUrls(settings.webPort) }

    val pending = requests.filter { it.state == EmsState.PENDING }.sortedBy { it.createdMs }
    val done = requests.filter { it.state != EmsState.PENDING }.sortedByDescending { it.decidedMs }
    var declining by remember { mutableStateOf<EmsRequest?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!settings.emsEnabled) {
                        Text("The public emergency message page is off.", fontWeight = FontWeight.Bold)
                        Text(
                            "Turn it on in Settings → Emergency messages. People on the same Wi-Fi (or your phone's hotspot) " +
                                "can then write emergency and welfare messages; each one waits here for your approval.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text("Public page for people to write messages:", style = MaterialTheme.typography.labelLarge)
                        if (web.urls.isEmpty()) {
                            Text(web.error ?: "No Wi-Fi address. Connect to Wi-Fi or turn on the hotspot.", style = MaterialTheme.typography.bodyMedium)
                        }
                        web.urls.forEach { url ->
                            SelectionContainer {
                                Text("$url/ems", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(
                            "You are the control operator for these third-party messages: check each one before approving. " +
                                "No business messages, and nothing you wouldn't send yourself.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (!settings.canTransmit) {
                            Text("Set your callsign in Settings to accept and send messages.", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        if (pending.isNotEmpty()) item { Heading("Waiting for approval (${pending.size})") }
        items(pending, key = { it.id }) { r ->
            RequestCard(r, null, canSend = settings.canTransmit, onDecline = { declining = r })
        }
        if (done.isNotEmpty()) item { Heading("Handled (kept 7 days)") }
        items(done, key = { it.id }) { r ->
            RequestCard(r, EmsFormat.progress(r, messages), canSend = settings.canTransmit, onDecline = {})
        }
        if (requests.isEmpty()) {
            item {
                Text(
                    "No requests yet.",
                    Modifier.fillMaxWidth().padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    declining?.let { r ->
        var reason by remember(r.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { declining = null },
            title = { Text("Decline this message?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${r.name} will see that it wasn't sent. You can add a short reason.")
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it.take(120) },
                        label = { Text("Reason (optional)") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    AppGraph.ems.decline(r.id, reason)
                    declining = null
                }) { Text("Decline") }
            },
            dismissButton = { TextButton(onClick = { declining = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun RequestCard(r: EmsRequest, progress: EmsProgress?, canSend: Boolean, onDecline: () -> Unit) {
    val emergency = r.kind == EmsKind.EMERGENCY
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (emergency && progress == null) Color(0xFF3A1F1F) else MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (emergency) "EMERGENCY" else "Welfare",
                    fontWeight = FontWeight.Bold,
                    color = if (emergency) EmergencyRed else MaterialTheme.colorScheme.primary,
                )
                Text(
                    " · ${r.id} · ${Format.ago(r.createdMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (progress != null) {
                    IconButton(onClick = { AppGraph.ems.delete(r.id) }) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
                }
            }
            Text("From ${r.name} to ${EmsText.destination(r.dest, r.address)}", style = MaterialTheme.typography.labelLarge)
            Text(r.text, style = MaterialTheme.typography.bodyLarge)
            if (progress == null) {
                val parts = EmsFormat.compose(r).orEmpty()
                Text(
                    "Sent as ${parts.size} APRS message${if (parts.size == 1) "" else "s"}:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                parts.forEach { p ->
                    Text("${p.peer}: ${p.text}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { AppGraph.approveEms(r.id) },
                        enabled = canSend,
                        colors = if (emergency) ButtonDefaults.buttonColors(containerColor = EmergencyRed) else ButtonDefaults.buttonColors(),
                    ) { Text("Approve & send") }
                    OutlinedButton(onClick = onDecline) { Text("Decline") }
                }
            } else {
                Text(
                    EmsText.progress(progress, r.dest) + if (r.reason.isNotBlank()) ": ${r.reason}" else "",
                    fontWeight = FontWeight.SemiBold,
                    color = when (progress) {
                        EmsProgress.DELIVERED -> MaterialTheme.colorScheme.primary
                        EmsProgress.FAILED, EmsProgress.DECLINED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
                if (progress == EmsProgress.FAILED) {
                    Text(
                        "Resend it from its conversation (${EmsFormat.compose(r)?.firstOrNull()?.peer ?: r.address}) in Messages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
