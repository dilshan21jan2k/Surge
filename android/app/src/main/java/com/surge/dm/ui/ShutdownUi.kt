package com.surge.dm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.util.formatWhen
import kotlinx.coroutines.delay

/** The power button: with nothing running Surge shuts down at once, otherwise it asks first. */
@Composable
fun ShutdownDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var keep by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.PowerSettingsNew, null) },
        title = { Text("Shut down Surge?") },
        text = { ShutdownDialogBody(keep) { keep = it } },
        confirmButton = { TextButton(onClick = { onDismiss(); Shutdown.now(ctx, keep) }) { Text("Shut down") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Whether the power button needs to ask (something is downloading, waiting or seeding). */
fun shutdownNeedsAsking(): Boolean =
    DownloadStore.items.value.any { it.status.isActive } || TorrentEngine.seeding.value.isNotEmpty()

@Composable
internal fun ShutdownDialogBody(keep: Boolean, onKeep: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val items by DownloadStore.items.collectAsState()
    val seeding by TorrentEngine.seeding.collectAsState()
    val startOn by Prefs.scheduleStart.flow.collectAsState()
    val at by Prefs.startAt.flow.collectAsState()
    val active = items.count { it.status.isActive }
    val next = remember(startOn, at) { Scheduler.nextStart() }
    Column {
        Text(
            buildString {
                append("Downloads stop, the notification goes away and Surge closes completely.")
                if (seeding.isNotEmpty()) append(" Seeding stops too.")
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (active > 0) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onKeep(!keep) }.padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = keep, onCheckedChange = onKeep)
                Text(
                    (if (active == 1) "Continue this download " else "Continue these $active downloads ") +
                        (if (next != null) formatWhen(ctx, next) else "when you open Surge again"),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * The scheduled stop while Surge is on screen: it closes after a short countdown, unless the user keeps it open.
 */
@Composable
fun ShutdownCountdown(reason: Shutdown.Reason, onKeepOpen: () -> Unit, onShutDown: () -> Unit) {
    var left by remember { mutableIntStateOf(10) }
    LaunchedEffect(Unit) {
        while (left > 0) {
            delay(1000)
            left--
        }
        onShutDown()
    }
    AlertDialog(
        onDismissRequest = onKeepOpen,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Rounded.PowerSettingsNew, null) },
        title = { Text("Scheduled stop") },
        text = { Text(countdownText(reason, left)) },
        confirmButton = { TextButton(onClick = onShutDown) { Text("Shut down now") } },
        dismissButton = { TextButton(onClick = onKeepOpen) { Text("Keep open") } },
    )
}

@Composable
internal fun countdownText(reason: Shutdown.Reason, left: Int): String {
    val ctx = LocalContext.current
    return buildString {
        if (reason == Shutdown.Reason.SCHEDULED_STOP) {
            val next = Scheduler.nextStart()
            append("Downloads stopped. ")
            append(if (next != null) "They continue ${formatWhen(ctx, next)}. " else "Start them again when you like. ")
        }
        append("Surge shuts down in $left s.")
    }
}
