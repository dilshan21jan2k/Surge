package com.surge.dm.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Live
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.ui.components.*
import com.surge.dm.util.Reports
import com.surge.dm.util.formatDate
import com.surge.dm.util.formatWhen

/** The downloads shown now, in the order of the list. */
class Shown(items: List<DownloadItem>, type: Type, query: String) {
    private val all = items.filter { type.matches(it) && (query.isBlank() || it.fileName.contains(query.trim(), true) || it.url.contains(query.trim(), true)) }
    /** The order of the list is the order of the queue: waiting downloads start from the top. */
    val running = all.filter { it.status != Status.COMPLETED }.sortedWith(DownloadEngine.listOrder)
    val finished = all.filter { it.status == Status.COMPLETED }.sortedByDescending { it.completedAt }
    val ids = (running + finished).map { it.id }
}
fun shownNow() = Shown(DownloadStore.items.value, Ui.type, Ui.query)

@Composable
fun Downloads(modifier: Modifier = Modifier) = Steps({ if (it < 720.dp) 0 else if (it < 1020.dp) 1 else 2 }, modifier) { step ->
    val items by DownloadStore.items.collectAsState()
    val stats by LiveStore.stats.collectAsState()
    val online by NetworkMonitor.online.collectAsState()
    val metered by NetworkMonitor.metered.collectAsState()
    val pauseOnMetered by Prefs.wifiOnly.flow.collectAsState()
    val startOn by Prefs.scheduleStart.flow.collectAsState()
    val waiting = !online || (pauseOnMetered && metered)
    val shown = Shown(items, Ui.type, Ui.query)
    val chosen = Ui.selected.filterTo(mutableSetOf()) { id -> id in shown.ids }
    val held = items.count { it.held && it.status == Status.PAUSED }
    val state = rememberLazyListState()
    // Rows only travel when their order changes. When the list gets another width they follow at once, or they'd cover the headings for a moment.
    var settled by remember { mutableStateOf(shown.ids) }
    LaunchedEffect(shown.ids) { delay(700); settled = shown.ids }
    val travel = if (settled != shown.ids) spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold) else null

    val way = onItsWay()
    Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 4.dp, top = if (step == 0) 6.dp else 10.dp)) {
      TransferBanner()
      if (shown.ids.isEmpty()) { Nothing(items.isEmpty()); return@Column }
      if (step > 0) Heads(step)
      Scroller(Modifier.weight(1f).fillMaxWidth(), state, PaddingValues(bottom = BELOW_LIST, end = 12.dp)) {
        if (waiting && items.any { it.status.isActive }) item("net") {
            Banner(Icons.Rounded.WifiOff, if (!online) "You're offline. Downloads continue when you reconnect." else "This connection is metered. Downloads wait, as set in Settings › Network.", scheme.tertiaryContainer, scheme.onTertiaryContainer)
        }
        if (held > 0 && startOn) item("held") {
            val next = remember { Scheduler.nextStart() }
            Banner(Icons.Rounded.Schedule, (if (held == 1) "1 download continues " else "$held downloads continue ") + (next?.let { formatWhen(null, it) } ?: "later"), scheme.secondaryContainer, scheme.onSecondaryContainer) {
                TextBtn("Start now") { DownloadEngine.resumeHeld() }
            }
        }
        if (shown.running.isNotEmpty()) {
            // The heading stays in place while its downloads scroll beneath it. While some are selected, their actions take its place.
            stickyHeader("h-running") {
                if (chosen.isNotEmpty()) SelectionBar(chosen, items) else Section("In progress") {
                    if (shown.running.any { it.status.isActive }) TextBtn("Pause all") { DownloadEngine.pauseAll() } else TextBtn("Resume all") { DownloadEngine.resumeAll() }
                }
            }
            itemsIndexed(shown.running, { _, it -> it.id }) { i, item -> Row(item, stats[item.id], waiting, i, shown.running.size, step, item.id in chosen, shown.ids, way[item.id], Modifier.animateItem(placementSpec = travel)) }
        } else if (chosen.isNotEmpty()) stickyHeader("h-selected") { SelectionBar(chosen, items) }
        if (shown.finished.isNotEmpty()) {
            stickyHeader("h-finished") {
                Section("Finished") { TextBtn("Clear list") { DownloadStore.removeCompleted { DownloadEngine.isLent(it.id) }; Notifier.say("Finished downloads cleared from the list") } }
            }
            itemsIndexed(shown.finished, { _, it -> it.id }) { i, item -> Row(item, stats[item.id], waiting, i, shown.finished.size, step, item.id in chosen, shown.ids, way[item.id], Modifier.animateItem(placementSpec = travel)) }
        }
      }
    }
}

// ── Columns ──

/** Between two columns. */
private val GAP = 22.dp
/** What of a row isn't a column: its edges, the picture, the button. */
private val FIXED = 16.dp + 48.dp + 16.dp + GAP + GAP + 42.dp + 16.dp
private val NAME = 200.dp

@Composable
private fun Modifier.progress(step: Int) = column(Columns.progress, { (FIXED + NAME).roundToPx() + if (step == 2) GAP.roundToPx() + Columns.added.now else 0 }) { Columns.row }
@Composable
private fun Modifier.added() = column(Columns.added, { (FIXED + NAME + GAP + Columns.progress.least).roundToPx() }) { Columns.row }

/** The names of the columns, with the lines between them that make one wider and the other one narrower. */
@Composable
private fun Heads(step: Int) = Row(
    Modifier.fillMaxWidth().padding(end = 12.dp).layout { m, c -> Columns.row = c.maxWidth; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) } }.height(30.dp).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val grip = Modifier.width(GAP).fillMaxHeight()
    // The one that decides first, though it stands further right.
    Head("Name", Modifier.weight(1f))
    Grip(Columns.progress, "Width of the column Progress", grip, 18.dp)
    Head("Progress", Modifier.progress(step))
    if (step == 2) {
        val p = Columns.progress; val a = Columns.added
        val both = remember { IntArray(2) }
        val least = with(androidx.compose.ui.platform.LocalDensity.current) { intArrayOf(p.least.roundToPx(), a.least.roundToPx()) }
        Grip("Width of the column Added", { p.start(); a.start(); both[0] = p.now; both[1] = a.now }, { by ->
            val d = by.coerceIn(minOf(0f, (least[0] - both[0]).toFloat()), maxOf(0f, (both[1] - least[1]).toFloat()))
            p.drag(d); a.drag(-d)
        }, { a.done(); p.done() }, { p.reset(); a.reset() }, grip, 18.dp)
        Head("Added", Modifier.added())
    }
    Spacer(Modifier.width(GAP + 42.dp))
}
@Composable
private fun Head(text: String, modifier: Modifier) = Txt(text, 13, 500, scheme.onSurfaceVariant, max = 1, modifier = modifier)

@Composable
private fun Section(title: String, action: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().background(scheme.background).heightIn(min = 50.dp).padding(start = 8.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically,
) { Txt(title, 16, 600, line = 24, modifier = Modifier.weight(1f)); action() }

@Composable
private fun Banner(icon: ImageVector, text: String, back: Color, front: Color, action: @Composable () -> Unit = {}) = Row(
    Modifier.padding(bottom = 6.dp).fillMaxWidth().background(back, RoundedCornerShape(24.dp)).heightIn(min = 56.dp).padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
) { Ic(icon, 24, front); Txt(text, 14, color = front, modifier = Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)); action() }

/** While downloads are selected: how many, delete them, or move them up or down in the queue. */
@Composable
private fun SelectionBar(ids: Set<Long>, items: List<DownloadItem>) = Row(
    Modifier.fillMaxWidth().background(scheme.background).padding(top = 2.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val queue = remember(ids, items) { ids.filterTo(mutableSetOf()) { id -> items.any { it.id == id && it.status != Status.COMPLETED } } }
    IconBtn(Icons.Rounded.Close, "Clear selection") { Ui.selected = emptySet() }
    Txt("${ids.size} selected", 16, 600, scheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(start = 6.dp))
    IconBtn(Icons.Rounded.Delete, "Delete", Look.TONAL) { Ui.over = Over.Delete(ids) }
    val near by Link.near.collectAsState()
    if (near.isNotEmpty()) {
        Spacer(Modifier.width(8.dp))
        val can = remember(ids, items, Link.transfers.collectAsState().value) { sendable(ids) }
        // In the order of the list, which is the order of the queue.
        IconBtn(Icons.Rounded.Devices, sendTo(near), Look.TONAL, enabled = can.isNotEmpty()) { Ui.over = Over.Send(shownNow().ids.filter { it in can }.ifEmpty { can }) }
    }
    Spacer(Modifier.width(8.dp))
    IconBtn(Icons.Rounded.ArrowUpward, "Move up in the queue", Look.TONAL, 40.dp, 22, enabled = queue.isNotEmpty() && DownloadEngine.canMove(queue, true), shape = RoundedCornerShape(20.dp, 5.dp, 5.dp, 20.dp)) { DownloadEngine.move(queue, true) }
    Spacer(Modifier.width(2.dp))
    IconBtn(Icons.Rounded.ArrowDownward, "Move down in the queue", Look.TONAL, 40.dp, 22, enabled = queue.isNotEmpty() && DownloadEngine.canMove(queue, false), shape = RoundedCornerShape(5.dp, 20.dp, 20.dp, 5.dp)) { DownloadEngine.move(queue, false) }
}

fun toggleSelected(id: Long) { Ui.selected = if (id in Ui.selected) Ui.selected - id else Ui.selected + id }

@Composable
private fun Row(item: DownloadItem, live: Live?, waiting: Boolean, index: Int, count: Int, step: Int, selected: Boolean, order: List<Long>, sending: Transfer?, modifier: Modifier) {
    val leaving = sending?.takeIf { it.leaves }
    val look = if (leaving != null) sendingLook(leaving) else statusLook(item, live, waiting)
    val done = item.status == Status.COMPLETED
    val wide = step > 0
    val current = Ui.details == item.id
    val keys = LocalWindowInfo.current
    val order by rememberUpdatedState(order)
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    var clicked by remember { mutableLongStateOf(0L) }
    val back by animateColorAsState(if (selected) scheme.secondaryContainer else if (current) scheme.surfaceContainerHighest else scheme.surfaceContainer, label = "row")
    val track = if (current || selected) scheme.surfaceContainerLow else scheme.surfaceContainerHighest

    Box(modifier.padding(bottom = if (index == count - 1) 0.dp else 3.dp)) {
        Column(
            Modifier.fillMaxWidth().clip(groupShape(index, count)).background(back).rightClick(item.id) { menuAt = it }
                .clickable(role = Role.Button) {
                    val m = keys.keyboardModifiers
                    val now = System.currentTimeMillis()
                    when {
                        m.isShiftPressed -> {
                            val from = order.indexOf(Ui.selected.lastOrNull { it in order } ?: Ui.details ?: item.id).coerceAtLeast(0); val to = order.indexOf(item.id)
                            Ui.selected = Ui.selected + order.subList(minOf(from, to), maxOf(from, to) + 1)
                        }
                        m.isCtrlPressed || Ui.selected.isNotEmpty() -> toggleSelected(item.id)
                        // The second click of two: opens the file. The first one has already shown or hidden the details.
                        now - clicked < 400 && done -> { openDownload(item); Ui.details = item.id }
                        else -> Ui.details = if (current) null else item.id
                    }
                    clicked = now
                }.semantics { this.selected = selected }.padding(horizontal = 16.dp, vertical = 13.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tile(item, selected)
                Column(Modifier.weight(1f).padding(start = 16.dp, end = if (wide) 0.dp else 16.dp)) {
                    Txt(item.fileName.ifBlank { item.url }, 15, 500, line = 22, max = 1)
                    Row(Modifier.padding(top = 3.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        if (look != null) StatusChip(look.text, if (current && leaving == null && item.status == Status.PAUSED) scheme.surfaceContainerLow else look.container, look.content)
                        Txt(if (done && !wide) "${progressLine(item)} · ${formatDate(item.completedAt)}" else item.host, 13, color = scheme.onSurfaceVariant, line = 18, max = 1)
                    }
                }
                if (wide) {
                    Spacer(Modifier.width(GAP))
                    Box(Modifier.progress(step)) {
                        if (leaving != null) Leaving(leaving, track) else if (!done) Progress(item, live, track) else Column {
                            Txt(progressLine(item), 14, line = 20, max = 1); Txt("Finished ${formatDate(item.completedAt)}", 13, color = scheme.onSurfaceVariant, line = 18, max = 1)
                        }
                    }
                    Spacer(Modifier.width(GAP))
                }
                if (step == 2) { Txt(formatDate(item.createdAt), 13, color = scheme.onSurfaceVariant, line = 18, max = 2, modifier = Modifier.added()); Spacer(Modifier.width(GAP)) }
                MainButton(item, selected, leaving)
            }
            if (!wide && (!done || leaving != null)) Box(Modifier.padding(top = 11.dp)) { if (leaving != null) Leaving(leaving, track) else Progress(item, live, track) }
        }
        RowMenu(item, menuAt != null, menuAt) { menuAt = null }
    }
}

/** The picture of the file. With the mouse on it, it becomes the box to select it. */
@Composable
private fun Tile(item: DownloadItem, selected: Boolean) {
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    Hint("Select") {
        Box(Modifier.size(48.dp).hoverable(touch).clickable(touch, null, role = Role.Checkbox) { toggleSelected(item.id) }, Alignment.Center) {
            // The sign of its kind stands out a little, and whatever fades is cut at its edges: so there is room around it.
            Crossfade(if (selected) 2 else if (hovered) 1 else 0, Modifier.requiredSize(48.dp + SIGN * 2), label = "tile") { s -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                when (s) {
                    0 -> FileTile(item.category, rememberPicture(item), 48.dp, item.status == Status.FAILED)
                    else -> Box(Modifier.size(48.dp).background(if (s == 2) scheme.primary else scheme.outline, CircleShape).padding(if (s == 2) 0.dp else 2.dp).background(if (s == 2) scheme.primary else scheme.surfaceContainerHighest, CircleShape), Alignment.Center) {
                        Ic(Icons.Rounded.Check, 24, if (s == 2) scheme.onPrimary else scheme.onSurfaceVariant)
                    }
                }
            } }
            if (hovered) Box(Modifier.matchParentSize().clip(CircleShape).indication(touch, androidx.compose.material3.ripple()))
        }
    }
}

@Composable
private fun Progress(item: DownloadItem, live: Live?, track: Color) = Column {
    val failed = item.status == Status.FAILED
    val short = shortProgressLine(item)
    val text: @Composable (String, Int) -> Unit = { t, lines -> Txt(t, 13, color = if (failed) scheme.error else scheme.onSurfaceVariant, line = 18, max = lines, numbers = true) }
    if (short == null) text(progressLine(item), 2)
    // One line in every width, so the rows don't jump while a column or the window is made narrower.
    else Layout({ text(progressLine(item), 1); text(short, 1) }) { m, c ->
        val p = (if (m[0].maxIntrinsicWidth(c.maxHeight) <= c.maxWidth) m[0] else m[1]).measure(c.copy(minWidth = 0))
        layout(p.width, p.height) { p.place(0, 0) }
    }
    if (failed || item.status == Status.QUEUED && item.downloadedBytes == 0L) return@Column
    Spacer(Modifier.height(8.dp))
    val moving = item.status == Status.DOWNLOADING
    val parts = partsOf(item, live)
    when {
        parts.size > 1 -> PartitionBar(parts, moving, track = track)
        item.status == Status.CONNECTING || item.status == Status.SAVING || moving && item.totalBytes <= 0 -> WavyProgress(null, true, track = track)
        else -> WavyProgress(item.progress, moving, track = track)
    }
}

/** The same while it goes to another device. */
@Composable
private fun Leaving(t: Transfer, track: Color) = Column {
    Txt(transferLine(t), 13, color = scheme.onSurfaceVariant, line = 18, max = 1, numbers = true)
    Spacer(Modifier.height(8.dp))
    WavyProgress(waveOf(t), t.phase == Phase.MOVING, track = track)
}
@Composable
fun sendingLook(t: Transfer) = StatusLook("Sending to ${Link.nameOf(t.device)}", scheme.primary, scheme.onPrimary)

/** What the button of a download does. */
class MainAction(val icon: ImageVector, val label: String, val look: Look, val run: () -> Unit)
fun mainAction(item: DownloadItem): MainAction? = when {
    item.status == Status.SAVING -> null
    item.retrying -> MainAction(Icons.Rounded.Refresh, "Retry now", Look.TONAL) { DownloadEngine.resume(item.id) }
    item.status.isActive -> MainAction(Icons.Rounded.Pause, "Pause", Look.TONAL) { DownloadEngine.pause(item.id) }
    item.status == Status.PAUSED -> MainAction(Icons.Rounded.PlayArrow, "Resume", Look.FILLED) { DownloadEngine.resume(item.id) }
    item.status == Status.FAILED -> MainAction(Icons.Rounded.Refresh, "Retry", Look.TONAL) { DownloadEngine.resume(item.id) }
    else -> MainAction(Icons.AutoMirrored.Rounded.OpenInNew, "Open", Look.TONAL) { openDownload(item) }
}

@Composable
private fun MainButton(item: DownloadItem, selected: Boolean, leaving: Transfer?) {
    if (leaving != null) return IconBtn(Icons.Rounded.SyncAlt, "Show how it's sent", Look.TONAL, color = if (selected) scheme.surfaceContainerLow else null) { Ui.over = Over.Transfers(listOf(leaving.id)) }
    val a = mainAction(item) ?: return Spacer(Modifier.size(42.dp))
    IconBtn(a.icon, a.label, a.look, color = if (selected && a.look == Look.TONAL) scheme.surfaceContainerLow else null, onClick = a.run)
}

@Composable
fun RowMenu(item: DownloadItem, open: Boolean, at: Offset? = null, inList: Boolean = true, onClose: () -> Unit) = Menu(open, onClose, at, end = at == null) {
    val near by Link.near.collectAsState()
    val sending = onItsWay()[item.id]
    if (sending != null) MenuItem("Show how it's sent", Icons.Rounded.SyncAlt) { Ui.over = Over.Transfers(listOf(sending.id)) }
    if (inList && sending?.leaves != true) mainAction(item)?.let { a -> MenuItem(a.label, a.icon) { a.run() } }
    if (near.isNotEmpty() && sending == null && item.status != Status.SAVING) MenuItem(sendTo(near), sendIcon(near)) { Ui.over = Over.Send(listOf(item.id)) }
    if (item.retrying && sending?.leaves != true) MenuItem("Pause", Icons.Rounded.Pause) { DownloadEngine.pause(item.id) }
    if (inList) MenuItem("Details", Icons.Rounded.Info) { Ui.details = item.id }
    MenuItem("Show in folder", Icons.Rounded.FolderOpen) { showInFolder(item) }
    if (item.url.isNotBlank()) MenuItem("Copy link", Icons.Rounded.ContentCopy) { Clip.put(item.url, "Link copied") }
    if (Thumbs.canSave(item) && rememberPicture(item) != null) MenuItem("Save picture", Icons.Rounded.Image) { savePicture(item) }
    if (sending?.leaves != true) MenuItem("Download again", Icons.Rounded.Refresh) { downloadAgain(item) }
    if (item.status == Status.FAILED) MenuItem("Report problem", Icons.Rounded.BugReport) { openLink(Reports.failed(item)) }
    MenuLine()
    if (inList) MenuItem(if (item.id in Ui.selected) "Don't select" else "Select", Icons.Rounded.Check) { toggleSelected(item.id) }
    MenuItem("Delete", Icons.Rounded.Delete) { Ui.over = Over.Delete(setOf(item.id)) }
}

@Composable
private fun Nothing(atAll: Boolean) = Column(Modifier.fillMaxSize().padding(24.dp).padding(bottom = 40.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Box(Modifier.size(104.dp).background(scheme.secondaryContainer, RoundedCornerShape(36.dp)), Alignment.Center) { Ic(Glyphs.Surge, 52, scheme.onSecondaryContainer) }
    Txt(if (atAll) "No downloads yet" else "Nothing here", 22, 600, line = 28, modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
    Txt(
        if (atAll) "Press New download, paste a link with Ctrl+V, or drop a link or a .torrent file here." else "No downloads match.",
        color = scheme.onSurfaceVariant, line = 20, align = TextAlign.Center, modifier = Modifier.widthIn(max = 380.dp),
    )
}
