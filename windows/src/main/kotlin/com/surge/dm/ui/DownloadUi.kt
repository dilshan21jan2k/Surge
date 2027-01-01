package com.surge.dm.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.surge.dm.App
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.Updates
import com.surge.dm.platform.Win
import com.surge.dm.ui.components.*
import com.surge.dm.util.CrashLog
import com.surge.dm.util.Reports
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import com.surge.dm.util.formatWhen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class StatusLook(val text: String, val container: Color, val content: Color)

@Composable
fun statusLook(item: DownloadItem, live: Live?, waitingForNetwork: Boolean): StatusLook? {
    val s = scheme
    val torrentState = live?.torrent?.state
    return when (item.status) {
        Status.DOWNLOADING -> StatusLook(if (item.kind == Kind.TORRENT && torrentState != null && torrentState != "Downloading") torrentState else "Downloading", s.primary, s.onPrimary)
        Status.CONNECTING -> StatusLook(torrentState ?: live?.note?.trimEnd('…') ?: "Connecting", s.primaryContainer, s.onPrimaryContainer)
        Status.SAVING -> StatusLook("Saving", s.primaryContainer, s.onPrimaryContainer)
        Status.QUEUED -> StatusLook(if (waitingForNetwork) "Waiting for network" else if (item.retrying) "Retrying" else "Queued", s.tertiaryContainer, s.onTertiaryContainer)
        Status.PAUSED -> if (item.held) StatusLook("Scheduled", s.secondaryContainer, s.onSecondaryContainer) else StatusLook("Paused", s.surfaceContainerHighest, s.onSurfaceVariant)
        Status.FAILED -> StatusLook("Failed", s.errorContainer, s.onErrorContainer)
        Status.COMPLETED -> if (item.kind == Kind.TORRENT && torrentState == "Seeding") StatusLook("Seeding", s.secondaryContainer, s.onSecondaryContainer) else null
    }
}

/** The same without the size, for a narrow column; null if there is nothing to leave out. */
fun shortProgressLine(item: DownloadItem): String? {
    if (item.status != Status.DOWNLOADING) return null
    return formatEta(item.totalBytes - item.downloadedBytes, item.speed)?.let { "${formatSpeed(item.speed)} · $it" }
}

fun progressLine(item: DownloadItem): String {
    // The full size of a streamed video is only known at the end; until then it is a good guess.
    val about = if (item.kind == Kind.STREAM && item.status != Status.COMPLETED) "about " else ""
    val size = if (item.totalBytes > 0) "${formatBytes(item.downloadedBytes)} of $about${formatBytes(item.totalBytes)}" else formatBytes(item.downloadedBytes)
    return when (item.status) {
        Status.DOWNLOADING -> buildString {
            append(size).append(" · ").append(formatSpeed(item.speed))
            formatEta(item.totalBytes - item.downloadedBytes, item.speed)?.let { append(" · ").append(it) }
        }
        Status.FAILED -> item.error ?: "Something went wrong"
        Status.COMPLETED -> formatBytes(item.totalBytes)
        Status.QUEUED -> when {
            item.retrying -> retryLine(item)
            item.downloadedBytes > 0 -> "$size · waiting in queue"
            else -> "Waiting in queue"
        }
        Status.PAUSED -> {
            val what = if (item.totalBytes > 0 || item.downloadedBytes > 0) size else item.host
            if (item.held) "$what · ${heldLine()}" else what
        }
        else -> if (item.totalBytes > 0 || item.downloadedBytes > 0) size else if (item.kind == Kind.TORRENT) "Looking for peers" else "Asking for the file"
    }
}

/** When a download kept at the last shutdown continues: "continues tomorrow at 1:00 AM". */
fun heldLine(): String = Scheduler.nextStart()?.let { "continues ${formatWhen(null, it)}" } ?: "continues when Surge opens"

/** "Server busy (HTTP 429). Trying again at 02:41" for a download waiting to try again after an error. */
fun retryLine(item: DownloadItem): String {
    val reason = item.error?.trimEnd('.') ?: "Stopped"
    val left = item.retryAt - System.currentTimeMillis()
    return when {
        left <= 0 -> "$reason. Trying again as soon as a slot is free"
        left < 60_000 -> "$reason. Trying again in ${(left / 1000).coerceAtLeast(1)} s"
        else -> "$reason. Trying again at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(item.retryAt))}"
    }
}

fun openDownload(item: DownloadItem) {
    val f = item.file
    if (!f.exists()) Notifier.say("The file was moved or deleted")
    else if (!Win.open(f.path)) Notifier.say("No program can open this file")
}

/** Shows the file in its folder. While it isn't finished, just the folder. */
fun showInFolder(item: DownloadItem) {
    val ok = if (item.status == Status.COMPLETED && item.file.exists()) Win.reveal(item.file.path) else Win.open(item.dir)
    if (!ok) Notifier.say(if (java.io.File(item.dir).isDirectory) "Couldn't open ${item.dir}" else "The folder ${item.dir} isn't there")
}

private val saver = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Puts the picture of a download beside its file, in full size. */
fun savePicture(item: DownloadItem) {
    saver.launch {
        val f = runCatching { Thumbs.export(item) }
        Notifier.say(if (f.isFailure) "Couldn't save the picture in ${item.dir}" else if (f.getOrNull() == null) "There is no picture to save" else "Picture saved in ${item.dir}")
    }
}

/** The clipboard. */
object Clip {
    /** What Surge copied itself, so that it doesn't offer to download that. */
    @Volatile var own: String? = null
        private set
    fun get(): String? = runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String }.getOrNull()
    fun put(text: String, said: String = "Copied") {
        own = text
        val ok = runCatching { java.awt.datatransfer.StringSelection(text).let { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(it, it) } }.isSuccess
        Notifier.say(if (ok) said else "Another program is using the clipboard. Try again.")
    }
}

fun openLink(url: String) { if (!Win.open(url)) Clip.put(url, "Couldn't open the browser. Link copied.") }

/** "Download again" of something unfinished throws away what is there, so it asks first. Torrents keep it and only check it. */
fun losesData(item: DownloadItem): Boolean = item.kind != Kind.TORRENT && item.status != Status.COMPLETED && item.downloadedBytes > 0
fun downloadAgain(item: DownloadItem) { if (losesData(item)) Ui.over = Over.Again(item.id) else DownloadEngine.restart(item.id) }

@Composable
fun StartOver(id: Long, onClose: () -> Unit) {
    val item = remember(id) { DownloadStore.items.value.firstOrNull { it.id == id } }
    if (item == null) { LaunchedEffect(Unit) { onClose() }; return }
    Ask(Icons.Rounded.Refresh, "Start over?", onClose, buttons = {
        TextBtn("Cancel", onClick = onClose)
        TextBtn("Start over") { DownloadEngine.restart(id); onClose() }
    }) { AskText("The ${formatBytes(item.downloadedBytes)} downloaded so far will be deleted and downloaded again.") }
}

@Composable
fun DeleteDownloads(ids: Set<Long>, onClose: () -> Unit) {
    val items = remember(ids) { DownloadStore.items.value.filter { it.id in ids } }
    if (items.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    // Unfinished downloads always lose their partial file; torrents and finished files can keep theirs.
    val hasFile = items.any { it.status == Status.COMPLETED || it.kind == Kind.TORRENT }
    var alsoFile by remember { mutableStateOf(items.none { it.status == Status.COMPLETED }) }
    val many = items.size > 1
    Ask(Icons.Rounded.Delete, if (many) "Delete ${items.size} downloads?" else "Delete download?", onClose, buttons = {
        TextBtn("Cancel", onClick = onClose)
        TextBtn("Delete") {
            items.forEach { DownloadEngine.delete(it.id, alsoFile) }
            Ui.selected -= ids
            if (Ui.details in ids) Ui.details = null
            onClose()
        }
    }) {
        items.take(4).forEach { AskText(it.fileName.ifBlank { it.url }, if (many) 1 else 3) }
        if (items.size > 4) AskText("and ${items.size - 4} more")
        if (hasFile) AskCheck(alsoFile, if (many) "Also delete the downloaded data" else "Also delete the downloaded file") { alsoFile = it }
    }
}

/** Whether closing Surge needs to ask (something is downloading, waiting or seeding). */
fun shutdownNeedsAsking(): Boolean = DownloadStore.items.value.any { it.status.isActive } || TorrentEngine.seeding.value.isNotEmpty() || Link.busy
fun shutDown(keep: Boolean) = Shutdown.now(App.ctx, keep)

/** Closing Surge stops the downloads. They stay where they are, and go on later. */
@Composable
fun Leave(onStay: () -> Unit) {
    var goOn by remember { mutableStateOf(true) }
    val items by DownloadStore.items.collectAsState()
    val seeding by TorrentEngine.seeding.collectAsState()
    val active = items.count { it.status.isActive }
    val way = Link.transfers.collectAsState().value.firstOrNull { !it.phase.over }
    val next = remember { Scheduler.nextStart() }
    Ask(Icons.Rounded.PowerSettingsNew, "Close Surge?", onStay, clickOutside = false, buttons = {
        TextBtn("Cancel", onClick = onStay)
        TextBtn("Close Surge") { onStay(); shutDown(goOn) }
    }) {
        val text = when {
            active == 1 -> "1 download is running. It pauses when you close Surge, and nothing of it is lost."
            active > 1 -> "$active downloads are running. They pause when you close Surge, and nothing of them is lost."
            seeding.isNotEmpty() -> "Surge is still sharing finished torrents with other people."
            else -> ""
        } + if (seeding.isNotEmpty()) (if (active > 0) " Seeding stops too." else " That stops when you close it.") else ""
        if (text.isNotEmpty()) AskText(text)
        if (way != null) AskText((if (text.isEmpty()) "" else "\n") + (if (way.sending) "A download is on its way to ${Link.nameOf(way.device)}." else "A download is arriving from ${Link.nameOf(way.device)}.") + " That stops too, and stays where it was.")
        if (active > 0) AskCheck(goOn, (if (active == 1) "Continue it " else "Continue them ") + (if (next != null) formatWhen(null, next) else "when Surge opens again")) { goOn = it }
    }
}

/** The scheduled stop, or what happens after the last download: soon, unless somebody says no. */
@Composable
fun CountdownAsk(c: Shutdown.Countdown) {
    val (title, now, text) = countdownWords(c)
    Ask(Icons.Rounded.PowerSettingsNew, title, Shutdown::cancelCountdown, clickOutside = false, buttons = {
        TextBtn(if (c.what == 1) "Keep open" else "Cancel", onClick = Shutdown::cancelCountdown)
        TextBtn(now) { Shutdown.confirmCountdown(App.ctx) }
    }) { AskText(text) }
}

/** A new version was fetched. Surge closes for it, so it asks, and says what is new. */
@Composable
fun UpdateAsk(onClose: () -> Unit) {
    val state by Updates.state.collectAsState()
    val news = (state as? Updates.State.Ready)?.news
    LaunchedEffect(news) { if (news == null) onClose() }
    if (news == null) return
    val items by DownloadStore.items.collectAsState()
    val active = items.filter { it.status.isActive }
    val way = Link.transfers.collectAsState().value.firstOrNull { !it.phase.over }
    val stuck = active.firstOrNull { !it.resumable && it.kind == Kind.HTTP && it.downloadedBytes > 0 }
    Ask(Icons.Rounded.SystemUpdateAlt, "Update to Surge ${news.version}?", onClose, buttons = {
        TextBtn("Later", onClick = onClose)
        TextBtn("Restart now", enabled = way == null) { onClose(); installUpdate() }
    }) {
        AskText("Surge closes, updates itself and opens again. This takes less than a minute." + when {
            way != null -> if (way.sending) " First, the download on its way to ${Link.nameOf(way.device)} has to arrive there." else " First, the download from ${Link.nameOf(way.device)} has to arrive."
            stuck != null -> " “${stuck.fileName}” comes from a server that can't continue a stopped download, so better wait until it's finished."
            active.isNotEmpty() -> " Your downloads go on afterwards."
            else -> ""
        })
        if (news.notes.isNotEmpty()) Column(Modifier.padding(top = 14.dp).fillMaxWidth().background(scheme.surfaceContainerHighest, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Txt("What's new", 15, 600, scheme.onSurface)
            Long(240.dp) { Notes(news.notes) }
        }
    }
}

@Composable
fun Notes(notes: List<String>) = notes.forEach { n -> Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(10.dp)) { Txt("•", 14, line = 20); Txt(n, 14, line = 20, modifier = Modifier.weight(1f)) } }

/** The installer is looked through once more before it runs, which takes a moment. */
fun installUpdate() {
    kotlin.concurrent.thread(name = "update", isDaemon = true) {
        if (!Updates.install()) Notifier.say("The update couldn't be started. Try again, or get it from Surge's page.")
    }
}

/** Tells the user, once, that Surge closed unexpectedly last time. */
@Composable
fun CrashAsk(report: CrashLog.Report, onClose: () -> Unit) {
    val done = { CrashLog.markSeen(report); onClose() }
    Ask(Icons.Rounded.BugReport, if (report.window) "Surge's window closed" else "Surge closed unexpectedly", done, clickOutside = false, buttons = {
        TextBtn("Close", onClick = done)
        TextBtn("Copy") { Clip.put(report.text); done() }
        TextBtn("Report") { openLink(Reports.crash(report)); done() }
    }) {
        AskText("${report.title} on ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(report.time))}. " + (if (report.window) "Downloads went on. " else "Downloads that were running are paused: continue them when you're ready. ") + "The report shows where it happened.")
        SelectionContainer(Modifier.padding(top = 14.dp)) {
            Text(
                report.text.take(20_000), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                modifier = Modifier.fillMaxWidth().background(scheme.surfaceContainerHighest, RoundedCornerShape(16.dp)).heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            )
        }
    }
}

