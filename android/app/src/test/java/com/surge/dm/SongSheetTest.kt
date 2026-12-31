package com.surge.dm

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTextInput
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.SoundFormat
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.theme.SurgeTheme
import java.io.File
import java.nio.file.Files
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

/** Songs in the add window: the kind of file and its quality. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class SongSheetTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val dir = Files.createTempDirectory("surge-songs").toFile()
    private lateinit var yt: FakeYtDlp
    private lateinit var site: TestSite

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = false, metered = true) // downloads wait, so nothing is fetched
        Prefs.dynamicColor.set(false); Prefs.autoRetry.set(false); Prefs.downloadDir.set("/storage/emulated/0/Download/Surge")
        Prefs.soundFormat.set("M4A"); listOf(Prefs.m4aRate, Prefs.opusRate, Prefs.mp3Rate).forEach { it.set(SoundFormat.BEST) }
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        site = TestSite()
        yt = FakeYtDlp(dir).apply { install() }
        songSite(site, yt)
        // Real sizes, for the pictures.
        File(dir, "rules.json").writeText("[]"); yt = FakeYtDlp(dir)
        fun f(id: String, ext: String, codec: String, size: Long, kbps: Double) = format(id, "https://r1.googlevideo.com/$id", ext, audio = codec, size = size, tbr = kbps)
        yt.video("lYBUbBu4W08", about("Never Gonna Give You Up", "Rick Astley", 214.0), f("139", "m4a", "mp4a.40.5", 1_306_000, 48.9), f("249", "webm", "opus", 1_297_000, 48.5), f("250", "webm", "opus", 1_719_000, 64.3), f("140", "m4a", "mp4a.40.2", 3_464_000, 129.6), f("251", "webm", "opus", 3_449_000, 129.1))
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = false) }
        NetworkMonitor.setForTests(online = true)
        YtDlp.command = null; YtDlp.forget(); site.close()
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
    private fun settle() = repeat(8) { rule.mainClock.advanceTimeBy(150); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    private fun tap(text: String) { until { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }; rule.onNodeWithText(text).performClick(); settle() }
    private fun open(url: String, waitFor: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { AddDownloadSheet(AddRequest(url = url), {}, preview = true) } }
        until { rule.onAllNodesWithText(waitFor).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000); settle()
        // The covers come after the list.
        repeat(20) { Thread.sleep(30); settle() }
    }
    private fun added(n: Int) = DownloadStore.items.value.also { }.let { until { DownloadStore.items.value.size == n }; DownloadStore.items.value }

    private fun box(text: String) = rule.onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot
    /** All of the options can be seen: from their title to the last line, above the buttons. */
    private fun optionsInSight(lastLine: String) {
        val list = rule.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("Title at ${box("Audio options")} in $list", box("Audio options").let { it.height > 20 && it.top >= list.top })
        val last = rule.onNodeWithText(lastLine, substring = true).fetchSemanticsNode()
        assertEquals("$lastLine is cut off", last.size.height.toFloat(), last.boundsInRoot.height, 1f)
        assertTrue(last.boundsInRoot.bottom <= list.bottom)
    }

    @Test fun oneSong() {
        open("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8?si=1", "1 file found")
        rule.onNodeWithText("Rick Astley - Never Gonna Give You Up.m4a").assertExists()
        rule.onNodeWithText("128").assertIsSelected() // the highest there is
        assertTrue("The options belong under the file", box("Audio options").top > box("Rick Astley - Never Gonna Give You Up.m4a").bottom)
        optionsInSight("The original sound.")
        save("60-song-m4a")
        tap("Opus"); rule.onNodeWithText("130").assertIsSelected(); save("61-song-opus")
        tap("MP3"); rule.onNodeWithText("320").assertIsSelected()
        rule.onNodeWithText("Rick Astley - Never Gonna Give You Up.mp3").assertExists()
        optionsInSight("Plays everywhere. Made from")
        save("62-song-mp3")
        tap("192"); tap("Download")
        val item = added(1).single()
        assertEquals("MP3 · 192 kbps", item.stream!!.label); assertEquals("Rick Astley - Never Gonna Give You Up.mp3", item.fileName); assertEquals("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8", item.url)
        assertEquals("MP3", Prefs.soundFormat.value); assertEquals(192, Prefs.mp3Rate.value)
    }

    @Test fun album() {
        open("https://open.spotify.com/album/6eUW0wxWtzkFdaEFsTJto6", "10 tracks found")
        rule.onNodeWithText("Best").assertIsSelected()
        rule.onNodeWithText("For everything in this list").assertExists()
        assertTrue("One choice, above the songs", box("Audio options").top > box("Select all").top)
        save("63-album")
        tap("MP3"); tap("256")
        tap("Select all")
        save("64-album-mp3")
        tap("Download 10 files")
        assertTrue(added(10).all { it.stream!!.label == "MP3 · 256 kbps" && it.fileName.endsWith(".mp3") && it.url.startsWith("https://open.spotify.com/track/") })
    }

    @Test fun musicLink() {
        open("https://music.youtube.com/watch?v=lYBUbBu4W08", "1 file found")
        save("65-youtube-music")
        tap("Opus"); tap("65"); tap("Download")
        assertEquals("Opus · 65 kbps", added(1).single().stream!!.label)
    }

    /** A normal video: the choice shows up once its sound is ticked. */
    @Test fun soundOfAVideo() {
        yt.video("AAAAAAAAAAA", about("The Harbour at Dawn", "Harbour Films", 754.0), format("137", "https://r1.googlevideo.com/137", "mp4", "avc1.640028", w = 1920, h = 1080, size = 212_000_000), format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 12_200_000, tbr = 129.0))
        YouTube.forget("AAAAAAAAAAA")
        open("https://youtu.be/AAAAAAAAAAA", "2 files found")
        rule.onNodeWithText("Audio options").assertDoesNotExist()
        save("66a-video-only")
        rule.onNodeWithText("Sound only", substring = true).performClick(); settle(); settle()
        assertTrue("Under the sound, not at the top", box("Audio options").top > box("Sound only").bottom)
        optionsInSight("The original sound.")
        // Unticked, they go away; ticked again, they come back.
        rule.onNodeWithText("Sound only", substring = true).performClick(); settle(); settle()
        rule.onNodeWithText("Audio options").assertDoesNotExist()
        rule.onNodeWithText("Sound only", substring = true).performClick(); settle(); settle()
        tap("MP3"); settle(); optionsInSight("Plays everywhere. Made from"); save("66-sound-of-video"); tap("Download 2 files")
        assertEquals(setOf("The Harbour at Dawn.mp4", "The Harbour at Dawn.mp3"), added(2).map { it.fileName }.toSet())
    }

    /** On a small screen the options open out of sight, so the list moves up to show them. */
    @Config(qualifiers = "w360dp-h700dp-xhdpi") @Test fun smallPhone() {
        yt.video("AAAAAAAAAAA", about("The Harbour at Dawn", "Harbour Films", 754.0), format("137", "https://r1.googlevideo.com/137", "mp4", "avc1.640028", w = 1920, h = 1080, size = 212_000_000), format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 12_200_000, tbr = 129.0))
        YouTube.forget("AAAAAAAAAAA")
        open("https://youtu.be/AAAAAAAAAAA", "2 files found")
        repeat(6) {
            val sound = rule.onAllNodesWithText("Sound only", substring = true).fetchSemanticsNodes().firstOrNull()
            if (sound != null && sound.boundsInRoot.height >= sound.size.height - 1) return@repeat
            rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp(startY = centerY, endY = centerY - 90f, durationMillis = 400) }; settle()
        }
        save("68a-small-phone-before")
        rule.onNodeWithText("Sound only", substring = true).performClick(); settle(); settle(); settle()
        save("68-small-phone")
        optionsInSight("The original sound.")
    }

    @Test fun multiple() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { AddDownloadSheet(AddRequest(), {}, preview = true) } }
        settle(); tap("Multiple")
        rule.onNodeWithText("Audio options").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performTextInput("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8\nhttps://music.youtube.com/watch?v=lYBUbBu4W08\nhttps://youtu.be/AAAAAAAAAAA\nhttps://example.com/a.zip"); settle()
        rule.onNodeWithText("For songs from Spotify and YouTube Music").assertExists()
        rule.onNodeWithText("MP3").performScrollTo(); tap("MP3")
        save("67-multiple")
        tap("Download 4 files")
        val all = added(4)
        assertEquals(listOf("MP3 · 320 kbps", "MP3 · 320 kbps"), all.filter { "spotify" in it.url || "music." in it.url }.map { it.stream!!.label })
        assertEquals("1080p", all.single { "AAAAAAAAAAA" in it.url }.stream!!.label)
    }
}
