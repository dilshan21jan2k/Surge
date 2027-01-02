@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.surge.dm.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.surge.dm.R
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.ui.components.GroupCard
import com.surge.dm.ui.components.SectionHeader
import com.surge.dm.ui.components.SettingsRow
import com.surge.dm.ui.components.StatusChip
import com.surge.dm.ui.components.WavyProgress
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------- parts

internal fun deviceIcon(d: Device?): ImageVector = if (d?.isPc == false) Icons.Rounded.Smartphone else Icons.Rounded.Computer
/** For sending: the icon of the one that's connected, or that of connected devices if there are several. */
internal fun deviceIcon(near: List<Device>): ImageVector = if (near.size > 1) Icons.Rounded.Devices else deviceIcon(near.firstOrNull())

@Composable
private fun Tile(icon: ImageVector, size: Dp = 56.dp) = Box(
    Modifier.size(size).clip(RoundedCornerShape(size * 0.32f)).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center,
) { Icon(icon, null, Modifier.size(size * 0.46f), MaterialTheme.colorScheme.onPrimaryContainer) }

@Composable
private fun Small(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Head(text: String) =
    Text(text, Modifier.padding(start = 4.dp, top = 20.dp, bottom = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
private fun Top(icon: ImageVector, title: String, text: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Tile(icon)
    Spacer(Modifier.width(16.dp))
    Column {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Choice(icon: ImageVector, title: String, text: String?, chosen: Boolean, i: Int, n: Int, onClick: () -> Unit) =
    GroupCard(i, n, color = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, onClick = onClick) {
        Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                if (text != null) { Spacer(Modifier.height(2.dp)); Small(text) }
            }
            RadioButton(chosen, onClick)
        }
    }

@Composable
private fun Sheet(onDismiss: () -> Unit, preview: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp).animateContentSize(), content = content)
    }
    if (preview) Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) { Box(Modifier.padding(top = 24.dp)) { body() } }
    else ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) { body() }
}

// ---------------------------------------------------------------------- sending

/** What there is to choose for these downloads. */
internal class Sendable(items: List<DownloadItem>) {
    val one = items.singleOrNull()
    val finished = items.filter { it.status == Status.COMPLETED }
    /** Something of these is here and can be used on the other side. */
    private val begun = items.filter { it.status != Status.COMPLETED && it.downloadedBytes > 0 && (it.kind != Kind.HTTP || it.resumable) }
    val here = finished.sumOf { it.totalBytes.coerceAtLeast(0) } + begun.sumOf { it.downloadedBytes }
    val canData = finished.isNotEmpty() || begun.isNotEmpty()
    val allFinished = finished.size == items.size
    /** The site of this one only sends a file as a whole. */
    val fromStart = one != null && !allFinished && !canData && one.downloadedBytes > 0
    val running = items.any { it.status.isActive }
    val count = items.size
}

/** Asks what of these downloads goes to a linked device, and sends it. [onSent] gets the transfers. */
@Composable
fun SendSheet(ids: List<Long>, onDismiss: () -> Unit, onSent: (List<String>) -> Unit, preview: Boolean = false) {
    val all by DownloadStore.items.collectAsState()
    val near by Link.near.collectAsState()
    val devices by Link.devices.collectAsState()
    val items = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }
    if (items.isEmpty()) { LaunchedEffect(Unit) { onDismiss() }; return }
    val what = Sendable(items)
    var to by rememberSaveable { mutableStateOf(near.firstOrNull()?.id ?: devices.firstOrNull()?.id) }
    val device = devices.firstOrNull { it.id == to }
    val name = device?.name ?: "another device"
    val reachable = near.any { it.id == to }
    var wantsLink by rememberSaveable { mutableStateOf(false) }
    var wantsMove by rememberSaveable { mutableStateOf(what.finished.isEmpty()) }
    val linkOnly = wantsLink || !what.canData
    // A finished file doesn't go away just because its link was sent.
    val canMove = !(linkOnly && what.allFinished)
    val move = wantsMove && canMove

    Sheet(onDismiss, preview) {
        Top(deviceIcon(device), "Send to $name", what.one?.let { it.fileName.ifBlank { it.url } } ?: "${what.count} downloads" + if (what.here > 0) " · ${formatBytes(what.here)} here" else "")
        if (near.size > 1) {
            Head("Send to")
            near.forEachIndexed { i, d -> Choice(deviceIcon(d), d.name, null, d.id == to, i, near.size) { to = d.id } }
        }
        Head("What to send")
        val one = what.one
        if (what.canData) {
            val rest = one?.let { it.totalBytes - it.downloadedBytes } ?: 0
            when {
                what.allFinished -> Choice(Icons.Rounded.Description, if (one == null || one.file.isDirectory) "The files" else "The file", "${formatBytes(what.here)}, sent over Wi-Fi.", !linkOnly, 0, 2) { wantsLink = false }
                one != null -> Choice(
                    Icons.Rounded.Downloading, "Link and downloaded part",
                    "$name gets the ${formatBytes(one.downloadedBytes)} from here and downloads only the rest" + (if (rest > 0 && one.kind != Kind.STREAM) ", ${formatBytes(rest)}." else "."),
                    !linkOnly, 0, 2,
                ) { wantsLink = false }
                else -> Choice(Icons.Rounded.Downloading, "Links and downloaded data", "$name gets the ${formatBytes(what.here)} from here and downloads only what's missing.", !linkOnly, 0, 2) { wantsLink = false }
            }
            Choice(
                Icons.Rounded.Link, if (one != null) "Only the link" else "Only the links",
                when {
                    one == null -> "$name downloads all of them from the start."
                    what.allFinished -> "$name downloads the file itself."
                    one.totalBytes > 0 && one.kind != Kind.STREAM -> "$name downloads all ${formatBytes(one.totalBytes)} from the start."
                    else -> "$name downloads it from the start."
                },
                linkOnly, 1, 2,
            ) { wantsLink = true }
        } else GroupCard(0, 1, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(18.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(if (one != null) "The link" else "The links", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    Small(if (what.fromStart) "This site only sends the file as a whole, so $name has to start from the beginning." else "Nothing is downloaded yet. $name starts from the beginning.")
                }
            }
        }
        if (canMove) {
            Head("Move or share")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Move", "Share").forEachIndexed { i, t ->
                    SegmentedButton((i == 0) == move, { wantsMove = i == 0 }, SegmentedButtonDefaults.itemShape(i, 2), Modifier.height(48.dp)) { Text(t) }
                }
            }
        }
        val stays = when {
            move && linkOnly && what.finished.isNotEmpty() -> "Removed from this phone once $name has it. Finished files stay here."
            move && linkOnly -> "Removed from this phone once $name has it."
            move -> "Removed from this phone, but only after everything has arrived."
            what.running && !linkOnly -> "Stays on this phone too. It pauses while it's being sent, and then goes on."
            else -> "Stays on this phone, and $name gets it too."
        }
        Small(stays, Modifier.padding(start = 4.dp, top = if (canMove) 10.dp else 16.dp))
        Spacer(Modifier.height(24.dp))
        if (!reachable) Row(Modifier.padding(start = 4.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.LinkOff, null, Modifier.size(20.dp), MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(12.dp))
            Text("$name can't be reached right now. Open Surge there, in the same Wi-Fi.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        Button(
            onClick = {
                val target = device ?: return@Button
                val sent = Link.send(ids, target, linkOnly, move)
                onDismiss()
                if (sent.isNotEmpty()) onSent(sent)
            },
            enabled = reachable, modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Icon(deviceIcon(device), null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(if (move) "Move to $name" else "Share with $name", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------------------- on its way

/** "1.20 GB of 3.60 GB · 41.2 MB/s" */
internal fun transferLine(t: Transfer): String = when (t.phase) {
    Phase.WAITING -> if (t.lost) "Connection lost. It goes on by itself when ${Link.nameOf(t.device)} is back" else "Waiting for the one before it"
    Phase.PREPARING -> "Getting ready"
    Phase.ASKING -> if (t.sending) "Waiting for ${Link.nameOf(t.device)}" else "Waiting for your answer"
    Phase.MOVING -> if (t.total <= 0) "Sending the link" else "${formatBytes(t.done)} of ${formatBytes(t.total)}" + if (t.speed > 0) " · ${formatSpeed(t.speed)}" else ""
    Phase.CHECKING -> if (t.sending) "${Link.nameOf(t.device)} checks it" else "Checking it"
    Phase.DONE -> "Done"
    Phase.FAILED -> t.error ?: "Didn't work"
}

private fun doing(t: Transfer, what: String = ""): String {
    val name = Link.nameOf(t.device)
    val w = if (what.isEmpty()) "" else "$what "
    return if (!t.sending) "Receiving ${w}from $name" else if (t.move) "Moving ${w}to $name" else "Sharing ${w}with $name"
}

/** Above the list while something goes to another device or comes from there. A tap shows more. */
@Composable
fun TransferBanner(all: List<Transfer>, modifier: Modifier = Modifier, onOpen: (List<String>) -> Unit) {
    val now = all.firstOrNull { it.phase != Phase.WAITING } ?: all.firstOrNull() ?: return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(24.dp),
        modifier = modifier.fillMaxWidth().padding(bottom = 8.dp), onClick = { onOpen(listOf(now.id) + all.filter { it.sending == now.sending && it.device == now.device && it !== now }.map { it.id }) },
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.SyncAlt, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(doing(now), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(now.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (all.size > 1) { Spacer(Modifier.width(10.dp)); StatusChip("+${all.size - 1}", MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.onSecondary) }
            }
            Spacer(Modifier.height(10.dp))
            WavyProgress(if (now.phase == Phase.MOVING && now.total > 0 || now.lost) now.progress else null, now.phase == Phase.MOVING)
            Spacer(Modifier.height(8.dp))
            Text(transferLine(now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

private enum class Step { TODO, NOW, DONE }

@Composable
private fun StepRow(state: Step, text: String) = Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    val s = MaterialTheme.colorScheme
    when (state) {
        Step.DONE -> Icon(Icons.Rounded.CheckCircle, "Done", tint = s.primary)
        Step.NOW -> Icon(Icons.Rounded.Sync, "Now", tint = s.primary)
        Step.TODO -> Icon(Icons.Rounded.RadioButtonUnchecked, null, tint = s.outlineVariant)
    }
    Spacer(Modifier.width(14.dp))
    Text(text, color = if (state == Step.TODO) s.onSurfaceVariant else s.onSurface, style = MaterialTheme.typography.bodyLarge, fontWeight = if (state == Step.NOW) FontWeight.Medium else FontWeight.Normal)
}

/** What happens with a transfer, one thing after the other. */
private fun stepsOf(t: Transfer, item: DownloadItem?, before: DownloadItem?): List<Pair<Step, String>> {
    val name = Link.nameOf(t.device)
    val at = when (t.phase) { Phase.WAITING -> if (t.lost) 1 else 0; Phase.PREPARING -> 0; Phase.ASKING, Phase.MOVING, Phase.FAILED -> 1; Phase.CHECKING -> 2; Phase.DONE -> 9 }
    val finished = (item ?: before)?.status == Status.COMPLETED
    val percent = (item ?: before)?.takeIf { it.totalBytes > 0 && !finished && !t.linkOnly }?.let { " from ${(it.progress * 100).toInt()}%" }.orEmpty()
    val lines = when {
        !t.sending -> listOf("Asked and accepted", if (t.linkOnly) "Receiving the link" else "Receiving the data", "Checking it")
        else -> buildList {
            add(if (finished || t.linkOnly && !t.move) "Ready on this phone" else "Paused on this phone")
            add(if (t.linkOnly) "Sending the link" else if (finished) "Sending the file" else "Sending the downloaded part")
            add(if (finished && !t.linkOnly) "$name checks it" else if (t.linkOnly) "$name takes it over" else "$name checks it and can go on$percent")
            if (t.move) add("Removed from this phone")
        }
    }
    return lines.mapIndexed { i, text -> (if (i < at) Step.DONE else if (i == at) Step.NOW else Step.TODO) to text }
}

/** Shows how downloads go to another device or come from there. They go on when it's closed. */
@Composable
fun TransferSheet(ids: List<String>, onDismiss: () -> Unit, onAgain: (List<String>) -> Unit = {}, preview: Boolean = false) {
    val all by Link.transfers.collectAsState()
    val items by DownloadStore.items.collectAsState()
    DisposableEffect(ids) { Link.watch(ids); onDispose { Link.unwatch(ids) } }
    val mine = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }
    // What was moved isn't in the list any more at the end.
    val before = remember { HashMap<Long, DownloadItem>() }
    mine.forEach { t -> if (t.id.isNotEmpty() && t.itemId !in before) items.firstOrNull { it.id == t.itemId }?.let { before[t.itemId] = it } }
    // They come in a moment, or are over and were told already.
    if (mine.isEmpty()) { LaunchedEffect(Unit) { delay(1_500); onDismiss() }; return }
    val over = mine.all { it.phase.over }
    val failed = mine.filter { it.phase == Phase.FAILED }
    val t = (if (over) failed.firstOrNull() else mine.firstOrNull { !it.phase.over && it.phase != Phase.WAITING } ?: mine.firstOrNull { !it.phase.over }) ?: mine.last()
    val device = Link.devices.collectAsState().value.firstOrNull { it.id == t.device }
    val name = Link.nameOf(t.device)
    val many = mine.size > 1

    Sheet(onDismiss, preview) {
        Top(
            deviceIcon(device),
            when {
                !over -> doing(t, if (many) "${mine.size} downloads" else "")
                failed.isNotEmpty() -> if (many) "${failed.size} of ${mine.size} not ${if (t.sending) "sent" else "received"}" else if (t.sending) "Not sent to $name" else "Didn't arrive from $name"
                !t.sending -> "Arrived from $name"
                t.move -> "Moved to $name"
                else -> "Shared with $name"
            },
            if (many && !over) "${mine.indexOf(t) + 1} of ${mine.size} · ${t.title}" else if (many && failed.isEmpty()) "${mine.size} downloads" else t.title,
        )
        Spacer(Modifier.height(18.dp))
        if (over && failed.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.errorContainer).padding(20.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(t.error ?: "Something went wrong", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyLarge)
                    if (t.sending) { Spacer(Modifier.height(4.dp)); Text("Nothing is lost: it's still on this phone.", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(20.dp), Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (over) "100%" else if (t.total > 0) "${(t.progress * 100).toInt()}%" else "Link", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        if (t.total > 0) Text("${formatBytes(if (over) t.total else t.done)} of ${formatBytes(t.total)}", style = MaterialTheme.typography.titleMedium)
                        if (t.phase == Phase.MOVING && t.speed > 0) Small(listOfNotNull(formatSpeed(t.speed), formatEta(t.total - t.done, t.speed)).joinToString(" · "))
                    }
                }
                WavyProgress(if (over) 1f else if (t.total > 0 && t.phase != Phase.PREPARING) t.progress else null, t.phase == Phase.MOVING)
                if (t.phase == Phase.WAITING || t.phase == Phase.ASKING) Small(transferLine(t))
            }
            Spacer(Modifier.height(16.dp))
            Column(Modifier.padding(horizontal = 6.dp)) { stepsOf(t, items.firstOrNull { it.id == t.itemId }, before[t.itemId]).forEach { (state, text) -> StepRow(state, text) } }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val size = Modifier.weight(1f).height(52.dp)
            if (!over) {
                OutlinedButton({ mine.filter { !it.phase.over }.forEach { Link.cancel(it.id) } }, size) { Text(if (many) "Cancel all" else "Cancel") }
                FilledTonalButton(onDismiss, size) { Text("Hide") }
            } else {
                val again = failed.filter { f -> f.sending && device != null && items.any { it.id == f.itemId } }
                if (again.isNotEmpty()) OutlinedButton({
                    val new = Link.send(again.map { it.itemId }, device!!, t.linkOnly, t.move)
                    onDismiss()
                    if (new.isNotEmpty()) onAgain(new)
                }, size) { Text("Try again") }
                Button(onDismiss, size) { Text("Done") }
            }
        }
    }
}

/** For a moment at the bottom: what has arrived, or what went wrong. */
@Composable
fun LinkNotice(onOpen: (Long) -> Unit, modifier: Modifier = Modifier) {
    val notice by Link.notice.collectAsState()
    var shown by remember { mutableStateOf<Link.Notice?>(null) }
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        shown = n
        delay(if (n.good) 6_000 else 10_000)
        Link.seen(n)
    }
    AnimatedVisibility(notice != null, modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        val n = notice ?: shown ?: return@AnimatedVisibility
        Surface(
            shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(), onClick = { Link.seen(n); n.itemId?.let(onOpen) },
        ) {
            Row(Modifier.padding(start = 18.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (n.good) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(n.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(n.text, style = MaterialTheme.typography.bodyMedium, maxLines = if (n.good) 1 else 4, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ Link.seen(n) }) { Icon(Icons.Rounded.Close, "Close") }
            }
        }
    }
}

/** Asked before something is taken in, if "Receive without asking" is off. */
@Composable
fun LinkQuestion() {
    val q = Link.question.collectAsState().value ?: return
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(deviceIcon(q.from), null) },
        title = { Text("Accept a download from ${q.from.name}?") },
        text = { Text(q.title + "\n" + if (q.linkOnly) "Only the link" else formatBytes(q.bytes)) },
        confirmButton = { TextButton({ q.say(true) }) { Text("Accept") } },
        dismissButton = { TextButton({ q.say(false) }) { Text("Decline") } },
    )
}

/** This phone's own code, for another device to scan or to type. [onLinked] comes once one has done so. */
@Composable
fun ShowCodeSheet(onDismiss: () -> Unit, onLinked: (Device) -> Unit, preview: Boolean = false) {
    val scope = rememberCoroutineScope()
    val shown by Link.invitation.collectAsState()
    val devices by Link.devices.collectAsState()
    val from = rememberSaveable { System.currentTimeMillis() }
    var asked by remember { mutableStateOf(preview) }
    fun show() { scope.launch { asked = false; Link.invite(); asked = true } }
    val view = LocalView.current
    if (!preview) DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false; Link.closeInvitation() } }
    LaunchedEffect(Unit) { if (!preview) show() }
    LaunchedEffect(devices) { devices.firstOrNull { it.since >= from }?.let(onLinked) }
    // Whether there was none at all, or its time is over.
    var had by remember { mutableStateOf(false) }
    LaunchedEffect(shown) { if (shown != null) had = true }

    Sheet(onDismiss, preview) {
        Top(Icons.Rounded.QrCode2, "This phone's code", "Scan or type it on the other device")
        Spacer(Modifier.height(22.dp))
        val now = shown
        Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = 280.dp), Alignment.Center) {
            if (now != null) PairingCode(now.text, painterResource(R.drawable.ic_surge), 280.dp)
            else if (asked) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(if (had) Icons.Rounded.TimerOff else Icons.Rounded.WifiOff, null, Modifier.size(40.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(14.dp))
                Text(if (had) "The code has expired" else "This phone isn't in a Wi-Fi", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                FilledTonalButton(::show, Modifier.height(52.dp)) { Text(if (had) "New code" else "Try again") }
            }
        }
        if (now != null) Text(
            now.code.take(3) + " " + now.code.drop(3), Modifier.fillMaxWidth().padding(top = 16.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
        )
        Row(Modifier.padding(start = 4.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Wifi, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Small("Both need the same Wi-Fi. The code works once, for five minutes.")
        }
    }
}

// ---------------------------------------------------------------------- Settings › Connected devices

@Composable
internal fun DevicesPage(onScan: () -> Unit, onType: () -> Unit, onShow: () -> Unit) {
    val devices by Link.devices.collectAsState()
    val near by Link.near.collectAsState()
    Column {
        if (devices.isEmpty()) { FirstDevice(onScan, onType, onShow); ThisPhone() }
        else {
            devices.forEachIndexed { i, d -> DeviceCard(d, near.any { it.id == d.id }, i, devices.size) }
            ThisPhone()
            Receiving()
            SectionHeader("Add a device")
            SettingsRow(Icons.Rounded.QrCodeScanner, "Scan code", "That another device shows", 0, 3, onClick = onScan)
            SettingsRow(Icons.Rounded.Dialpad, "Type code", "If the camera can't read it", 1, 3, onClick = onType)
            SettingsRow(Icons.Rounded.QrCode2, "Show code", "For another device to scan or type", 2, 3, onClick = onShow)
        }
        Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 22.dp)) {
            Icon(Icons.Rounded.Lock, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Small("Downloads go straight from one device to the other, encrypted. Nothing passes through the internet.")
        }
    }
}

@Composable
private fun FirstDevice(onScan: () -> Unit, onType: () -> Unit, onShow: () -> Unit) {
    GroupCard(0, 1) {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Tile(Icons.Rounded.Smartphone, 72.dp)
                Icon(Icons.Rounded.SyncAlt, null, Modifier.padding(horizontal = 16.dp).size(28.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Tile(Icons.Rounded.Computer, 72.dp)
            }
            Spacer(Modifier.height(20.dp))
            Text("Connect a device", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "In the same Wi-Fi, downloads can move between this phone and your PC or another phone. Half-finished ones go on there from where they were.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth()) {
                listOf("Open Surge on the other device", "Go to Connected devices there, and choose \"Show code\"", "Scan the code with this phone").forEachIndexed { i, t ->
                    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
                            Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Text(t, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Button(onScan, Modifier.fillMaxWidth().height(56.dp)) {
                Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text("Scan code", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(onType, Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Dialpad, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text("Type the code instead")
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(onShow, Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.QrCode2, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text("Show this phone's code")
            }
            Spacer(Modifier.height(14.dp))
            Text("Both need the newest Surge.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun DeviceCard(d: Device, connected: Boolean, index: Int, count: Int) {
    val s = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    GroupCard(index, count) {
        Row(Modifier.padding(start = 20.dp, top = 20.dp, bottom = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Tile(deviceIcon(d), 60.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                when {
                    connected -> Row(verticalAlignment = Alignment.CenterVertically) { StatusChip("Connected", s.primary, s.onPrimary); Spacer(Modifier.width(8.dp)); Small("Same Wi-Fi") }
                    d.gone -> { StatusChip("Removed there", s.errorContainer, s.onErrorContainer); Spacer(Modifier.height(6.dp)); Small("Scan its code again to connect.") }
                    else -> { StatusChip("Not connected", s.surfaceContainerHighest, s.onSurfaceVariant); Spacer(Modifier.height(6.dp)); Small("Open Surge there, in the same Wi-Fi.") }
                }
            }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = s.onSurfaceVariant) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Rename") }, { menu = false; rename = true }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                    DropdownMenuItem({ Text("Forget") }, { menu = false; forget = true }, leadingIcon = { Icon(Icons.Rounded.LinkOff, null) })
                }
            }
        }
    }
    if (rename) NameDialog("Rename", "This name shows only on this phone.", d.name, false, { rename = false }) { Link.rename(d.id, it) }
    if (forget) AlertDialog(
        onDismissRequest = { forget = false },
        title = { Text("Forget ${d.name}?") },
        text = { Text("The two can't send downloads to each other any more until you scan a code again. Downloads that arrived stay.") },
        confirmButton = { TextButton({ forget = false; Link.forget(d.id) }) { Text("Forget") } },
        dismissButton = { TextButton({ forget = false }) { Text("Cancel") } },
    )
}

/** The name that the other devices show for this phone. */
@Composable
private fun ThisPhone() {
    val own by Prefs.deviceName.flow.collectAsState()
    var rename by remember { mutableStateOf(false) }
    SectionHeader("This phone")
    SettingsRow(
        Icons.Rounded.Smartphone, "Name", own.ifBlank { Link.usualName }, 0, 1, onClick = { rename = true },
        trailing = { Icon(Icons.Rounded.Edit, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
    if (rename) NameDialog("Name of this phone", "Your other devices see this phone under this name.", own.ifBlank { Link.usualName }, true, { rename = false }, Link::callMe)
}

/** Asks for a name. The old one is marked, so that typing replaces it. [empty]: nothing is an answer too. */
@Composable
private fun NameDialog(title: String, text: String, now: String, empty: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue(now, TextRange(0, now.length))) }
    val focus = remember { FocusRequester() }
    fun save() { if (empty || name.text.isNotBlank()) { onDismiss(); onSave(name.text) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    name, { if (it.text.length <= 40) name = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { save() },
                )
            }
        },
        confirmButton = { TextButton(::save, enabled = empty || name.text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun Receiving() {
    val dir by Prefs.receiveDir.flow.collectAsState()
    val usual by Prefs.downloadDir.flow.collectAsState()
    var noAccess by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(Storage::treeUriToPath)?.let { path ->
            if (Storage.canWrite(path) || Storage.hasAllFilesAccess()) Prefs.receiveDir.set(path) else noAccess = true
        }
    }
    SectionHeader("Receiving")
    SwitchRow(Icons.Rounded.DownloadDone, "Receive without asking", "Only from devices you connected. What isn't finished waits until you resume it.", Prefs.receiveFreely, 0, 2)
    SettingsRow(
        Icons.Rounded.Folder, "Save received downloads to", if (dir.isBlank()) "Same as other downloads: ${Storage.pretty(usual)}" else Storage.pretty(dir), 1, 2, onClick = { pick.launch(null) },
        trailing = { if (dir.isNotBlank()) IconButton({ Prefs.receiveDir.set("") }) { Icon(Icons.Rounded.Close, "Same as other downloads") } },
    )
    if (noAccess) AlertDialog(
        onDismissRequest = { noAccess = false },
        title = { Text("Allow access to this folder") },
        text = { Text("Surge can save to Download/ without extra permission. For other folders, Android needs \"All files access\". Allow it, then choose the folder again.") },
        confirmButton = { TextButton({ noAccess = false; ctx.startActivity(Storage.allFilesAccessIntent(ctx)) }) { Text("Allow") } },
        dismissButton = { TextButton({ noAccess = false }) { Text("Cancel") } },
    )
}
