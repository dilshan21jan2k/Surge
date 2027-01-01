@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.surge.dm.ui

import com.surge.dm.util.Reports
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.ui.util.lerp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.CircularProgressIndicator
import java.io.IOException
import com.surge.dm.engine.Thumbs
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material.icons.rounded.Download
import android.widget.Toast
import com.surge.dm.engine.TorrentEngine
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.ui.components.GroupCard
import com.surge.dm.ui.components.PieceMap
import com.surge.dm.ui.components.SectionHeader
import com.surge.dm.ui.components.SpeedGraph
import com.surge.dm.ui.components.StatTile
import com.surge.dm.ui.components.StatusChip
import com.surge.dm.ui.components.SurgePage
import com.surge.dm.ui.components.TypeTile
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.surge.dm.ui.components.FileTile
import com.surge.dm.ui.components.rememberFullPicture
import com.surge.dm.ui.components.rememberPicture
import com.surge.dm.ui.components.WavyProgress
import com.surge.dm.ui.components.httpCells
import com.surge.dm.ui.components.streamCells
import com.surge.dm.ui.components.torrentCells
import com.surge.dm.util.Checksum
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatDate
import com.surge.dm.util.formatDuration
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun DetailScreen(id: Long, onBack: () -> Unit, onSend: (List<Long>) -> Unit = {}, onWatch: (List<String>) -> Unit = {}) {
    val items by DownloadStore.items.collectAsState()
    val stats by LiveStore.stats.collectAsState()
    val online by NetworkMonitor.online.collectAsState()
    val item = items.firstOrNull { it.id == id }
    if (item == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val live = stats[id]
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<HeldPicture?>(null) }
    val torrent = item.kind == Kind.TORRENT

    SurgePage(
        title = item.fileName.ifBlank { "Download" },
        onBack = onBack,
        actions = {
            if (item.url.isNotBlank()) IconButton(onClick = { copyText(ctx, "link", item.url) }) { Icon(Icons.Rounded.ContentCopy, "Copy link") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (item.status == Status.FAILED) DropdownMenuItem(text = { Text("Report problem") }, leadingIcon = { Icon(Icons.Rounded.BugReport, null) },
                        onClick = { menu = false; openForm(ctx, Reports.failed(ctx, item)) })
                    DropdownMenuItem(text = { Text("Show in folder") }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) },
                        onClick = { menu = false; showInFolder(ctx, item.dir) })
                    DropdownMenuItem(text = { Text("Download again") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                        onClick = { menu = false; if (losesData(item)) confirmRestart = true else DownloadEngine.restart(item.id) })
                    DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                        onClick = { menu = false; confirmDelete = true })
                }
            }
        },
    ) {
        item(key = "hero") { Hero(item, live, !online, onHold = { held = it }, onSend = { onSend(listOf(id)) }, onWatch = onWatch) }
        item(key = "speed") { SpeedCard(item, live) }
        item(key = "stats") { StatsGrid(item, live) }
        item(key = "map") { PieceMapCard(item, live) }
        if (torrent) {
            val t = live?.torrent
            if (t != null && t.peerList.isNotEmpty()) {
                item(key = "peers-h") { SectionHeader("Peers · ${t.connections} connected") }
                items(t.peerList.size, key = { "peer$it" }) { i -> PeerRow(t.peerList[i], i, t.peerList.size) }
            }
            if (t != null && t.files.isNotEmpty()) {
                item(key = "files-h") { SectionHeader("Files · ${t.files.size}") }
                items(minOf(t.files.size, 200), key = { "file$it" }) { i ->
                    val (path, size) = t.files[i]
                    FileRow(path, size, t.fileProgress.getOrElse(i) { 0L }, i, minOf(t.files.size, 200))
                }
            }
        } else {
            val conns = live?.connections.orEmpty()
            if (conns.isNotEmpty() && item.status != Status.COMPLETED) {
                item(key = "conn-h") {
                    Column {
                        SectionHeader("Connections · ${live?.activeConnections ?: 0} active")
                        Text(
                            "Each connection downloads its own part of the file at the same time. When one finishes early, " +
                                "it takes over half of the slowest part that's left.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp),
                        )
                    }
                }
                items(conns.size, key = { "conn$it" }) { i -> ConnectionRow(i, conns[i], i, conns.size) }
            }
        }
        item(key = "info-h") { SectionHeader("Details") }
        item(key = "info") { InfoList(item, live) }
        if (item.status == Status.COMPLETED && item.file.isFile) {
            item(key = "hash-h") { SectionHeader("Verify file") }
            item(key = "hash") { ChecksumCard(item) }
        }
    }

    Enlarged(held, onClose = { held = null })

    if (confirmRestart) StartOverDialog(item, onDismiss = { confirmRestart = false })

    if (confirmDelete) DeleteDialog(item, onDismiss = { confirmDelete = false }, onDeleted = onBack)
}

/** A picture somebody holds a finger on: where it stands on the screen, and where the finger is (null if it was asked for without one). */
private class HeldPicture(picture: Bitmap, val place: Rect, finger: Offset?) {
    var picture by mutableStateOf(picture)
    var finger by mutableStateOf(finger)
}

/**
 * Films across the whole width; covers and upright pictures no higher than they'd be wide on a phone. The picture is
 * there to be looked at: a tap brings the button to save it, which goes with the next tap or after a while. As long as
 * a finger is held on it, it's enlarged.
 */
@Composable
private fun BigPicture(item: DownloadItem, picture: Bitmap, sharp: Boolean, onHold: (HeldPicture?) -> Unit) {
    val shape = picture.width.toFloat() / picture.height
    val canSave = sharp && item.category != Category.IMAGE
    var button by remember(item.id) { mutableStateOf(false) }
    var used by remember(item.id) { mutableIntStateOf(0) }
    var place by remember { mutableStateOf(Rect.Zero) }
    val held = remember { arrayOfNulls<HeldPicture>(1) }
    val finger = remember { arrayOfNulls<Offset>(1) }
    val now by rememberUpdatedState(picture)
    val hold by rememberUpdatedState(onHold)
    val a11y = LocalAccessibilityManager.current
    LaunchedEffect(picture) { held[0]?.picture = picture }
    LaunchedEffect(button, used) {
        if (button) {
            delay(a11y?.calculateRecommendedTimeoutMillis(5_000, containsControls = true) ?: 5_000)
            button = false
        }
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            if (shape > 1.2f) Modifier.fillMaxWidth().aspectRatio(shape.coerceIn(1.5f, 2.2f))
            else if (shape > 0.95f) Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f)
            else Modifier.heightIn(max = 420.dp).aspectRatio(shape.coerceAtLeast(0.5f), matchHeightConstraintsFirst = true),
        ) {
            // First the small one that is here already, then the sharp one over it.
            Crossfade(
                picture, label = "sharp",
                modifier = Modifier.fillMaxSize().onGloballyPositioned { place = Rect(it.positionInRoot(), it.size.toSize()) }
                    .clip(RoundedCornerShape(28.dp))
                    .pointerInput(Unit) {
                        // Goes along with the finger, before the list could take its movement for scrolling.
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            finger[0] = down.position
                            try {
                                while (true) {
                                    val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                                    if (!c.pressed) break
                                    finger[0] = c.position
                                    held[0]?.let { it.finger = it.place.topLeft + c.position; c.consume() }
                                }
                            } finally {
                                finger[0] = null
                                if (held[0] != null) { held[0] = null; hold(null) }
                            }
                        }
                    }
                    .combinedClickable(
                        onClickLabel = if (!canSave) null else if (button) "Hide the button" else "Show the button to save it",
                        onLongClickLabel = "Enlarge",
                        onLongClick = {
                            button = false
                            val at = finger[0]
                            val h = HeldPicture(now, place, at?.let { place.topLeft + it })
                            if (at != null) held[0] = h
                            hold(h)
                        },
                    ) { if (canSave) button = !button },
            ) { p ->
                Image(remember(p) { p.asImageBitmap() }, "Picture", contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
            }
            // Qualified, or it would be the one for things in a column.
            androidx.compose.animation.AnimatedVisibility(
                button && canSave, Modifier.align(Alignment.BottomEnd),
                enter = fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.8f), exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.8f),
            ) {
                Box(Modifier.padding(12.dp)) { SavePicture(item, onUsed = { used++ }) }
            }
        }
    }
}

/** The held picture, enlarged over the whole screen. What is under the finger stays there, so moving it shows the other parts. */
@Composable
private fun Enlarged(held: HeldPicture?, onClose: () -> Unit) {
    var last by remember { mutableStateOf<HeldPicture?>(null) }
    if (held != null) SideEffect { last = held }
    val grown by animateFloatAsState(if (held != null) 1f else 0f, tween(200, easing = FastOutSlowInEasing), label = "enlarged") { if (it == 0f) last = null }
    val h = held ?: last ?: return
    // Asked for without a finger, by a screen reader: then a tap or the back gesture closes it.
    val byHand = held != null && held.finger != null
    BackHandler(held != null && !byHand, onClose)
    BoxWithConstraints(
        Modifier.fillMaxSize().then(if (held != null && !byHand) Modifier.clickable(onClickLabel = "Close", onClick = onClose) else Modifier)
            .drawBehind { drawRect(Color.Black, alpha = 0.86f * grown) },
    ) {
        val screen = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val end = enlarged(h.place, Size(h.picture.width.toFloat(), h.picture.height.toFloat()), screen, h.finger ?: h.place.center)
        val d = LocalDensity.current
        Image(
            remember(h.picture) { h.picture.asImageBitmap() }, "Picture, enlarged", contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High,
            modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).size(with(d) { end.width.toDp() }, with(d) { end.height.toDp() })
                .graphicsLayer {
                    // Grows out of its place in the window, and goes back there.
                    val k = lerp(h.place.width / end.width, 1f, grown)
                    transformOrigin = TransformOrigin(0f, 0f); scaleX = k; scaleY = k
                    val c = lerp(h.place.center, end.center, grown)
                    translationX = c.x - end.width * k / 2; translationY = c.y - end.height * k / 2
                    alpha = (grown * 4).coerceAtMost(1f)
                    this.shape = RoundedCornerShape(28.dp); clip = true
                },
        )
    }
}

/** Where the enlarged picture goes: at least as big as fits the screen and 2.2 times as big as before, but not more than it takes to fill the screen. */
internal fun enlarged(place: Rect, picture: Size, screen: Size, finger: Offset): Rect {
    val fit = minOf(screen.width / picture.width, screen.height / picture.height)
    val fill = maxOf(screen.width / picture.width, screen.height / picture.height)
    val k = (2.2f * place.width / picture.width).coerceIn(fit, fill)
    fun start(size: Float, room: Float, at: Float, from: Float, length: Float) =
        if (size <= room) (room - size) / 2 else (at - ((at - from) / length).coerceIn(0f, 1f) * size).coerceIn(room - size, 0f)
    val (w, h) = picture.width * k to picture.height * k
    return Rect(Offset(start(w, screen.width, finger.x, place.left, place.width), start(h, screen.height, finger.y, place.top, place.height)), Size(w, h))
}

/** Saves the picture in its full size next to the download. */
@Composable
private fun SavePicture(item: DownloadItem, onUsed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val what = if (item.category == Category.MUSIC) "album art" else "thumbnail"
    var saved by rememberSaveable(item.id) { mutableStateOf(false) }
    var busy by remember(item.id) { mutableStateOf(false) }
    FilledTonalIconButton(
        onClick = {
            if (!busy) scope.launch(Dispatchers.Main) {
                busy = true; onUsed()
                val text = try {
                    saved = Thumbs.export(item) != null // the same file, if it was saved before
                    if (saved) "Saved in ${Storage.pretty(item.dir)}" else "Couldn't load the $what"
                } catch (_: IOException) {
                    "Couldn't save the $what in ${Storage.pretty(item.dir)}"
                } finally {
                    busy = false; onUsed()
                }
                Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
            }
        },
        modifier = Modifier.size(48.dp),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = LocalContentColor.current, strokeWidth = 2.5.dp)
        else if (saved) Icon(Icons.Rounded.DownloadDone, "The $what is saved") else Icon(Icons.Rounded.Download, "Download $what")
    }
}

@Composable
private fun Hero(item: DownloadItem, live: Live?, offline: Boolean, onHold: (HeldPicture?) -> Unit, onSend: () -> Unit, onWatch: (List<String>) -> Unit) {
    val ctx = LocalContext.current
    val near by Link.near.collectAsState()
    val sending = Link.transfers.collectAsState().value.firstOrNull { it.sending && it.itemId == item.id && !it.phase.over }
    val leaving = sending != null && (sending.phase != Phase.WAITING || sending.lost)
    val look = if (sending != null && leaving) StatusLook("Sending to ${Link.nameOf(sending.device)}", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary) else statusLook(item, live, offline)
    val done = item.status == Status.COMPLETED
    val small = rememberPicture(item)
    val full = rememberFullPicture(item)
    val picture = full ?: small
    // Big if it has the shape of a film, and for album covers and the pictures of videos in every shape. Icons and book covers stay small.
    val wide = picture != null && picture.width >= 200 && (picture.width > picture.height * 1.2f || item.category == Category.MUSIC || item.category == Category.VIDEO || item.category == Category.IMAGE)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AnimatedVisibility(wide) {
            if (picture != null) BigPicture(item, picture, sharp = full != null, onHold)
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            if (wide) TypeTile(item.category, 60.dp, failed = item.status == Status.FAILED)
            else FileTile(item.category, picture, 60.dp, failed = item.status == Status.FAILED)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.host + (item.mimeType?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                if (look != null) StatusChip(look.text, look.container, look.content)
                else StatusChip("Completed", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (done) "100%" else if (item.totalBytes > 0) "${(item.progress * 100).toInt()}%" else formatBytes(item.downloadedBytes),
                        style = MaterialTheme.typography.displayMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            if (item.totalBytes > 0) "${formatBytes(item.downloadedBytes)} of ${formatBytes(item.totalBytes)}" else "Size unknown",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            when {
                                item.status == Status.DOWNLOADING -> formatEta(item.totalBytes - item.downloadedBytes, item.speed) ?: formatSpeed(item.speed)
                                done -> formatDate(item.completedAt)
                                else -> look?.text ?: ""
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                when {
                    item.status == Status.FAILED -> Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(10.dp))
                        Text(item.error ?: "Something went wrong", color = MaterialTheme.colorScheme.error)
                    }
                    item.retrying -> Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.width(10.dp))
                        Text(retryLine(item), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    item.status == Status.CONNECTING || item.status == Status.SAVING ||
                        (item.status == Status.DOWNLOADING && item.totalBytes <= 0) -> WavyProgress(null, true)
                    else -> WavyProgress(item.progress, item.status == Status.DOWNLOADING)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        sending != null && leaving -> Button(onClick = { onWatch(listOf(sending.id)) }, modifier = Modifier.weight(1f).height(52.dp)) {
                            Icon(Icons.Rounded.SyncAlt, null); Spacer(Modifier.width(8.dp))
                            Text("Sending" + if (sending.phase == Phase.MOVING && sending.total > 0) " · ${(sending.progress * 100).toInt()}%" else "…")
                        }
                        done -> {
                            Button(onClick = { openDownload(ctx, item) }, modifier = Modifier.weight(1f).height(52.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Open")
                            }
                            if (item.file.isFile) FilledTonalButton(onClick = { shareDownload(ctx, item) }, modifier = Modifier.weight(1f).height(52.dp)) {
                                Icon(Icons.Rounded.Share, null); Spacer(Modifier.width(8.dp)); Text("Share")
                            }
                        }
                        item.status == Status.SAVING -> Unit
                        item.retrying -> {
                            Button(onClick = { DownloadEngine.resume(item.id) }, modifier = Modifier.weight(1f).height(52.dp)) {
                                Icon(Icons.Rounded.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Retry now")
                            }
                            FilledTonalButton(onClick = { DownloadEngine.pause(item.id) }, modifier = Modifier.height(52.dp)) {
                                Icon(Icons.Rounded.Pause, "Pause")
                            }
                        }
                        item.status.isActive -> Button(onClick = { DownloadEngine.pause(item.id) }, modifier = Modifier.weight(1f).height(52.dp)) {
                            Icon(Icons.Rounded.Pause, null); Spacer(Modifier.width(8.dp)); Text("Pause")
                        }
                        else -> Button(onClick = { DownloadEngine.resume(item.id) }, modifier = Modifier.weight(1f).height(52.dp)) {
                            Icon(if (item.status == Status.FAILED) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (item.status == Status.FAILED) "Retry" else "Resume")
                        }
                    }
                    OutlinedButton(onClick = { showInFolder(ctx, item.dir) }, modifier = Modifier.height(52.dp)) {
                        Icon(Icons.Rounded.FolderOpen, "Show in folder")
                    }
                }
                if (near.isNotEmpty() && sending == null && item.status != Status.SAVING) {
                    FilledTonalButton(onClick = onSend, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Icon(deviceIcon(near.first()), null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                        Text("Send to " + (near.singleOrNull()?.name ?: "another device"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (done && item.kind == Kind.TORRENT && live?.torrent?.state == "Seeding") {
                    OutlinedButton(onClick = { TorrentEngine.stopSeeding(item.id) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Icon(Icons.Rounded.CloudOff, null); Spacer(Modifier.width(8.dp))
                        Text("Stop seeding · ↑ ${formatSpeed(live.torrent.uploadRate)}")
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedCard(item: DownloadItem, live: Live?) {
    val history = live?.history.orEmpty()
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Speed", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatSpeed(item.speed), style = MaterialTheme.typography.headlineMedium)
                }
                if (item.kind == Kind.TORRENT && live?.torrent != null) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Upload", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(formatSpeed(live.torrent.uploadRate), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SpeedGraph(history, Modifier.fillMaxWidth().height(130.dp))
            Text(
                "Last minute",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniStat("Average", formatSpeed(item.averageSpeed), Modifier.weight(1f))
                MiniStat("Peak", formatSpeed(live?.peakSpeed ?: 0), Modifier.weight(1f))
                MiniStat("Active time", formatDuration(item.activeMs / 1000), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}

@Composable
private fun StatsGrid(item: DownloadItem, live: Live?) {
    val t = live?.torrent
    val tiles: List<Pair<String, String>> = if (item.kind == Kind.TORRENT) listOf(
        "Peers" to "${t?.peers ?: 0}",
        "Seeds" to "${t?.seeds ?: 0}",
        "Uploaded" to formatBytes(item.uploadedBytes),
        "Ratio" to if (item.downloadedBytes > 0) String.format(Locale.US, "%.2f", item.uploadedBytes.toDouble() / item.downloadedBytes) else "0.00",
        "Pieces" to if (t != null && t.numPieces > 0) "${t.pieces.count { it }} / ${t.numPieces}" else "—",
        "Availability" to if (t != null) String.format(Locale.US, "%.2f", t.availability) else "—",
    ) else listOf(
        "Downloaded" to formatBytes(item.downloadedBytes),
        "Remaining" to if (item.totalBytes > 0) formatBytes((item.totalBytes - item.downloadedBytes).coerceAtLeast(0)) else "—",
        "Connections" to "${live?.activeConnections ?: 0} of ${item.threads}",
        if (item.kind == Kind.STREAM) "Pieces" to (if (item.pieces > 0) "${item.piecesDone} / ${item.pieces}" else "—")
        else "Parts" to "${item.segments.size.coerceAtLeast(1)}",
        "Resume" to if (item.resumable) "Supported" else "Not supported",
        "Time left" to (formatEta(item.totalBytes - item.downloadedBytes, item.speed)?.removeSuffix(" left") ?: "—"),
    )
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, value) -> StatTile(label, value, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun PieceMapCard(item: DownloadItem, live: Live?) {
    val t = live?.torrent
    val stream = item.kind == Kind.STREAM
    val cells = if (item.kind == Kind.TORRENT) t?.let { torrentCells(it) } else if (stream) streamCells(item, live) else httpCells(item, live)
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(20.dp)) {
            Text("Piece map", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    cells == null -> if (item.kind == Kind.TORRENT) "Appears once the torrent's metadata arrives."
                        else if (stream) "Appears once the video's list of pieces is read." else "Appears once the file size is known."
                    stream -> {
                        val per = maxOf(1, (item.pieces + cells.done.size - 1) / cells.done.size)
                        val seconds = item.stream?.seconds?.takeIf { it > 0 && item.pieces > 0 && !item.stream.page }?.let { it * per / item.pieces * (if (item.stream.audio != null && item.stream.video != null) 2 else 1) }
                        (if (per == 1) "Each square is one piece" else "Each square is $per pieces") + (seconds?.let { " (about ${formatDuration(it.toLong().coerceAtLeast(1))})" } ?: "")
                    }
                    item.kind == Kind.TORRENT && t != null -> {
                        val per = maxOf(1, (t.numPieces + cells.done.size - 1) / cells.done.size)
                        if (per == 1) "Each square is one piece (${formatBytes(t.pieceSize.toLong())})"
                        else "Each square is $per pieces (${formatBytes(t.pieceSize.toLong() * per)})"
                    }
                    else -> "Each square is ${formatBytes(item.totalBytes / cells.done.size)} of the file"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (cells != null) {
                Spacer(Modifier.height(14.dp))
                PieceMap(cells)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Legend(MaterialTheme.colorScheme.primary, "Done")
                    Legend(MaterialTheme.colorScheme.tertiary, "Downloading")
                    Legend(MaterialTheme.colorScheme.surfaceContainerHighest, "Waiting")
                }
            }
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ConnectionRow(n: Int, c: com.surge.dm.data.ConnLive, index: Int, count: Int) {
    val len = if (c.end >= 0) c.end - c.start + 1 else -1
    val done = len > 0 && c.done >= len
    GroupCard(index, count) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(
                    when {
                        c.active -> MaterialTheme.colorScheme.primary
                        done -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "${n + 1}",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (c.active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Text(
                        "${formatBytes(c.start)} – ${if (c.end >= 0) formatBytes(c.end + 1) else "end"}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        when {
                            done -> "Done"
                            c.active -> formatSpeed(c.speed)
                            else -> "Waiting"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (c.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                val p = if (len > 0) (c.done.toFloat() / len).coerceIn(0f, 1f) else 0f
                if (c.active) {
                    LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), strokeCap = StrokeCap.Round)
                }
                Text(
                    "${formatBytes(c.done)} of ${if (len > 0) formatBytes(len) else "?"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun PeerRow(p: com.surge.dm.data.PeerLive, index: Int, count: Int) {
    GroupCard(index, count) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.ip, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
                Text(
                    "${p.client.ifBlank { "Unknown client" }} · has ${(p.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("↓ ${formatSpeed(p.down)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text("↑ ${formatSpeed(p.up)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FileRow(path: String, size: Long, done: Long, index: Int, count: Int) {
    GroupCard(index, count) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row {
                Text(path.substringAfterLast('/'), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                Text(formatBytes(size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (size > 0) (done.toFloat() / size).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth(),
                strokeCap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun InfoList(item: DownloadItem, live: Live?) {
    val ctx = LocalContext.current
    val rows = buildList {
        if (item.url.isNotBlank()) add(Triple(if (item.kind == Kind.TORRENT) "Magnet link" else "Link", item.url, true))
        add(Triple("Saved to", Storage.pretty(item.dir), false))
        add(Triple("File name", item.fileName.ifBlank { "Not known yet" }, false))
        item.mimeType?.let { add(Triple("Type", it, false)) }
        item.stream?.let { s ->
            add(Triple("Quality", s.label + if (s.seconds > 0) " · " + formatDuration(s.seconds.toLong()) + " long" else "", false))
            if (!s.page) add(Triple("Streamed as", (if (s.dash) "MPEG-DASH" else "HLS") + if (s.audio != null && s.video != null) ", picture and sound separate" else "", false))
        }
        item.referer?.let { add(Triple("Found on", it, true)) }
        item.infoHash?.let { add(Triple("Info hash", it, true)) }
        add(Triple("Added", formatDate(item.createdAt), false))
        if (item.startedAt > 0) add(Triple("Started", formatDate(item.startedAt), false))
        if (item.completedAt > 0) add(Triple("Finished", formatDate(item.completedAt), false))
        item.checksum?.let {
            add(Triple("Expected ${it.substringBefore(':')}", it.substringAfter(':') + when (item.checksumOk) {
                true -> "  ✓ matches"
                false -> "  ✗ does not match"
                null -> ""
            }, true))
        }
        if (item.kind == Kind.TORRENT) live?.torrent?.let { add(Triple("Status", it.state, false)) }
    }
    Column {
        rows.forEachIndexed { i, (label, value, copyable) ->
            GroupCard(i, rows.size, onClick = if (copyable) ({ copyText(ctx, label, value.substringBefore("  ")) }) else null) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ChecksumCard(item: DownloadItem) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var algo by remember { mutableStateOf(item.checksum?.substringBefore(':') ?: "SHA-256") }
    var result by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    val expected = item.checksum?.takeIf { it.substringBefore(':') == algo }?.substringAfter(':')

    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Calculate a checksum and compare it with the one the website lists, to be sure the file is complete and untouched.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Checksum.algorithms.forEach { a ->
                    FilterChip(selected = algo == a, onClick = { algo = a; result = null }, label = { Text(a) }, shape = CircleShape)
                }
            }
            if (progress in 0f..0.999f) {
                LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            result?.let { hash ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, onClick = { copyText(ctx, algo, hash) }) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(hash, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                        if (expected != null) {
                            val ok = hash.equals(expected.trim(), ignoreCase = true)
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                                Icon(
                                    if (ok) Icons.Rounded.Verified else Icons.Rounded.ErrorOutline, null,
                                    tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(if (ok) "Matches the expected checksum" else "Does NOT match the expected checksum", fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            Text("Tap to copy", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            FilledTonalButton(
                onClick = {
                    progress = 0f
                    result = null
                    scope.launch {
                        val h = withContext(Dispatchers.IO) {
                            runCatching { Checksum.compute(item.file, algo) { progress = it } }.getOrNull()
                        }
                        progress = -1f
                        result = h ?: "Couldn't read the file"
                        if (h != null && expected != null) DownloadEngine.updateChecksum(item.id, h.equals(expected.trim(), true))
                    }
                },
                enabled = progress < 0f,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Icons.Rounded.CheckCircle, null)
                Spacer(Modifier.width(8.dp))
                Text("Calculate $algo")
            }
        }
    }
}
