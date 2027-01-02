package com.surge.dm

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import android.graphics.Canvas
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.hasContentDescription
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.Link
import com.surge.dm.ui.SettingsPage
import com.surge.dm.ui.SettingsPageScreen
import com.surge.dm.ui.ShowCodeSheet
import androidx.compose.ui.unit.dp
import com.surge.dm.data.ConnLive
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.data.TorrentLive
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.Updates
import com.surge.dm.engine.youtube.Posts
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.UpdateDialogContent
import com.surge.dm.ui.theme.SurgeTheme
import java.io.File
import java.nio.file.Files
import kotlin.math.sin
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How far the torrent's page is moved up, in pixels. */
private const val SCROLL = 1_400f

// "Slate" of Surge for Windows: the pictures of both stand side by side. (On a phone the colors come from the wallpaper.)
internal val SlateLight = lightColorScheme(
    primary = Color(0xFF535A65), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFD1D7E4), onPrimaryContainer = Color(0xFF192029),
    inversePrimary = Color(0xFFC0C7D3), secondary = Color(0xFF555A61), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFD1D4DD),
    onSecondaryContainer = Color(0xFF1F242B), tertiary = Color(0xFF878C94), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFC5C9D2),
    onTertiaryContainer = Color(0xFF1F242B), background = Color(0xFFFAF9FC), surface = Color(0xFFFAF9FC), onBackground = Color(0xFF1A1C1E),
    onSurface = Color(0xFF1A1C1E), surfaceVariant = Color(0xFFE3E2E5), onSurfaceVariant = Color(0xFF4B4B4E), outline = Color(0xFF777779),
    outlineVariant = Color(0xFFC7C6C9), surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF4F3F6), surfaceContainer = Color(0xFFEFEDF0),
    surfaceContainerHigh = Color(0xFFE9E8EA), surfaceContainerHighest = Color(0xFFE0DFE2), inverseSurface = Color(0xFF2F3033), inverseOnSurface = Color(0xFFF1F0F3),
)
internal val SlateDark = darkColorScheme(
    primary = Color(0xFFC0C7D3), onPrimary = Color(0xFF192029), primaryContainer = Color(0xFF454C56), onPrimaryContainer = Color(0xFFE8EEFB),
    inversePrimary = Color(0xFF535A65), secondary = Color(0xFFBDC1CA), onSecondary = Color(0xFF2C3138), secondaryContainer = Color(0xFF40454C),
    onSecondaryContainer = Color(0xFFE4E8F1), tertiary = Color(0xFF92969F), onTertiary = Color(0xFF171C22), tertiaryContainer = Color(0xFF51555D),
    onTertiaryContainer = Color(0xFFEAEEF7), background = Color(0xFF141618), surface = Color(0xFF141618), onBackground = Color(0xFFE6E5E8),
    onSurface = Color(0xFFE6E5E8), surfaceVariant = Color(0xFF464749), onSurfaceVariant = Color(0xFFC1C0C3), outline = Color(0xFF8B8B8E),
    outlineVariant = Color(0xFF444447), surfaceContainerLowest = Color(0xFF0D0E10), surfaceContainerLow = Color(0xFF1A1C1E), surfaceContainer = Color(0xFF212224),
    surfaceContainerHigh = Color(0xFF292A2C), surfaceContainerHighest = Color(0xFF363739), inverseSurface = Color(0xFFE3E2E5), inverseOnSurface = Color(0xFF2F3033),
)

/** Surge as it is, in the colors of the pictures. */
@Composable internal fun Slate(content: @Composable () -> Unit) = Colored(if (Prefs.theme.value == 2) SlateDark else SlateLight, content)
@Composable private fun Colored(colors: ColorScheme, content: @Composable () -> Unit) = SurgeTheme {
    MaterialTheme(colorScheme = colors, motionScheme = MaterialTheme.motionScheme, shapes = MaterialTheme.shapes, typography = MaterialTheme.typography) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
    }
}

/** All of what is on the phone's display, also the windows that lie over each other. */
internal fun ComposeTestRule.screen(): Bitmap {
    val whole = Bitmap.createBitmap(824, 1784, Bitmap.Config.ARGB_8888); val canvas = Canvas(whole)
    val roots = onAllNodes(isRoot())
    roots.fetchSemanticsNodes().forEachIndexed { i, node ->
        if (i == 0) canvas.drawBitmap(roots[0].captureToImage().asAndroidBitmap(), 0f, 0f, null)
        else {
            val view = (node.root as ViewRootForTest).view.rootView; val spot = IntArray(2); view.getLocationOnScreen(spot)
            canvas.save(); canvas.translate(spot[0].toFloat(), spot[1].toFloat()); runOnUiThread { view.draw(canvas) }; canvas.restore()
        }
    }
    return whole
}

/**
 * The pictures of the app on its page on GitHub (build/shots/page-*.png), with free films and open programs as examples: the
 * same ones as those of Surge for Windows (windows/src/test/kotlin/com/surge/dm/Look.kt, "w-"). tools/page_pictures.py puts both together.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h892dp-xhdpi")
class PagePicturesTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val work = Files.createTempDirectory("surge-page").toFile()
    private val dir = "/storage/emulated/0/Download/Surge"
    private val mb = 1L shl 20
    private val now = System.currentTimeMillis()
    private lateinit var site: TestSite

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true)
        Prefs.dynamicColor.set(false); Prefs.batteryHintDismissed.set(true); Prefs.downloadDir.set(dir); Prefs.updateLater.set("")
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        site = TestSite(); Thumbs.forget()
        for (p in listOf("album", "harbour")) site.file("/p/$p.jpg", File(TestSite.STREAMS.parentFile, "pictures/$p.jpg").readBytes(), "image/jpeg")

        val iso = 6_042 * mb; val part = iso / 8
        val segs = listOf(1.0, 0.88, 0.71, 0.64, 0.55, 0.47, 0.39, 0.24).mapIndexed { i, f -> Segment(i * part, (i + 1) * part - 1, (part * f).toLong()) }
        add(DownloadItem(1, url = "https://releases.ubuntu.com/24.04.3/ubuntu-24.04.3-desktop-amd64.iso", fileName = "ubuntu-24.04.3-desktop-amd64.iso", dir = dir, threads = 8, createdAt = now - 215_000,
            status = Status.DOWNLOADING, totalBytes = iso, downloadedBytes = segs.sumOf { it.done }, segments = segs, resumable = true, speed = 19_300_000, startedAt = now - 215_000, activeMs = 215_000))
        LiveStore.update(1) { it.copy(history = wave(19_300_000f), peakSpeed = 22_200_000, activeConnections = 7,
            connections = segs.mapIndexed { i, s -> ConnLive(s.start, s.end, s.done, if (s.complete) 0 else 2_300_000L + i * 97_000, !s.complete) }) }
        add(DownloadItem(2, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:c9e15763f722f23e98a29decdfae341b98d53056", fileName = "Fedora-Workstation-Live-43-1.6.x86_64", dir = dir, threads = 1, createdAt = now - 200_000,
            status = Status.DOWNLOADING, totalBytes = 2_764 * mb, downloadedBytes = 922 * mb, uploadedBytes = 41 * mb, speed = 6_396_000, startedAt = now - 140_000, activeMs = 140_000))
        LiveStore.update(2) { it.copy(history = wave(6_396_000f), peakSpeed = 7_235_000, torrent = TorrentLive("Downloading", 34, 18, 34, 210_000, 2764, 1048576, BooleanArray(2764) { i -> i < 650 || i % 17 == 0 || i in 1400..1560 },
            ((650..664) + (1561..1572)).toSet(), listOf("Fedora/Fedora-Workstation-Live-43-1.6.x86_64.iso" to 2_764 * mb, "Fedora/CHECKSUM" to 2048L), longArrayOf(922 * mb, 2048L), availability = 17.94f)) }
        add(DownloadItem(3, url = "https://download.documentfoundation.org/LibreOffice.apk", fileName = "LibreOffice Viewer.apk", dir = dir, threads = 8, createdAt = now - 60_000, status = Status.QUEUED))
        add(DownloadItem(4, url = "https://studio.blender.org/films/sintel", fileName = "Sintel - Snow Fight.m4a", dir = dir, threads = 4, createdAt = now - 900_000, status = Status.COMPLETED, totalBytes = 9_860_000, downloadedBytes = 9_860_000, completedAt = now - 1_900_000, picture = site.base + "/p/album.jpg", art = site.base + "/p/album.jpg"))
        add(DownloadItem(5, url = "https://studio.blender.org/films/sprite-fright", fileName = "Sprite Fright.mp4", dir = dir, threads = 4, createdAt = now - 990_000, status = Status.COMPLETED, totalBytes = 512 * mb, downloadedBytes = 512 * mb, completedAt = now - 5_000_000, picture = site.base + "/p/harbour.jpg"))
        add(DownloadItem(6, url = "https://www.gutenberg.org/books.zip", fileName = "gutenberg-books.zip", dir = dir, threads = 4, createdAt = now - 999_000, status = Status.COMPLETED, totalBytes = 356 * mb, downloadedBytes = 356 * mb, completedAt = now - 9_000_000))
    }
    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        site.close(); Prefs.batteryHintDismissed.set(false); Prefs.theme.set(0); Updates.setForTests(Updates.State.None); YtDlp.command = null; YtDlp.forget(); work.deleteRecursively()
    }
    /** The speed of the last minute. */
    private fun wave(peak: Float) = List(90) { i -> peak * (0.72f + 0.2f * sin(i / 5f) + 0.08f * sin(i * 1.7f)) }
    private fun add(i: DownloadItem) = DownloadStore.add(i)

    private fun settle(n: Int = 10) = repeat(n) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(15) }
    private fun until(what: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!what()) { check(System.currentTimeMillis() < end) { "Not there in time" }; settle(1) } }
    private fun save(name: String) = File(out, "page-$name.png").outputStream().use { rule.screen().compress(Bitmap.CompressFormat.PNG, 100, it) }
    private fun show(name: String, pictures: List<Long> = listOf(4, 5), content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { content() } }
        until { pictures.all { Thumbs.ready(it) != null } }
        settle(); save(name)
    }

    @Test fun list() = show("list") { HomeScreen({}, {}, {}) }
    @Test fun details() = show("details", emptyList()) { DetailScreen(1, {}) }
    @Test fun torrent() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { DetailScreen(2, {}) } }
        settle()
        // Down to the people it comes from and the map of its pieces.
        rule.onNode(hasScrollAction()).performTouchInput { swipe(Offset(centerX, bottom - 60f), Offset(centerX, bottom - 60f - SCROLL), durationMillis = 1_500) }
        settle(20); save("torrent")
    }
    /** Dark, with its cover. */
    @Test fun song() {
        Prefs.theme.set(2)
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { DetailScreen(4, {}) } }
        until { Thumbs.readyFull(DownloadStore.get(4)!!) != null }
        settle(); save("song")
    }
    @Test fun update() {
        val news = Updates.News("1.0.33", "", 31_900_000, "", listOf("Reads two more sites", "Torrents with many files open faster"))
        Updates.setForTests(Updates.State.Ready(news))
        // The window as UpdateDialog shows it: a real one would be a picture of its own.
        show("update", listOf(4)) {
            HomeScreen({}, {}, {})
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.Center) {
                Surface(Modifier.padding(horizontal = 40.dp), RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 0.dp) {
                    Column(Modifier.padding(24.dp)) {
                        Icon(Icons.Rounded.SystemUpdateAlt, null, Modifier.align(Alignment.CenterHorizontally), MaterialTheme.colorScheme.secondary)
                        Text("Update to Surge ${news.version}?", Modifier.align(Alignment.CenterHorizontally).padding(vertical = 16.dp), style = MaterialTheme.typography.headlineSmall)
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant, LocalTextStyle provides MaterialTheme.typography.bodyMedium) { UpdateDialogContent(news, true) }
                        Row(Modifier.fillMaxWidth().padding(top = 24.dp), Arrangement.End) { TextButton({}) { Text("Later") }; TextButton({}) { Text("Update") } }
                    }
                }
            }
        }
    }
    @Test fun updates() {
        Updates.setForTests(Updates.State.Ready(Updates.News("1.0.33", "", 31_900_000, "", listOf("What is new in this version stands here, before you install it."))))
        show("updates", emptyList()) { com.surge.dm.ui.SettingsPageScreen(com.surge.dm.ui.SettingsPage.UPDATES, {}) }
    }
    @Test fun video() {
        val yt = FakeYtDlp(File(work, "yt").apply { mkdirs() }).apply { install() }
        fun v(id: String, h: Int, size: Int) = format(id, "https://r1.googlevideo.com/$id", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = size * mb, fps = 30)
        yt.video("aqz-KE-bpKQ", about("Big Buck Bunny", "Blender", 635.0), v("313", 2160, 640), v("271", 1440, 300), v("137", 1080, 158), v("136", 720, 82), v("135", 480, 41), v("134", 360, 24),
            format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 10_200_000))
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { AddDownloadSheet(AddRequest(url = "https://youtu.be/aqz-KE-bpKQ"), {}, preview = true) } }
        until { rule.onAllNodesWithText("1 video found").fetchSemanticsNodes().isNotEmpty() }
        settle(); rule.onNodeWithText("1080p").performClick(); settle(); save("video")
    }
    /** A post with photos, three of them ticked. */
    @Test fun photos() {
        val names = listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album"); val sizes = listOf(2048 to 1530, 2048 to 1352, 1738 to 2048, 1080 to 1350, 960 to 960)
        for (n in names) site.file("/p/$n.jpg", File(TestSite.STREAMS.parentFile, "pictures/$n.jpg").readBytes(), "image/jpeg")
        val nodes = names.mapIndexed { i, n -> """{"media":{"__typename":"Photo","id":"10$i","viewer_image":{"uri":"${site.base}/p/$n.jpg","width":${sizes[i % 5].first},"height":${sizes[i % 5].second}}}}""" }
        site.page("/posts/1", """<title>Facebook</title><script type="application/json" data-sjs>{"data":{"node":{"post_id":"5","attachments":[{"styles":{"attachment":{"all_subattachments":{"count":7,"nodes":[${nodes.joinToString(",")}]}}}}],""" +
            """"comet_sections":{"content":{"story":{"message":{"text":"An evening at the harbour"},"actors":[{"name":"Harbour Films"}]}}}}}}</script>""")
        FakeYtDlp(File(work, "ph").apply { mkdirs() }).install()
        Posts.more = mapOf(Regex("/posts/") to Posts.Place.FACEBOOK); Posts.facebook = site.base; Sites.hosts += "127.0.0.1"
        try {
            rule.mainClock.autoAdvance = false
            rule.setContent { Slate { HomeScreen({}, {}, {}); AddDownloadSheet(AddRequest(url = site.base + "/posts/1"), {}) } }
            until { rule.onAllNodesWithText("7 photos found").fetchSemanticsNodes().isNotEmpty() && site.hits.any { it.path == "/p/storm.jpg" } }; settle()
            for (n in listOf(1, 3, 4)) rule.onNode(hasContentDescription("Photo $n,", substring = true)).performClick()
            settle(); rule.onNode(hasContentDescription("Photo 3,", substring = true)).performTouchInput { swipe(Offset(centerX, 0f), Offset(centerX, -470f), durationMillis = 900) }
            until { names.all { n -> site.hits.any { it.path == "/p/$n.jpg" } } }; settle(20); save("photos")
        } finally { Posts.more = emptyMap(); Posts.facebook = "https://www.facebook.com"; Sites.hosts -= "127.0.0.1" }
    }
    /** What another device scans to connect. */
    @Test fun code() {
        val invitation = Invitation("3f".repeat(32), "Pixel 8", listOf("192.168.1.24"), 47821, "q83vEjRWeJASNFZ4mrze8A", "482913", now + 300_000)
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { SettingsPageScreen(SettingsPage.DEVICES, {}); ShowCodeSheet({}, {}) } }
        // The window asks for a real code when it opens. What is shown is a made-up one.
        try { settle(); Link.setForTests(invitation = invitation); settle(); rule.onNodeWithText("482 913").assertExists(); save("code") } finally { Link.resetForTests() }
    }
    @Test fun schedule() {
        Prefs.scheduleStart.set(true); Prefs.startAt.set(60); Prefs.scheduleStop.set(true); Prefs.stopAt.set(7 * 60)
        try { show("schedule", emptyList()) { SettingsPageScreen(SettingsPage.SCHEDULE, {}) } } finally { Prefs.scheduleStart.set(false); Prefs.scheduleStop.set(false) }
    }
    /** The same page in several colors: those that Surge for Windows wrote into looks.txt (Look.kt, "w-look"). */
    @Test fun looks() {
        var n by mutableStateOf(0); val all = File(TestSite.STREAMS.parentFile, "looks.txt").readLines().map { it.split(" ") }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val dark = all[n][0] == "dark"; val c = all[n].drop(1).map { Color(0xFF000000 or it.toLong(16)) }
            Colored((if (dark) darkColorScheme() else lightColorScheme()).copy(primary = c[0], onPrimary = c[1], primaryContainer = c[2], onPrimaryContainer = c[3], secondary = c[4], onSecondary = c[5], secondaryContainer = c[6], onSecondaryContainer = c[7],
                background = c[8], surface = c[8], onBackground = c[9], onSurface = c[9], surfaceVariant = c[10], onSurfaceVariant = c[11], outline = c[12], outlineVariant = c[13], surfaceContainerLowest = c[14], surfaceContainerLow = c[15],
                surfaceContainer = c[16], surfaceContainerHigh = c[17], surfaceContainerHighest = c[18], tertiary = c[19], onTertiary = c[20], tertiaryContainer = c[21], onTertiaryContainer = c[22])) { HomeScreen({}, {}, {}) }
        }
        until { listOf(4L, 5L).all { Thumbs.ready(it) != null } }
        for (i in all.indices) { n = i; settle(); save("look${i + 1}") }
    }
}
