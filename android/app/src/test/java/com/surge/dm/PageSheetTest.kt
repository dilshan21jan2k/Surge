package com.surge.dm

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.theme.SurgeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Pasting the link of a web page: the list of files in the add window, and what Download does with the ticked ones. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class PageSheetTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var site: TestSite
    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true)
        Prefs.dynamicColor.set(false); Prefs.autoRetry.set(false); Prefs.maxConcurrent.set(1); Prefs.downloadDir.set("/storage/emulated/0/Download/Surge")
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        site = TestSite()
        fun file(p: String, n: Int, type: String) = site.file(p, ByteArray(n), type)
        file("/f/Field-recordings.zip", 9_400_000, "application/zip"); file("/f/trailer-720p.mp4", 6_300_000, "video/mp4")
        file("/f/Booklet.pdf", 1_820_000, "application/pdf"); file("/f/Harbour-theme.mp3", 4_100_000, "audio/mpeg")
        file("/i/poster.jpg", 640_000, "image/jpeg"); file("/i/still-1.jpg", 310_000, "image/jpeg"); file("/i/still-2.jpg", 298_000, "image/jpeg")
        site.page("/s/m.m3u8", "#EXTM3U\n" + listOf(Triple(3840, 2160, 14_000_000), Triple(1920, 1080, 5_200_000), Triple(1280, 720, 2_800_000), Triple(640, 360, 800_000))
            .joinToString("\n") { "#EXT-X-STREAM-INF:BANDWIDTH=${it.third},RESOLUTION=${it.first}x${it.second}\nv${it.second}.m3u8" }, "application/x-mpegurl")
        for (h in listOf(2160, 1080, 720, 360)) site.page("/s/v$h.m3u8", "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n" + (0 until 186).joinToString("\n") { "#EXTINF:4,\nv${h}_$it.ts" } + "\n#EXT-X-ENDLIST", "application/x-mpegurl")
        site.page("/films/harbour", """<title>The Harbour (2026) - short film</title><video src="/s/m.m3u8"></video><a href="/f/trailer-720p.mp4">Trailer</a>
            <a href="/f/Harbour-theme.mp3">Theme</a><a href="/f/Booklet.pdf">Booklet</a><a href="/f/Field-recordings.zip">Recordings</a>
            <a href="magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=The+Harbour+(all+extras)">All</a>
            <img src="/i/poster.jpg"><img src="/i/still-1.jpg"><img src="/i/still-2.jpg"><iframe src="https://www.youtube.com/embed/x"></iframe>""")
        site.page("/empty", "<title>Nothing here</title><p>Just words.</p>")
        site.page("/one", "<title>One</title><a href='/f/Booklet.pdf'>B</a>")
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        Prefs.maxConcurrent.set(3)
        site.close()
    }

    private fun save(name: String) {
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun open(path: String, waitFor: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { AddDownloadSheet(AddRequest(url = site.base + path), {}, preview = true) } }
        until { rule.onAllNodesWithText(waitFor).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
    }

    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); if (check()) return; Thread.sleep(20) }
        save("fail"); throw AssertionError("Not there in time")
    }

    private fun settle() = repeat(6) { rule.mainClock.advanceTimeBy(150); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    private fun tap(text: String) { rule.onNodeWithText(text).performClick(); settle() }

    @Test fun listTickAndDownload() {
        open("/films/harbour", "9 files found")
        rule.onNodeWithText("Choose files").assertIsNotEnabled()
        save("30-page-files")
        tap("2160p")
        tap("1080p")
        tap("Harbour-theme.mp3")
        rule.onNodeWithText("Download 2 files").assertIsEnabled()
        tap("Booklet.pdf")
        rule.onNodeWithText("Download 3 files").assertIsEnabled()
        save("31-page-ticked")
        tap("Booklet.pdf")
        tap("Download 2 files")
        until { DownloadStore.items.value.size == 2 }
        val stream = DownloadStore.items.value.single { it.kind == Kind.STREAM }
        assertEquals("The Harbour (2026) - short film.mp4", stream.fileName)
        assertEquals("1080p", stream.stream!!.label)
        assertEquals(site.base + "/s/v1080.m3u8", stream.stream!!.video)
        assertEquals(site.base + "/films/harbour", stream.referer)
        assertEquals("Harbour-theme.mp3", DownloadStore.items.value.single { it.kind == Kind.HTTP }.fileName)
    }

    @Test fun filterAndSelectAll() {
        open("/films/harbour", "9 files found")
        tap("Videos 2"); tap("Select all")
        rule.onNodeWithText("Download 2 files").assertIsEnabled()
        tap("All")
        rule.onRoot().performTouchInput { swipeUp(startY = centerY + 250f, endY = centerY - 350f, durationMillis = 300) }
        rule.mainClock.advanceTimeBy(2_000)
        save("32-page-scrolled")
        rule.onNodeWithText("Select all").assertExists() // the filter row stays
        tap("Select all")
        rule.onNodeWithText("Download 9 files").assertIsEnabled()
        tap("Clear")
        rule.onNodeWithText("Choose files").assertIsNotEnabled()
    }

    @Test fun oneFileIsTicked() { open("/one", "1 file found"); rule.onNodeWithText("Download").assertIsEnabled(); save("33-page-one") }

    @Test fun nothingThere() {
        open("/empty", "No files found on this page")
        save("34-page-empty")
        tap("Save the page itself")
        rule.onNodeWithText("Download").assertIsEnabled()
    }

    @Test fun dark() { Prefs.theme.set(2); try { open("/films/harbour", "9 files found"); tap("The Harbour (2026) - short film.mp4"); save("35-page-dark") } finally { Prefs.theme.set(0) } }

    @Config(qualifiers = "w412dp-h2200dp-xhdpi") @Test fun streamDetail() {
        val pieces = 186; val have = BooleanArray(pieces) { it < 97 || it in 98..101 }
        DownloadStore.add(DownloadItem(id = 77, kind = Kind.STREAM, url = "https://films.example/h/m.m3u8", fileName = "The Harbour (2026).mp4", dir = "/storage/emulated/0/Download/Surge", threads = 8,
            createdAt = System.currentTimeMillis(), status = Status.DOWNLOADING, totalBytes = 483_600_000, downloadedBytes = 262_000_000, resumable = true, mimeType = "video/mp4", speed = 5_400_000,
            referer = "https://films.example/harbour", activeMs = 48_000, startedAt = System.currentTimeMillis() - 48_000, stream = StreamPick(false, "https://films.example/h/v.m3u8", null, "1080p", 5_200_000, 744.0), pieces = pieces, piecesDone = 101))
        LiveStore.update(77) { it.copy(pieces = have, busyPieces = setOf(97, 102, 103, 104, 105), activeConnections = 5, peakSpeed = 6_000_000, history = List(60) { i -> 4_000_000f + i * 20_000 }) }
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { DetailScreen(77, {}) } }
        rule.mainClock.advanceTimeBy(1_500)
        rule.onNodeWithText("101 / 186").assertExists()
        save("36-stream-detail")
    }

    @Test fun streamOnHome() {
        DownloadStore.add(DownloadItem(id = 78, kind = Kind.STREAM, url = "https://films.example/h/m.m3u8", fileName = "The Harbour (2026).mp4", dir = "/x", threads = 8, createdAt = 1, status = Status.DOWNLOADING,
            totalBytes = 483_600_000, downloadedBytes = 262_000_000, speed = 5_400_000, stream = StreamPick(false, "a", null, "1080p", 1, 744.0), pieces = 186, piecesDone = 101))
        LiveStore.update(78) { it.copy(pieces = BooleanArray(186) { i -> i < 101 }, busyPieces = setOf(101, 102)) }
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.mainClock.advanceTimeBy(1_500)
        save("37-stream-home")
        rule.onNodeWithText("about 461 MB", substring = true).assertExists()
    }
}
