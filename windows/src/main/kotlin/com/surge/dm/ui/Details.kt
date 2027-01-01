package com.surge.dm.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.surge.dm.data.Category
import com.surge.dm.data.ConnLive
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.LiveStore
import com.surge.dm.data.PeerLive
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.platform.Picture
import com.surge.dm.platform.Pictures
import com.surge.dm.ui.components.*
import com.surge.dm.util.Checksum
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatDate
import com.surge.dm.util.formatDuration
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Everything about one download, beside the list. Each one starts afresh: nothing of the one shown before stays or glides over. */
@Composable
fun Details(id: Long, modifier: Modifier = Modifier) = key(id) { Pane(id, modifier) }

@Composable
private fun Pane(id: Long, modifier: Modifier) {
    val items by DownloadStore.items.collectAsState()
    val stats by LiveStore.stats.collectAsState()
    val online by NetworkMonitor.online.collectAsState()
    val metered by NetworkMonitor.metered.collectAsState()
    val pauseOnMetered by Prefs.wifiOnly.flow.collectAsState()
    val item = items.firstOrNull { it.id == id }
    if (item == null) { LaunchedEffect(id) { if (Ui.details == id) Ui.details = null }; return }
    val live = stats[id]
    var menu by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Column(modifier.sheet()) {
        Row(Modifier.padding(start = 20.dp, end = 10.dp, top = 10.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
            Txt("Details", 16, 600, modifier = Modifier.weight(1f))
            if (item.url.isNotBlank()) IconBtn(Icons.Rounded.ContentCopy, "Copy link") { Clip.put(item.url, "Link copied") }
            Box { IconBtn(Icons.Rounded.MoreVert, "More") { menu = true }; RowMenu(item, menu, inList = false) { menu = false } }
            IconBtn(Icons.Rounded.Close, "Close details (Esc)") { Ui.details = null }
        }
        Box(Modifier.weight(1f)) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp)) {
                Title(item)
                Now(item, live, !online || pauseOnMetered && metered)
                Speed(item, live)
                Tiles(item, live)
                Pieces(item, live)
                Parts(item, live)
                Heading("Details")
                Facts(item, live)
                if (item.status == Status.COMPLETED && item.file.isFile) { Heading("Verify file"); Verify(item) }
            }
            Bar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp, horizontal = 3.dp))
        }
    }
}

/** The name with the picture: covers beside it, films below it. Icons stay in the list. */
@Composable
private fun Title(item: DownloadItem) {
    val small = rememberPicture(item)
    val picture = rememberBigPicture(item) ?: small
    val wide = picture != null && picture.width > picture.height * 1.2f
    // Long file names break after dots, dashes and underscores instead of in the middle of a word.
    val name = item.fileName.ifBlank { "Download" }.replace(Regex("([_\\-]|\\.(?=.*\\.))"), "$1\u200B")
    if (picture != null && picture.width >= 100 && (item.category == Category.MUSIC || item.category == Category.VIDEO && !wide)) Beside(
        picture.width.toFloat() / picture.height, Modifier.padding(top = 4.dp, bottom = 12.dp).fillMaxWidth(), { Held(item, Modifier) { Shown(picture, it.clip(RoundedCornerShape(26.dp))) } },
        // A long name in a small card gets smaller letters before anything of it is left out.
        { Text(
            name, Modifier.background(scheme.surfaceContainer, RoundedCornerShape(26.dp)).padding(18.dp), overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(14.sp, 22.sp, 1.sp),
            style = LocalTextStyle.current.copy(fontWeight = FontWeight(700), lineHeight = 1.27.em, letterSpacing = 0.sp),
        ) },
    ) else {
        Box(Modifier.padding(top = 4.dp, bottom = 14.dp)) { Txt(name, 22, 700, line = 28, max = 4, modifier = Modifier.padding(horizontal = 4.dp)) }
        if (picture != null && picture.width >= 240 && wide) Held(item, Modifier.padding(bottom = 14.dp).fillMaxWidth().aspectRatio((picture.width.toFloat() / picture.height).coerceIn(1.5f, 2.2f))) { Shown(picture, it.clip(RoundedCornerShape(24.dp))) }
    }
}

/** A cover, whole, and next to it a card with the name, as tall as the cover. [ratio]: how wide the cover is for its height. */
@Composable
private fun Beside(ratio: Float, modifier: Modifier, cover: @Composable () -> Unit, card: @Composable () -> Unit) = Layout({ Box(propagateMinConstraints = true) { cover() }; Box(propagateMinConstraints = true) { card() } }, modifier) { m, c ->
    val most = 300.dp.toPx()
    val w = minOf(c.maxWidth * 0.42f, most, most * ratio)
    val h = (w / ratio).roundToInt().coerceAtLeast(1)
    val a = m[0].measure(Constraints.fixed(w.roundToInt(), h))
    val x = a.width + 12.dp.roundToPx()
    val b = m[1].measure(Constraints.fixed((c.maxWidth - x).coerceAtLeast(0), h))
    layout(c.maxWidth, h) { a.place(0, 0); b.place(x, 0) }
}

/** A picture in exactly the size it has on the screen, so nothing of a big one gets lost or flickers. A better one fades in. */
@Composable
fun Shown(picture: Picture, modifier: Modifier) {
    var room by remember { mutableStateOf(IntSize.Zero) }
    Crossfade(picture, modifier.onSizeChanged { room = it }, label = "picture") { p ->
        var fit by remember { mutableStateOf(p) }
        LaunchedEffect(room) {
            val k = maxOf(room.width.toFloat() / p.width, room.height.toFloat() / p.height)
            if (k <= 0f) return@LaunchedEffect
            if (fit !== p) delay(200) // while someone drags the edge
            fit = if (k >= 1f) p else withContext(Dispatchers.Default) { Pictures.small(p, ceil(maxOf(p.width, p.height) * k).toInt()) }
        }
        Image(remember(fit) { fit.asComposeImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, first: Boolean = false, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.padding(top = if (first) 0.dp else 12.dp).fillMaxWidth().background(scheme.surfaceContainer, RoundedCornerShape(26.dp)).padding(18.dp), content = content)

@Composable
private fun Now(item: DownloadItem, live: Live?, waiting: Boolean) = Card(first = true) {
    val sending = onItsWay()[item.id]
    val leaving = sending?.takeIf { it.leaves }
    val near by Link.near.collectAsState()
    val look = if (leaving != null) sendingLook(leaving) else statusLook(item, live, waiting)
    val done = item.status == Status.COMPLETED
    Row(verticalAlignment = Alignment.Bottom) {
        Txt(if (done) "100%" else if (item.totalBytes > 0) "${(item.progress * 100).toInt()}%" else formatBytes(item.downloadedBytes), 44, 700, scheme.primary, 48, 1, Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            Txt(if (item.totalBytes > 0) "${formatBytes(item.downloadedBytes)} of ${formatBytes(item.totalBytes)}" else "Size unknown", 15, 500, line = 22, numbers = true)
            Txt(
                when {
                    item.status == Status.DOWNLOADING -> formatEta(item.totalBytes - item.downloadedBytes, item.speed) ?: look?.text ?: ""
                    leaving != null -> look?.text ?: ""
                    done -> formatDate(item.completedAt)
                    else -> look?.text ?: ""
                }, 13, color = scheme.onSurfaceVariant, line = 18, max = 1, numbers = true,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    if (item.status == Status.FAILED || item.retrying) {
        Row(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
            val failed = item.status == Status.FAILED
            Ic(if (failed) Icons.Rounded.ErrorOutline else Icons.Rounded.Schedule, 22, if (failed) scheme.error else scheme.tertiary)
            Txt(if (failed) item.error ?: "Something went wrong" else retryLine(item), color = if (failed) scheme.error else scheme.onSurfaceVariant)
        }
    } else if (!done) {
        val moving = item.status == Status.DOWNLOADING
        WavyProgress(if (item.status == Status.CONNECTING || item.status == Status.SAVING || moving && item.totalBytes <= 0) null else item.progress, moving, Modifier.padding(bottom = 16.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (leaving != null) Btn("Sending" + if (leaving.phase == Phase.MOVING && leaving.total > 0) " · ${(leaving.progress * 100).toInt()}%" else "…", Icons.Rounded.SyncAlt, modifier = Modifier.weight(1f)) { Ui.over = Over.Transfers(listOf(leaving.id)) }
        else mainAction(item)?.let { a -> Btn(a.label, a.icon, modifier = Modifier.weight(1f), onClick = a.run) }
        if (item.retrying && leaving == null) Btn("", Icons.Rounded.Pause, Look.TONAL, hint = "Pause") { DownloadEngine.pause(item.id) }
        Btn("", Icons.Rounded.FolderOpen, Look.OUTLINE, hint = "Show in folder") { showInFolder(item) }
    }
    // Goes to a linked device, as long as one is there.
    if (near.isNotEmpty() && sending == null && item.status != Status.SAVING) Btn(sendTo(near), sendIcon(near), Look.TONAL, modifier = Modifier.padding(top = 10.dp).fillMaxWidth()) { Ui.over = Over.Send(listOf(item.id)) }
    val t = live?.torrent
    if (done && t?.state == "Seeding") Btn("Stop seeding · ↑ ${formatSpeed(t.uploadRate)}", Icons.Rounded.CloudOff, Look.TONAL, modifier = Modifier.padding(top = 10.dp).fillMaxWidth()) { TorrentEngine.stopSeeding(item.id) }
}

@Composable
private fun Small(text: String) = Txt(text, 13, 500, scheme.onSurfaceVariant, 18, 1)

@Composable
private fun Speed(item: DownloadItem, live: Live?) = Card {
    // What is finished has no speed any more, unless other people are getting it from here.
    val over = item.status == Status.COMPLETED && live?.torrent?.state != "Seeding"
    if (over) Txt("Speed", 16, 500, line = 24) else Row {
        Column(Modifier.weight(1f)) { Small("Speed"); Txt(formatSpeed(item.speed), 26, 700, line = 34) }
        val t = live?.torrent
        if (item.kind == Kind.TORRENT && t != null) Column(horizontalAlignment = Alignment.End) { Small("Upload"); Txt(formatSpeed(t.uploadRate), 16, 500, line = 24, numbers = true) }
    }
    if (!over) {
        SpeedGraph(live?.history.orEmpty(), Modifier.padding(top = 10.dp).fillMaxWidth().height(112.dp))
        Txt("Last minute", 12, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
    Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(6.dp)) {
        for ((label, value) in listOf("Average" to formatSpeed(item.averageSpeed), "Peak" to (live?.peakSpeed?.takeIf { it > 0 }?.let { formatSpeed(maxOf(it, item.averageSpeed)) } ?: "—"), "Active time" to formatDuration(item.activeMs / 1000)))
            Column(Modifier.weight(1f).background(scheme.surfaceContainerHigh, RoundedCornerShape(16.dp)).padding(horizontal = 10.dp, vertical = 10.dp)) {
                Fit(label, 12, 400, scheme.onSurfaceVariant); Fit(value, 14, 500)
            }
    }
}

/** One line that gets a little smaller before anything of it is left out. */
@Composable
private fun Fit(text: String, size: Int, w: Int, color: Color = Color.Unspecified) = Text(
    text, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased((size - 4).sp, size.sp, 0.5.sp),
    style = LocalTextStyle.current.copy(fontWeight = FontWeight(w), lineHeight = (size * 1.4f).sp, letterSpacing = 0.sp),
)

@Composable
private fun Tiles(item: DownloadItem, live: Live?) {
    val t = live?.torrent
    val tiles: List<Pair<String, String>> = if (item.kind == Kind.TORRENT) listOf(
        "Peers" to "${t?.peers ?: 0}",
        "Seeds" to "${t?.seeds ?: 0}",
        "Uploaded" to formatBytes(item.uploadedBytes),
        "Ratio" to if (item.downloadedBytes > 0) String.format(Locale.US, "%.2f", item.uploadedBytes.toDouble() / item.downloadedBytes) else "0.00",
        "Pieces" to if (t != null && t.numPieces > 0) "${t.pieces.count { it }} / ${t.numPieces}" else "—",
        "Availability" to if (t != null && t.availability >= 0) String.format(Locale.US, "%.2f", t.availability) else "—",
    ) else listOf(
        "Downloaded" to formatBytes(item.downloadedBytes),
        "Remaining" to if (item.totalBytes > 0) formatBytes((item.totalBytes - item.downloadedBytes).coerceAtLeast(0)) else "—",
        "Connections" to "${live?.activeConnections ?: 0} of ${item.threads}",
        if (item.kind == Kind.STREAM) "Pieces" to (if (item.pieces > 0) "${item.piecesDone} / ${item.pieces}" else "—") else "Parts" to "${item.segments.size.coerceAtLeast(1)}",
        "Resume" to if (item.resumable) "Supported" else "Not supported",
        "Time left" to (formatEta(item.totalBytes - item.downloadedBytes, item.speed)?.removeSuffix(" left") ?: "—"),
    )
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value) ->
                    Column(Modifier.weight(1f).background(scheme.surfaceContainer, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Txt(label, 13, color = scheme.onSurfaceVariant, max = 1); Txt(value, 19, 600, line = 26, max = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun Pieces(item: DownloadItem, live: Live?) = Card {
    val t = live?.torrent
    val stream = item.kind == Kind.STREAM
    val cells = if (item.kind == Kind.TORRENT) t?.let { torrentCells(it) } else if (stream) streamCells(item, live) else httpCells(item, live)
    Txt("Piece map", 16, 500, line = 24)
    Txt(
        when {
            cells == null -> if (item.kind == Kind.TORRENT) "Appears once the torrent's metadata arrives." else if (stream) "Appears once the video's list of pieces is read." else "Appears once the file size is known."
            stream -> {
                val per = maxOf(1, (item.pieces + cells.done.size - 1) / cells.done.size)
                val seconds = item.stream?.seconds?.takeIf { it > 0 && item.pieces > 0 && !item.stream.page }?.let { it * per / item.pieces * (if (item.stream.audio != null && item.stream.video != null) 2 else 1) }
                (if (per == 1) "Each square is one piece" else "Each square is $per pieces") + (seconds?.let { " (about ${formatDuration(it.toLong().coerceAtLeast(1))})" } ?: "")
            }
            item.kind == Kind.TORRENT && t != null -> {
                val per = maxOf(1, (t.numPieces + cells.done.size - 1) / cells.done.size)
                if (per == 1) "Each square is one piece (${formatBytes(t.pieceSize.toLong())})" else "Each square is $per pieces (${formatBytes(t.pieceSize.toLong() * per)})"
            }
            else -> "Each square is ${formatBytes(item.totalBytes / cells.done.size)} of the file"
        }, 13, color = scheme.onSurfaceVariant, line = 18,
    )
    if (cells != null) {
        PieceMap(cells, Modifier.padding(vertical = 12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Legend(scheme.primary, "Done"); Legend(scheme.tertiary, "Downloading"); Legend(scheme.surfaceContainerHighest, "Waiting") }
    }
}

@Composable
private fun Legend(color: Color, label: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(12.dp).background(color, RoundedCornerShape(3.dp))); Spacer(Modifier.width(6.dp)); Txt(label, 13, color = scheme.onSurfaceVariant)
}

@Composable
private fun Line(share: Float, height: Int = 4) = Box(Modifier.fillMaxWidth().height(height.dp).clip(CircleShape).background(scheme.surfaceContainerHighest)) {
    Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).fillMaxHeight().background(scheme.primary, CircleShape))
}

/** Who sends the file at the moment, and what a torrent consists of. */
@Composable
private fun Parts(item: DownloadItem, live: Live?) {
    val t = live?.torrent
    if (item.kind == Kind.TORRENT) {
        if (t != null && t.peerList.isNotEmpty()) {
            Heading("Peers · ${t.connections} connected")
            Group { t.peerList.take(MOST).forEach { p -> card { i, n -> Peer(p, i, n) } } }
        }
        if (t != null && t.files.isNotEmpty()) {
            Heading("Files · ${t.files.size}")
            Group {
                t.files.take(MOST).forEachIndexed { k, (path, size) -> card { i, n ->
                    GroupCard(i, n) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
                            Row { Txt(path.substringAfterLast('/').substringAfterLast('\\'), 14, 500, max = 2, modifier = Modifier.weight(1f).padding(end = 10.dp)); Txt(formatBytes(size), 13, 500, scheme.onSurfaceVariant) }
                            Line(if (size > 0) t.fileProgress.getOrElse(k) { 0L }.toFloat() / size else 0f)
                        }
                    }
                } }
            }
            if (t.files.size > MOST) Txt("and ${t.files.size - MOST} more", 13, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 18.dp, top = 8.dp))
        }
    } else if (item.status != Status.COMPLETED) {
        val conns = live?.connections.orEmpty()
        if (conns.isNotEmpty()) {
            Heading("Connections · ${live?.activeConnections ?: 0} active")
            Group { conns.take(MOST).forEachIndexed { k, c -> card { i, n -> Connection(k, c, i, n) } } }
        }
    }
}
private const val MOST = 60

@Composable
private fun Peer(p: PeerLive, index: Int, count: Int) = GroupCard(index, count) {
    Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.ip, maxLines = 1, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Medium))
            Txt("${p.client.ifBlank { "Unknown client" }} · has ${(p.progress * 100).toInt()}%", 13, color = scheme.onSurfaceVariant, line = 18, max = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            Txt("↓ ${formatSpeed(p.down)}", 14, 600, scheme.primary, numbers = true)
            Txt("↑ ${formatSpeed(p.up)}", 13, color = scheme.onSurfaceVariant, line = 18, numbers = true)
        }
    }
}

@Composable
private fun Connection(n: Int, c: ConnLive, index: Int, count: Int) = GroupCard(index, count) {
    val len = if (c.end >= 0) c.end - c.start + 1 else -1
    val done = len > 0 && c.done >= len
    Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(if (c.active) scheme.primary else if (done) scheme.primaryContainer else scheme.surfaceContainerHighest, CircleShape), Alignment.Center) {
            Txt("${n + 1}", 14, 600, if (c.active) scheme.onPrimary else if (done) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Row(Modifier.padding(bottom = 6.dp)) {
                Txt("${formatBytes(c.start)} – ${if (c.end >= 0) formatBytes(c.end + 1) else "end"}", 14, 500, max = 1, modifier = Modifier.weight(1f))
                Txt(if (done) "Done" else if (c.active) formatSpeed(c.speed) else "Waiting", 13, 600, if (c.active) scheme.primary else scheme.onSurfaceVariant, max = 1, numbers = true)
            }
            Line(if (len > 0) c.done.toFloat() / len else 0f)
        }
    }
}

@Composable
private fun Facts(item: DownloadItem, live: Live?) {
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
        item.checksum?.let { add(Triple("Expected ${it.substringBefore(':')}", it.substringAfter(':') + when (item.checksumOk) { true -> "  ✓ matches"; false -> "  ✗ does not match"; null -> "" }, true)) }
        if (item.kind == Kind.TORRENT) live?.torrent?.let { add(Triple("Status", it.state, false)) }
    }
    Group {
        rows.forEach { (label, value, copy) -> card { i, n ->
            GroupCard(i, n, onClick = if (copy) ({ Clip.put(value.substringBefore("  "), if ("ink" in label) "Link copied" else "Copied") }) else null) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) { Txt(label, 13, color = scheme.onSurfaceVariant, line = 18); Txt(value, 15, line = 22, max = 4) }
            }
        } }
    }
}

/** Compares the file with the checksum its website lists. */
@Composable
private fun Verify(item: DownloadItem) = Column(Modifier.fillMaxWidth().background(scheme.surfaceContainer, RoundedCornerShape(26.dp)).padding(18.dp), Arrangement.spacedBy(12.dp)) {
    val scope = rememberCoroutineScope()
    var algo by remember(item.id) { mutableStateOf(item.checksum?.substringBefore(':') ?: "SHA-256") }
    var result by remember(item.id) { mutableStateOf<String?>(null) }
    var progress by remember(item.id) { mutableFloatStateOf(-1f) }
    val expected = item.checksum?.takeIf { it.substringBefore(':') == algo }?.substringAfter(':')
    Txt("Calculate a checksum and compare it with the one the website lists, to be sure the file is complete and untouched.", color = scheme.onSurfaceVariant)
    Seg(Checksum.algorithms, Checksum.algorithms.indexOf(algo), Modifier.fillMaxWidth()) { if (progress < 0) { algo = Checksum.algorithms[it]; result = null } }
    if (progress >= 0) Line(progress, 6)
    result?.let { hash ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceContainerHigh).clickable { Clip.put(hash) }.padding(14.dp)) {
            Text(hash, style = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp))
            if (expected != null) {
                val ok = hash.equals(expected.trim(), true)
                Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Ic(if (ok) Icons.Rounded.Verified else Icons.Rounded.ErrorOutline, 22, if (ok) scheme.primary else scheme.error)
                    Txt(if (ok) "Matches the expected checksum" else "Does NOT match the expected checksum", w = 600)
                }
            } else Txt("Click to copy", 13, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
    }
    Btn(if (progress >= 0) "Calculating…" else "Calculate $algo", Icons.Rounded.Fingerprint, Look.TONAL, modifier = Modifier.fillMaxWidth(), enabled = progress < 0) {
        progress = 0f
        scope.launch {
            try {
                val hash = withContext(Dispatchers.IO) { Checksum.compute(item.file, algo) { progress = it } }
                result = hash
                if (expected != null) DownloadEngine.updateChecksum(item.id, hash.equals(expected.trim(), true))
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { com.surge.dm.engine.Notifier.say("Couldn't read the file") }
            finally { progress = -1f }
        }
    }
}
