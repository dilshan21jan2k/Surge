package com.surge.dm

import android.graphics.Bitmap
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.theme.SurgeTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import kotlin.math.sin

// "Slate" of Surge for Windows: the pictures of both stand side by side. (On a phone the colors come from the wallpaper.)
private val SlateLight = lightColorScheme(
    primary = Color(0xFF535A65), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFD1D7E4), onPrimaryContainer = Color(0xFF192029),
    inversePrimary = Color(0xFFC0C7D3), secondary = Color(0xFF555A61), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFD1D4DD),
    onSecondaryContainer = Color(0xFF1F242B), tertiary = Color(0xFF878C94), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFC5C9D2),
    onTertiaryContainer = Color(0xFF1F242B), background = Color(0xFFFAF9FC), surface = Color(0xFFFAF9FC), onBackground = Color(0xFF1A1C1E),
    onSurface = Color(0xFF1A1C1E), surfaceVariant = Color(0xFFE3E2E5), onSurfaceVariant = Color(0xFF4B4B4E), outline = Color(0xFF777779),
    outlineVariant = Color(0xFFC7C6C9), surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF4F3F6), surfaceContainer = Color(0xFFEFEDF0),
    surfaceContainerHigh = Color(0xFFE9E8EA), surfaceContainerHighest = Color(0xFFE0DFE2), inverseSurface = Color(0xFF2F3033), inverseOnSurface = Color(0xFFF1F0F3),
)
private val SlateDark = darkColorScheme(
    primary = Color(0xFFC0C7D3), onPrimary = Color(0xFF192029), primaryContainer = Color(0xFF454C56), onPrimaryContainer = Color(0xFFE8EEFB),
    inversePrimary = Color(0xFF535A65), secondary = Color(0xFFBDC1CA), onSecondary = Color(0xFF2C3138), secondaryContainer = Color(0xFF40454C),
    onSecondaryContainer = Color(0xFFE4E8F1), tertiary = Color(0xFF92969F), onTertiary = Color(0xFF171C22), tertiaryContainer = Color(0xFF51555D),
    onTertiaryContainer = Color(0xFFEAEEF7), background = Color(0xFF141618), surface = Color(0xFF141618), onBackground = Color(0xFFE6E5E8),
    onSurface = Color(0xFFE6E5E8), surfaceVariant = Color(0xFF464749), onSurfaceVariant = Color(0xFFC1C0C3), outline = Color(0xFF8B8B8E),
    outlineVariant = Color(0xFF444447), surfaceContainerLowest = Color(0xFF0D0E10), surfaceContainerLow = Color(0xFF1A1C1E), surfaceContainer = Color(0xFF212224),
    surfaceContainerHigh = Color(0xFF292A2C), surfaceContainerHighest = Color(0xFF363739), inverseSurface = Color(0xFFE3E2E5), inverseOnSurface = Color(0xFF2F3033),
)

/** The pictures of the app on its page on GitHub (build/shots/page-*.png), with free films and open programs as examples. */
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
        LiveStore.update(1) { it.copy(history = List(90) { i -> (17_500_000 + 2_400_000 * sin(i / 9.0) + 900_000 * sin(i / 2.3)).toFloat() }, peakSpeed = 22_200_000, activeConnections = 7,
            connections = segs.mapIndexed { i, s -> ConnLive(s.start, s.end, s.done, if (s.complete) 0 else 2_300_000L + i * 97_000, !s.complete) }) }
        val pieces = 1_380
        add(DownloadItem(2, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", fileName = "Fedora-Workstation-Live-43-1.6.x86_64", dir = dir, threads = 1, createdAt = now - 200_000,
            status = Status.DOWNLOADING, totalBytes = 2_760 * mb, downloadedBytes = 922 * mb, speed = 6_400_000, startedAt = now - 190_000, activeMs = 190_000))
        LiveStore.update(2) { it.copy(torrent = TorrentLive(state = "Downloading", peers = 31, seeds = 140, connections = 38, numPieces = pieces, pieceSize = 2 * 1024 * 1024, pieces = BooleanArray(pieces) { i -> i < 330 || i % 13 == 0 || i in 700..790 })) }
        add(DownloadItem(3, url = "https://download.documentfoundation.org/LibreOffice.apk", fileName = "LibreOffice Viewer.apk", dir = dir, threads = 8, createdAt = now - 60_000, status = Status.QUEUED))
        add(DownloadItem(4, url = "https://studio.blender.org/films/sintel", fileName = "Sintel - Snow Fight.m4a", dir = dir, threads = 4, createdAt = now - 900_000, status = Status.COMPLETED, totalBytes = 9_860_000, downloadedBytes = 9_860_000, completedAt = now - 1_900_000, picture = site.base + "/p/album.jpg"))
        add(DownloadItem(5, url = "https://studio.blender.org/films/sprite-fright", fileName = "Sprite Fright.mp4", dir = dir, threads = 4, createdAt = now - 990_000, status = Status.COMPLETED, totalBytes = 512 * mb, downloadedBytes = 512 * mb, completedAt = now - 5_000_000, picture = site.base + "/p/harbour.jpg"))
        add(DownloadItem(6, url = "https://www.gutenberg.org/books.zip", fileName = "gutenberg-books.zip", dir = dir, threads = 4, createdAt = now - 999_000, status = Status.COMPLETED, totalBytes = 356 * mb, downloadedBytes = 356 * mb, completedAt = now - 9_000_000))
    }
    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        site.close(); Prefs.batteryHintDismissed.set(false); Prefs.theme.set(0); Updates.setForTests(Updates.State.None); YtDlp.command = null; YtDlp.forget(); work.deleteRecursively()
    }
    private fun add(i: DownloadItem) = DownloadStore.add(i)

    private fun settle(n: Int = 10) = repeat(n) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(15) }
    private fun until(what: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!what()) { check(System.currentTimeMillis() < end) { "Not there in time" }; settle(1) } }
    private fun save(name: String) = File(out, "page-$name.png").outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    /** Surge as it is, in the colors of the pictures. */
    @Composable private fun Slate(content: @Composable () -> Unit) = SurgeTheme {
        MaterialTheme(colorScheme = if (Prefs.theme.value == 2) SlateDark else SlateLight, motionScheme = MaterialTheme.motionScheme, shapes = MaterialTheme.shapes, typography = MaterialTheme.typography) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
        }
    }
    private fun show(name: String, pictures: List<Long> = listOf(4, 5), content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { content() } }
        until { pictures.all { Thumbs.ready(it) != null } }
        settle(); save(name)
    }

    @Test fun list() = show("list") { HomeScreen({}, {}, {}) }
    @Test fun details() = show("details", emptyList()) { DetailScreen(1, {}) }
    @Test fun dark() {
        Prefs.theme.set(2)
        Updates.setForTests(Updates.State.Ready(Updates.News("1.0.30", "", 31_900_000, "", emptyList())))
        show("dark", listOf(4)) { HomeScreen({}, {}, {}) }
    }
    @Test fun updates() {
        Updates.setForTests(Updates.State.Ready(Updates.News("1.0.30", "", 31_900_000, "", listOf("What is new in this version stands here, before you install it."))))
        show("updates", emptyList()) { com.surge.dm.ui.SettingsPageScreen(com.surge.dm.ui.SettingsPage.UPDATES, {}) }
    }
    @Test fun video() {
        val yt = FakeYtDlp(File(work, "yt").apply { mkdirs() }).apply { install() }
        fun v(id: String, h: Int, size: Int) = format(id, "https://r1.googlevideo.com/$id", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = size * mb, fps = 30)
        yt.video("aqz-KE-bpKQ", about("Big Buck Bunny", "Blender", 635.0), v("313", 2160, 640), v("271", 1440, 300), v("137", 1080, 158), v("136", 720, 82), v("135", 480, 41), v("134", 360, 24),
            format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 10_200_000))
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { AddDownloadSheet(AddRequest(url = "https://youtu.be/aqz-KE-bpKQ"), {}, preview = true) } }
        until { rule.onAllNodesWithText("2 files found").fetchSemanticsNodes().isNotEmpty() }
        settle(); rule.onNodeWithText("1080p").performClick(); settle(); save("video")
    }
}
