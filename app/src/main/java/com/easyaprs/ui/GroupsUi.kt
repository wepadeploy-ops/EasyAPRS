package com.easyaprs.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.aprs.AprsEncoder
import com.easyaprs.data.Ansrvr
import com.easyaprs.data.AprsGroup

/** Ready-made texts for a group post; tapping one adds it to the post. */
private val cannedPosts = listOf("Checking in", "Hello all", "Mobile", "Portable", "QRT", "73")

/** ANSRVR announcement groups: join, leave and post with one tap. */
@Composable
fun GroupList(onOpenConversation: (String) -> Unit) {
    val groups by AppGraph.groups.groups.collectAsStateWithLifecycle()
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val messages by AppGraph.repository.messages.collectAsStateWithLifecycle()
    val unread = messages.count { it.peer == Ansrvr.SERVER && !it.read }
    var editing by remember { mutableStateOf<AprsGroup?>(null) }
    var adding by remember { mutableStateOf(false) }
    var posting by remember { mutableStateOf<AprsGroup?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    fun send(text: String) = AppGraph.radio.sendMessage(Ansrvr.SERVER, text)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                ) {
                    Text(
                        "Groups go through the ANSRVR server: join a group to receive its posts, and a post goes to everyone " +
                            "who joined. Needs an iGate in range. Group posts and replies arrive in the ANSRVR conversation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onOpenConversation(Ansrvr.SERVER) }) { Text("Open ANSRVR conversation") }
                        if (unread > 0) Badge { Text(unread.toString()) }
                    }
                    if (!settings.canTransmit) {
                        Text(
                            "Set your callsign in Settings to use groups.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (groups.isEmpty()) {
                item { EmptyHint("No groups yet. Tap + to add one (for example HOTG for APRS Thursday).") }
            }
            items(groups, key = { it.name }) { g ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (g.description.isBlank()) g.name else "${g.name} · ${g.description}",
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                when {
                                    g.joined -> "Joined · join sent ${Format.ago(g.joinedAtMs!!)}"
                                    g.leftAtMs != null -> "Left · sent ${Format.ago(g.leftAtMs)}"
                                    else -> "Not joined from this phone"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (g.joined) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { editing = g }) { Icon(Icons.Filled.Edit, contentDescription = "Edit group") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { posting = g }, enabled = settings.canTransmit) { Text("Post") }
                        if (g.joined) {
                            OutlinedButton(
                                onClick = {
                                    confirm = "Send \"${Ansrvr.leave(g.name)}\" to ANSRVR?" to {
                                        send(Ansrvr.leave(g.name))
                                        AppGraph.groups.markLeft(g.name, System.currentTimeMillis())
                                    }
                                },
                                enabled = settings.canTransmit,
                            ) { Text("Leave") }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    confirm = "Send \"${Ansrvr.join(g.name)}\" to ANSRVR?" to {
                                        send(Ansrvr.join(g.name))
                                        AppGraph.groups.markJoined(g.name, System.currentTimeMillis())
                                    }
                                },
                                enabled = settings.canTransmit,
                            ) { Text("Join") }
                        }
                    }
                }
                HorizontalDivider()
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
        FloatingActionButton(
            onClick = { adding = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add group")
        }
    }

    if (adding || editing != null) {
        GroupDialog(initial = editing, onDismiss = { adding = false; editing = null })
    }

    posting?.let { g ->
        PostDialog(g, onDismiss = { posting = null }, onSend = { text ->
            send(Ansrvr.post(g.name, text))
            posting = null
        })
    }

    confirm?.let { (question, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(question) },
            text = { Text("It is sent as a message and retried until ANSRVR acknowledges it.") },
            confirmButton = { TextButton(onClick = { action(); confirm = null }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PostDialog(group: AprsGroup, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    val max = Ansrvr.maxPostLength(group.name)
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Post to ${group.name}") },
        text = {
            Column {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(cannedPosts) { canned ->
                        AssistChip(
                            onClick = { text = (if (text.isBlank()) canned else "${text.trimEnd()} $canned").take(max) },
                            label = { Text(canned) },
                        )
                    }
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = AprsEncoder.sanitizeMessage(it).take(max) },
                    label = { Text("Message") },
                    supportingText = { Text("${text.length}/$max · sent as: CQ ${group.name} …") },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSend(text) }, enabled = text.isNotBlank()) { Text("Send") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GroupDialog(initial: AprsGroup?, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var description by remember { mutableStateOf(initial?.description ?: "") }
    val valid = Ansrvr.isValidName(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add group" else "Edit group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.filter { c -> c.isLetterOrDigit() }.uppercase().take(Ansrvr.MAX_GROUP_LENGTH) },
                    label = { Text("Group name (e.g. HOTG)") },
                    singleLine = true,
                    enabled = initial == null,
                    isError = name.isNotEmpty() && !valid,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(40) },
                    label = { Text("Description (optional)") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { AppGraph.groups.upsert(name, description); onDismiss() }, enabled = valid) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (initial != null) {
                    TextButton(onClick = { AppGraph.groups.delete(initial.name); onDismiss() }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
