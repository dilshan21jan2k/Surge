package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.grab.PageBrowser
import com.surge.dm.engine.grab.Seen
import com.surge.dm.engine.youtube.Posts
import com.surge.dm.engine.youtube.Posts.Place
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.SiteVideo
import com.surge.dm.engine.youtube.YtDlp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import java.io.File
import java.nio.file.Files

/** A single post of Facebook, Instagram or TikTok: its video or its photos, and nothing else from the page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PostsTest {
    private lateinit var site: TestSite
    private lateinit var yt: FakeYtDlp
    private val dir: File by lazy { Files.createTempDirectory("surge-posts").toFile() }

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = true)
        site = TestSite()
        yt = FakeYtDlp(File(dir, "yt").apply { mkdirs() }).apply { install() }
        YtDlp.releases = site.base + "/release"
        Sites.hosts += "127.0.0.1"
        Posts.facebook = site.base
        Posts.more = mapOf(Regex("/(?:posts|reel)/") to Place.FACEBOOK, Regex("/p/") to Place.INSTAGRAM, Regex("/@[^/]+/") to Place.TIKTOK)
    }

    @After fun tearDown() {
        site.close()
        Sites.hosts -= "127.0.0.1"; Posts.more = emptyMap(); Posts.facebook = "https://www.facebook.com"
        YtDlp.command = null; YtDlp.forget()
        dir.deleteRecursively()
    }

    private fun o(vararg p: Pair<String, Any?>) = JSONObject().apply { p.forEach { (k, v) -> put(k, if (v is List<*>) JSONArray(v) else v) } }
    private fun grab(path: String, browser: PageBrowser? = null): Grab = runBlocking { Grabber(RequestSpec(site.base + path), browser).run().toList().filterIsInstance<GrabResult.Page>().last().grab }
    private fun refusal(path: String, browser: PageBrowser? = null): String = try { grab(path, browser); fail("No refusal"); "" } catch (e: FatalDownloadException) { e.message!! }
    private fun image(w: Int, h: Int, name: String) = o("uri" to "${site.base}/img/$name?stp=dst-jpg_tt6", "width" to w, "height" to h)
    private fun jpeg(name: String, size: Int = 40_000) = site.file("/img/$name", ByteArray(size), "image/jpeg")
    private fun script(j: JSONObject) = "<script type=\"application/json\" data-content-len=\"9\" data-sjs>$j</script>"
    private fun clip(title: String, vararg f: JSONObject) = listOf(o("_type" to "video", "id" to "1", "title" to title, "uploader" to "Harbour Films", "duration" to 8.0).toString(), JSONArray(f.toList()).toString())
    private val files = { arrayOf(siteFormat("hd", site.base + "/hd.mp4"), siteFormat("d1", site.base + "/1080.mp4", "mp4", "https", "height" to 1080, "vcodec" to "avc1", "acodec" to "none"), siteFormat("d2", site.base + "/720.mp4", "mp4", "https", "height" to 720, "vcodec" to "avc1", "acodec" to "none"), siteFormat("a", site.base + "/a.m4a", "m4a", "https", "vcodec" to "none", "acodec" to "mp4a.40.2")) }

    @Test fun addresses() {
        Posts.more = emptyMap()
        for ((u, p) in listOf(
            "https://www.facebook.com/reel/2100492547302010/" to Place.FACEBOOK, "https://www.facebook.com/watch/?v=12" to Place.FACEBOOK, "https://m.facebook.com/watch?ref=x&v=12" to Place.FACEBOOK, "https://www.facebook.com/share/p/1AbC/" to Place.FACEBOOK,
            "https://www.facebook.com/some.page/posts/pfbid0abc" to Place.FACEBOOK, "https://www.facebook.com/some.page/videos/some-name/123456/" to Place.FACEBOOK, "https://www.facebook.com/permalink.php?story_fbid=pfbid0&id=1" to Place.FACEBOOK,
            "https://www.facebook.com/groups/12/permalink/34/" to Place.FACEBOOK, "https://www.facebook.com/photo/?fbid=1&set=a.2" to Place.FACEBOOK, "https://www.facebook.com/photo.php?fbid=1" to Place.FACEBOOK, "https://www.facebook.com/media/set/?set=a.1" to Place.FACEBOOK, "https://fb.watch/abc/" to Place.FACEBOOK,
            "https://www.instagram.com/p/BoHk1haB5tM/?igsh=1" to Place.INSTAGRAM, "https://www.instagram.com/some.one/reel/CDg_6Y1pxWu/" to Place.INSTAGRAM, "https://instagram.com/tv/x1/" to Place.INSTAGRAM,
            "https://www.tiktok.com/@some.one/photo/7240568259186019630?_r=1" to Place.TIKTOK, "https://www.tiktok.com/@some.one/video/7" to Place.TIKTOK, "https://vm.tiktok.com/ZGdh4WUhr/" to Place.TIKTOK, "https://vt.tiktok.com/ZGdh/" to Place.TIKTOK, "https://www.tiktok.com/t/ZT1/" to Place.TIKTOK,
        )) assertEquals(u, p, Posts.place(u))
        // Whole profiles, and other sites: searched as before.
        for (u in listOf("https://www.facebook.com/NASA", "https://www.facebook.com/NASA/photos", "https://www.facebook.com/watch/", "https://www.instagram.com/nasa/", "https://www.tiktok.com/@nasa", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://notfacebook.com/reel/1", "https://vimeo.com/1")) assertNull(u, Posts.place(u))
        assertEquals("https://www.tiktok.com/@a.b/video/72", Posts.video("https://www.tiktok.com/@a.b/photo/72?_r=1&sharer=x#y"))
    }

    @Test fun names() {
        assertEquals("First words", Posts.title("  \n ❤️\nFirst   words \nSecond line", "Somebody"))
        assertEquals("Post by Somebody", Posts.title(" \n", "Somebody")); assertEquals("Post", Posts.title(null, ""))
        val long = Posts.title("Many words make a long name that nobody can read in a list of files on a small screen, so it ends", "")
        assertTrue(long, long.length <= 81 && long.endsWith("…") && long.startsWith("Many words make a long name"))
        assertEquals(81, Posts.title("あ".repeat(200), "").length)
    }

    /** One of the other posts that stand on the same page. */
    private fun stranger() = o("data" to o("recent_posts" to listOf(o("post_id" to "9", "attachments" to listOf(o("styles" to o("attachment" to o("media" to o("__typename" to "Photo", "id" to "900", "photo_image" to image(2048, 2048, "stranger.jpg"))))))))))
    private fun story(attachment: JSONObject, text: String? = "An evening at the harbour\nMore words", more: JSONObject.() -> Unit = {}) = o("require" to listOf(listOf("x", o("result" to o("data" to o("node_v2" to o(
        "post_id" to "55", "attachments" to listOf(o("styles" to o("attachment" to attachment))),
        "comet_sections" to o("content" to o("story" to o("message" to text?.let { o("text" to it) }, "actors" to listOf(o("name" to "Harbour Films"))))),
    ).apply(more)))))))
    private fun photo(id: Int, w: Int = 2048, h: Int = 1530) = o("media" to o("__typename" to "Photo", "id" to "$id", "image" to image(590, 441, "small$id.jpg"), "viewer_image" to image(w, h, "big$id.jpg"), "owner" to o("id" to "1")))

    /** The post's page shows the first five, the album the rest. */
    @Test fun facebookPhotos() {
        jpeg("big3.jpg", 123_456)
        site.page("/posts/1", script(stranger()) + script(story(o("mediaset_token" to "pcb.55", "all_subattachments" to o("count" to 7, "nodes" to (1..5).map { photo(it) })))) + script(stranger()))
        site.page("/media/set/", script(o("data" to o("album" to o("title" to o("text" to "Photos from a post"), "media" to o("edges" to (1..7).map { o("node" to o("__typename" to "Photo", "id" to "$it", "image" to image(960, 717, "album$it.jpg"))) }))))))
        val g = grab("/posts/1")
        assertEquals("An evening at the harbour · Harbour Films", g.title); assertTrue(g.notes.toString(), g.notes.isEmpty())
        assertEquals((1..7).map { "An evening at the harbour ($it).jpg" }, g.files.map { it.name })
        assertEquals((1..5).map { "big$it.jpg" } + listOf("album6.jpg", "album7.jpg"), g.files.map { it.url.substringAfterLast('/').substringBefore('?') })
        assertEquals("small2.jpg", g.files[1].picture!!.substringAfterLast('/').substringBefore('?'))
        assertTrue(g.files.all { it.photo && it.category == Category.IMAGE && it.qualities.isEmpty() }); assertEquals(2048 to 1530, g.files[0].width to g.files[0].height)
        assertEquals(123_456L, g.files[2].size)
        assertTrue("Asked like a browser on a computer", site.hits.first { it.path == "/posts/1" }.headers.let { "Windows" in it["user-agent"]!! && it["sec-fetch-mode"] == "navigate" })
        assertTrue("No need for yt-dlp", yt.calls.isEmpty())
        // The album isn't shown: then it's the five, and a word about it.
        site.page("/media/set/", "<title>Log in</title>")
        grab("/posts/1").let { assertEquals(5, it.files.size); assertTrue(it.notes.single(), "7 photos" in it.notes.single() && "first 5" in it.notes.single()) }
    }

    @Test fun facebookOnePhoto() {
        site.page("/posts/1", script(story(o("media" to o("__typename" to "Photo", "id" to "1", "photo_image" to image(512, 640, "medium.jpg"))), text = null)))
        assertEquals("Photo by Harbour Films.jpg", grab("/posts/1").files.single().name)
        site.page("/media/set/", script(o("data" to o("album" to o("media" to o("edges" to listOf(o("node" to o("__typename" to "Photo", "id" to "1", "image" to image(768, 960, "bigger.jpg")))))))))) // set=pcb.55
        assertTrue("bigger.jpg" in grab("/posts/1").files.single().url); assertTrue(site.hits.any { it.path == "/media/set/?set=pcb.55&type=3" })
        // A post that passes on someone else's.
        site.page("/posts/2", script(story(o("x" to 1)) { put("attachments", JSONArray()); put("attached_story", o("attachments" to listOf(o("styles" to o("attachment" to photo(8)))))) }))
        assertTrue("big8.jpg" in grab("/posts/2").files.single().url)
    }

    @Test fun facebookVideos() {
        yt.on("/watch/?v=77", out = clip("3.7K views · 24 reactions | Night ferry", *files()))
        site.page("/posts/1", "<meta property='og:video' content='/a.mp4'><video src='/b.mp4'></video>" + script(stranger()) + script(story(o("media" to o("__typename" to "Video", "id" to "77")))))
        val g = grab("/posts/1")
        assertEquals("The video and its sound, and nothing else", listOf("Night ferry.mp4" to Category.VIDEO, "Night ferry.m4a" to Category.MUSIC), g.files.map { it.name to it.category })
        assertEquals("Without the same once more under another name", listOf("1080p", "720p"), g.files[0].qualities.map { it.label }); assertTrue(g.files[1].soundOnly)
        // Photos and a video together.
        site.page("/posts/2", script(story(o("all_subattachments" to o("count" to 3, "nodes" to listOf(photo(1), o("media" to o("__typename" to "Video", "id" to "77")), photo(2)))))))
        assertEquals(listOf(Category.VIDEO, Category.MUSIC, Category.IMAGE, Category.IMAGE), grab("/posts/2").files.map { it.category })
        // A link that is always a video is asked for right away.
        yt.on("/reel/5/", out = clip("Crane", *files()))
        site.hits.clear(); assertEquals(2, grab("/reel/5/").files.size); assertTrue(site.hits.none { "/reel/" in it.path })
    }

    /** yt-dlp is lost: the page names the file, too. And if nothing helps, no pile of page parts, but the reason. */
    @Test fun facebookFallback() {
        yt.on("/reel/6/", err = "ERROR: [facebook] 6: Cannot parse data; please report")
        site.page("/reel/6/", "<meta property=\"og:title\" content=\"Low &amp; high tide\" />" + script(o("video" to o("id" to "6", "browser_native_hd_url" to site.base + "/hd.mp4", "browser_native_sd_url" to site.base + "/sd.mp4", "playable_duration_in_ms" to 8000))))
        val g = grab("/reel/6/")
        assertEquals(listOf("Low & high tide.mp4", "Low & high tide.m4a"), g.files.map { it.name }); assertEquals(listOf("HD", "SD"), g.files[0].qualities.map { it.label })

        yt.on("/reel/7/", err = "ERROR: [facebook] 7: Cannot parse data; please report")
        site.page("/reel/7/", "<video src='/b.mp4'></video><a href='/c.mp4'>C</a>"); site.file("/b.mp4", ByteArray(9000), "video/mp4")
        assertTrue("Cannot parse data" in refusal("/reel/7/"))

        // The hidden browser gets further.
        val browser = object : PageBrowser {
            override val userAgent = "B/1"
            override fun cookies(url: String): String? = null
            override fun visit(spec: RequestSpec): Flow<Seen> = flow { emit(Seen.Link(site.base + "/b.mp4", com.surge.dm.engine.grab.Why.MEDIA)); emit(Seen.Html(spec.url, script(story(photo(3))), true)) }
        }
        assertTrue("big3.jpg" in grab("/reel/7/", browser).files.single().url)
    }

    private fun sizes(name: String) = o("candidates" to listOf("", "_s720x720", "_s640x640_sh2.08", "_s240x240").map { o("url" to "${site.base}/img/$name?stp=dst-jpg_e35${it}_tt6", "width" to null) })
    private fun instagram(text: String?, vararg more: Pair<String, Any?>) = script(o("require" to listOf(o("xig_polaris_media" to o("if_not_gated_logged_out" to o("code" to "Abc-1", "user" to o("username" to "harbour.films", "full_name" to "Harbour Films"), "caption" to text?.let { o("text" to it) }, *more))))))

    /** Everything from one question: Instagram soon has enough of more. */
    @Test fun instagram() {
        jpeg("one.jpg"); val dash = """<MPD><Period><AdaptationSet><Representation id="1v" bandwidth="5000000" codecs="avc1.4d401f" mimeType="video/mp4" FBContentLength="5000000" width="720" height="1280" frameRate="15360/512"><BaseURL>${site.base}/v720.mp4?a=1&amp;b=2</BaseURL></Representation>
            <Representation id="2v" bandwidth="900000" codecs="avc1.4d401f" mimeType="video/mp4" FBContentLength="900000" width="360" height="640"><BaseURL>${site.base}/v360.mp4</BaseURL></Representation></AdaptationSet><AdaptationSet><Representation id="3a" bandwidth="68000" codecs="mp4a.40.2" mimeType="audio/mp4" FBContentLength="68000"><BaseURL>${site.base}/a.m4a</BaseURL></Representation></AdaptationSet></Period></MPD>"""
        val photo = { n: String -> o("media_type" to 1, "original_width" to 1080, "original_height" to 1350, "image_versions2" to sizes(n)) }
        val video = arrayOf("media_type" to 2, "original_width" to 720, "original_height" to 1280, "image_versions2" to sizes("v.jpg"), "video_dash_manifest" to dash, "video_versions" to listOf(101, 102).map { o("type" to it, "url" to site.base + "/whole.mp4") })

        site.page("/p/Abc-1/", instagram("Low tide\nmore", *photo("one.jpg").let { p -> p.keys().asSequence().map { it to p.get(it) }.toList().toTypedArray() }))
        grab("/p/Abc-1/").let { g ->
            assertEquals("Low tide · Harbour Films", g.title); val f = g.files.single(); assertEquals("Low tide.jpg", f.name); assertEquals(1080 to 1350, f.width to f.height)
            assertTrue("The original, not a smaller one: ${f.url}", f.url.endsWith("e35_tt6")); assertTrue(f.picture!!, "s640x640" in f.picture!!)
        }
        site.page("/p/Abc-1/", instagram(null, *video))
        grab("/p/Abc-1/").let { g ->
            assertEquals(listOf("Video by Harbour Films.mp4", "Video by Harbour Films.m4a"), g.files.map { it.name }); assertEquals("Video by Harbour Films", g.title)
            assertEquals(listOf("720p", "360p"), g.files[0].qualities.map { it.label })
        }
        site.page("/p/Abc-1/", instagram("Three things", "carousel_media" to listOf(photo("a.jpg"), o(*video), photo("b.jpg"))))
        grab("/p/Abc-1/").let { g ->
            assertEquals(listOf("Three things.mp4", "Three things.m4a", "Three things (1).jpg", "Three things (2).jpg"), g.files.map { it.name })
            assertEquals("The second thing of the post", 2, g.files[0].qualities[0].part)
        }
        assertTrue(yt.calls.isEmpty()); assertEquals(3, site.hits.count { it.path == "/p/Abc-1/" })
        // Asked again later, when its addresses have run out: the same files under the same names.
        fun again(part: Int) = runBlocking { Sites.forget(site.base + "/p/Abc-1/", part); Sites.video(RequestSpec(site.base + "/p/Abc-1/"), part) }
        assertEquals("whole", (again(2) as SiteVideo).pictures[0].id)
        site.page("/p/Abc-1/", instagram("Two photos", "carousel_media" to listOf(photo("a.jpg"), photo("b.jpg"))))
        try { again(0); fail() } catch (e: FatalDownloadException) { assertTrue(e.message, "holds photos" in e.message!!) }
        val f = Posts.representations(dash); assertEquals(listOf("dash-3a", "dash-2v", "dash-1v"), f.map { it.id }); assertEquals(site.base + "/v720.mp4?a=1&b=2", f[2].url); assertEquals(30.0, f[2].fps, 0.01)
        assertTrue(f[0].picture == null && f[0].sound == "mp4a.40.2" && f[0].size == 68000L)
    }

    /** yt-dlp takes a photo for the preview of a video that isn't there. */
    @Test fun instagramFallback() {
        fun item(n: Int, vararg f: JSONObject) = listOf(o("_type" to "video", "id" to "$n", "title" to "Video by harbour", "uploader" to "Harbour Films", "playlist_title" to "Post by harbour", "playlist_index" to n, "playlist_count" to 2,
            "thumbnails" to listOf("_s240x240", "", "_s640x640").map { o("url" to "${site.base}/img/$n.jpg?stp=dst-jpg_e35${it}_tt6") }).toString(), JSONArray(f.toList()).toString())
        yt.on("/p/Abc-2/", "--ignore-no-formats-error", out = item(1) + item(2, siteFormat("2", site.base + "/x.mp4"), siteFormat("dash-1", site.base + "/y.mp4", "mp4", "https", "height" to 1280, "width" to 720)))
        site.page("/p/Abc-2/", "", code = 429)
        val g = grab("/p/Abc-2/")
        assertEquals(listOf("Video by harbour.mp4", "Video by harbour.m4a", "Photo by harbour.jpg"), g.files.map { it.name })
        assertEquals(listOf("720p"), g.files[0].qualities.map { it.label }); assertTrue(g.files[2].url, g.files[2].url.endsWith("e35_tt6")); assertTrue("s640" in g.files[2].picture!!)
        yt.on("/p/Abc-4/", out = item(1).let { (a, b) -> listOf(JSONObject(a).apply { remove("playlist_title"); remove("playlist_index"); remove("playlist_count") }.toString(), b) }); site.page("/p/Abc-4/", "", code = 429)
        grab("/p/Abc-4/?igsh=x").let { assertEquals("Photo by harbour.jpg", it.files.single().name); assertEquals("Photo by harbour · Harbour Films", it.title) }
        assertTrue(site.hits.none { "igsh" in it.path } && yt.calls.none { "igsh" in it })
        // Both turned away: the reason, and a way to try again.
        yt.on("/p/Abc-3/", err = "ERROR: [Instagram] Abc-3: login required, rate-limit reached"); site.page("/p/Abc-3/", "", code = 429)
        try { grab("/p/Abc-3/"); fail() } catch (e: java.io.IOException) { assertTrue(e.message, "too many requests" in e.message!!) }
    }

    /** The same thing twice is one thing to choose. (The list can't show two with the same name, either.) */
    @Test fun doubles() {
        fun photo(n: String) = o("media_type" to 1, "image_versions2" to sizes(n))
        site.page("/p/Abc-5/", instagram("Twice", "carousel_media" to listOf(photo("a.jpg"), photo("b.jpg"), photo("a.jpg"))))
        assertEquals(listOf("Twice (1).jpg", "Twice (2).jpg"), grab("/p/Abc-5/").files.map { it.name })
        yt.on("/list/9", out = listOf(1, 2, 1).flatMapIndexed { i, n -> listOf(o("_type" to "url", "url" to "${site.base}/v/$n", "title" to "Part $n", "playlist_title" to "Harbour", "playlist_index" to i + 1).toString(), "[]") })
        assertEquals(listOf("Part 1.mp4", "Part 2.mp4"), grab("/list/9").files.map { it.name })
    }

    /** Ten photos that start at the same moment, and the folder isn't there yet. */
    @Test fun oneFolderForAll() {
        val top = Files.createTempDirectory("surge-folder").toFile()
        try {
            repeat(100) { n ->
                val dir = File(top, "$n/Download/Surge"); val go = java.util.concurrent.CountDownLatch(1)
                val all = List(10) { java.util.concurrent.CompletableFuture.supplyAsync { go.await(); com.surge.dm.util.Storage.folder(dir) } }
                go.countDown(); assertTrue(all.all { it.get() })
            }
            val file = File(top, "file").apply { writeText("x") }
            assertFalse(com.surge.dm.util.Storage.folder(file)); assertFalse(com.surge.dm.util.Storage.folder(File(file, "in")))
        } finally { top.deleteRecursively() }
    }

    private fun tiktok(vararg more: Pair<String, Any?>, status: Int = 0) = "<script id=\"__UNIVERSAL_DATA_FOR_REHYDRATION__\" type=\"application/json\">" +
        o("__DEFAULT_SCOPE__" to o("webapp.video-detail" to o("statusCode" to status, "itemInfo" to if (more.isEmpty()) null else o("itemStruct" to o("desc" to "Low tide #sea", "author" to o("uniqueId" to "harbour", "nickname" to "Harbour"), *more))))) + "</script>"
    private fun shot(n: Int) = o("imageURL" to o("urlList" to listOf("${site.base}/img/$n~tplv-photomode-image.webp?x=1", "${site.base}/img/$n~tplv-photomode-image.jpeg?x=1")), "imageWidth" to 1080, "imageHeight" to 1440)

    @Test fun tiktok() {
        val music = o("playUrl" to site.base + "/sound?mime_type=audio_mpeg", "duration" to 29, "title" to "original sound")
        site.page("/@harbour/video/72", tiktok("imagePost" to o("images" to (1..3).map { shot(it) }), "music" to music, "video" to o("duration" to 0)))
        for (path in listOf("/@harbour/photo/72?_r=1&sharer=me", "/@harbour/video/72")) {
            // By its link it could be a video; yt-dlp only finds the sound then.
            yt.on("/video/72", out = listOf(o("_type" to "video", "id" to "72", "title" to "Low tide #sea", "uploader" to "harbour", "duration" to 29).toString(), JSONArray(listOf(siteFormat("audio", site.base + "/sound", "mp3", "https", "vcodec" to "none", "acodec" to "mp3"))).toString()))
            val g = grab(path)
            assertEquals("Low tide #sea · Harbour", g.title)
            assertEquals(listOf("Low tide #sea.mp3") + (1..3).map { "Low tide #sea ($it).jpg" }, g.files.map { it.name }); assertTrue(g.files[0].soundOnly); assertTrue(g.files.drop(1).all { it.photo && it.url.contains(".jpeg?") })
        }
        assertTrue("Nobody learns who shared it", site.hits.none { "sharer" in it.path })
        yt.on("/@harbour/video/73", out = clip("Crane", siteFormat("download", site.base + "/mark.mp4"), *files()))
        grab("/@harbour/video/73").files.let { f -> assertEquals(listOf("Crane.mp4", "Crane.m4a"), f.map { it.name }); assertEquals(listOf("1080p", "720p"), f[0].qualities.map { it.label }) }
        // yt-dlp is lost: what the page says.
        yt.on("/@harbour/video/74", err = "ERROR: [TikTok] 74: Unable to extract something")
        site.page("/@harbour/video/74", tiktok("video" to o("duration" to 11, "width" to 576, "height" to 1024, "cover" to site.base + "/img/c.jpg", "playAddr" to site.base + "/play.mp4", "bitrateInfo" to listOf(o("GearName" to "high", "Bitrate" to 900, "PlayAddr" to o("UrlList" to listOf(site.base + "/high.mp4"), "Width" to 1080, "Height" to 1920, "DataSize" to 5000))))))
        assertEquals(listOf("1080p", "576p"), grab("/@harbour/video/74").files[0].qualities.map { it.label })
        yt.on("/@harbour/video/75", err = "ERROR: [TikTok] 75: Unable to extract something"); site.page("/@harbour/video/75", tiktok(status = 10216))
        assertEquals("This post is private.", refusal("/@harbour/photo/75"))
    }

    /** "Which number belongs to this checksum?" */
    @Test fun sum() {
        fun b(x: ByteArray) = java.util.Base64.getEncoder().encodeToString(x)
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest("start4321".toByteArray())
        val q = b(o("v" to o("a" to b("start".toByteArray()), "b" to 1, "c" to b(sum)), "s" to "x/y").toString().toByteArray()).trimEnd('=')
        val html = "Please wait...<p id=\"cs\" class=\"$q\"></p><p id=\"wci\" class=\"_wafchallengeid\"></p><p id=\"rci\" class=\"waforiginalreid\"></p><p id=\"rs\" class=\"r1\"></p>"
        val cookies = Posts.solve(html)!!.split("; ")
        assertEquals("waforiginalreid=r1", cookies[1])
        val a = JSONObject(String(java.util.Base64.getDecoder().decode(cookies[0].removePrefix("_wafchallengeid="))))
        assertEquals("4321", String(java.util.Base64.getDecoder().decode(a.getString("d")))); assertEquals("x/y", a.getString("s"))
        assertNull(Posts.solve("<html>An ordinary page</html>"))
    }

    @Test fun refusals() {
        site.page("/posts/1", "", code = 302, headers = mapOf("Location" to "/login/?next=x")); site.page("/login/", "<title>Log in</title>")
        yt.on("/posts/1", err = "ERROR: [facebook] 1: Cannot parse data")
        assertTrue("signed in" in refusal("/posts/1"))
        site.page("/posts/2", script(story(o("media" to o("__typename" to "GenericAttachmentMedia", "id" to "1", "large_share_image" to image(500, 261, "link.jpg"))))))
        yt.on("/posts/2", err = "ERROR: [facebook] 2: Cannot parse data")
        assertEquals("There is no video or photo in this post that can be saved.", refusal("/posts/2"))
    }
}
