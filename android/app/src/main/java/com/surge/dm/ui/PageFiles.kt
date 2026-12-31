@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.surge.dm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Category
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.grab.guessedSize
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.ui.components.FileTile
import com.surge.dm.ui.components.GroupCard
import com.surge.dm.ui.components.rememberPicture
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatDuration

/** Which of the files found on a page are ticked, and in which quality. */
@Stable
class PageChoice {
    private val ticked = mutableStateMapOf<String, Boolean>()
    private val qualities = mutableStateMapOf<String, Int>()
    var filter by mutableStateOf<Category?>(null)
    private var touched = false

    /** The videos of a playlist have one quality for all of them; 1080p unless changed. */
    private var common by mutableStateOf<String?>(null)

    fun isTicked(f: GrabFile) = ticked[f.key] == true
    fun tick(f: GrabFile, on: Boolean) {
        touched = true
        if (on) ticked[f.key] = true else ticked.remove(f.key)
        if (on && hasOptions(f)) opened = f.key
    }
    /** The file whose audio options have just opened and may still be out of sight. */
    var opened: String? = null
    /** Audio options stand under a ticked audio file. A list has one choice for all its files, above them. */
    fun hasOptions(f: GrabFile) = f.song && !f.ofList && isTicked(f)
    fun hasCommonOptions(grab: Grab) = grab.files.any { it.ofList && quality(it)?.format != null }
    /** What gets saved. Songs share one choice, the [SoundChoice]. */
    fun quality(f: GrabFile): StreamPick? {
        if (f.song) return SoundChoice.of(f.qualities)
        val q = size(f) ?: return null
        return if (f.ofList && q.video == null && YouTube.isYouTube(f.url)) SoundChoice.of(YouTube.songs(q.seconds)) else q
    }
    fun size(f: GrabFile): StreamPick? =
        if (f.ofList) f.qualities.firstOrNull { it.label == (common ?: "1080p") } ?: f.qualities.firstOrNull()
        else f.qualities.getOrNull(qualities[f.key] ?: usual(f))
    /** The best one; of a YouTube video (and others known by their page) 1080p, because bigger sizes take gigabytes. */
    private fun usual(f: GrabFile) = f.qualities.indexOfFirst { !it.page || it.height <= 1080 }.coerceAtLeast(0)
    fun pick(f: GrabFile, i: Int) {
        if (f.ofList) common = f.qualities[i].label else { qualities[f.key] = i; tick(f, true) }
    }

    fun shown(grab: Grab) = grab.files.filter { filter == null || (it.category == filter && !it.page) }
    fun chosen(grab: Grab) = grab.files.filter(::isTicked)

    fun reset() { ticked.clear(); qualities.clear(); common = null; filter = null; touched = false; opened = null }

    /** The page had just one file, so that's surely the one that was wanted. */
    fun tickTheOnlyOne(grab: Grab) {
        if (touched || grab.busy) return
        val files = grab.files.filter { !it.page && !it.soundOnly && !it.videoToo && it.category != Category.IMAGE }
        val only = files.singleOrNull()?.takeIf { !isTicked(it) } ?: return
        ticked[only.key] = true
        if (hasOptions(only)) opened = only.key
    }
}

private fun plural(c: Category) = when (c) {
    Category.VIDEO -> "Videos"
    Category.MUSIC -> "Music"
    Category.IMAGE -> "Images"
    Category.DOCUMENT -> "Documents"
    Category.APP -> "Apps"
    Category.ARCHIVE -> "Archives"
    Category.TORRENT -> "Torrents"
    Category.OTHER -> "Other"
}

/** The page that was scanned: its title, how far the search is, and what couldn't be saved. */
@Composable
fun PageCard(grab: Grab, choice: PageChoice) {
    val n = grab.files.count { !it.page }
    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    if (grab.busy) LoadingIndicator(Modifier.size(46.dp))
                    else Icon(if (n > 0) Icons.Rounded.TravelExplore else Icons.Rounded.SearchOff, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            grab.busy && n == 0 && grab.step.isNotEmpty() -> "Reading the link…"
                            grab.busy && n == 0 -> "Looking for files…"
                            grab.busy -> "$n found, still looking…"
                            n == 0 -> "No files found on this page"
                            grab.files.any { it.ofList } -> {
                                val what = if (grab.files.all { it.category == Category.MUSIC }) "track" else "video"
                                if (n == 1) "1 $what found" else "$n ${what}s found"
                            }
                            n == 1 -> "1 file found"
                            else -> "$n files found"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        grab.step.ifBlank { grab.title.ifBlank { hostOf(grab.url) } },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            grab.files.firstOrNull { it.ofList && !it.song && it.qualities.size > 1 }?.let { f ->
                Row(Modifier.padding(top = 10.dp, start = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Quality for all", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    choice.size(f)?.let { QualityButton(f, it, choice) }
                }
            }
            grab.notes.forEach { note ->
                Row(Modifier.padding(top = 10.dp, start = 4.dp)) {
                    Icon(Icons.Rounded.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The files themselves, with a fixed row on top to filter them by type and tick them all. */
fun LazyListScope.pageFiles(grab: Grab, choice: PageChoice, side: androidx.compose.ui.unit.Dp) {
    val shown = choice.shown(grab)
    val real = grab.files.filter { !it.page }
    if (real.isNotEmpty()) stickyHeader("filter") {
        val kinds = Category.entries.filter { c -> real.any { it.category == c } }
        val tickable = shown.filter { !it.page }
        val all = tickable.isNotEmpty() && tickable.all(choice::isTicked)
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(start = side, end = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kinds.size > 1) {
                    FilterChip(selected = choice.filter == null, onClick = { choice.filter = null }, label = { Text("All") }, shape = CircleShape)
                    kinds.forEach { c ->
                        FilterChip(
                            selected = choice.filter == c, onClick = { choice.filter = if (choice.filter == c) null else c },
                            label = { Text("${plural(c)} ${real.count { it.category == c }}") }, shape = CircleShape,
                        )
                    }
                } else Text(plural(kinds.first()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
            }
            TextButton(onClick = { tickable.forEach { choice.tick(it, !all) } }) { Text(if (all) "Clear" else "Select all") }
        }
    }
    if (choice.hasCommonOptions(grab)) item("audio") {
        Box(Modifier.padding(start = side, end = side, bottom = 12.dp).animateItem()) {
            OptionsCard(YouTube.songs(0.0), 0, 1, scope = if (real.size == 1) null else "For everything in this list")
        }
    }
    val open = shown.indexOfFirst(choice::hasOptions)
    val rows = shown.size + if (open >= 0) 1 else 0
    itemsIndexed(shown, key = { _, f -> f.key }) { i, f ->
        val sight = remember { BringIntoViewRequester() }
        Column(Modifier.padding(horizontal = side).animateItem().bringIntoViewRequester(sight)) {
            FileRow(f, if (open in 0..<i) i + 1 else i, rows, choice)
            AnimatedVisibility(i == open, enter = fadeIn(), exit = fadeOut() + shrinkVertically()) { OptionsCard(f.qualities, i + 1, rows) }
        }
        if (i == open) LaunchedEffect(f.key) {
            // At the bottom of the window the options would open out of sight.
            if (choice.opened == f.key) {
                choice.opened = null
                repeat(2) { withFrameNanos { } }
                sight.bringIntoView()
            }
        }
    }
}

@Composable
private fun OptionsCard(offered: List<StreamPick>, index: Int, count: Int, scope: String? = null) =
    GroupCard(index, count, color = MaterialTheme.colorScheme.surfaceContainerHigh) { SoundOptions(offered, Modifier.padding(horizontal = 16.dp, vertical = 14.dp), scope) }

@Composable
private fun FileRow(f: GrabFile, index: Int, count: Int, choice: PageChoice) {
    val on = choice.isTicked(f)
    val pick = choice.quality(f)
    val color by animateColorAsState(if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, label = "row")
    GroupCard(index, count, Modifier.semantics { role = Role.Checkbox; selected = on }, color = color, onClick = { choice.tick(f, !on) }) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            FileTile(f.category, rememberPicture(f), 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (f.page) "Save the page itself" else f.nameFor(pick), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    describe(f, pick), style = MaterialTheme.typography.bodySmall,
                    color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (f.song) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (f.qualities.size > 1 && pick != null && !f.ofList && !f.song) QualityButton(f, pick, choice)
            Checkbox(checked = on, onCheckedChange = { choice.tick(f, it) })
        }
    }
}

private fun describe(f: GrabFile, pick: StreamPick?): String {
    if (pick != null) return listOfNotNull(
        "Sound only".takeIf { f.soundOnly && f.song },
        pick.label.takeIf { (f.qualities.size == 1 || f.song) && it != "Original" },
        pick.seconds.takeIf { it > 0 }?.let { formatDuration(it.toLong().coerceAtLeast(1)) },
        pick.guessedSize().takeIf { it > 0 }?.let { "about ${formatBytes(it)}" },
        f.host.takeIf { !pick.page || pick.seconds <= 0 },
    ).joinToString(" · ")
    if (f.magnet) return "Magnet link"
    return listOfNotNull(f.size.takeIf { it > 0 }?.let(::formatBytes), if (f.page) "${f.name.substringAfterLast('.').uppercase()} file" else f.host).joinToString(" · ")
}

@Composable
private fun QualityButton(f: GrabFile, pick: StreamPick, choice: PageChoice) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(onClick = { open = true }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.padding(start = 8.dp)) {
            Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(pick.label, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Rounded.ExpandMore, "Change quality", Modifier.size(18.dp))
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            f.qualities.forEachIndexed { i, q ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(q.label, Modifier.weight(1f, fill = false), fontWeight = if (q == pick) FontWeight.Bold else FontWeight.Normal)
                            q.guessedSize().takeIf { it > 0 }?.let {
                                Spacer(Modifier.width(16.dp))
                                Text("about ${formatBytes(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                    onClick = { choice.pick(f, i); open = false },
                )
            }
        }
    }
}
