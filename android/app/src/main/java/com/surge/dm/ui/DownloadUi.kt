package com.surge.dm.ui

import android.net.Uri
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.Icons
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import com.surge.dm.util.formatWhen
import com.surge.dm.engine.Scheduler

data class StatusLook(val text: String, val container: Color, val content: Color)

@Composable
fun statusLook(item: DownloadItem, live: Live?, waitingForNetwork: Boolean): StatusLook? {
    val s = MaterialTheme.colorScheme
    val torrentState = live?.torrent?.state
    return when (item.status) {
        Status.DOWNLOADING -> StatusLook(
            if (item.kind == Kind.TORRENT && torrentState != null && torrentState != "Downloading") torrentState else "Downloading",
            s.primary, s.onPrimary,
        )
        Status.CONNECTING -> StatusLook(torrentState ?: live?.note?.trimEnd('…') ?: "Connecting", s.primaryContainer, s.onPrimaryContainer)
        Status.SAVING -> StatusLook("Saving", s.primaryContainer, s.onPrimaryContainer)
        Status.QUEUED -> StatusLook(
            when {
                waitingForNetwork -> "Waiting for network"
                item.retrying -> "Retrying"
                else -> "Queued"
            },
            s.tertiaryContainer, s.onTertiaryContainer,
        )
        Status.PAUSED ->
            if (item.held) StatusLook("Scheduled", s.secondaryContainer, s.onSecondaryContainer)
            else StatusLook("Paused", s.surfaceContainerHighest, s.onSurfaceVariant)
        Status.FAILED -> StatusLook("Failed", s.errorContainer, s.onErrorContainer)
        Status.COMPLETED ->
            if (item.kind == Kind.TORRENT && torrentState == "Seeding") StatusLook("Seeding", s.secondaryContainer, s.onSecondaryContainer)
            else null
    }
}

fun progressLine(item: DownloadItem): String {
    // The full size of a streamed video is only known at the end; until then it is a good guess.
    val about = if (item.kind == Kind.STREAM && item.status != Status.COMPLETED) "about " else ""
    val size = if (item.totalBytes > 0) "${formatBytes(item.downloadedBytes)} of $about${formatBytes(item.totalBytes)}"
    else formatBytes(item.downloadedBytes)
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
        else -> if (item.totalBytes > 0 || item.downloadedBytes > 0) size else item.host
    }
}

/** When a download kept at the last shutdown continues: "continues tomorrow at 1:00 AM". */
fun heldLine(): String = Scheduler.nextStart()?.let { "continues ${formatWhen(null, it)}" } ?: "continues when Surge opens"


/** "Server busy (HTTP 429). Trying again at 02:41" for a download waiting to try again after an error. */
fun retryLine(item: DownloadItem): String {
    val reason = item.error?.trimEnd('.') ?: "Stopped"
    val at = item.retryAt
    val now = System.currentTimeMillis()
    return when {
        at <= now -> "$reason. Trying again as soon as a slot is free"
        at - now < 60_000 -> "$reason. Trying again in ${((at - now) / 1000).coerceAtLeast(1)} s"
        else -> "$reason. Trying again at ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at))}"
    }
}

fun openDownload(ctx: Context, item: DownloadItem) {
    val f = item.file
    if (!f.exists()) {
        Toast.makeText(ctx, "The file was moved or deleted", Toast.LENGTH_SHORT).show()
        return
    }
    if (f.isDirectory) {
        showInFolder(ctx, f.path)
        return
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(Storage.uriFor(ctx, f), Storage.mimeOf(f.name, item.mimeType))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        ctx.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(ctx, "No app can open this file", Toast.LENGTH_SHORT).show()
    }
}

fun shareDownload(ctx: Context, item: DownloadItem) {
    val f = item.file
    if (!f.isFile) return
    val send = Intent(Intent.ACTION_SEND).setType(Storage.mimeOf(f.name, item.mimeType))
        .putExtra(Intent.EXTRA_STREAM, Storage.uriFor(ctx, f))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, item.fileName))
}

fun showInFolder(ctx: Context, dir: String) {
    for (intent in Storage.folderIntents(dir)) {
        try {
            ctx.startActivity(intent)
            return
        } catch (e: ActivityNotFoundException) {
        } catch (e: SecurityException) {
        }
    }
    // No app opened the folder itself: open the file manager and say where to look.
    try {
        ctx.startActivity(Storage.filesAppIntent())
        Toast.makeText(ctx, "Open ${Storage.pretty(dir)}", Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        Toast.makeText(ctx, "No file manager found. Saved in ${Storage.pretty(dir)}", Toast.LENGTH_LONG).show()
    }
}

/** Opens a web page. */
internal fun openLink(ctx: Context, url: String) = openWith(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE), url)

/** Opens a form on Surge's page. In the browser: GitHub's own app takes such links too, but doesn't fill the form in. */
internal fun openForm(ctx: Context, url: String) {
    val inBrowser = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    inBrowser.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    if (runCatching { ctx.startActivity(inBrowser) }.isFailure) openLink(ctx, url)
}

private fun openWith(ctx: Context, view: Intent, url: String) {
    try {
        ctx.startActivity(view)
    } catch (e: Exception) {
        // No browser set up to open links: copy it so it can be pasted somewhere.
        copyText(ctx, "link", url)
        Toast.makeText(ctx, "No app can open links. Link copied.", Toast.LENGTH_SHORT).show()
    }
}

fun copyText(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
}

@Composable
fun DeleteManyDialog(items: List<DownloadItem>, onDismiss: () -> Unit, onDeleted: () -> Unit = {}) {
    if (items.isEmpty()) { LaunchedEffect(Unit) { onDismiss() }; return }
    if (items.size == 1) { DeleteDialog(items[0], onDismiss, onDeleted); return }
    // Unfinished downloads always lose their partial file; torrents and finished files can keep theirs.
    val hasFile = items.any { it.status == Status.COMPLETED || it.kind == Kind.TORRENT }
    var alsoFile by remember { mutableStateOf(items.none { it.status == Status.COMPLETED }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Delete, null) },
        title = { Text("Delete ${items.size} downloads?") },
        text = {
            Column {
                Text(
                    items.take(4).joinToString("\n") { it.fileName.ifBlank { it.url } } +
                        if (items.size > 4) "\nand ${items.size - 4} more" else "",
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasFile) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = alsoFile, onCheckedChange = { alsoFile = it })
                        Text("Also delete the downloaded data")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                items.forEach { DownloadEngine.delete(it.id, alsoFile) }
                onDismiss()
                onDeleted()
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "Download again" of something unfinished throws away what is there, so it asks first. Torrents keep it and only check it. */
fun losesData(item: DownloadItem): Boolean = item.kind != Kind.TORRENT && item.status != Status.COMPLETED && item.downloadedBytes > 0

@Composable
fun StartOverDialog(item: DownloadItem, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Start over?") },
    text = { Text("The ${formatBytes(item.downloadedBytes)} downloaded so far will be deleted and downloaded again.") },
    confirmButton = { TextButton(onClick = { DownloadEngine.restart(item.id); onDismiss() }) { Text("Start over") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

@Composable
fun DeleteDialog(item: DownloadItem, onDismiss: () -> Unit, onDeleted: () -> Unit = {}) {
    val hasFile = item.status == Status.COMPLETED || item.kind == Kind.TORRENT
    var alsoFile by remember { mutableStateOf(item.status != Status.COMPLETED) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete download?") },
        text = {
            Column {
                Text(item.fileName.ifBlank { item.url }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (hasFile) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = alsoFile, onCheckedChange = { alsoFile = it })
                        Text("Also delete the downloaded file")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                DownloadEngine.delete(item.id, alsoFile)
                onDismiss()
                onDeleted()
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
