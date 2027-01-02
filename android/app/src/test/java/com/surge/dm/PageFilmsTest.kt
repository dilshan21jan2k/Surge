package com.surge.dm

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.surge.dm.data.ConnLive
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.data.TorrentLive
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.SendSheet
import com.surge.dm.ui.SurgeApp
import com.surge.dm.ui.TransferSheet
import java.io.File
import java.nio.file.Files
import kotlin.math.sin
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** How many pictures a second. */
private const val RATE = 25

/**
 * The phone's half of the moving pictures on Surge's page on GitHub: every picture of them goes to SURGE_FILMS/phone-NAME, with
 * where the finger is. Only with that folder given, as they aren't tests. The real screens are used the way somebody would, with
 * made-up downloads. The other half is windows/src/test/kotlin/com/surge/dm/Film.kt, with the same things at the same
 * times; tools/page_films.py puts both together.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h892dp-xhdpi")
class PageFilmsTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val to = System.getenv("SURGE_FILMS")
    private val dir = "/storage/emulated/0/Download/Surge"
    private val mb = 1L shl 20
    private val now = System.currentTimeMillis()
    private val iso = 6_042 * mb
    private val work = Files.createTempDirectory("surge-film").toFile()
    private lateinit var site: TestSite
    private lateinit var film: Film

    @Before fun setUp() {
        assumeTrue(to != null)
        NetworkMonitor.setForTests(online = true)
        Prefs.dynamicColor.set(false); Prefs.theme.set(1); Prefs.batteryHintDismissed.set(true); Prefs.downloadDir.set(dir); Prefs.updateLater.set("")
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        org.robolectric.shadows.ShadowStatFs.registerStats("/storage/emulated/0", 30_000_000, 18_400_000, 18_400_000)
        site = TestSite(); Thumbs.forget()
        for (p in listOf("album", "harbour", "forest", "storm")) site.file("/p/$p.jpg", File(TestSite.STREAMS.parentFile, "pictures/$p.jpg").readBytes(), "image/jpeg")
        DownloadStore.add(DownloadItem(6, url = "https://www.gutenberg.org/books.zip", fileName = "gutenberg-books.zip", dir = dir, threads = 4, createdAt = now - 999_000, status = Status.COMPLETED, totalBytes = 356 * mb, downloadedBytes = 356 * mb, completedAt = now - 9_000_000))
        DownloadStore.add(DownloadItem(5, url = "https://studio.blender.org/films/sprite-fright", fileName = "Sprite Fright.mp4", dir = dir, threads = 4, createdAt = now - 990_000, status = Status.COMPLETED, totalBytes = 512 * mb, downloadedBytes = 512 * mb, completedAt = now - 5_000_000, picture = site.base + "/p/harbour.jpg"))
        DownloadStore.add(DownloadItem(4, url = "https://studio.blender.org/films/sintel", fileName = "Sintel - Snow Fight.m4a", dir = dir, threads = 4, createdAt = now - 900_000, status = Status.COMPLETED, totalBytes = 9_860_000, downloadedBytes = 9_860_000, completedAt = now - 1_900_000, picture = site.base + "/p/album.jpg", art = site.base + "/p/album.jpg"))
    }
    @After fun tearDown() {
        if (to == null) return
        Link.resetForTests(); DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        site.close(); Prefs.batteryHintDismissed.set(false); Prefs.theme.set(0); YtDlp.command = null; YtDlp.forget(); work.deleteRecursively(); NetworkMonitor.setForTests(online = true)
    }

    // ------------------------------------------------------------------ made-up downloads

    private fun wave(peak: Float, n: Int = 90) = List(n) { i -> peak * (0.72f + 0.2f * sin(i / 5f) + 0.08f * sin(i * 1.7f)) }

    /** A big file in eight parts, which are [share] of it all together. */
    private fun parts(share: Double, total: Long): List<Segment> {
        val each = total / 8; var left = share * 8
        // The first parts are ahead, as they are when a file is fetched.
        val lead = listOf(0.28, 0.2, 0.1, 0.05, -0.05, -0.1, -0.18, -0.3).map { it * minOf(1.0, (1 - share) * 2.4) }
        val f = lead.map { (share + it).coerceIn(0.0, 1.0) }.toMutableList(); left -= f.sum()
        for (i in f.indices) { val more = left.coerceIn(-f[i], 1 - f[i]); f[i] += more; left -= more }
        return f.mapIndexed { i, x -> Segment(i * each, (i + 1) * each - 1, (each * x).toLong()) }
    }
    private fun file(share: Double, status: Status, speed: Long, total: Long = iso, name: String = "ubuntu-24.04.3-desktop-amd64.iso", url: String = "https://releases.ubuntu.com/24.04.3/$name", picture: String? = null) {
        val segs = parts(share, total)
        val item = DownloadItem(1, url = url, fileName = name, dir = dir, threads = 8, createdAt = now - 215_000, picture = picture,
            status = status, totalBytes = total, downloadedBytes = segs.sumOf { it.done }, segments = segs, resumable = true, speed = speed, startedAt = now - 62_000, activeMs = 62_000)
        if (DownloadStore.get(1) == null) DownloadStore.add(item) else DownloadStore.update(1) { it.copy(status = status, downloadedBytes = item.downloadedBytes, segments = segs, speed = speed) }
        LiveStore.update(1) { l -> l.copy(activeConnections = if (status == Status.DOWNLOADING) segs.count { !it.complete } else 0,
            connections = segs.mapIndexed { i, s -> ConnLive(s.start, s.end, s.done, if (s.complete || speed == 0L) 0 else speed / 8 + i * 97_000, !s.complete && speed > 0) }) }
    }
    /** The speed goes up and down a little. */
    private fun around(speed: Float, n: Int) = (speed * (0.94f + 0.06f * sin(n * 1.1f) + 0.04f * sin(n * 2.7f))).toLong()

    // ------------------------------------------------------------------ the camera

    private inner class Film(name: String) {
        val out = File(to!!, "phone-$name").apply { deleteRecursively(); mkdirs() }
        private val marks = StringBuilder()
        private var n = 0
        /** Seconds since the start. */
        val at: Float get() = n / RATE.toFloat()
        var finger: Offset? = null; var down = false
        /** What goes on by itself, asked before every picture. */
        var world: () -> Unit = {}
        /** What happens takes as long in the film as it really does. */
        var real = false

        fun frame() {
            val began = System.nanoTime()
            world()
            rule.mainClock.advanceTimeBy(1000L / RATE, ignoreFrameDuration = true); ShadowLooper.idleMainLooper(1000L / RATE, java.util.concurrent.TimeUnit.MILLISECONDS)
            val whole = rule.screen()
            File(out, "%04d.png".format(n)).outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
            marks.append("$n ${finger?.x ?: -1} ${finger?.y ?: -1} ${if (down) 1 else 0}\n"); n++
            if (real) Thread.sleep((40 - (System.nanoTime() - began) / 1_000_000).coerceAtLeast(0))
        }
        fun till(second: Float) { while (at < second - 0.001f) frame() }
        fun waitFor(text: String) { real = true; val end = System.currentTimeMillis() + 20_000; while (rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) { check(System.currentTimeMillis() < end) { "No $text" }; frame() }; real = false }

        private fun middle(node: SemanticsNodeInteraction, x: Float = 0.5f): Offset = node.fetchSemanticsNode().let { s ->
            val spot = IntArray(2); (s.root as ViewRootForTest).view.getLocationOnScreen(spot)
            s.boundsInRoot.let { Offset(it.left + it.width * x + spot[0], it.center.y + spot[1]) }
        }
        /** The finger comes and is there at [second]. */
        private fun reach(goal: Offset, second: Float) {
            val from = finger ?: Offset(goal.x + 120, goal.y + 260); val start = n; val steps = ((second - at) * RATE).toInt().coerceIn(1, 14)
            till(second - steps / RATE.toFloat()); val first = n; check(start <= first)
            for (i in 1..steps) { val x = i / steps.toFloat(); val e = x * x * (3 - 2 * x); finger = from + (goal - from) * e; frame() }
        }
        fun tap(node: SemanticsNodeInteraction, second: Float, x: Float = 0.5f, before: () -> Unit = {}, after: () -> Unit = {}) {
            val goal = middle(node, x); reach(goal, second)
            node.performTouchInput { down(Offset(width * x, centerY)) }; down = true; repeat(3) { frame() }
            before(); node.performTouchInput { up() }; down = false; after(); repeat(4) { frame() }; finger = null
        }
        fun slideRight(node: SemanticsNodeInteraction, second: Float, seconds: Float) {
            val goal = middle(node, 0.2f); reach(goal, second); down = true
            node.performTouchInput { down(Offset(width * 0.2f, centerY)) }; repeat(2) { frame() }
            val steps = (seconds * RATE).toInt(); var was = 0f
            for (i in 1..steps) { val x = i / steps.toFloat(); val to = 540f * x * x * (3 - 2 * x); node.performTouchInput { moveBy(Offset(to - was, 0f)) }; was = to; finger = goal + Offset(to, 0f); frame() }
            node.performTouchInput { up() }; down = false; repeat(3) { frame() }; finger = null
        }
        fun cut() { File(out, "marks.txt").writeText(marks.toString()); println("phone-${out.name}: $n pictures") }
    }

    private fun settle(n: Int = 10) = repeat(n) { rule.mainClock.advanceTimeBy(200); ShadowLooper.idleMainLooper(); Thread.sleep(15) }
    private fun roll(name: String, pictures: List<Long> = listOf(4, 5), content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { Slate { content() } }
        val end = System.currentTimeMillis() + 15_000; while (!pictures.all { Thumbs.ready(it) != null }) { check(System.currentTimeMillis() < end); settle(1) }
        settle(); film = Film(name)
    }

    // ------------------------------------------------------------------ the films

    /** From a copied link to the finished video. */
    @Test fun link() {
        val yt = FakeYtDlp(File(work, "yt").apply { mkdirs() }).apply { install() }
        fun v(id: String, h: Int, size: Int) = format(id, "https://r1.googlevideo.com/$id", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = size * mb, fps = 30)
        yt.video("aqz-KE-bpKQ", about("Big Buck Bunny", "Blender", 635.0), v("313", 2160, 640), v("271", 1440, 300), v("137", 1080, 158), v("136", 720, 82), v("135", 480, 41), v("134", 360, 24),
            format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 10_200_000))
        rule.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "https://youtu.be/aqz-KE-bpKQ"))
        roll("link") { SurgeApp(null, null, {}) }
        film.tap(rule.onNodeWithContentDescription("New download"), 1.2f)
        film.waitFor("1 video found"); println("found at ${film.at}"); film.till(3.2f)
        film.tap(rule.onAllNodesWithText("1080p", substring = true).onLast(), 4.0f)
        film.tap(rule.onAllNodesWithText("1440p", substring = true).onLast(), 5.2f)
        // The engine mustn't fetch it: what it would do is only said so.
        var id = 0L; val total = 310 * mb; var n = 0; val before = DownloadStore.items.value.map { it.id }.toSet()
        film.tap(rule.onNodeWithText("Download"), 6.4f, before = { NetworkMonitor.setForTests(online = false) }) {
            val end = System.currentTimeMillis() + 5_000
            while (id == 0L) { check(System.currentTimeMillis() < end); ShadowLooper.idleMainLooper(); id = DownloadStore.items.value.firstOrNull { it.id !in before }?.id ?: 0; Thread.sleep(5) }
            DownloadStore.update(id) { it.copy(status = Status.CONNECTING, totalBytes = total, pieces = 155, resumable = true, picture = site.base + "/p/forest.jpg", fileName = "Big Buck Bunny.mp4") }
            NetworkMonitor.setForTests(online = true)
        }
        film.till(7.6f)
        film.world = {
            val share = ((film.at - 7.6f) / 3.8f).coerceIn(0f, 1f)
            if (n++ % 6 == 0 && share < 1f) {
                val here = (155 * share).toInt(); val speed = around(85_000_000f, n)
                DownloadStore.update(id) { it.copy(status = Status.DOWNLOADING, downloadedBytes = (total * share).toLong(), piecesDone = here, speed = speed) }
                LiveStore.update(id) { it.copy(activeConnections = 8, history = it.history + speed.toFloat(), pieces = BooleanArray(155) { p -> p < here }, busyPieces = (here until minOf(155, here + 8)).toSet()) }
            } else if (share >= 1f && DownloadStore.get(id)!!.status != Status.COMPLETED)
                DownloadStore.update(id) { it.copy(status = Status.COMPLETED, downloadedBytes = total, piecesDone = 155, speed = 0, completedAt = System.currentTimeMillis()) }
        }
        film.real = true; film.till(13.6f); film.cut()
    }

    /** The connection goes away and comes back. */
    @Test fun resume() {
        var share = 0.58; var n = 0; val history = wave(92_000_000f).toMutableList()
        file(share, Status.DOWNLOADING, 92_000_000); LiveStore.update(1) { it.copy(history = history, peakSpeed = 96_000_000) }
        roll("resume", emptyList()) { DetailScreen(1, {}) }
        fun say(speed: Long) { history += speed.toFloat(); LiveStore.update(1) { it.copy(history = history.takeLast(90)) } }
        film.world = {
            val t = film.at; n++
            when {
                t < 3f -> if (n % 8 == 0) { share += 0.0048; around(92_000_000f, n).let { file(share, Status.DOWNLOADING, it); say(it) } }
                t < 6.4f -> { if (NetworkMonitor.online.value) { NetworkMonitor.setForTests(online = false); file(share, Status.QUEUED, 0) }; if (n % 8 == 0) say(0) }
                t < 7.2f -> if (!NetworkMonitor.online.value) { file(share, Status.CONNECTING, 0); NetworkMonitor.setForTests(online = true) } else if (n % 8 == 0) say(0)
                else -> if (n % 8 == 0) { share += 0.0048; around(92_000_000f, n).let { file(share, Status.DOWNLOADING, it); say(it) } }
            }
        }
        film.till(12f); film.cut()
    }

    /** From here to the PC, half-finished. */
    @Test fun move() {
        val pc = Device("a".repeat(64), "Home PC", Device.PC); Link.setForTests(listOf(pc))
        val total = 560 * mb; var share = 0.52; var n = 0; val title = "Tears of Steel.mp4"
        fun steel(status: Status, speed: Long) = file(share, status, speed, total, title, "https://studio.blender.org/films/tears-of-steel/", site.base + "/p/storm.jpg")
        steel(Status.DOWNLOADING, 9_400_000); LiveStore.update(1) { it.copy(history = wave(9_400_000f)) }
        DownloadStore.add(DownloadItem(3, url = "https://download.documentfoundation.org/LibreOffice.apk", fileName = "LibreOffice Viewer.apk", dir = dir, threads = 8, createdAt = now - 60_000, status = Status.PAUSED, totalBytes = 84 * mb, downloadedBytes = 31 * mb))
        var sending by mutableStateOf(emptyList<Long>()); var watching by mutableStateOf(emptyList<String>())
        // As in SurgeApp, only that nothing is really sent.
        roll("move", listOf(1, 4, 5)) {
            HomeScreen({}, {}, {}, {}, { sending = it }, { watching = it })
            if (sending.isNotEmpty()) SendSheet(sending, { sending = emptyList() }, {})
            if (watching.isNotEmpty()) TransferSheet(watching, { watching = emptyList() })
        }
        var gone = false; var here = 0L
        fun way(phase: Phase, done: Long, speed: Long = 0) = Link.setForTests(listOf(pc), transfers = listOf(Transfer("t1", pc.id, title, true, true, false, 1, phase, done, here, speed)))
        film.world = {
            n++; val t = film.at
            if (!gone) { if (n % 6 == 0) { share += 0.004; steel(Status.DOWNLOADING, around(9_600_000f, n)) } }
            else if (t < 5.1f) way(Phase.PREPARING, 0)
            else if (t < 8.9f) { if (n % 3 == 0) way(Phase.MOVING, (here * ((t - 5.1) / 3.8)).toLong(), around(88_000_000f, n)) }
            else if (t < 9.5f) way(Phase.CHECKING, here)
            else if (DownloadStore.get(1) != null) { way(Phase.DONE, here); DownloadStore.remove(1) }
            else if (watching.isEmpty()) Link.setForTests(listOf(pc))
        }
        film.slideRight(rule.onNodeWithText(title), 1.2f, 0.7f)
        film.till(3.2f)
        film.tap(rule.onAllNodesWithText("Move to Home PC").onLast(), 4.4f, before = {
            // It says that it's on its way already, so the button has nothing left to do.
            gone = true; steel(Status.PAUSED, 0); here = DownloadStore.get(1)!!.downloadedBytes; way(Phase.PREPARING, 0); println("share ${here.toDouble() / total}")
        }) { watching = listOf("t1") }
        film.till(9.9f)
        film.tap(rule.onNodeWithText("Done"), 10.8f)
        film.till(17.4f); film.cut()
    }

    /** The pieces of a torrent come in. */
    @Test fun torrent() {
        val pieces = 987; val total = 129L * mb; var n = 0
        val files = listOf("Sintel/Sintel.mp4" to 123 * mb, "Sintel/poster.jpg" to 46_000L, "Sintel/Sintel.en.srt" to 1_500L)
        DownloadStore.add(DownloadItem(2, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10", fileName = "Sintel", dir = dir, threads = 1, createdAt = now - 20_000, status = Status.DOWNLOADING, totalBytes = total, downloadedBytes = 0, speed = 0, startedAt = now - 4_000, activeMs = 4_000))
        val order = (0 until pieces).shuffled(java.util.Random(7)).sortedBy { it / 260 + (it * 7919 % 101) / 46 }; val have = BooleanArray(pieces)
        var history = wave(15_400_000f, 24)
        fun come(share: Float, speed: Long) {
            val k = (pieces * share).toInt(); order.take(k).forEach { have[it] = true }; history = (history + speed.toFloat()).takeLast(90)
            val done = total * k / pieces; val over = k == pieces
            DownloadStore.update(2) { it.copy(activeMs = (done / 15_100).coerceAtLeast(1_000), status = if (over) Status.COMPLETED else Status.DOWNLOADING, downloadedBytes = done, uploadedBytes = done / 24, speed = if (over) 0 else speed, completedAt = if (over) System.currentTimeMillis() else 0) }
            LiveStore.update(2) { it.copy(history = history, peakSpeed = 17_400_000, torrent = TorrentLive(if (over) "Finished" else "Downloading", 41 - n % 3, 29, 41, 410_000, pieces, 131_072, have.copyOf(), if (over) emptySet() else order.drop(k).take(22).toSet(), files, longArrayOf((123 * mb * share).toLong(), (46_000 * share).toLong(), (1_500 * share).toLong()), availability = 29.4f)) }
        }
        come(0.16f, 15_000_000)
        roll("torrent", emptyList()) { DetailScreen(2, {}) }
        rule.onNode(hasScrollAction()).performTouchInput { swipe(Offset(centerX, bottom - 60f), Offset(centerX, bottom - 60f - 1_100f), durationMillis = 1_500) }; settle(20)
        film.world = { val share = (0.16f + 0.84f * ((film.at - 0.6f) / 7.6f)).coerceIn(0.16f, 1f); if (n++ % 5 == 0 && DownloadStore.get(2)!!.status != Status.COMPLETED) come(share, around(15_400_000f, n)) }
        film.till(10.4f); film.cut()
    }
}
