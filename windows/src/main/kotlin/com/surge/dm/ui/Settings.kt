package com.surge.dm.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Assignment
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.surge.dm.App
import com.surge.dm.data.BoolPref
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.IntPref
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.Updates
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.platform.Links
import com.surge.dm.ui.components.*
import com.surge.dm.ui.theme.Colors
import com.surge.dm.ui.theme.LocalDark
import com.surge.dm.ui.theme.SystemLook
import com.surge.dm.ui.theme.colorsOf
import com.surge.dm.util.CrashLog
import com.surge.dm.util.Reports
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatMinutes
import com.surge.dm.util.formatWhen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class Page(val title: String, val icon: ImageVector, val about: String, val group: String) {
    LOOK("Appearance", Icons.Rounded.Palette, "Theme, colors and font", "Interface"),
    WINDOWS("Windows", Icons.Rounded.DesktopWindows, "Links and startup", "Interface"),
    DOWNLOADS("Downloads", Icons.Rounded.Download, "Connections, queue and retries", "Downloading"),
    NETWORK("Network", Icons.Rounded.Wifi, "Speed limit and hotspots", "Downloading"),
    DEVICES("Connected devices", Icons.Rounded.Devices, "Your phone and other PCs", "Downloading"),
    SCHEDULE("Scheduling", Icons.Rounded.Schedule, "Start, stop and shut down", "Automation"),
    STORAGE("Storage", Icons.Rounded.SdCard, "Download location and space", "Storage & files"),
    TORRENTS("Torrents", Icons.Rounded.Hub, "Peers, order and seeding", "Storage & files"),
    UPDATES("Updates", Icons.Rounded.SystemUpdateAlt, "New versions of Surge", "About"),
    ABOUT("About", Icons.Rounded.Info, "Version, reports and licenses", "About"),
}

private val FIND = listOf(
    "Theme" to Page.LOOK, "Dark mode" to Page.LOOK, "Theme color" to Page.LOOK, "Wallpaper colors" to Page.LOOK, "Grey themes" to Page.LOOK, "Windows accent color" to Page.LOOK, "Pure black" to Page.LOOK, "Font" to Page.LOOK,
    "Magnet links" to Page.WINDOWS, ".torrent files" to Page.WINDOWS, "Copied links" to Page.WINDOWS, "Start with Windows" to Page.WINDOWS,
    "Connections per download" to Page.DOWNLOADS, "Downloads at the same time" to Page.DOWNLOADS, "Smart splitting" to Page.DOWNLOADS, "Keep the computer awake" to Page.DOWNLOADS,
    "Retry automatically" to Page.DOWNLOADS, "Continue after a restart" to Page.DOWNLOADS, "Retry attempts" to Page.DOWNLOADS, "Notifications" to Page.DOWNLOADS, "Media sites" to Page.DOWNLOADS, "Site support" to Page.DOWNLOADS,
    "Speed limit" to Page.NETWORK, "Metered networks" to Page.NETWORK,
    "Connect a device" to Page.DEVICES, "Show code" to Page.DEVICES, "Type code" to Page.DEVICES, "Receive without asking" to Page.DEVICES, "Received downloads" to Page.DEVICES, "Name of this PC" to Page.DEVICES, "Send to phone or PC" to Page.DEVICES,
    "Start downloads at" to Page.SCHEDULE, "Stop and shut down at" to Page.SCHEDULE, "When downloads finish" to Page.SCHEDULE, "Turn off the computer" to Page.SCHEDULE,
    "Download location" to Page.STORAGE, "Free space" to Page.STORAGE, "Clear finished" to Page.STORAGE, "Peer connections" to Page.TORRENTS, "Sequential download" to Page.TORRENTS, "Seeding" to Page.TORRENTS,
    "Check for updates" to Page.UPDATES, "Download updates automatically" to Page.UPDATES, "What's new" to Page.UPDATES,
    "Version" to Page.ABOUT, "Privacy" to Page.ABOUT, "Licenses" to Page.ABOUT, "Report a problem" to Page.ABOUT, "Suggest an idea" to Page.ABOUT,
)

/** The settings lie over the window, the list on the left and one page of it on the right. */
@Composable
fun SettingsWindow(focus: FocusRequester) = Sheet(Ui::closeSettings, Dp.Unspecified, Modifier.settingsSize(), scheme.background, escape = false) {
    Steps({ if (it >= 660.dp) 1 else 0 }, Modifier.fillMaxSize()) { step ->
        val both = step == 1
        SideEffect { Ui.bothSettings = both }
        Row(Modifier.fillMaxSize().padding(start = if (both || !Ui.inPage) 18.dp else 10.dp, end = if (both || Ui.inPage) RIM else 18.dp)) {
            if (both || !Ui.inPage) Column(if (both) Modifier.layout { m, c -> val w = (c.maxWidth * 0.29f).roundToInt().coerceIn(236.dp.roundToPx(), 320.dp.roundToPx()); val p = m.measure(c.copy(minWidth = w, maxWidth = w)); layout(w, p.height) { p.place(0, 0) } } else Modifier.weight(1f)) {
                Row(Modifier.padding(top = RIM, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    SearchField(Ui.find, "Search settings", focus, Modifier.weight(1f).height(48.dp), scheme.surfaceContainerHigh) { Ui.find = it }
                    if (!both) IconBtn(Icons.Rounded.Close, "Close settings") { Ui.closeSettings() }
                }
                SettingsList(both)
            }
            if (both) Spacer(Modifier.width(14.dp))
            if (both || Ui.inPage) SettingsPage(Ui.page, Modifier.weight(1f), !both)
        }
    }
}

/** Above the search field, and just as much below the list and around the page. */
private val RIM = 16.dp
/** Around what is on a page. */
private val AROUND = 24.dp

/** As big as is good for reading, and always with something of the window around it. */
private fun Modifier.settingsSize() = layout { m, c ->
    fun size(room: Int, share: Float, most: Dp, small: Dp) = maxOf((room * share).roundToInt(), minOf(room - 40.dp.roundToPx(), small.roundToPx())).coerceIn(0, most.roundToPx())
    val w = size(c.maxWidth, 0.84f, 1180.dp, 700.dp); val h = size(c.maxHeight, 0.94f, 800.dp, 520.dp)
    val p = m.measure(Constraints.fixed(w, h)); layout(w, h) { p.place(0, 0) }
}

/** What there is of the height before anything scrolls. Only read where things are measured. */
private class Room { var px by mutableIntStateOf(0) }
private fun Modifier.tell(room: Room) = layout { m, c -> room.px = c.maxHeight; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) } }

/** How high a line of the list is. */
private val LINE = 68.dp

/** What scrolls under an edge fades out there. */
private fun Modifier.soft(scroll: ScrollState) = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val h = 20.dp.toPx()
    fun edge(top: Boolean, more: Int) {
        val gone = Color.Black.copy(alpha = 1f - (more / h).coerceIn(0f, 1f)); val y = if (top) 0f else size.height - h
        if (more > 0) drawRect(Brush.verticalGradient(if (top) listOf(gone, Color.Black) else listOf(Color.Black, gone), y, y + h), Offset(0f, y), Size(size.width, h), blendMode = BlendMode.DstIn)
    }
    edge(true, scroll.value); edge(false, scroll.maxValue - scroll.value)
}

@Composable
private fun SettingsList(mark: Boolean) = Box(Modifier.fillMaxHeight().padding(bottom = RIM)) {
    val scroll = rememberScrollState()
    val open = { p: Page -> Ui.page = p; Ui.inPage = true }
    val update by Updates.state.collectAsState()
    val news = when (val s = update) { is Updates.State.Ready -> "Surge ${s.news.version} is ready to install"; is Updates.State.Found -> "Surge ${s.news.version} is available"; else -> null }
    // The page that is open can be seen in the list when the settings open.
    val here = remember { BringIntoViewRequester() }
    val density = LocalDensity.current
    LaunchedEffect(Unit) {
        if (!mark) return@LaunchedEffect
        withFrameNanos { } // laid out by then
        with(density) { here.bringIntoView(Rect(0f, -30.dp.toPx(), 1f, (LINE + 30.dp).toPx())) }
    }
    Column(Modifier.fillMaxSize().soft(scroll).verticalScroll(scroll)) {
        val q = Ui.find.trim()
        if (q.isNotEmpty()) {
            val found = FIND.filter { it.first.contains(q, true) || it.second.title.contains(q, true) }
            Heading(if (found.isEmpty()) "No results" else "Results", Modifier.padding(top = 0.dp))
            Group { found.forEach { (name, p) -> card { i, n -> Entry(p.icon, name, p.title, i, n, false, onClick = { open(p) }) } } }
        } else Page.entries.groupBy { it.group }.forEach { (group, pages) ->
            Txt(group, 15, 600, line = 22, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 6.dp))
            pages.forEachIndexed { i, p -> Entry(p.icon, p.title, news.takeIf { p == Page.UPDATES } ?: p.about, i, pages.size, mark && p == Ui.page, if (p == Ui.page) Modifier.bringIntoViewRequester(here) else Modifier) { open(p) } }
        }
    }
    Bar(scroll, Modifier.align(Alignment.CenterEnd).offset(x = 11.dp).fillMaxHeight().padding(vertical = 8.dp))
}

@Composable
private fun Entry(icon: ImageVector, title: String, text: String, index: Int, count: Int, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val back by animateColorAsState(if (on) scheme.secondaryContainer else scheme.surfaceContainer, label = "entry")
    val soft = if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    GroupCard(index, count, modifier, color = back, onClick = onClick) { Line(icon, title, text, soft, if (on) scheme.onSecondaryContainer else LocalContentColor.current, tight = true) }
}

@Composable
internal fun Line(icon: ImageVector, title: String, text: String?, soft: Color = scheme.onSurfaceVariant, front: Color = LocalContentColor.current, tight: Boolean = false, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) = Row(
    modifier.fillMaxWidth().heightIn(min = if (tight) LINE else 64.dp).padding(horizontal = 18.dp, vertical = if (tight) 8.dp else 14.dp), Arrangement.spacedBy(18.dp), Alignment.CenterVertically,
) {
    Ic(icon, 24, soft)
    Column(Modifier.weight(1f)) { Txt(title, 16, color = front, line = 22); if (text != null) Txt(text, 14, color = soft, line = 19) }
    trailing?.invoke()
}

@Composable
private fun SettingsPage(page: Page, modifier: Modifier, back: Boolean) = Column(modifier.fillMaxHeight()) {
    val scroll = remember(page) { ScrollState(0) }
    Row(Modifier.padding(top = RIM, bottom = 12.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back) IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "All settings") { Ui.inPage = false }
        Txt(page.title, 28, 700, line = 36, max = 1, modifier = Modifier.weight(1f).padding(horizontal = if (back) 8.dp else 18.dp))
        IconBtn(Icons.Rounded.Close, "Close settings (Esc)") { Ui.closeSettings() }
    }
    CompositionLocalProvider(LocalCard provides scheme.surfaceContainerHigh) {
        val room = remember { Room() }
        Box(Modifier.padding(bottom = RIM).weight(1f).clip(RoundedCornerShape(26.dp)).background(scheme.surfaceContainerLow).tell(room)) {
            if (page == Page.ABOUT) Column(Modifier.fillMaxSize().verticalScroll(scroll)) { About(room) }
            else Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = AROUND, end = AROUND, bottom = AROUND)) {
                Column(Modifier.fillMaxWidth()) {
                    when (page) {
                        Page.LOOK -> Look()
                        Page.WINDOWS -> Windows()
                        Page.DOWNLOADS -> DownloadsPage()
                        Page.NETWORK -> Network()
                        Page.DEVICES -> DevicesPage()
                        Page.SCHEDULE -> Schedule()
                        Page.STORAGE -> StoragePage()
                        Page.TORRENTS -> Torrents()
                        Page.UPDATES -> UpdatesPage()
                        Page.ABOUT -> Unit
                    }
                }
            }
            Bar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 14.dp, horizontal = 4.dp))
        }
    }
}

// ── Parts of the pages ──

@Composable
private fun OnOff(on: Boolean, onChange: (Boolean) -> Unit) = Switch(
    on, onChange, thumbContent = if (on) ({ Ic(Icons.Rounded.Check, 16, scheme.primary) }) else null,
)

internal fun Cards.switch(pref: BoolPref, icon: ImageVector, title: String, text: String, then: (Boolean) -> Unit = {}) = card { i, n ->
    val on by pref.flow.collectAsState()
    val set = { v: Boolean -> pref.set(v); then(v) }
    GroupCard(i, n, Modifier.semantics { toggleableState = ToggleableState(on) }, onClick = { set(!on) }) { Line(icon, title, text) { OnOff(on, set) } }
}

private fun Cards.choice(icon: ImageVector, title: String, options: List<String>, text: String? = null, chosen: @Composable () -> Int, onPick: (Int) -> Unit) = card { i, n ->
    GroupCard(i, n) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Ic(icon, 24, scheme.onSurfaceVariant)
                Column { Txt(title, 16, line = 22); if (text != null) Txt(text, 14, color = scheme.onSurfaceVariant, line = 19) }
            }
            Seg(options, chosen(), Modifier.padding(top = 12.dp).fillMaxWidth(), onPick = onPick)
        }
    }
}

/** A slider with whole steps. */
@Composable
fun Dial(value: Int, range: IntRange, modifier: Modifier = Modifier, step: Int = 1, enabled: Boolean = true, onDone: () -> Unit = {}, onChange: (Int) -> Unit) {
    val state = remember(range, step) { SliderState(value.toFloat(), (range.last - range.first) / step - 1, range.first.toFloat()..range.last.toFloat()) }
    LaunchedEffect(state, value) { state.value = value.toFloat() }
    Slider(
        state, { v -> state.value = v; onChange((((v - range.first) / step).roundToInt() * step + range.first).coerceIn(range)) }, modifier, enabled, onDone,
        track = { s -> SliderDefaults.Track(s, Modifier.height(16.dp), enabled = enabled, drawStopIndicator = null, drawTick = { _, _ -> }, thumbTrackGapSize = 6.dp) },
    )
}

private fun Cards.dial(pref: IntPref, icon: ImageVector, title: String, text: String, range: IntRange, step: Int = 1, steps: List<Int>? = null, name: (Int) -> String = { "$it" }, then: () -> Unit = {}) = card { i, n ->
    val value by pref.flow.collectAsState()
    var now by remember(value) { mutableIntStateOf(steps?.indexOf(value)?.coerceAtLeast(0) ?: value) }
    GroupCard(i, n) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Ic(icon, 24, scheme.onSurfaceVariant); Txt(title, 16, line = 22, modifier = Modifier.weight(1f)); Txt(name(steps?.get(now) ?: now), 16, 500, scheme.primary, numbers = true)
            }
            Dial(now, range, Modifier.padding(start = 42.dp).semantics { contentDescription = title }, step, onDone = { pref.set(steps?.get(now) ?: now); then() }) { now = it }
            Txt(text, 13, color = scheme.onSurfaceVariant, line = 18, modifier = Modifier.padding(start = 42.dp))
        }
    }
}

@Composable
private fun Look() {
    val theme by Prefs.theme.flow.collectAsState()
    val system by Prefs.systemFont.flow.collectAsState()
    Heading("Theme")
    Group { choice(Icons.Rounded.BrightnessMedium, "Dark mode", listOf("System", "Light", "Dark"), chosen = { theme }) { Prefs.theme.set(it) } }
    Heading("Colors")
    Group {
        card { i, n -> GroupCard(i, n) { ThemeColor() } }
        switch(Prefs.pureBlack, Icons.Rounded.Contrast, "Pure black", "Black background in dark mode")
    }
    Heading("Font")
    Group { choice(Icons.Rounded.TextFields, "App font", listOf("Google Sans Flex", "System"), chosen = { if (system) 1 else 0 }) { Prefs.systemFont.set(it == 1) } }
}

/** Every choice shows the colours it is made of. */
@Composable
private fun ThemeColor() = Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
    val id by Prefs.colors.flow.collectAsState()
    val black by Prefs.pureBlack.flow.collectAsState()
    val accent by SystemLook.accent.collectAsState()
    val wallpaper by SystemLook.wallpaper.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { SystemLook.readWallpaper() } }
    val dark = LocalDark.current
    val chosen = Colors.of(id, Prefs.dynamicColor.value)
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        Ic(Icons.Rounded.Palette, 24, scheme.onSurfaceVariant)
        Column { Txt("Theme color", 16, line = 22); Txt("From your wallpaper, the accent color of Windows, or a grey tone", 14, color = scheme.onSurfaceVariant, line = 19) }
    }
    FlowRow(Modifier.padding(start = 32.dp, top = 12.dp), Arrangement.spacedBy(1.dp), Arrangement.spacedBy(6.dp)) {
        Colors.entries.forEach { c ->
            val on = c == chosen
            val s = remember(c, dark, black, accent, wallpaper) { colorsOf(c, dark, black, accent, wallpaper) }
            Column(
                Modifier.width(62.dp).clip(RoundedCornerShape(18.dp)).selectable(on, role = Role.RadioButton) { Prefs.colors.set(c.id) }.padding(vertical = 8.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(50.dp).border(if (on) 3.dp else 1.dp, if (on) scheme.primary else scheme.outlineVariant, CircleShape).padding(if (on) 6.dp else 4.dp).clip(CircleShape).drawBehind {
                    val h = size.height / 2; val w = size.width / 2
                    drawRect(s.primary, size = Size(size.width, h)); drawRect(s.primaryContainer, Offset(0f, h), Size(w, h)); drawRect(s.tertiary, Offset(w, h), Size(w, h))
                })
                Txt(c.label, 12, if (on) 600 else 400, if (on) scheme.onSurface else scheme.onSurfaceVariant, line = 16, max = 1)
            }
        }
    }
}

@Composable
private fun Windows() {
    Heading("Links")
    Group {
        switch(Prefs.magnetLinks, Icons.Rounded.Link, "Open magnet links", "A magnet link clicked in any browser opens in Surge. Windows asks once which app to use.") { Links.apply() }
        switch(Prefs.torrentFiles, Icons.Rounded.Hub, "Open .torrent files", "Double-click a .torrent file and it opens in Surge.") { Links.apply() }
        switch(Prefs.watchCopied, Icons.AutoMirrored.Rounded.Assignment, "Offer to download copied links", "Copy a link to a file, video or song, and a small window asks if Surge should download it.") { if (!it) Notifier.closeCopied() }
    }
    Heading("Startup")
    Group {
        switch(Prefs.startWithWindows, Icons.Rounded.RocketLaunch, "Start with Windows", "Surge opens minimized in the taskbar when you sign in, and goes on with your downloads.") { Links.apply() }
    }
}

@Composable
private fun UpdatesPage() {
    val state by Updates.state.collectAsState()
    Heading("New versions")
    Group {
        card { i, n -> GroupCard(i, n) { Version(state) } }
        switch(Prefs.autoUpdate, Icons.Rounded.CloudDownload, "Download updates automatically", "In the background, but not on metered networks. You choose when to install them.") { if (it && !NetworkMonitor.metered.value) Updates.load() }
    }
    val news = when (val s = state) { is Updates.State.Found -> s.news; is Updates.State.Loading -> s.news; is Updates.State.Ready -> s.news; is Updates.State.Installing -> s.news; else -> null }
    val notes = news?.notes ?: remember(state) { Updates.notesOfThis() }
    if (notes.isEmpty()) return
    Heading(if (news != null) "New in Surge ${news.version}" else "New in this version")
    GroupCard(0, 1) { Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 16.dp)) { Notes(notes) } }
}

@Composable
private fun DownloadsPage() {
    Heading("Speed")
    Group {
        dial(Prefs.threads, Icons.Rounded.Speed, "Connections per download", "Each connection fetches its own part of the file. 8 is a good balance; some servers limit this.", 1..16)
        dial(Prefs.maxConcurrent, Icons.Rounded.Layers, "Downloads at the same time", "Others wait in the queue and start automatically.", 1..6) { DownloadEngine.onLimitChanged() }
        switch(Prefs.smartSplit, Icons.AutoMirrored.Rounded.CallSplit, "Smart splitting", "When a connection finishes its part early, it takes over half of the slowest part left. Keeps speed up to the end.")
    }
    Heading("Reliability")
    Group {
        switch(Prefs.keepAwake, Icons.Rounded.BedtimeOff, "Keep the computer awake", "Windows doesn't go to sleep while something downloads. The screen can still turn off.")
        switch(Prefs.autoRetry, Icons.Rounded.Autorenew, "Retry automatically", "Downloads that stop on an error try again by themselves, waiting longer each time.")
        switch(Prefs.autoResume, Icons.Rounded.RestartAlt, "Continue after a restart", "Downloads that were running continue when Surge or the computer restarts.")
        dial(Prefs.retries, Icons.Rounded.Replay, "Retry attempts", "How often a dropped connection is retried at once, before the download pauses and tries again later.", 0..10)
    }
    Heading("Notifications")
    Group { switch(Prefs.notifyComplete, Icons.Rounded.Notifications, "Notify when finished", "Show a notification you can click to open the file") }
    Heading("Media sites")
    Group { card { i, n -> GroupCard(i, n) { SiteSupport() } } }
}

/** Which version of Surge this is, and whether there is a newer one. */
@Composable
private fun Version(s: Updates.State) {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    val here = "Surge ${CrashLog.version()}"
    val text = when (s) {
        Updates.State.None -> result ?: "You get new versions from Surge's page on GitHub."
        Updates.State.Looking -> "Looking for a newer version…"
        is Updates.State.Found -> "Surge ${s.news.version} is available."
        is Updates.State.Loading -> "Downloading Surge ${s.news.version}… ${(s.share * 100).toInt()}%"
        is Updates.State.Ready -> "Surge ${s.news.version} is ready to install."
        is Updates.State.Installing -> "Installing Surge ${s.news.version}…"
    }
    Line(Icons.Rounded.SystemUpdateAlt, here, text) {
        Box(Modifier.widthIn(min = 88.dp), Alignment.Center) {
            when (s) {
                Updates.State.Looking, is Updates.State.Loading, is Updates.State.Installing -> LoadingIndicator(Modifier.size(40.dp))
                is Updates.State.Found -> Btn("Download", look = Look.TONAL, height = 40.dp) { Updates.load() }
                is Updates.State.Ready -> Btn("Update", height = 40.dp) { Ui.over = Over.Update }
                Updates.State.None -> Btn("Check", look = Look.TONAL, height = 40.dp) {
                    // An answer that is there at once would only flicker.
                    scope.launch { result = try { if (Updates.look(1_200)) null else "This is the newest version." } catch (e: CancellationException) { throw e } catch (e: Exception) { "Couldn't check. Try again later." } }
                }
            }
        }
    }
}

/** Which yt-dlp reads the links of video and music sites, and a button that looks for a newer one. */
@Composable
private fun SiteSupport() {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(YtDlp.version(App.ctx)) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Line(Icons.Rounded.SmartDisplay, "Site support", "yt-dlp $version. " + (result ?: "Updates itself when a site changes something.")) {
        Box(Modifier.width(88.dp), Alignment.Center) {
            if (busy) LoadingIndicator(Modifier.size(40.dp)) else Btn("Check", look = Look.TONAL, height = 40.dp) {
                busy = true
                result = "Looking for a newer version…"
                scope.launch {
                    result = try { if (YtDlp.update(App.ctx) == YtDlp.Update.NEW) "Updated just now." else "This is the newest version." }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { "Couldn't check. Try again later." }
                    version = YtDlp.version(App.ctx)
                    busy = false
                }
            }
        }
    }
}

val speedSteps = listOf(0, 128, 256, 512, 1024, 2048, 5120, 10240)
fun limitName(kb: Int) = if (kb == 0) "Unlimited" else if (kb >= 1024) "${kb / 1024} MB/s" else "$kb KB/s"
fun setLimit(kb: Int) { Prefs.speedLimitKb.set(kb); TorrentEngine.applySettings() }

@Composable
private fun Network() {
    Heading("Limits")
    Group {
        dial(Prefs.speedLimitKb, Icons.Rounded.Timeline, "Speed limit", "Applies to all downloads together, including torrents.", 0..speedSteps.lastIndex, steps = speedSteps, name = ::limitName) { TorrentEngine.applySettings() }
        switch(Prefs.wifiOnly, Icons.Rounded.Wifi, "Pause on metered networks", "Wait while Windows says the connection is metered, like a phone hotspot, and continue by itself afterwards.")
    }
}

@Composable
private fun Schedule() {
    Heading("Every day")
    Group {
        time(Prefs.scheduleStart, Prefs.startAt, Icons.Rounded.PlayCircle, "Start downloads at", "Surge starts by itself and the downloads you kept when closing it continue.")
        time(Prefs.scheduleStop, Prefs.stopAt, Icons.Rounded.StopCircle, "Stop and shut down at", "What's downloading stops and is kept for the next start, then Surge shuts down.")
    }
    Heading("When downloads finish")
    val after by Prefs.whenDone.flow.collectAsState()
    Group {
        choice(Icons.Rounded.PowerSettingsNew, "After the last download", listOf("Do nothing", "Close Surge", "Sleep", "Turn off PC"), "A 60-second countdown with a Cancel button comes first. It never happens while you're using the computer.", { after }) { Prefs.whenDone.set(it) }
    }
}

private fun Cards.time(pref: BoolPref, at: IntPref, icon: ImageVector, title: String, text: String) = card { i, n ->
    val on by pref.flow.collectAsState()
    val minutes by at.flow.collectAsState()
    var asking by remember { mutableStateOf(false) }
    val set = { v: Boolean -> pref.set(v); Scheduler.arm(App.ctx) }
    GroupCard(i, n) {
        Box(Modifier.clickable(role = Role.Switch) { set(!on) }) { Line(icon, title, text) { OnOff(on, set) } }
        Row(Modifier.padding(start = 60.dp, end = 18.dp, bottom = 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Box(Modifier.height(48.dp).clip(RoundedCornerShape(18.dp)).background(if (on) scheme.primaryContainer else scheme.surfaceContainerHighest).clickable(role = Role.Button) { asking = true }.padding(horizontal = 16.dp), Alignment.Center) {
                Txt(formatMinutes(App.ctx, minutes), 22, 600, if (on) scheme.onPrimaryContainer else LocalContentColor.current, line = 30, numbers = true)
            }
            Txt(if (!on) "Off" else if (formatWhen(null, Scheduler.nextAt(minutes)).startsWith("tomorrow")) "Next: tomorrow" else "Next: today", color = scheme.onSurfaceVariant)
        }
    }
    if (asking) {
        val state = rememberTimePickerState(minutes / 60, minutes % 60, is24Hour = !Regex("(?i)[ap]\\.?m").containsMatchIn(formatMinutes(App.ctx, 13 * 60)))
        Ask(Icons.Rounded.Schedule, title, { asking = false }, buttons = {
            TextBtn("Cancel") { asking = false }
            TextBtn("OK") { at.set(state.hour * 60 + state.minute); pref.set(true); Scheduler.arm(App.ctx); asking = false }
        }) { Box(Modifier.fillMaxWidth(), Alignment.Center) { TimeInput(state) } }
    }
}

@Composable
private fun StoragePage() {
    val dir by Prefs.downloadDir.flow.collectAsState()
    val items by DownloadStore.items.collectAsState()
    val space by produceState(-1L to -1L, dir, items.size) { value = withContext(Dispatchers.IO) { Storage.freeSpace(dir) to Storage.totalSpace(dir) } }
    val usual = Storage.defaultDir
    Heading("Download location")
    Group {
        card { i, n -> GroupCard(i, n, onClick = { Pick.folder(dir, "Save downloads to") { if (Storage.canWrite(it.path)) Prefs.downloadDir.set(it.path) else Notifier.say("Surge can't write to this folder. Choose another one.") } }) {
            Line(Icons.Rounded.Folder, "Save downloads to", Storage.pretty(dir)) { Ic(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, scheme.onSurfaceVariant) }
        } }
        if (dir != usual) card { i, n -> GroupCard(i, n, onClick = { Prefs.downloadDir.set(usual); Notifier.say("Using the default folder") }) { Line(Icons.Rounded.RestartAlt, "Use the default folder", Storage.pretty(usual)) } }
    }
    Heading("Space")
    Group {
        card { i, n -> GroupCard(i, n) {
            val done = items.filter { it.status == Status.COMPLETED }.sumOf { it.totalBytes.coerceAtLeast(0) }
            Column(Modifier.padding(bottom = 14.dp)) {
                Line(Icons.Rounded.Storage, "${formatBytes(done)} downloaded" + if (space.first >= 0) " · ${formatBytes(space.first)} free" else "", if (space.second > 0) "of ${formatBytes(space.second)} on this drive" else null)
                if (space.second > 0) Box(Modifier.padding(start = 60.dp, end = 18.dp).fillMaxWidth().height(6.dp).clip(CircleShape).background(scheme.surfaceContainerHighest)) {
                    Box(Modifier.fillMaxWidth(1f - space.first.toFloat() / space.second).fillMaxHeight().background(scheme.primary, CircleShape))
                }
            }
        } }
        card { i, n -> GroupCard(i, n, onClick = { DownloadStore.removeCompleted { DownloadEngine.isLent(it.id) }; Notifier.say("Finished downloads cleared from the list") }) { Line(Icons.Rounded.DeleteSweep, "Clear finished from list", "Files stay on your computer") } }
    }
}

@Composable
private fun Torrents() {
    Heading("Torrents")
    Group {
        dial(Prefs.torrentConnections, Icons.Rounded.Group, "Peer connections", "The most peers Surge talks to at once, across all torrents.", 50..500, 50) { TorrentEngine.applySettings() }
        switch(Prefs.sequential, Icons.Rounded.Download, "Sequential download", "Fetch pieces in order, so videos can be previewed while downloading. Can be slower.")
    }
    Heading("Seeding")
    Group {
        switch(Prefs.seedWhenFinished, Icons.Rounded.CloudUpload, "Seed when finished", "Keep sharing finished torrents with other people until you stop.")
        switch(Prefs.seedWhileDownloading, Icons.Rounded.SwapVert, "Seed while downloading", "Upload to others while torrents download. Off: nothing is shared during the download.")
    }
}

// ── About ──

private const val DEVELOPER_NAME = "Dilshan Karunarathne"
private const val DEVELOPER_LINK = "https://github.com/dilshan21jan2k"

/** The same space on all four sides: the first part takes the height the others leave. */
@Composable
private fun About(room: Room) = Layout({
    Column(Modifier.fillMaxWidth().background(cardColor, RoundedCornerShape(26.dp)).padding(horizontal = 24.dp, vertical = 10.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).background(scheme.primary, RoundedCornerShape(28.dp)), Alignment.Center) { Ic(Glyphs.Surge, 56, scheme.onPrimary) }
        Txt("Surge", 36, 700, line = 42, modifier = Modifier.padding(top = 14.dp))
        Txt("Fast downloads and torrents", 16, color = scheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 14.dp))
        Txt(
            "Surge splits each file into parts and fetches them over several connections at once. It picks up where it stopped, also after a restart, and handles torrents and magnet links too. No ads, no tracking.",
            15, color = scheme.onSurfaceVariant, line = 21, align = TextAlign.Center, modifier = Modifier.widthIn(max = 520.dp).padding(bottom = 16.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(CrashLog.version(), "Windows x64", "Release").forEachIndexed { i, t ->
                Box(Modifier.background(if (i == 2) scheme.primaryContainer else scheme.surfaceContainerHighest, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp)) { Txt(t, w = 500, color = if (i == 2) scheme.onPrimaryContainer else scheme.onSurfaceVariant) }
            }
        }
    }
    Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(3.dp)) {
        Tile(Glyphs.GitHub, "GitHub", RoundedCornerShape(26.dp, 8.dp, 8.dp, 26.dp)) { openLink(Updates.PAGE) }
        Tile(Icons.Rounded.Shield, "Privacy", RoundedCornerShape(8.dp)) { Ui.over = Over.Privacy }
        Tile(Icons.Rounded.Code, "Licenses", RoundedCornerShape(8.dp, 26.dp, 26.dp, 8.dp)) { Ui.over = Over.Licenses }
    }
    Heading("Creator")
    GroupCard(0, 1, onClick = { Ui.over = Over.Creator }) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
            Portrait(66.dp)
            Column(Modifier.weight(1f)) { Txt(DEVELOPER_NAME, 19, 600, line = 26); Txt("Creator of Surge", color = scheme.onSurfaceVariant) }
            Ic(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, scheme.onSurfaceVariant)
        }
    }
}, Modifier.fillMaxWidth().padding(AROUND)) { parts, c ->
    val free = c.copy(minHeight = 0)
    val rest = parts.drop(1).map { it.measure(free) }
    val first = parts[0].measure(free.copy(minHeight = (room.px - 2 * AROUND.roundToPx() - rest.sumOf { it.height }).coerceAtLeast(0)))
    val all = listOf(first) + rest
    layout(c.maxWidth, all.sumOf { it.height }) { var y = 0; all.forEach { it.place(0, y); y += it.height } }
}

@Composable
private fun RowScope.Tile(icon: ImageVector, text: String, shape: RoundedCornerShape, onClick: (() -> Unit)?) = Column(
    Modifier.weight(1f).height(92.dp).clip(shape).background(cardColor).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) { Ic(icon, 26); Txt(text, 15, 500) }

@Composable
private fun Portrait(size: Dp) {
    val picture = remember { org.jetbrains.skia.Image.makeFromEncoded(Page::class.java.getResource("/avatar_creator.webp")!!.readBytes()).let { i -> org.jetbrains.skia.Bitmap.makeFromImage(i) } }
    val image = remember(picture) { picture.asComposeImageBitmap() }
    Image(
        image, null, Modifier.size(size).clip(CookieShape).background(if (LocalDark.current) Color(0xFFC6C6C6) else Color(0xFFE3E3E3)), contentScale = ContentScale.Crop,
        colorFilter = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f); val c = 1.15f; timesAssign(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, 128 * (1 - c), 0f, c, 0f, 0f, 128 * (1 - c), 0f, 0f, c, 0f, 128 * (1 - c), 0f, 0f, 0f, 1f, 0f))) }) },
    )
}

@Composable
fun CreatorCard(onClose: () -> Unit) = Sheet(onClose, 440.dp) {
    Column(Modifier.padding(24.dp)) {
        Row(Modifier.padding(bottom = 24.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            Portrait(92.dp)
            Column { Txt(DEVELOPER_NAME, 23, 700, line = 30); Txt("Creator of Surge", 16, color = scheme.onSurfaceVariant) }
        }
        Btn("Open GitHub profile", height = 54.dp, modifier = Modifier.fillMaxWidth()) { openLink(DEVELOPER_LINK) }
        Btn("Report a problem", Icons.Rounded.BugReport, Look.TONAL, 54.dp, Modifier.padding(top = 10.dp).fillMaxWidth()) { openLink(Reports.problem()) }
        Btn("Suggest an idea", Icons.Rounded.Lightbulb, Look.TONAL, 54.dp, Modifier.padding(top = 10.dp).fillMaxWidth()) { openLink(Reports.idea()) }
    }
}

@Composable
fun PrivacyCard(onClose: () -> Unit) = Ask(Icons.Rounded.Shield, "Privacy", onClose, buttons = { TextBtn("OK", onClick = onClose) }) {
    Long {
        AskText(
            "Surge has no ads, no analytics and no accounts, and collects nothing about you. It only connects to the sites, servers and peers behind the links you add. Copied links are looked at on this computer only, and nothing is kept unless you choose Download.\n\n" +
                "To find the files on a page, it opens the page in a hidden browser (the Edge or Chrome on this computer) that forgets everything before the next one. For video and music sites it asks the site directly, without an account, and for a Spotify link it asks Spotify for the song's name and looks for that on YouTube Music. " +
                "Preview pictures come from the site or from the file itself. Your download list stays on this computer.\n\n" +
                "If you connect another device, the downloads you send to it go straight there through your own network, encrypted.\n\n" +
                "Once a day Surge asks its page on GitHub if there is a newer version, and the program that reads the sites (yt-dlp) gets its updates from GitHub too. If you report a problem, Surge opens a form there that is filled in without links, file names or folders. Nothing is sent before you press the button on that page, and everybody can read it afterwards.",
        )
    }
}

private val LICENSES = listOf(
    "libtorrent" to "BSD 3-Clause",
    "libtorrent4j" to "MIT",
    "Boost" to "Boost Software License 1.0",
    "OpenSSL" to "Apache 2.0",
    "FFmpeg (video and sound)" to "GNU Lesser General Public License 2.1 or later",
    "LAME (makes MP3 files)" to "GNU Library General Public License 2",
    "OpenJDK" to "GPL 2 with Classpath Exception",
    "Compose Multiplatform, Material 3 and Material icons" to "Apache 2.0",
    "Skia" to "BSD 3-Clause",
    "MaterialKolor and Colormath" to "MIT",
    "Kotlin and kotlinx.coroutines" to "Apache 2.0",
    "OkHttp and Okio" to "Apache 2.0",
    "jsoup" to "MIT",
    "ZXing (codes that connect two devices)" to "Apache 2.0",
    "JSON-java" to "Public domain",
    "yt-dlp and yt-dlp-ejs (media sites)" to "Unlicense, with parts under MIT and ISC",
    "Python" to "Python Software Foundation License 2",
    "QuickJS-ng" to "MIT",
    "Google Sans Flex" to "SIL Open Font License 1.1",
    "Octicons (GitHub mark)" to "MIT",
)

@Composable
fun LicensesCard(onClose: () -> Unit) = Ask(Icons.Rounded.Code, "Licenses", onClose, buttons = { TextBtn("OK", onClick = onClose) }) {
    Long {
        AskText("Surge is built with these open-source parts:")
        LICENSES.forEach { (name, license) -> Txt(name, 16, color = scheme.onSurface, line = 22, modifier = Modifier.padding(top = 10.dp)); Txt(license, 14, line = 20) }
    }
}
