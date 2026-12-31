package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.StreamDownloader
import com.surge.dm.ui.components.streamCells
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.nio.file.Files

/** Streamed videos downloaded from a real server on this machine, from the list of pieces to the finished MP4. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StreamDownloadTest {
    private lateinit var site: TestSite
    private val dir: File by lazy { Files.createTempDirectory("surge-stream").toFile() }

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true)
        ShadowStatFs.registerStats(dir, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.retries.set(3); Prefs.autoRetry.set(false); Prefs.speedLimitKb.set(0)
        site = TestSite()
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil(10_000) { DownloadEngine.running == 0 }
        site.close()
        dir.deleteRecursively()
    }

    private fun waitUntil(ms: Long, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
        return check()
    }

    private fun start(path: String, pick: StreamPick, name: String = "My film.mp4") =
        DownloadEngine.addStream(RequestSpec(site.base + path, referer = "https://films.example/watch/1", userAgent = "Test/1"), pick, name, dir.path, 4)

    private fun finish(id: Long, status: Status = Status.COMPLETED): DownloadItem {
        waitUntil(30_000) { DownloadStore.get(id)!!.status in setOf(Status.COMPLETED, Status.FAILED) }
        val item = DownloadStore.get(id)!!
        assertEquals(item.error, status, item.status)
        return item
    }

    private fun check(item: DownloadItem, source: String) {
        assertEquals("My film.mp4", item.fileName)
        assertEquals(Category.VIDEO, item.category)
        assertEquals(item.file.length(), item.totalBytes)
        assertEquals("Only the finished file is left", listOf(item.fileName), dir.list()!!.toList())
        assertFalse(StreamDownloader.tempDir(RuntimeEnvironment.getApplication(), item.id).exists())
        if (!Probe.installed) return
        assertEquals("", Probe.complaints(item.file))
        assertEquals(setOf("h264", "aac"), Probe.streams(item.file).map { it["codec_name"] }.toSet())
        assertEquals(Probe.pictures(File(TestSite.STREAMS, source)), Probe.pictures(item.file))
    }

    @Test fun plainHls() {
        val id = start("/ts/a.m3u8", StreamPick(false, site.base + "/ts/a.m3u8", null, "Original"))
        check(finish(id), "ts/a.m3u8")
        assertTrue(site.hits.all { it.headers["referer"] == "https://films.example/watch/1" && it.headers["user-agent"] == "Test/1" })
        val cells = streamCells(DownloadStore.get(id)!!, null)!!
        assertEquals(4, cells.done.size)
    }

    @Test fun encryptedHls() {
        check(finish(start("/aes/a.m3u8", StreamPick(false, site.base + "/aes/a.m3u8", null))), "aes/a.m3u8")
        assertEquals("The key is asked for once or a few times at the start", true, site.hits.count { it.path == "/aes/k.bin" } <= 4)
    }

    @Test fun separateSound() = check(finish(start("/split/master.m3u8", StreamPick(false, site.base + "/split/v1.m3u8", site.base + "/split/v0.m3u8", "180p"))), "split/v1.m3u8")

    @Test fun fragmentedHls() = check(finish(start("/cmaf/a.m3u8", StreamPick(false, site.base + "/cmaf/a.m3u8", null))), "cmaf/a.m3u8")

    @Test fun dashWithNumbers() = check(finish(start("/dash/m.mpd", StreamPick(true, "0", "1", "180p"))), "one/m-stream0.mp4")
    @Test fun dashWithTimeline() = check(finish(start("/dashtl/m.mpd", StreamPick(true, "0", "1", "180p"))), "one/m-stream0.mp4")
    @Test fun dashInOneFile() = check(finish(start("/one/m.mpd", StreamPick(true, "0", "1", "180p"))), "one/m-stream0.mp4")

    @Test fun soundOnly() {
        val item = finish(start("/split/master.m3u8", StreamPick(false, null, site.base + "/split/v0.m3u8"), "Song.mp4"))
        assertEquals("Song.m4a", item.fileName)
    }

    @Test fun hevcIsKeptAsItCame() = assertEquals("My film.ts", finish(start("/hevc/a.m3u8", StreamPick(false, site.base + "/hevc/a.m3u8", null))).fileName)

    /** Pause in the middle, and even forget everything but what is on disk: the pieces that are here aren't fetched again. */
    @Test fun pauseAndGoOn() {
        site.refuse = { ex -> if (Regex("/split/v\\d_[234].ts").matches(ex.requestURI.path)) { Thread.sleep(400); null } else null }
        val id = start("/split/master.m3u8", StreamPick(false, site.base + "/split/v1.m3u8", site.base + "/split/v0.m3u8"))
        assertTrue(waitUntil(10_000) { (DownloadStore.get(id)?.piecesDone ?: 0) >= 3 })
        DownloadEngine.pause(id)
        waitUntil(10_000) { DownloadEngine.running == 0 }
        Thread.sleep(500)
        val had = DownloadStore.get(id)!!.piecesDone
        assertTrue("$had", had in 3..8)
        site.refuse = { null }
        site.hits.clear()
        DownloadEngine.resume(id)
        check(finish(id), "split/v1.m3u8")
        assertEquals(9 - had, site.hits.count { it.path.endsWith(".ts") })
        // "Download again" really starts over.
        site.hits.clear()
        DownloadEngine.restart(id)
        waitUntil(5_000) { DownloadStore.get(id)!!.status != Status.COMPLETED }
        finish(id)
        assertEquals(9, site.hits.count { it.path.endsWith(".ts") })
    }

    /** One piece answers with an error twice and "too many requests" once: the download gets through anyway. */
    @Test fun troubleOnTheWay() {
        val left = java.util.concurrent.atomic.AtomicInteger(3)
        site.refuse = { ex -> if (ex.requestURI.path == "/ts/s2.ts" && left.getAndDecrement() > 0) (if (left.get() == 1) 429 else 500) else null }
        check(finish(start("/ts/a.m3u8", StreamPick(false, site.base + "/ts/a.m3u8", null))), "ts/a.m3u8")
    }

    @Test fun protectedAndLive() {
        site.page("/drm.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST", "application/x-mpegurl")
        assertTrue(finish(start("/drm.m3u8", StreamPick(false, site.base + "/drm.m3u8", null)), Status.FAILED).error!!.contains("protected"))
        site.page("/live.m3u8", "#EXTM3U\n#EXTINF:4,\na.ts\n", "application/x-mpegurl")
        assertTrue(finish(start("/live.m3u8", StreamPick(false, site.base + "/live.m3u8", null)), Status.FAILED).error!!.contains("live"))
        assertTrue(finish(start("/ts/none.m3u8", StreamPick(false, site.base + "/ts/none.m3u8", null)), Status.FAILED).error!!.contains("404"))
    }

    @Test fun survivesTheAppBeingClosed() {
        val pick = StreamPick(false, "https://a.example/v.m3u8", null, "720p", 1_500_000, 63.5)
        val item = DownloadItem(id = 9, kind = Kind.STREAM, url = "https://a.example/m.m3u8", fileName = "a.mp4", dir = dir.path, threads = 4, createdAt = 1, stream = pick, pieces = 12, piecesDone = 5)
        val back = DownloadItem.fromJson(item.toJson())
        assertEquals(pick, back.stream)
        assertNull(back.stream!!.audio)
        assertEquals(5, back.piecesDone)
        assertEquals(5 / 12f, back.progress, 0.001f)
    }
}
