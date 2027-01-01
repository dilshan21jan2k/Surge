@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.surge.dm.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.sp
import com.surge.dm.ui.components.groupShape
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Schedule
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Shutdown
import com.surge.dm.util.formatWhen
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.surge.dm.util.Battery
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.material3.FloatingActionButton
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surge.dm.R
import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.ui.components.GroupCard
import com.surge.dm.ui.components.PartitionBar
import com.surge.dm.ui.components.SearchPill
import com.surge.dm.ui.components.SectionHeader
import com.surge.dm.ui.components.StatusChip
import com.surge.dm.ui.components.SurgePage
import com.surge.dm.ui.components.FileTile
import com.surge.dm.ui.components.rememberPicture
import com.surge.dm.ui.components.WavyProgress
import com.surge.dm.ui.components.partsOf
import com.surge.dm.util.formatDate
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed

private enum class Filter(val label: String) {
    ALL("All"), VIDEO("Video"), MUSIC("Music"), DOCS("Documents"), APPS("Programs"),
    ARCHIVES("Archives"), TORRENTS("Torrents"), OTHER("Other");

    fun matches(item: DownloadItem): Boolean = when (this) {
        ALL -> true
        VIDEO -> item.category == Category.VIDEO
        MUSIC -> item.category == Category.MUSIC
        DOCS -> item.category == Category.DOCUMENT
        APPS -> item.category == Category.APP
        ARCHIVES -> item.category == Category.ARCHIVE
        TORRENTS -> item.kind == Kind.TORRENT
        OTHER -> item.category == Category.OTHER || item.category == Category.IMAGE
    }
}

@Composable
fun HomeScreen(
    onOpen: (Long) -> Unit, onSettings: () -> Unit, onAdd: () -> Unit, onDevices: () -> Unit = {},
    onSend: (List<Long>) -> Unit = {}, onWatch: (List<String>) -> Unit = {},
) {
    val items by DownloadStore.items.collectAsState()
    val stats by LiveStore.stats.collectAsState()
    val online by NetworkMonitor.online.collectAsState()
    val metered by NetworkMonitor.metered.collectAsState()
    val wifiOnly by Prefs.wifiOnly.flow.collectAsState()
    val waiting = !online || (wifiOnly && metered)
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    val listState = rememberLazyListState()

    val visible = items.filter {
        filter.matches(it) && (query.isBlank() || it.fileName.contains(query, true) || it.url.contains(query, true))
    }
    // The list order is the queue order: waiting downloads start from the top.
    val inProgress = visible.filter { it.status != Status.COMPLETED }.sortedWith(DownloadEngine.listOrder)
    val finished = visible.filter { it.status == Status.COMPLETED }.sortedByDescending { it.completedAt }

    // Long-press a download in progress to select it; then tap to add or remove others. Finished ones have it in their menu.
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    val chosen = selected.filterTo(mutableSetOf()) { id -> items.any { it.id == id } }
    val selecting = chosen.isNotEmpty()
    fun toggle(id: Long) { selected = if (id in chosen) chosen - id else chosen + id }
    // Downloads can go to a PC as soon as one is connected.
    val near by Link.near.collectAsState()
    val transfers = Link.transfers.collectAsState().value.filter { !it.phase.over }
    val onItsWay = transfers.filter { it.sending }.associateBy { it.itemId }
    var confirmBulkDelete by remember { mutableStateOf(false) }
    BackHandler(selecting) { selected = emptySet() }
    var askShutdown by remember { mutableStateOf(false) }
    var askUpdate by remember { mutableStateOf(false) }
    val update = updateToShow()
    // At the top of the list the card comes into view by itself, instead of waiting above the first download.
    LaunchedEffect(update != null) { if (update != null && !listState.canScrollBackward) listState.requestScrollToItem(0) }
    val ctx = LocalContext.current
    val startOn by Prefs.scheduleStart.flow.collectAsState()
    val startAt by Prefs.startAt.flow.collectAsState()
    val held = items.count { it.held && it.status == Status.PAUSED }

    // The type filters stay hidden until the list is pulled down at the top, and tuck away again on scroll.
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val filtersShown = showFilters || filter != Filter.ALL
    val pullForFilters = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y < -6f) showFilters = false
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 6f) showFilters = true
                return Offset.Zero
            }
        }
    }

    SurgePage(
        title = "Downloads",
        listState = listState,
        // With nothing to list, the free space ends at the top of the + button, so the empty
        // message sits halfway between the search bar (or the filters) and the button.
        bottomSpace = if (visible.isEmpty()) AddButtonSize + AddButtonMargin else 110.dp,
        brand = { Brand() },
        listModifier = Modifier.nestedScroll(pullForFilters),
        actions = {
            IconButton(onClick = { if (shutdownNeedsAsking()) askShutdown = true else Shutdown.now(ctx, keep = true) }) {
                Icon(Icons.Rounded.PowerSettingsNew, "Shut down")
            }
            DevicesButton(near, onDevices)
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings") }
        },
        // The search bar and the filters under it stay put; the downloads scroll beneath them.
        header = {
            SearchPill(query, { query = it }, "Search downloads", Modifier.padding(top = 8.dp, bottom = 6.dp))
            AnimatedVisibility(filtersShown, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                LazyRow(
                    contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(Filter.entries) { f ->
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = { Text(f.label) },
                            shape = CircleShape,
                        )
                    }
                }
            }
            // While downloads are selected, their actions take the place of the heading, and stay there for the finished ones too.
            if (selecting) SelectionBar(
                chosen, items, near, onDelete = { confirmBulkDelete = true }, onClear = { selected = emptySet() },
                onSend = { onSend(visible.filter { it.id in chosen && it.id !in onItsWay }.map { it.id }.ifEmpty { chosen.toList() }); selected = emptySet() },
            )
        },
        overlay = {
            AddButton(onAdd, Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = AddButtonMargin))
        },
    ) {
        if (transfers.isNotEmpty()) item(key = "transfers") { TransferBanner(transfers, Modifier.animateItem(), onWatch) }
        if (update != null) item(key = "update") { UpdateBanner(update.first, update.second, Modifier.animateItem(), onUpdate = { askUpdate = true }) }
        if (items.any { it.status.isActive }) item(key = "battery") { BatteryBanner() }
        if (waiting && items.any { it.status.isActive }) item(key = "net") {
            NetworkBanner(if (!online) "You're offline. Downloads continue when you reconnect." else "Waiting for Wi-Fi. Turn off \"Wi-Fi only\" in Settings to use mobile data.")
        }
        if (held > 0 && startOn) item(key = "held") { HeldBanner(held, startAt) }
        if (inProgress.isNotEmpty()) {
            // The heading stays pinned under the search bar while its downloads scroll beneath it (until the
            // Finished heading pushes it up).
            stickyHeader(key = "h-progress") {
                if (!selecting) SectionHeader("In progress", Modifier.background(MaterialTheme.colorScheme.background))
            }
            itemsIndexed(inProgress, key = { _, it -> it.id }) { i, item ->
                DownloadCard(
                    item, stats[item.id], waiting, i, inProgress.size, onOpen, Modifier.animateItem(),
                    selected = item.id in chosen, selecting = selecting,
                    onSelect = { toggle(item.id) }, sending = onItsWay[item.id], near = near, onSend = { onSend(listOf(item.id)) }, onWatch = onWatch,
                )
            }
        }
        if (finished.isNotEmpty()) {
            stickyHeader(key = "h-finished") {
                SectionHeader("Finished", Modifier.background(MaterialTheme.colorScheme.background)) {
                    TextButton(onClick = { DownloadStore.removeCompleted { DownloadEngine.isLent(it.id) } }) { Text("Clear list") }
                }
            }
            itemsIndexed(finished, key = { _, it -> it.id }) { i, item ->
                DownloadCard(
                    item, stats[item.id], waiting, i, finished.size, onOpen, Modifier.animateItem(),
                    selected = item.id in chosen, selecting = selecting,
                    onSelect = { toggle(item.id) }, sending = onItsWay[item.id], near = near, onSend = { onSend(listOf(item.id)) }, onWatch = onWatch,
                )
            }
        }
        if (visible.isEmpty()) item(key = "empty") {
            // Fill the space between the search bar (and filters) and the + button, and sit in its middle.
            val density = LocalDensity.current
            val space by remember {
                derivedStateOf {
                    val info = listState.layoutInfo
                    val me = info.visibleItemsInfo.firstOrNull { it.key == "empty" } ?: return@derivedStateOf 0
                    (info.viewportEndOffset - info.afterContentPadding - me.offset).coerceAtLeast(0)
                }
            }
            Box(
                Modifier.fillMaxWidth().heightIn(min = with(density) { space.toDp() }),
                contentAlignment = Alignment.Center,
            ) { EmptyState(items.isEmpty()) }
        }
    }
    if (askUpdate) UpdateDialog(onDismiss = { askUpdate = false })
    if (askShutdown) ShutdownDialog(onDismiss = { askShutdown = false })
    if (confirmBulkDelete) {
        DeleteManyDialog(
            items.filter { it.id in chosen },
            onDismiss = { confirmBulkDelete = false },
            onDeleted = { selected = emptySet() },
        )
    }
}

/**
 * Above the list while downloads are selected: on the left a button to clear the selection and how many are
 * selected; on the right, delete them, send them to a connected device, or move them up or down in the queue.
 */
@Composable
private fun SelectionBar(ids: Set<Long>, items: List<DownloadItem>, near: List<Device>, onDelete: () -> Unit, onClear: () -> Unit, onSend: () -> Unit) {
    val canUp = remember(ids, items) { DownloadEngine.canMove(ids, up = true) }
    val canDown = remember(ids, items) { DownloadEngine.canMove(ids, up = false) }
    val haptic = LocalHapticFeedback.current
    val tonal = ButtonDefaults.filledTonalButtonColors()
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClear) { Icon(Icons.Rounded.Close, "Clear selection") }
        Spacer(Modifier.width(4.dp))
        BoxWithConstraints(Modifier.weight(1f)) {
            // On a narrow screen only the number has room.
            val style = MaterialTheme.typography.titleMedium
            val measurer = rememberTextMeasurer()
            val text = "${ids.size} selected"
            val fits = remember(text, style, constraints.maxWidth) { measurer.measure(text, style, maxLines = 1).size.width <= constraints.maxWidth }
            Text(
                if (fits) text else "${ids.size}", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                modifier = Modifier.semantics { contentDescription = text },
            )
        }
        FilledTonalIconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, "Delete") }
        if (near.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            FilledTonalIconButton(onClick = onSend) { Icon(deviceIcon(near), sendTo(near)) }
        }
        Spacer(Modifier.width(8.dp))
        SplitButtonLayout(
            leadingButton = {
                SplitButtonDefaults.LeadingButton(
                    onClick = { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); DownloadEngine.move(ids, up = true) },
                    enabled = canUp,
                    colors = tonal,
                ) { Icon(Icons.Rounded.ArrowUpward, "Move up in the queue", Modifier.size(20.dp)) }
            },
            trailingButton = {
                SplitButtonDefaults.TrailingButton(
                    onClick = { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); DownloadEngine.move(ids, up = false) },
                    enabled = canDown,
                    colors = tonal,
                ) { Icon(Icons.Rounded.ArrowDownward, "Move down in the queue", Modifier.size(20.dp)) }
            },
        )
    }
}

/** Downloads kept at the last shutdown wait for the scheduled start; they can also start right away. */
@Composable
private fun HeldBanner(count: Int, startAt: Int) {
    val ctx = LocalContext.current
    val next = remember(startAt) { Scheduler.nextStart() }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(Modifier.padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(14.dp))
            Text(
                (if (count == 1) "1 download continues " else "$count downloads continue ") +
                    (next?.let { formatWhen(ctx, it) } ?: "later"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { DownloadEngine.resumeHeld() }) { Text("Start now") }
        }
    }
}

/**
 * Shown while something downloads and Android may still pause Surge with the screen off. One tap asks to leave
 * Surge out of battery optimization; "Not now" hides it for good (it stays in Settings › Downloads).
 */
@Composable
private fun BatteryBanner() {
    val ctx = LocalContext.current
    val dismissed by Prefs.batteryHintDismissed.flow.collectAsState()
    var exempt by remember { mutableStateOf(Battery.isExempt(ctx) && !Battery.isRestricted(ctx)) }
    LifecycleResumeEffect(Unit) {
        exempt = Battery.isExempt(ctx) && !Battery.isRestricted(ctx)
        onPauseOrDispose { }
    }
    AnimatedVisibility(!exempt && !dismissed, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        ) {
            Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.BatteryChargingFull, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Keep downloading with the screen off", style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Battery optimization can pause downloads overnight. Allow Surge to run in the background.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { Prefs.batteryHintDismissed.set(true) }) { Text("Not now") }
                    TextButton(onClick = { Battery.request(ctx) }) { Text("Allow") }
                }
            }
        }
    }
}

@Composable
private fun NetworkBanner(text: String) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WifiOff, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.width(14.dp))
            Text(text, color = MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun DownloadCard(
    item: DownloadItem,
    live: Live?,
    waiting: Boolean,
    index: Int,
    count: Int,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selecting: Boolean = false,
    /** Long-press selects downloads in progress. Finished ones open their menu instead, which has it too. */
    onSelect: () -> Unit,
    /** Its transfer to another device. */
    sending: Transfer? = null,
    near: List<Device> = emptyList(),
    onSend: () -> Unit = {},
    onWatch: (List<String>) -> Unit = {},
) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    // Until it's its turn, it goes on downloading.
    val leaving = sending != null && (sending.phase != Phase.WAITING || sending.lost)
    val look = if (sending != null && leaving) StatusLook("Sending to ${Link.nameOf(sending.device)}", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary) else statusLook(item, live, waiting)
    val moving = item.status == Status.DOWNLOADING
    val canSend = near.isNotEmpty() && sending == null && item.status != Status.SAVING
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val swipe = rememberSwipeToDismissBoxState()
    // A card that is drawn anew while it slides back, as one that downloads is all the time, reports its slide again.
    var slidingBack by remember { mutableStateOf(false) }
    fun slideBack() { slidingBack = true; scope.launch { try { swipe.reset() } finally { slidingBack = false } } }
    val shape = groupShape(index, count)
    val gap = if (index == count - 1) 0.dp else 3.dp
    val cardColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        label = "selected",
    )

    Box(modifier) {
        // Swipe left to delete (asks first, like the Delete menu item), and right to send it to a connected PC.
        SwipeToDismissBox(
            state = swipe,
            backgroundContent = {
                if (swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                    Box(
                        Modifier.fillMaxSize().padding(bottom = gap).clip(shape).background(MaterialTheme.colorScheme.errorContainer),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Icon(Icons.Rounded.Delete, "Delete", Modifier.padding(end = 28.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
                    }
                } else if (swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd && near.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxSize().padding(bottom = gap).clip(shape).background(MaterialTheme.colorScheme.primaryContainer).padding(start = 28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(deviceIcon(near), sendTo(near), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.width(14.dp))
                        Text(sendTo(near), color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.titleSmall)
                    }
                }
            },
            enableDismissFromStartToEnd = canSend,
            enableDismissFromEndToStart = !leaving,
            gesturesEnabled = !selecting,
            onDismiss = { to ->
                if (!slidingBack) when (to) {
                    SwipeToDismissBoxValue.StartToEnd -> { slideBack(); onSend() }
                    SwipeToDismissBoxValue.EndToStart -> confirmDelete = true
                    SwipeToDismissBoxValue.Settled -> Unit
                }
            },
        ) {
        GroupCard(
            index, count,
            color = cardColor,
            onClick = { if (selecting) onSelect() else onOpen(item.id) },
            onLongClick = {
                if (selecting || item.status != Status.COMPLETED) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSelect()
                } else menu = true
            },
        ) {
            // This order, because the change of size cuts off what is outside: the sign on the picture sticks out a little.
            Column(Modifier.animateContentSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Crossfade(selected, label = "tile") { on ->
                        if (on) {
                            Box(
                                Modifier.size(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary) }
                        } else FileTile(item.category, rememberPicture(item), 52.dp, failed = item.status == Status.FAILED)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.fileName.ifBlank { item.url },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (look != null) {
                                StatusChip(look.text, look.container, look.content)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                if (item.status == Status.COMPLETED) "${progressLine(item)} · ${formatDate(item.completedAt)}"
                                else item.host,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        sending != null && leaving -> FilledTonalIconButton(onClick = { onWatch(listOf(sending.id)) }) {
                            Icon(Icons.Rounded.SyncAlt, "Show how it's sent")
                        }
                        item.status == Status.SAVING -> Unit
                        item.status.isActive -> FilledTonalIconButton(onClick = { DownloadEngine.pause(item.id) }) {
                            Icon(Icons.Rounded.Pause, "Pause")
                        }
                        item.status == Status.PAUSED -> FilledIconButton(onClick = { DownloadEngine.resume(item.id) }) {
                            Icon(Icons.Rounded.PlayArrow, "Resume")
                        }
                        item.status == Status.FAILED -> FilledTonalIconButton(onClick = { DownloadEngine.resume(item.id) }) {
                            Icon(Icons.Rounded.Refresh, "Retry")
                        }
                        else -> FilledTonalIconButton(onClick = { openDownload(ctx, item) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open")
                        }
                    }
                }
                if (item.status != Status.COMPLETED) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        progressLine(if (leaving) item.copy(held = false) else item),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (item.status == Status.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(10.dp))
                    val parts = partsOf(item, live)
                    when {
                        item.status == Status.FAILED -> Unit
                        item.status == Status.QUEUED && item.downloadedBytes == 0L -> Unit
                        parts.size > 1 -> PartitionBar(parts, moving)
                        item.status == Status.CONNECTING || item.status == Status.SAVING ||
                            (moving && item.totalBytes <= 0) -> WavyProgress(null, true)
                        else -> WavyProgress(item.progress, moving)
                    }
                }
            }
        }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Details") }, leadingIcon = { Icon(Icons.Rounded.Info, null) },
                onClick = { menu = false; onOpen(item.id) })
            DropdownMenuItem(text = { Text("Select") }, leadingIcon = { Icon(Icons.Rounded.CheckCircle, null) },
                onClick = { menu = false; onSelect() })
            if (canSend) DropdownMenuItem(text = { Text(sendTo(near)) }, leadingIcon = { Icon(deviceIcon(near), null) },
                onClick = { menu = false; onSend() })
            if (item.status == Status.COMPLETED) {
                DropdownMenuItem(text = { Text("Open") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                    onClick = { menu = false; openDownload(ctx, item) })
                if (item.file.isFile) DropdownMenuItem(text = { Text("Share") }, leadingIcon = { Icon(Icons.Rounded.Share, null) },
                    onClick = { menu = false; shareDownload(ctx, item) })
            }
            DropdownMenuItem(text = { Text("Show in folder") }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) },
                onClick = { menu = false; showInFolder(ctx, item.dir) })
            if (item.url.isNotBlank()) DropdownMenuItem(text = { Text("Copy link") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                onClick = { menu = false; copyText(ctx, "link", item.url) })
            DropdownMenuItem(text = { Text("Download again") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                onClick = { menu = false; if (losesData(item)) confirmRestart = true else DownloadEngine.restart(item.id) })
            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                onClick = { menu = false; confirmDelete = true })
        }
    }
    if (confirmRestart) StartOverDialog(item, onDismiss = { confirmRestart = false })
    if (confirmDelete) DeleteDialog(item, onDismiss = { confirmDelete = false; slideBack() })
}

private fun sendTo(near: List<Device>) = "Send to " + (near.singleOrNull()?.name ?: "another device")

/** The dot of a connected device: green in every theme, the same as in Surge for Windows. */
private fun connectedGreen(dark: Boolean) = if (dark) Color(0xFF5FD584) else Color(0xFF1E9E4A)

/** Between "Shut down" and "Settings": connects another device, and shows with a dot that one is connected. */
@Composable
private fun DevicesButton(near: List<Device>, onClick: () -> Unit) {
    val s = MaterialTheme.colorScheme
    IconButton(onClick = onClick) {
        Box {
            Icon(Icons.Rounded.Devices, if (near.isEmpty()) "Connect a device" else "Connected with ${near.joinToString { it.name }}", tint = if (near.isEmpty()) LocalContentColor.current else s.primary)
            if (near.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).offset(3.dp, (-2).dp).size(11.dp).clip(CircleShape).background(s.background).padding(2.dp).clip(CircleShape).background(connectedGreen(s.background.luminance() < 0.5f)))
        }
    }
}

@Composable
private fun EmptyState(nothingAtAll: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(104.dp).clip(RoundedCornerShape(36.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_surge), null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(22.dp))
        Text(if (nothingAtAll) "No downloads yet" else "Nothing here", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            if (nothingAtAll) "Tap + to add a link, a magnet link or a .torrent file. You can also share links to Surge from any app."
            else "No downloads match.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** The app's download glyph and its name, top left of the home page. */
@Composable
private fun Brand() {
    Text(
        "Surge",
        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp),
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp),
    )
}

private val AddButtonSize = 76.dp
private val AddButtonMargin = 16.dp

@Composable
private fun AddButton(onAdd: () -> Unit, modifier: Modifier = Modifier) {
    FloatingActionButton(
        onClick = onAdd,
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier.size(AddButtonSize),
    ) {
        Icon(Icons.Rounded.Add, "New download", Modifier.size(34.dp))
    }
}
