package com.surge.dm

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.surge.dm.data.*
import com.surge.dm.engine.*
import com.surge.dm.engine.link.*
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.platform.Context
import com.surge.dm.ui.*
import com.surge.dm.ui.theme.SurgeTheme
import com.surge.dm.ui.theme.SystemLook
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.math.sin

/**
 * The PC's half of the moving pictures on Surge's page on GitHub: every picture of them goes to FOLDER/pc-NAME, with where the
 * mouse is. Not a test: run with the folder and the names of the films. The real window is used the way somebody would, with
 * made-up downloads. The other half is android/app/src/test/java/com/surge/dm/PageFilmsTest.kt, with the same things at the
 * same times; tools/page_films.py puts both together.
 */
object Film {
    /** How many pictures a second. */
    private const val RATE = 25
    private const val MB = 1048576L
    private const val ISO = 6_042 * MB
    private val now = System.currentTimeMillis()
    private lateinit var dir: String
    private lateinit var site: TestSite

    // ------------------------------------------------------------------ made-up downloads

    private fun wave(peak: Float, n: Int = 90) = List(n) { i -> peak * (0.72f + 0.2f * sin(i / 5f) + 0.08f * sin(i * 1.7f)) }
    private fun around(speed: Float, n: Int) = (speed * (0.94f + 0.06f * sin(n * 1.1f) + 0.04f * sin(n * 2.7f))).toLong()

    /** A big file in eight parts, which are [share] of it all together. The first ones are ahead, as they are when a file is fetched. */
    private fun parts(share: Double, total: Long): List<Segment> {
        val each = total / 8; var left = share * 8
        val f = listOf(0.28, 0.2, 0.1, 0.05, -0.05, -0.1, -0.18, -0.3).map { (share + it * minOf(1.0, (1 - share) * 2.4)).coerceIn(0.0, 1.0) }.toMutableList(); left -= f.sum()
        for (i in f.indices) { val more = left.coerceIn(-f[i], 1 - f[i]); f[i] += more; left -= more }
        return f.mapIndexed { i, x -> Segment(i * each, (i + 1) * each - 1, (each * x).toLong()) }
    }
    private fun file(share: Double, status: Status, speed: Long, total: Long = ISO, name: String = "ubuntu-24.04.3-desktop-amd64.iso", url: String = "https://releases.ubuntu.com/24.04.3/$name", picture: String? = null) {
        val segs = parts(share, total)
        val item = DownloadItem(1, url = url, fileName = name, dir = dir, threads = 8, createdAt = now - 215_000, picture = picture, status = status, totalBytes = total,
            downloadedBytes = segs.sumOf { it.done }, segments = segs, resumable = true, speed = speed, startedAt = now - 62_000, activeMs = 62_000)
        if (DownloadStore.get(1) == null) DownloadStore.add(item) else DownloadStore.update(1) { it.copy(status = status, downloadedBytes = item.downloadedBytes, segments = segs, speed = speed) }
        LiveStore.update(1) { l -> l.copy(activeConnections = if (status == Status.DOWNLOADING) segs.count { !it.complete } else 0,
            connections = segs.mapIndexed { i, s -> ConnLive(s.start, s.end, s.done, if (s.complete || speed == 0L) 0 else speed / 8 + i * 97_000, !s.complete && speed > 0) }) }
    }
    private fun finished(id: Long, name: String, url: String, size: Long, ago: Long, picture: String? = null) = DownloadStore.add(DownloadItem(id, url = url, fileName = name, dir = dir, threads = 4, createdAt = now - ago, status = Status.COMPLETED,
        totalBytes = size, downloadedBytes = size, completedAt = now - ago, picture = picture?.let { site.base + "/p/$it.jpg" }))

    // ------------------------------------------------------------------ the camera

    private class Camera(val out: File, val w: Int, val h: Int) {
        private val scale = 2f
        private val scene = ImageComposeScene((w * scale).toInt(), (h * scale).toInt(), Density(scale)) { SurgeTheme { Surge(Frame()) } }
        private var t = 0L
        private val marks = StringBuilder()
        private var n = -1
        /** Seconds since the start. */
        val at: Float get() = n / RATE.toFloat()
        private var mouse = Offset(w * 0.55f, h * 0.72f); private var shown = false; private var down = false
        var world: () -> Unit = {}
        /** Draws without filming, until everything lies still. */
        fun settle(frames: Int = 150) = repeat(frames) { scene.render(t).close(); t += 16_666_667; if (it % 10 == 0) Thread.sleep(12) }
        fun start() { out.deleteRecursively(); out.mkdirs(); n = 0 }
        private fun send(kind: PointerEventType) = scene.sendPointerEvent(kind, Offset(mouse.x * scale, mouse.y * scale), buttons = PointerButtons(isPrimaryPressed = down), button = if (kind == PointerEventType.Move) null else PointerButton.Primary, timeMillis = t / 1_000_000)
        fun wheel(x: Float, y: Float, by: Float) {
            val p = Offset(x * scale, y * scale)
            scene.sendPointerEvent(PointerEventType.Move, p, timeMillis = t / 1_000_000); settle(4)
            scene.sendPointerEvent(PointerEventType.Scroll, p, scrollDelta = Offset(0f, by), timeMillis = t / 1_000_000); settle(60)
            scene.sendPointerEvent(PointerEventType.Move, Offset(2f, 2f), timeMillis = t / 1_000_000); settle(220)
        }
        fun frame() {
            val began = System.nanoTime()
            world()
            // Also what lies between two pictures, so that movements are as in the real window.
            t += 20_000_000; scene.render(t).close(); t += 20_000_000
            scene.render(t).use { i -> File(out, "%04d.png".format(n)).writeBytes(i.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
            marks.append("$n ${if (shown) mouse.x * scale else -1f} ${if (shown) mouse.y * scale else -1f} ${if (down) 1 else 0}\n"); n++
            Thread.sleep((40 - (System.nanoTime() - began) / 1_000_000).coerceAtLeast(0))
        }
        fun till(second: Float) { while (at < second - 0.001f) frame() }
        /** The mouse comes, is there at [second], and clicks. */
        fun click(x: Float, y: Float, second: Float, after: () -> Unit = {}) {
            val from = mouse; val goal = Offset(x, y); val steps = ((second - at) * RATE).toInt().coerceIn(1, 16)
            till(second - steps / RATE.toFloat()); shown = true
            for (i in 1..steps) { val s = i / steps.toFloat(); mouse = between(from, goal, s); send(PointerEventType.Move); frame() }
            repeat(2) { frame() }
            down = true; send(PointerEventType.Press); repeat(2) { frame() }
            down = false; send(PointerEventType.Release); after(); frame()
        }
        /** It goes out of the way, so that nothing under it stays lit. */
        fun away(x: Float, y: Float) { val from = mouse; val goal = Offset(x, y); for (i in 1..12) { val s = i / 12f; mouse = between(from, goal, s); send(PointerEventType.Move); frame() } }
        private fun between(a: Offset, b: Offset, s: Float): Offset { val k = s * s * (3 - 2 * s); return Offset(a.x + (b.x - a.x) * k, a.y + (b.y - a.y) * k) }
        fun cut() { File(out, "marks.txt").writeText(marks.toString()); scene.close(); println("${out.name}: $n pictures") }
    }

    private fun camera(to: File, name: String, w: Int = 960, h: Int = 760, before: () -> Unit = {}): Camera {
        Ui.resetForTests(); Prefs.theme.set(1); Prefs.colors.set("slate"); Prefs.sideOpen.set(true); Notifier.closeCopied(); before()
        val c = Camera(File(to, name), w, h)
        val end = System.currentTimeMillis() + 15_000; while (DownloadStore.items.value.any { it.picture != null && Thumbs.ready(it.id) == null }) { check(System.currentTimeMillis() < end) { "No pictures" }; c.settle(10) }
        c.settle(); c.start(); return c
    }

    // ------------------------------------------------------------------ the films

    /** From a copied link to the finished video. */
    private fun link(to: File, work: File) {
        common()
        val yt = FakeYtDlp(File(work, "yt").apply { mkdirs() }).apply { install() }
        fun v(id: String, h: Int, size: Int) = format(id, "https://r1.googlevideo.com/$id", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = size * MB, fps = 30)
        yt.video("aqz-KE-bpKQ", about("Big Buck Bunny", "Blender", 635.0), v("313", 2160, 640), v("271", 1440, 300), v("137", 1080, 158), v("136", 720, 82), v("135", 480, 41), v("134", 360, 24),
            format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 10_200_000))
        val total = 310 * MB; var id = 0L; var n = 0
        val c = camera(to, "pc-link")
        // There is nothing to copy from here: the link that would be filled in is given to the window.
        c.click(829f, 698f, 1.2f) { Ui.over = Over.Add(AddRequest("https://youtu.be/aqz-KE-bpKQ")) }
        c.click(QUALITY.x, QUALITY.y, 4.0f)
        c.click(CHOICE.x, CHOICE.y, 5.2f)
        // The engine mustn't fetch it: what it would do is only said so.
        val before = DownloadStore.items.value.map { it.id }.toSet(); NetworkMonitor.setForTests(online = false)
        c.click(START.x, START.y, 6.4f) {
            val end = System.currentTimeMillis() + 5_000
            while (id == 0L) { check(System.currentTimeMillis() < end) { "Nothing was added" }; id = DownloadStore.items.value.firstOrNull { it.id !in before }?.id ?: 0; Thread.sleep(5) }
            DownloadStore.update(id) { it.copy(status = Status.CONNECTING, totalBytes = total, pieces = 155, resumable = true, picture = site.base + "/p/forest.jpg", fileName = "Big Buck Bunny.mp4") }
            NetworkMonitor.setForTests(online = true)
        }
        c.away(700f, 560f); c.till(7.6f)
        c.world = {
            val share = ((c.at - 7.6f) / 3.8f).coerceIn(0f, 1f)
            if (n++ % 6 == 0 && share < 1f) {
                val here = (155 * share).toInt(); val speed = around(85_000_000f, n)
                DownloadStore.update(id) { it.copy(status = Status.DOWNLOADING, downloadedBytes = (total * share).toLong(), piecesDone = here, speed = speed) }
                LiveStore.update(id) { it.copy(activeConnections = 8, history = it.history + speed.toFloat(), pieces = BooleanArray(155) { p -> p < here }, busyPieces = (here until minOf(155, here + 8)).toSet()) }
            } else if (share >= 1f && DownloadStore.get(id)!!.status != Status.COMPLETED)
                DownloadStore.update(id) { it.copy(status = Status.COMPLETED, downloadedBytes = total, piecesDone = 155, speed = 0, completedAt = System.currentTimeMillis()) }
        }
        c.till(13.6f); c.cut(); YtDlp.command = null
    }
    // Where these are in a window of 960 by 760.
    private val QUALITY = Offset(715f, 370f); private val CHOICE = Offset(700f, 470f); private val START = Offset(737f, 662f)

    /** The connection goes away and comes back. */
    private fun resume(to: File) {
        common()
        var share = 0.58; var n = 0; val history = wave(92_000_000f).toMutableList()
        file(share, Status.DOWNLOADING, 92_000_000); LiveStore.update(1) { it.copy(history = history, peakSpeed = 96_000_000) }
        val c = camera(to, "pc-resume") { Ui.details = 1 }
        fun say(speed: Long) { history += speed.toFloat(); LiveStore.update(1) { it.copy(history = history.takeLast(90)) } }
        c.world = {
            val t = c.at; n++
            when {
                t < 3f -> if (n % 8 == 0) { share += 0.0048; around(92_000_000f, n).let { file(share, Status.DOWNLOADING, it); say(it) } }
                t < 6.4f -> { if (NetworkMonitor.online.value) { NetworkMonitor.setForTests(online = false); file(share, Status.QUEUED, 0) }; if (n % 8 == 0) say(0) }
                t < 7.2f -> if (!NetworkMonitor.online.value) { file(share, Status.CONNECTING, 0); NetworkMonitor.setForTests(online = true) } else if (n % 8 == 0) say(0)
                else -> if (n % 8 == 0) { share += 0.0048; around(92_000_000f, n).let { file(share, Status.DOWNLOADING, it); say(it) } }
            }
        }
        c.till(12f); c.cut()
    }

    /** What the phone sends arrives, waits, and goes on. [small]: in a narrow window, for the page on a phone. */
    private fun move(to: File, small: Boolean) {
        finished(9, "7z2501-x64.exe", "https://www.7-zip.org/a/7z2501-x64.exe", (1.6 * MB).toLong(), 99_000_000); finished(8, "Python-3.14.2-documentation.pdf", "https://docs.python.org/3/archives/python-3.14-docs-pdf-a4.zip", 14 * MB, 50_000_000)
        finished(7, "gutenberg-books-2026.zip", "https://www.gutenberg.org/a.zip", 356 * MB, 9_000_000)
        val phone = Device("a".repeat(64), "Pixel 8", Device.PHONE); Link.setForTests(listOf(phone))
        val total = 560 * MB; var share = SENT; val here = (total * SENT).toLong(); var n = 0; var t0 = -1f; val title = "Tears of Steel.mp4"
        fun steel(status: Status, speed: Long) = file(share, status, speed, total, title, "https://studio.blender.org/films/tears-of-steel/", site.base + "/p/storm.jpg")
        fun way(phase: Phase, done: Long, speed: Long = 0) = Link.setForTests(listOf(phone), transfers = listOf(Transfer("t1", phone.id, title, false, true, false, 0, phase, done, here, speed)))
        val c = if (small) camera(to, "pc-small-move", 640, 800) else camera(to, "pc-move")
        c.world = {
            n++; val t = c.at
            when {
                t < 5.1f -> Unit
                t < 8.9f -> if (n % 3 == 0) way(Phase.MOVING, (here * ((t - 5.1) / 3.8)).toLong(), around(88_000_000f, n))
                t < 9.5f -> way(Phase.CHECKING, here)
                DownloadStore.get(1) == null -> { steel(Status.PAUSED, 0); Link.setForTests(listOf(phone), notice = Link.Notice("${com.surge.dm.util.formatBytes(here)} arrived from Pixel 8", "Paused · ${com.surge.dm.util.formatBytes(total - here)} still to download", 1)) }
                t0 < 0 -> Unit
                t < t0 + 0.6f -> Unit
                else -> {
                    share = SENT + (1 - SENT) * ((t - t0 - 0.6) / 3.6)
                    if (share >= 1) { if (DownloadStore.get(1)!!.status != Status.COMPLETED) DownloadStore.update(1) { it.copy(status = Status.COMPLETED, downloadedBytes = total, speed = 0, completedAt = System.currentTimeMillis()) } }
                    else if (n % 6 == 0) { val v = around(64_000_000f, n); steel(Status.DOWNLOADING, v); LiveStore.update(1) { it.copy(history = it.history + v.toFloat()) } }
                }
            }
        }
        NetworkMonitor.setForTests(online = false); val go = if (small) Offset(577f, 153f) else Offset(897f, 187f) // "Resume"
        c.till(10.4f)
        c.click(go.x, go.y, 11.4f) { t0 = c.at; steel(Status.CONNECTING, 0); NetworkMonitor.setForTests(online = true) }
        c.away(if (small) 420f else 690f, if (small) 590f else 560f) // where nothing is
        c.till(17.4f); c.cut()
    }
    /** How much of it was on the phone: see PageFilmsTest. */
    private const val SENT = 0.592

    /** The pieces of a torrent come in. */
    private fun torrent(to: File) {
        common()
        val pieces = 987; val total = 129L * MB; var n = 0
        val files = listOf("Sintel/Sintel.mp4" to 123 * MB, "Sintel/poster.jpg" to 46_000L, "Sintel/Sintel.en.srt" to 1_500L)
        DownloadStore.add(DownloadItem(2, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10", fileName = "Sintel", dir = dir, threads = 1, createdAt = now - 20_000, status = Status.DOWNLOADING, totalBytes = total, startedAt = now - 4_000, activeMs = 4_000))
        val order = (0 until pieces).shuffled(java.util.Random(7)).sortedBy { it / 260 + (it * 7919 % 101) / 46 }; val have = BooleanArray(pieces); var history = wave(15_400_000f, 24)
        fun come(share: Float, speed: Long) {
            val k = (pieces * share).toInt(); order.take(k).forEach { have[it] = true }; history = (history + speed.toFloat()).takeLast(90)
            val done = total * k / pieces; val over = k == pieces
            DownloadStore.update(2) { it.copy(activeMs = (done / 15_100).coerceAtLeast(1_000), status = if (over) Status.COMPLETED else Status.DOWNLOADING, downloadedBytes = done, uploadedBytes = done / 24, speed = if (over) 0 else speed, completedAt = if (over) System.currentTimeMillis() else 0) }
            LiveStore.update(2) { it.copy(history = history, peakSpeed = 17_400_000, torrent = TorrentLive(if (over) "Finished" else "Downloading", 41 - n % 3, 29, 41, 410_000, pieces, 131_072, have.copyOf(), if (over) emptySet() else order.drop(k).take(22).toSet(), files, longArrayOf((123 * MB * share).toLong(), (46_000 * share).toLong(), (1_500 * share).toLong()), availability = 29.4f)) }
        }
        come(0.16f, 15_000_000)
        val c = camera(to, "pc-torrent") { Ui.details = 2 }
        c.wheel(720f, 500f, 30f); c.start()
        c.world = { val share = (0.16f + 0.84f * ((c.at - 0.6f) / 7.6f)).coerceIn(0.16f, 1f); if (n++ % 5 == 0 && DownloadStore.get(2)!!.status != Status.COMPLETED) come(share, around(15_400_000f, n)) }
        c.till(10.4f); c.cut()
    }

    /** What is there already, the same as on the phone. */
    private fun common() {
        finished(6, "gutenberg-books.zip", "https://www.gutenberg.org/books.zip", 356 * MB, 9_000_000)
        finished(5, "Sprite Fright.mp4", "https://studio.blender.org/films/sprite-fright", 512 * MB, 5_000_000, "harbour")
        finished(4, "Sintel - Snow Fight.m4a", "https://studio.blender.org/films/sintel", 9_860_000, 1_900_000, "album")
    }

    @JvmStatic fun main(a: Array<String>) {
        val to = File(a[0]).apply { mkdirs() }; val base = File(to, ".home-${a[1]}").apply { deleteRecursively() }
        val ctx = Context(File(base, "data"), File(base, "cache"))
        Prefs.init(ctx, File(base, "Downloads/Surge").apply { mkdirs() }.path); DownloadStore.init(ctx)
        App::class.java.getDeclaredField("ctx").apply { isAccessible = true }.set(null, ctx)
        com.surge.dm.engine.youtube.YouTube.init(ctx); com.surge.dm.engine.youtube.Sites.init(ctx); Thumbs.init(ctx); Updates.init(ctx); Updates.setForTests(Updates.State.None); DownloadEngine.init(ctx)
        SystemLook.setForTests(false, 0xCA5010, 0x2E7D5B); NetworkMonitor.setForTests(online = true)
        // A folder as on Windows. Here it is just one with a strange name.
        dir = "C:\\Users\\Me\\Downloads\\Surge"; Prefs.downloadDir.set(dir); File(base, dir).mkdirs()
        site = TestSite(); for (p in listOf("album", "harbour", "forest", "storm")) site.file("/p/$p.jpg", File("src/test/resources/pictures/$p.jpg").readBytes(), "image/jpeg")
        try { when (a[1]) { "link" -> link(to, base); "resume" -> resume(to); "move" -> move(to, false); "small-move" -> move(to, true); "torrent" -> torrent(to); else -> error("No such film") } } catch (e: Throwable) { e.printStackTrace(); Runtime.getRuntime().halt(1) }
        base.deleteRecursively(); Runtime.getRuntime().halt(0)
    }
}
