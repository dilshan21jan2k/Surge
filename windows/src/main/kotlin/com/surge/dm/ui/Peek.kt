package com.surge.dm.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.engine.Thumbs
import com.surge.dm.ui.components.*
import kotlin.math.roundToInt

/** A picture that is held, and shown large as long as it is. [from] is where it lies in the window. */
class Peek(val id: Long, val from: Rect, private val start: Offset) {
    /** Where the mouse is now. */
    var at by mutableStateOf(start)
    /** Let go: it goes back to where it came from. */
    var over by mutableStateOf(false)
    /** Where "Save picture" is. */
    var save by mutableStateOf(Rect.Zero)
    /** The mouse was moved there. It isn't enough if the picture was held at that place. */
    fun onSave(far: Float) = save.contains(at) && (at - start).getDistance() > far
}

/** How long a picture is held before it comes up, in ms. */
private const val HOLD = 280L

/** A picture of the details: held, it's shown large, and with the mouse on it there is a button to save it. */
@Composable
fun Held(item: DownloadItem, modifier: Modifier, picture: @Composable (Modifier) -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val near by touch.collectIsHoveredAsState()
    val shown by animateFloatAsState(if (near && Ui.peek == null) 1f else 0f, tween(140), label = "save")
    Box(modifier.hoverable(touch)) {
        Hint("Hold to see it large", Modifier.matchParentSize(), on = Ui.peek == null) { picture(Modifier.fillMaxSize().holding(item)) }
        if (shown > 0f && Thumbs.canSave(item)) IconBtn(Icons.Rounded.Download, "Save picture", Look.TONAL, 36.dp, 20, Modifier.align(Alignment.BottomEnd).padding(10.dp).graphicsLayer { alpha = shown }) { savePicture(item) }
    }
}

@Composable
private fun Modifier.holding(item: DownloadItem): Modifier {
    val now by rememberUpdatedState(item)
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { place[0] = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            // Let go again at once, or moved away: that was something else.
            val other = withTimeoutOrNull(HOLD) {
                while (true) { val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }; if (c == null || !c.pressed || c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break }
            }
            val me = place[0]?.takeIf { it.isAttached }
            if (other != null || me == null) return@awaitEachGesture
            val peek = Peek(now.id, Rect(me.localToWindow(Offset.Zero), me.size.toSize()), me.localToWindow(down.position))
            Ui.peek = peek
            try {
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (me.isAttached) peek.at = me.localToWindow(c.position)
                    c.consume()
                    if (!c.pressed) { if (peek.onSave(FAR.toPx())) savePicture(now); break }
                }
            } finally { peek.over = true }
        }
    }
}

private val FAR = 24.dp

/** The held picture, large, in front of the whole window. */
@Composable
fun Peeking() {
    val peek = Ui.peek ?: return
    key(peek) { Large(peek) }
}

@Composable
private fun Large(peek: Peek) {
    val items by DownloadStore.items.collectAsState()
    val item = items.firstOrNull { it.id == peek.id }
    val picture = item?.let { rememberBigPicture(it) ?: rememberPicture(it) }
    if (item == null || picture == null) { LaunchedEffect(Unit) { if (Ui.peek === peek) Ui.peek = null }; return }
    // 0: where it lies in the details, 1: large.
    val far = remember { Animatable(0f) }
    LaunchedEffect(peek.over) {
        if (!peek.over) far.animateTo(1f, spring(0.8f, 420f))
        else { far.animateTo(0f, tween(170)); if (Ui.peek === peek) Ui.peek = null }
    }
    Layout({
        Shown(picture, Modifier.fillMaxSize())
        if (Thumbs.canSave(item)) SaveThere(peek)
    }, Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.62f * far.value.coerceIn(0f, 1f)) }) { m, c ->
        val edge = 28.dp.roundToPx()
        val save = m.getOrNull(1)?.measure(Constraints())
        val under = save?.let { it.height + 16.dp.roundToPx() } ?: 0
        val roomW = (c.maxWidth - 2 * edge).coerceAtLeast(1); val roomH = (c.maxHeight - 2 * edge - under).coerceAtLeast(1)
        // Small ones don't grow until they are only blur.
        val k = minOf(roomW.toFloat() / picture.width, roomH.toFloat() / picture.height, maxOf(2f * density, 1.15f * peek.from.width / picture.width))
        val w = (picture.width * k).roundToInt().coerceIn(1, roomW); val h = (picture.height * k).roundToInt().coerceIn(1, roomH)
        val large = m[0].measure(Constraints.fixed(w, h))
        val x = (c.maxWidth - w) / 2; val y = edge + (roomH - h) / 2
        layout(c.maxWidth, c.maxHeight) {
            large.placeWithLayer(x, y) {
                val p = far.value
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = lerp(peek.from.width / w, 1f, p); scaleY = lerp(peek.from.height / h, 1f, p)
                translationX = lerp(peek.from.left - x, 0f, p); translationY = lerp(peek.from.top - y, 0f, p)
                shape = RoundedCornerShape(26.dp.toPx() / scaleX.coerceAtLeast(0.05f)); clip = true
            }
            save?.placeWithLayer((c.maxWidth - save.width) / 2, y + h + 16.dp.roundToPx()) { alpha = ((far.value - 0.5f) * 2).coerceIn(0f, 1f) }
        }
    }
}

/** The mouse is still held: moving it here and letting go saves the picture. */
@Composable
private fun SaveThere(peek: Peek) {
    val far = with(androidx.compose.ui.platform.LocalDensity.current) { FAR.toPx() }
    val on by remember(peek, far) { derivedStateOf { peek.onSave(far) } }
    val grow by animateFloatAsState(if (on) 1.06f else 1f, spring(0.6f, 900f), label = "grow")
    val back = if (on) scheme.primary else scheme.surfaceContainerHigh; val front = if (on) scheme.onPrimary else scheme.onSurface
    Row(
        Modifier.onGloballyPositioned { peek.save = Rect(it.localToWindow(Offset.Zero), it.size.toSize()).inflate(10f) }
            .graphicsLayer { scaleX = grow; scaleY = grow }.background(back, CircleShape).height(48.dp).padding(start = 18.dp, end = 24.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) { Ic(Icons.Rounded.Download, 22, front); Txt("Save picture", 15, 600, front, max = 1) }
}
