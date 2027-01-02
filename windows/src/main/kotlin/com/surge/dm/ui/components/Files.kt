package com.surge.dm.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.platform.Picture
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

fun categoryIcon(c: Category): ImageVector = when (c) {
    Category.VIDEO -> Icons.Rounded.Movie
    Category.MUSIC -> Icons.Rounded.MusicNote
    Category.IMAGE -> Icons.Rounded.Image
    Category.DOCUMENT -> Icons.Rounded.Description
    Category.APP -> Icons.Rounded.WebAsset
    Category.ARCHIVE -> Icons.Rounded.FolderZip
    Category.TORRENT -> Icons.Rounded.Hub
    Category.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

@Composable
fun categoryColors(c: Category): Pair<Color, Color> {
    val s = scheme
    return when (c) {
        Category.VIDEO, Category.IMAGE, Category.TORRENT -> s.tertiaryContainer to s.onTertiaryContainer
        Category.MUSIC, Category.ARCHIVE -> s.secondaryContainer to s.onSecondaryContainer
        Category.DOCUMENT, Category.APP -> s.primaryContainer to s.onPrimaryContainer
        Category.OTHER -> s.surfaceContainerHighest to s.onSurfaceVariant
    }
}

@Composable
fun TypeTile(category: Category, size: Dp = 48.dp, failed: Boolean = false, back: Color? = null) {
    val (bg, fg) = if (failed) scheme.errorContainer to scheme.onErrorContainer else categoryColors(category)
    Box(Modifier.size(size).clip(RoundedCornerShape(30)).background(back ?: bg), Alignment.Center) {
        Ic(if (failed) Icons.Rounded.ErrorOutline else categoryIcon(category), (size.value * 0.5f).toInt(), fg)
    }
}

/** How far the sign of a file's kind stands out of its picture. */
val SIGN = 4.dp

/** The picture of a file with a small sign of its kind, or just the sign as long as there is no picture. */
@Composable
fun FileTile(category: Category, picture: Picture?, size: Dp = 48.dp, failed: Boolean = false, back: Color? = null) = Box(Modifier.size(size), Alignment.Center) { Crossfade(picture, Modifier.requiredSize(size + SIGN * 2), label = "picture") { b -> Box(Modifier.fillMaxSize(), Alignment.Center) {
    if (b == null) TypeTile(category, size, failed, back)
    else Box(Modifier.size(size)) {
        // Icons of programs have a shape of their own.
        val icon = category == Category.APP
        val image = remember(b) { b.asComposeImageBitmap() }
        Image(
            image, null, contentScale = if (icon) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize().then(if (icon) Modifier else Modifier.clip(RoundedCornerShape(30)).background(scheme.surfaceContainerHighest)),
        )
        if (!icon || failed) {
            val (bg, fg) = if (failed) scheme.error to scheme.onError else categoryColors(category)
            Box(Modifier.align(Alignment.BottomEnd).offset(SIGN, SIGN).size(size * 0.42f).clip(CircleShape).background(bg), Alignment.Center) {
                Ic(if (failed) Icons.Rounded.ErrorOutline else categoryIcon(category), (size.value * 0.27f).toInt(), fg)
            }
        }
    }
} } }

/** The picture of a download. It can come later: when the site has sent it, or when enough of the file is here. */
@Composable
fun rememberPicture(item: DownloadItem): Picture? = key(item.id) { // or the last download's picture stays where this one has none
    produceState(Thumbs.ready(item.id), item.picture, Thumbs.stage(item), changes(item.id)) { Thumbs.of(item)?.let { value = it } }.value
}

/** The same as big as the site (or the file) has it, or null as long as there is only the small one. */
@Composable
fun rememberBigPicture(item: DownloadItem): Picture? = key(item.id) {
    produceState(Thumbs.bigReady(item.id), item.picture, item.poster, Thumbs.stage(item), changes(item.id)) { Thumbs.big(item)?.let { value = it } }.value
}

@Composable
private fun changes(id: Long): Int = remember { Thumbs.changes.map { it[id] ?: 0 }.distinctUntilChanged() }.collectAsState(Thumbs.changes.value[id] ?: 0).value

/** The picture of a file that was found behind a link. */
@Composable
fun rememberPicture(f: GrabFile): Picture? = key(f.key) { produceState(Thumbs.ready(f), f.picture, f.cover, f.size) { Thumbs.of(f)?.let { value = it } }.value }

@Composable
fun StatusChip(text: String, container: Color, content: Color) = Box(Modifier.clip(CircleShape).background(container).padding(horizontal = 10.dp, vertical = 2.dp)) {
    Txt(text, 12, 600, content, line = 18, max = 1)
}

/** Wavy while something moves, flat when it's paused. */
@Composable
fun WavyProgress(progress: Float?, moving: Boolean, modifier: Modifier = Modifier, track: Color = scheme.secondaryContainer) {
    if (progress == null) LinearWavyProgressIndicator(modifier.fillMaxWidth(), scheme.primary, track)
    else {
        val now by animateFloatAsState(progress, label = "progress")
        val flat: (Float) -> Float = { 0f }
        // A wave that goes on draws the window again and again, also when it's flat. So it ends a moment after the movement: by then it's flat.
        var waves by remember { mutableStateOf(moving) }
        LaunchedEffect(moving) { if (waves && !moving) animate(0f, 1f, animationSpec = tween(700)) { _, _ -> }; waves = moving }
        LinearWavyProgressIndicator(
            { now }, modifier.fillMaxWidth(), if (moving) scheme.primary else scheme.outline, track, stopSize = 0.dp,
            amplitude = if (moving) WavyProgressIndicatorDefaults.indicatorAmplitude else flat,
            waveSpeed = if (moving || waves) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp,
        )
    }
}
