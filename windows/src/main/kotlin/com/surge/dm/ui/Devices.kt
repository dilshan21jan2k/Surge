package com.surge.dm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.LinkException
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.ui.components.*
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Linked devices: Settings › Connected devices, the windows with the codes, and how downloads go there and come from there.

// ── Parts ──

internal fun deviceIcon(d: Device?): ImageVector = if (d?.isPc == false) Icons.Rounded.Smartphone else Icons.Rounded.Computer
/** Beside [sendTo]: the one device there is, or the sign for all of them. */
internal fun sendIcon(near: List<Device>): ImageVector = near.singleOrNull()?.let(::deviceIcon) ?: Icons.Rounded.Devices
internal fun sendTo(near: List<Device>) = "Send to " + (near.singleOrNull()?.name ?: "another device")

/** Until it's its turn, it goes on downloading. */
internal val Transfer.leaves: Boolean get() = !phase.over && (phase != Phase.WAITING || lost)
/** What goes to another device at the moment, or soon. */
@Composable
internal fun onItsWay(): Map<Long, Transfer> = Link.transfers.collectAsState().value.filter { it.sending && !it.phase.over }.associateBy { it.itemId }

@Composable
private fun DeviceTile(icon: ImageVector, size: Dp = 52.dp) = Box(Modifier.size(size).background(scheme.primaryContainer, RoundedCornerShape(size * 0.32f)), Alignment.Center) {
    Ic(icon, (size.value * 0.48f).toInt(), scheme.onPrimaryContainer)
}

@Composable
private fun Small(text: String, modifier: Modifier = Modifier, size: Int = 14) = Txt(text, size, color = scheme.onSurfaceVariant, line = size + 5, modifier = modifier)

/** A window with a title, something that scrolls if there isn't enough room, and buttons. */
@Composable
private fun Window(onClose: () -> Unit, width: Dp, title: String, icon: ImageVector? = null, buttons: @Composable RowScope.() -> Unit, body: @Composable ColumnScope.() -> Unit) = Sheet(onClose, width) {
    Row(Modifier.padding(start = 24.dp, end = 14.dp, top = 14.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        if (icon != null) Box(Modifier.padding(top = 10.dp)) { DeviceTile(icon) }
        Txt(title, 24, 600, line = 32, max = 2, modifier = Modifier.weight(1f).padding(top = if (icon != null) 10.dp else 0.dp))
        IconBtn(Icons.Rounded.Close, "Close (Esc)", modifier = Modifier.align(if (icon != null) Alignment.Top else Alignment.CenterVertically), onClick = onClose)
    }
    val scroll = rememberScrollState()
    Box(Modifier.weight(1f, fill = false)) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp), content = body)
        if (scroll.maxValue > 0 && scroll.maxValue < Int.MAX_VALUE) Bar(scroll, Modifier.matchParentSize().wrapContentWidth(Alignment.End).padding(horizontal = 4.dp, vertical = 8.dp))
    }
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 22.dp), Arrangement.spacedBy(10.dp, Alignment.End), Alignment.CenterVertically) { buttons() }
}

// ── Settings › Connected devices ──

@Composable
internal fun DevicesPage() {
    val devices by Link.devices.collectAsState()
    val near by Link.near.collectAsState()
    if (devices.isEmpty()) { Spacer(Modifier.height(24.dp)); FirstDevice(); ThisPc() } else {
        Heading("Your devices")
        devices.forEachIndexed { i, d -> key(d.id) { DeviceCard(d, near.any { it.id == d.id }, i, devices.size) } }
        Heading("Add a device")
        Group {
            card { i, n -> GroupCard(i, n, onClick = { Ui.over = Over.ShowCode() }) { Line(Icons.Rounded.QrCode2, "Show code", "For another device to scan or type") { Ic(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, scheme.onSurfaceVariant) } } }
            card { i, n -> GroupCard(i, n, onClick = { Ui.over = Over.TypeCode }) { Line(Icons.Rounded.Dialpad, "Type code", "The six digits that another device shows") { Ic(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, scheme.onSurfaceVariant) } } }
        }
        ThisPc()
        Receiving()
    }
    Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 20.dp), Arrangement.spacedBy(12.dp)) {
        Ic(Icons.Rounded.Lock, 20, scheme.onSurfaceVariant)
        Small("Downloads go straight from one device to the other, encrypted. Nothing passes through the internet.")
    }
}

@Composable
private fun FirstDevice() = GroupCard(0, 1) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 34.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            DeviceTile(Icons.Rounded.Computer, 76.dp); Ic(Icons.Rounded.SyncAlt, 28, scheme.onSurfaceVariant); DeviceTile(Icons.Rounded.Smartphone, 76.dp)
        }
        Txt("Connect a device", 24, 700, line = 32, modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
        Txt(
            "In the same Wi-Fi, downloads can move between this PC and your phone or another PC. Half-finished ones go on there from where they were.",
            15, color = scheme.onSurfaceVariant, line = 21, align = TextAlign.Center, modifier = Modifier.widthIn(max = 460.dp),
        )
        Row(Modifier.padding(top = 24.dp), Arrangement.spacedBy(10.dp)) {
            Btn("Show code", Icons.Rounded.QrCode2, height = 52.dp) { Ui.over = Over.ShowCode() }
            Btn("Type code", Icons.Rounded.Dialpad, Look.TONAL, 52.dp) { Ui.over = Over.TypeCode }
        }
        Small("Both need the newest Surge.", Modifier.padding(top = 16.dp), 13)
    }
}

@Composable
private fun DeviceCard(d: Device, connected: Boolean, index: Int, count: Int) {
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    GroupCard(index, count) {
        Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            DeviceTile(deviceIcon(d), 56.dp)
            Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
                Txt(d.name, 18, 600, line = 24, max = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        connected -> { StatusChip("Connected", scheme.primary, scheme.onPrimary); Small("Same Wi-Fi", size = 13) }
                        d.gone -> { StatusChip("Removed there", scheme.errorContainer, scheme.onErrorContainer); Small("Use a code again to connect.", size = 13) }
                        else -> { StatusChip("Not connected", scheme.surfaceContainerHighest, scheme.onSurfaceVariant); Small("Open Surge there, in the same Wi-Fi.", size = 13) }
                    }
                }
            }
            Box {
                IconBtn(Icons.Rounded.MoreVert, "More") { menu = true }
                Menu(menu, { menu = false }, end = true) {
                    MenuItem("Rename", Icons.Rounded.Edit) { rename = true }
                    MenuItem("Forget", Icons.Rounded.LinkOff) { forget = true }
                }
            }
        }
    }
    if (rename) Naming("Rename", d.name, null, { rename = false }) { Link.rename(d.id, it) }
    if (forget) Ask(Icons.Rounded.LinkOff, "Forget ${d.name}?", { forget = false }, buttons = {
        TextBtn("Cancel") { forget = false }
        TextBtn("Forget") { Link.forget(d.id); forget = false }
    }) { AskText("The two can't send downloads to each other any more until you use a code again. Downloads that arrived stay.") }
}

/** Asks for the name of a device. Without one it's called [usual], if there is such a name. */
@Composable
private fun Naming(title: String, now: String, usual: String?, onClose: () -> Unit, save: (String) -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue(now, TextRange(0, now.length))) }
    val focus = remember { FocusRequester() }
    val fine = usual != null || name.text.isNotBlank()
    val done = { if (fine) { save(name.text.trim()); onClose() } }
    Ask(Icons.Rounded.Edit, title, onClose, buttons = {
        TextBtn("Cancel", onClick = onClose)
        TextBtn("Save", enabled = fine, onClick = done)
    }) {
        if (usual != null) Box(Modifier.padding(bottom = 16.dp)) { AskText("Your other devices see this PC under this name.") }
        Box(Modifier.fillMaxWidth().height(52.dp).border(2.dp, scheme.primary, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp), Alignment.CenterStart) {
            if (usual != null && name.text.isEmpty()) Txt(usual, 16, color = scheme.onSurfaceVariant, line = 22, max = 1)
            BasicTextField(
                name, { name = it.copy(text = it.text.take(40)) }, Modifier.fillMaxWidth().focusRequester(focus).enter(done).semantics { contentDescription = "Name" }, singleLine = true, cursorBrush = SolidColor(scheme.primary),
                textStyle = LocalTextStyle.current.merge(TextStyle(fontSize = 16.sp, lineHeight = 22.sp, color = scheme.onSurface)),
            )
        }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
}

/** What the others see of this PC. */
@Composable
private fun ThisPc() {
    val own by Prefs.deviceName.flow.collectAsState()
    var rename by remember { mutableStateOf(false) }
    // Windows takes a moment to say it.
    val usual by produceState("") { value = withContext(Dispatchers.IO) { Link.usualName } }
    val name = own.ifBlank { usual }
    Heading("This PC")
    Group { card { i, n -> GroupCard(i, n, onClick = { rename = true }) { Line(Icons.Rounded.Computer, "Name", name) { Ic(Icons.Rounded.Edit, 22, scheme.onSurfaceVariant) } } } }
    if (rename) Naming("Name of this PC", name, usual, { rename = false }, Link::callMe)
}

private fun Modifier.enter(what: () -> Unit) = onPreviewKeyEvent { e ->
    val it = e.key == Key.Enter || e.key == Key.NumPadEnter
    if (it && e.type == KeyEventType.KeyDown) what()
    it
}

@Composable
private fun Receiving() {
    val dir by Prefs.receiveDir.flow.collectAsState()
    val usual by Prefs.downloadDir.flow.collectAsState()
    Heading("Receiving")
    Group {
        switch(Prefs.receiveFreely, Icons.Rounded.DownloadDone, "Receive without asking", "Only from devices you connected.")
        card { i, n -> GroupCard(i, n, onClick = { Pick.folder(dir.ifBlank { usual }, "Save received downloads to") { if (Storage.canWrite(it.path)) Prefs.receiveDir.set(it.path) else Notifier.say("Surge can't write to this folder. Choose another one.") } }) {
            Line(Icons.Rounded.Folder, "Save received downloads to", if (dir.isBlank()) "Same as other downloads" else Storage.pretty(dir)) {
                if (dir.isNotBlank()) IconBtn(Icons.Rounded.Close, "Same as other downloads") { Prefs.receiveDir.set("") }
                else Ic(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, scheme.onSurfaceVariant)
            }
        } }
    }
}

// ── The codes ──

private fun linked(d: Device) { Ui.over = null; Notifier.say("Connected with ${d.name}") }

/** Windows asks when Surge listens for the first time, and that is as soon as there is a code. */
private const val FIREWALL = "Windows may ask whether Surge may use this network. Allow it."

/** This PC's own code, for another device to scan or to type. It closes once one has done so. */
@Composable
fun ShowCode(onClose: () -> Unit, preview: Boolean = false) {
    val scope = rememberCoroutineScope()
    val shown by Link.invitation.collectAsState()
    val devices by Link.devices.collectAsState()
    val from = remember { System.currentTimeMillis() }
    val first = remember { devices.isEmpty() }
    var asked by remember { mutableStateOf(preview) }
    // Whether there was none at all, or its time is over.
    var had by remember { mutableStateOf(false) }
    fun show() { scope.launch { asked = false; try { Link.invite() } catch (e: CancellationException) { throw e } catch (e: Exception) { had = false }; asked = true } }
    if (!preview) DisposableEffect(Unit) { show(); onDispose { Link.closeInvitation() } }
    LaunchedEffect(devices) { devices.firstOrNull { it.since >= from }?.let(::linked) }
    LaunchedEffect(shown) { if (shown != null) had = true }

    Window(onClose, 720.dp, "Connect a device", buttons = {
        Ic(Icons.Rounded.Wifi, 20, scheme.onSurfaceVariant)
        Small("Both need the same Wi-Fi. The code works once, for five minutes.", Modifier.weight(1f))
        TextBtn("Cancel", onClick = onClose)
    }) {
        val now = shown
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Box(Modifier.size(280.dp), Alignment.Center) {
                if (now != null) PairingCode(now.text, rememberVectorPainter(Glyphs.Surge), 280.dp)
                else Column(Modifier.fillMaxSize().background(scheme.surfaceContainerHighest, RoundedCornerShape(28.dp)).padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    if (!asked) LoadingIndicator(Modifier.size(56.dp)) else {
                        Ic(if (had) Icons.Rounded.TimerOff else Icons.Rounded.WifiOff, 40, scheme.onSurfaceVariant)
                        Txt(if (had) "The code has expired" else "Connect this PC to your network first.", 16, 600, line = 22, align = TextAlign.Center, modifier = Modifier.padding(top = 14.dp, bottom = 18.dp))
                        Btn(if (had) "New code" else "Try again") { show() }
                    }
                }
            }
            Column(Modifier.weight(1f).heightIn(min = 280.dp), Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Numbered(1) { Txt("Open Surge on the other device", 16, line = 22) }
                    Numbered(2) { Text(
                        buildAnnotatedString { append("Tap "); appendInlineContent("sign", "the sign of two devices"); append(" there") }, style = LocalTextStyle.current.merge(TextStyle(fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp)),
                        inlineContent = mapOf("sign" to InlineTextContent(Placeholder(26.sp, 22.sp, PlaceholderVerticalAlign.TextCenter)) { Box(Modifier.fillMaxSize(), Alignment.Center) { Ic(Icons.Rounded.Devices, 22, scheme.primary) } }),
                    ) }
                    Numbered(3) { Txt("Choose “Scan code” and point it here", 16, line = 22) }
                }
                Column(Modifier.padding(top = 18.dp)) {
                    Small("No camera, or another PC? Type this code there:")
                    Txt(
                        now?.code?.let { it.take(3) + " " + it.drop(3) } ?: "––– –––", 42, 700, if (now != null) scheme.onSurface else scheme.outlineVariant, 52, 1, numbers = true,
                        modifier = Modifier.padding(top = 2.dp).semantics { if (now != null) contentDescription = "Code " + now.code.toList().joinToString(" ") },
                    )
                }
            }
        }
        Column(Modifier.padding(top = 18.dp).fillMaxWidth().background(scheme.surfaceContainerHighest.copy(alpha = 0.6f), RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(3.dp)) {
            if (first) Small(FIREWALL, size = 13)
            Small("Doesn't connect? Let the other device show its code and type it here.", size = 13)
        }
    }
}

@Composable
private fun Numbered(n: Int, text: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(30.dp).background(scheme.primaryContainer, CircleShape), Alignment.Center) { Txt("$n", 14, 600, scheme.onPrimaryContainer, 20) }
    Box(Modifier.weight(1f)) { text() }
}

/** The six digits that the other device shows with its code. */
@Composable
fun TypeCode(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val first = remember { Link.devices.value.isEmpty() }
    val focus = remember { FocusRequester() }
    fun go() {
        if (busy || code.length != 6) return
        busy = true; wrong = null
        scope.launch {
            try { linked(Link.join(code)) } catch (e: CancellationException) { throw e } catch (e: Exception) { wrong = (e as? LinkException)?.message ?: "That didn't work. Try again."; busy = false }
        }
    }
    Ask(Icons.Rounded.Dialpad, if (busy) "Connecting…" else "Type the code", { if (!busy) onClose() }, clickOutside = false, buttons = {
        TextBtn("Cancel", enabled = !busy, onClick = onClose)
        TextBtn("Connect", enabled = code.length == 6 && !busy, onClick = ::go)
    }, lead = if (busy) ({ LoadingIndicator(Modifier.size(32.dp)) }) else null) {
        AskText("Surge on the other device shows six digits: Connected devices › Show code.")
        BasicTextField(
            // What is typed goes to the end, wherever it was clicked.
            TextFieldValue(code, TextRange(code.length)), { v ->
                val d = v.text.filter { it in '0'..'9' }
                // A whole code that is pasted takes the place of what was there.
                val new = if (d.length >= code.length + 6) d.removePrefix(code).take(6) else d.take(6)
                if (new != code) wrong = null
                code = new
            },
            Modifier.padding(top = 18.dp).fillMaxWidth().focusRequester(focus).enter(::go).semantics { contentDescription = "Code" }, enabled = !busy, singleLine = true,
            textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp), cursorBrush = SolidColor(Color.Transparent),
            decorationBox = { inner -> Box { Digits(code, wrong != null, busy); Box(Modifier.size(1.dp)) { inner() } } },
        )
        wrong?.let { Txt(it, 14, color = scheme.error, line = 20, modifier = Modifier.padding(top = 14.dp)) }
        if (first) Small(FIREWALL, Modifier.padding(top = 14.dp), 13)
    }
    LaunchedEffect(busy) { if (!busy) runCatching { focus.requestFocus() } }
}

/** A box for each digit, in two groups of three, as they are shown. */
@Composable
private fun Digits(code: String, bad: Boolean, busy: Boolean) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    repeat(6) { i ->
        if (i == 3) Spacer(Modifier.width(6.dp))
        val shape = RoundedCornerShape(14.dp)
        Box(
            Modifier.weight(1f).height(60.dp).background(scheme.surfaceContainerHighest, shape).border(2.dp, if (bad) scheme.error else if (i == code.length && !busy) scheme.primary else Color.Transparent, shape), Alignment.Center,
        ) { Txt(code.getOrNull(i)?.toString().orEmpty(), 26, 700, scheme.onSurface, 34, 1, numbers = true) }
    }
}

// ── Sending ──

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

/** What can go to another device of these, and isn't on its way already. */
internal fun sendable(ids: Collection<Long>): List<Long> = DownloadStore.items.value.filter { it.id in ids && it.status != Status.SAVING && Link.sendingOf(it.id) == null }.map { it.id }

@Composable
private fun Choice(icon: ImageVector, title: String, text: String?, chosen: Boolean, i: Int, n: Int, onClick: () -> Unit) = GroupCard(i, n, Modifier.semantics { selected = chosen }, if (chosen) scheme.secondaryContainer else scheme.surfaceContainerHighest, 22.dp, onClick) {
    val front = if (chosen) scheme.onSecondaryContainer else scheme.onSurface
    val soft = if (chosen) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    Row(Modifier.padding(start = 16.dp, end = 18.dp, top = 12.dp, bottom = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Ic(icon, 24, soft)
        Column(Modifier.weight(1f)) { Txt(title, 16, 500, front, 22); if (text != null) Txt(text, 14, color = soft, line = 19) }
        // A dot in a ring, as round choices have.
        Box(Modifier.size(20.dp).border(2.dp, if (chosen) scheme.primary else scheme.outline, CircleShape), Alignment.Center) { if (chosen) Box(Modifier.size(10.dp).background(scheme.primary, CircleShape)) }
    }
}

@Composable
private fun Head(text: String) = Txt(text, 15, 600, scheme.onSurface, 22, modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp))

/** Asks what of these downloads goes to a linked device, and sends it. */
@Composable
fun SendDownloads(ids: List<Long>, onClose: () -> Unit) {
    val all by DownloadStore.items.collectAsState()
    val near by Link.near.collectAsState()
    val devices by Link.devices.collectAsState()
    val items = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }
    if (items.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    val what = Sendable(items)
    var to by remember { mutableStateOf(near.firstOrNull()?.id ?: devices.firstOrNull()?.id) }
    val device = devices.firstOrNull { it.id == to }
    val name = device?.name ?: "another device"
    val reachable = near.any { it.id == to }
    var wantsLink by remember { mutableStateOf(false) }
    var wantsMove by remember { mutableStateOf(what.finished.isEmpty()) }
    val linkOnly = wantsLink || !what.canData
    // A finished file doesn't go away just because its link was sent.
    val canMove = !(linkOnly && what.allFinished)
    val move = wantsMove && canMove
    val one = what.one

    Window(onClose, 500.dp, "Send to $name", deviceIcon(device), buttons = {
        TextBtn("Cancel", onClick = onClose)
        Btn(if (move) "Move to $name" else "Share with $name", enabled = reachable) {
            val target = device ?: return@Btn
            val sent = Link.send(ids, target, linkOnly, move)
            Ui.selected -= ids.toSet()
            if (sent.isNotEmpty()) Ui.over = Over.Transfers(sent) else onClose()
        }
    }) {
        Row(Modifier.fillMaxWidth().padding(top = 2.dp, start = 4.dp, end = 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            if (one != null) FileTile(one.category, rememberPicture(one), 48.dp, one.status == Status.FAILED)
            else Box(Modifier.size(48.dp).background(scheme.tertiaryContainer, RoundedCornerShape(30)), Alignment.Center) { Txt("${what.count}", 18, 700, scheme.onTertiaryContainer, 24) }
            Column(Modifier.weight(1f)) {
                Txt(one?.let { it.fileName.ifBlank { it.url } } ?: "${what.count} downloads", 16, 500, line = 22, max = 2)
                Small(when {
                    one == null -> if (what.here > 0) "${formatBytes(what.here)} here" else "Nothing downloaded yet"
                    what.allFinished -> "Finished · ${formatBytes(one.totalBytes)}"
                    one.totalBytes > 0 && one.downloadedBytes > 0 -> "${(one.progress * 100).toInt()}% · ${formatBytes(one.downloadedBytes)} of ${formatBytes(one.totalBytes)}"
                    one.downloadedBytes > 0 -> formatBytes(one.downloadedBytes)
                    else -> "Nothing downloaded yet"
                })
            }
        }
        if (near.size > 1) {
            Head("Send to")
            near.forEachIndexed { i, d -> Choice(deviceIcon(d), d.name, null, d.id == to, i, near.size) { to = d.id } }
        }
        Head("What to send")
        if (what.canData) {
            val rest = one?.let { it.totalBytes - it.downloadedBytes } ?: 0
            when {
                what.allFinished -> Choice(Icons.Rounded.Description, if (one == null || one.file.isDirectory) "The files" else "The file", "${formatBytes(what.here)}, sent over your own network.", !linkOnly, 0, 2) { wantsLink = false }
                one != null -> Choice(
                    Icons.Rounded.Downloading, "Link and downloaded part",
                    "$name gets the ${formatBytes(one.downloadedBytes)} from here and downloads only the rest" + (if (rest > 0 && one.kind != Kind.STREAM) ", ${formatBytes(rest)}." else "."), !linkOnly, 0, 2,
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
                }, linkOnly, 1, 2,
            ) { wantsLink = true }
        } else GroupCard(0, 1, color = scheme.surfaceContainerHighest, outer = 22.dp) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Ic(Icons.Rounded.Link, 24, scheme.onSurfaceVariant)
                Column {
                    Txt(if (one != null) "The link" else "The links", 16, 500, line = 22)
                    Small(if (what.fromStart) "This site only sends the file as a whole, so $name has to start from the beginning." else "Nothing is downloaded yet. $name starts from the beginning.")
                }
            }
        }
        if (canMove) { Head("Move or share"); Seg(listOf("Move", "Share"), if (move) 0 else 1, Modifier.fillMaxWidth()) { wantsMove = it == 0 } }
        Small(when {
            move && linkOnly && what.finished.isNotEmpty() -> "Removed from this PC once $name has it. Finished files stay here."
            move && linkOnly -> "Removed from this PC once $name has it."
            move -> "Removed from this PC, but only after everything has arrived."
            what.running && !linkOnly -> "Stays on this PC too. It pauses while it's being sent, and then goes on."
            else -> "Stays on this PC, and $name gets it too."
        }, Modifier.padding(start = 4.dp, end = 4.dp, top = if (canMove) 10.dp else 14.dp))
        if (!reachable) Row(Modifier.padding(start = 4.dp, top = 14.dp), Arrangement.spacedBy(12.dp)) {
            Ic(Icons.Rounded.LinkOff, 20, scheme.error)
            Txt("$name can't be reached right now. Open Surge there, in the same Wi-Fi.", 14, color = scheme.error, line = 20)
        }
    }
}

// ── On its way ──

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

private fun percentOf(t: Transfer): String? = if (t.total > 0 && (t.phase == Phase.MOVING || t.phase == Phase.CHECKING || t.lost)) "${(t.progress * 100).toInt()}%" else null
/** How far it is, or null while nobody knows. */
internal fun waveOf(t: Transfer): Float? = if (t.phase == Phase.MOVING && t.total > 0 || t.lost) t.progress else null

/** Above the list while something goes to another device or comes from there. A click shows more. */
@Composable
fun TransferBanner() {
    val all = Link.transfers.collectAsState().value.filter { !it.phase.over }
    val now = all.firstOrNull { it.phase != Phase.WAITING } ?: all.firstOrNull()
    // It keeps its words while it goes away.
    var last by remember { mutableStateOf(now) }
    SideEffect { if (now != null) last = now }
    AnimatedVisibility(now != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        val t = now ?: last ?: return@AnimatedVisibility
        val front = scheme.onSecondaryContainer
        Column(
            Modifier.padding(end = 12.dp, top = 2.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(scheme.secondaryContainer)
                .clickable(role = Role.Button) { Ui.over = Over.Transfers(listOf(t.id) + all.filter { it.sending == t.sending && it.device == t.device && it.id != t.id }.map { it.id }) }
                .padding(start = 18.dp, end = 8.dp, top = 9.dp, bottom = 13.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ic(Icons.Rounded.SyncAlt, 24, front)
                Column(Modifier.weight(1f).padding(start = 14.dp, end = 12.dp)) {
                    Txt(doing(t), 15, 600, front, 21, 1); Txt(t.title, 13, color = front, line = 18, max = 1)
                }
                if (all.size > 1) { StatusChip("+${all.size - 1}", scheme.secondary, scheme.onSecondary); Spacer(Modifier.width(12.dp)) }
                percentOf(t)?.let { Txt(it, 22, 700, front, 28, 1, numbers = true) }
                TextBtn("Cancel", Modifier.padding(start = 4.dp)) { Link.cancel(t.id) }
            }
            Column(Modifier.padding(end = 10.dp, top = 6.dp)) {
                WavyProgress(waveOf(t), t.phase == Phase.MOVING, track = front.copy(alpha = 0.16f))
                Txt(transferLine(t) + (if (t.phase == Phase.MOVING) formatEta(t.total - t.done, t.speed)?.let { " · $it" } ?: "" else ""), 13, color = front, line = 18, max = 1, numbers = true, modifier = Modifier.padding(top = 7.dp))
            }
        }
    }
}

private enum class Step { TODO, NOW, DONE }

@Composable
private fun StepRow(state: Step, text: String) = Row(Modifier.padding(vertical = 7.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    when (state) {
        Step.DONE -> Ic(Icons.Rounded.CheckCircle, 24, scheme.primary, what = "Done")
        Step.NOW -> Ic(Icons.Rounded.Sync, 24, scheme.primary, what = "Now")
        Step.TODO -> Ic(Icons.Rounded.RadioButtonUnchecked, 24, scheme.outlineVariant)
    }
    Txt(text, 16, if (state == Step.NOW) 600 else 400, if (state == Step.TODO) scheme.onSurfaceVariant else scheme.onSurface, 22)
}

/** What happens with a transfer, one thing after the other. */
private fun stepsOf(t: Transfer, item: DownloadItem?): List<Pair<Step, String>> {
    val name = Link.nameOf(t.device)
    val at = when (t.phase) { Phase.WAITING -> if (t.lost) 1 else 0; Phase.PREPARING -> 0; Phase.ASKING, Phase.MOVING, Phase.FAILED -> 1; Phase.CHECKING -> 2; Phase.DONE -> 9 }
    val finished = item?.status == Status.COMPLETED
    val percent = item?.takeIf { it.totalBytes > 0 && !finished && !t.linkOnly }?.let { " from ${(it.progress * 100).toInt()}%" }.orEmpty()
    val lines = if (!t.sending) listOf("Asked and accepted", if (t.linkOnly) "Receiving the link" else "Receiving the data", "Checking it") else buildList {
        add(if (finished || t.linkOnly && !t.move) "Ready on this PC" else "Paused on this PC")
        add(if (t.linkOnly) "Sending the link" else if (finished) "Sending the file" else "Sending the downloaded part")
        add(if (finished && !t.linkOnly) "$name checks it" else if (t.linkOnly) "$name takes it over" else "$name checks it and can go on$percent")
        if (t.move) add("Removed from this PC")
    }
    return lines.mapIndexed { i, text -> (if (i < at) Step.DONE else if (i == at) Step.NOW else Step.TODO) to text }
}

/** Shows how downloads go to another device or come from there. They go on when it's closed. */
@Composable
fun Transfers(ids: List<String>, onClose: () -> Unit) {
    val all by Link.transfers.collectAsState()
    val items by DownloadStore.items.collectAsState()
    DisposableEffect(ids) { Link.watch(ids); onDispose { Link.unwatch(ids) } }
    val mine = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }
    // What was moved isn't in the list any more at the end.
    val before = remember { HashMap<Long, DownloadItem>() }
    mine.forEach { t -> if (t.itemId !in before) items.firstOrNull { it.id == t.itemId }?.let { before[t.itemId] = it } }
    // They come in a moment, or are over and were told already.
    if (mine.isEmpty()) { LaunchedEffect(Unit) { delay(1_500); onClose() }; return }
    val over = mine.all { it.phase.over }
    val failed = mine.filter { it.phase == Phase.FAILED }
    val t = (if (over) failed.firstOrNull() else mine.firstOrNull { !it.phase.over && it.phase != Phase.WAITING } ?: mine.firstOrNull { !it.phase.over }) ?: mine.last()
    val device = Link.devices.collectAsState().value.firstOrNull { it.id == t.device }
    val name = Link.nameOf(t.device)
    val many = mine.size > 1

    Window(onClose, 460.dp, when {
        !over -> doing(t, if (many) "${mine.size} downloads" else "")
        failed.isNotEmpty() -> if (many) "${failed.size} of ${mine.size} not ${if (t.sending) "sent" else "received"}" else if (t.sending) "Not sent to $name" else "Didn't arrive from $name"
        !t.sending -> "Arrived from $name"
        t.move -> "Moved to $name"
        else -> "Shared with $name"
    }, deviceIcon(device), buttons = {
        if (!over) {
            Btn(if (many) "Cancel all" else "Cancel", look = Look.OUTLINE, modifier = Modifier.weight(1f)) { mine.filter { !it.phase.over }.forEach { Link.cancel(it.id) } }
            Btn("Hide", look = Look.TONAL, modifier = Modifier.weight(1f), onClick = onClose)
        } else {
            val again = failed.filter { f -> f.sending && device != null && items.any { it.id == f.itemId } }
            if (again.isNotEmpty()) Btn("Try again", look = Look.OUTLINE, modifier = Modifier.weight(1f)) {
                val new = Link.send(again.map { it.itemId }, device!!, t.linkOnly, t.move)
                if (new.isNotEmpty()) Ui.over = Over.Transfers(new) else onClose()
            }
            Btn("Done", modifier = Modifier.weight(1f), onClick = onClose)
        }
    }) {
        Small(if (many && !over) "${mine.indexOf(t) + 1} of ${mine.size} · ${t.title}" else if (many && failed.isEmpty()) "${mine.size} downloads" else t.title, Modifier.padding(start = 4.dp, bottom = 14.dp))
        if (over && failed.isNotEmpty()) Row(Modifier.fillMaxWidth().background(scheme.errorContainer, RoundedCornerShape(26.dp)).padding(20.dp), Arrangement.spacedBy(14.dp)) {
            Ic(Icons.Rounded.ErrorOutline, 24, scheme.onErrorContainer)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt(t.error ?: "Something went wrong", 16, color = scheme.onErrorContainer, line = 22)
                if (t.sending) Txt("Nothing is lost: it's still on this PC.", 14, color = scheme.onErrorContainer, line = 20)
            }
        } else {
            Column(Modifier.fillMaxWidth().background(scheme.surfaceContainerHighest, RoundedCornerShape(26.dp)).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Txt(if (over) "100%" else if (t.total > 0) "${(t.progress * 100).toInt()}%" else "Link", 44, 700, scheme.primary, 48, 1, Modifier.weight(1f), numbers = true)
                    Column(horizontalAlignment = Alignment.End) {
                        if (t.total > 0) Txt("${formatBytes(if (over) t.total else t.done)} of ${formatBytes(t.total)}", 15, 500, line = 22, numbers = true)
                        if (t.phase == Phase.MOVING && t.speed > 0) Txt(listOfNotNull(formatSpeed(t.speed), formatEta(t.total - t.done, t.speed)).joinToString(" · "), 13, color = scheme.onSurfaceVariant, line = 18, numbers = true)
                    }
                }
                WavyProgress(if (over) 1f else if (t.total > 0 && t.phase != Phase.PREPARING) t.progress else null, t.phase == Phase.MOVING)
                if (t.phase == Phase.WAITING || t.phase == Phase.ASKING) Small(transferLine(t))
            }
            Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 12.dp)) { stepsOf(t, items.firstOrNull { it.id == t.itemId } ?: before[t.itemId]).forEach { (state, text) -> StepRow(state, text) } }
        }
    }
}

/** For a moment at the bottom left: what has arrived, or what went wrong. It waits while the mouse is on it. */
@Composable
fun LinkNotice() {
    val notice by Link.notice.collectAsState()
    var shown by remember { mutableStateOf<Link.Notice?>(null) }
    val touch = remember { MutableInteractionSource() }
    val hovered by touch.collectIsHoveredAsState()
    LaunchedEffect(notice, hovered) {
        val n = notice ?: return@LaunchedEffect
        shown = n
        if (hovered) return@LaunchedEffect
        delay(if (n.good) 6_000 else 10_000)
        Link.seen(n)
    }
    AnimatedVisibility(notice != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        val n = notice ?: shown ?: return@AnimatedVisibility
        Row(
            Modifier.padding(6.dp).fillMaxWidth().shadow(6.dp, RoundedCornerShape(20.dp)).background(scheme.inverseSurface).hoverable(touch).clickable(role = Role.Button) { Link.seen(n); n.itemId?.let(Ui::showDetails) }.padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
        ) {
            Ic(if (n.good) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, 24, scheme.inverseOnSurface)
            Column(Modifier.weight(1f)) {
                Txt(n.title, 14, 600, scheme.inverseOnSurface, 20, 2); Txt(n.text, 13, color = scheme.inverseOnSurface, line = 18, max = if (n.good) 1 else 4)
            }
            Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button) { Link.seen(n) }, Alignment.Center) { Ic(Icons.Rounded.Close, 20, scheme.inverseOnSurface, what = "Close") }
        }
    }
}

/** Asked before something is taken in, if "Receive without asking" is off. */
@Composable
fun LinkQuestion() {
    val q = Link.question.collectAsState().value ?: return
    key(q) { Ask(deviceIcon(q.from), "Accept a download from ${q.from.name}?", {}, clickOutside = false, buttons = {
        TextBtn("Decline") { q.say(false) }
        TextBtn("Accept") { q.say(true) }
    }) { AskText(q.title, 3); AskText(if (q.linkOnly) "Only the link" else formatBytes(q.bytes)) } }
}
