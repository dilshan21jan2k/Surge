package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.StreamDownloader
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.engine.youtube.YtFound
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A stand-in for yt-dlp: a small Python program that gives the answers a test wrote down, and notes what it was asked. */
class FakeYtDlp(val dir: File) {
    private val rules = JSONArray()
    private val script = File(dir, "fake.py").apply { writeText(SCRIPT) }
    init { File(dir, "rules.json").writeText("[]") }
    val calls: List<String> get() = File(dir, "calls.txt").takeIf { it.exists() }?.readLines().orEmpty()

    /** Answers questions that contain all of [match] with [out], or with the error [err]. Earlier rules win. */
    fun on(vararg match: String, out: List<String> = emptyList(), err: String = "", sleep: Double = 0.0) {
        rules.put(JSONObject().put("match", JSONArray(match.toList())).put("out", JSONArray(out)).put("err", err).put("sleep", sleep))
        File(dir, "rules.json").writeText(rules.toString())
    }

    fun video(id: String, about: JSONObject, vararg formats: JSONObject) = on("watch?v=$id", out = listOf(about.put("id", id).toString(), JSONArray(formats.toList()).toString()))

    fun install() {
        YtDlp.forget()
        // Nothing is asked of the real site.
        if ("ytimg" in YouTube.previews) YouTube.previews = "http://127.0.0.1:9/vi"
        val ctx = App.ctx
        File(ctx.noBackupFilesDir, "youtube").deleteRecursively()
        ctx.getSharedPreferences("youtube", 0).edit().clear().commit()
        // A release that came as an update runs itself; the one inside Surge is replaced by the script.
        YtDlp.command = { _, folder -> if (File(folder, "update").exists()) ProcessBuilder("python3", "-I", folder.path, dir.path) else ProcessBuilder("python3", "-I", script.path, dir.path) }
    }

    companion object {
        val SCRIPT = """
            import json, os, sys, time
            here, args = sys.argv[1], sys.argv[2:]
            with open(here + '/calls.txt', 'a') as f: f.write(' '.join(args) + '\n')
            if '--version' in args: print('2026.12.12'); sys.exit()
            for r in json.load(open(here + '/rules.json')):
                if all(m in ' '.join(args) for m in r['match']):
                    if r['sleep']: open(here + '/sleeping', 'w').write(str(os.getpid())); time.sleep(r['sleep'])
                    if r['err']: sys.stderr.write(r['err'] + '\n'); sys.exit(1)
                    print('\n'.join(r['out'])); sys.exit()
            sys.stderr.write('ERROR: [youtube] dQw4w9WgXcQ: Something new\n'); sys.exit(1)
        """.trimIndent()
    }
}

fun about(title: String, channel: String = "Harbour Films", seconds: Double = 8.0, live: String = "not_live") =
    JSONObject().put("title", title).put("channel", channel).put("duration", seconds).put("live_status", live)

fun format(id: String, url: String, ext: String, video: String = "none", audio: String = "none", w: Int = 0, h: Int = 0, size: Long = 0, tbr: Double = 100.0, fps: Int = 25) =
    JSONObject().put("format_id", id).put("url", url).put("protocol", "https").put("ext", ext).put("vcodec", video).put("acodec", audio)
        .put("width", if (w > 0) w else JSONObject.NULL).put("height", if (h > 0) h else JSONObject.NULL).put("fps", fps).put("tbr", tbr)
        .put("filesize", if (size > 0) size else JSONObject.NULL).put("http_headers", JSONObject().put("User-Agent", "Player/9").put("Accept-Language", "en"))

@RunWith(FreshSurge::class)
class YouTubeTest {
    private lateinit var site: TestSite
    private lateinit var yt: FakeYtDlp
    private val dir: File by lazy { Files.createTempDirectory("surge-youtube").toFile() }
    private val app get() = App.ctx
    private val id = "dQw4w9WgXcQ"

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = true)
        Prefs.retries.set(1); Prefs.autoRetry.set(false); Prefs.speedLimitKb.set(0); Prefs.maxConcurrent.set(3)
        site = TestSite()
        yt = FakeYtDlp(File(dir, "yt").apply { mkdirs() }).apply { install() }
        YtDlp.releases = site.base + "/release"
        YouTube.fresh()
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil(10_000) { DownloadEngine.running == 0 }
        site.close()
        YtDlp.command = null; YtDlp.forget()
        dir.deleteRecursively()
    }

    private fun waitUntil(ms: Long, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
        return check()
    }

    private fun size(p: String) = File(TestSite.STREAMS, p).length()
    private fun h264(h: Int = 1080, id: String = "137") = format(id, site.base + "/one/m-stream0.mp4", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = size("one/m-stream0.mp4"), tbr = 5000.0)
    private fun vp9(h: Int = 1440, id: String = "271") = format(id, site.base + "/yt/v.webm", "webm", "vp09.00.50.08", w = h * 16 / 9, h = h, size = size("yt/v.webm"), tbr = 9000.0)
    private fun aac(id: String = "140") = format(id, site.base + "/one/m-stream1.mp4", "m4a", audio = "mp4a.40.2", size = size("one/m-stream1.mp4"), tbr = 129.0)
    private fun opus() = format("251", site.base + "/x", "webm", audio = "opus", size = 5, tbr = 160.0)
    private fun mix() = format("18", site.base + "/x", "mp4", "avc1.42001E", "mp4a.40.2", 640, 360, 5, 500.0)

    private fun finish(id: Long, status: Status = Status.COMPLETED): DownloadItem {
        waitUntil(40_000) { DownloadStore.get(id)!!.status in setOf(Status.COMPLETED, Status.FAILED) }
        val item = DownloadStore.get(id)!!
        assertEquals(item.error, status, item.status)
        return item
    }

    private fun add(pick: StreamPick, name: String = "", link: String = "https://youtu.be/$id") = DownloadEngine.addStream(RequestSpec(link), pick, name, dir.path + "/out", 4)
    private fun look(url: String) = runBlocking { YouTube.look(url) }

    @Test fun links() {
        for (u in listOf(
            "https://www.youtube.com/watch?v=$id", "https://youtu.be/$id?si=abc", "https://m.youtube.com/watch?app=desktop&v=$id&t=42s", "https://www.youtube.com/shorts/$id",
            "https://music.youtube.com/watch?v=$id&list=RDAMVM$id", "https://www.youtube.com/embed/$id?rel=0", "https://www.youtube-nocookie.com/embed/$id", "https://www.youtube.com/live/$id?feature=share",
            "https://www.youtube.com/watch?v=$id&list=PLxyz&index=3", "http://youtube.com/v/$id",
        )) assertEquals(u, id, YouTube.videoId(u))
        for (u in listOf("https://www.youtube.com/playlist?list=PLabc", "https://www.youtube.com/@harbour", "https://example.com/watch?v=$id", "https://www.youtube.com/watch?v=short", "https://www.youtube.com/"))
            assertNull(u, YouTube.videoId(u))
        assertTrue(YouTube.isYouTube("https://www.youtube.com/@harbour"))
        assertFalse(YouTube.isYouTube("https://notyoutube.com/"))
    }

    @Test fun qualities() {
        val drc = aac("140-drc").put("format_note", "low, DRC").put("tbr", 131.0)
        val dub = aac("140-1").put("language_preference", -1).put("tbr", 140.0)
        val original = aac("140-0").put("language_preference", 10)
        val hdr = vp9(1440, "336").put("dynamic_range", "HDR10").put("tbr", 12000.0)
        val locked = h264(4320, "999").put("has_drm", true)
        val hls = format("96", site.base + "/ts/a.m3u8", "mp4", "avc1.640028", "mp4a.40.2", 1920, 1080, tbr = 6000.0).put("protocol", "m3u8_native")
        val board = format("sb0", site.base + "/sb", "mhtml", w = 48, h = 27)
        val fast = vp9(2160, "315").put("fps", 60)
        yt.video(id, about("Harbour: the *film*?"), board, mix(), opus(), drc, dub, original, h264(), hls, vp9(1080, "248"), h264(720, "136"), vp9(1440, "271"), hdr, locked, vp9(2160, "313"), fast)
        val v = (look("https://youtu.be/$id") as YtFound.One).video
        assertEquals(listOf("315", "271", "137", "136", "18"), v.pictures.map { it.id })
        assertEquals("140-0", v.sound!!.id)
        assertEquals(listOf("2160p60", "1440p", "1080p", "720p", "360p"), v.picks().map { it.label })
        assertEquals(listOf("315", "140-0"), v.choose(StreamPick(false, "", "", page = true, height = 4320)).map { it.second.id })
        assertEquals(listOf("137", "140-0"), v.choose(YouTube.usual()).map { it.second.id })
        assertEquals("Not there: the next smaller one", listOf("18"), v.choose(StreamPick(false, "", "", page = true, height = 480)).map { it.second.id })
        assertEquals("Even smaller than all: the smallest", listOf("18"), v.choose(StreamPick(false, "", "", page = true, height = 144)).map { it.second.id })
        assertEquals(listOf("a"), v.choose(v.soundPick()!!).map { it.first })
        val whole = size("one/m-stream0.mp4") + size("one/m-stream1.mp4")
        assertEquals(whole.toDouble(), v.picks()[2].bandwidth * 8.0 / 8, 10.0)
        // The second look is answered from memory.
        look("https://www.youtube.com/shorts/$id")
        assertEquals(1, yt.calls.count { "watch?v=" in it })
        assertTrue(yt.calls.toString(), "--ignore-config --no-plugin-dirs --cache-dir" in yt.calls[0] && yt.calls[0].endsWith("-- https://www.youtube.com/watch?v=$id"))
        // With this option yt-dlp would only whisper why YouTube refused a video.
        assertFalse("--ignore-no-formats-error" in yt.calls[0])
    }

    /** Python comes in two archives that belong into one folder. */
    @Test fun unpacks() {
        fun zip(name: String) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { it.putNextEntry(ZipEntry(name)); it.write(1); it.closeEntry() } }.toByteArray().inputStream()
        val to = File(dir, "home").apply { mkdirs() }; File(to, "old").writeText("x")
        YtDlp.unzip(zip("lib/a.py"), to); YtDlp.unzip(zip("lib/dyn/b.so"), to, add = true)
        assertEquals(setOf("a.py", "b.so"), to.walk().filter { it.isFile }.map { it.name }.toSet())
        try { YtDlp.unzip(zip("../evil"), to); fail() } catch (_: IOException) { }
        assertFalse(File(dir, "evil").exists())
    }

    /** Upright videos, wide films, and sizes YouTube names itself. */
    @Test fun names() {
        fun one(w: Int, h: Int, note: String = "") = h264().put("width", w).put("height", h).put("format_note", note)
        fun label(f: JSONObject): String { YouTube.forget(id); return YouTube.read(listOf(about("x").toString(), JSONArray(listOf(f, aac())).toString())).picks().single().label }
        assertEquals("1080p", label(one(1080, 1920)))
        assertEquals("1080p", label(one(1920, 804)))
        assertEquals("720p", label(one(1280, 536)))
        assertEquals("480p", label(one(854, 480)))
        assertEquals("480p", label(one(640, 480)))
        assertEquals("1080p", label(one(1440, 1080)))
        assertEquals("1440p", label(one(2560, 1072, "1440p, THROTTLED")))
        assertEquals("2160p", label(one(3840, 2026)))
    }

    @Test fun fullHd() {
        yt.video(id, about("Harbour: the *film*?"), h264(), vp9(), aac())
        val item = finish(add(YouTube.usual()))
        assertEquals(1080, item.stream!!.height); assertEquals("1080p", item.stream!!.label); assertEquals(8.0, item.stream!!.seconds, 0.0)
        assertTrue(item.fileName, item.fileName.startsWith("Harbour") && item.fileName.endsWith(".mp4") && '*' !in item.fileName && ':' !in item.fileName)
        assertEquals(Category.VIDEO, item.category)
        assertEquals(listOf(item.fileName), item.file.parentFile!!.list()!!.toList())
        assertTrue(site.hits.filter { "/one/" in it.path }.all { it.headers["user-agent"] == "Player/9" && it.headers["range"] != null && it.headers["accept-language"] == null })
        if (!Probe.installed) return
        assertEquals("", Probe.complaints(item.file))
        assertEquals(listOf("h264", "aac"), Probe.streams(item.file).map { it["codec_name"] })
        assertEquals(Probe.pictures(File(TestSite.STREAMS, "one/m-stream0.mp4")), Probe.pictures(item.file))
    }

    /** Above 1080p the picture is VP9 in a WebM file; it ends up in an MP4 with the same frames and AAC sound. */
    @Test fun fourK() {
        yt.video(id, about("Harbour"), h264(), vp9(2160), aac())
        val item = finish(add(YouTube.wishes(8.0).first { it.height == 2160 }, "Harbour.mp4"))
        assertEquals("Harbour.mp4", item.fileName)
        if (!Probe.installed) return
        assertEquals("", Probe.complaints(item.file))
        val s = Probe.streams(item.file)
        println("4K $s")
        assertEquals(listOf("vp9", "aac"), s.map { it["codec_name"] })
        assertEquals("200", s[0]["nb_read_frames"]); assertEquals("320", s[0]["width"]); assertEquals("25/1", s[0]["avg_frame_rate"])
        assertEquals(Probe.pictures(File(TestSite.STREAMS, "yt/v.webm")), Probe.pictures(item.file))
    }

    /** Very old videos only come as one file with picture and sound together. It is a normal MP4 already. */
    @Test fun readyMade() {
        yt.video(id, about("Old clip"), format("18", site.base + "/yt/mix.mp4", "mp4", "avc1.42001E", "mp4a.40.2", 640, 360, size("yt/mix.mp4"), 500.0))
        val item = finish(add(YouTube.usual()))
        assertEquals("Old clip.mp4", item.fileName); assertEquals("360p", item.stream!!.label)
        if (Probe.installed) { assertEquals("", Probe.complaints(item.file)); assertEquals(setOf("h264", "aac"), Probe.streams(item.file).map { it["codec_name"] }.toSet()) }
        YouTube.forget(id)
        assertTrue(finish(add(YouTube.wishes(0.0).last()), Status.FAILED).error!!.contains("no separate sound"))
    }

    @Test fun soundOnly() {
        yt.video(id, about("Harbour song"), h264(), aac())
        val item = finish(add(YouTube.wishes(0.0).last()))
        assertEquals("Harbour song.m4a", item.fileName)
        assertEquals(Category.MUSIC, item.category)
        assertFalse(site.hits.any { "stream0" in it.path })
        if (Probe.installed) assertEquals(listOf("aac"), Probe.streams(item.file).map { it["codec_name"] })
    }

    /** Only HLS is offered (some finished live streams): the existing way for playlists takes over. */
    @Test fun hlsOnly() {
        yt.video(id, about("Concert"), format("96", site.base + "/ts/a.m3u8", "mp4", "avc1.640028", "mp4a.40.2", 1920, 1080, tbr = 6000.0).put("protocol", "m3u8_native"))
        val item = finish(add(YouTube.usual()))
        assertEquals("Concert.mp4", item.fileName)
        assertEquals(4, item.pieces)
    }

    private fun big() = ByteArray(21 shl 20) { (it * 31 + (it shr 13)).toByte() }

    /** The links run out half way: new ones are asked for, and what is here already isn't fetched again. */
    @Test fun linksRunOut() {
        val data = big()
        site.file("/old", data); site.file("/new", data)
        fun answer(path: String) = arrayOf(format("137", site.base + path, "mp4", "avc1.640028", w = 1920, h = 1080, size = data.size.toLong()), aac())
        yt.video(id, about("Long film"), *answer("/old"))
        val served = java.util.concurrent.atomic.AtomicInteger()
        site.refuse = { ex -> if (ex.requestURI.path == "/old" && served.incrementAndGet() > 3) {
            // From now on yt-dlp knows new links.
            synchronized(yt) { if (served.get() < 100) { served.set(100); File(yt.dir, "rules.json").writeText(JSONArray().put(JSONObject().put("match", JSONArray()).put("err", "").put("sleep", 0)
                .put("out", JSONArray(listOf(about("Long film").put("id", id).toString(), JSONArray(answer("/new").toList()).toString())))).toString()) } }
            Thread.sleep(700)
            403
        } else null }
        val item = finish(add(YouTube.usual(), "Long film.mp4"))
        assertEquals("links of the quick way that stop working are not asked for in the same way again", listOf(true, false), yt.calls.map(::quick))
        val again = site.hits.filter { it.path == "/new" }
        assertTrue("${again.size}", again.size in 1..5)
        // Not a real video, so it is kept as it came: every byte is right.
        assertTrue(item.file.parentFile!!.listFiles()!!.any { it.length() == data.size.toLong() && it.readBytes().contentEquals(data) })
    }

    /** Refused from the first byte, even with new links: say so instead of asking forever. */
    @Test fun refused() {
        yt.video(id, about("Film"), h264(), aac())
        site.refuse = { ex -> if ("/one/" in ex.requestURI.path) 403 else null }
        assertTrue(finish(add(YouTube.usual()), Status.FAILED).error!!.contains("403"))
        assertEquals(2, yt.calls.count { "watch?v=" in it })
    }

    private fun offer(vararg pictures: JSONObject) = File(yt.dir, "rules.json").writeText(JSONArray().put(JSONObject().put("match", JSONArray()).put("err", "").put("sleep", 0).put("out",
        JSONArray(listOf(about("Film").put("id", id).toString(), JSONArray(pictures.toList() + aac()).toString())))).toString())

    /**
     * YouTube offers other versions of the video than when the download began. The one that was begun is finished, even if
     * another would be chosen today. If it's not there, what was downloaded is kept until it is, and nothing is mixed.
     */
    @Test fun staysWithTheVersionItBeganWith() {
        val data = big()
        val other = ByteArray(data.size) { (it * 7).toByte() }
        site.file("/a", data); site.file("/b", other)
        val a = format("137", site.base + "/a", "mp4", "avc1.640028", w = 1920, h = 1080, size = data.size.toLong())
        val b = format("299", site.base + "/b", "mp4", "avc1.640028", w = 1920, h = 1080, size = other.size.toLong(), tbr = 99_000.0)
        yt.video(id, about("Film"), a, aac())
        val served = java.util.concurrent.atomic.AtomicInteger()
        site.refuse = { ex -> if (ex.requestURI.path == "/a" && served.incrementAndGet() > 2) { Thread.sleep(700); null } else null }
        val id1 = add(YouTube.usual(), "Film.mp4")
        assertTrue(waitUntil(10_000) { (DownloadStore.get(id1)?.piecesDone ?: 0) >= 2 })
        DownloadEngine.pause(id1)
        waitUntil(10_000) { DownloadEngine.running == 0 }
        val had = DownloadStore.get(id1)!!.downloadedBytes
        site.refuse = { null }
        site.hits.clear()

        YouTube.forget(id); offer(b)
        DownloadEngine.resume(id1)
        assertTrue(finish(id1, Status.FAILED).error!!.contains("another version"))
        assertEquals("nothing was fetched", 0, site.hits.count { it.path == "/a" || it.path == "/b" })
        assertEquals("nothing was lost", had, DownloadStore.get(id1)!!.downloadedBytes)

        offer(b, a)
        DownloadEngine.resume(id1)
        val item = finish(id1)
        assertEquals("the other one wasn't touched", 0, site.hits.count { it.path == "/b" })
        assertTrue(item.file.parentFile!!.listFiles()!!.any { it.length() == data.size.toLong() && it.readBytes().contentEquals(data) })
    }

    @Test fun playlist() {
        fun e(id: String, title: String?, live: String? = null, d: Double? = 61.0) = JSONObject().put("id", id).put("title", title ?: JSONObject.NULL).put("duration", d ?: JSONObject.NULL).put("playlist_title", "Harbour, all parts").put("live_status", live ?: JSONObject.NULL).toString()
        yt.on("playlist?list=PLabc", "--flat-playlist", out = listOf(e("AAAAAAAAAAA", "Part 1"), e("BBBBBBBBBBB", "Part 2", d = null), e("CCCCCCCCCCC", "[Private video]"), e("DDDDDDDDDDD", null), e("EEEEEEEEEEE", "Now", "is_live"), e("AAAAAAAAAAA", "Part 1")))
        yt.on("/@harbour/videos", out = listOf(e("AAAAAAAAAAA", "Part 1")))
        val l = look("https://www.youtube.com/playlist?list=PLabc&si=x") as YtFound.Many
        assertEquals("Harbour, all parts", l.title)
        assertEquals(listOf("Part 1", "Part 2"), l.entries.map { it.title })
        assertEquals(1, (look("https://www.youtube.com/@harbour") as YtFound.Many).entries.size)
        try { look("https://www.youtube.com/feed/subscriptions"); fail() } catch (e: FatalDownloadException) { assertTrue(e.message!!.startsWith("Open a video")) }
    }

    /** The add window: one video, a list, and a video shown inside another page. */
    @Test fun inTheList() {
        yt.video(id, about("Harbour"), h264(), vp9(), aac())
        yt.on("playlist?list=PLabc", out = listOf(JSONObject().put("id", "AAAAAAAAAAA").put("title", "Part 1").put("duration", 61).put("playlist_title", "All").toString()))
        yt.on("BBBBBBBBBBB", err = "ERROR: [youtube] BBBBBBBBBBB: Private video. Sign in if you've been granted access to this video")
        site.page("/blog", "<title>My blog</title><iframe src='https://www.youtube.com/embed/$id?rel=0'></iframe><lite-youtube videoid='BBBBBBBBBBB'></lite-youtube><a href='/one/m-stream0.mp4'>x</a><a href='https://youtu.be/AAAAAAAAAAA'>only a link</a>")
        fun grab(url: String): Grab = runBlocking { Grabber(RequestSpec(url), null).run().toList().filterIsInstance<GrabResult.Page>().last().grab }
        val one = grab("https://youtu.be/$id")
        assertEquals("Harbour · Harbour Films", one.title); assertFalse(one.busy); assertEquals("", one.step)
        assertEquals(listOf("Harbour.mp4", "Harbour.m4a"), one.files.map { it.name })
        assertEquals(listOf("1440p", "1080p"), one.files[0].qualities.map { it.label })
        assertEquals(2, one.files.map { it.key }.toSet().size)
        val list = grab("https://www.youtube.com/playlist?list=PLabc")
        assertEquals(listOf("Part 1.mp4"), list.files.map { it.name }); assertTrue(list.files[0].ofList)
        val blog = grab(site.base + "/blog")
        assertEquals("My blog", blog.title)
        assertTrue(blog.files.joinToString { it.name }, listOf("Harbour.mp4", "Harbour.m4a", "m-stream0.mp4").all { n -> blog.files.any { it.name == n } })
        assertFalse("A mere link isn't followed", yt.calls.any { "AAAAAAAAAAA" in it })
        assertEquals(listOf("A YouTube video on this page can't be saved: This video is private."), blog.notes)
    }

    @Test fun reasons() {
        fun why(t: String) = YouTube.explain("WARNING: x\nERROR: [youtube] $id: $t")
        for (t in listOf("Private video. Sign in if", "Sign in to confirm your age. This video may be inappropriate for some users.", "Join this channel to get access to members-only content",
            "Video unavailable. This video has been removed by the uploader", "The uploader has not made this video available in your country", "This live event will begin in 3 hours.", "This video is DRM protected"))
            assertTrue(t, why(t) is FatalDownloadException)
        assertTrue(why("The uploader has not made this video available in your country")!!.message!!.contains("country"))
        for (t in listOf("Sign in to confirm you’re not a bot. Use --cookies", "Unable to download API page: HTTP Error 429: Too Many Requests", "Unable to download webpage: <urlopen error [Errno 7] No address associated with hostname>"))
            assertTrue(t, why(t) is IOException)
        assertNull(why("Unable to extract player version; please report this issue"))
        for ((live, word) in listOf("is_live" to "live stream", "is_upcoming" to "hasn't started", "post_live" to "few hours"))
            try { YouTube.read(listOf(about("x", live = live).toString(), "[]")); fail() } catch (e: FatalDownloadException) { assertTrue(e.message!!.contains(word)) }
    }

    /** Too many questions as the usual player: another kind of player is still answered. */
    @Test fun otherPlayer() {
        yt.on("web_embedded", out = listOf(about("Film").put("id", id).toString(), JSONArray(listOf(h264(), aac())).toString()))
        yt.on("watch?v=$id", err = "ERROR: [youtube] $id: Unable to download API page: HTTP Error 429: Too Many Requests")
        assertEquals("Film", (look("https://youtu.be/$id") as YtFound.One).video.title)
        assertEquals("quickly, as usual, with the other player", listOf(true, false, false), yt.calls.map(::quick))
        assertFalse(site.hits.any { "/release/" in it.path })
    }

    private fun quick(call: String) = "player_skip=" in call && "--no-js-runtimes" in call

    /** Everything is there without YouTube's puzzle: nothing else is asked. */
    @Test fun quickWay() {
        yt.on("player_skip=", out = listOf(about("Film").put("id", id).toString(), JSONArray(listOf(h264(), aac())).toString()))
        yt.on("watch?v=$id", err = "ERROR: [youtube] $id: this one isn't needed")
        assertEquals("Film", (look("https://youtu.be/$id") as YtFound.One).video.title)
        assertEquals(listOf(true), yt.calls.map(::quick))
        val item = finish(add(YouTube.usual()))
        assertEquals("Film.mp4", item.fileName); assertEquals("no second question for the download", 1, yt.calls.size)
    }

    /** The quick way brought only the ready-made mix, or not the version a download was begun with: the thorough way follows. */
    @Test fun quickIsNotEnough() {
        yt.on("player_skip=", out = listOf(about("Film").put("id", id).toString(), JSONArray(listOf(mix())).toString()))
        yt.on("watch?v=$id", out = listOf(about("Film").put("id", id).toString(), JSONArray(listOf(h264(), vp9(), aac(), mix())).toString()))
        assertEquals(listOf(1440, 1080, 360), (look("https://youtu.be/$id") as YtFound.One).video.picks().map { it.height })
        assertEquals(listOf(true, false), yt.calls.map(::quick))
        assertNotNull(runBlocking { YouTube.video(id, need = listOf("271")) }.find("271"))
        assertEquals("known already", 2, yt.calls.size)
    }
    @Test fun quickWithoutTheBegunVersion() {
        yt.on("player_skip=", out = listOf(about("Film").put("id", id).toString(), JSONArray(listOf(h264(), aac())).toString()))
        yt.on("watch?v=$id", out = listOf(about("Film").put("id", id).toString(), JSONArray(listOf(h264(), vp9(), aac())).toString()))
        assertNull(runBlocking { YouTube.video(id) }.find("271"))
        assertNotNull(runBlocking { YouTube.video(id, need = listOf("271")) }.find("271"))
        assertEquals(listOf(true, true, false), yt.calls.map(::quick))
    }

    private fun release(version: String, answer: List<String> = emptyList(), damage: Boolean = false): String {
        val out = ByteArrayOutputStream()
        out.write("#!/usr/bin/env python3\n".toByteArray())
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("__main__.py")); z.write("import sys\nif '--version' in sys.argv: print('$version')\nelse: print(open(sys.path[0] + '/answer').read())\n".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("answer")); z.write(answer.joinToString("\n").toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("update")); z.closeEntry()
        }
        val bytes = out.toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (damage) bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        site.file("/release/yt-dlp", bytes); site.page("/release/SHA2-256SUMS", "$sha  yt-dlp\n${"0".repeat(64)}  yt-dlp.exe\n", "text/plain")
        return sha
    }

    /** YouTube changed something: the newest yt-dlp is fetched, checked, tried, and asked instead. */
    @Test fun updatesWhenItMust() {
        release("2099.01.02", listOf(about("Film").put("id", id).toString(), JSONArray(listOf(h264(), aac())).toString()))
        assertEquals("2026.12.12", YtDlp.version(app))
        assertEquals("Film", (look("https://youtu.be/$id") as YtFound.One).video.title)
        assertEquals("2099.01.02", YtDlp.version(app))
        // It stays after a restart, and isn't fetched twice.
        YtDlp.forget(); YouTube.forget(id)
        look("https://youtu.be/$id")
        assertEquals(YtDlp.Update.CURRENT, runBlocking { YtDlp.update(app) })
        assertEquals(1, site.hits.count { it.path == "/release/yt-dlp" })
    }

    @Test fun badUpdatesAreNotUsed() {
        release("2099.01.02", damage = true)
        try { runBlocking { YtDlp.update(app) }; fail() } catch (e: IOException) { assertTrue(e.message!!, e.message!!.contains("damaged")) }
        release("Traceback")
        try { runBlocking { YtDlp.update(app) }; fail() } catch (_: IOException) { }
        release("2020.01.01")
        assertEquals(YtDlp.Update.CURRENT, runBlocking { YtDlp.update(app) })
        assertEquals("2026.12.12", YtDlp.version(app))
        // Unknown trouble and nothing newer: the download says what yt-dlp said.
        try { look("https://youtu.be/$id"); fail() } catch (e: FatalDownloadException) { assertEquals("YouTube couldn't be read: Something new", e.message) }
    }

    /** Closing the add window while YouTube is being asked ends the program at once. */
    @Test fun stops() = runBlocking<Unit> {
        yt.on("watch?v=$id", sleep = 60.0)
        val job = launch(Dispatchers.Default) { YouTube.look("https://youtu.be/$id") }
        val mark = File(yt.dir, "sleeping")
        assertTrue(waitUntil(15_000) { mark.exists() && mark.length() > 0 })
        val t = System.currentTimeMillis()
        job.cancelAndJoin()
        assertTrue("${System.currentTimeMillis() - t}", System.currentTimeMillis() - t < 3_000)
        assertTrue(waitUntil(3_000) { !File("/proc/${mark.readText()}").exists() })
    }

    @Test fun remembersThePage() {
        val i = DownloadItem(id = 5, url = "https://youtu.be/$id", fileName = "", dir = "/x", threads = 4, createdAt = 1, kind = com.surge.dm.data.Kind.STREAM, stream = YouTube.usual(12.0))
        val back = DownloadItem.fromJson(i.toJson())
        assertEquals(i.stream, back.stream); assertEquals(Category.VIDEO, back.category)
    }
}
