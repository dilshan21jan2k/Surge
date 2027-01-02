@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.surge.dm.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Status
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.grab.GrabFile
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The page layout used everywhere (Metrolist style): a plain top bar with the back arrow,
 * a big bold title that scrolls with the content, and the title fading into the bar on scroll.
 */
@Composable
fun SurgePage(
    title: String,
    onBack: (() -> Unit)? = null,
    backIcon: ImageVector = Icons.AutoMirrored.Rounded.ArrowBack,
    barColor: Color? = null,
    actions: @Composable RowScope.() -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    bottomSpace: Dp = 24.dp,
    brand: (@Composable () -> Unit)? = null,
    listModifier: Modifier = Modifier,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val collapsed by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    if (brand != null) brand()
                    else AnimatedVisibility(collapsed, enter = fadeIn(), exit = fadeOut()) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(backIcon, if (backIcon == Icons.AutoMirrored.Rounded.ArrowBack) "Back" else "Close")
                    }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = barColor
                        ?: if (collapsed && brand == null) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
          Column(Modifier.fillMaxSize()) {
            // The header stays where it is; only the list below it scrolls (and stretches at its ends).
            if (header != null) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), content = header)
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomSpace + pad.calculateBottomPadding()),
                modifier = listModifier.fillMaxWidth().weight(1f),
            ) {
                if (brand == null) item(key = "page-title") {
                    // File names are long and have no spaces, so they get a smaller title than page names.
                    Text(
                        // Let long file names wrap after dots, dashes and underscores instead of mid-word.
                        title.replace(Regex("([._\\-])"), "$1\u200B"),
                        style = if (title.length > 18) MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold)
                        else MaterialTheme.typography.displaySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 24.dp),
                    )
                }
                content()
            }
          }
            overlay()
        }
    }
}

@Composable
fun SearchPill(query: String, onQueryChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth().height(60.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 22.dp, end = 8.dp)) {
            Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(18.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Rounded.Close, "Clear") }
        }
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = 8.dp, top = 22.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** Rounded "segmented" group: big corners at the ends of a group, small ones between items. */
fun groupShape(index: Int, count: Int, outer: Dp = 26.dp, inner: Dp = 6.dp): Shape = RoundedCornerShape(
    topStart = if (index == 0) outer else inner,
    topEnd = if (index == 0) outer else inner,
    bottomStart = if (index == count - 1) outer else inner,
    bottomEnd = if (index == count - 1) outer else inner,
)

@Composable
fun GroupCard(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = groupShape(index, count)
    Column(
        modifier
            .padding(bottom = if (index == count - 1) 0.dp else 3.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(color)
            .then(
                if (onClick != null || onLongClick != null) Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick)
                else Modifier
            ),
        content = content,
    )
}

@Composable
fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    index: Int = 0,
    count: Int = 1,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    subtitleLines: Int = 3,
    trailing: @Composable (() -> Unit)? = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
) {
    val alpha = if (enabled) 1f else 0.45f
    GroupCard(index, count, onClick = if (enabled) onClick else null) {
        Row(Modifier.padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
            Spacer(Modifier.width(22.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Normal), color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha), maxLines = subtitleLines, overflow = TextOverflow.Ellipsis)
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            }
        }
    }
}

fun categoryIcon(c: Category): ImageVector = when (c) {
    Category.VIDEO -> Icons.Rounded.Movie
    Category.MUSIC -> Icons.Rounded.MusicNote
    Category.IMAGE -> Icons.Rounded.Image
    Category.DOCUMENT -> Icons.Rounded.Description
    Category.APP -> Icons.Rounded.Android
    Category.ARCHIVE -> Icons.Rounded.Archive
    Category.TORRENT -> Icons.Rounded.Hub
    Category.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

@Composable
fun categoryColors(c: Category): Pair<Color, Color> {
    val s = MaterialTheme.colorScheme
    return when (c) {
        Category.VIDEO, Category.IMAGE, Category.TORRENT -> s.tertiaryContainer to s.onTertiaryContainer
        Category.MUSIC, Category.ARCHIVE -> s.secondaryContainer to s.onSecondaryContainer
        Category.DOCUMENT, Category.APP -> s.primaryContainer to s.onPrimaryContainer
        Category.OTHER -> s.surfaceContainerHighest to s.onSurfaceVariant
    }
}

@Composable
fun TypeTile(category: Category, size: Dp = 52.dp, failed: Boolean = false) {
    val (bg, fg) = if (failed) MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    else categoryColors(category)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (failed) Icons.Rounded.ErrorOutline else categoryIcon(category), null, tint = fg, modifier = Modifier.size(size * 0.5f))
    }
}

/** The picture of a file with a small sign of its kind, or just the sign as long as there is no picture. */
@Composable
fun FileTile(category: Category, picture: Bitmap?, size: Dp = 52.dp, failed: Boolean = false) {
    Crossfade(picture, label = "picture") { b ->
        if (b == null) TypeTile(category, size, failed)
        else Box(Modifier.size(size)) {
            // Icons of apps have a shape of their own.
            val icon = category == Category.APP
            val image = remember(b) { b.asImageBitmap() }
            Image(
                image, null, contentScale = if (icon) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize().then(if (icon) Modifier else Modifier.clip(RoundedCornerShape(size * 0.3f)).background(MaterialTheme.colorScheme.surfaceContainerHighest)),
            )
            if (!icon || failed) {
                val (bg, fg) = if (failed) MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.onError else categoryColors(category)
                Box(
                    Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp).size(size * 0.42f).clip(CircleShape).background(bg),
                    contentAlignment = Alignment.Center,
                ) { Icon(if (failed) Icons.Rounded.ErrorOutline else categoryIcon(category), null, tint = fg, modifier = Modifier.size(size * 0.27f)) }
            }
        }
    }
}

/** The picture of a download. It can come later: when the site has sent it, or when enough of the file is here. */
@Composable
fun rememberPicture(item: DownloadItem): Bitmap? {
    val change by remember(item.id) { Thumbs.changes.map { it[item.id] ?: 0 }.distinctUntilChanged() }.collectAsState(0)
    return produceState(Thumbs.ready(item.id), item.id, item.picture, Thumbs.stage(item), change) { Thumbs.of(item)?.let { value = it } }.value
}

/** The same as sharp as its site has it, for where it's shown big. Null until it's here, or if there is nothing better. */
@Composable
fun rememberFullPicture(item: DownloadItem): Bitmap? =
    produceState(Thumbs.readyFull(item), item.id, item.picture, item.art, item.status == Status.COMPLETED) { Thumbs.full(item)?.let { value = it } }.value

/** The picture of a file that was found behind a link. */
@Composable
fun rememberPicture(f: GrabFile): Bitmap? =
    produceState(Thumbs.ready(f), f.key, f.picture, f.cover, f.size) { Thumbs.of(f)?.let { value = it } }.value

@Composable
fun StatusChip(text: String, container: Color, content: Color) {
    Surface(shape = CircleShape, color = container) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = content,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/** Wavy bar while moving, flat when paused (Material 3 Expressive). */
@Composable
fun WavyProgress(progress: Float?, moving: Boolean, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    if (progress == null) {
        LinearWavyProgressIndicator(modifier = modifier.fillMaxWidth(), color = color)
    } else {
        val animated by animateFloatAsState(progress, label = "progress")
        val flat: (Float) -> Float = { 0f }
        // A wave that goes on draws the screen again and again, also when it's flat. So it ends a moment after the movement: by then it's flat.
        var waves by remember { mutableStateOf(moving) }
        LaunchedEffect(moving) {
            if (waves && !moving) animate(0f, 1f, animationSpec = tween(700)) { _, _ -> }
            waves = moving
        }
        LinearWavyProgressIndicator(
            progress = { animated },
            modifier = modifier.fillMaxWidth(),
            color = color,
            stopSize = 0.dp,
            amplitude = if (moving) WavyProgressIndicatorDefaults.indicatorAmplitude else flat,
            waveSpeed = if (moving || waves) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp,
        )
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                }
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
