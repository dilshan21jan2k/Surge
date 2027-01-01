package com.surge.dm.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

val scheme @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme

/** Text by its size, height of a line and weight. */
@Composable
fun Txt(
    text: String, size: Int = 14, w: Int = 400, color: Color = Color.Unspecified, line: Int = 0, max: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier, align: TextAlign? = null, numbers: Boolean = false,
) = Text(
    text, modifier, color, maxLines = max, overflow = TextOverflow.Ellipsis, textAlign = align,
    style = LocalTextStyle.current.merge(TextStyle(
        fontSize = size.sp, lineHeight = (if (line > 0) line else (size * 1.38f).toInt()).sp, fontWeight = FontWeight(w), letterSpacing = 0.sp,
        // Numbers that change every second stay in their places.
        fontFeatureSettings = if (numbers) "tnum" else null,
    )),
)

@Composable
fun Ic(icon: ImageVector, size: Int = 24, tint: Color = LocalContentColor.current, modifier: Modifier = Modifier, what: String? = null) =
    Icon(icon, what, modifier.size(size.dp), tint)

/** Says what a button without words does, when the mouse rests on it. */
@Composable
fun Hint(text: String?, modifier: Modifier = Modifier, on: Boolean = true, content: @Composable () -> Unit) {
    if (text == null) { Box(modifier) { content() }; return }
    TooltipArea(
        tooltip = {
            if (on) Box(Modifier.shadow(4.dp, RoundedCornerShape(8.dp)).background(scheme.inverseSurface, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                Txt(text, 12, color = scheme.inverseOnSurface)
            }
        },
        modifier = modifier, delayMillis = 550, tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 18.dp)),
    ) { content() }
}

enum class Look { PLAIN, TONAL, FILLED, OUTLINE }

@Composable
fun IconBtn(icon: ImageVector, label: String, look: Look = Look.PLAIN, side: Dp = 42.dp, size: Int = 24, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null, color: Color? = null, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 12.dp else side / 2, spring(stiffness = 900f), label = "corner")
    val back = color ?: when (look) { Look.FILLED -> scheme.primary; Look.TONAL -> scheme.secondaryContainer; else -> Color.Transparent }
    val front = when (look) { Look.FILLED -> scheme.onPrimary; Look.TONAL -> scheme.onSecondaryContainer; else -> LocalContentColor.current }
    Hint(label, modifier) {
        Box(
            Modifier.size(side).clip(shape ?: RoundedCornerShape(corner)).background(back)
                .clickable(touch, androidx.compose.material3.ripple(), enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { Ic(icon, size, if (enabled) front else front.copy(alpha = 0.4f)) }
    }
}

@Composable
fun Btn(text: String, icon: ImageVector? = null, look: Look = Look.FILLED, height: Dp = 48.dp, modifier: Modifier = Modifier, enabled: Boolean = true, hint: String? = null, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 14.dp else height / 2, spring(stiffness = 900f), label = "corner")
    val shape = RoundedCornerShape(corner)
    val back = if (!enabled) scheme.surfaceContainerHighest.copy(alpha = 0.6f) else when (look) { Look.FILLED -> scheme.primary; Look.TONAL -> scheme.secondaryContainer; else -> Color.Transparent }
    val front = if (!enabled) scheme.onSurfaceVariant.copy(alpha = 0.6f) else when (look) { Look.FILLED -> scheme.onPrimary; Look.TONAL -> scheme.onSecondaryContainer; else -> scheme.primary }
    Hint(hint, modifier) {
        Row(
            Modifier.fillMaxWidthIf(modifier != Modifier && text.isNotEmpty()).height(height).clip(shape).background(back).then(if (look == Look.OUTLINE) Modifier.border(1.dp, scheme.outline, shape) else Modifier)
                .clickable(touch, androidx.compose.material3.ripple(), enabled, role = Role.Button, onClick = onClick).semantics { if (hint != null) contentDescription = hint }.padding(horizontal = 20.dp),
            Arrangement.Center, Alignment.CenterVertically,
        ) {
            if (icon != null) Ic(icon, 22, front)
            if (icon != null && text.isNotEmpty()) Spacer(Modifier.width(8.dp))
            if (text.isNotEmpty()) Txt(text, 14, 600, front, max = 1)
        }
    }
}
private fun Modifier.fillMaxWidthIf(yes: Boolean) = if (yes) fillMaxWidth() else this

@Composable
fun TextBtn(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Box(modifier.height(40.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp), Alignment.Center) {
        Txt(text, 14, 600, if (enabled) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.5f), max = 1)
    }

@Composable
fun CheckMark(on: Boolean) = Box(
    Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(if (on) scheme.primary else Color.Transparent).then(if (on) Modifier else Modifier.border(2.dp, scheme.onSurfaceVariant, RoundedCornerShape(5.dp))),
    Alignment.Center,
) { if (on) Ic(Icons.Rounded.Check, 18, scheme.onPrimary) }

/** One of a few choices, in one bar. */
@Composable
fun Seg(options: List<String>, chosen: Int, modifier: Modifier = Modifier, icons: List<ImageVector>? = null, check: Boolean = true, onPick: (Int) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(modifier.height(40.dp).clip(shape).border(1.dp, scheme.outline, shape)) {
        options.forEachIndexed { i, o ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(scheme.outline))
            val on = i == chosen
            val back by animateColorAsState(if (on) scheme.secondaryContainer else scheme.secondaryContainer.copy(alpha = 0f), label = "choice")
            Row(
                // The line around it stays visible.
                Modifier.weight(1f).fillMaxHeight().padding(vertical = 1.dp).background(back).clickable(role = Role.RadioButton) { onPick(i) }.padding(horizontal = 6.dp),
                Arrangement.Center, Alignment.CenterVertically,
            ) {
                val tint = if (on) scheme.onSecondaryContainer else LocalContentColor.current
                val icon = if (on && check) Icons.Rounded.Check else icons?.get(i)
                if (icon != null) { Ic(icon, 18, tint); Spacer(Modifier.width(8.dp)) }
                Txt(o, 14, 500, tint, max = 1)
            }
        }
    }
}

/** A heading above a group. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier) = Txt(text, 16, 600, line = 24, modifier = modifier.padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 10.dp))

/** Big corners at the ends of a group, small ones between its cards. */
fun groupShape(index: Int, count: Int, outer: Dp = 26.dp, inner: Dp = 6.dp): Shape = RoundedCornerShape(
    topStart = if (index == 0) outer else inner, topEnd = if (index == 0) outer else inner,
    bottomStart = if (index == count - 1) outer else inner, bottomEnd = if (index == count - 1) outer else inner,
)

/** What cards are painted with. On a sheet that has a shade itself, they have a stronger one. */
val LocalCard = compositionLocalOf { Color.Unspecified }
val cardColor: Color @Composable @ReadOnlyComposable get() = LocalCard.current.let { if (it == Color.Unspecified) scheme.surfaceContainer else it }

@Composable
fun GroupCard(index: Int, count: Int, modifier: Modifier = Modifier, color: Color = cardColor, outer: Dp = 26.dp, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.padding(bottom = if (index == count - 1) 0.dp else 3.dp).fillMaxWidth().clip(groupShape(index, count, outer)).background(color)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    content = content,
)

/** Cards of one group: knows which is the first and which the last. */
class Cards { val list = mutableListOf<@Composable (Int, Int) -> Unit>(); fun card(c: @Composable (Int, Int) -> Unit) { list += c } }
@Composable
fun Group(build: Cards.() -> Unit) = Column { val c = Cards().apply(build).list; c.forEachIndexed { i, it -> it(i, c.size) } }

// ── Menus ──

private class Place(val at: IntOffset?, val end: Boolean, val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = if (at != null) anchorBounds.left + at.x else if (end) anchorBounds.right - popupContentSize.width else anchorBounds.left
        var y = if (at != null) anchorBounds.top + at.y else anchorBounds.bottom + gap
        if (y + popupContentSize.height > windowSize.height - gap) y = (if (at != null) y else anchorBounds.top - gap) - popupContentSize.height
        return IntOffset(x.coerceIn(gap, maxOf(gap, windowSize.width - popupContentSize.width - gap)), y.coerceIn(gap, maxOf(gap, windowSize.height - popupContentSize.height - gap)))
    }
}

/** A menu below what it belongs to, or [at] the mouse. */
@Composable
fun Menu(open: Boolean, onClose: () -> Unit, at: Offset? = null, end: Boolean = false, width: Dp = 216.dp, items: @Composable MenuScope.() -> Unit) {
    if (!open) return
    val leave by rememberUpdatedState(onClose)
    DisposableEffect(Unit) { val me = { leave() }; Sheets.menus += me; onDispose { Sheets.menus -= me } }
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
    Popup(remember(at, end) { Place(at?.let { IntOffset(it.x.toInt(), it.y.toInt()) }, end, gap) }, onClose, PopupProperties(focusable = true)) {
        val grow = remember { Animatable(0.92f) }
        LaunchedEffect(Unit) { grow.animateTo(1f, spring(0.7f, 1200f)) }
        MenuBody(width, Modifier.graphicsLayer { scaleX = grow.value; scaleY = grow.value; alpha = ((grow.value - 0.92f) / 0.05f).coerceIn(0f, 1f) }, onClose, items)
    }
}

class MenuScope(val close: () -> Unit)

@Composable
fun MenuBody(width: Dp, modifier: Modifier = Modifier, onClose: () -> Unit, items: @Composable MenuScope.() -> Unit) = Column(
    modifier.shadow(10.dp, RoundedCornerShape(18.dp)).background(scheme.surfaceContainer, RoundedCornerShape(18.dp)).widthIn(min = width).width(IntrinsicSize.Max).heightIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(6.dp),
) { CompositionLocalProvider(LocalContentColor provides scheme.onSurface) { MenuScope(onClose).items() } }

@Composable
fun MenuScope.MenuItem(text: String, icon: ImageVector? = null, on: Boolean = false, extra: String? = null, enabled: Boolean = true, action: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(12.dp)).background(if (on) scheme.secondaryContainer else Color.Transparent).clickable(enabled = enabled, role = Role.Button) { close(); action() }.padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (icon != null) { Ic(icon, 20, scheme.onSurfaceVariant); Spacer(Modifier.width(12.dp)) }
    Txt(text, 14, 500, if (on) scheme.onSecondaryContainer else scheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f), max = 1)
    if (extra != null) { Spacer(Modifier.width(24.dp).weight(1f)); Txt(extra, 12, color = scheme.onSurfaceVariant, max = 1) }
}
@Composable fun MenuScope.MenuLine() = HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), color = scheme.outlineVariant)

/** Tells where the right mouse button was pressed. */
fun Modifier.rightClick(key: Any?, onClick: (Offset) -> Unit) = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Main)
            if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; onClick(e.changes.first().position) }
        }
    }
}

// ── Windows over the window ──

/** Where the windows over the window are. The title bar can't be used to move the window there. */
object Sheets {
    val areas = mutableStateMapOf<Any, androidx.compose.ui.geometry.Rect>()
    /** What closes the menus that are open. Escape is for the last one. */
    val menus = ArrayList<() -> Unit>()
}

@Composable
fun Sheet(onClose: () -> Unit, width: Dp, modifier: Modifier = Modifier, color: Color = scheme.surfaceContainerHigh, clickOutside: Boolean = true, escape: Boolean = true, content: @Composable ColumnScope.() -> Unit) =
    Dialog(onClose, DialogProperties(dismissOnBackPress = escape, dismissOnClickOutside = clickOutside, usePlatformDefaultWidth = false, scrimColor = Color.Black.copy(alpha = 0.4f))) {
        val grow = remember { Animatable(0.94f) }
        LaunchedEffect(Unit) { grow.animateTo(1f, spring(0.72f, 700f)) }
        val me = remember { Any() }
        DisposableEffect(Unit) { onDispose { Sheets.areas.remove(me) } }
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
            // Never as high as the window: some of what is behind it stays visible.
            Column(
                Modifier.padding(16.dp).onGloballyPositioned { Sheets.areas[me] = it.boundsInWindow() }.graphicsLayer { scaleX = grow.value; scaleY = grow.value; alpha = ((grow.value - 0.94f) / 0.04f).coerceIn(0f, 1f) }
                    .shadow(16.dp, RoundedCornerShape(32.dp)).background(color, RoundedCornerShape(32.dp)).clip(RoundedCornerShape(32.dp)).then(if (width.isSpecified) Modifier.width(width) else Modifier).then(modifier),
                content = content,
            )
        }
    }

/** A question, or something to read. */
@Composable
fun Ask(icon: ImageVector, title: String, onClose: () -> Unit, clickOutside: Boolean = true, buttons: @Composable RowScope.() -> Unit, lead: (@Composable () -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) = Sheet(onClose, 440.dp, clickOutside = clickOutside) {
    Column(Modifier.padding(24.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).height(24.dp), Alignment.Center) { if (lead != null) Box(Modifier.requiredSize(32.dp)) { lead() } else Ic(icon, 24, scheme.secondary) }
        Txt(title, 24, 600, line = 32, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp))
        CompositionLocalProvider(LocalContentColor provides scheme.onSurfaceVariant, LocalTextStyle provides LocalTextStyle.current.merge(TextStyle(fontSize = 15.sp, lineHeight = 21.sp))) {
            Column(Modifier.weight(1f, fill = false), content = body)
        }
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(6.dp, Alignment.End)) { buttons() }
    }
}

@Composable
fun AskText(text: String, max: Int = Int.MAX_VALUE) = Text(text, maxLines = max, overflow = TextOverflow.Ellipsis)

@Composable
fun AskCheck(on: Boolean, text: String, onChange: (Boolean) -> Unit) = Row(
    Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Checkbox) { onChange(!on) }.padding(horizontal = 4.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) { CheckMark(on); AskText(text) }

/** Long text in a question, with a line where more of it is hidden. */
@Composable
fun Long(max: Dp = 380.dp, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Box {
        Column(Modifier.heightIn(max = max)) {
            HorizontalDivider(color = if (scroll.canScrollBackward) scheme.outlineVariant else Color.Transparent)
            Column(Modifier.weight(1f, false).fillMaxWidth().verticalScroll(scroll).padding(end = 14.dp, top = 4.dp, bottom = 4.dp), content = content)
            HorizontalDivider(color = if (scroll.canScrollForward) scheme.outlineVariant else Color.Transparent)
        }
        if (scroll.maxValue > 0 && scroll.maxValue < Int.MAX_VALUE) Bar(scroll, Modifier.matchParentSize().wrapContentWidth(Alignment.End))
    }
}

/** A list that scrolls, and shows where it is. */
@Composable
fun Scroller(modifier: Modifier = Modifier, state: LazyListState = rememberLazyListState(), padding: PaddingValues = PaddingValues(0.dp), bar: Boolean = true, content: LazyListScope.() -> Unit) = Box(modifier) {
    LazyColumn(Modifier.fillMaxSize(), state, padding, content = content)
    if (bar && (state.canScrollForward || state.canScrollBackward)) Bar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp))
}

@Composable
fun Bar(state: ScrollState, modifier: Modifier = Modifier) = Bar(state, rememberScrollbarAdapter(state), modifier)
@Composable
fun Bar(state: LazyListState, modifier: Modifier = Modifier) = Bar(state, rememberScrollbarAdapter(state), modifier)

/** Where a list is. Only there while it scrolls and two seconds longer, and while the mouse is at that edge, to take hold of it. */
@Composable
private fun Bar(state: ScrollableState, adapter: ScrollbarAdapter, modifier: Modifier) {
    val touch = remember { MutableInteractionSource() }
    val near by touch.collectIsHoveredAsState()
    val held by touch.collectIsDraggedAsState()
    val awake = state.isScrollInProgress || near || held
    val shown = remember(state) { Animatable(0f) }
    LaunchedEffect(shown, awake) {
        if (awake) shown.animateTo(1f, tween(100))
        else if (shown.value > 0f) { shown.animateTo(1f, tween(100)); delay(2000); shown.animateTo(0f, tween(350)) }
    }
    VerticalScrollbar(adapter, modifier.graphicsLayer { alpha = shown.value }, interactionSource = touch)
}
