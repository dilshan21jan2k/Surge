package com.surge.dm

import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasContentDescription
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
import com.surge.dm.engine.youtube.Posts
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.theme.SurgeTheme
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Preview pictures: where they come from, where they are kept, and how they look. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ThumbsTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val shots = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val dir: File by lazy { Files.createTempDirectory("surge-thumbs").toFile() }
    private lateinit var site: TestSite
    private lateinit var yt: FakeYtDlp
    private val names = listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album", "tall")
    private fun jpg(n: String) = File(TestSite.STREAMS.parentFile, "pictures/$n.jpg").readBytes()
    private val kept get() = File(RuntimeEnvironment.getApplication().filesDir, "thumbs")

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = false)
        ShadowStatFs.registerStats(dir, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.dynamicColor.set(false); Prefs.autoRetry.set(false); Prefs.retries.set(1); Prefs.maxConcurrent.set(3); Prefs.speedLimitKb.set(0); Prefs.downloadDir.set(dir.path)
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
        Thumbs.init(RuntimeEnvironment.getApplication())
        assertTrue(waitUntil { !File(kept, "503").exists() }); assertTrue(File(kept, "502").exists())
        // One chosen in the add window is there at once.
        val f = GrabFile(site.base + "/v.mp4", "v.mp4", Category.VIDEO, picture = site.base + "/p/crane.jpg"); of(f)
        val id = DownloadEngine.addHttp(RequestSpec(f.url), "v.mp4", dir.path, 2, null, startNow = false, picture = f.picture)
        Thumbs.keep(id, f)
        assertNotNull(Thumbs.ready(id)); assertTrue(waitUntil { File(kept, "$id").length() > 0 })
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
        val black = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLACK) }
        assertTrue(Thumbs.dull(black)); assertFalse(Thumbs.dull(of(GrabFile(site.base + "/p/ferry.jpg", "f.jpg", Category.IMAGE, 9_000))!!))
    }

    /** From the link to the finished file. A broken download shows nothing, and a complete picture itself. */
    @Test fun whileDownloading() {
        val id = DownloadEngine.addHttp(RequestSpec(site.base + "/p/album.jpg"), "album.jpg", dir.path + "/out", 2, "image/jpeg")
        assertTrue(waitUntil { DownloadStore.get(id)!!.status == Status.COMPLETED })
        assertTrue(waitUntil { Thumbs.ready(id) != null }); assertEquals(400, Thumbs.ready(id)!!.width)
        assertTrue(waitUntil { Thumbs.changes.value[id] == 1 })
    }

    // ── The original, for the details ──

    private fun big(w: Int, h: Int, of: String): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        val b = android.graphics.BitmapFactory.decodeByteArray(jpg(of), 0, jpg(of).size)
        Bitmap.createScaledBitmap(b, w, h, true).compress(Bitmap.CompressFormat.JPEG, 90, out)
    }.toByteArray()
    private fun full(i: DownloadItem) = runBlocking { Thumbs.full(i) }

    @Test fun originalOfYouTube() {
        YouTube.previews = site.base + "/vi"
        try {
            site.file("/vi/AAAAAAAAAAA/hq720.jpg", big(1280, 720, "harbour"), "image/jpeg")
            site.file("/vi/BBBBBBBBBBB/maxresdefault.jpg", big(2560, 1440, "harbour"), "image/jpeg"); site.file("/vi/BBBBBBBBBBB/hq720.jpg", big(1280, 720, "harbour"), "image/jpeg")
            site.file("/vi/BBBBBBBBBBB/mqdefault.jpg", big(320, 180, "harbour"), "image/jpeg")
            fun yt(n: Long, id: String) = put(item(n, "v.mp4").copy(url = YouTube.watch(id), picture = YouTube.preview(id)))
            val a = yt(601, "AAAAAAAAAAA"); val b = yt(602, "BBBBBBBBBBB"); val old = yt(603, "CCCCCCCCCCC")
            // An old video: only a 4:3 picture, with black bars around the wide video.
            val framed = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).also { f -> f.eraseColor(android.graphics.Color.BLACK); android.graphics.Canvas(f).drawBitmap(big(640, 360, "harbour").let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }, 0f, 60f, null) }
            site.file("/vi/CCCCCCCCCCC/sddefault.jpg", java.io.ByteArrayOutputStream().also { framed.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray(), "image/jpeg")
            repeat(2) { full(old)!!.let { assertEquals(640, it.width); assertEquals("without the bars", 360, it.height) }; Thumbs.forget() }
            val whole = Bitmap.createScaledBitmap(framed, 640, 480, true).also { it.eraseColor(android.graphics.Color.GRAY) }
            assertEquals("a real 4:3 picture stays", 480, Thumbs.unframed(whole).height)
            assertEquals("Not every video has the biggest", 1280, full(a)!!.width)
            assertEquals("More than a screen can show isn't kept in memory", 1920, full(b)!!.width)
            assertEquals("The list stays with the small one", 320, of(b)!!.width)
            // It's kept as it came, and isn't fetched again, even after a restart without a connection.
            val asked = site.hits.size
            assertTrue(kept.listFiles()!!.single { it.name.startsWith("602.") }.readBytes().contentEquals(big(2560, 1440, "harbour")))
            full(b); Thumbs.forget(); assertEquals(1920, full(b)!!.width)
            assertEquals(asked, site.hits.size)
            DownloadEngine.delete(602, deleteFile = false)
            assertTrue(waitUntil { kept.listFiles()!!.none { it.name.startsWith("602") } }); assertNull(Thumbs.readyFull(b))
        } finally { YouTube.previews = "http://127.0.0.1:9/vi" }
    }

    @Test fun originalOfOthers() {
        site.file("/o/poster.jpg", big(1600, 900, "ferry"), "image/jpeg"); site.file("/o/cover.jpg", big(1500, 1500, "album"), "image/jpeg")
        // A site's preview and its original; an ordinary page's picture is the original itself.
        assertEquals(1600, full(put(item(611, "a.mp4", "ferry").copy(art = site.base + "/o/poster.jpg")))!!.width)
        assertEquals(1500, full(put(item(612, "a.m4a", "tide").copy(art = site.base + "/o/cover.jpg")))!!.width)
        val plain = put(item(613, "b.mp4", "ferry")); val here = android.graphics.BitmapFactory.decodeByteArray(jpg("ferry"), 0, jpg("ferry").size).width
        assertEquals(here, full(plain)!!.width)
        // The site's best picture became known later.
        assertEquals(1600, full(plain.copy(art = site.base + "/o/poster.jpg").also { DownloadStore.update(613) { _ -> it } })!!.width)
        assertEquals("the older one is gone", 1, kept.listFiles()!!.count { it.name.startsWith("613.") })
        // Not reachable now, but later.
        val later = put(item(614, "c.mp4").copy(picture = site.base + "/o/later.jpg"))
        assertNull(full(later)); site.file("/o/later.jpg", big(1280, 720, "ferry"), "image/jpeg"); assertEquals(1280, full(later)!!.width)
        // The best one didn't come because of the connection: the smaller one will do, but the next time it's tried again.
        site.file("/o/busy.jpg", ByteArray(0), "image/jpeg", code = 503)
        val busy = put(item(617, "f.mp4", "ferry").copy(art = site.base + "/o/busy.jpg")); assertEquals(here, full(busy)!!.width)
        assertTrue(kept.listFiles()!!.none { it.name.startsWith("617.") })
        Thumbs.forget(); site.file("/o/busy.jpg", big(1280, 720, "ferry"), "image/jpeg"); assertEquals(1280, full(busy)!!.width)
        assertNull("Nothing to show big", full(put(item(615, "d.zip", "ferry"))))
        // A finished picture shows itself, and one that is still arriving its preview.
        File(dir, "e.jpg").writeBytes(big(2400, 1350, "crane"))
        val photo = put(item(616, "e.jpg", "tide")); assertNull(full(photo)); assertEquals(1920, full(photo.copy(status = Status.COMPLETED))!!.width)
        assertEquals(i(611).art, DownloadItem.fromJson(i(611).toJson()).art)
    }
    private fun i(id: Long) = DownloadStore.get(id)!!

    // ── Saving it ──

    private fun export(i: DownloadItem) = runBlocking { Thumbs.export(i) }
    private fun pictures() = dir.walkTopDown().filter { it.isFile && it.extension in setOf("jpg", "png", "webp", "tmp") }.map { it.name }.sorted().toList()

    @Test fun savedAsTheSiteSentIt() {
        val huge = big(3000, 3000, "album"); site.file("/o/huge.jpg", huge, "image/jpeg")
        val song = put(item(621, "Slow Light - Circles (feat. Ada).mp3").copy(art = site.base + "/o/huge.jpg"))
        val f = export(song)!!
        assertEquals("Slow Light - Circles (feat. Ada).jpg", f.name); assertEquals(song.dir, f.parent)
        assertTrue("not made smaller, not packed again", f.readBytes().contentEquals(huge))
        val asked = site.hits.size
        assertEquals("the same one again", f, export(song)); assertEquals("without asking the site again", asked, site.hits.size)
        assertEquals(listOf(f.name), pictures())
        // Something else has that name.
        f.writeText("mine"); assertEquals("Slow Light - Circles (feat. Ada) (1).jpg", export(song)!!.name); assertEquals("mine", f.readText())
        // The download goes, its picture stays.
        DownloadEngine.delete(621, deleteFile = true); Thread.sleep(300); assertEquals(2, pictures().size)
    }

    @Test fun savedInOtherWays() {
        val png = java.io.ByteArrayOutputStream().also { full(put(item(630, "x.mp4", "ferry")))!!.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        site.file("/o/cover", png, "image/png")
        assertEquals("Vol. 2.png", export(put(item(622, "Vol. 2").copy(kind = Kind.STREAM, mimeType = "video/mp4", art = site.base + "/o/cover")))!!.name)
        assertEquals("A film.png", export(put(item(623, "A film.mp4").copy(art = site.base + "/o/cover")))!!.name)
        // Black bars go, as on the screen.
        YouTube.previews = site.base + "/vi"
        val framed = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).also { f -> f.eraseColor(android.graphics.Color.BLACK); android.graphics.Canvas(f).drawBitmap(big(640, 360, "harbour").let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }, 0f, 60f, null) }
        site.file("/vi/DDDDDDDDDDD/sddefault.jpg", java.io.ByteArrayOutputStream().also { framed.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray(), "image/jpeg")
        val old = export(put(item(624, "Old.mp4").copy(url = YouTube.watch("DDDDDDDDDDD"), picture = YouTube.preview("DDDDDDDDDDD"))))!!
        YouTube.previews = "http://127.0.0.1:9/vi"
        android.graphics.BitmapFactory.decodeFile(old.path).let { assertEquals(640, it.width); assertEquals(360, it.height) }
        assertNull("no picture", export(put(item(625, "none.mp4"))))
        // A folder that can't be written to.
        File(dir, "file").writeText("x")
        assertTrue(runCatching { export(put(item(626, "b.mp4", "ferry").copy(dir = dir.path + "/file/sub"))) }.exceptionOrNull() is java.io.IOException)
        assertTrue(pictures().none { it.endsWith("tmp") })
        for ((head, kind) in listOf("\u0000PNG" to "png", "GIF89a" to "gif", "RIFF1234WEBPVP8" to "webp", "\u0000\u0000\u0000\u0001ftypavif" to "avif", "" to "jpg", "?" to "jpg")) assertEquals(kind, Thumbs.kindOf(head.toByteArray(Charsets.ISO_8859_1)))
    }

    @Test fun downloadButton() {
        sharp("57-sharp-song", "Circles - Slow Light.mp3", 1500, 1500, "album", "https://music.youtube.com/watch?v=AAAAAAAAAAA")
        fun there(what: String) = rule.onAllNodes(hasContentDescription(what)).fetchSemanticsNodes().isNotEmpty()
        val picture = rule.onNodeWithContentDescription("Picture")
        assertFalse("only after a tap", there("Download album art"))
        picture.performClick(); settle(3); save("60-sharp-buttons"); assertTrue(there("Download album art"))
        picture.performClick(); settle(3); assertFalse("the next tap", there("Download album art"))
        picture.performClick(); settle(3)
        rule.onNodeWithContentDescription("Download album art").performClick()
        until { there("The album art is saved") }; save("60-sharp-saved")
        assertTrue(File(dir, "Circles - Slow Light.jpg").readBytes().contentEquals(big(1500, 1500, "album")))
        assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().startsWith("Saved in "))
        rule.onNodeWithContentDescription("The album art is saved").performClick(); settle(3); assertEquals("no second one", 1, pictures().size)
        settle(40); assertFalse("it goes by itself", there("The album art is saved"))
    }

    /** Enlarged as long as the finger is on it, and only then. */
    @Test fun heldPicture() {
        sharp("57-sharp-song", "Circles - Slow Light.mp3", 1500, 1500, "album", "https://music.youtube.com/watch?v=AAAAAAAAAAA")
        fun there(what: String) = rule.onAllNodes(hasContentDescription(what)).fetchSemanticsNodes().isNotEmpty()
        fun look() = rule.onRoot().captureToImage().asAndroidBitmap()
        val picture = rule.onNodeWithContentDescription("Picture"); val before = look(); val top = picture.fetchSemanticsNode().positionInRoot
        picture.performTouchInput { down(center) }; settle(1); assertFalse("a touch alone isn't holding", there("Picture, enlarged"))
        settle(5); assertTrue(there("Picture, enlarged")); assertFalse("no button", there("Download album art")); save("61-held"); assertFalse(look().sameAs(before))
        picture.performTouchInput { moveTo(center + Offset(-250f, -200f)) }; settle(3); val first = look(); save("62-held-moved")
        picture.performTouchInput { moveTo(center + Offset(250f, 300f)) }; settle(3); assertFalse("shows another part", look().sameAs(first)); save("63-held-moved")
        picture.performTouchInput { up() }; settle(4)
        assertFalse(there("Picture, enlarged")); assertFalse("letting go is no tap", there("Download album art"))
        assertEquals("the page hasn't been scrolled", top, picture.fetchSemanticsNode().positionInRoot); until { look().sameAs(before) } // once the touch has faded
        // A swipe over the picture still scrolls the page.
        picture.performTouchInput { swipe(center, center - Offset(0f, 250f), 100) }; settle(4)
        assertFalse(there("Picture, enlarged")); assertTrue(picture.fetchSemanticsNode().positionInRoot.y < top.y - 100)
        // A gesture that Android takes away ends it too.
        picture.performTouchInput { down(center) }; settle(5); assertTrue(there("Picture, enlarged"))
        picture.performTouchInput { cancel() }; settle(4); assertFalse(there("Picture, enlarged"))
        // A screen reader has no finger to hold: it stays until a tap.
        picture.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick); settle(4); assertTrue(there("Picture, enlarged"))
        rule.onRoot().performTouchInput { click(center) }; settle(4); assertFalse(there("Picture, enlarged"))
    }
    @Test fun heldFilm() {
        sharp("58-sharp-film", "The Harbour at Dawn.mp4", 1920, 1080, "harbour", "https://www.youtube.com/watch?v=AAAAAAAAAAA")
        rule.onNodeWithContentDescription("Picture").performTouchInput { down(center) }; settle(6); save("64-held-film")
        rule.onNodeWithContentDescription("Picture").performTouchInput { up() }
    }

    @Test fun enlargedPlace() {
        val screen = Size(1000f, 2000f)
        fun go(w: Float, h: Float, place: Rect, fx: Float, fy: Float) = com.surge.dm.ui.enlarged(place, Size(w, h), screen, Offset(place.left + place.width * fx, place.top + place.height * fy))
        val cover = Rect(50f, 300f, 950f, 1200f)
        for (x in listOf(-0.5f, 0f, 0.3f, 1f, 1.7f)) for (y in listOf(-0.5f, 0f, 0.5f, 1f, 3f)) {
            val e = go(1500f, 1500f, cover, x, y); val film = go(1920f, 1080f, Rect(50f, 300f, 950f, 806f), x, y); val tall = go(1080f, 1920f, Rect(300f, 300f, 700f, 1011f), x, y)
            assertTrue("$e", e.width > 1.9f * 900 && e.left <= 0.01f && e.right >= 999.9f)
            assertTrue("$film", film.width > 1.9f * 900 && film.left <= 0.01f && film.right >= 999.9f)
            for (p in listOf(e, film, tall)) assertTrue("$p", p.height > 2000 || (p.top >= -0.01f && p.bottom <= 2000.01f))
            assertTrue("$tall", tall.width >= 2 * 400f)
        }
        // The corner that is held is on the screen.
        assertEquals(0f, go(1500f, 1500f, Rect(0f, 300f, 1000f, 1300f), 0f, 0f).left, 0.5f); assertEquals(1000f, go(1500f, 1500f, Rect(0f, 300f, 1000f, 1300f), 1f, 1f).right, 0.5f)
    }

    @Test fun addressesOfOriginals() {
        val google = "https://yt3.googleusercontent.com/eC9DfRcYSk4FE-fv=w226-h226-l90-rj"
        assertEquals(listOf("https://yt3.googleusercontent.com/eC9DfRcYSk4FE-fv=w2000-h2000-l90-rj", google), Thumbs.bigger(google))
        val h = "15ebbedaacef61af244262a8"; val spotify = "https://image-cdn-fa.spotifycdn.com/image/ab67616d00001e02$h"
        assertEquals(listOf("82c1", "b273", "1e02").map { "https://image-cdn-fa.spotifycdn.com/image/ab67616d0000$it$h" }, Thumbs.bigger(spotify))
        assertEquals(listOf("https://a.example/x.jpg"), Thumbs.bigger("https://a.example/x.jpg"))
        // A song from a list of YouTube Music: the album's cover before the video's preview.
        val song = item(1, "s.m4a").copy(url = "https://music.youtube.com/watch?v=AAAAAAAAAAA", picture = YouTube.preview("AAAAAAAAAAA"), art = google)
        assertEquals(listOf(Thumbs.bigger(google)[0], google) + YouTube.originals("AAAAAAAAAAA") + YouTube.preview("AAAAAAAAAAA"), Thumbs.originals(song))
        assertEquals(YouTube.originals("AAAAAAAAAAA") + YouTube.preview("AAAAAAAAAAA"), Thumbs.originals(item(2, "s.mp4").copy(url = "https://youtu.be/AAAAAAAAAAA")))
        assertTrue(Thumbs.originals(item(3, "s.mp4")).isEmpty())
    }

    // ── How it looks ──

    private fun save(name: String, root: Int = 0) {
        val bmp = (if (root == 0) rule.onRoot() else rule.onAllNodes(isRoot())[root]).captureToImage().asAndroidBitmap()
        File(shots, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun settle(n: Int = 10) = repeat(n) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(25) }
    private fun until(check: () -> Boolean) { if (!waitUntil { settle(1); check() }) { save("fail"); throw AssertionError("Not there in time") } }

    private fun seed() {
        val mb = 1024L * 1024
        fun add(i: DownloadItem, art: String?) { put(i.copy(picture = art?.let { site.base + "/p/$it.jpg" })) }
        add(item(901, "Night ferry.mp4", status = Status.DOWNLOADING).copy(totalBytes = 212 * mb, downloadedBytes = 131 * mb, speed = 6_400_000, resumable = true, activeMs = 21_000, segments = List(4) { Segment(it * 53 * mb, (it + 1) * 53 * mb - 1, (33 - it) * mb) }), "ferry")
        add(item(902, "Low tide (evening walk).mp4", status = Status.DOWNLOADING).copy(totalBytes = 96 * mb, downloadedBytes = 22 * mb, speed = 3_100_000, resumable = true, activeMs = 8_000), "tide")
        add(item(903, "Circles - Slow Light.mp3", status = Status.COMPLETED).copy(totalBytes = 9 * mb, downloadedBytes = 9 * mb, completedAt = System.currentTimeMillis() - 900_000), "album")
        add(item(904, "The Harbour at Dawn.mp4", status = Status.COMPLETED).copy(totalBytes = 340 * mb, downloadedBytes = 340 * mb, completedAt = System.currentTimeMillis() - 4_000_000, activeMs = 61_000), "harbour")
        add(item(905, "field-recordings.zip", status = Status.COMPLETED).copy(totalBytes = 58 * mb, downloadedBytes = 58 * mb, completedAt = System.currentTimeMillis() - 7_000_000), null)
        add(item(906, "Forest poster.jpg", status = Status.FAILED).copy(error = "The server refused access (403 Forbidden)."), "forest")
    }

    private fun home(name: String) {
        seed(); rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        until { listOf(901L, 902, 903, 904).all { Thumbs.ready(it) != null } }; settle(); save(name)
    }
    @Config(qualifiers = "w412dp-h1000dp-xhdpi") @Test fun homeList() = home("50-thumbs-home")
    @Config(qualifiers = "w412dp-h1000dp-xhdpi") @Test fun homeDark() { Prefs.theme.set(2); try { home("51-thumbs-home-dark") } finally { Prefs.theme.set(0) } }

    /** The sign of the kind sticks out of the picture a little. In rows of finished files its lower end was cut off. */
    @Config(qualifiers = "w412dp-h1000dp-xhdpi") @Test fun signIsWhole() {
        home("50-thumbs-home")
        val all = rule.onRoot().captureToImage().asAndroidBitmap()
        val done = DownloadStore.items.value.filter { it.status == Status.COMPLETED && it.category != Category.APP && Thumbs.ready(it.id) != null }
        assertTrue(done.isNotEmpty())
        for (item in done) {
            val card = rule.onNodeWithText(item.fileName).fetchSemanticsNode().boundsInRoot
            fun at(x: Float, y: Float) = "%08x".format(all.getPixel((card.left + 2 * (16 + x)).toInt(), (card.top + 2 * (16 + y)).toInt()))
            val middle = 56 - 52 * 0.21f
            val sign = at(56 - 52 * 0.42f + 1.5f, middle)
            assertEquals("right of ${item.fileName}", sign, at(54.5f, middle)); assertEquals("under ${item.fileName}", sign, at(middle, 54.5f))
        }
    }

    @Test fun details() {
        seed(); rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { DetailScreen(901, {}) } }
        until { Thumbs.ready(901) != null }; settle(); save("52-thumbs-detail")
    }

    /** Album covers in the middle, upright videos as high as a cover, and everything as sharp as the site has it. */
    private fun sharp(name: String, file: String, w: Int, h: Int, art: String, page: String) {
        seed(); rule.mainClock.autoAdvance = false
        site.file("/o/big.jpg", big(w, h, art), "image/jpeg")
        put(item(910, file, art, status = Status.COMPLETED).copy(url = page, art = site.base + "/o/big.jpg", totalBytes = 9_437_184, downloadedBytes = 9_437_184, completedAt = System.currentTimeMillis() - 900_000))
        rule.setContent { SurgeTheme { DetailScreen(910, {}) } }
        until { Thumbs.readyFull(DownloadStore.get(910)!!)?.width == w }; settle(); save(name)
    }
    @Test fun detailsOfSong() = sharp("57-sharp-song", "Circles - Slow Light.mp3", 1500, 1500, "album", "https://music.youtube.com/watch?v=AAAAAAAAAAA")
    @Test fun detailsOfFilm() = sharp("58-sharp-film", "The Harbour at Dawn.mp4", 1280, 720, "harbour", "https://vimeo.com/76979871")
    @Test fun detailsUpright() = sharp("59-sharp-upright", "Walk in the forest.mp4", 1080, 1920, "tall", "https://vimeo.com/76979872")
    @Config(qualifiers = "w800dp-h1000dp-hdpi") @Test fun detailsOnTablet() = sharp("59-sharp-tablet", "Circles - Slow Light.mp3", 1500, 1500, "album", "https://music.youtube.com/watch?v=AAAAAAAAAAA")

    private fun open(path: String, waitFor: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { AddDownloadSheet(AddRequest(url = site.base + path), {}, preview = true) } }
        until { rule.onAllNodesWithText(waitFor).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun siteVideo() {
        val a = JSONObject().put("_type", "video").put("title", "Night ferry, last trip of the year").put("uploader", "Harbour Films").put("duration", 94).put("thumbnail", site.base + "/p/ferry.jpg")
        yt.on("/v/1", out = listOf(a.toString(), JSONArray(listOf(360 to 9, 720 to 31, 1080 to 64).map { (h, mb) -> siteFormat("http-${h}p", site.base + "/v$h.mp4", "mp4", "https", "height" to h, "filesize" to mb * 1_048_576L, "vcodec" to "avc1", "acodec" to "mp4a") }).toString()))
        open("/v/1", "1 video found")
        until { Thumbs.ready(DownloadStore.items.value.firstOrNull()?.id ?: -1) == null && site.hits.any { it.path == "/p/ferry.jpg" } }; settle(); save("53-thumbs-site")
        rule.onNodeWithText("Download").performClick(); until { DownloadStore.items.value.size == 1 }
        val i = DownloadStore.items.value.single()
        assertEquals(Kind.STREAM, i.kind); assertEquals(site.base + "/p/ferry.jpg", i.picture); assertEquals(1080, i.stream!!.height); assertNotNull(Thumbs.ready(i.id))
        assertEquals("Night ferry, last trip of the year.mp4", i.fileName)
    }

    /** A post with photos: they stand there as pictures to choose from. */
    private fun post(names: List<String>, video: Boolean = false, text: String = "An evening at the harbour", look: (List<String>) -> Unit) {
        Posts.more = mapOf(Regex("/posts/") to Posts.Place.FACEBOOK); Posts.facebook = site.base
        val sizes = listOf(2048 to 1530, 2048 to 1352, 1738 to 2048, 1080 to 1350, 960 to 960)
        val nodes = names.mapIndexed { i, n -> JSONObject().put("media", JSONObject().put("__typename", "Photo").put("id", "10$i").put("viewer_image", JSONObject().put("uri", site.base + "/p/$n.jpg").put("width", sizes[i % 5].first).put("height", sizes[i % 5].second))) } +
            if (video) listOf(JSONObject().put("media", JSONObject().put("__typename", "Video").put("id", "77"))) else emptyList()
        if (video) yt.on("/watch/?v=77", out = listOf(JSONObject().put("_type", "video").put("title", "Night ferry leaves the harbour").put("uploader", "Harbour Films").put("duration", 94).put("thumbnail", site.base + "/p/ferry.jpg").toString(),
            JSONArray(listOf(360 to 9, 720 to 31, 1080 to 64).map { (h, mb) -> siteFormat("http-${h}p", site.base + "/v$h.mp4", "mp4", "https", "height" to h, "filesize" to mb * 1_048_576L, "vcodec" to "avc1", "acodec" to "mp4a") }).toString()))
        val style = if (nodes.size == 1) nodes[0] else JSONObject().put("all_subattachments", JSONObject().put("count", nodes.size).put("nodes", JSONArray(nodes)))
        val story = JSONObject().put("post_id", "5").put("attachments", JSONArray().put(JSONObject().put("styles", JSONObject().put("attachment", style))))
            .put("comet_sections", JSONObject().put("content", JSONObject().put("story", JSONObject().put("message", JSONObject().put("text", text)).put("actors", JSONArray().put(JSONObject().put("name", "Harbour Films"))))))
        site.page("/posts/1", "<title>Facebook</title><script type=\"application/json\" data-sjs>${JSONObject().put("data", JSONObject().put("node", story))}</script>")
        try { look(names) } finally { Posts.more = emptyMap(); Posts.facebook = "https://www.facebook.com" }
    }
    private fun photo(n: Int) = rule.onNode(androidx.compose.ui.test.hasContentDescription("Photo $n,", substring = true))

    @Config(qualifiers = "w412dp-h1000dp-xhdpi") @Test fun photos() = post(listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album")) { names ->
        open("/posts/1", "7 photos found")
        rule.onNodeWithText("Choose photos").assertExists()
        until { names.all { n -> site.hits.any { it.path == "/p/$n.jpg" } } }; settle()
        photo(2).performClick(); photo(3).performClick(); settle(); save("60-post-photos")
        rule.onNodeWithText("Select all").performClick(); settle(); rule.onNodeWithText("Download 7 photos").assertExists()
        rule.onNodeWithText("Clear").performClick(); settle(); photo(3).performClick(); photo(6).performClick(); settle()
        rule.onNodeWithText("Download 2 photos").performClick(); until { DownloadStore.items.value.size == 2 }
        val all = DownloadStore.items.value.sortedBy { it.id }
        assertEquals(listOf("An evening at the harbour (3).jpg", "An evening at the harbour (6).jpg"), all.map { it.fileName }); assertTrue(all.all { it.kind == Kind.HTTP && it.category == Category.IMAGE })
    }
    @Config(qualifiers = "w412dp-h1000dp-xhdpi") @Test fun photosAndVideo() = post(listOf("harbour", "crane", "storm", "tide"), video = true) {
        Prefs.theme.set(2)
        try {
            open("/posts/1", "1 video and 4 photos found"); settle()
            rule.onNodeWithText("Audio only").assertExists()
            rule.onNodeWithText("Night ferry leaves the harbour.mp4").performClick(); photo(1).performClick(); settle(); save("61-post-mixed")
            rule.onNodeWithText("Photos 4").assertExists(); rule.onNodeWithText("Download 2 files").assertExists()
        } finally { Prefs.theme.set(0) }
    }
    @Config(qualifiers = "w360dp-h740dp-xhdpi") @Test fun narrowPhone() = post(List(24) { "harbour.jpg?n=$it&x=" }) {
        open("/posts/1", "24 photos found"); rule.onNodeWithText("Select all").performClick(); settle(); save("63-post-narrow")
        val words = rule.onNodeWithText("Download 24 photos", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("In one line: ${words.size}", words.size.height < 30 * 2)
    }
    @Test fun onePhoto() = post(listOf("harbour")) {
        open("/posts/1", "1 photo found"); settle(); save("62-post-one-photo")
        rule.onNodeWithText("Select all").assertDoesNotExist()
        rule.onNodeWithText("Download").performClick(); until { DownloadStore.items.value.size == 1 } // ticked already
        assertEquals("An evening at the harbour.jpg", DownloadStore.items.value.single().fileName)
    }

    @Config(qualifiers = "w412dp-h1200dp-xhdpi") @Test fun siteList() {
        val rows = listOf("Setting out" to "harbour", "The old crane" to "crane", "Night ferry" to "ferry", "Storm warning" to "storm", "Low tide" to "tide", "Into the woods" to "forest")
        yt.on("/set/1", out = rows.flatMapIndexed { n, (t, p) -> listOf(JSONObject().put("_type", "url").put("url", site.base + "/v/$n").put("title", t).put("duration", 300 + n * 71).put("playlist_title", "Harbour stories").put("playlist_index", n + 1).put("thumbnail", site.base + "/p/$p.jpg").toString(), "[]") })
        open("/set/1", "6 videos found")
        until { rows.take(4).all { (_, p) -> site.hits.any { it.path == "/p/$p.jpg" } } }; settle(); save("54-thumbs-list")
    }

    @Config(qualifiers = "w412dp-h1100dp-xhdpi") @Test fun page() {
        Sites.hosts -= "127.0.0.1"
        yt.on("/films", err = "ERROR: Unsupported URL: x")
        fun f(p: String, n: Int, t: String) = site.file(p, ByteArray(n), t)
        f("/f/trailer.mp4", 6_300_000, "video/mp4"); f("/f/theme.mp3", 4_100_000, "audio/mpeg"); f("/f/extras.zip", 9_400_000, "application/zip")
        site.page("/films", "<title>The Harbour</title><meta property='og:image' content='/p/harbour.jpg'><video poster='/p/storm.jpg' src='/f/trailer.mp4'></video><a href='/f/theme.mp3'>Theme</a><a href='/f/extras.zip'>Extras</a><a href='/p/forest.jpg'>Poster</a>")
        open("/films", "6 files found")
        until { listOf("harbour", "storm", "forest").all { n -> site.hits.any { it.path == "/p/$n.jpg" } } }; settle(); save("55-thumbs-page")
    }

    @Test fun oneFile() {
        open("/p/crane.jpg", "Download")
        until { site.hits.count { it.path == "/p/crane.jpg" } > 1 }; settle(); save("56-thumbs-single")
        rule.onNodeWithText("Download").performClick(); until { DownloadStore.items.value.size == 1 }
        assertNotNull(Thumbs.ready(DownloadStore.items.value.single().id))
    }
}
