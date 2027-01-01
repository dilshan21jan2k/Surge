package com.surge.dm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.MenuOpen
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.Updates
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.link.Link
import com.surge.dm.ui.components.*
import com.surge.dm.ui.theme.bar
import com.surge.dm.ui.theme.online
import com.surge.dm.util.extractUrl
import com.surge.dm.util.formatSpeed
import kotlinx.coroutines.delay
import java.awt.datatransfer.DataFlavor
import java.io.File
import kotlin.math.roundToInt

/** What Surge's own title bar needs from the window around it. */
class Frame(val minimize: () -> Unit = {}, val enlarge: () -> Unit = {}, val close: () -> Unit = {}) {
    var big by mutableStateOf(false)
    /** What the mouse does to the buttons, where Windows watches them: 0 nothing, 1-3 it's on one of them, 4-6 pressed. */
    var state by mutableIntStateOf(0)
    /** Windows watches the buttons, not Surge. */
    var native by mutableStateOf(false)
    /** Told whenever the parts of the title bar move: what can be clicked in it, and its three buttons. */
    var moved: (holes: List<Rect>, buttons: List<Rect>) -> Unit = { _, _ -> }
    private val holes = LinkedHashMap<String, Rect>()
    private val buttons = arrayOf(Rect.Zero, Rect.Zero, Rect.Zero)
    fun hole(name: String) = Modifier.onGloballyPositioned { c -> c.boundsInWindow().let { if (holes.put(name, it) != it) tell() } }
    fun button(i: Int) = Modifier.onGloballyPositioned { c -> c.boundsInWindow().let { if (buttons[i] != it) { buttons[i] = it; tell() } } }
    /** Windows over the window: where they are, nothing behind them counts. */
    fun over(areas: List<Rect>) { holes.keys.removeAll { it.startsWith("over") }; areas.forEachIndexed { i, a -> holes["over$i"] = a }; tell() }
    fun tell() = moved(holes.values.toList(), buttons.toList())
    val search = FocusRequester()
    /** The same, in the settings. */
    val find = FocusRequester()
    var typing by mutableStateOf(false)
}
/** How high the part of the window is that it can be moved by. */
val TOP = 60.dp
/** Around the sheets that lie on the bar. */
private val EDGE = 10.dp
/** From this width on, the side bar has room for words. */
private val ROOMY = 1000.dp

@Composable
fun Surge(frame: Frame) {
    LaunchedEffect(Ui.type) { Ui.selected = emptySet() }
    LaunchedEffect(Unit) { snapshotFlow { Sheets.areas.values.toList() }.collect { frame.over(it) } }
    Box(Modifier.fillMaxSize().background(scheme.bar).dropLinks()) {
        CompositionLocalProvider(LocalTextStyle provides androidx.compose.material3.MaterialTheme.typography.bodyMedium) {
            Steps({ if (it >= ROOMY) 1 else 0 }, Modifier.fillMaxSize()) { Bars(frame, it == 1) }
            if (Drop.over) DropHere()
            if (Ui.settings) SettingsWindow(frame.find)
            Overs()
            Peeking()
            Snack()
        }
    }
}

/** The title bar and the side bar have one shade. What they are about lies on them as a sheet of its own. */
@Composable
private fun Bars(frame: Frame, roomy: Boolean) {
    val wanted by Prefs.sideOpen.flow.collectAsState()
    LaunchedEffect(roomy) { if (roomy) Ui.sideOver = false }
    val open = if (roomy) wanted else Ui.sideOver
    val far = animateFloatAsState(if (open) 1f else 0f, spring(1f, 520f), label = "side")
    val pane = animateFloatAsState(if (Ui.details != null) 1f else 0f, spring(1f, 520f), label = "details")
    Column(Modifier.fillMaxSize()) {
        Top(frame, open, { far.value }, { pane.value }) { if (roomy) Prefs.sideOpen.set(!open) else Ui.sideOver = !open }
        Row(Modifier.weight(1f)) {
            Side(open) { far.value }
            Home({ pane.value }, Modifier.weight(1f).fillMaxHeight().padding(end = EDGE, bottom = EDGE))
        }
    }
}

/** What lies on the bar. */
@Composable
fun Modifier.sheet() = clip(RoundedCornerShape(26.dp)).background(scheme.background)

/** From this width on, there is room for the list and the details beside each other. */
private val BOTH = 800.dp
/** What the list keeps at least. */
private val LIST = 420.dp

/** How far the list reaches, in [home] (without the space around it), while the details are [pane] of the way in. */
private fun Density.listWidth(home: Int, pane: Float): Int {
    if (home < BOTH.toPx()) return home
    val edge = EDGE.roundToPx()
    return home - ((with(Columns.details) { wouldBe(home - edge, LIST.roundToPx()) } + edge) * pane).roundToInt()
}

/** The list, and the details beside it while there is room for both, else in its place. [pane] goes from 0 (only the list) to 1 (both). */
@Composable
private fun Home(pane: () -> Float, modifier: Modifier) = Steps({ if (it >= BOTH) 1 else 0 }, modifier) { step ->
    val id = Ui.details
    if (step == 0 && id != null) { Box { Details(id, Modifier.fillMaxSize()); Corners(Modifier.fillMaxSize()) { } }; return@Steps }
    // They stay until they have slid out.
    val there by remember { derivedStateOf { Ui.details != null || pane() > 0.001f } }
    val last = remember { LongArray(1) }
    if (id != null) last[0] = id
    Layout({
        Box(Modifier.sheet()) {
            Downloads(Modifier.fillMaxSize())
            Corners(Modifier.fillMaxSize()) { AddButton(Modifier) }
        }
        if (step == 1 && there && last[0] != 0L) {
            Grip(Columns.details, "Width of the details", Modifier, 48.dp)
            Details(last[0], Modifier.fillMaxSize())
        }
    }, Modifier.fillMaxSize()) { m, c ->
        val h = c.maxHeight; val edge = EDGE.roundToPx()
        val w = if (m.size > 1) listWidth(c.maxWidth, pane()) else c.maxWidth
        val list = m[0].measure(Constraints.fixed(w, h))
        val grip = m.getOrNull(1)?.measure(Constraints.fixed(edge, h))
        val details = m.getOrNull(2)?.measure(Constraints.fixed(with(Columns.details) { width(c.maxWidth - edge, LIST.roundToPx()) }, h))
        layout(c.maxWidth, h) { list.place(0, 0); grip?.place(w, 0); details?.place(w + edge, 0) }
    }
}

/** At the bottom: on the right the button, and on the left for a moment what came from another device, beside it or above it. */
@Composable
private fun Corners(modifier: Modifier, button: @Composable () -> Unit) = Layout({ Box { button() }; Box { LinkNotice() } }, modifier) { m, c ->
    val b = m[0].measure(Constraints())
    val edge = 16.dp.roundToPx()
    val beside = c.maxWidth - b.width - edge
    val fits = beside >= 300.dp.roundToPx()
    val n = m[1].measure(Constraints(maxWidth = minOf(if (fits) beside else c.maxWidth - 2 * edge, 400.dp.roundToPx()).coerceAtLeast(0)))
    layout(c.maxWidth, c.maxHeight) {
        b.place(c.maxWidth - b.width, c.maxHeight - b.height)
        n.place(edge, c.maxHeight - n.height - edge - if (fits || b.height == 0) 0 else b.height - edge)
    }
}

/** Stays at the bottom right, whatever the list does. */
@Composable
private fun AddButton(modifier: Modifier) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val over by touch.collectIsHoveredAsState()
    val corner by animateDpAsState(if (pressed) 20.dp else 30.dp, spring(stiffness = 900f), label = "corner")
    val high by animateDpAsState(if (over && !pressed) 9.dp else 5.dp, label = "high")
    val shape = RoundedCornerShape(corner)
    Hint("Ctrl+N", modifier.padding(22.dp)) {
        Row(
            Modifier.height(60.dp).shadow(high, shape).clip(shape).background(scheme.primaryContainer).hoverable(touch)
                .clickable(touch, androidx.compose.material3.ripple(), role = Role.Button) { Ui.add() }.padding(start = 20.dp, end = 26.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Ic(Icons.Rounded.Add, 28, scheme.onPrimaryContainer)
            Txt("New download", 16, 600, scheme.onPrimaryContainer, line = 22, max = 1)
        }
    }
}
/** The list ends above that button. */
val BELOW_LIST = 98.dp

// ── Left ──

private val TYPE_ICONS = listOf(Icons.Rounded.Download, Icons.Rounded.Movie, Icons.Rounded.MusicNote, Icons.Rounded.Description, Icons.Rounded.WebAsset, Icons.Rounded.FolderZip, Icons.Rounded.Hub, Icons.AutoMirrored.Rounded.InsertDriveFile)

/** The side bar without words beside its icons. */
private val RAIL = 76.dp
private fun sideWidth(far: Float) = lerp(RAIL, Columns.side.dp, far)
/** The least height of a line. */
private val LOW = 43.dp
/** Its entries begin lower than the sheet beside it, by half of one of them, unless they need that room themselves. */
private val LOWER = 21.dp

/**
 * The side bar. [far] goes from 0 (only icons) to 1 (words beside the icons). It is only read where things are
 * measured and painted, so opening and closing it is one smooth movement.
 */
@Composable
private fun Side(open: Boolean, far: () -> Float) = Box(Modifier.fillMaxHeight().layout { m, c ->
    val w = sideWidth(far()).roundToPx()
    val p = m.measure(c.copy(minWidth = w, maxWidth = w))
    layout(w, p.height) { p.place(0, 0) }
}) {
    // How high one line may be: so that all of them fit if possible, and else so that none is cut in half.
    val each = remember { mutableIntStateOf(0) }
    val end = remember { mutableIntStateOf(0) }
    val lower = remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().padding(top = 4.dp, bottom = EDGE).layout { m, c -> end.intValue = c.maxHeight / 14; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) } }) {
        Box(Modifier.weight(1f).layout { m, c ->
            val least = LOW.toPx()
            lower.intValue = (c.maxHeight - least * Type.entries.size).toInt().coerceIn(0, LOWER.roundToPx())
            val room = c.maxHeight - lower.intValue
            val fit = (room / least).toInt().coerceIn(1, Type.entries.size)
            each.intValue = room / fit; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) }
        }.verticalScroll(rememberScrollState())) {
            Column(Modifier.layout { m, c -> val p = m.measure(c); layout(p.width, p.height + lower.intValue) { p.place(0, lower.intValue) } }) { Type.entries.forEachIndexed { i, t -> Nav(TYPE_ICONS[i], t.label, Ui.type == t, open, far, { each.intValue }) { Ui.list(t) } } }
        }
        Total(open)
        NewVersion(open, far) { end.intValue }
        Nav(Icons.Rounded.PowerSettingsNew, "Shut down", false, open, far, { end.intValue }) { Ui.close() }
        val near by Link.near.collectAsState()
        val devices = Ui.settings && Ui.page == Page.DEVICES
        Nav(Icons.Rounded.Devices, "Connected devices", devices, open, far, { end.intValue }, dot = near.isNotEmpty(), hint = if (near.isEmpty()) "Connect a device" else "Connected with ${near.joinToString { it.name }}") { Ui.openDevices() }
        Nav(Icons.Rounded.Settings, "Settings", Ui.settings && !devices, open, far, { end.intValue }) { Ui.openSettings() }
    }
    if (open) Grip(
        "Width of the side bar", { sideFrom = Columns.side }, { by -> Columns.side = (sideFrom + by / sideDensity).roundToInt().coerceIn(Columns.SIDE_LEAST, Columns.SIDE_MOST) },
        { Prefs.sideWidth.set(Columns.side) }, { Columns.side = Columns.SIDE; Prefs.sideWidth.set(0) },
        Modifier.align(Alignment.CenterEnd).width(EDGE).fillMaxHeight(), 48.dp, Color.Transparent,
    )
    sideDensity = LocalDensity.current.density
}
private var sideFrom = 0
private var sideDensity = 1f

/** One line of the side bar: an icon, with its word beside it as far as there is room. Without, the word shows when the mouse waits on it. */
@Composable
private fun Nav(icon: ImageVector, text: String, on: Boolean, open: Boolean, far: () -> Float, room: () -> Int, strong: Boolean = false, dot: Boolean = false, hint: String = text, onClick: () -> Unit) = Hint(hint, on = !open || dot) {
    val touch = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (strong) scheme.primary else if (on) scheme.secondaryContainer.on(scheme.bar) else Color.Transparent, label = "nav")
    val tint = if (strong) scheme.onPrimary else if (dot) scheme.primary else if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    Layout({
        Box(Modifier.clip(CircleShape).background(back).indication(touch, androidx.compose.material3.ripple()))
        // Something is connected: a dot at its corner, with a little of the bar around it.
        Box { Ic(icon, 23, tint); if (dot) Box(Modifier.align(Alignment.TopEnd).offset(4.dp, (-3).dp).size(11.dp).background(if (on) back else scheme.bar, CircleShape).padding(2.dp).background(scheme.online, CircleShape)) }
        Txt(text, 14, if (on || strong) 600 else 500, if (dot && !on) scheme.onSurfaceVariant else tint, max = 1, modifier = Modifier.graphicsLayer { alpha = ((far() - 0.45f) / 0.55f).coerceIn(0f, 1f) })
    }, if (strong) Modifier.clickable(touch, null, role = Role.Button, onClick = onClick) else Modifier.selectable(on, touch, null, role = Role.Tab, onClick = onClick)) { m, c ->
        val w = c.maxWidth
        val side = 12.dp.roundToPx(); val middle = RAIL.roundToPx() / 2; val gap = 14.dp.roundToPx()
        val high = room().coerceIn(LOW.roundToPx(), 48.dp.roundToPx())
        val pill = m[0].measure(Constraints.fixed(maxOf(0, w - 2 * side), minOf(42.dp.roundToPx(), high)))
        val ic = m[1].measure(Constraints())
        val word = m[2].measure(Constraints(maxWidth = maxOf(0, w - middle - ic.width / 2 - gap - side - 12.dp.roundToPx())))
        layout(w, high) {
            pill.place(side, (high - pill.height) / 2)
            ic.place(middle - ic.width / 2, (high - ic.height) / 2)
            word.place(middle + ic.width / 2 + gap, (high - word.height) / 2)
        }
    }
}
private fun mixed(a: Float, b: Float, f: Float) = a + (b - a) * f
/** What is selected on the bar has to be seen on it. */
private fun Color.on(bar: Color): Color {
    val d = kotlin.math.abs(luminance() - bar.luminance())
    return if (d > 0.10f) this else if (bar.luminance() > 0.5f) lerp(this, Color.Black, 0.07f) else lerp(this, Color.White, 0.10f)
}

/** Only there when a new version of Surge waits to be installed. */
@Composable
private fun NewVersion(open: Boolean, far: () -> Float, room: () -> Int) {
    val state by Updates.state.collectAsState()
    AnimatedVisibility(state is Updates.State.Ready || state is Updates.State.Installing, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Nav(Icons.Rounded.SystemUpdateAlt, if (state is Updates.State.Installing) "Updating…" else "Restart to update", false, open, far, room, strong = true) { if (state is Updates.State.Ready) Ui.over = Over.Update }
    }
}

/** How fast everything together is, for as long as something is downloading. Not beside the icons alone. */
@Composable
private fun Total(open: Boolean) {
    val items by DownloadStore.items.collectAsState()
    val busy = items.any { it.status == Status.DOWNLOADING }
    var shown by remember { mutableStateOf(busy) }
    // Between two downloads it doesn't go away for a moment.
    LaunchedEffect(busy) { if (!busy) delay(2500); shown = busy }
    LaunchedEffect(Unit) { while (true) { Speeds.add(totalSpeed()); delay(667) } }
    AnimatedVisibility(shown && open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).layout { m, c ->
            // As wide as in the open side bar from the beginning, so that nothing in it moves while the side bar opens.
            val w = (Columns.side.dp - 24.dp).roundToPx(); val p = m.measure(c.copy(minWidth = w, maxWidth = w)); layout(c.maxWidth, p.height) { p.place(0, 0) }
        }.background(scheme.background, RoundedCornerShape(22.dp)).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            Txt("Total speed", 13, color = scheme.onSurfaceVariant, max = 1)
            Txt(formatSpeed(items.sumOf { it.speed }), 22, 600, line = 28, max = 1)
            SpeedGraph(Speeds.last, Modifier.padding(top = 6.dp).fillMaxWidth().height(34.dp))
        }
    }
}
fun totalSpeed() = DownloadStore.items.value.sumOf { it.speed }
/** The last minute of everything together. */
private object Speeds { var last by mutableStateOf(List(90) { 0f }); fun add(v: Long) { last = last.drop(1) + v.toFloat() } }

// ── Top ──

/** The search field stands in the middle above the list, and moves with it. */
@Composable
private fun Top(frame: Frame, open: Boolean, far: () -> Float, pane: () -> Float, onSide: () -> Unit) = Layout({
    Row(Modifier.padding(start = RAIL / 2 - 21.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        IconBtn(if (open) Icons.AutoMirrored.Rounded.MenuOpen else Icons.Rounded.Menu, if (open) "Collapse the side bar" else "Expand the side bar", modifier = frame.hole("side"), onClick = onSide)
        Txt("Surge", 24, 600, line = 30, max = 1)
    }
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    SideEffect { frame.typing = focused }
    SearchField(Ui.query, "Search downloads", frame.search, frame.hole("search").height(42.dp), scheme.background, touch) { Ui.query = it }
    Row {
        WindowButton(frame, 0, "Minimize", frame.minimize)
        WindowButton(frame, 1, if (frame.big) "Restore" else "Maximize", frame.enlarge)
        WindowButton(frame, 2, "Close", frame.close)
    }
}, Modifier.fillMaxWidth().height(TOP)) { m, c ->
    val free = Constraints(maxHeight = c.maxHeight)
    val left = m[0].measure(free); val right = m[2].measure(free)
    val side = sideWidth(far()).roundToPx()
    val list = listWidth(c.maxWidth - side - EDGE.roundToPx(), pane())
    val middle = side + list / 2
    val beside = minOf(middle - left.width, c.maxWidth - right.width - middle) - 18.dp.roundToPx()
    val w = minOf((list * 0.5f).roundToInt().coerceIn(300.dp.roundToPx(), 640.dp.roundToPx()), 2 * beside).coerceAtLeast(120.dp.roundToPx())
    val search = m[1].measure(Constraints(minWidth = w, maxWidth = w, maxHeight = c.maxHeight))
    layout(c.maxWidth, c.maxHeight) {
        left.place(0, (c.maxHeight - left.height) / 2)
        search.place(middle - w / 2, (c.maxHeight - search.height) / 2)
        right.place(c.maxWidth - right.width, 0)
    }
}

@Composable
fun SearchField(value: String, hint: String, focus: FocusRequester, modifier: Modifier, back: Color, touch: MutableInteractionSource = remember { MutableInteractionSource() }, onChange: (String) -> Unit) {
    val focused by touch.collectIsFocusedAsState()
    Row(
        modifier.fillMaxWidth().clip(CircleShape).background(back)
            .then(if (focused) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier).padding(start = 16.dp, end = 3.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Ic(Icons.Rounded.Search, 22, scheme.onSurfaceVariant)
        BasicTextField(
            value, onChange, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = hint }, singleLine = true, interactionSource = touch, cursorBrush = SolidColor(scheme.primary),
            textStyle = LocalTextStyle.current.merge(TextStyle(fontSize = 15.sp, lineHeight = 22.sp, color = scheme.onSurface)),
            decorationBox = { inner -> Box { if (value.isEmpty()) Txt(hint, 15, color = scheme.onSurfaceVariant, line = 22, max = 1); inner() } },
        )
        if (value.isNotEmpty()) IconBtn(Icons.Rounded.Close, "Clear", side = 36.dp, size = 20) { onChange("") }
    }
}

@Composable
private fun WindowButton(frame: Frame, i: Int, label: String, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val over by touch.collectIsHoveredAsState()
    val on = if (frame.native) frame.state == i + 1 || frame.state == i + 4 else over
    val held by touch.collectIsPressedAsState()
    val pressed = if (frame.native) frame.state == i + 4 else held
    val back = if (!on) Color.Transparent else if (i == 2) Color(0xFFC42B1C).copy(alpha = if (pressed) 0.85f else 1f) else scheme.onSurface.copy(alpha = if (pressed) 0.17f else 0.1f) // seen on the bar in every colour, light and dark
    val front = if (on && i == 2) Color.White else scheme.onSurface
    val big = frame.big
    Box(
        frame.button(i).size(46.dp, 34.dp).background(back).hoverable(touch).clickable(touch, null, role = Role.Button, onClick = onClick).semantics { contentDescription = label }, Alignment.Center,
    ) {
        Box(Modifier.size(10.dp).drawBehind {
            // One pixel wide and exactly on the pixels, as Windows draws them.
            val px = maxOf(1f, kotlin.math.floor(density))
            val n = kotlin.math.round(size.width); val h = px / 2; val s = Stroke(px)
            when (i) {
                0 -> { val y = kotlin.math.round(n / 2) + h; drawLine(front, Offset(0f, y), Offset(n, y), px) }
                1 -> if (!big) drawRoundRect(front, Offset(h, h), Size(n - px, n - px), CornerRadius(px), s) else {
                    val d = kotlin.math.round(n / 5)
                    drawRoundRect(front, Offset(h, h + d), Size(n - px - d, n - px - d), CornerRadius(px), s)
                    drawLine(front, Offset(d + px, h), Offset(n - px, h), px); drawLine(front, Offset(n - h, px), Offset(n - h, n - d - px), px)
                }
                else -> { drawLine(front, Offset(0f, 0f), Offset(n, n), px); drawLine(front, Offset(n, 0f), Offset(0f, n), px) }
            }
        })
    }
}

// ── Over the window ──

@Composable
private fun Overs() {
    val close = { Ui.over = null }
    when (val o = Ui.over) {
        null -> Unit
        is Over.Add -> key(o) { AddDownload(o.request, close) }
        is Over.Delete -> DeleteDownloads(o.ids, close)
        is Over.Again -> StartOver(o.id, close)
        Over.Privacy -> PrivacyCard(close)
        Over.Licenses -> LicensesCard(close)
        Over.Creator -> CreatorCard(close)
        is Over.Crash -> CrashAsk(o.report, close)
        Over.Update -> UpdateAsk(close)
        is Over.ShowCode -> key(o) { ShowCode(close, o.preview) }
        Over.TypeCode -> TypeCode(close)
        is Over.Send -> key(o) { SendDownloads(o.ids, close) }
        is Over.Transfers -> key(o) { Transfers(o.ids, close) }
    }
    LinkQuestion()
    val count by Shutdown.countdown.collectAsState()
    count?.let { CountdownAsk(it) }
    if (Ui.leaving) Leave { Ui.leaving = false }
}

@Composable
private fun Snack() {
    val message by Notifier.message.collectAsState()
    val (id, text) = message ?: return
    LaunchedEffect(id) { delay(if (text.length > 60) 5000 else 2600); Notifier.said(id) }
    // In front of whatever is open at the moment.
    key(id) {
        Popup(Alignment.BottomCenter, properties = PopupProperties(focusable = false)) {
            Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 20.dp, top = 8.dp).shadow(6.dp, RoundedCornerShape(14.dp)).background(scheme.inverseSurface, RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 12.dp)) {
                Txt(text, 14, 500, scheme.inverseOnSurface, max = 3)
            }
        }
    }
}

// ── Links and files from elsewhere ──

private object Drop { var over by mutableStateOf(false) }

@Composable
private fun DropHere() {
    val line = scheme.primary
    Popup(Alignment.Center) {
        Column(
            Modifier.fillMaxSize().padding(14.dp).background(scheme.primaryContainer.copy(alpha = 0.96f), RoundedCornerShape(26.dp)).drawBehind {
                val g = 12.dp.toPx()
                drawRoundRect(line, Offset(g, g), Size(size.width - 2 * g, size.height - 2 * g), CornerRadius(16.dp.toPx()), Stroke(3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 7.dp.toPx()))))
            }, Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) { Ic(Glyphs.Surge, 60, scheme.onPrimaryContainer); Txt("Drop to download", 22, 600, scheme.onPrimaryContainer) }
    }
}

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Modifier.dropLinks(): Modifier {
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { Drop.over = true }
            override fun onExited(event: DragAndDropEvent) { Drop.over = false }
            override fun onEnded(event: DragAndDropEvent) { Drop.over = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                Drop.over = false
                val t = event.awtTransferable
                val files = if (t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) runCatching { (t.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>() }.getOrDefault(emptyList()) else emptyList()
                val text = if (files.isEmpty() && t.isDataFlavorSupported(DataFlavor.stringFlavor)) runCatching { t.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull() else null
                return dropped(files, text)
            }
        }
    }
    return dragAndDropTarget({ e -> Ui.over == null && (e.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) || e.awtTransferable.isDataFlavorSupported(DataFlavor.stringFlavor)) }, target)
}

/** Files or words that were dropped on the window, or given to Surge when it was started. False if there is nothing in it for Surge. */
fun dropped(files: List<File>, text: String?): Boolean {
    val torrents = files.filter { it.name.endsWith(".torrent", true) }
    val links = text?.lines().orEmpty().mapNotNull { extractUrl(it.trim()) }.distinct()
    when {
        torrents.size == 1 -> Ui.add(AddRequest(torrent = torrents[0]))
        torrents.size > 1 -> addTorrents(torrents)
        links.size == 1 -> Ui.add(AddRequest(links[0]))
        links.size > 1 -> Ui.add(AddRequest(mode = AddMode.BATCH, links = links.joinToString("\n")))
        else -> { Notifier.say(if (files.isNotEmpty()) "Surge opens .torrent files and links" else "There is no link in that"); return false }
    }
    return true
}

/** Several .torrent files at once go straight into the queue. */
private fun addTorrents(files: List<File>) = kotlin.concurrent.thread(name = "torrents", isDaemon = true) {
    val n = files.count { f -> runCatching { check(f.length() < 60L shl 20); val b = f.readBytes(); DownloadEngine.addTorrent(null, b, TorrentEngine.parse(b).name, Prefs.downloadDir.value, startNow = false) }.isSuccess }
    Notifier.say(if (n == files.size) "$n downloads added" else "$n downloads added. ${files.size - n} of the files aren't valid .torrent files.")
}

/** Keys that work anywhere in the window. */
fun keys(e: KeyEvent, frame: Frame): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    Sheets.menus.lastOrNull()?.let { close -> if (e.key == Key.Escape) close(); return e.key == Key.Escape }
    if (Ui.over != null || Ui.leaving || Shutdown.countdown.value != null || Link.question.value != null) return false
    val ctrl = e.isCtrlPressed || e.isMetaPressed
    if (Ui.settings) {
        when {
            e.key == Key.Escape -> if (Ui.find.isNotEmpty()) Ui.find = "" else if (Ui.inPage && !Ui.bothSettings) Ui.inPage = false else Ui.closeSettings()
            ctrl && e.key == Key.F -> runCatching { frame.find.requestFocus() }
            else -> return false
        }
        return true
    }
    when {
        e.key == Key.Escape -> when {
            Ui.query.isNotEmpty() -> Ui.query = ""
            Ui.selected.isNotEmpty() -> Ui.selected = emptySet()
            Ui.details != null -> Ui.details = null
            else -> return false
        }
        ctrl && e.key == Key.N -> Ui.add()
        ctrl && e.key == Key.F -> runCatching { frame.search.requestFocus() }
        frame.typing -> return false
        ctrl && e.key == Key.V -> { val t = Clip.get() ?: return false; if (extractUrl(t) == null) return false; dropped(emptyList(), t) }
        ctrl && e.key == Key.A -> Ui.selected = shownNow().ids.toSet()
        e.key == Key.Delete -> { val ids = Ui.selected.ifEmpty { setOfNotNull(Ui.details) }; if (ids.isEmpty()) return false; Ui.over = Over.Delete(ids) }
        else -> return false
    }
    return true
}
