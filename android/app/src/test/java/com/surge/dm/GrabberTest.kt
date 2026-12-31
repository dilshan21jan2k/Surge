package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.Direct
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.grab.HiddenBrowser
import com.surge.dm.engine.grab.PageBrowser
import com.surge.dm.engine.grab.PageScanner
import com.surge.dm.engine.grab.Seen
import com.surge.dm.engine.grab.Why
import com.surge.dm.engine.stream.Dash
import com.surge.dm.engine.stream.Hls
import com.surge.dm.engine.stream.resolveUrl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/** "Paste any link": what Surge finds behind different kinds of web pages, served from this machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GrabberTest {
    private lateinit var site: TestSite

    @Before fun setUp() { site = TestSite() }
    @After fun tearDown() = site.close()

    private fun results(path: String, browser: PageBrowser? = null, change: (RequestSpec) -> RequestSpec = { it }): List<GrabResult> =
        runBlocking { Grabber(change(RequestSpec(site.base + path)), browser).run().toList() }

    private fun grab(path: String, browser: PageBrowser? = null, change: (RequestSpec) -> RequestSpec = { it }): Grab =
        (results(path, browser, change).last() as GrabResult.Page).grab.also { g -> assertFalse(g.busy); g.files.forEach { println("  ${it.category} ${it.name} ${it.size} ${it.qualities.map { q -> q.label }} ${it.url}") } }

    private val Grab.real: List<GrabFile> get() = files.filter { !it.page }
    private fun bytes(n: Int) = ByteArray(n) { (it % 251).toByte() }

    private fun browser(vararg seen: Seen) = object : PageBrowser {
        override val userAgent = "Mozilla/5.0 Browser"
        override fun cookies(url: String) = "session=42"
        override fun visit(spec: RequestSpec): Flow<Seen> = flow { seen.forEach { emit(it) } }
    }

    @Test fun aFileIsJustAFile() {
        site.file("/a.zip", bytes(50_000), "application/zip")
        val r = results("/a.zip").single() as GrabResult.Single
        assertEquals("a.zip", r.probe.fileName)
        assertEquals(50_000, r.probe.size)
    }

    @Test fun pageWithEverything() {
        for (f in listOf("/v/film-1080p.mp4", "/v/film-720p.mp4", "/files/Manual.pdf", "/files/app.apk", "/get/77", "/snd/song.mp3", "/js/hidden.mp4", "/data/clip.webm")) site.file(f, bytes(20_000 + f.length))
        site.file("/get/77", bytes(9_000), "application/zip", mapOf("Content-Disposition" to "attachment; filename=\"Bundle 7.zip\""))
        site.file("/img/big.jpg", bytes(30_000), "image/jpeg")
        site.file("/img/tiny.png", bytes(300), "image/png")
        site.page("/about", "<title>About</title>")
        site.page(
            "/watch", """
            <html><head><title>Old mill - My Films</title><meta property="og:site_name" content="My Films">
            <script type="application/ld+json">{"@type":"VideoObject","contentUrl":"https:\/\/127.0.0.1\/nope.mp4","embedUrl":"/player?id=1"}</script></head><body>
            <video poster="/img/tiny.png"><source src="/v/film-1080p.mp4" type="video/mp4" label="1080p"><source src="/v/film-720p.mp4" size="720"></video>
            <a href="files/Manual.pdf">User manual</a> <a href="/files/app.apk?x=1&amp;y=2">Get it for Android</a>
            <a class="btn" href="/get/77">Download</a> <a href="/about">About us</a> <a href="/gone.zip">Old version</a> <a href="mailto:a@b.c">Mail</a>
            <a href="magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&amp;dn=Old+mill&amp;tr=udp%3A%2F%2Ft.example%3A80">Magnet</a>
            <audio src="snd/song.mp3"></audio> <div data-video-src="/data/clip.webm"></div>
            <img src="/img/s.jpg" srcset="/img/s.jpg 300w, /img/big.jpg 1200w" alt="The mill at dawn"><img src="/img/tiny.png">
            <script>var cfg = {"file":"${site.base.replace("/", "\\/")}\/js\/hidden.mp4","x":1}; var t='/img/ignored.png';</script>
            <script src="/js/app.js"></script></body></html>"""
        )
        site.page("/player", "<script>jwplayer().setup({sources:[{file:'/split/master.m3u8'}]})</script>")
        val g = grab("/watch")
        assertEquals("Old mill", g.title)
        val names = g.real.map { it.name }
        assertEquals("Old mill.mp4", names[0]) // the stream inside the embedded player comes first
        assertEquals(listOf("180p"), g.real[0].qualities.map { it.label })
        assertEquals(8.0, g.real[0].qualities[0].seconds, 0.3)
        assertEquals(site.base + "/split/v0.m3u8", g.real[0].qualities[0].audio)
        assertEquals(site.base + "/player?id=1", g.real[0].referer)
        for (n in listOf("film-1080p.mp4", "film-720p.mp4", "Manual.pdf", "app.apk", "Bundle 7.zip", "song.mp3", "Old mill.webm", "hidden.mp4", "Old mill", "big.jpg")) assertTrue("$n in $names", n in names)
        assertEquals("nothing else: $names", 11, names.size)
        assertEquals(Category.TORRENT, g.real.single { it.magnet }.category)
        assertEquals(9_000L, g.real.single { it.name == "Bundle 7.zip" }.size)
        assertEquals("Old mill.html", g.files.last().name)
        assertTrue(site.hits.filter { it.path == "/files/Manual.pdf" }.all { it.headers["referer"] == site.base + "/watch" })
    }

    /** Names that say nothing are replaced by what the page calls the file. */
    @Test fun dullNamesGetTheTitle() {
        site.file("/x/720p.mp4", bytes(9_000), "video/mp4"); site.file("/x/9f8e7d6c5b4a39281706f5e4d3c2b1a0.mp4", bytes(9_100), "video/mp4")
        site.file("/x/index.mp3", bytes(9_200), "audio/mpeg")
        site.page("/", "<title>Sunset</title><video src='/x/720p.mp4'></video><video src='/x/9f8e7d6c5b4a39281706f5e4d3c2b1a0.mp4'></video><a href='/x/index.mp3'>Morning song</a>")
        assertEquals(listOf("Sunset 720p.mp4", "Sunset.mp4", "Morning song.mp3"), grab("/").real.map { it.name })
    }

    /** The video only shows up once the page runs: the hidden browser sees it, with its cookies. */
    @Test fun whatTheBrowserSees() {
        site.file("/secret/media", bytes(80_000), "video/mp4"); site.file("/doc.pdf", bytes(8_000), "application/pdf")
        site.page("/app", "<title>Loading</title><div id=root></div>")
        val g = grab("/app", browser(
            Seen.Link(site.base + "/secret/media", Why.MEDIA, page = site.base + "/app"),
            Seen.Html(site.base + "/app", "<title>Real title</title><a href='/doc.pdf'>Paper</a>", true),
            Seen.Code(site.base + "/api", "{\"hls\":\"${site.base.replace("/", "\\/")}\\/cmaf\\/a.m3u8\"}"),
        ))
        assertEquals("Real title", g.title)
        assertEquals(setOf(Category.VIDEO, Category.DOCUMENT), g.real.map { it.category }.toSet())
        assertEquals(3, g.real.size)
        val v = g.real.single { it.url.endsWith("/secret/media") }
        assertEquals("session=42", v.cookies); assertEquals("Mozilla/5.0 Browser", v.agent)
        assertEquals("session=42", site.hits.last { it.path == "/secret/media" }.headers["cookie"])
    }

    /** The site refuses anything that isn't a browser. */
    @Test fun refusedAtTheDoor() {
        site.page("/w", "no", code = 403); site.file("/f.mp4", bytes(9_999), "video/mp4")
        assertEquals("f.mp4", grab("/w", browser(Seen.Link(site.base + "/f.mp4", Why.MEDIA))).real.single().name)
        try { results("/w"); fail() } catch (e: FatalDownloadException) { assertEquals(403, e.code) }
        try { results("/w", browser()); fail() } catch (e: FatalDownloadException) { assertEquals(403, e.code) }
    }

    /** Qualities that the player asks for one by one aren't listed again next to their stream. */
    @Test fun oneStreamIsOneEntry() {
        site.page("/", "<title>Film</title>")
        val links = listOf("/split/v1.m3u8", "/split/master.m3u8", "/split/v0.m3u8", "/split/v1_0.ts", "/split/master.m3u8?token=2").map { Seen.Link(site.base + it, Why.MEDIA) }
        assertEquals(listOf("Film.mp4"), grab("/", browser(*links.toTypedArray())).real.map { it.name })
    }

    /** The hidden browser is often done before the page's own source has arrived. */
    @Test fun namedAfterASlowPage() {
        site.page("/", "<title>Film</title>"); site.file("/x/video.mp4", bytes(9_999), "video/mp4")
        val slow = object : PageBrowser {
            override val userAgent = "Mozilla/5.0 Browser"
            override fun cookies(url: String): String? = null
            override fun visit(spec: RequestSpec): Flow<Seen> = flow {
                emit(Seen.Link(site.base + "/split/master.m3u8", Why.MEDIA)); emit(Seen.Link(site.base + "/split/master.m3u8?token=2", Why.MEDIA)); emit(Seen.Link(site.base + "/x/video.mp4", Why.MEDIA))
            }
        }
        site.slow = "/"
        assertEquals(listOf("Film.mp4", "Film.mp4"), grab("/", slow).real.map { it.name })
    }

    @Test fun playlistLink() {
        val g = grab("/dash/m.mpd")
        assertEquals("180p", g.files.single().qualities.single().label)
        assertTrue(g.files.single().qualities.single().dash)
        assertEquals(1, grab("/aes/a.m3u8").files.size)
    }

    /** "Download" leads to a second page, or to one that starts the file after a moment. */
    @Test fun downloadPagesInBetween() {
        site.file("/d/tool-2.1.exe", bytes(70_000)); site.file("/d/data.zip", bytes(60_000), "application/zip")
        site.page("/", "<title>Tool</title><a href='/download'>Download now</a><a href='/files/data.zip/download'>data.zip</a><a href='/help/download'>Help</a>")
        site.page("/download", "<a href='/d/tool-2.1.exe'>click here if it doesn't start</a>")
        site.page("/files/data.zip/download", "<meta http-equiv=refresh content='5; url=/d/data.zip?ts=1'>Your download will start shortly")
        assertEquals(setOf("tool-2.1.exe", "data.zip"), grab("/").real.map { it.name }.toSet())
    }

    @Test fun folderListing() {
        site.page("/pub/", "<title>Index of /pub</title><h1>Index of /pub</h1><a href='../'>Parent</a><a href='sub/'>sub/</a>" + (1..200).joinToString("") { "<a href='file$it.tar.gz'>file$it.tar.gz</a>" })
        for (i in 1..200) site.file("/pub/file$i.tar.gz", bytes(5_000 + i), "application/gzip")
        val g = grab("/pub/")
        println("hits ${site.hits.size} ${site.hits.take(5).map { it.path }} notes ${g.notes} files ${g.files.size}")
        assertEquals(200, g.real.size)
        assertEquals((1..200).map { "file$it.tar.gz" }, g.real.map { it.name })
        assertTrue("asked for ${site.hits.size}", site.hits.size <= 84) // not one question per file
        assertTrue(g.real.count { it.size > 0 } == 80)
    }

    /** "Too many requests": stop asking, list by name. */
    @Test fun busyServer() {
        site.page("/", (1..60).joinToString("") { "<a href='/f$it.zip'>f</a>" })
        site.refuse = { if (it.requestURI.path.startsWith("/f")) 429 else null }
        assertEquals(60, grab("/").real.size)
        assertTrue("${site.hits.size}", site.hits.size < 12)
    }

    @Test fun podcast() {
        for (i in 1..2) site.file("/ep$i.mp3", bytes(9_000 + i), "audio/mpeg")
        site.page("/feed", "<?xml version='1.0'?><rss><channel><title>Talks</title>" + (1..2).joinToString("") { "<item><title>Talk $it: water</title><enclosure url='${site.base}/ep$it.mp3' type='audio/mpeg'/></item>" } + "</channel></rss>", "application/rss+xml")
        val g = grab("/feed")
        assertEquals("Talks", g.title); assertEquals(listOf("ep1.mp3", "ep2.mp3"), g.real.map { it.name })
    }

    @Test fun notesAboutWhatCantBeSaved() {
        site.page("/drm.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST", "application/x-mpegurl")
        site.page("/live.m3u8", "#EXTM3U\n#EXTINF:4,\na.ts\n", "application/x-mpegurl")
        site.page("/", "<video src='/drm.m3u8'></video><video src='/live.m3u8'></video>")
        val g = grab("/")
        assertTrue(g.real.isEmpty())
        assertEquals(2, g.notes.size)
        assertTrue(Direct.refusal("https://www.netflix.com/watch/1")!!.isNotBlank())
        assertNull(Direct.refusal("https://youtu.be/abc"))
        assertNull(Direct.refusal("https://vimeo.com/1"))
    }

    /** Login data typed in for one site never reaches another one. */
    @Test fun loginStaysHome() {
        val other = TestSite()
        try {
            other.file("/b.zip", bytes(5_000)); site.file("/a.zip", bytes(5_000))
            val far = other.base.replace("127.0.0.1", "localhost")
            site.page("/", "<a href='/a.zip'>A file</a><a href='$far/b.zip'>B file</a>")
            assertEquals(2, grab("/") { it.copy(cookies = "id=1", user = "me", pass = "pw") }.real.size)
            assertTrue(site.hits.all { it.headers["cookie"] == "id=1" && it.headers["authorization"] != null })
            assertTrue(other.hits.isNotEmpty() && other.hits.all { it.headers["cookie"] == null && it.headers["authorization"] == null })
        } finally { other.close() }
    }

    @Test fun shareLinks() {
        fun to(a: String, b: String) = assertEquals(b, Direct.rewrite(a))
        to("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUv/view?usp=sharing", "https://drive.usercontent.google.com/download?id=1AbCdEfGhIjKlMnOpQrStUv&export=download&confirm=t")
        to("https://docs.google.com/document/d/1AbCdEfGhIjKlMnOpQrStUv/edit#heading=1", "https://docs.google.com/document/d/1AbCdEfGhIjKlMnOpQrStUv/export?format=docx")
        to("https://www.dropbox.com/scl/fi/x/a.pdf?rlkey=k&dl=0", "https://www.dropbox.com/scl/fi/x/a.pdf?rlkey=k&dl=1")
        to("https://github.com/o/r/blob/main/dir/a.pdf", "https://raw.githubusercontent.com/o/r/main/dir/a.pdf")
        to("https://example.com/a", "https://example.com/a")
    }

    @Test fun smallThings() {
        assertEquals("https://a.example/b%20c/%C3%A9.mp4", resolveUrl("https://a.example/x/y", "/b c/é.mp4"))
        assertNull(resolveUrl("https://a.example/", "blob:https://a.example/1")); assertNull(resolveUrl("https://a.example/", "javascript:void(0)"))
        assertEquals("https://b.example/z?a=1%202", resolveUrl("https://a.example/", "//b.example/z?a=1 2#frag"))
        assertTrue(Direct.isPrivate("192.168.1.1")); assertTrue(Direct.isPrivate("localhost")); assertFalse(Direct.isPrivate("8.8.8.8")); assertFalse(Direct.isPrivate("fc.example.com"))
        for (p in listOf("seg-1-v1-a1.ts", "segment12.ts", "chunk_004.m4s", "init.mp4", "00012.ts", "media_5.ts", "fileSequence10_004.ts")) assertTrue(p, Direct.isStreamPiece("https://a.example/x/$p?t=1"))
        for (p in listOf("film.mp4", "part.of.history.mp4", "init-story.mp4", "song.aac", "media.mp4", "show.ts")) assertFalse(p, Direct.isStreamPiece("https://a.example/x/$p"))
        assertEquals("https://a.example/f.zip", Direct.unhide("aHR0cHM6Ly9hLmV4YW1wbGUvZi56aXA="))
        assertEquals("""{"u":"https://a.b/c.mp4?x=1&y=2"}""", PageScanner.unescape("""{"u":"https:\/\/a.b\u002Fc.mp4?x=1\u0026y=2"}"""))
        assertEquals("example.co.uk", HiddenBrowser.site("cdn.a.example.co.uk")); assertEquals("example.com", HiddenBrowser.site("cdn.example.com"))
        assertEquals(Why.MEDIA, HiddenBrowser.requested("https://a.example/stream?id=4", mapOf("Accept-Encoding" to "identity;q=1, *;q=0", "Range" to "bytes=0-"))!!.why)
        assertNull(HiddenBrowser.requested("https://a.example/app.js", mapOf("Accept" to "*/*")))
        assertNull(PageScanner.usefulName("Download here")); assertNull(PageScanner.usefulName("Download 12 MB")); assertEquals("Season 1", PageScanner.usefulName(" Season  1 "))
    }

    @Test fun playlists() {
        val q = Hls.qualities("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en, US\",DEFAULT=NO,URI=\"en.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"de\",DEFAULT=YES,URI=\"de.m3u8\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,AUDIO=\"a\"\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1080x1920,FRAME-RATE=59.94,CODECS=\"avc1,mp4a\",AUDIO=\"a\"\n\nhttps://c.example/hi.m3u8?x=1\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\nsnd.m3u8", "https://a.example/v/m.m3u8")
        assertEquals(listOf("1080p60", "360p", "Sound only"), q.map { it.label })
        assertEquals("https://a.example/v/de.m3u8", q[0].audio); assertEquals("https://c.example/hi.m3u8?x=1", q[0].video); assertNull(q[2].video)
        val m = Hls.media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4.5,\n#EXT-X-BYTERANGE:100@50\nall.ts\n#EXTINF:4,\n#EXT-X-BYTERANGE:60\nall.ts\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:1,\nb.ts\n#EXT-X-ENDLIST", "https://a.example/m.m3u8")
        assertEquals(listOf(50L to 100L, 150L to 60L, null), m.pieces.map { p -> p.range?.let { it.start to it.length } })
        assertEquals(listOf(7L, 8L, 9L), m.pieces.map { it.seq }); assertNull(m.pieces[2].key); assertEquals("https://a.example/k", m.pieces[0].key!!.url); assertFalse(m.live)
        val d = Dash("""<MPD type="static" mediaPresentationDuration="PT1M1S"><BaseURL>cdn/</BaseURL><Period><AdaptationSet mimeType="video/mp4"><SegmentTemplate timescale="1000" media="${'$'}RepresentationID${'$'}/${'$'}Time${'$'}.m4s" initialization="${'$'}RepresentationID${'$'}/i.mp4"><SegmentTimeline><S t="0" d="4000" r="-1"/><S t="20000" d="1000"/></SegmentTimeline></SegmentTemplate><Representation id="hd" height="720" width="1280" bandwidth="2000000" frameRate="30000/1001"/></AdaptationSet><AdaptationSet mimeType="video/mp4"><ContentProtection/><Representation id="uhd" height="2160" width="3840" bandwidth="9000000"/></AdaptationSet></Period></MPD>""", "https://a.example/v/m.mpd")
        assertEquals(listOf("720p"), d.qualities().map { it.label }); assertEquals(61.0, d.seconds, 0.0)
        assertEquals(listOf("i.mp4", "0.m4s", "4000.m4s", "8000.m4s", "12000.m4s", "16000.m4s", "20000.m4s"), d.pieces("hd").map { it.url.removePrefix("https://a.example/v/cdn/hd/") })
    }
}
