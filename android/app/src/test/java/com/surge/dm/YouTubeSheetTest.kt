package com.surge.dm

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.SettingsPage
import com.surge.dm.ui.SettingsPageScreen
import com.surge.dm.ui.theme.SurgeTheme
import org.json.JSONObject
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
import java.nio.file.Files

/** YouTube links in the add window: one video, a playlist, and links in the "Multiple" tab. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class YouTubeSheetTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val dir = Files.createTempDirectory("surge-yt").toFile()
    private lateinit var yt: FakeYtDlp

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = false, metered = true) // downloads wait, so nothing is fetched
        Prefs.dynamicColor.set(false); Prefs.autoRetry.set(false); Prefs.downloadDir.set("/storage/emulated/0/Download/Surge"); Prefs.soundFormat.set("M4A")
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        yt = FakeYtDlp(dir).apply { install() }
        YouTube.forget("dQw4w9WgXcQ")
        fun v(id: String, h: Int, mb: Int, webm: Boolean = false, fps: Int = 25) = format(id, "https://r1.googlevideo.com/$id", if (webm) "webm" else "mp4", if (webm) "vp9" else "avc1.640028", w = h * 16 / 9, h = h, size = mb * 1_048_576L, fps = fps)
        yt.video("dQw4w9WgXcQ", about("The Harbour at Dawn | Short film", "Harbour Films", 754.0), v("313", 2160, 1490, true), v("271", 1440, 640, true), v("137", 1080, 212), v("136", 720, 96), v("135", 480, 51), v("134", 360, 29),
            format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 12_200_000))
        yt.on("playlist?list=PLharbour", out = listOf("Setting out" to 612, "The old crane" to 488, "Night ferry" to 1093, "Storm warning, part one" to 734, "Storm warning, part two" to 802, "Low tide" to 351, "The last boat" to 1420, "Credits and outtakes" to 205)
            .mapIndexed { i, (t, s) -> JSONObject().put("id", "vid0000000$i").put("title", t).put("duration", s).put("playlist_title", "The Harbour, season 1").toString() })
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = false) }
        NetworkMonitor.setForTests(online = true)
        YtDlp.command = null; YtDlp.forget()
        dir.deleteRecursively()
    }

    private fun save(name: String) {
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); if (check()) return; Thread.sleep(20) }
        save("fail"); throw AssertionError("Not there in time")
    }
    private fun settle() = repeat(6) { rule.mainClock.advanceTimeBy(150); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    private fun tap(text: String) { until { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }; rule.onNodeWithText(text).performClick(); settle() }
    private fun open(url: String, waitFor: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { AddDownloadSheet(AddRequest(url = url), {}, preview = true) } }
        until { rule.onAllNodesWithText(waitFor).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000); settle()
    }

    @Test fun oneVideo() {
        open("https://youtu.be/dQw4w9WgXcQ?si=abc", "1 video found")
        rule.onNodeWithText("Download").assertExists() // the video is ticked, its sound isn't
        rule.onNodeWithText("1080p").assertExists()
        save("40-youtube-video")
        tap("1080p"); save("41-youtube-quality"); tap("2160p")
        rule.onNodeWithText("Audio only", substring = true).performClick(); settle()
        tap("Download 2 files")
        until { DownloadStore.items.value.size == 2 }
        val (sound, video) = DownloadStore.items.value.sortedBy { it.stream!!.video != null }
        assertEquals(2160, video.stream!!.height); assertTrue(video.fileName.endsWith(".mp4"))
        assertTrue(sound.fileName, sound.fileName.endsWith(".m4a") && sound.stream!!.page)
        assertTrue(DownloadStore.items.value.all { it.kind == Kind.STREAM && it.url == "https://www.youtube.com/watch?v=dQw4w9WgXcQ" })
    }

    /** YouTube didn't believe that nobody's a robot. That can be different a moment later. */
    @Test fun robotCheck() {
        yt.on("watch?v=M34P44nuRRc", err = "ERROR: [youtube] M34P44nuRRc: Sign in to confirm you’re not a bot. Use --cookies")
        open("https://youtu.be/M34P44nuRRc?si=abc", "Try again")
        rule.onNodeWithText("flight mode", substring = true).assertExists(); save("44-youtube-robot-check")
        File(dir, "rules.json").writeText("[]"); yt = FakeYtDlp(dir)
        yt.video("M34P44nuRRc", about("Trailer", "Somebody", 143.0), format("137", "https://r1.googlevideo.com/137", "mp4", "avc1.640028", w = 1920, h = 1080, size = 9_000_000), format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 900_000))
        tap("Try again")
        until { rule.onAllNodesWithText("1 video found").fetchSemanticsNodes().isNotEmpty() }
    }

    /** What won't be different later has no such button. */
    @Test fun privateVideo() {
        yt.on("watch?v=M34P44nuRRc", err = "ERROR: [youtube] M34P44nuRRc: Private video")
        open("https://youtu.be/M34P44nuRRc", "This video is private.")
        rule.onNodeWithText("Try again").assertDoesNotExist(); rule.onNodeWithText("Error").assertExists()
    }

    @Test fun playlist() {
        open("https://www.youtube.com/playlist?list=PLharbour", "8 videos found")
        rule.onNodeWithText("Quality for all").assertExists()
        tap("Setting out.mp4"); tap("Night ferry.mp4")
        save("42-youtube-playlist")
        tap("1080p"); tap("Audio only")
        tap("Download 2 files")
        until { DownloadStore.items.value.size == 2 }
        assertEquals(setOf("Setting out.m4a", "Night ferry.m4a"), DownloadStore.items.value.map { it.fileName }.toSet())
        assertTrue(DownloadStore.items.value.all { it.stream!!.video == null && it.stream!!.page })
    }

    @Test fun refusal() {
        yt.on("watch?v=privatevid0", err = "ERROR: [youtube] privatevid0: Private video. Sign in if you've been granted access to this video")
        open("https://youtu.be/privatevid0", "This video is private.")
        save("43-youtube-private")
    }

    @Test fun settings() {
        rule.setContent { SurgeTheme { SettingsPageScreen(SettingsPage.DOWNLOADS, {}) } }
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Site support"))
        rule.onNode(hasText("Media sites")).assertExists()
        rule.onNode(hasText("yt-dlp 2026.12.12. Updates itself", substring = true)).assertExists()
        save("44-youtube-settings")
        // The button looks for a newer version, once per tap, and says what came of it.
        val site = TestSite()
        try {
            YtDlp.releases = site.base + "/release"
            rule.onNodeWithText("Check").performClick()
            until { rule.onAllNodesWithText("Couldn't check. Try again later.", substring = true).fetchSemanticsNodes().isNotEmpty() }
            save("45-check-failed")
            val sha = rule.activity.assets.open("youtube/sha256").use { it.reader().readText().trim() }
            site.page("/release/SHA2-256SUMS", "$sha  yt-dlp\n", "text/plain")
            site.delayMs = 1_500
            rule.onNodeWithText("Check").performClick()
            until { rule.onAllNodesWithText("Looking for a newer version", substring = true).fetchSemanticsNodes().isNotEmpty() }
            save("46-checking")
            until { rule.onAllNodesWithText("This is the newest version.", substring = true).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Check").assertIsEnabled()
            save("47-checked")
            assertEquals(2, site.hits.count { it.path.endsWith("SHA2-256SUMS") })
        } finally { site.close() }
    }
}
