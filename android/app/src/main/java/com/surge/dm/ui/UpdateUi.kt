package com.surge.dm.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Prefs
import com.surge.dm.engine.Updates
import com.surge.dm.engine.Updates.State
import com.surge.dm.ui.components.GroupCard
import com.surge.dm.ui.components.SectionHeader
import com.surge.dm.ui.components.SettingsRow
import com.surge.dm.util.CrashLog
import com.surge.dm.util.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** What the home page has to say about a new version, if anything. "Later" keeps it quiet for a few days. */
@Composable
internal fun updateToShow(): Pair<State, Updates.News>? {
    val state by Updates.state.collectAsState()
    val put by Prefs.updateLater.flow.collectAsState()
    val putAt by Prefs.updateLaterAt.flow.collectAsState()
    val s = state
    val news = when (s) {
        is State.Found -> s.news
        is State.Ready -> s.news
        is State.Installing -> s.news
        is State.Loading -> s.news.takeIf { s.asked } // what Surge fetches by itself is no news until it is there
        else -> null
    } ?: return null
    return if (s is State.Installing || !Updates.putOff(put, putAt, news)) s to news else null
}

/** On the home page: a new version of Surge is ready to install, or can be fetched. */
@Composable
internal fun UpdateBanner(now: State, version: Updates.News, modifier: Modifier = Modifier, onUpdate: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(24.dp), modifier = modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = if (now is State.Loading || now is State.Installing) 18.dp else 6.dp)) {
            val on = MaterialTheme.colorScheme.onPrimaryContainer
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.SystemUpdateAlt, null, tint = on)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        when (now) {
                            is State.Ready -> "Surge ${version.version} is ready"
                            is State.Loading -> "Downloading Surge ${version.version}"
                            is State.Installing -> "Updating to Surge ${version.version}"
                            else -> "Surge ${version.version} is here"
                        },
                        style = MaterialTheme.typography.titleSmall, color = on,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when (now) {
                            is State.Ready -> "Installing it takes a moment. Your downloads go on afterwards."
                            is State.Loading -> "${(now.share * 100).toInt()}% of ${formatBytes(version.size)}"
                            is State.Installing -> "Surge closes when it's done."
                            else -> "You can download the new version now (${formatBytes(version.size)})."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = on,
                    )
                    if (now is State.Loading) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(progress = { now.share }, modifier = Modifier.fillMaxWidth(), color = on, trackColor = on.copy(alpha = 0.2f), drawStopIndicator = {})
                    }
                }
            }
            if (now is State.Ready || now is State.Found) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { Updates.later(version) }) { Text("Later") }
                if (now is State.Ready) TextButton(onClick = onUpdate) { Text("Update") }
                else TextButton(onClick = { Updates.load(asked = true) }) { Text("Download") }
            }
        }
    }
}

/** Outlives the window that started it. */
private val installing = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** What is new, and the last word before it is installed. */
@Composable
internal fun UpdateDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val state by Updates.state.collectAsState()
    val news = remember { (state as? State.Ready)?.news } ?: return onDismiss()
    val allowed = remember { Updates.allowedToInstall() }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.SystemUpdateAlt, null) },
        title = { Text("Update to Surge ${news.version}?") },
        text = { UpdateDialogContent(news, allowed) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                // Not allowed yet: Android's page with the switch opens, and the update goes on when the user is back.
                if (allowed || runCatching { ctx.startActivity(Updates.askToAllow()) }.isFailure) installing.launch {
                    if (!Updates.install()) Toast.makeText(ctx.applicationContext, "The update couldn't be started. Try it again.", Toast.LENGTH_LONG).show()
                }
            }) { Text(if (allowed) "Update" else "Continue") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Later") } },
    )
}

@Composable
internal fun UpdateDialogContent(news: Updates.News, allowed: Boolean) {
    Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.5f).dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (news.notes.isNotEmpty()) Notes(news.notes)
        Text("Surge closes for a moment. What is downloading now goes on afterwards.")
        if (!allowed) Text("Android asks for your permission once: on the next page, turn on \"Allow from this source\" for Surge, then come back.")
    }
}

@Composable
private fun Notes(notes: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        notes.forEach { Row { Text("•", Modifier.width(18.dp)); Text(it, Modifier.weight(1f)) } }
    }
}

/** Settings › Updates. */
internal fun androidx.compose.foundation.lazy.LazyListScope.updates() {
    item { SectionHeader("New versions") }
    item { UpdateRow() }
    item {
        SwitchRow(Icons.Rounded.CloudDownload, "Download updates automatically",
            "In the background, but not on mobile data. You choose when to install.",
            Prefs.autoUpdate, 1, 2)
    }
    item {
        val state by Updates.state.collectAsState()
        val news = when (val s = state) { is State.Found -> s.news; is State.Loading -> s.news; is State.Ready -> s.news; is State.Installing -> s.news; else -> null }
        val notes = news?.notes ?: remember(state) { Updates.notesOfThis() }
        if (notes.isNotEmpty()) Column {
            SectionHeader(if (news != null) "New in Surge ${news.version}" else "New in this version")
            GroupCard(0, 1) { Box(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) { Notes(notes) } }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UpdateRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by Updates.state.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    val s = state
    SettingsRow(
        Icons.Rounded.SystemUpdateAlt, "Surge ${remember { CrashLog.version(ctx) }}",
        when (s) {
            State.None -> result ?: "You get new versions from Surge's page on GitHub."
            State.Looking -> "Looking for a newer version…"
            is State.Found -> "Surge ${s.news.version} is available (${formatBytes(s.news.size)})."
            is State.Loading -> "Downloading Surge ${s.news.version}… ${(s.share * 100).toInt()}%"
            is State.Ready -> "Surge ${s.news.version} is ready to install."
            is State.Installing -> "Installing Surge ${s.news.version}…"
        },
        0, 2, subtitleLines = 4,
        trailing = {
            val room = Modifier.height(40.dp)
            val inside = PaddingValues(horizontal = 18.dp)
            when (s) {
                State.None -> FilledTonalButton(onClick = {
                    scope.launch {
                        result = try {
                            if (Updates.look()) null else "This is the newest version."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "Couldn't check. Try again later."
                        }
                    }
                }, room, contentPadding = inside) { Text("Check") }
                is State.Found -> FilledTonalButton(onClick = { Updates.load(asked = true) }, room, contentPadding = inside) { Text("Download") }
                is State.Ready -> Button(onClick = { asking = true }, room, contentPadding = inside) { Text("Update") }
                else -> LoadingIndicator(Modifier.size(40.dp))
            }
        },
    )
    if (asking) UpdateDialog(onDismiss = { asking = false })
}
