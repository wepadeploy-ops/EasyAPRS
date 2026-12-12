package com.easyaprs.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyaprs.AppGraph
import com.easyaprs.Features
import com.easyaprs.CrashReporter
import com.easyaprs.data.EmsState

@Composable
fun AppRoot(
    onStartRadio: () -> Unit,
    onStopRadio: () -> Unit,
    onRestartRadio: () -> Unit = {},
    openConversation: String? = null,
    onOpenConversationHandled: () -> Unit = {},
    openEms: Boolean = false,
    onOpenEmsHandled: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openPeer by rememberSaveable { mutableStateOf<String?>(null) }
    var focusStation by rememberSaveable { mutableStateOf<String?>(null) }

    // A crash (or caught error) report from last time: offer to share it once per launch.
    var startupReport by remember { mutableStateOf(CrashReporter.lastReport()) }
    startupReport?.let { report -> ErrorReportDialog(report, onDismiss = { startupReport = null }) }

    // Tapped a message notification: go straight to that conversation.
    LaunchedEffect(openConversation) {
        val peer = openConversation ?: return@LaunchedEffect
        openPeer = peer
        tab = 1
        onOpenConversationHandled()
    }
    // Tapped an emergency request notification: show the approval queue.
    LaunchedEffect(openEms) {
        if (openEms) tab = 1
    }
    val messages by AppGraph.repository.messages.collectAsStateWithLifecycle()
    val emsRequests by AppGraph.ems.requests.collectAsStateWithLifecycle()
    val emsWaiting = if (Features.EMERGENCY_MESSAGES) emsRequests.count { it.state == EmsState.PENDING } else 0
    val unread = messages.count { !it.read } + emsWaiting

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Place, contentDescription = null) },
                    label = { Text("Activity") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = {
                        BadgedBox(badge = { if (unread > 0) Badge { Text(unread.toString()) } }) {
                            Icon(Icons.Filled.Email, contentDescription = null)
                        }
                    },
                    label = { Text("Messages") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("Settings") },
                )
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            when (tab) {
                0 -> ActivityScreen(
                    onStartRadio = onStartRadio,
                    onStopRadio = onStopRadio,
                    onMessageStation = { call ->
                        openPeer = call
                        tab = 1
                    },
                    focusStation = focusStation,
                    onFocusHandled = { focusStation = null },
                )
                1 -> MessagesScreen(
                    openPeer = openPeer,
                    onOpenPeer = { openPeer = it },
                    onShowOnMap = { station ->
                        focusStation = station
                        tab = 0
                    },
                    openEms = openEms,
                    onOpenEmsHandled = onOpenEmsHandled,
                )
                else -> SettingsScreen(onStartRadio = onStartRadio, onRestartRadio = onRestartRadio)
            }
        }
    }
}
