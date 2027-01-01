@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.surge.dm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
        val files = grab.files.filter { !it.page && !it.soundOnly && !it.videoToo && (it.category != Category.IMAGE || it.photo) }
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

/** What the link stands for, without the other forms it can be saved in (a video's sound, a song's video). */
private fun mains(files: List<GrabFile>) = files.filter { !it.page && !it.soundOnly && !it.videoToo }

/** A video, a song or a post: everything in the list belongs to it, and nothing was picked up from the page around it. */
internal fun exact(files: List<GrabFile>) = files.isNotEmpty() && files.all { it.photo || !it.ofList && it.qualities.firstOrNull()?.page == true }

/** "1 video found", "1 video and 4 photos found". */
private fun counted(files: List<GrabFile>): String {
    val all = mains(files)
    fun some(n: Int, what: String) = if (n == 0) null else if (n == 1) "1 $what" else "$n ${what}s"
    return listOfNotNull(some(all.count { it.category == Category.VIDEO }, "video"), some(all.count { it.category == Category.MUSIC }, "song"), some(all.count { it.photo }, "photo"))
        .joinToString(" and ").ifEmpty { some(files.size, "file").orEmpty() } + " found"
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
                            exact(grab.files) -> counted(grab.files)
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
fun LazyListScope.pageFiles(grab: Grab, choice: PageChoice, side: Dp) {
    val shown = choice.shown(grab)
    val real = grab.files.filter { !it.page }
    val photos = shown.filter { it.photo }.takeIf { it.size > 1 }.orEmpty()
    // One video and its sound need no sorting.
    if (real.isNotEmpty() && !(exact(grab.files) && mains(real).size == 1)) stickyHeader("filter") {
        // The sound of a post is the least of it.
        val kinds = Category.entries.filter { c -> real.any { it.category == c } }.sortedBy { it == Category.MUSIC && real.any { f -> f.photo } }
        // All of a post is its photos and videos. Their sound alone is for those who ask for it.
        val tickable = shown.filter { !it.page && !(it.soundOnly && photos.isNotEmpty()) }
        fun name(c: Category) = when {
            real.none { it.photo } -> plural(c)
            c == Category.IMAGE -> "Photos"
            c == Category.MUSIC -> "Audio"
            else -> plural(c)
        }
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
                            label = { Text("${name(c)} ${real.count { it.category == c }}") }, shape = CircleShape,
                        )
                    }
                } else Text(name(kinds.first()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
            }
            TextButton(onClick = { tickable.forEach { choice.tick(it, !all) } }) { Text(if (all) "Clear" else "Select all") }
        }
    }
    if (choice.hasCommonOptions(grab)) item("audio") {
        Box(Modifier.padding(start = side, end = side, bottom = 12.dp).animateItem()) {
            OptionsCard(YouTube.songs(0.0), 0, 1, scope = if (real.size == 1) null else "For everything in this list")
        }
    }
    val others = if (photos.isEmpty()) shown else shown.filter { !it.photo }
    val oneVideo = mains(real).count { it.category == Category.VIDEO } <= 1
    // Videos come before the photos of the same post, a sound that goes with them comes after.
    if (others.any { it.category == Category.VIDEO } || photos.isEmpty()) { rows(others, choice, side, oneVideo); if (photos.isNotEmpty()) { item("between") { Spacer(Modifier.height(12.dp)) }; photos(photos, choice, side) } }
    else { photos(photos, choice, side); item("between") { Spacer(Modifier.height(8.dp)) }; rows(others, choice, side, oneVideo) }
}

private fun LazyListScope.rows(shown: List<GrabFile>, choice: PageChoice, side: Dp, oneVideo: Boolean) {
    val open = shown.indexOfFirst(choice::hasOptions)
    val rows = shown.size + if (open >= 0) 1 else 0
    itemsIndexed(shown, key = { _, f -> f.key }) { i, f ->
        val sight = remember { BringIntoViewRequester() }
        Column(Modifier.padding(horizontal = side).animateItem().bringIntoViewRequester(sight)) {
            FileRow(f, if (open in 0..<i) i + 1 else i, rows, choice, oneVideo)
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

/** The photos of a post, big enough to tell them apart. */
private fun LazyListScope.photos(all: List<GrabFile>, choice: PageChoice, side: Dp) {
    val columns = if (all.size == 2 || all.size == 4) 2 else 3
    itemsIndexed(all.chunked(columns), key = { _, row -> "row " + row[0].key }) { i, row ->
        Row(Modifier.fillMaxWidth().padding(start = side, end = side, bottom = 6.dp).animateItem(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEachIndexed { k, f -> PhotoCell(f, i * columns + k + 1, choice, Modifier.weight(1f)) }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun PhotoCell(f: GrabFile, number: Int, choice: PageChoice, modifier: Modifier) {
    val on = choice.isTicked(f)
    val picture = rememberPicture(f)
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (on) colors.secondaryContainer else colors.surfaceContainerHigh, label = "photo")
    val inset by animateDpAsState(if (on) 9.dp else 0.dp, label = "inset")
    val size = if (f.width > 0 && f.height > 0) "${f.width} × ${f.height}" else f.size.takeIf { it > 0 }?.let(::formatBytes)
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(back)
            .clickable(role = Role.Checkbox) { choice.tick(f, !on) }
            .semantics { selected = on; contentDescription = "Photo $number" + size?.let { ", $it" }.orEmpty() },
    ) {
        Box(Modifier.fillMaxSize().padding(inset).clip(RoundedCornerShape(if (on) 12.dp else 18.dp)).background(colors.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            if (picture == null) Icon(Icons.Rounded.Image, null, Modifier.size(28.dp), tint = colors.onSurfaceVariant)
            else Image(remember(picture) { picture.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (size != null) Text(
                // A chosen photo is smaller, and its size still has to fit in on a narrow phone.
                size, Modifier.align(Alignment.BottomStart).padding(if (on) 3.dp else 6.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = if (on) 5.dp else 7.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1, softWrap = false,
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape).background(if (on) colors.primary else Color.Black.copy(alpha = 0.35f)),
            contentAlignment = Alignment.Center,
        ) {
            if (on) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp), tint = colors.onPrimary)
            else Box(Modifier.size(18.dp).border(2.dp, Color.White, CircleShape))
        }
    }
}

@Composable
private fun OptionsCard(offered: List<StreamPick>, index: Int, count: Int, scope: String? = null) =
    GroupCard(index, count, color = MaterialTheme.colorScheme.surfaceContainerHigh) { SoundOptions(offered, Modifier.padding(horizontal = 16.dp, vertical = 14.dp), scope) }

@Composable
private fun FileRow(f: GrabFile, index: Int, count: Int, choice: PageChoice, oneVideo: Boolean) {
    val on = choice.isTicked(f)
    val pick = choice.quality(f)
    val color by animateColorAsState(if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, label = "row")
    GroupCard(index, count, Modifier.semantics { role = Role.Checkbox; selected = on }, color = color, onClick = { choice.tick(f, !on) }) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            // The same picture twice would look like the same video twice.
            FileTile(f.category, rememberPicture(f).takeIf { !f.soundOnly }, 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                val plain = f.soundOnly && oneVideo
                Text(if (f.page) "Save the page itself" else if (plain) AUDIO_ONLY else f.nameFor(pick), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    describe(f, pick, plain), style = MaterialTheme.typography.bodySmall,
                    color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (f.song) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (f.qualities.size > 1 && pick != null && !f.ofList && !f.song) QualityButton(f, pick, choice)
            Checkbox(checked = on, onCheckedChange = { choice.tick(f, it) })
        }
    }
}

private const val AUDIO_ONLY = "Audio only"

private fun describe(f: GrabFile, pick: StreamPick?, plain: Boolean): String {
    if (pick != null) return listOfNotNull(
        AUDIO_ONLY.takeIf { f.soundOnly && !plain },
        pick.label.takeIf { (f.qualities.size == 1 || f.song) && it != "Original" && it != AUDIO_ONLY },
        pick.seconds.takeIf { it > 0 }?.let { formatDuration(it.toLong().coerceAtLeast(1)) },
        pick.guessedSize().takeIf { it > 0 }?.let { "about ${formatBytes(it)}" },
        f.host.takeIf { !pick.page || pick.seconds <= 0 },
    ).joinToString(" · ")
    if (f.magnet) return "Magnet link"
    if (f.photo) return listOfNotNull("${f.width} × ${f.height}".takeIf { f.width > 0 && f.height > 0 }, f.size.takeIf { it > 0 }?.let(::formatBytes)).joinToString(" · ").ifEmpty { "Photo" }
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
