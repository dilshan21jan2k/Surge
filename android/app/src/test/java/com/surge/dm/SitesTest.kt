package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.grab.PageBrowser
import com.surge.dm.engine.grab.Seen
import com.surge.dm.engine.grab.PageScanner
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.nio.file.Files

/** One file as yt-dlp describes it; what a site doesn't say is left out. */
fun siteFormat(id: String, url: String, ext: String = "mp4", protocol: String = "https", vararg more: Pair<String, Any?>) =
    JSONObject().put("format_id", id).put("url", url).put("protocol", protocol).put("ext", ext).put("http_headers", JSONObject().put("User-Agent", "Player/9").put("Accept", "*/*").put("Referer", "https://site.example/"))
        .apply { more.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

/** Videos of all the other sites: what yt-dlp says about them, and downloading what it found. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SitesTest {
    private lateinit var site: TestSite
    private lateinit var yt: FakeYtDlp
    private val dir: File by lazy { Files.createTempDirectory("surge-sites").toFile() }

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = true)
        ShadowStatFs.registerStats(dir, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.retries.set(1); Prefs.autoRetry.set(false); Prefs.speedLimitKb.set(0); Prefs.maxConcurrent.set(3)
        site = TestSite()
        yt = FakeYtDlp(File(dir, "yt").apply { mkdirs() }).apply { install() }
        YtDlp.releases = site.base + "/release"
        Sites.hosts += "127.0.0.1"
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil(10_000) { DownloadEngine.running == 0 }
        site.close()
        Sites.hosts -= "127.0.0.1"
        YtDlp.command = null; YtDlp.forget()
        dir.deleteRecursively()
    }

    private fun waitUntil(ms: Long, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
        return check()
    }
    private fun finish(id: Long, status: Status = Status.COMPLETED): DownloadItem {
        waitUntil(40_000) { DownloadStore.get(id)!!.status in setOf(Status.COMPLETED, Status.FAILED) }
        val item = DownloadStore.get(id)!!
        assertEquals(item.error, status, item.status)
        return item
    }
    private fun about(title: String, vararg more: Pair<String, Any?>) = JSONObject().put("_type", "video").put("id", "1").put("title", title).put("uploader", "Harbour Films").put("duration", 8.0)
        .put("thumbnail", site.base + "/shot.jpg").apply { more.forEach { (k, v) -> put(k, v) } }
    private fun answer(a: JSONObject, vararg f: JSONObject) = listOf(a.toString(), JSONArray(f.toList()).toString())
    private fun video(a: JSONObject, vararg f: JSONObject) = Sites.read(answer(a, *f), "https://site.example/1").videos.single()
    private fun grab(url: String, cookies: String? = null): Grab = runBlocking { Grabber(RequestSpec(url, cookies = cookies), null).run().toList().filterIsInstance<GrabResult.Page>().last().grab }
    private fun add(pick: StreamPick, path: String, name: String = "") = DownloadEngine.addStream(RequestSpec(site.base + path), pick, name, dir.path + "/out", 4)
    private fun sample(p: String) = File(TestSite.STREAMS, p).readBytes()

    @Test fun known() {
        for (u in listOf("https://www.tiktok.com/@a/video/1", "https://vm.tiktok.com/ZM1/", "https://www.instagram.com/reel/x/", "https://m.facebook.com/watch?v=1", "https://fb.watch/x/", "https://x.com/a/status/1", "https://old.reddit.com/r/a/comments/1/b/",
            "https://vimeo.com/1", "https://dai.ly/x1", "https://clips.twitch.tv/a", "https://soundcloud.com/a/b", "https://someone.bandcamp.com/track/a", "https://www.bbc.co.uk/iplayer/episode/1", "https://archive.org/details/x", "https://pin.it/1"))
            assertTrue(u, Sites.knows(u))
        for (u in listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://example.org/", "https://github.com/a/b", "https://www.google.com/search?q=x", "https://notvimeo.com/1")) assertFalse(u, Sites.knows(u))
        assertEquals(listOf("TikTok", "Vimeo", "nrk.no"), listOf("https://vm.tiktok.com/x", "https://player.vimeo.com/video/1", "https://www.nrk.no/x").map(Sites::name))
        assertTrue(Sites.isPlayer("https://player.vimeo.com/video/76979871?h=1")); assertTrue(Sites.isPlayer("https://geo.dailymotion.com/player.html?video=x1"))
        assertFalse(Sites.isPlayer("https://www.facebook.com/plugins/like.php?href=x")); assertFalse(Sites.isPlayer("https://platform.twitter.com/widgets.html"))
    }

    /** What yt-dlp 2026.12.12 really printed for a post with ready-made files, HLS with separate sound, and DASH in pieces. */
    @Test fun realAnswer() {
        val v = video(
            about("One\n two"),
            siteFormat("hls-audio", "https://v.example/s.m3u8", "mp4", "m3u8_native", "vcodec" to "none", "acodec" to "mp4a.40.2", "resolution" to "audio only", "tbr" to 128),
            siteFormat("http-832", "https://v.example/a.mp4", "mp4", "https", "width" to 640, "height" to 360, "resolution" to "640x360", "tbr" to 832, "dynamic_range" to "SDR"),
            siteFormat("hls-1", "https://v.example/a.m3u8", "mp4", "m3u8_native", "vcodec" to "avc1.64001F", "acodec" to "none", "width" to 1280, "height" to 720, "tbr" to 2000),
            siteFormat("dash-v", "https://v.example/m.mpd", "mp4", "http_dash_segments", "vcodec" to "avc1", "acodec" to "none", "width" to 1920, "height" to 1080, "fragment_base_url" to "https://v.example/d/",
                "fragments" to JSONArray("[{\"path\":\"init.mp4\"},{\"path\":\"1.m4s\",\"duration\":4.0}]")),
        )
        assertEquals("One two", v.title)
        assertEquals(listOf("1080p", "720p", "360p"), v.picks().map { it.label })
        assertEquals(listOf("dash-v", "hls-audio"), v.choose(v.picks()[0]).map { it.second.id })
        assertEquals(listOf("https://v.example/d/init.mp4", "https://v.example/d/1.m4s"), v.choose(v.picks()[0])[0].second.pieces.map { it.url })
        assertEquals("One file with everything", listOf("http-832"), v.choose(v.picks()[2]).map { it.second.id })
        assertEquals("The wish of a list", listOf("dash-v", "hls-audio"), v.choose(YouTube.usual()).map { it.second.id })
        assertEquals("a", v.choose(v.soundPick()!!).single().first)
    }

    /** What yt-dlp 2026.12.12 printed for an ordinary page with one video, and for a PDF. */
    @Test fun ordinaryPage() {
        val f = Sites.read(listOf(
            """{"id": "index-1", "title": "Ferry page (1)", "webpage_url": "http://127.0.0.1:8099/index.html", "url": "http://127.0.0.1:8099/ferry.mp4", "thumbnail": "/album.jpg", "thumbnails": [{"url": "/album.jpg", "id": "0"}]}""",
            """[{"format_id": "0", "url": "http://127.0.0.1:8099/ferry.mp4", "protocol": "http", "ext": "mp4", "dynamic_range": "SDR", "http_headers": {"User-Agent": "Mozilla/5.0", "Referer": "http://127.0.0.1:8099/index.html"}}]""",
        ), "http://127.0.0.1:8099/index.html").videos.single()
        assertEquals("Ferry page", f.title); assertEquals("http://127.0.0.1:8099/album.jpg", f.picture); assertEquals(0, f.part)
        assertEquals(listOf("Original"), f.picks().map { it.label })
        val pdf = Sites.read(listOf("""{"id": "doc", "title": "doc", "webpage_url": "http://127.0.0.1:8099/doc.pdf", "url": "http://127.0.0.1:8099/doc.pdf"}""", "[]"), "http://127.0.0.1:8099/doc.pdf")
        assertTrue(pdf.videos.isEmpty() && pdf.entries.isEmpty())
    }

    /** Sites that say little about their files. */
    @Test fun sparseAnswers() {
        val fb = video(about("Clip"), siteFormat("sd", "https://v/sd.mp4"), siteFormat("hd", "https://v/hd.mp4"))
        assertEquals(listOf("HD", "SD"), fb.picks().map { it.label })
        assertEquals("sd", fb.choose(fb.picks()[1]).single().second.id)
        assertEquals("hd", fb.choose(YouTube.usual()).single().second.id)
        assertEquals("Original", video(about("Clip"), siteFormat("0", "https://v/a.mp4")).picks().single().label)
        assertEquals("Only the height", listOf("720p"), video(about("Clip"), siteFormat("0", "https://v/a.mp4", "mp4", "https", "height" to 720)).picks().map { it.label })
        assertEquals("Only the name", listOf("720p", "480p"), video(about("Clip"), siteFormat("http-480p", "https://v/a.mp4"), siteFormat("http-720p", "https://v/b.mp4")).picks().map { it.label })
        // TikTok: newer coding in big, the common one smaller, and one with a stamp on it.
        val tt = video(about("Dance"), siteFormat("download_addr", "https://v/w.mp4", "mp4", "https", "vcodec" to "h264", "acodec" to "aac", "width" to 1080, "height" to 1920, "format_note" to "Download video, watermarked"),
            siteFormat("bytevc1_1080p", "https://v/x.mp4", "mp4", "https", "vcodec" to "h265", "acodec" to "aac", "width" to 1080, "height" to 1920), siteFormat("h264_540p", "https://v/y.mp4", "mp4", "https", "vcodec" to "h264", "acodec" to "aac", "width" to 576, "height" to 1024))
        assertEquals(listOf("bytevc1_1080p", "h264_540p"), tt.pictures.map { it.id })
        assertEquals("Sound out of the smallest", "h264_540p", tt.choose(tt.soundPick()!!).single().second.id)
        val song = video(about("Song"), siteFormat("hls_opus", "https://v/o.m3u8", "opus", "m3u8_native", "vcodec" to "none", "acodec" to "opus"), siteFormat("http_mp3", "https://v/s.mp3", "mp3", "http", "vcodec" to "none", "acodec" to "mp3"), siteFormat("wave", "https://v/s.wav", "wav", "https", "vcodec" to "none"))
        assertTrue(song.picks().isEmpty()); assertEquals("http_mp3", song.sound!!.id); assertEquals("MP3", song.soundPick()!!.label); assertEquals("mp3", song.soundExt)
        assertEquals("A list's wish for 1080p of a song", "http_mp3", song.choose(YouTube.usual()).single().second.id)
        val silent = video(about("Gif"), siteFormat("0", "https://v/a.mp4", "mp4", "https", "vcodec" to "h264", "acodec" to "none", "width" to 640, "height" to 360))
        assertEquals("v", silent.choose(silent.picks()[0]).single().first); assertNull(silent.soundPick())
        assertTrue(Sites.read(answer(about("Locked"), siteFormat("0", "https://v/a.mp4").put("has_drm", true)), "https://x/").videos.isEmpty())
    }

    @Test fun cookieLines() {
        assertEquals("tt=abc%3D; b=2", Sites.cookies("tt=abc%3D; Domain=.tiktok.com; Path=/; Secure; Expires=1766000000; b=2; Domain=.tiktok.com; Path=/"))
        assertEquals("q=a;b", Sites.cookies("q=\"a\\073b\"; Domain=.x.com; Path=/"))
        assertNull(Sites.cookies("Secure"))
        val f = video(about("x"), siteFormat("0", "https://cdn.site.example/a.mp4").put("cookies", "k=1; Domain=.site.example")).pictures[0]
        assertEquals("k=1", f.headersFor("https://other.site.example/b")["Cookie"]); assertNull(f.headersFor("https://elsewhere.example/b")["Cookie"])
    }

    /** A finished file stays exactly as it is, and the site's own headers and cookies go with the request. */
    @Test fun readyMade() {
        yt.on("/post/1", out = answer(about("Harbour: the *clip*"), siteFormat("hd", site.base + "/yt/mix.mp4", "mp4", "https", "width" to 640, "height" to 360).put("cookies", "tt=5; Domain=127.0.0.1; Path=/")))
        val item = finish(add(YouTube.usual(), "/post/1"))
        assertTrue(item.fileName, item.fileName.startsWith("Harbour") && item.fileName.endsWith(".mp4"))
        assertArrayEquals(sample("yt/mix.mp4"), item.file.readBytes())
        assertEquals("360p", item.stream!!.label); assertEquals(site.base + "/shot.jpg", item.picture); assertEquals(Category.VIDEO, item.category)
        val hit = site.hits.first { it.path == "/yt/mix.mp4" }
        assertEquals(listOf("Player/9", "tt=5", "https://site.example/"), listOf("user-agent", "cookie", "referer").map { hit.headers[it] })
    }

    /** Picture and sound in two HLS lists. */
    @Test fun hlsInTwo() {
        yt.on("/post/2", out = answer(about("Two lists"), siteFormat("a", site.base + "/split/v1.m3u8", "mp4", "m3u8_native", "vcodec" to "none", "acodec" to "mp4a.40.2"),
            siteFormat("v", site.base + "/split/v0.m3u8", "mp4", "m3u8_native", "vcodec" to "avc1.64001F", "acodec" to "none", "width" to 1280, "height" to 720)))
        val item = finish(add(YouTube.usual(), "/post/2"))
        assertEquals("Two lists.mp4", item.fileName); assertEquals(9, item.pieces)
        assertTrue(site.hits.filter { "/split/" in it.path }.all { it.headers["user-agent"] == "Player/9" })
        if (Probe.installed) { assertEquals(listOf("h264", "aac"), Probe.streams(item.file).map { it["codec_name"] }); assertEquals("", Probe.complaints(item.file)) }
    }

    /** DASH, with every piece listed by yt-dlp. */
    @Test fun dashPieces() {
        fun pieces(n: Int, count: Int) = JSONArray().put(JSONObject().put("path", "init-stream$n.m4s")).also { a -> for (i in 1..count) a.put(JSONObject().put("path", "chunk-stream$n-0000$i.m4s").put("duration", 2.0)) }
        yt.on("/post/3", out = answer(about("Pieces"),
            siteFormat("a", site.base + "/dash/m.mpd", "m4a", "http_dash_segments", "vcodec" to "none", "acodec" to "mp4a.40.2", "fragment_base_url" to site.base + "/dash/", "fragments" to pieces(1, 5)),
            siteFormat("v", site.base + "/dash/m.mpd", "mp4", "http_dash_segments", "vcodec" to "avc1", "acodec" to "none", "width" to 1920, "height" to 1080, "fragment_base_url" to site.base + "/dash/", "fragments" to pieces(0, 4))))
        val item = finish(add(YouTube.usual(), "/post/3"))
        assertEquals(11, item.pieces)
        if (Probe.installed) { assertEquals(listOf("h264", "aac"), Probe.streams(item.file).map { it["codec_name"] }); assertEquals("", Probe.complaints(item.file)) }
    }

    /** A site without separate sound: it's taken out of the video. */
    @Test fun soundOutOfVideo() {
        yt.on("/post/4", out = answer(about("Dance"), siteFormat("0", site.base + "/yt/mix.mp4", "mp4", "https", "width" to 640, "height" to 360)))
        yt.on("/post/5", out = answer(about("Stream"), siteFormat("0", site.base + "/ts/a.m3u8", "mp4", "m3u8_native", "width" to 640, "height" to 360)))
        for ((path, name) in listOf("/post/4" to "Dance.m4a", "/post/5" to "Stream.m4a")) {
            val item = finish(add(YouTube.wishes(0.0).last(), path))
            assertEquals(name, item.fileName); assertEquals(Category.MUSIC, item.category)
            if (Probe.installed) { assertEquals(listOf("aac"), Probe.streams(item.file).map { it["codec_name"] }); assertEquals("", Probe.complaints(item.file)) }
        }
    }

    /** Picture and sound as two ordinary files, not made for streaming. */
    @Test fun twoPlainFiles() {
        if (!Probe.installed) return
        fun make(n: String, vararg how: String) = File(dir, n).also { ProcessBuilder("ffmpeg", "-v", "error", "-y", "-i", File(TestSite.STREAMS, "yt/mix.mp4").path, *how, "-c", "copy", it.path).inheritIO().start().waitFor() }
        val v = make("v.mp4", "-an"); val a = make("a.m4a", "-vn")
        site.file("/v.mp4", v.readBytes(), "video/mp4"); site.file("/a.m4a", a.readBytes(), "audio/mp4")
        yt.on("/post/10", out = answer(about("Two files"), siteFormat("a", site.base + "/a.m4a", "m4a", "https", "vcodec" to "none", "acodec" to "mp4a.40.2"), siteFormat("v", site.base + "/v.mp4", "mp4", "https", "vcodec" to "avc1", "acodec" to "none", "width" to 640, "height" to 360)))
        val item = finish(add(YouTube.usual(), "/post/10"))
        val whole = File(TestSite.STREAMS, "yt/mix.mp4")
        assertEquals("Two files.mp4", item.fileName); assertEquals("", Probe.complaints(item.file))
        assertEquals("Not one picture changed", Probe.pictures(whole), Probe.pictures(item.file))
        assertEquals(Probe.streams(whole).map { it["codec_name"] to it["nb_read_frames"] }, Probe.streams(item.file).map { it["codec_name"] to it["nb_read_frames"] })
    }

    /** Songs and WebM videos are saved in the form the site has them. */
    @Test fun otherKinds() {
        val mp3 = "ID3".toByteArray() + ByteArray(7) + ByteArray(5000) { if (it % 400 == 0) 0xff.toByte() else if (it % 400 == 1) 0xfb.toByte() else 1 }
        site.file("/s.mp3", mp3, "audio/mpeg"); site.file("/s.ogg", "OggS".toByteArray() + ByteArray(3000) { 7 }, "audio/ogg")
        yt.on("/song/1", out = answer(about("Song"), siteFormat("m", site.base + "/s.mp3", "mp3", "https", "vcodec" to "none")))
        yt.on("/song/2", out = answer(about("Tune"), siteFormat("o", site.base + "/s.ogg", "ogg", "https", "vcodec" to "none", "acodec" to "vorbis")))
        yt.on("/post/6", out = answer(about("Web"), siteFormat("w", site.base + "/yt/v.webm", "webm", "https", "width" to 320, "height" to 180, "vcodec" to "vp9", "acodec" to "opus")))
        assertArrayEquals(mp3, finish(add(YouTube.usual(), "/song/1")).also { assertEquals("Song.mp3", it.fileName); assertEquals(Category.MUSIC, it.category) }.file.readBytes())
        assertEquals("Tune.ogg", finish(add(YouTube.usual(), "/song/2")).fileName)
        assertArrayEquals(sample("yt/v.webm"), finish(add(YouTube.usual(), "/post/6")).also { assertEquals("Web.webm", it.fileName) }.file.readBytes())
    }

    /** A post with several videos: each is its own file, and the right one is fetched. */
    @Test fun several() {
        fun one(n: Int, path: String) = answer(about("Post", "playlist_index" to n, "playlist_count" to 2, "webpage_url" to site.base + "/post/7"), siteFormat("0", site.base + path, "mp4", "https", "width" to 640, "height" to 360))
        yt.on("/post/7", "--playlist-items 2", out = one(2, "/one/m-stream0.mp4"))
        yt.on("/post/7", out = one(1, "/yt/mix.mp4") + one(2, "/one/m-stream0.mp4"))
        val g = grab(site.base + "/post/7")
        assertEquals(listOf("Post.mp4", "Post (2).mp4"), g.files.filter { it.category == Category.VIDEO }.map { it.name })
        assertEquals(4, g.files.map { it.key }.toSet().size)
        val second = g.files.first { it.name == "Post (2).mp4" }
        Sites.forget(second.url, 2)
        val item = finish(DownloadEngine.addStream(RequestSpec(second.url), second.qualities[0], second.name, dir.path + "/out", 4))
        assertEquals("Post (2).mp4", item.fileName); assertTrue(site.hits.any { it.path == "/one/m-stream0.mp4" }); assertFalse(site.hits.any { it.path == "/yt/mix.mp4" })
        assertEquals(2, DownloadItem.fromJson(item.toJson()).stream!!.part); assertEquals(item.picture, DownloadItem.fromJson(item.toJson()).picture)
        assertTrue(finish(add(YouTube.usual(), "/post/7"), Status.FAILED).error!!.contains("several videos"))
    }

    @Test fun lists() {
        fun e(n: Int, title: String?, url: String) = listOf(JSONObject().put("_type", "url").put("url", url).put("title", title ?: JSONObject.NULL).put("duration", 61).put("playlist_title", "The set").put("playlist_index", n)
            .put("thumbnails", JSONArray("[{\"url\":\"${site.base}/small.jpg\",\"width\":100},{\"url\":\"${site.base}/mid.jpg\",\"width\":640},{\"url\":\"${site.base}/huge.jpg\",\"width\":4000}]")).toString(), "NA")
        yt.on("/sets/a", "--flat-playlist", out = e(1, "First", site.base + "/v/1") + e(2, null, site.base + "/v/my-second_one") + e(3, null, site.base + "/v/77") + e(1, "First", site.base + "/v/1"))
        val g = grab(site.base + "/sets/a", cookies = "s=1")
        assertEquals("The set", g.title); assertFalse(g.busy)
        assertEquals(listOf("First.mp4", "My second one.mp4", "Item 3.mp4"), g.files.map { it.name })
        assertTrue(g.files.all { it.ofList && it.picture == site.base + "/mid.jpg" && it.cookies == "s=1" })
        assertTrue(yt.calls[0], "--cookies " in yt.calls[0] && "--ies default,-generic" in yt.calls[0] && "s=1" !in yt.calls[0])
        assertTrue("The cookie file is gone", org.robolectric.RuntimeEnvironment.getApplication().cacheDir.listFiles()!!.none { it.name.startsWith("jar") })
    }

    @Test fun inTheWindow() {
        yt.on("/post/8", out = answer(about("Clip"), siteFormat("sd", site.base + "/a.mp4", "mp4", "https", "height" to 480), siteFormat("hd", site.base + "/b.mp4", "mp4", "https", "height" to 1080)))
        val g = grab(site.base + "/post/8")
        assertEquals("Clip · Harbour Films", g.title)
        assertEquals(listOf("Clip.mp4", "Clip.m4a"), g.files.map { it.name }); assertEquals(listOf("1080p", "480p"), g.files[0].qualities.map { it.label })
        assertEquals(site.base + "/shot.jpg", g.files[0].picture)
    }

    /** yt-dlp doesn't get through or doesn't know the page: it's searched like any other, and the reason is told only if that brings nothing. */
    @Test fun otherwiseTheScan() {
        site.page("/login/1", "<title>Clip page</title><video src='/one/m-stream0.mp4' poster='/p.jpg'></video>")
        site.page("/login/2", "<title>Please log in</title><p>nothing</p>")
        site.page("/login/3", "<title>Photo</title><img src='/pic.jpg'>"); site.file("/pic.jpg", ByteArray(20_000) { 5 }, "image/jpeg")
        site.page("/other/1", "<title>Files</title><a href='/setup.zip'>Setup</a>"); site.file("/setup.zip", ByteArray(5000) { 3 }, "application/zip")
        yt.on("/login/", err = "ERROR: [Instagram] x: Requested content is not available, rate-limit reached or login required. Use --cookies, --cookies-from-browser")
        yt.on("/other/", err = "ERROR: No suitable extractor found for URL http://127.0.0.1/other/1")
        yt.on("/gone/1", err = "ERROR: [vimeo] 1: This video is private")
        // "Rate limit" may pass by itself, "log in" doesn't; both leave the page itself worth a look.
        val one = grab(site.base + "/login/1")
        assertEquals(1, one.files.count { !it.page }); assertEquals(site.base + "/one/m-stream0.mp4", one.files[0].url); assertEquals(site.base + "/p.jpg", one.files[0].picture); assertTrue(one.notes.isEmpty())
        try { grab(site.base + "/login/2"); fail() } catch (e: Exception) { assertTrue(e.message, "Instagram" in e.message!! || "127.0.0.1" in e.message!!) }
        assertEquals(1, grab(site.base + "/login/3").notes.size)
        assertEquals(listOf("setup.zip"), grab(site.base + "/other/1").files.filter { !it.page }.map { it.name })
        try { grab(site.base + "/gone/1"); fail() } catch (e: FatalDownloadException) { assertEquals("This video is private.", e.message) }
        assertFalse("Private stays private", site.hits.any { it.path == "/gone/1" })
    }

    /** What Facebook puts in front of a name says nothing about the video. */
    @Test fun countsInNames() {
        for ((said, name) in mapOf(
            "3.7K views · 248K reactions | we all need a little bit. | Cody" to "we all need a little bit. | Cody", "119 reactions · 1.4K shares | Asif on Reels" to "Asif on Reels", "1 view | Boats" to "Boats",
            "7 likes" to "7 likes", "100 views of Paris | Travel" to "100 views of Paris | Travel", "24 | Season 1" to "24 | Season 1", "1,234,567 views · Boats" to "Boats",
        )) assertEquals(name, video(about(said), siteFormat("hd", "https://x.example/a.mp4", "mp4", "https", "height" to 720)).title.substringBefore(" · Harbour Films"))
    }

    /** Facebook's share links: the real address is asked for the way a browser does it, and yt-dlp gets that one. */
    @Test fun sharedLinks() {
        val usual = Sites.shared
        for (yes in listOf("https://www.facebook.com/share/r/1AAzYRTFf1/", "https://web.facebook.com/share/v/1QnFw7XE6X/", "https://facebook.com/share/1abc", "https://www.facebook.com/share/p/1x/?mibextid=a", "https://www.instagram.com/share/reel/B1", "https://www.reddit.com/r/boats/s/aBc"))
            assertTrue(yes, usual.containsMatchIn(yes))
        for (no in listOf("https://www.facebook.com/reel/123", "https://www.facebook.com/boats/videos/share/123/", "https://www.facebook.com/sharer/sharer.php?u=x", "https://example.com/share/r/1", "https://notfacebook.com/share/r/1", "https://www.reddit.com/r/boats/comments/1/s/"))
            assertFalse(no, usual.containsMatchIn(no))
        Sites.shared = Regex("^http://127\\.0\\.0\\.1:\\d+/share/")
        try {
            // Whoever calls itself a browser and doesn't talk like one is turned away.
            site.refuse = { if (it.requestURI.path.let { p -> p.startsWith("/share/") || p.startsWith("/reel/") } && it.requestHeaders.getFirst("Sec-Fetch-Mode") != "navigate") 400 else null }
            fun lead(from: String, to: String) = site.page(from, "", code = 302, headers = mapOf("Location" to to))
            lead("/share/v/1/", "/reel/77/?rdid=x&share_url=" + java.net.URLEncoder.encode(site.base + "/share/v/1/", "UTF-8")); site.page("/reel/77/", "<title>Reel</title>")
            lead("/share/v/2/", "/login/?next=" + java.net.URLEncoder.encode(site.base + "/reel/78/?a=1&b=2", "UTF-8")); site.page("/login/", "<title>Log in</title>")
            site.page("/share/v/3/", "<title>Boats</title><link rel='canonical' href='/reel/79/'>")
            site.page("/share/v/4/", "<title>Boats</title><link rel='canonical' href='/'><meta property='og:url' content='${site.base}/share/v/4/'>")
            lead("/share/v/5/", "/login/?next=" + java.net.URLEncoder.encode(site.base + "/share/v/5/", "UTF-8"))
            fun real(n: Int) = runBlocking { Sites.unshorten("${site.base}/share/v/$n/") }.removePrefix(site.base)
            assertTrue(real(1).startsWith("/reel/77/?rdid=x")); assertEquals("/reel/78/?a=1&b=2", real(2)); assertEquals("/reel/79/", real(3))
            for (n in listOf(4, 5, 6)) assertEquals("Nothing known: the link stays as it is", "/share/v/$n/", real(n))
            yt.on("/reel/77/", out = answer(about("Harbour"), siteFormat("sd", site.base + "/a.mp4", "mp4", "https", "height" to 360), siteFormat("hd", site.base + "/b.mp4", "mp4", "https", "height" to 720)))
            val g = grab(site.base + "/share/v/1/")
            assertEquals(listOf("Harbour.mp4", "Harbour.m4a"), g.files.map { it.name }); assertEquals(listOf("720p", "360p"), g.files[0].qualities.map { it.label })
            // The link doesn't say where it leads: then yt-dlp may follow it by itself, and only then.
            yt.on("/share/v/5/", out = answer(about("Harbour"), siteFormat("sd", site.base + "/a.mp4", "mp4", "https", "height" to 360)))
            assertEquals("Harbour.mp4", grab(site.base + "/share/v/5/").files[0].name)
            assertTrue(yt.calls.filter { "/share/" in it }.all { "-generic" !in it }); assertTrue(yt.calls.filter { "/reel/" in it }.all { "-generic" in it })
            // yt-dlp can't read it: the page itself is looked at, and gets a browser's request too.
            yt.on("/share/v/6/", err = "ERROR: No suitable extractor found for URL x")
            site.page("/share/v/6/", "<title>Tide</title><video src='/one/m-stream0.mp4'></video>")
            assertEquals(site.base + "/one/m-stream0.mp4", grab(site.base + "/share/v/6/").files.first { !it.page }.url)
            // One that an older Surge took for a file and that failed: "Retry" gets the video.
            lead("/share/v/7/", "/reel/80/"); site.page("/reel/80/", "<title>Reel</title>")
            yt.on("/reel/80/", out = answer(about("Harbour"), siteFormat("hd", site.base + "/yt/mix.mp4", "mp4", "https", "height" to 720)))
            val old = finish(DownloadEngine.addHttp(RequestSpec(site.base + "/share/v/7/"), "", dir.path + "/old", 4))
            assertEquals("Harbour.mp4", old.fileName); assertEquals(Kind.STREAM, old.kind); assertArrayEquals(sample("yt/mix.mp4"), old.file.readBytes())
        } finally { Sites.shared = usual }
    }

    /** Another site's player inside a page. */
    @Test fun insideAPage() {
        site.page("/blog", "<title>My blog</title><iframe src='https://player.vimeo.com/video/123?h=9'></iframe>")
        yt.on("player.vimeo.com/video/123", out = answer(about("Boats"), siteFormat("0", site.base + "/a.mp4", "mp4", "https", "height" to 720)))
        yt.on("/blog", err = "ERROR: No suitable extractor found for URL x")
        val g = grab(site.base + "/blog")
        assertEquals("My blog", g.title); assertEquals(listOf("Boats.mp4", "Boats.m4a"), g.files.filter { !it.page }.map { it.name })
        assertTrue(yt.calls.any { "--referer ${site.base}/blog" in it })
    }

    @Test fun vimeoLinks() {
        for ((page, player) in mapOf(
            "https://vimeo.com/76979871" to "76979871", "http://www.vimeo.com/76979871/?share=copy#t=3" to "76979871", "https://vimeo.com/160743502/abd0e13fb4" to "160743502?h=abd0e13fb4",
            "https://vimeo.com/160743502?h=abd0e13fb4&x=1" to "160743502?h=abd0e13fb4", "https://vimeo.com/channels/staffpicks/143603739" to "143603739", "https://vimeo.com/groups/travelhd/videos/22439234" to "22439234", "https://vimeo.com/showcase/3253534/video/119195465" to "119195465",
        )) assertEquals("https://player.vimeo.com/video/$player", Sites.player(page))
        for (other in listOf("https://vimeo.com/channels/staffpicks", "https://vimeo.com/user123/videos", "https://vimeo.com/ondemand/x/123", "https://player.vimeo.com/video/1?h=2", "https://example.org/76979871", "https://vimeo.com/watch")) assertEquals(other, Sites.player(other))
    }

    /** As on the real Vimeo: yt-dlp asks the public player; if that only answers to browsers, the hidden one looks there. */
    @Test fun publicPlayer() {
        val page = Regex("^${Regex.escape(site.base)}/clip/(\\d+)()$")
        Sites.publicPlayers[page] = site.base + "/player/"
        try {
            yt.on("/player/7", out = answer(about("The Mountain"), siteFormat("http-720p", site.base + "/yt/mix.mp4", "mp4", "https", "width" to 1280, "height" to 720)))
            val f = grab(site.base + "/clip/7").files.first()
            assertEquals("The Mountain.mp4" to site.base + "/clip/7", f.name to f.url)
            assertEquals("The Mountain.mp4", finish(add(f.qualities[0], "/clip/7")).fileName)

            yt.on("/player/", err = "ERROR: [vimeo] 8: This request has been blocked due to its TLS fingerprint. Install a required impersonation dependency if possible")
            site.refuse = { ex -> if (ex.requestURI.path.startsWith("/player/")) 401 else null }
            // The same film on two servers, twice on each, the way the player lists it.
            val other = site.base.replace("127.0.0.1", "localhost")
            fun player(path: String) = "<title>The Mountain on Vimeo</title><script>window.playerConfig = {\"hls\":{" + listOf(site.base, other).joinToString { "\"avc_url\":\"$it$path?locale=en\\u0026omit=av1\",\"url\":\"$it$path?locale=en\"" } + "}}</script>"
            val visited = ArrayList<RequestSpec>()
            fun look(number: Int, html: String) = runBlocking {
                Grabber(RequestSpec(site.base + "/clip/$number"), object : PageBrowser {
                    override val userAgent = "Mozilla/5.0 Browser"
                    override fun cookies(url: String): String? = null
                    override fun visit(spec: RequestSpec) = flow { visited += spec; emit(Seen.Html(spec.url, html, true)) }
                }).run().toList().filterIsInstance<GrabResult.Page>().last().grab
            }
            val g = look(8, player("/split/master.m3u8"))
            assertEquals(site.base + "/player/8" to site.base + "/clip/8", visited.single().url to visited.single().referer)
            assertEquals(listOf("The Mountain.mp4"), g.files.map { it.name }); assertTrue(g.notes.toString(), g.notes.isEmpty())

            site.file("/locked/playlist.m3u8", ("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:4,\n1.m4s\n#EXT-X-ENDLIST\n").toByteArray(), "application/vnd.apple.mpegurl")
            try { look(9, player("/locked/playlist.m3u8")); fail() } catch (e: FatalDownloadException) { assertTrue(e.message, "protected" in e.message!!) }
            // The same when yt-dlp can read the page, but doesn't see that it's protected.
            assertTrue(Sites.read(answer(about("Locked"), siteFormat("hls", "https://v.example/v2/playlist/drm/cbcs,x/playlist.m3u8", "mp4", "m3u8_native", "height" to 720)), "https://vimeo.com/9").videos.isEmpty())
            try { look(10, "<title>Sorry</title>"); fail() } catch (e: FatalDownloadException) { assertTrue(e.message, "turned Surge away" in e.message!!) }
        } finally { Sites.publicPlayers.remove(page) }
    }

    /** A SoundCloud set, as yt-dlp really lists it: no titles, only addresses. */
    @Test fun namesFromAddresses() {
        fun entry(n: Int, path: String) = JSONObject().put("_type", "url_transparent").put("id", "$n").put("url", site.base + path).put("webpage_url", site.base + path).put("playlist_title", "The Set").put("playlist_index", n).put("playlist_count", 2).toString()
        yt.on("/sets/", out = listOf(entry(1, "/band/gimme-twice-mastered"), "[]", entry(2, "/tracks/47127631"), "[]"))
        yt.on("/band/", out = answer(about("Gimme Twice!"), siteFormat("hls_aac", site.base + "/yt/mix.mp4", "m4a", "https", "vcodec" to "none", "acodec" to "mp4a.40.2", "tbr" to 96)))
        val g = grab(site.base + "/sets/the-set")
        assertEquals(listOf("Gimme twice mastered.mp4", "Item 2.mp4"), g.files.map { it.name }); assertTrue(g.files.all { it.guessed })
        val f = g.files[0]
        val id = DownloadEngine.addStream(RequestSpec(f.url), YouTube.wishes(0.0).last(), "Gimme twice mastered.m4a", dir.path + "/out", 4, guessed = true)
        assertTrue(DownloadItem.fromJson(DownloadStore.get(id)!!.toJson()).guessed)
        val item = finish(id)
        assertEquals("Gimme Twice!.m4a", item.fileName); assertFalse(item.guessed); assertEquals(site.base + "/shot.jpg", item.picture)
    }

    /** The yt-dlp that is inside the APK, on pages of the test server: everything between a link and the finished file is real. */
    @Test fun realProgram() {
        if (!Probe.installed || runCatching { ProcessBuilder("python3", "--version").start().waitFor() }.getOrDefault(1) != 0) return
        YtDlp.command = { _, program -> ProcessBuilder("python3", "-I", program.path).apply { environment()["NO_PROXY"] = "*" } }
        site.file("/shot.jpg", ByteArray(9) { 1 }, "image/jpeg")
        site.page("/watch/1", "<title>Ferry page</title><meta property='og:title' content='Ferry page'><meta property='og:image' content='/shot.jpg'><video src='/yt/mix.mp4'></video>")
        fun look(path: String) = runBlocking { Sites.look(RequestSpec(site.base + path), anyPage = true) }!!
        val page = look("/watch/1").videos.single()
        assertEquals("Ferry page", page.title); assertEquals(site.base + "/shot.jpg", page.picture)
        val one = finish(add(page.picks()[0], "/watch/1"))
        assertEquals("Ferry page.mp4", one.fileName); assertArrayEquals(sample("yt/mix.mp4"), one.file.readBytes())
        val song = finish(add(page.soundPick()!!, "/watch/1"))
        assertEquals(listOf("aac"), Probe.streams(song.file).map { it["codec_name"] })
        // DASH, with the pieces the way yt-dlp lists them, and HLS with separate sound.
        for (path in listOf("/dash/m.mpd", "/dashtl/m.mpd", "/split/master.m3u8")) {
            val v = look(path).videos.single()
            assertTrue(path + " " + v.picks(), v.picks().isNotEmpty() && v.picks()[0].height > 0)
            val item = finish(add(v.picks()[0], path))
            assertEquals(path, listOf("h264", "aac"), Probe.streams(item.file).map { it["codec_name"] }); assertEquals(path, "", Probe.complaints(item.file))
        }
        assertTrue("One helper answers everything: ${YtDlp.helped} ${YtDlp.failures}", YtDlp.helped == 4 && YtDlp.failures == 0)
        // A page it doesn't know, asked the way known sites are asked, and one without a video.
        assertNull(runBlocking { Sites.look(RequestSpec(site.base + "/watch/1")) })
        site.page("/words", "<title>Words</title><p>Nothing to see.</p>")
        assertNull(runBlocking { Sites.look(RequestSpec(site.base + "/words"), anyPage = true) })
    }

    /** From the "Multiple" tab: a link of a video site that turns out to be a plain file. */
    @Test fun plainFileAfterAll() {
        site.file("/get/7", ByteArray(9000) { 4 }, "application/zip", mapOf("Content-Disposition" to "attachment; filename=\"pack.zip\""))
        yt.on("/get/7", err = "ERROR: Unsupported URL: x")
        val item = finish(add(YouTube.usual(), "/get/7"))
        yt.on("/get/8", out = listOf("""{"id": "8", "title": "8", "url": "${site.base}/get/8"}""", "[]")); site.file("/get/8", ByteArray(700) { 4 }, "application/pdf", mapOf("Content-Disposition" to "attachment; filename=\"doc.pdf\""))
        assertEquals("doc.pdf", finish(add(YouTube.usual(), "/get/8")).fileName)
        assertEquals("pack.zip", item.fileName); assertEquals(Kind.HTTP, item.kind); assertEquals(9000, item.file.length()); assertEquals(Category.ARCHIVE, item.category)
    }

    /** The address runs out before the download starts: a new one is asked for. */
    @Test fun newAddress() {
        yt.on("/post/9", out = answer(about("Late"), siteFormat("0", site.base + "/yt/mix.mp4", "mp4", "https", "height" to 360)))
        var first = true
        site.refuse = { ex -> if (ex.requestURI.path == "/yt/mix.mp4" && first) { first = false; 403 } else null }
        assertEquals("Late.mp4", finish(add(YouTube.usual(), "/post/9")).fileName)
        assertEquals(2, yt.calls.size)
    }

    @Test fun reasons() {
        fun why(t: String) = YouTube.explain("ERROR: [x] 1: $t", "Vimeo") as? FatalDownloadException
        assertEquals("Vimeo only shows this to people who are signed in, so Surge can't read it.", why("The web client only works when logged-in. Use --cookies")!!.message)
        assertEquals(Sites.TRY_PAGE, why("The web client only works when logged-in. Use --cookies")!!.code)
        assertEquals(Sites.NOTHING, why("There is no video in this post")!!.message)
        assertEquals("Vimeo doesn't show this video in your country.", why("This video is not available from your location due to geo restriction")!!.message)
        assertTrue(why("The requested site is known to use DRM protection. It will NOT be supported.")!!.message!!.contains("DRM"))
        assertNull(why("Unable to extract video data; please report this issue"))
        assertEquals("Vimeo couldn't be read: Unable to extract video data", YouTube.unknown("ERROR: [vimeo] 76979871: Unable to extract video data; please report this issue on x", "Vimeo"))
    }

    /** Which picture belongs to which file on an ordinary page. */
    @Test fun picturesOnPages() {
        val s = PageScanner.scan("<meta property='og:image' content='/cover.jpg'><video poster='/a.jpg'><source src='/a.mp4'><source src='/a2.mp4'></video><a href='/b.mp4'><img src='/b-small.jpg'></a><a href='/c.zip'>C</a><a href='/full.png'><img data-src='/thumb.png' src='data:x'></a><a href='/d.mp4'><img src='/icons/play.png'></a>", "https://p.example/x/")
        fun of(u: String) = s.candidates.first { it.url == "https://p.example$u" }.picture
        assertEquals("https://p.example/cover.jpg", s.cover)
        assertEquals(listOf("https://p.example/a.jpg", "https://p.example/a.jpg", "https://p.example/b-small.jpg", null, "https://p.example/thumb.png", null), listOf("/a.mp4", "/a2.mp4", "/b.mp4", "/c.zip", "/full.png", "/d.mp4").map(::of))
    }

}
