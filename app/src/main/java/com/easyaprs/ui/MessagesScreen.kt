package com.easyaprs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.Features
import com.easyaprs.aprs.AprsEncoder
import com.easyaprs.ax25.Ax25Address
import com.easyaprs.data.Ansrvr
import com.easyaprs.data.Bulletin
import com.easyaprs.data.ServiceContacts
import com.easyaprs.data.ChatMessage
import com.easyaprs.data.ContactStore
import com.easyaprs.data.EmsState
import com.easyaprs.data.MsgStatus

@Composable
fun MessagesScreen(
    openPeer: String?,
    onOpenPeer: (String?) -> Unit,
    onShowOnMap: (String) -> Unit,
    openEms: Boolean = false,
    onOpenEmsHandled: () -> Unit = {},
) {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(openEms) {
        if (openEms && Features.EMERGENCY_MESSAGES) {
            sub = EMS_TAB
            onOpenPeer(null)
            onOpenEmsHandled()
        }
    }
    if (openPeer != null) {
        BackHandler { onOpenPeer(null) }
        ConversationScreen(openPeer, onBack = { onOpenPeer(null) })
        return
    }
    val requests by AppGraph.ems.requests.collectAsStateWithLifecycle()
    val emsPending = if (Features.EMERGENCY_MESSAGES) requests.count { it.state == EmsState.PENDING } else 0
    val tabs = listOf("Messages", "Contacts", "Groups", "Bulletins") + if (Features.EMERGENCY_MESSAGES) listOf("Emergency") else emptyList()
    if (sub >= tabs.size) sub = 0
    Column(Modifier.fillMaxSize()) {
        // Scrollable so the labels stay on one line even with a large system font.
        ScrollableTabRow(selectedTabIndex = sub, edgePadding = 0.dp) {
            tabs.forEachIndexed { i, label ->
                Tab(
                    selected = sub == i,
                    onClick = { sub = i },
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, maxLines = 1, softWrap = false)
                            if (i == EMS_TAB && emsPending > 0) {
                                Badge(Modifier.padding(start = 6.dp)) { Text(emsPending.toString()) }
                            }
                        }
                    },
                )
            }
        }
        // The Emergency tab can be scrolled out of view: make waiting requests impossible to miss.
        if (emsPending > 0 && sub != EMS_TAB) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth().clickable { sub = EMS_TAB },
            ) {
                Text(
                    "$emsPending emergency message request${if (emsPending == 1) "" else "s"} waiting for approval  →",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Box(Modifier.weight(1f)) {
            when (sub) {
                0 -> ConversationList(onOpenPeer)
                1 -> ContactList(onOpenConversation = onOpenPeer, onShowOnMap = onShowOnMap)
                2 -> GroupList(onOpenConversation = onOpenPeer)
                3 -> BulletinList()
                else -> EmsQueue()
            }
        }
    }
}

private const val EMS_TAB = 4

// ---- conversations ------------------------------------------------------------------------------

private data class Conversation(val peer: String, val last: ChatMessage, val unread: Int)

@Composable
private fun ConversationList(onOpenPeer: (String) -> Unit) {
    val messages by AppGraph.repository.messages.collectAsStateWithLifecycle()
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    var showNew by remember { mutableStateOf(false) }
    val conversations = messages.groupBy { it.peer }
        .map { (peer, list) -> Conversation(peer, list.maxBy { it.timeMs }, list.count { !it.read }) }
        .sortedByDescending { it.last.timeMs }

    Box(Modifier.fillMaxSize()) {
        if (conversations.isEmpty()) {
            EmptyHint("No messages yet. Tap + to message a station, or use the envelope next to a station in Activity.")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(conversations, key = { it.peer }) { c ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPeer(c.peer) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                ContactStore.label(contacts, c.peer),
                                fontWeight = if (c.unread > 0) FontWeight.Bold else FontWeight.Medium,
                            )
                            Text(
                                (if (c.last.outgoing) "You: " else "") + c.last.text,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(Format.dateTime(c.last.timeMs), style = MaterialTheme.typography.labelSmall)
                            if (c.unread > 0) Badge { Text(c.unread.toString()) }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
        FloatingActionButton(
            onClick = { showNew = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "New message")
        }
    }

    if (showNew) {
        CallsignDialog(
            onDismiss = { showNew = false },
            onConfirm = { call ->
                showNew = false
                onOpenPeer(call)
            },
        )
    }
}

@Composable
private fun CallsignDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf("") }
    val valid = Ax25Address.parse(text) != null
    // Typing filters the contact list by name or callsign.
    val matches = contacts
        .filter { text.isEmpty() || it.callsign.contains(text, ignoreCase = true) || it.name.contains(text, ignoreCase = true) }
        .sortedBy { it.name.ifBlank { it.callsign }.lowercase() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New message") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter { c -> c.isLetterOrDigit() || c == '-' || c == ' ' }.take(30) },
                    label = { Text(if (contacts.isEmpty()) "Callsign (e.g. N0CALL-9)" else "Callsign or contact name") },
                    singleLine = true,
                    isError = text.isNotEmpty() && !valid && matches.isEmpty(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                if (matches.isNotEmpty()) {
                    Text("Contacts", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(matches, key = { it.callsign }) { c ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onConfirm(c.callsign) }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(c.name.ifBlank { c.callsign }, fontWeight = FontWeight.Medium)
                                if (c.name.isNotBlank()) Text(c.callsign, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(Ax25Address.parse(text)!!.text) }, enabled = valid) { Text("Open") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationScreen(peer: String, onBack: () -> Unit) {
    val all by AppGraph.repository.messages.collectAsStateWithLifecycle()
    val radio by AppGraph.radio.state.collectAsStateWithLifecycle()
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    val groups by AppGraph.groups.groups.collectAsStateWithLifecycle()
    val contact = ContactStore.find(contacts, peer)
    val messages = all.filter { it.peer == peer }.sortedBy { it.timeMs }
    var input by rememberSaveable { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var showContactDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(peer, messages.size) {
        AppGraph.repository.markRead(peer)
        AppGraph.notifier.cancelMessages(peer)
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    // While this conversation is on screen (app in the foreground), new messages from it don't notify.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(peer, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> AppGraph.notifier.visibleConversation = peer
                Lifecycle.Event.ON_PAUSE -> AppGraph.notifier.visibleConversation = null
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) AppGraph.notifier.visibleConversation = peer
        onDispose {
            lifecycle.removeObserver(observer)
            AppGraph.notifier.visibleConversation = null
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        TopAppBar(
            title = {
                val name = contact?.name?.takeIf { it.isNotBlank() }
                Column {
                    Text(name ?: peer)
                    if (name != null) Text(peer, style = MaterialTheme.typography.labelMedium)
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            },
            actions = {
                IconButton(onClick = { showContactDialog = true }) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = if (contact != null) "Edit contact" else "Save as contact",
                        tint = if (contact != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    )
                }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, contentDescription = "Delete conversation") }
            },
            windowInsets = WindowInsets(0),
        )
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(messages, key = { it.localId }) { m -> MessageBubble(m, settings.msgRetries) }
        }
        if (contact?.isService == true && contact.note.isNotBlank()) {
            Text(
                "How to use ${contact.callsign}: ${contact.note}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(8.dp))
                    .padding(10.dp),
            )
        }
        val quick = remember(peer, groups) {
            val base = ServiceContacts.quickCommands(peer)
            if (peer == Ansrvr.SERVER) {
                groups.map { ServiceContacts.QuickCommand("CQ ${it.name}", "CQ ${it.name} ") } + base
            } else {
                base
            }
        }
        if (quick.isNotEmpty() && settings.canTransmit) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                items(quick) { q ->
                    AssistChip(onClick = { input = AprsEncoder.sanitizeMessage(q.text) }, label = { Text(q.label) })
                }
            }
        }
        if (!radio.running) {
            Text(
                "Radio is off: messages are queued until you start it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = AprsEncoder.sanitizeMessage(it) },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message") },
                supportingText = { Text("${input.length}/${AprsEncoder.MAX_MESSAGE_LENGTH}") },
                enabled = settings.canTransmit,
            )
            IconButton(
                onClick = {
                    AppGraph.radio.sendMessage(peer, input)
                    if (peer == Ansrvr.SERVER) noteGroupCommand(input)
                    input = ""
                },
                enabled = input.isNotBlank() && settings.canTransmit,
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
        if (!settings.canTransmit) {
            Text(
                "Set your callsign in Settings to send messages.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
            )
        }
    }

    if (showContactDialog) {
        ContactDialog(initial = contact, presetCallsign = peer, onDismiss = { showContactDialog = false })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete conversation?") },
            text = { Text("All messages with $peer will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    AppGraph.repository.deleteConversation(peer)
                    onBack()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Keeps the Groups tab in step with group commands typed by hand in the ANSRVR conversation. */
private fun noteGroupCommand(text: String) {
    val group = Ansrvr.groupIn(text) ?: return
    val now = System.currentTimeMillis()
    when (text.trim().substringBefore(' ').uppercase()) {
        "J", "JOIN" -> AppGraph.groups.markJoined(group, now)
        "U", "UNJOIN" -> AppGraph.groups.markLeft(group, now)
        else -> if (AppGraph.groups.find(group) == null) AppGraph.groups.upsert(group)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(m: ChatMessage, maxRetries: Int) {
    val canResend = m.outgoing && (m.status == MsgStatus.FAILED || m.status == MsgStatus.REJECTED)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .background(
                    if (m.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(12.dp),
                )
                .combinedClickable(onClick = { if (canResend) AppGraph.radio.resendMessage(m.localId) })
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(m.text)
            val status = when (m.status) {
                MsgStatus.QUEUED -> "Queued"
                MsgStatus.SENT -> "Sent ${m.attempts}/$maxRetries, waiting for ack"
                MsgStatus.ACKED -> "Delivered ✓"
                MsgStatus.REJECTED -> "Rejected by station · tap to resend"
                MsgStatus.FAILED -> "Not delivered · tap to resend"
                MsgStatus.RECEIVED -> null
            }
            Text(
                listOfNotNull(Format.dateTime(m.timeMs), status).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = if (m.status == MsgStatus.FAILED || m.status == MsgStatus.REJECTED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

// ---- bulletins ----------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BulletinList() {
    val bulletins by AppGraph.repository.bulletins.collectAsStateWithLifecycle()
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    var showCompose by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<Bulletin?>(null) }
    val sorted = bulletins.sortedByDescending { it.timeMs }

    Box(Modifier.fillMaxSize()) {
        if (sorted.isEmpty()) {
            EmptyHint("Bulletins (BLN0-BLN9) and announcements heard on the air will appear here.")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(sorted, key = { it.localId }) { b ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .combinedClickable(onClick = {}, onLongClick = { deleteCandidate = b })
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Row {
                            Text(
                                "${b.from} · BLN${b.line}" + if (b.outgoing) " (sent)" else "",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(Format.dateTime(b.timeMs), style = MaterialTheme.typography.labelSmall)
                        }
                        Text(b.text)
                    }
                    HorizontalDivider()
                }
            }
        }
        if (settings.canTransmit) {
            FloatingActionButton(
                onClick = { showCompose = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "New bulletin")
            }
        }
    }

    if (showCompose) BulletinDialog(onDismiss = { showCompose = false })

    deleteCandidate?.let { b ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete bulletin?") },
            text = { Text("${b.from} BLN${b.line}: ${b.text}") },
            confirmButton = {
                TextButton(onClick = {
                    AppGraph.repository.deleteBulletin(b.localId)
                    deleteCandidate = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteCandidate = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BulletinDialog(onDismiss: () -> Unit) {
    var line by remember { mutableStateOf("0") }
    var text by remember { mutableStateOf("") }
    val radio by AppGraph.radio.state.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send bulletin") },
        text = {
            Column {
                Text("Bulletin line", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items((0..9).map { it.toString() }) { n ->
                        FilterChip(selected = line == n, onClick = { line = n }, label = { Text(n) })
                    }
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = AprsEncoder.sanitizeMessage(it) },
                    label = { Text("Text") },
                    supportingText = { Text("${text.length}/${AprsEncoder.MAX_MESSAGE_LENGTH}") },
                )
                if (!radio.running) {
                    Text("Start the radio to send bulletins.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (AppGraph.radio.sendBulletin(line, text)) onDismiss() },
                enabled = text.isNotBlank() && radio.running,
            ) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
