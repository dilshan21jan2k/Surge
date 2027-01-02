@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.surge.dm.ui

import com.surge.dm.util.Reports
import com.surge.dm.engine.Updates
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.BugReport
import android.widget.Toast
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.ui.text.style.TextOverflow
import com.surge.dm.engine.Scheduler
import com.surge.dm.util.formatMinutes
import com.surge.dm.util.formatWhen
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.surge.dm.ui.theme.GoogleSansFlex
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Button
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import android.net.Uri
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.surge.dm.R
import com.surge.dm.data.BoolPref
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.IntPref
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.components.GroupCard
import com.surge.dm.ui.components.SearchPill
import com.surge.dm.ui.components.SectionHeader
import com.surge.dm.ui.components.SettingsRow
import com.surge.dm.ui.components.SurgePage
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.util.Battery
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class SettingsPage(val title: String, val icon: ImageVector, val summary: String, val section: String) {
    APPEARANCE("Appearance", Icons.Rounded.Palette, "Theme, colors and font", "Interface"),
    DOWNLOADS("Downloads", Icons.Rounded.Download, "Connections, queue and retries", "Downloading"),
    NETWORK("Network", Icons.Rounded.Wifi, "Speed limit and Wi-Fi only", "Downloading"),
    DEVICES("Connected devices", Icons.Rounded.Devices, "Send downloads to your PC or another phone", "Downloading"),
    SCHEDULE("Scheduling", Icons.Rounded.Schedule, "Start, stop and shut down by itself", "Automation"),
    STORAGE("Storage", Icons.Rounded.SdStorage, "Download location and space", "Storage & files"),
    TORRENTS("Torrents", Icons.Rounded.Hub, "Peers, download order and seeding", "Storage & files"),
    UPDATES("Updates", Icons.Rounded.SystemUpdateAlt, "New versions of Surge", "About"),
    ABOUT("About", Icons.Rounded.Info, "Version, reports and licenses", "About"),
}

/** Everything that can be found with "Search settings". */
private val searchIndex = listOf(
    "Theme" to SettingsPage.APPEARANCE, "Dark mode" to SettingsPage.APPEARANCE, "Dynamic color" to SettingsPage.APPEARANCE,
    "Pure black" to SettingsPage.APPEARANCE, "Font" to SettingsPage.APPEARANCE,
    "Connections per download" to SettingsPage.DOWNLOADS, "Downloads at the same time" to SettingsPage.DOWNLOADS,
    "Smart splitting" to SettingsPage.DOWNLOADS, "Retry attempts" to SettingsPage.DOWNLOADS, "Notifications" to SettingsPage.DOWNLOADS,
    "Run in the background" to SettingsPage.DOWNLOADS, "Battery optimization" to SettingsPage.DOWNLOADS,
    "Retry automatically" to SettingsPage.DOWNLOADS, "Continue after a restart" to SettingsPage.DOWNLOADS,
    "Media sites" to SettingsPage.DOWNLOADS, "Site support" to SettingsPage.DOWNLOADS,
    "Speed limit" to SettingsPage.NETWORK, "Wi-Fi only" to SettingsPage.NETWORK, "Mobile data" to SettingsPage.NETWORK,
    "Connect a PC or a phone" to SettingsPage.DEVICES, "Scan code" to SettingsPage.DEVICES, "Show code" to SettingsPage.DEVICES, "Name of this phone" to SettingsPage.DEVICES, "Send to PC" to SettingsPage.DEVICES,
    "Receive without asking" to SettingsPage.DEVICES, "Save received downloads to" to SettingsPage.DEVICES,
    "Download location" to SettingsPage.STORAGE, "Folder" to SettingsPage.STORAGE, "All files access" to SettingsPage.STORAGE,
    "Storage space" to SettingsPage.STORAGE, "Clear finished" to SettingsPage.STORAGE,
    "Torrent connections" to SettingsPage.TORRENTS, "Sequential download" to SettingsPage.TORRENTS, "Seeding" to SettingsPage.TORRENTS, "Seed while downloading" to SettingsPage.TORRENTS, "Upload" to SettingsPage.TORRENTS, "Magnet" to SettingsPage.TORRENTS,
    "Check for updates" to SettingsPage.UPDATES, "Download updates automatically" to SettingsPage.UPDATES, "What's new" to SettingsPage.UPDATES,
    "Version" to SettingsPage.ABOUT, "Licenses" to SettingsPage.ABOUT, "Privacy" to SettingsPage.ABOUT,
    "Report a problem" to SettingsPage.ABOUT, "Suggest an idea" to SettingsPage.ABOUT, "Feedback" to SettingsPage.ABOUT,
    "Schedule" to SettingsPage.SCHEDULE, "Start downloads at" to SettingsPage.SCHEDULE,
    "Stop and shut down at" to SettingsPage.SCHEDULE, "Shut down when finished" to SettingsPage.SCHEDULE,
    "Timer" to SettingsPage.SCHEDULE,
)

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpen: (SettingsPage) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val dir by Prefs.downloadDir.flow.collectAsState()
    val update = Updates.state.collectAsState().value
    SurgePage(title = "Settings", onBack = onBack) {
        item { SearchPill(query, { query = it }, "Search settings") }
        if (query.isNotBlank()) {
            val hits = searchIndex.filter { (name, page) -> name.contains(query, true) || page.title.contains(query, true) }
            item { SectionHeader(if (hits.isEmpty()) "No results" else "Results") }
            items(hits.size) { i ->
                val (name, page) = hits[i]
                SettingsRow(page.icon, name, page.title, i, hits.size, onClick = { onOpen(page) })
            }
        } else {
            SettingsPage.entries.groupBy { it.section }.forEach { (section, pages) ->
                item { SectionHeader(section) }
                items(pages.size) { i ->
                    val p = pages[i]
                    val summary = when {
                        p == SettingsPage.STORAGE -> "${Storage.pretty(dir)} · ${formatBytes(Storage.freeSpace(dir))} free"
                        p == SettingsPage.UPDATES && update is Updates.State.Ready -> "Surge ${update.news.version} is ready to install"
                        p == SettingsPage.UPDATES && update is Updates.State.Found -> "Surge ${update.news.version} is available"
                        else -> p.summary
                    }
                    SettingsRow(p.icon, p.title, summary, i, pages.size, onClick = { onOpen(p) })
                }
            }
        }
    }
}

@Composable
fun SettingsPageScreen(page: SettingsPage, onBack: () -> Unit, onScan: () -> Unit = {}, onType: () -> Unit = {}, onShow: () -> Unit = {}) {
    // About is laid out to fit the screen as it is, without scrolling.
    if (page == SettingsPage.ABOUT) return AboutScreen(onBack)
    SurgePage(title = page.title, onBack = onBack) {
        when (page) {
            SettingsPage.APPEARANCE -> appearance()
            SettingsPage.DOWNLOADS -> downloads()
            SettingsPage.NETWORK -> network()
            SettingsPage.DEVICES -> item { DevicesPage(onScan, onType, onShow) }
            SettingsPage.SCHEDULE -> schedule()
            SettingsPage.STORAGE -> item { StoragePage() }
            SettingsPage.TORRENTS -> torrents()
            SettingsPage.UPDATES -> updates()
            SettingsPage.ABOUT -> Unit
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.appearance() {
    item { SectionHeader("Theme") }
    item {
        val theme by Prefs.theme.flow.collectAsState()
        GroupCard(0, 1) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.BrightnessMedium, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(22.dp))
                    Text("Dark mode", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp))
                }
                Spacer(Modifier.height(14.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("System", "Light", "Dark").forEachIndexed { i, label ->
                        SegmentedButton(selected = theme == i, onClick = { Prefs.theme.set(i) }, shape = SegmentedButtonDefaults.itemShape(i, 3)) {
                            Text(label)
                        }
                    }
                }
            }
        }
    }
    item { SectionHeader("Colors") }
    val rows = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(Triple(Icons.Rounded.Palette, "Dynamic color" to "Match the colors of your wallpaper", Prefs.dynamicColor))
        add(Triple(Icons.Rounded.Contrast, "Pure black" to "Black background in dark mode, easier on OLED screens", Prefs.pureBlack))
    }
    items(rows.size) { i -> SwitchRow(rows[i].first, rows[i].second.first, rows[i].second.second, rows[i].third, i, rows.size) }
    item { SectionHeader("Font") }
    item {
        val system by Prefs.systemFont.flow.collectAsState()
        GroupCard(0, 1) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.TextFields, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(22.dp))
                    Text("App font", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp))
                }
                Spacer(Modifier.height(14.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !system, onClick = { Prefs.systemFont.set(false) }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                        Text("Google Sans Flex", fontFamily = GoogleSansFlex)
                    }
                    SegmentedButton(selected = system, onClick = { Prefs.systemFont.set(true) }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                        Text("System", fontFamily = FontFamily.Default)
                    }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.downloads() {
    item { SectionHeader("Speed") }
    item {
        SliderRow(Icons.Rounded.Speed, "Connections per download",
            "Each connection fetches its own part of the file. 8 is a good balance; some servers limit this.",
            Prefs.threads, 1..16, 0, 3)
    }
    item {
        SliderRow(Icons.Rounded.Layers, "Downloads at the same time",
            "Others wait in the queue and start automatically.", Prefs.maxConcurrent, 1..6, 1, 3,
            onChanged = { DownloadEngine.onLimitChanged() })
    }
    item {
        SwitchRow(Icons.AutoMirrored.Rounded.CallSplit, "Smart splitting",
            "When a connection finishes its part early, it takes over half of the slowest part left. Keeps speed up to the end.",
            Prefs.smartSplit, 2, 3)
    }
    item { SectionHeader("Reliability") }
    item { BatteryRow(0, 4) }
    item {
        SwitchRow(Icons.Rounded.Autorenew, "Retry automatically",
            "Downloads that stop on an error try again by themselves, waiting longer each time.",
            Prefs.autoRetry, 1, 4)
    }
    item {
        SwitchRow(Icons.Rounded.RestartAlt, "Continue after a restart",
            "Downloads that were running continue when Android closes and reopens Surge.",
            Prefs.autoResume, 2, 4)
    }
    item {
        SliderRow(Icons.Rounded.Replay, "Retry attempts",
            "How often a dropped connection is retried at once, before the download pauses and tries again later.",
            Prefs.retries, 0..10, 3, 4)
    }
    item { SectionHeader("Notifications") }
    item {
        SwitchRow(Icons.Rounded.Notifications, "Notify when finished", "Show a notification you can tap to open the file",
            Prefs.notifyComplete, 0, 1)
    }
    item { SectionHeader("Media sites") }
    item { SiteSupportRow() }
}

/** Which yt-dlp reads the links of video and music sites, and a button that looks for a newer one. */
@Composable
private fun SiteSupportRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(YtDlp.version(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    SettingsRow(
        Icons.Rounded.SmartDisplay, "Site support",
        "yt-dlp $version. " + (result ?: "Updates itself when a site changes something."),
        subtitleLines = 6,
        trailing = {
            // The button keeps its place while it works, so the text beside it doesn't jump.
            Box(contentAlignment = Alignment.Center) {
                FilledTonalButton(
                    onClick = {
                        busy = true
                        result = "Looking for a newer version…"
                        scope.launch {
                            result = try {
                                if (YtDlp.update(ctx.applicationContext) == YtDlp.Update.NEW) "Updated just now." else "This is the newest version."
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                "Couldn't check. Try again later."
                            }
                            version = YtDlp.version(ctx)
                            busy = false
                        }
                    },
                    modifier = Modifier.height(40.dp).alpha(if (busy) 0f else 1f),
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 18.dp),
                ) { Text("Check") }
                if (busy) LoadingIndicator(Modifier.size(32.dp))
            }
        },
    )
}

private val speedSteps = listOf(0, 128, 256, 512, 1024, 2048, 5120, 10240)

private fun androidx.compose.foundation.lazy.LazyListScope.network() {
    item { SectionHeader("Limits") }
    item {
        val limit by Prefs.speedLimitKb.flow.collectAsState()
        var pos by remember(limit) { mutableFloatStateOf(speedSteps.indexOf(limit).coerceAtLeast(0).toFloat()) }
        val shown = speedSteps[pos.toInt()]
        val haptic = LocalHapticFeedback.current
        GroupCard(0, 2) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Timeline, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(22.dp))
                    Text("Speed limit", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), modifier = Modifier.weight(1f))
                    Text(
                        if (shown == 0) "Unlimited" else if (shown >= 1024) "${shown / 1024} MB/s" else "$shown KB/s",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Slider(
                    value = pos,
                    onValueChange = {
                        val snapped = Math.round(it).toFloat()
                        if (snapped != pos) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        pos = snapped
                    },
                    onValueChangeFinished = { Prefs.speedLimitKb.set(speedSteps[pos.toInt()]); TorrentEngine.applySettings() },
                    valueRange = 0f..(speedSteps.size - 1).toFloat(),
                    steps = speedSteps.size - 2,
                    modifier = Modifier.padding(start = 46.dp),
                )
                Text(
                    "Applies to all downloads together, including torrents.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 46.dp),
                )
            }
        }
    }
    item {
        SwitchRow(Icons.Rounded.Wifi, "Wi-Fi only",
            "Pause on mobile data and continue automatically when you're back on Wi-Fi.", Prefs.wifiOnly, 1, 2)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.torrents() {
    item { SectionHeader("Torrents") }
    item {
        SliderRow(Icons.Rounded.People, "Peer connections",
            "The most peers Surge talks to at once, across all torrents.", Prefs.torrentConnections, 50..500, 0, 2, step = 50) {
            TorrentEngine.applySettings()
        }
    }
    item {
        SwitchRow(Icons.Rounded.Download, "Sequential download",
            "Fetch pieces in order, so videos can be previewed while downloading. Can be slower.", Prefs.sequential, 1, 2)
    }
    item { SectionHeader("Seeding") }
    item {
        SwitchRow(Icons.Rounded.CloudUpload, "Seed when finished",
            "Keep sharing finished torrents with other people until you stop. Uses data and battery.", Prefs.seedWhenFinished, 0, 2)
    }
    item {
        SwitchRow(Icons.Rounded.SwapVert, "Seed while downloading",
            "Upload to others while torrents download. Off: nothing is shared during the download.", Prefs.seedWhileDownloading, 1, 2)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.schedule() {
    item { SectionHeader("Every day") }
    item {
        TimeRow(Icons.Rounded.PlayCircle, "Start downloads at",
            "Surge starts by itself and the downloads you kept when shutting it down continue.",
            Prefs.scheduleStart, Prefs.startAt, 0, 2)
    }
    item {
        TimeRow(Icons.Rounded.StopCircle, "Stop and shut down at",
            "What's downloading stops and is kept for the next start, then Surge shuts down.",
            Prefs.scheduleStop, Prefs.stopAt, 1, 2)
    }
    item { SectionHeader("When downloads finish") }
    item {
        SwitchRow(Icons.Rounded.PowerSettingsNew, "Shut down when finished",
            "Closes Surge after the last download and stops seeding, but never while it's open.", Prefs.shutdownWhenDone, 0, 1)
    }
    item { SectionHeader("So it starts on time") }
    item { BatteryRow(0, 1) }
    item {
        Text(
            "To keep downloads for the scheduled start, shut Surge down with the power button on the home page. " +
                "Downloads you paused yourself stay paused.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 16.dp),
        )
    }
}

/** A daily time with a switch: the time sits under the title, and tapping it opens a clock to change it. */
@Composable
private fun TimeRow(icon: ImageVector, title: String, subtitle: String, on: BoolPref, minutes: IntPref, index: Int, count: Int) {
    val ctx = LocalContext.current
    val enabled by on.flow.collectAsState()
    val at by minutes.flow.collectAsState()
    var picking by remember { mutableStateOf(false) }
    val alpha = if (enabled) 1f else 0.5f
    GroupCard(index, count, onClick = { on.set(!enabled); Scheduler.arm(ctx) }) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(22.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Normal))
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = enabled, onCheckedChange = { on.set(it); Scheduler.arm(ctx) })
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.padding(start = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    onClick = { picking = true },
                    shape = RoundedCornerShape(18.dp),
                    color = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Text(
                        formatMinutes(ctx, at),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Text(
                    if (!enabled) "Off"
                    else if (formatWhen(ctx, Scheduler.nextAt(at)).startsWith("tomorrow")) "Next: tomorrow" else "Next: today",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                )
            }
        }
    }
    if (picking) {
        TimeDialog(title, at, onDismiss = { picking = false }) {
            minutes.set(it)
            on.set(true)
            Scheduler.arm(ctx)
        }
    }
}

@Composable
private fun TimeDialog(title: String, initial: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val ctx = LocalContext.current
    val state = rememberTimePickerState(initial / 60, initial % 60, android.text.format.DateFormat.is24HourFormat(ctx))
    TimePickerDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 20.dp)) },
        confirmButton = { TextButton(onClick = { onPick(state.hour * 60 + state.minute); onDismiss() }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) {
        TimePicker(state)
    }
}

@Composable
private fun StoragePage() {
    val ctx = LocalContext.current
    val dir by Prefs.downloadDir.flow.collectAsState()
    val items by DownloadStore.items.collectAsState()
    var access by remember { mutableStateOf(Storage.hasAllFilesAccess()) }
    var needAccess by remember { mutableStateOf(false) }
    var writable by remember(dir, access) { mutableStateOf(true) }
    LaunchedEffect(dir, access) { writable = Storage.canWrite(dir) }
    LifecycleResumeEffect(Unit) {
        access = Storage.hasAllFilesAccess()
        onPauseOrDispose { }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(Storage::treeUriToPath)?.let { path ->
            Prefs.downloadDir.set(path)
            if (!Storage.canWrite(path) && !Storage.hasAllFilesAccess()) needAccess = true
        }
    }
    val free = Storage.freeSpace(dir)
    val total = Storage.totalSpace(dir)
    val used = items.filter { it.status == Status.COMPLETED }.sumOf { it.totalBytes.coerceAtLeast(0) }

    Column {
        SectionHeader("Download location")
        SettingsRow(Icons.Rounded.Folder, "Save downloads to", Storage.pretty(dir) + if (!writable) "\nSurge can't write here yet" else "",
            0, 2, onClick = { pick.launch(null) })
        SettingsRow(Icons.Rounded.RestartAlt, "Use the default folder", Storage.pretty(Storage.defaultDir), 1, 2,
            onClick = { Prefs.downloadDir.set(Storage.defaultDir) }, trailing = null)
        if (Build.VERSION.SDK_INT >= 30) {
            SectionHeader("Permission")
            SettingsRow(
                Icons.Rounded.FolderSpecial, "All files access",
                if (access) "Allowed: Surge can save to any folder" else "Only needed to save outside the Download folder",
                onClick = { ctx.startActivity(Storage.allFilesAccessIntent(ctx)) },
                trailing = { Switch(checked = access, onCheckedChange = { ctx.startActivity(Storage.allFilesAccessIntent(ctx)) }) },
            )
        }
        SectionHeader("Space")
        GroupCard(0, 2) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Storage, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(22.dp))
                    Column {
                        Text("${formatBytes(used)} downloaded · ${formatBytes(free)} free", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp))
                        Text("of ${formatBytes(total)} on this storage", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (total > 0) {
                    Spacer(Modifier.height(14.dp))
                    LinearWavyProgressIndicator(
                        progress = { ((total - free).toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(start = 46.dp),
                        amplitude = { 0f }, waveSpeed = 0.dp,
                    )
                }
            }
        }
        SettingsRow(Icons.Rounded.DeleteSweep, "Clear finished from list", "Files stay on your phone", 1, 2,
            onClick = { DownloadStore.removeCompleted { DownloadEngine.isLent(it.id) } }, trailing = null)
    }

    if (needAccess) {
        AlertDialog(
            onDismissRequest = { needAccess = false },
            title = { Text("Allow access to this folder") },
            text = { Text("Surge can save to Download/ without extra permission. For other folders, Android needs \"All files access\".") },
            confirmButton = { TextButton(onClick = { needAccess = false; ctx.startActivity(Storage.allFilesAccessIntent(ctx)) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { needAccess = false; Prefs.downloadDir.set(Storage.defaultDir) }) { Text("Use default") } },
        )
    }
}

@Composable
private fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val build = remember { buildInfo(ctx) }
    var creator by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<AboutSheet?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Short screens put the title in the top bar, so everything still fits.
        val compact = maxHeight < 700.dp
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { if (compact) Text("About") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            },
        ) { pad ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
                // The card takes whatever height is left, so the page fills the screen exactly. Only when even
                // its smallest form doesn't fit (landscape, very large text) can the page scroll.
                FitPage(
                    viewport = constraints.maxHeight,
                    minMiddle = 250.dp,
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    top = {
                        if (!compact) Text(
                            "About",
                            style = MaterialTheme.typography.displaySmall,
                            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 24.dp),
                        )
                    },
                    middle = { AboutHeader(build) },
                    bottom = {
                        Column(Modifier.padding(bottom = pad.calculateBottomPadding() + 16.dp)) {
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                AboutTile(painterResource(R.drawable.ic_github), "GitHub", tileShape(0), Modifier.weight(1f), compact) { openLink(ctx, Updates.PAGE) }
                                AboutTile(rememberVectorPainter(Icons.Rounded.Shield), "Privacy", tileShape(1), Modifier.weight(1f), compact) { sheet = AboutSheet.PRIVACY }
                                AboutTile(rememberVectorPainter(Icons.Rounded.Code), "Licenses", tileShape(2), Modifier.weight(1f), compact) { sheet = AboutSheet.LICENSES }
                            }
                            SectionHeader("Creator")
                            GroupCard(0, 1, onClick = { creator = true }) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = if (compact) 12.dp else 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CreatorAvatar(if (compact) 56.dp else 68.dp)
                                    Spacer(Modifier.width(18.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(DEVELOPER_NAME, style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold)
                                        Spacer(Modifier.height(2.dp))
                                        Text("Creator of Surge", style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Open", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    },
                )
            }
        }
    }
    if (creator) CreatorSheet(onDismiss = { creator = false })
    sheet?.let { AboutInfoDialog(it, onDismiss = { sheet = null }) }
}

private class BuildInfo(val version: String, val abi: String, val type: String)

private fun buildInfo(ctx: Context): BuildInfo {
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
    val abi = Build.SUPPORTED_ABIS.firstOrNull()?.uppercase().orEmpty()
    val debug = (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    return BuildInfo(version, abi, if (debug) "Debug" else "Release")
}

/**
 * [top], [middle] and [bottom] stacked, with [middle] stretched or shrunk so the three fill [viewport] pixels
 * exactly. [middle] is never made smaller than [minMiddle]: then the whole is taller than the viewport.
 */
@Composable
private fun FitPage(
    viewport: Int,
    minMiddle: Dp,
    modifier: Modifier,
    top: @Composable () -> Unit,
    middle: @Composable () -> Unit,
    bottom: @Composable () -> Unit,
) {
    Layout(contents = listOf(top, middle, bottom), modifier = modifier) { (t, m, b), constraints ->
        val w = constraints.maxWidth
        val loose = Constraints(maxWidth = w)
        val tops = t.map { it.measure(loose) }
        val bottoms = b.map { it.measure(loose) }
        val th = tops.sumOf { it.height }
        val bh = bottoms.sumOf { it.height }
        val mh = maxOf(viewport - th - bh, minMiddle.roundToPx())
        val middles = m.map { it.measure(Constraints.fixed(w, mh)) }
        layout(w, th + mh + bh) {
            var y = 0
            tops.forEach { it.place(0, y); y += it.height }
            middles.forEach { it.place(0, y) }
            y += mh
            bottoms.forEach { it.place(0, y); y += it.height }
        }
    }
}

/**
 * Big card with the app icon, the name, a few words about it, and the build. It gets a fixed height (whatever
 * the page has left) and arranges itself in it: a smaller icon and name on short screens, and the description
 * in full, in short, or not at all, so it is never cut off.
 */
@Composable
private fun AboutHeader(build: BuildInfo) {
    val s = MaterialTheme.colorScheme
    val glyph = painterResource(R.drawable.ic_surge)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(32.dp))
            .background(s.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        val roomy = maxHeight >= 400.dp
        val icon = if (roomy) 104.dp else 80.dp
        val describe = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp)
        val gap = if (roomy) 18.dp else 12.dp
        Layout(
            content = {
                Box(
                    Modifier.size(icon).clip(RoundedCornerShape(icon * 0.29f)).background(s.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(glyph, null, Modifier.size(icon * 0.58f), tint = s.onPrimary)
                }
                Text(
                    "Surge",
                    style = if (roomy) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text("Fast downloads and torrents", style = MaterialTheme.typography.bodyLarge, color = s.onSurfaceVariant, textAlign = TextAlign.Center)
                Text(ABOUT_LONG, style = describe, color = s.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
                Text(ABOUT_SHORT, style = describe, color = s.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (build.version.isNotEmpty()) BuildChip(build.version)
                    if (build.abi.isNotEmpty()) BuildChip(build.abi)
                    BuildChip(build.type, strong = true)
                }
            },
        ) { m, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val logo = m[0].measure(loose)
            val name = m[1].measure(loose)
            val tagline = m[2].measure(loose)
            val chips = m[5].measure(loose)
            val gapPx = gap.roundToPx()
            val fixed = logo.height + (if (roomy) 16.dp else 12.dp).roundToPx() + name.height + 4.dp.roundToPx() +
                tagline.height + gapPx + chips.height
            // The longest description that fits whole, if any.
            val room = constraints.maxHeight - fixed - gapPx
            val about = listOf(m[3], m[4]).map { it.measure(loose) }.firstOrNull { it.height <= room }
            val total = fixed + (about?.let { it.height + gapPx } ?: 0)
            layout(constraints.maxWidth, constraints.maxHeight) {
                val w = constraints.maxWidth
                var y = ((constraints.maxHeight - total) / 2).coerceAtLeast(0)
                fun put(p: androidx.compose.ui.layout.Placeable, after: Int) { p.place((w - p.width) / 2, y); y += p.height + after }
                put(logo, (if (roomy) 16.dp else 12.dp).roundToPx())
                put(name, 4.dp.roundToPx())
                put(tagline, gapPx)
                about?.let { put(it, gapPx) }
                put(chips, 0)
            }
        }
    }
}

private const val ABOUT_LONG = "Surge splits each file into parts and fetches them over several connections at once. " +
    "It picks up where it stopped, keeps going with the screen off, and handles torrents and magnet links too. " +
    "No ads, no tracking."
private const val ABOUT_SHORT = "Fast, resumable downloads over many connections at once, torrents included. No ads, no tracking."

@Composable
private fun BuildChip(text: String, strong: Boolean = false) {
    val s = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = if (strong) s.primaryContainer else s.surfaceContainerHighest) {
        Text(
            text,
            Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
            color = if (strong) s.onPrimaryContainer else s.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** Three tiles that read as one group: round outer corners, tight inner ones. */
private fun tileShape(index: Int) = RoundedCornerShape(
    topStart = if (index == 0) 26.dp else 8.dp,
    bottomStart = if (index == 0) 26.dp else 8.dp,
    topEnd = if (index == 2) 26.dp else 8.dp,
    bottomEnd = if (index == 2) 26.dp else 8.dp,
)

@Composable
private fun AboutTile(icon: Painter, label: String, shape: Shape, modifier: Modifier, compact: Boolean, onClick: () -> Unit) {
    Column(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(vertical = if (compact) 12.dp else 18.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp), maxLines = 1)
    }
}

/** The creator's painted portrait in black and white, cut out of its paper and set on a plain light grey. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CreatorAvatar(size: Dp) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Image(
        painterResource(R.drawable.avatar_creator),
        contentDescription = DEVELOPER_NAME,
        modifier = Modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape())
            .background(if (dark) Color(0xFFC6C6C6) else Color(0xFFE3E3E3)),
        contentScale = ContentScale.Crop,
        colorFilter = BlackAndWhite,
    )
}

/**
 * Grey from each pixel's brightness as the eye sees it (Rec. 709 weights), with a little more
 * contrast than a plain desaturate so the painted strokes keep their depth.
 */
private val BlackAndWhite: ColorFilter = run {
    val contrast = 1.15f
    val off = (0.5f - 0.5f * contrast) * 255f
    val row = floatArrayOf(0.2126f * contrast, 0.7152f * contrast, 0.0722f * contrast, 0f, off)
    ColorFilter.colorMatrix(ColorMatrix(row + row + row + floatArrayOf(0f, 0f, 0f, 1f, 0f)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreatorSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        CreatorSheetContent()
    }
}

/** What the creator sheet shows: avatar, name and role, then a link to the GitHub profile, and the forms for problems and ideas. */
@Composable
internal fun CreatorSheetContent() {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CreatorAvatar(92.dp)
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text(DEVELOPER_NAME, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text("Creator of Surge", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(26.dp))
        Button(onClick = { openLink(ctx, DEVELOPER_LINK) }, Modifier.fillMaxWidth().height(56.dp)) {
            Icon(painterResource(R.drawable.ic_github), null, Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text("Open GitHub profile", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(onClick = { openForm(ctx, Reports.problem(ctx)) }, Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Rounded.BugReport, null, Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text("Report a problem", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(onClick = { openForm(ctx, Reports.idea(ctx)) }, Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Rounded.Lightbulb, null, Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text("Suggest an idea", style = MaterialTheme.typography.titleMedium)
        }
    }
}

private enum class AboutSheet { PRIVACY, LICENSES }

private val LICENSES = listOf(
    "libtorrent4j" to "MIT",
    "libtorrent" to "BSD 3-Clause",
    "Boost" to "Boost Software License 1.0",
    "Jetpack Compose, Material 3 and AndroidX" to "Apache 2.0",
    "Kotlin and kotlinx.coroutines" to "Apache 2.0",
    "jsoup" to "MIT",
    "ZXing (codes that connect two devices)" to "Apache 2.0",
    "yt-dlp and yt-dlp-ejs (media sites)" to "Unlicense, with parts under MIT and ISC",
    "LAME (makes MP3 files)" to "GNU Library General Public License 2",
    "Python" to "Python Software Foundation License 2",
    "QuickJS" to "MIT",
    "OpenSSL" to "Apache 2.0",
    "libffi, Expat, zlib, bzip2 and XZ" to "MIT, zlib, BSD-style and 0BSD",
    "Mozilla CA certificates" to "Mozilla Public License 2.0",
    "Google Sans Flex" to "SIL Open Font License 1.1",
    "Octicons (GitHub mark)" to "MIT",
)

@Composable
private fun AboutInfoDialog(which: AboutSheet, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(if (which == AboutSheet.PRIVACY) Icons.Rounded.Shield else Icons.Rounded.Code, null) },
        title = { Text(if (which == AboutSheet.PRIVACY) "Privacy" else "Licenses") },
        text = {
            if (which == AboutSheet.PRIVACY) Scrolling {
                Text(
                    "Surge has no ads, no analytics and no accounts, and collects nothing about you. " +
                        "It only connects to the sites, servers and peers behind the links you add. To find the files on a page, it opens " +
                        "the page in a hidden browser that forgets everything before the next one. For video and music sites it asks the site directly, without an account, " +
                        "and for a Spotify link it asks Spotify for the song's name and looks for that on YouTube Music. The program that reads these sites (yt-dlp) " +
                        "gets its updates from GitHub, and once a day Surge asks its own page there whether it has a new version. Preview pictures come from the site or from the file itself. " +
                        "Your download list stays on this phone.\n\n" +
                        "If you connect another device, the downloads you send to it go straight there through your own network, encrypted. The camera is only used to read its code, and no picture is kept.\n\n" +
                        "When you report a problem, Surge opens a form on its GitHub page with its version, your phone's model and the error filled in. Links, file names and folders are " +
                        "taken out first, you see everything before it is sent, and everybody can read it afterwards."
                )
            } else Scrolling(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.42f).dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Surge is free software under the GNU General Public License 3. It is built with these open-source parts:")
                    LICENSES.forEach { (name, license) ->
                        Column {
                            Text(name, style = MaterialTheme.typography.bodyLarge)
                            Text(license, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

/** Text in a window that may be longer than the screen. A line shows where more of it is hidden. */
@Composable
private fun Scrolling(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    Column(modifier) {
        HorizontalDivider(color = if (scroll.canScrollBackward) MaterialTheme.colorScheme.outlineVariant else Color.Transparent)
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll)) { content() }
        HorizontalDivider(color = if (scroll.canScrollForward) MaterialTheme.colorScheme.outlineVariant else Color.Transparent)
    }
}

private const val DEVELOPER_NAME = "Dilshan Karunarathne"
private const val DEVELOPER_LINK = "https://github.com/dilshan21jan2k"

/** "Run in the background": whether battery optimization may pause downloads with the screen off. */
@Composable
private fun BatteryRow(index: Int, count: Int) {
    val ctx = LocalContext.current
    var exempt by remember { mutableStateOf(Battery.isExempt(ctx)) }
    var restricted by remember { mutableStateOf(Battery.isRestricted(ctx)) }
    LifecycleResumeEffect(Unit) {
        exempt = Battery.isExempt(ctx)
        restricted = Battery.isRestricted(ctx)
        onPauseOrDispose { }
    }
    val ok = exempt && !restricted
    SettingsRow(
        Icons.Rounded.BatteryChargingFull, "Run in the background",
        when {
            restricted -> "Battery use is set to Restricted, so downloads stop in the background. Tap, then set Battery to Unrestricted."
            exempt -> "Allowed: downloads keep going with the screen off, all night"
            else -> "Battery optimization can pause downloads with the screen off. Tap to allow Surge to run."
        },
        index, count,
        onClick = { Battery.request(ctx) },
        trailing = { Switch(checked = ok, onCheckedChange = { Battery.request(ctx) }) },
    )
}

@Composable
internal fun SwitchRow(icon: ImageVector, title: String, subtitle: String, pref: BoolPref, index: Int, count: Int) {
    val on by pref.flow.collectAsState()
    SettingsRow(icon, title, subtitle, index, count, onClick = { pref.set(!on) }) {
        Switch(checked = on, onCheckedChange = { pref.set(it) })
    }
}

@Composable
private fun SliderRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    pref: IntPref,
    range: IntRange,
    index: Int,
    count: Int,
    step: Int = 1,
    onChanged: () -> Unit = {},
) {
    val value by pref.flow.collectAsState()
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val haptic = LocalHapticFeedback.current
    GroupCard(index, count) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(22.dp))
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), modifier = Modifier.weight(1f))
                Text("${v.toInt()}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
            }
            Slider(
                value = v,
                onValueChange = {
                    val snapped = (Math.round(it / step) * step).toFloat()
                    // A light tick for every step, like a physical dial.
                    if (snapped != v) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    v = snapped
                },
                onValueChangeFinished = { pref.set(v.toInt()); onChanged() },
                valueRange = range.first.toFloat()..range.last.toFloat(),
                steps = (range.last - range.first) / step - 1,
                modifier = Modifier.padding(start = 46.dp),
            )
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 46.dp))
        }
    }
}
