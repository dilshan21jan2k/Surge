package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.YtDlp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Preview pictures: where they come from, where they are kept, and how they look. */
@RunWith(FreshSurge::class)
class ThumbsTest {
    private val dir: File by lazy { Files.createTempDirectory("surge-thumbs").toFile() }
    private lateinit var site: TestSite
    private lateinit var yt: FakeYtDlp
    private val names = listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album", "tall")
    private fun jpg(n: String) = File(TestSite.STREAMS.parentFile, "pictures/$n.jpg").readBytes()
    private val kept get() = File(App.ctx.filesDir, "thumbs")

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = false)
        Prefs.colors.set("blue"); Prefs.autoRetry.set(false); Prefs.retries.set(1); Prefs.maxConcurrent.set(3); Prefs.speedLimitKb.set(0); Prefs.downloadDir.set(dir.path)
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = false) }
        Thumbs.forget()
        site = TestSite(); names.forEach { site.file("/p/$it.jpg", jpg(it), "image/jpeg") }
        yt = FakeYtDlp(File(dir, "yt").apply { mkdirs() }).apply { install() }
        Sites.hosts += "127.0.0.1"
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil { DownloadEngine.running == 0 }
        Sites.hosts -= "127.0.0.1"
        YtDlp.command = null; YtDlp.forget()
        site.close(); dir.deleteRecursively()
    }

    private fun waitUntil(ms: Long = 15_000, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
        return check()
    }
    private fun of(f: GrabFile) = runBlocking { Thumbs.of(f) }
    private fun of(i: DownloadItem) = runBlocking { Thumbs.of(i) }
    private fun item(id: Long, name: String, picture: String? = null, status: Status = Status.PAUSED, folder: File = dir) =
        DownloadItem(id, url = site.base + "/f/$name", fileName = name, dir = folder.path, threads = 4, createdAt = System.currentTimeMillis() - id * 60_000, status = status, picture = picture?.let { site.base + "/p/$it.jpg" })
    private fun put(i: DownloadItem) = i.also { DownloadStore.add(it) }

    @Test fun ofFoundFiles() {
        val video = GrabFile(site.base + "/v.mp4", "v.mp4", Category.VIDEO, picture = site.base + "/p/harbour.jpg")
        val b = of(video)!!
        assertEquals("Made small", 480, b.width); assertEquals(270, b.height)
        assertEquals(b, Thumbs.ready(video))
        assertEquals("A picture shows itself", 270, of(GrabFile(site.base + "/p/tall.jpg", "tall.jpg", Category.IMAGE, 9_000))!!.width)
        assertNotNull("What the page shows of itself, if there is nothing better", of(GrabFile(site.base + "/none.mp4", "x.mp4", Category.VIDEO, cover = site.base + "/p/tide.jpg")))
        val before = site.hits.size
        assertNull("No picture in a ZIP", of(GrabFile(site.base + "/a.zip", "a.zip", Category.ARCHIVE, 5_000)))
        assertNull("Too big just for a preview", of(GrabFile(site.base + "/p/crane.jpg", "crane.jpg", Category.IMAGE, 40L shl 20)))
        assertEquals(before, site.hits.size)
        // One that isn't there is asked for once.
        val gone = GrabFile(site.base + "/w.mp4", "w.mp4", Category.VIDEO, picture = site.base + "/p/gone.jpg")
        assertNull(of(gone)); assertNull(of(gone)); assertEquals(1, site.hits.count { it.path == "/p/gone.jpg" })
    }

    /** The picture belongs to the download from then on, even if the site's own is gone. */
    @Test fun kept() {
        val i = put(item(501, "a.mp4", "ferry"))
        assertEquals(480, of(i)!!.width)
        assertTrue(waitUntil { File(kept, "501").length() > 0 })
        site.file("/p/ferry.jpg", ByteArray(0), code = 404); Thumbs.forget()
        assertEquals(480, of(i)!!.width)
        DownloadEngine.delete(501, deleteFile = false)
        assertTrue("Removed with it", waitUntil { !File(kept, "501").exists() })
        assertNull(Thumbs.ready(501))
        // What stayed behind goes when Surge starts: "Clear finished" only empties the list.
        put(item(502, "b.mp4")); File(kept, "502").writeBytes(jpg("tide")); File(kept, "503").writeBytes(jpg("tide")); File(kept, "502.new").writeBytes(ByteArray(3))
        Thumbs.init(App.ctx)
        assertTrue(waitUntil { !File(kept, "503").exists() }); assertTrue(File(kept, "502").exists())
        // One chosen in the add window is there at once.
        val f = GrabFile(site.base + "/v.mp4", "v.mp4", Category.VIDEO, picture = site.base + "/p/crane.jpg"); of(f)
        val id = DownloadEngine.addHttp(RequestSpec(f.url), "v.mp4", dir.path, 2, null, startNow = false, picture = f.picture)
        Thumbs.keep(id, f)
        assertNotNull(Thumbs.ready(id)); assertTrue(waitUntil { File(kept, "$id").length() > 0 })
    }

    private fun big(i: DownloadItem) = runBlocking { Thumbs.big(i) }
    /** A picture with something on every spot, w x h, with [bar] black lines above and below. */
    private fun photo(w: Int, h: Int, bar: Int = 0) = com.surge.dm.platform.Pictures.encode(com.surge.dm.platform.Pictures.of(IntArray(2 + w * h) { n ->
        val i = n - 2; if (n == 0) w else if (n == 1) h else if (i / w < bar || i / w >= h - bar) -0x1000000 else -0x1000000 or (90 + i % w * 150 / w shl 16) or (90 + i / w * 150 / h shl 8) or 140
    })!!, 95)!!

    /** The details show the picture as big as the site has it, and keep it that way. */
    @Test fun bigOnes() {
        val best = photo(1600, 900); site.file("/p/best.jpg", best, "image/jpeg")
        val i = put(item(601, "a.mp4", "harbour").copy(poster = site.base + "/p/best.jpg"))
        assertEquals("Small for the list", 480, of(i)!!.width); assertNull(Thumbs.bigReady(601))
        assertEquals("All of it for the details", 1600, big(i)!!.width); assertEquals(1600, Thumbs.bigReady(601)!!.width); assertEquals(480, Thumbs.ready(601)!!.width)
        assertTrue("Kept just as the site sent it", File(kept, "601.big").readBytes().contentEquals(best))
        site.file("/p/best.jpg", ByteArray(0), code = 404); Thumbs.forget(); Thumbs.init(App.ctx); Thread.sleep(200)
        assertEquals("Also when it's gone from the site, and after a restart", 1600, big(i)!!.width)
        DownloadEngine.delete(601, deleteFile = false)
        assertTrue("Removed with the download", waitUntil { !File(kept, "601.big").exists() && !File(kept, "601").exists() }); assertNull(Thumbs.bigReady(601))
        // The best one is missing: the next best has to do, and it isn't made smaller.
        assertEquals(640, big(put(item(602, "b.mp4", "ferry").copy(poster = site.base + "/p/gone.jpg")))!!.width)
        // Added by an older Surge, which didn't know of big ones.
        assertEquals(640, big(put(item(603, "c.mp4", "ferry")))!!.width)
        // Nothing at all: asked once. Without a connection: again the next time.
        val none = put(item(604, "d.mp4").copy(poster = site.base + "/p/gone4.jpg"))
        assertNull(big(none)); assertNull(big(none)); assertEquals(1, site.hits.count { it.path == "/p/gone4.jpg" })
        val off = put(item(605, "e.mp4").copy(poster = "http://127.0.0.1:9/x.jpg"))
        assertNull(big(off)); site.file("/p/e.jpg", best, "image/jpeg")
        // It's fetched as soon as the download is added, since its address may run out.
        val id = DownloadEngine.addHttp(RequestSpec(site.base + "/f/z.mp4"), "z.mp4", dir.path, 2, null, startNow = false, picture = site.base + "/p/tide.jpg", poster = site.base + "/p/e.jpg")
        assertTrue(waitUntil { File(kept, "$id.big").exists() && Thumbs.bigReady(id)?.width == 1600 })
        val back = DownloadItem.fromJson(DownloadStore.get(id)!!.toJson()); assertEquals(site.base + "/p/e.jpg", back.poster)
        // A poster far bigger than any screen is made smaller, a program's icon isn't looked for.
        site.file("/p/wall.png", photo(5000, 2500), "image/png")
        assertEquals(2048, big(put(item(606, "f.mp4").copy(poster = site.base + "/p/wall.png")))!!.width)
        assertNull(big(put(item(607, "setup.exe", "album"))))
    }

    /** "Save picture" puts it beside the download, just as the site sent it. */
    @Test fun saved() {
        val best = photo(1600, 900); site.file("/p/best.jpg", best, "image/jpeg"); site.file("/p/best.png", com.surge.dm.platform.Pictures.of(IntArray(2 + 700 * 500) { if (it == 0) 700 else if (it == 1) 500 else 0x7F000000 or it }).let { com.surge.dm.platform.Pictures.encode(it!!)!! }, "image/png")
        fun export(i: DownloadItem) = runBlocking { Thumbs.export(i) }
        val i = put(item(651, "A walk, part 1.5.mp4", "harbour").copy(poster = site.base + "/p/best.jpg"))
        val f = export(i)!!
        assertEquals(File(dir, "A walk, part 1.5.jpg"), f); assertTrue(f.readBytes().contentEquals(best))
        assertEquals("Not twice", f, export(i)); assertEquals(1, dir.listFiles()!!.count { it.extension == "jpg" })
        f.writeText("something else"); assertEquals("Nothing is written over", "A walk, part 1.5 (1).jpg", export(i)!!.name); assertEquals("something else", f.readText())
        // Of the kind that it is, whatever its address says.
        assertEquals("b.png", export(put(item(652, "b.mp4").copy(poster = site.base + "/p/best.png")))!!.name)
        // Only the small one is there.
        val small = put(item(653, "c.mp4", "ferry").copy(poster = site.base + "/p/gone.jpg")); assertEquals(480, of(small)!!.width)
        assertEquals("c.jpg", export(small)!!.name)
        assertNull(export(put(item(654, "d.mp4").copy(poster = site.base + "/p/gone4.jpg"))))
        assertTrue(Thumbs.canSave(i)); assertFalse(Thumbs.canSave(item(655, "setup.exe"))); assertFalse(Thumbs.canSave(item(656, "photo.jpg")))
    }

    /** YouTube only has the biggest ones for videos in a good quality. */
    @Test fun bigFromYouTube() {
        fun video(id: Long, v: String) = put(item(id, "$v.mp4").copy(kind = Kind.STREAM, url = "https://www.youtube.com/watch?v=$v", picture = "${site.base}/vi/$v/mqdefault.jpg"))
        for (v in listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd")) site.file("/vi/$v/mqdefault.jpg", photo(320, 180), "image/jpeg")
        site.file("/vi/aaaaaaaaaaa/maxresdefault.jpg", photo(1280, 720), "image/jpeg"); site.file("/vi/aaaaaaaaaaa/hq720.jpg", photo(1280, 719), "image/jpeg")
        assertEquals(720, big(video(611, "aaaaaaaaaaa"))!!.height)
        site.file("/vi/bbbbbbbbbbb/hq720.jpg", photo(1280, 719), "image/jpeg")
        assertEquals(719, big(video(612, "bbbbbbbbbbb"))!!.height)
        // Older videos: 640 x 480 with black bars, which go. What is 4:3 itself stays whole.
        site.file("/vi/ccccccccccc/sddefault.jpg", photo(640, 480, bar = 60), "image/jpeg")
        big(video(613, "ccccccccccc"))!!.let { assertEquals(640, it.width); assertEquals(360, it.height) }
        assertTrue(File(kept, "613.big").length() > 0); Thumbs.forget(); assertEquals(360, big(DownloadStore.get(613)!!)!!.height)
        site.file("/vi/ddddddddddd/sddefault.jpg", photo(640, 480), "image/jpeg")
        assertEquals(480, big(video(614, "ddddddddddd"))!!.height)
    }

    /** Songs show their album's cover, as big as it gets: from the site, or out of the file. */
    @Test fun bigCovers() {
        val cover = "${site.base}/yt3/abc=w226-h226-l90-rj"
        site.file("/yt3/abc=w226-h226-l90-rj", photo(226, 226), "image/jpeg"); site.file("/yt3/abc=w1200-h1200-l90-rj", photo(1200, 1200), "image/jpeg")
        val song = put(item(621, "Song.m4a").copy(kind = Kind.STREAM, url = "https://music.youtube.com/watch?v=aaaaaaaaaaa", picture = cover, poster = "${site.base}/yt3/abc=w544-h544-l90-rj"))
        assertEquals(Category.MUSIC, song.category); assertEquals(226, of(song)!!.width); assertEquals(1200, big(song)!!.width)
        // A list only had a preview of the video. The new one replaces it, everywhere.
        site.file("/vi/eeeeeeeeeee/mqdefault.jpg", photo(320, 180), "image/jpeg"); site.file("/vi/eeeeeeeeeee/hq720.jpg", photo(1280, 720), "image/jpeg")
        val listed = put(item(622, "Other.m4a").copy(kind = Kind.STREAM, url = "https://music.youtube.com/watch?v=eeeeeeeeeee", picture = "${site.base}/vi/eeeeeeeeeee/mqdefault.jpg"))
        assertEquals(320, of(listed)!!.width); assertEquals(1280, big(listed)!!.width)
        val now = listed.copy(picture = cover, poster = null); DownloadStore.update(622) { now }; Thumbs.renew(now)
        assertTrue(waitUntil { Thumbs.ready(622)?.width == 226 && Thumbs.bigReady(622)?.width == 1200 }); assertTrue((Thumbs.changes.value[622] ?: 0) > 0)
        // A song from any website: its page showed something else, but the file has its own cover.
        val tagged = File(dir, "tagged.mp3"); if (!Probe.installed) return
        File(dir, "c.jpg").writeBytes(photo(900, 900))
        assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-y", "-i", File(TestSite.STREAMS, "songs/high.m4a").path, "-i", File(dir, "c.jpg").path, "-map", "0:a", "-map", "1", "-c:v", "copy", "-disposition:v", "attached_pic", tagged.path).inheritIO().start().waitFor())
        site.file("/tagged.mp3", tagged.readBytes(), "audio/mpeg")
        val id = DownloadEngine.addHttp(RequestSpec(site.base + "/tagged.mp3"), "tagged.mp3", dir.path + "/out", 2, "audio/mpeg", picture = site.base + "/p/harbour.jpg")
        assertTrue(waitUntil { DownloadStore.get(id)!!.status == Status.COMPLETED }); assertTrue(waitUntil { Thumbs.ready(id)?.let { it.width == it.height } == true })
        assertTrue(waitUntil { big(DownloadStore.get(id)!!)?.width == 900 })
    }

    /** Files on the phone that have a picture of themselves inside. */
    @Test fun insideFiles() {
        fun zip(name: String, vararg files: Pair<String, ByteArray>) = File(dir, name).also { f -> ZipOutputStream(f.outputStream()).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }
        File(dir, "photo.jpg").writeBytes(jpg("harbour"))
        assertEquals(480, Thumbs.of(File(dir, "photo.jpg"), Category.IMAGE)!!.width)
        assertEquals("The first page", 270, Thumbs.of(zip("c.cbz", "p/002.jpg" to jpg("harbour"), "p/001.jpg" to jpg("tall")), Category.ARCHIVE)!!.width)
        assertEquals("The cover", 270, Thumbs.of(zip("b.epub", "OEBPS/big.jpg" to jpg("album"), "OEBPS/Cover.jpg" to jpg("tall")), Category.DOCUMENT)!!.width)
        assertEquals("The icon", 400, Thumbs.of(zip("a.xapk", "base.apk" to ByteArray(9), "icon.png" to jpg("album")), Category.APP)!!.width)
        assertNull(Thumbs.of(zip("a.zip", "x.jpg" to jpg("tall")), Category.ARCHIVE))
        assertNull(Thumbs.of(File(dir, "missing.jpg"), Category.IMAGE))
        assertNotNull("One file from a torrent", Thumbs.of(File(dir, "photo.jpg"), Category.TORRENT))
        val folder = File(dir, "set/scans").apply { mkdirs() }; File(folder, "01.jpg").writeBytes(jpg("harbour")); File(folder.parentFile, "folder.jpg").writeBytes(jpg("album"))
        assertEquals("The album's own cover", 400, Thumbs.of(folder.parentFile!!, Category.OTHER)!!.width)
        val black = com.surge.dm.platform.Pictures.of(IntArray(2 + 64 * 36) { if (it == 0) 64 else if (it == 1) 36 else -0x1000000 })!!
        assertTrue(Thumbs.dull(black)); assertFalse(Thumbs.dull(of(GrabFile(site.base + "/p/ferry.jpg", "f.jpg", Category.IMAGE, 9_000))!!))
    }

    /** From the link to the finished file. A broken download shows nothing, and a complete picture itself. */
    @Test fun whileDownloading() {
        val id = DownloadEngine.addHttp(RequestSpec(site.base + "/p/album.jpg"), "album.jpg", dir.path + "/out", 2, "image/jpeg")
        assertTrue(waitUntil { DownloadStore.get(id)!!.status == Status.COMPLETED })
        assertTrue(waitUntil { Thumbs.ready(id) != null }); assertEquals(400, Thumbs.ready(id)!!.width)
        assertTrue(waitUntil { Thumbs.changes.value[id] == 1 })
    }

    /** A frame of a video and the cover of a song, from the disk and from a server. */
    @Test fun insideVideos() {
        val video = File(TestSite.STREAMS, "one/m-stream0.mp4").takeIf { it.isFile } ?: TestSite.STREAMS.walk().first { it.extension == "mp4" }
        val b = Thumbs.of(video, Category.VIDEO)
        assertNotNull(b); assertFalse(Thumbs.dull(b!!))
        val r = of(GrabFile(site.base + "/" + video.relativeTo(TestSite.STREAMS).path, "v.mp4", Category.VIDEO, video.length()))
        assertNotNull("without downloading the whole file", r)
        assertNull(Thumbs.of(File(dir, "broken.mp4").apply { writeBytes(ByteArray(50_000) { it.toByte() }) }, Category.VIDEO))
    }
}
