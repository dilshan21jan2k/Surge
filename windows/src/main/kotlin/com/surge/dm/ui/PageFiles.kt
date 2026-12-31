package com.surge.dm.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Category
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.grab.guessedSize
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.ui.components.*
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
    }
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

    fun reset() { ticked.clear(); qualities.clear(); common = null; filter = null; touched = false }

    /** The page had just one file, so that's surely the one that was wanted. */
    fun tickTheOnlyOne(grab: Grab) {
        if (touched || grab.busy) return
        val files = grab.files.filter { !it.page && !it.soundOnly && !it.videoToo && it.category != Category.IMAGE }
        val only = files.singleOrNull()?.takeIf { !isTicked(it) } ?: return
        ticked[only.key] = true
    }
}

private fun plural(c: Category) = when (c) {
    Category.VIDEO -> "Videos"
    Category.MUSIC -> "Music"
    Category.IMAGE -> "Images"
    Category.DOCUMENT -> "Documents"
    Category.APP -> "Programs"
    Category.ARCHIVE -> "Archives"
    Category.TORRENT -> "Torrents"
    Category.OTHER -> "Other"
}

/** The page that was scanned: its title, how far the search is, and what couldn't be saved. */
@Composable
fun PageCard(grab: Grab, choice: PageChoice) {
    val n = grab.files.count { !it.page }
    Column(Modifier.fillMaxWidth().background(scheme.surfaceContainerHigh, RoundedCornerShape(22.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(Modifier.heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp), Alignment.Center) {
                if (grab.busy) LoadingIndicator(Modifier.size(44.dp)) else Ic(if (n > 0) Icons.Rounded.TravelExplore else Icons.Rounded.SearchOff, 26, scheme.primary)
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Txt(
                    when {
                        grab.busy && n == 0 && grab.step.isNotEmpty() -> "Reading the link…"
                        grab.busy && n == 0 -> "Looking for files…"
                        grab.busy -> "$n found, still looking…"
                        n == 0 -> "No files found on this page"
                        grab.files.any { it.ofList } -> { val what = if (grab.files.all { it.category == Category.MUSIC }) "track" else "video"; if (n == 1) "1 $what found" else "$n ${what}s found" }
                        n == 1 -> "1 file found"
                        else -> "$n files found"
                    }, 16, 500, line = 22,
                )
                Txt(grab.step.ifBlank { grab.title.ifBlank { hostOf(grab.url) } }, 13, color = scheme.onSurfaceVariant, line = 18, max = 2)
            }
            // One kind of file needs no row to filter them by.
            val real = grab.files.filter { !it.page }
            if (real.size > 1 && real.distinctBy { it.category }.size == 1) { val all = real.all(choice::isTicked); TextBtn(if (all) "Clear" else "Select all") { real.forEach { choice.tick(it, !all) } } }
            grab.files.firstOrNull { it.ofList && !it.song && it.qualities.size > 1 }?.let { f ->
                Txt("Quality for all", 13, 500, scheme.onSurfaceVariant)
                choice.size(f)?.let { QualityButton(f, it, choice) }
            }
        }
        grab.notes.forEach { note ->
            Row(Modifier.padding(top = 10.dp, start = 12.dp), Arrangement.spacedBy(10.dp)) { Ic(Icons.Rounded.Info, 18, scheme.onSurfaceVariant); Txt(note, 13, color = scheme.onSurfaceVariant, line = 18) }
        }
    }
}

/** The files themselves, with a fixed row on top to filter them by type and tick them all. */
fun LazyListScope.pageFiles(grab: Grab, choice: PageChoice) {
    val shown = choice.shown(grab)
    val real = grab.files.filter { !it.page }
    if (real.distinctBy { it.category }.size > 1) stickyHeader("filter") {
        val kinds = Category.entries.filter { c -> real.any { it.category == c } }
        val tickable = shown.filter { !it.page }
        val all = tickable.isNotEmpty() && tickable.all(choice::isTicked)
        Row(Modifier.fillMaxWidth().background(scheme.surfaceContainerLow).padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Pill("All", choice.filter == null) { choice.filter = null }
                kinds.forEach { c -> Pill("${plural(c)} ${real.count { it.category == c }}", choice.filter == c) { choice.filter = if (choice.filter == c) null else c } }
            }
            TextBtn(if (all) "Clear" else "Select all") { tickable.forEach { choice.tick(it, !all) } }
        }
    }
    if (choice.hasCommonOptions(grab)) item("audio") {
        Box(Modifier.padding(bottom = 12.dp).fillMaxWidth().background(scheme.surfaceContainerHigh, RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 14.dp)) {
            SoundOptions(YouTube.songs(0.0), scope = if (real.size == 1) null else "For everything in this list")
        }
    }
    val open = shown.indexOfFirst(choice::hasOptions)
    val rows = shown.size + if (open >= 0) 1 else 0
    itemsIndexed(shown, { _, f -> f.key }) { i, f ->
        Column(Modifier.animateItem()) {
            FileRow(f, if (open in 0..<i) i + 1 else i, rows, choice)
            if (i == open) GroupCard(i + 1, rows, color = scheme.surfaceContainerHigh, outer = 24.dp) { SoundOptions(f.qualities, Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) }
        }
    }
}

@Composable
private fun Pill(text: String, on: Boolean, onClick: () -> Unit) = Box(
    Modifier.height(34.dp).clip(CircleShape).background(if (on) scheme.secondaryContainer else scheme.surfaceContainerHigh).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp), Alignment.Center,
) { Txt(text, 13, 500, if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant, max = 1) }

@Composable
private fun FileRow(f: GrabFile, index: Int, count: Int, choice: PageChoice) {
    val on = choice.isTicked(f)
    val pick = choice.quality(f)
    val back by animateColorAsState(if (on) scheme.secondaryContainer else scheme.surfaceContainerHigh, label = "row")
    GroupCard(index, count, Modifier.semantics { role = Role.Checkbox; selected = on }, back, 24.dp, { choice.tick(f, !on) }) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            FileTile(f.category, rememberPicture(f), 42.dp, back = if (on && f.category in listOf(Category.MUSIC, Category.ARCHIVE)) scheme.surfaceContainerLow else null)
            Column(Modifier.weight(1f)) {
                Txt(if (f.page) "Save the page itself" else f.nameFor(pick), 15, 500, line = 20, max = 2)
                Txt(describe(f, pick), 13, color = if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant, line = 18, max = 1)
            }
            if (f.qualities.size > 1 && pick != null && !f.ofList && !f.song) QualityButton(f, pick, choice, on)
            CheckMark(on)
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
private fun QualityButton(f: GrabFile, pick: StreamPick, choice: PageChoice, on: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.padding(start = 8.dp).height(34.dp).clip(CircleShape).background(if (on) scheme.surfaceContainerLow else scheme.surfaceContainerHighest).clickable(role = Role.Button) { open = true }.padding(start = 14.dp, end = 8.dp),
            Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) { Txt(pick.label, 14, 500, max = 1); Ic(Icons.Rounded.ExpandMore, 18, what = "Change quality") }
        Menu(open, { open = false }, end = true, width = 200.dp) {
            f.qualities.forEachIndexed { i, q -> MenuItem(q.label, on = q == pick, extra = q.guessedSize().takeIf { it > 0 }?.let { "about ${formatBytes(it)}" }) { choice.pick(f, i) } }
        }
    }
}
