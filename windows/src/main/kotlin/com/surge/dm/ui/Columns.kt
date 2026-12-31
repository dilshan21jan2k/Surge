package com.surge.dm.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.surge.dm.data.IntPref
import com.surge.dm.data.Prefs
import com.surge.dm.ui.components.scheme
import java.awt.Cursor
import kotlin.math.roundToInt

/**
 * Shows [content] for the room there is: [step] says from which width on it looks different. Only then it is put together anew.
 * Between two steps the parts are just measured again, which is quick enough to follow the mouse while a window is resized.
 */
@Composable
fun Steps(step: (Dp) -> Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    val made = remember(content) { HashMap<Int, @Composable () -> Unit>() }
    SubcomposeLayout(modifier) { c ->
        val s = step(c.maxWidth.toDp())
        val parts = subcompose(Unit, made.getOrPut(s) { { content(s) } }).map { it.measure(c) }
        layout(parts.maxOfOrNull { it.width } ?: c.minWidth, parts.maxOfOrNull { it.height } ?: c.minHeight) { parts.forEach { it.place(0, 0) } }
    }
}

/**
 * How wide a column is. The user can drag it. It's kept as a share of the room, so it grows and shrinks together with the window;
 * [usual] is that share until then, never less than [least], and never more than [most] (if there is one) unless the user wants it.
 */
class Wide(private val pref: IntPref, private val usual: Float, val least: Dp, private val most: Dp?) {
    private var share by mutableFloatStateOf(pref.value / 1000f)
    private var room = 1
    /** In pixels, as it was laid out last. */
    var now = 0
        private set
    private var from = 0f

    /** How wide it would be. [rest]: what the other columns need at least. */
    fun Density.wouldBe(room: Int, rest: Int): Int {
        val low = least.roundToPx()
        val wanted = if (share > 0) room * share else (room * usual).coerceIn(low.toFloat(), maxOf(low, most?.roundToPx() ?: Int.MAX_VALUE).toFloat())
        return wanted.roundToInt().coerceIn(low, maxOf(low, room - rest))
    }
    fun Density.width(room: Int, rest: Int): Int { this@Wide.room = maxOf(1, room); now = wouldBe(room, rest); return now }
    fun start() { from = now.toFloat() }
    /** The mouse is [by] pixels from where it began. */
    fun drag(by: Float) { share = ((from + by) / room).coerceIn(0.01f, 0.95f) }
    fun done() { share = now.toFloat() / room; pref.set((share * 1000).roundToInt()) }
    fun reset() { share = 0f; pref.set(0) }
}

object Columns {
    /** The list and the details share the room beside the side bar half and half. */
    val details by lazy { Wide(Prefs.detailsWidth, 0.5f, 330.dp, null) }
    val progress by lazy { Wide(Prefs.progressWidth, 0.31f, 200.dp, 480.dp) }
    val added by lazy { Wide(Prefs.addedWidth, 0.13f, 110.dp, 200.dp) }
    /** How wide a row of the list is. */
    var row by mutableIntStateOf(0)

    /** The side bar's width doesn't depend on the window. */
    const val SIDE = 228
    const val SIDE_LEAST = 180
    const val SIDE_MOST = 340
    var side by mutableIntStateOf(Prefs.sideWidth.value.takeIf { it > 0 } ?: SIDE)
}

/** As wide as [w] of the [room] (what is there, unless something else counts). */
fun Modifier.column(w: Wide, rest: Density.() -> Int, room: (() -> Int)? = null) = layout { m, c ->
    val px = with(w) { width(room?.invoke() ?: c.maxWidth, rest()) }
    val p = m.measure(c.copy(minWidth = px, maxWidth = px))
    layout(px, p.height) { p.place(0, 0) }
}

/** Between two columns: drag it to make one wider and the other one narrower. Two clicks put it back. */
@Composable
fun Grip(what: String, onStart: () -> Unit, onDrag: (Float) -> Unit, onDone: () -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier, line: Dp = 40.dp, idle: Color = scheme.outlineVariant) {
    val touch = remember { MutableInteractionSource() }
    val over by touch.collectIsHoveredAsState()
    val held by touch.collectIsDraggedAsState()
    val by = remember { floatArrayOf(0f) }
    val start by rememberUpdatedState(onStart); val drag by rememberUpdatedState(onDrag); val done by rememberUpdatedState(onDone); val reset by rememberUpdatedState(onReset)
    val color by animateColorAsState(if (held) scheme.primary else if (over) scheme.outline else idle, label = "grip")
    Box(
        modifier.hoverable(touch).pointerHoverIcon(EW).semantics { contentDescription = what }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { reset() }) }
            .draggable(rememberDraggableState { by[0] += it; drag(by[0]) }, Orientation.Horizontal, interactionSource = touch, onDragStarted = { by[0] = 0f; start() }, onDragStopped = { done() }),
        Alignment.Center,
    ) { Box(Modifier.size(if (over || held) 4.dp else 3.dp, line).background(color, CircleShape)) }
}
private val EW = PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR))

/** On the left side of the column [w]. */
@Composable
fun Grip(w: Wide, what: String, modifier: Modifier = Modifier, line: Dp = 40.dp) = Grip(what, w::start, { w.drag(-it) }, w::done, w::reset, modifier, line)
