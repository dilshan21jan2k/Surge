package com.surge.dm

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.ui.Columns
import com.surge.dm.ui.Frame
import com.surge.dm.ui.Page
import com.surge.dm.ui.Surge
import com.surge.dm.ui.Type
import com.surge.dm.ui.Ui
import com.surge.dm.ui.components.Sheets
import com.surge.dm.ui.keys
import com.surge.dm.ui.theme.SurgeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Surge's window: its size, its columns, and closing it. */
@RunWith(FreshSurge::class)
class WindowTest {
    private val exits = AtomicInteger()
    private var holes = emptyList<Rect>()
    private val frame = Frame()
    private lateinit var scene: ImageComposeScene
    private var t = 0L
    /** As in the real window, everything happens on the one thread for the screen, also what was waiting for its time. */
    private val tasks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
    private val screen = object : kotlinx.coroutines.CoroutineDispatcher() { override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { tasks += block } }
    @get:org.junit.Rule val onScreen = org.junit.rules.TestRule { test, _ -> object : org.junit.runners.model.Statement() {
        override fun evaluate() { var bad: Throwable? = null; javax.swing.SwingUtilities.invokeAndWait { try { test.evaluate() } catch (e: Throwable) { bad = e } }; bad?.let { throw it } }
    } }

    @Before fun up() {
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        Look.fill(Prefs.downloadDir.value)
        listOf(Prefs.progressWidth, Prefs.addedWidth, Prefs.detailsWidth, Prefs.sideWidth).forEach { it.set(0) }
        Columns.progress.reset(); Columns.added.reset(); Columns.details.reset(); Columns.side = Columns.SIDE
        Prefs.sideOpen.set(true); Prefs.theme.set(1)
        Ui.resetForTests()
        Shutdown.endProcess = { exits.incrementAndGet() }
        frame.moved = { h, _ -> holes = h }
        scene = ImageComposeScene(1240, 792, Density(1f), screen) { SurgeTheme { Surge(frame) } }
        frames(40)
    }
    @After fun down() { scene.close(); DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; Ui.resetForTests() }

    private fun frames(n: Int) = repeat(n) { work(); scene.render(t).close(); t += 16_666_667 }
    /** The next frame, to look at. */
    private fun <T> picture(look: (org.jetbrains.skia.Bitmap) -> T): T { work(); return scene.render(t).use { i -> t += 16_666_667; org.jetbrains.skia.Bitmap.makeFromImage(i).use(look) } }
    private fun work() { while (true) (tasks.poll() ?: return).run() }
    private fun mouse(kind: PointerEventType, x: Float, y: Float, down: Boolean = false) =
        scene.sendPointerEvent(kind, Offset(x, y), buttons = PointerButtons(isPrimaryPressed = down), button = if (kind == PointerEventType.Move) null else PointerButton.Primary, timeMillis = t / 1_000_000)
    private fun click(x: Float, y: Float) { mouse(PointerEventType.Move, x, y); mouse(PointerEventType.Press, x, y, true); frames(1); mouse(PointerEventType.Release, x, y); frames(1) }
    private fun drag(x: Float, y: Float, by: Int) {
        mouse(PointerEventType.Move, x, y); mouse(PointerEventType.Press, x, y, true); frames(1)
        repeat(20) { mouse(PointerEventType.Move, x + by * (it + 1) / 20f, y, true); frames(1) }
        mouse(PointerEventType.Release, x + by, y); frames(30)
    }

    /** Every width once, wider and narrower, like a window that is pulled. */
    @Test fun everySizeFitsAndIsQuick() {
        Ui.details = 1; frames(20)
        val ms = ArrayList<Double>(); val paint = ArrayList<Double>(); val worst = ArrayList<Pair<Int, Double>>()
        for (w in (1240..1920 step 5) + (1920 downTo 640 step 5) + (640..1240 step 5)) {
            scene.constraints = Constraints.fixed(w, 480 + (w * 7 % 560))
            // Painting is done by the processor here, and by the graphics card in the real window: the same picture again tells how much that was.
            work(); val a = System.nanoTime(); scene.render(t).close(); val b = System.nanoTime(); scene.render(t).close(); val c = System.nanoTime()
            ms += ((b - a) - (c - b)).coerceAtLeast(0) / 1e6; paint += (c - b) / 1e6; worst += w to ms.last(); t += 16_666_667
            val search = holes.maxBy { it.width }
            if (w > 1100) assertEquals("the search field is in the middle above the list at $w", Columns.side + (w - Columns.side - 20) / 4f, search.center.x, 1.5f)
            assertTrue("it leaves room for the rest at $w", search.left > 140 && search.right < w - 138)
        }
        ms.sort(); paint.sort()
        fun ArrayList<Double>.at(share: Int) = "%.1f".format(this[(size * share / 100).coerceAtMost(size - 1)])
        println("resizing: putting it together took ${ms.at(50)} ms, ${ms.at(95)} in the slowest twentieth, ${ms.at(100)} at most; painting without a graphics card ${paint.at(50)}. Slowest at ${worst.drop(20).sortedByDescending { it.second }.take(8).map { "${it.first}: ${"%.0f".format(it.second)}" }}")
        assertTrue("a size is ready within a picture of the screen: ${ms.at(50)} ms", ms[ms.size / 2] < 16)
    }

    /** The bar at the edge of a list is there while it scrolls and two seconds longer, and while the mouse is at the edge. */
    @Test fun scrollBarGoesAway() {
        Ui.details = 1; frames(30); mouse(PointerEventType.Move, 420f, 600f); frames(5)
        // How long the bar of the list is, and the one of the details beside it: where the strip at the edge isn't what is behind it.
        fun bars(): Pair<Int, Int> {
            return picture { b ->
                fun long(x: Int, behind: Int) = (100..740).count { y -> b.getColor(x, y) != b.getColor(behind, y) }
                long(719, 711) to long(1223, 1216)
            }
        }
        fun wait(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; while (System.nanoTime() < end) { frames(1); Thread.sleep(8) } }
        fun wheel(x: Float) { scene.sendPointerEvent(PointerEventType.Scroll, Offset(x, 600f), scrollDelta = Offset(0f, 2f), timeMillis = t / 1_000_000); frames(12) }
        assertEquals("no bars before anything moves", 0 to 0, bars())
        wheel(420f); bars().let { assertTrue("only the one of the list that scrolls: $it", it.first > 100 && it.second == 0) }
        wait(1500); assertTrue("still there after a second and a half", bars().first > 100)
        wheel(420f); wait(1500); assertTrue("the two seconds begin again with every scroll", bars().first > 100)
        wait(1500); assertEquals("gone after two", 0 to 0, bars())
        mouse(PointerEventType.Move, 1000f, 600f); wheel(1000f); bars().let { assertTrue("the details have their own: $it", it.first == 0 && it.second > 100) }
        // At the edge it comes back to be taken, and stays as long as the mouse is there.
        mouse(PointerEventType.Move, 719f, 600f); frames(12); wait(2700)
        bars().let { assertTrue("there for the mouse: $it", it.first > 100 && it.second == 0) }
        val before = Ui.details; drag(719f, 200f, 0); assertEquals(before, Ui.details)
        mouse(PointerEventType.Move, 420f, 600f); wait(2900); assertEquals("and gone after it", 0 to 0, bars())
    }

    /** While nothing goes on nothing is drawn either, whatever waits in the list: a window that draws all the time keeps the computer busy. */
    @Test fun restsWhenNothingMoves() {
        val one = DownloadStore.get(1)!!
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        Status.entries.filter { it != Status.DOWNLOADING && it != Status.CONNECTING && it != Status.SAVING }.forEachIndexed { i, st -> DownloadStore.add(one.copy(id = 60L + i, fileName = "$st.zip", status = st, speed = 0, downloadedBytes = one.totalBytes / (i + 2))) }
        DownloadStore.add(one.copy(id = 80, kind = com.surge.dm.data.Kind.TORRENT, fileName = "Nobody yet", status = Status.PAUSED, speed = 0, totalBytes = -1, downloadedBytes = 0, segments = emptyList()))
        for (details in listOf(null, 60L, 61L)) {
            Ui.details = details; frames(120)
            val end = System.currentTimeMillis() + 8_000
            var still = 0
            while (still < 30 && System.currentTimeMillis() < end) { frames(1); Thread.sleep(4); still = if (scene.hasInvalidations()) 0 else still + 1 }
            assertTrue("it rests with the details of $details", still >= 30)
        }
    }

    /** The line of something that is through is flat, also if it was through in no time. */
    @Test fun lineGetsFlat() {
        var now by androidx.compose.runtime.mutableStateOf(0f to true)
        val line = ImageComposeScene(300, 40, Density(1f), screen) { SurgeTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(top = 10.dp)) { com.surge.dm.ui.components.WavyProgress(now.first, now.second) } } }
        fun run(n: Int) = repeat(n) { work(); line.render(t).close(); t += 16_666_667; Thread.sleep(2) }
        fun height(): Int = line.render(t).use { i -> val b = org.jetbrains.skia.Bitmap.makeFromImage(i); (0 until 40).count { y -> (20 until 180).any { x -> b.getColor(x, y) != b.getColor(0, 0) } } }
        try {
            run(20); now = 0.5f to true; run(120); val wavy = height()
            now = 0.5f to false; run(120); val flat = height()
            assertTrue("$wavy, then $flat", flat in 3..6 && wavy > flat + 2)
            for (quick in 1..40 step 3) { now = 0.5f to true; run(quick); now = 0.5f to false; run(140); assertEquals("moved for $quick pictures", flat, height()) }
            for (quick in 1..40 step 3) { now = 0f to true; run(90); now = 1f to true; run(quick); now = 1f to false; run(140); assertEquals("through after $quick pictures", flat, height()) }
        } finally { line.close() }
    }

    /** The round sign at the corner of a picture stands out of it, and is whole: at rest, and while something fades. */
    @Test fun signIsWhole() {
        val film = DownloadStore.get(10)!!.copy(id = 50)
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(320, 180, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { createGraphics().run { color = java.awt.Color(200, 30, 30); fillRect(0, 0, 320, 180); dispose() } }, "png", it) }.toByteArray()
        java.io.File(App.ctx.filesDir, "thumbs").apply { mkdirs() }.resolve("50").writeBytes(png)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; DownloadStore.add(film)
        fun colours(): (Int, Int) -> Int = picture { b -> val w = 330; val all = IntArray(w * 230) { b.getColor(it % w, it / w) }; { x, y -> all[y * w + x] } }
        // The picture's middle is red once it's there; its corner is at 256, 163.
        fun red(c: Int) = (c shr 16 and 255) > 150 && (c shr 8 and 255) < 90
        val end = System.currentTimeMillis() + 8000
        var now = colours()
        while (!red(now(275, 180)) && System.currentTimeMillis() < end) { Thread.sleep(10); now = colours() }
        assertTrue("the picture is there", red(now(275, 180)))
        frames(40); now = colours()
        val row = now(316, 187); val sign = now(306, 205)
        assertTrue("the sign's right edge is drawn", sign != row); assertEquals("and its lower one", sign, now(298, 213)); assertEquals("it is round", row, now(307, 214))
        // The mouse goes there and away again: whatever is left of the sign fades with all of it.
        mouse(PointerEventType.Move, 280f, 187f); frames(40)
        colours().let { assertEquals("the box to select it instead", it(312, 187), it(306, 205)) }
        mouse(PointerEventType.Move, 700f, 500f)
        var half = 0
        repeat(40) { val c = colours(); val edge = c(306, 205); if (edge != c(312, 187) && edge != sign) half++ }
        assertTrue("its edge fades in like the rest: $half", half >= 3); assertEquals(sign, colours()(306, 205))
        // A click there selects it.
        click(280f, 187f); assertEquals(setOf(50L), Ui.selected)
        java.io.File(App.ctx.filesDir, "thumbs/50").delete()
    }

    /** A picture in the details that is held is shown large over the window, until it's let go. The button at its corner saves it. */
    @Test fun holdingAPictureShowsItLarge() {
        val dir = java.nio.file.Files.createTempDirectory("surge-peek").toFile()
        val film = DownloadStore.get(10)!!.copy(id = 60, dir = dir.path, fileName = "Pier.mp4")
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(1280, 720, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { createGraphics().run { color = java.awt.Color(200, 30, 30); fillRect(0, 0, 1280, 720); dispose() } }, "png", it) }.toByteArray()
        val kept = java.io.File(App.ctx.filesDir, "thumbs").apply { mkdirs() }
        listOf("60", "60.big").forEach { kept.resolve(it).writeBytes(png) }
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; DownloadStore.add(film); Ui.details = 60
        fun red(x: Int, y: Int): Boolean { val c = picture { it.getColor(x, y) }; return (c shr 16 and 255) > 150 && (c shr 8 and 255) < 90 }
        fun until(what: String, yes: () -> Boolean) { val end = System.currentTimeMillis() + 8000; while (!yes()) { assertTrue(what, System.currentTimeMillis() < end); frames(1); Thread.sleep(5) } }
        fun saved() = dir.listFiles()!!.filter { it.extension == "png" }
        until("the picture is there") { red(980, 260) }; frames(40)
        assertFalse(red(420, 400))
        // A click isn't enough.
        click(980f, 260f); repeat(20) { frames(1); Thread.sleep(20) }; assertEquals(null, Ui.peek)
        mouse(PointerEventType.Press, 980f, 260f, true); until("it comes up") { Ui.peek != null }; frames(60)
        assertTrue("over the list too", red(300, 300) && red(620, 396)); assertFalse("with something of the window around it", red(10, 400) || red(620, 780))
        Thread.sleep(300); frames(5); assertTrue(Ui.peek != null)
        mouse(PointerEventType.Release, 980f, 260f); frames(60)
        assertEquals("gone when let go", null, Ui.peek); assertFalse(red(300, 300)); assertEquals(60L, Ui.details); assertTrue("nothing saved", saved().isEmpty())
        // It lies in the very middle of the window, alone.
        fun middle(w: Int, h: Int) {
            scene.constraints = Constraints.fixed(w, h); frames(30); val x0 = w - 260; mouse(PointerEventType.Move, x0.toFloat(), 260f); assertTrue(red(x0, 260))
            mouse(PointerEventType.Press, x0.toFloat(), 260f, true); until("again") { Ui.peek != null }; frames(80)
            val (across, down) = picture { b -> fun r(x: Int, y: Int) = b.getColor(x, y).let { c -> (c shr 16 and 255) > 150 && (c shr 8 and 255) < 90 }
                (0 until w).filter { r(it, h / 2) } to (0 until h).filter { r(w / 2, it) } }
            assertEquals("as far from the left as from the right at $w", across.first().toFloat(), (w - 1 - across.last()).toFloat(), 1f)
            assertEquals("as far from the top as from the bottom at $w", down.first().toFloat(), (h - 1 - down.last()).toFloat(), 1f)
            // Nothing is around it: below it, all is as dark as beside it.
            picture { b -> val y = down.last() + (h - down.last()) / 2; for (x in w / 2 - 90..w / 2 + 90 step 3) assertTrue("nothing below it", b.getColor(x, y).let { (it shr 8 and 255) < 130 }) }
            // Wherever it's let go, nothing is saved.
            mouse(PointerEventType.Move, w / 2f, down.last() + 24f, true); frames(10); mouse(PointerEventType.Release, w / 2f, down.last() + 24f); frames(60); assertEquals(null, Ui.peek)
            repeat(10) { frames(1); Thread.sleep(20) }; assertTrue(saved().isEmpty())
        }
        middle(1000, 700); middle(1240, 792)
        // The button at its corner.
        mouse(PointerEventType.Move, 980f, 260f); frames(30)
        val pic = IntArray(2).also { p -> p[0] = (980..1239).last { red(it, 260) }; p[1] = (260..700).last { red(1000, it) } }
        assertFalse("the button is there", red(pic[0] - 30, pic[1] - 30))
        click(pic[0] - 30f, pic[1] - 30f); until("saved by the button") { saved().isNotEmpty() }; repeat(20) { frames(1); Thread.sleep(20) }; assertEquals(null, Ui.peek)
        // It's gone with its download, also while it is held.
        mouse(PointerEventType.Press, 980f, 260f, true); until("once more") { Ui.peek != null }; frames(30)
        DownloadStore.remove(60); until("gone") { Ui.peek == null }; mouse(PointerEventType.Release, 980f, 260f); frames(5)
        listOf("60", "60.big").forEach { kept.resolve(it).delete() }; dir.deleteRecursively()
    }

    /** The list of the settings scrolls, its lines keep their height, and the page that is open is in sight when the settings open. */
    @Test fun settingsListScrolls() {
        Ui.openSettings(); Ui.page = Page.LOOK; frames(60)
        // The marked line has a colour that no other has. Beside its text, and not at its round corners.
        fun chosen(): IntRange? = picture { b -> (104..738).filter { y -> b.getColor(382, y).let { c -> (c and 255) - (c shr 16 and 255) > 10 } }.let { if (it.size < 30) null else it.first()..it.last() } }
        val first = chosen()!!; assertEquals("its line is 68 high", 67f, (first.last - first.first).toFloat(), 2f)
        repeat(12) { scene.sendPointerEvent(PointerEventType.Scroll, Offset(270f, 500f), scrollDelta = Offset(0f, 3f), timeMillis = t / 1_000_000); frames(8) }
        click(270f, 700f); frames(30); assertEquals("the last line", Page.ABOUT, Ui.page); val last = chosen()!!
        assertEquals("as high as the first", 67f, (last.last - last.first).toFloat(), 2f); assertEquals("it ends where the page does", 736f, last.last.toFloat(), 3f)
        click(270f, 640f); frames(30); assertEquals("the one above it", Page.UPDATES, Ui.page)
        // Closed and opened again: there it is.
        for (p in listOf(Page.UPDATES, Page.ABOUT, Page.LOOK)) { Ui.closeSettings(); frames(60); Ui.openSettings(); Ui.page = p; frames(80); assertTrue("$p is in sight", chosen()!!.let { it.last - it.first > 64 }) }
    }

    /** While Surge asks GitHub for a newer version the window lives on, and the sign that it is busy moves. */
    @Test fun checkingForUpdatesMoves() {
        val calls = AtomicInteger(); val wait = AtomicInteger()
        val slow = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) slow.accept().let { c -> calls.incrementAndGet(); kotlin.concurrent.thread(isDaemon = true) { runCatching {
            Thread.sleep(wait.toLong()); c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray()); c.close() } } } } }
        val updates = com.surge.dm.engine.Updates
        updates.resetForTests(); updates.init(App.ctx); updates.from = "http://127.0.0.1:${slow.localPort}/updates.json"
        /** Presses Check, and tells how long Surge was seen to look, the longest time the window stood still, and how many pictures it showed. */
        fun check(): Triple<Long, Long, Int> {
            var longest = 0L; val seen = HashSet<Int>(); val before = calls.get(); val began = System.nanoTime()
            click(1026f, 204f)
            while (System.nanoTime() - began < 8_000_000_000L) {
                val a = System.nanoTime(); val look = updates.state.value is com.surge.dm.engine.Updates.State.Looking
                if (!look && calls.get() > before) break
                picture { b -> var h = 7; for (x in 1006..1046 step 2) for (y in 184..224 step 2) h = h * 31 + b.getColor(x, y); if (look) seen += h }
                longest = maxOf(longest, System.nanoTime() - a); Thread.sleep(6)
            }
            assertEquals("asked once", before + 1, calls.get())
            return Triple((System.nanoTime() - began) / 1_000_000, longest / 1_000_000, seen.size)
        }
        try {
            Ui.openSettings(); Ui.page = Page.UPDATES; frames(60)
            wait.set(2500); check().let { (took, still, pictures) ->
                assertTrue("it waits for the answer: $took ms", took >= 2500); assertTrue("the window doesn't: $still ms", still < 2000); assertTrue("it moves: $pictures pictures", pictures > 20) }
            frames(10); wait.set(0); check().let { (took, _, pictures) -> assertTrue("seen, even if the answer is there at once: $took ms", took in 1_150..4_000); assertTrue("$pictures", pictures > 10) }
        } finally { slow.close(); updates.resetForTests() }
    }

    /** The mouse on Minimize, Maximize and Close can be seen, in every colour. */
    @Test fun windowButtonsLightUp() {
        val old = Triple(Prefs.colors.value, Prefs.theme.value, Prefs.pureBlack.value); val faint = ArrayList<String>()
        try {
            for (c in com.surge.dm.ui.theme.Colors.entries) for (look in 1..3) {
                Prefs.colors.set(c.id); Prefs.theme.set(if (look == 1) 1 else 2); Prefs.pureBlack.set(look == 3)
                mouse(PointerEventType.Move, 600f, 700f); frames(30)
                fun light(x: Int) = picture { it.getColor(x, 6) }.let { ((it shr 16 and 255) * 3 + (it shr 8 and 255) * 6 + (it and 255)) / 10 }
                for (i in 0..2) {
                    val x = 1240 - 138 + 46 * i; val rest = light(x + 6)
                    mouse(PointerEventType.Move, x + 23f, 17f); frames(12); val on = light(x + 6); mouse(PointerEventType.Press, x + 23f, 17f, true); frames(2); val down = light(x + 6)
                    mouse(PointerEventType.Move, 600f, 700f, true); mouse(PointerEventType.Release, 600f, 700f); frames(12)
                    if (abs(on - rest) < 14 || i < 2 && abs(down - on) < 6) faint += "${c.id}/$look button $i: $rest $on $down"
                    assertEquals("dark again", rest, light(x + 6))
                }
            }
        } finally { Prefs.colors.set(old.first); Prefs.theme.set(old.second); Prefs.pureBlack.set(old.third) }
        assertTrue(faint.toString(), faint.isEmpty())
    }

    /** Escape closes the settings at once where the list and the page are both there, and goes back to the list first where they aren't. */
    @OptIn(InternalComposeUiApi::class)
    @Test fun escapeClosesTheSettings() {
        fun escape() { assertTrue(keys(KeyEvent(Key.Escape, KeyEventType.KeyDown), frame)); frames(3) }
        Ui.openSettings(); frames(20)
        Ui.page = Page.NETWORK; Ui.inPage = true; frames(3)
        escape(); assertFalse(Ui.settings)
        scene.constraints = Constraints.fixed(640, 480); frames(5)
        Ui.openSettings(); frames(20)
        Ui.page = Page.NETWORK; Ui.inPage = true; frames(3)
        Ui.find = "speed"; frames(3)
        escape(); assertEquals("", Ui.find); assertTrue(Ui.settings && Ui.inPage)
        escape(); assertTrue(Ui.settings && !Ui.inPage)
        escape(); assertFalse(Ui.settings)
    }

    /** With a menu open, Escape is for the menu, not for the details behind it. */
    @OptIn(InternalComposeUiApi::class)
    @Test fun escapeClosesTheMenuFirst() {
        Ui.details = 1; frames(20)
        val right = PointerButtons(isSecondaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Move, Offset(500f, 190f), timeMillis = t / 1_000_000)
        scene.sendPointerEvent(PointerEventType.Press, Offset(500f, 190f), buttons = right, button = PointerButton.Secondary, timeMillis = t / 1_000_000); frames(1)
        scene.sendPointerEvent(PointerEventType.Release, Offset(500f, 190f), buttons = PointerButtons(), button = PointerButton.Secondary, timeMillis = t / 1_000_000); frames(20)
        assertEquals(1, Sheets.menus.size)
        val escape = KeyEvent(Key.Escape, KeyEventType.KeyDown)
        assertTrue(keys(escape, frame)); frames(20)
        assertEquals(0, Sheets.menus.size); assertEquals(1L, Ui.details)
        assertTrue(keys(escape, frame)); assertEquals(null, Ui.details)
    }

    @Test fun columnsFollowTheMouseAndStay() {
        val before = Columns.progress.now
        drag(1240f - 10 - 16 - 16 - 42 - 22 - before - 11 + 0f, 85f, -120)
        assertTrue("wider: $before to ${Columns.progress.now}", abs(Columns.progress.now - before - 120) <= 14)
        val share = Prefs.progressWidth.value
        assertTrue(share > 0)
        // In a wider window it takes its share of the room.
        val old = Columns.progress.now
        scene.constraints = Constraints.fixed(1700, 792); frames(3)
        assertTrue(Columns.progress.now > old)
        scene.constraints = Constraints.fixed(1240, 792); frames(3)
        assertEquals(old.toFloat(), Columns.progress.now.toFloat(), 2f)
        // Never so far that there is nothing left of the names.
        val x = 1240f - 10 - 16 - 16 - 42 - 22 - Columns.progress.now - 11
        drag(x, 85f, -700)
        assertTrue("${Columns.progress.now}", Columns.progress.now < 700)
        // Two clicks put it back.
        val y = 1240f - 10 - 16 - 16 - 42 - 22 - Columns.progress.now - 11
        click(y, 85f); frames(4); click(y, 85f); frames(30)
        assertEquals(0, Prefs.progressWidth.value); assertEquals(before, Columns.progress.now)
    }

    @Test fun theSideBarOpensAndCloses() {
        drag(223f, 425f, 60)
        assertEquals(Columns.SIDE + 60f, Columns.side.toFloat(), 14f); assertEquals(Columns.side, Prefs.sideWidth.value)
        click(44f, 30f); frames(60)
        assertFalse(Prefs.sideOpen.value)
        click(44f, 30f); frames(60)
        assertTrue(Prefs.sideOpen.value)
        // In a narrow window it's closed, can be opened for a while, and doesn't change what was chosen.
        scene.constraints = Constraints.fixed(900, 792); frames(40)
        click(44f, 30f); frames(40)
        assertTrue(Ui.sideOver); assertTrue(Prefs.sideOpen.value)
        click(120f, 90f + 48f); frames(5)
        assertEquals(Type.VIDEO, Ui.type)
    }

    /** The search field stands in the middle above the list, wherever that is, and in every single picture on the way there. */
    @Test fun theSearchFieldFollowsTheList() {
        fun check(what: String, side: Int, list: Int) = assertEquals(what, side + list / 2f, holes.maxBy { it.width }.center.x, 1.5f)
        for (w in listOf(1240, 1920)) {
            scene.constraints = Constraints.fixed(w, 792); Ui.details = null; Prefs.sideOpen.set(true); frames(60)
            check("$w", 228, w - 238)
            Prefs.sideOpen.set(false); frames(60); check("$w, only icons", 76, w - 86)
            Ui.details = 1; frames(60); check("$w, only icons, with details", 76, (w - 96) / 2)
            Prefs.sideOpen.set(true); frames(60); check("$w, with details", 228, (w - 248) / 2)
        }
        // On the way: the list says itself how wide it is.
        val seen = HashSet<Int>()
        for (open in listOf(null, 1L)) {
            Ui.details = open
            repeat(40) { frames(1); val list = Columns.row + 28; seen += list; check("list $list", 228, list) }
        }
        assertTrue("it glides: $seen", seen.size > 12)
        // In a small window it's above the only thing there is.
        scene.constraints = Constraints.fixed(700, 600); Ui.details = null; frames(60); check("small", 76, 700 - 86)
        Ui.details = 1; frames(60); check("small, with details", 76, 700 - 86)
    }

    /** What one download shows doesn't stay when another one is opened. */
    @Test fun eachDownloadHasItsOwnDetails() {
        fun colour(w: Int, h: Int, c: Int) = com.surge.dm.platform.Pictures.of(IntArray(2 + w * h) { if (it == 0) w else if (it == 1) h else c })!!
        val folder = java.io.File(App.ctx.filesDir, "thumbs").apply { mkdirs() }
        // 2 is a torrent without any picture, 10 a film, 7 a song.
        java.io.File(folder, "10").writeBytes(com.surge.dm.platform.Pictures.encode(colour(480, 270, 0xFFD02020.toInt()))!!); java.io.File(folder, "10.big").writeBytes(com.surge.dm.platform.Pictures.encode(colour(1280, 720, 0xFFD02020.toInt()))!!)
        java.io.File(folder, "7").writeBytes(com.surge.dm.platform.Pictures.encode(colour(226, 226, 0xFF20A030.toInt()))!!); java.io.File(folder, "7.big").writeBytes(com.surge.dm.platform.Pictures.encode(colour(1200, 1200, 0xFF20A030.toInt()))!!)
        com.surge.dm.engine.Thumbs.forget()
        /** How much of the details has these colours: red of the film, green of the song. */
        fun seen(id: Long): Pair<Int, Int> {
            Ui.details = id; repeat(12) { frames(6); Thread.sleep(25) }
            val b = org.jetbrains.skia.Bitmap.makeFromImage(scene.render(t)); var red = 0; var green = 0
            for (x in 740 until 1230 step 4) for (y in 60 until 780 step 4) b.getColor(x, y).let { c -> val r = c ushr 16 and 255; val g = c ushr 8 and 255; val u = c and 255; if (r > 180 && g < 70 && u < 70) red++; if (g > 140 && r < 80 && u < 90) green++ }
            return red to green
        }
        assertEquals(0 to 0, seen(2))
        seen(10).let { assertTrue("the film's picture: $it", it.first > 4000 && it.second == 0) }
        assertEquals("the torrent has none", 0 to 0, seen(2))
        seen(7).let { assertTrue("the song's cover: $it", it.first == 0 && it.second > 1200) }
        seen(10).let { assertTrue("the film's again: $it", it.first > 4000 && it.second == 0) }
        assertEquals("neither has any other", 0 to 0, seen(4)); assertEquals(0 to 0, seen(2))
        // At once, and not only after a while: the first picture on the screen is right already.
        Ui.details = 10; frames(30); Ui.details = 2; frames(1)
        val b = org.jetbrains.skia.Bitmap.makeFromImage(scene.render(t)); assertTrue((740 until 1230 step 4).none { x -> (60 until 780 step 4).any { y -> b.getColor(x, y).let { c -> (c ushr 16 and 255) > 180 && (c ushr 8 and 255) < 70 } } })
    }

    /** YouTube didn't believe that nobody is a robot. That can be different a moment later, without typing the link again. */
    @Test fun tryAgain() {
        val dir = java.nio.file.Files.createTempDirectory("surge-again").toFile(); val yt = FakeYtDlp(dir).apply { install() }
        com.surge.dm.engine.youtube.YouTube.init(App.ctx); com.surge.dm.engine.youtube.YouTube.fresh()
        fun wait(what: String, ok: () -> Boolean) { repeat(400) { if (ok()) { frames(40); return }; frames(2); Thread.sleep(20) }; org.junit.Assert.fail(what + ": " + yt.calls) }
        try {
            yt.on("watch?v=xbuwOIJ-WUI", err = "ERROR: [youtube] xbuwOIJ-WUI: Sign in to confirm you\u2019re not a bot. Use --cookies")
            Ui.over = com.surge.dm.ui.Over.Add(com.surge.dm.ui.AddRequest("https://youtu.be/xbuwOIJ-WUI?si=9twdqXg6EUydpjF9"))
            wait("asked in every way") { yt.calls.size == 3 }; Thread.sleep(300); frames(60)
            assertEquals("not by itself", 3, yt.calls.size)
            click(881f, 306f)
            wait("asked once more") { yt.calls.size == 6 }
        } finally { Ui.over = null; frames(20); com.surge.dm.engine.youtube.YtDlp.command = null; com.surge.dm.engine.youtube.YtDlp.forget(); dir.deleteRecursively() }
    }

    /** Opens New download with a post of these photos, and waits until all of it is there. */
    private fun withPost(names: List<String>, video: Boolean = false, look: (TestSite) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("surge-post").toFile(); val yt = FakeYtDlp(dir).apply { install() }; val site = TestSite()
        try {
            site.post(names, if (video) yt else null)
            Ui.over = com.surge.dm.ui.Over.Add(com.surge.dm.ui.AddRequest(site.base + "/posts/1"))
            val want = names.size + if (video) 1 else 0
            repeat(400) { if (site.hits.count { h -> h.path.startsWith("/p/") } < want) { frames(2); Thread.sleep(20) } }
            Thread.sleep(300); frames(60); look(site)
        } finally {
            Ui.over = null; frames(20); site.close(); dir.deleteRecursively()
            com.surge.dm.engine.youtube.Sites.hosts -= "127.0.0.1"; com.surge.dm.engine.youtube.Posts.more = emptyMap(); com.surge.dm.engine.youtube.Posts.facebook = "https://www.facebook.com"
            com.surge.dm.engine.youtube.YtDlp.command = null; com.surge.dm.engine.youtube.YtDlp.forget()
        }
    }
    private fun added(before: Set<Long>) = DownloadStore.items.value.filter { it.id !in before }.sortedBy { it.fileName }

    /** The photos of a post are chosen one by one, and only those are saved. */
    @Test fun photosOfAPost() {
        val before = DownloadStore.items.value.map { it.id }.toSet(); val all = listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album")
        withPost(all) { site ->
            click(860f, 678f); assertTrue("nothing is chosen, so nothing starts", Ui.over != null && added(before).isEmpty())
            click(537f, 435f); click(702f, 435f); frames(30); click(537f, 435f); click(372f, 435f); frames(30) // 2, 3, not 2, 1
            click(860f, 678f); frames(20)
            assertEquals(listOf("An evening at the harbour (1).jpg", "An evening at the harbour (3).jpg"), added(before).map { it.fileName }); assertTrue("it closes", Ui.over == null)
            added(before).forEach { assertEquals(com.surge.dm.data.Kind.HTTP, it.kind); assertEquals(com.surge.dm.data.Category.IMAGE, it.category); assertEquals(it.url, it.poster) }
            val end = System.currentTimeMillis() + 15_000; while (added(before).any { it.status != Status.COMPLETED } && System.currentTimeMillis() < end) { frames(1); Thread.sleep(20) }
            assertEquals(listOf("harbour", "ferry").map { java.io.File("src/test/resources/pictures/$it.jpg").length() }, added(before).map { it.file.length() })
            assertEquals("the same photo behind every address", listOf("/p/harbour.jpg?n=0", "/p/ferry.jpg?n=2"), added(before).map { it.url.removePrefix(site.base) })
        }
        added(before).forEach { com.surge.dm.engine.DownloadEngine.delete(it.id, deleteFile = true) }
    }

    /** "Select all" of a post with a video means the video and the photos, and not the video's sound once more. */
    @Test fun allOfAPost() {
        val before = DownloadStore.items.value.map { it.id }.toSet()
        withPost(listOf("harbour", "crane", "storm", "tide"), video = true) {
            click(901f, 376f); frames(30); click(860f, 678f); frames(20)
            assertEquals(listOf("An evening at the harbour (1).jpg", "An evening at the harbour (2).jpg", "An evening at the harbour (3).jpg", "An evening at the harbour (4).jpg", "Night ferry leaves the harbour.mp4"), added(before).map { it.fileName })
        }
        added(before).forEach { com.surge.dm.engine.DownloadEngine.delete(it.id, deleteFile = true) }
    }

    /** One photo, or one video with its sound: what was meant is ticked already. */
    @Test fun onlyOneThing() {
        val before = DownloadStore.items.value.map { it.id }.toSet()
        withPost(listOf("harbour")) { click(860f, 678f); frames(20); assertEquals(listOf("An evening at the harbour.jpg"), added(before).map { it.fileName }) }
        added(before).forEach { com.surge.dm.engine.DownloadEngine.delete(it.id, deleteFile = true) }; frames(5)
        withPost(emptyList(), video = true) { click(860f, 678f); frames(20); assertEquals(listOf("Night ferry leaves the harbour.mp4"), added(before).map { it.fileName }) }
        added(before).forEach { com.surge.dm.engine.DownloadEngine.delete(it.id, deleteFile = true) }
    }

    @Test fun whatWasFound() {
        fun f(c: com.surge.dm.data.Category, photo: Boolean = false, sound: Boolean = false, page: Boolean = true) = com.surge.dm.engine.grab.GrabFile("u" + System.nanoTime(), "n", c, photo = photo, soundOnly = sound,
            qualities = if (photo) emptyList() else listOf(com.surge.dm.data.StreamPick(false, null, "x", "x", 0, 1.0, page = page)))
        val video = f(com.surge.dm.data.Category.VIDEO); val sound = f(com.surge.dm.data.Category.MUSIC, sound = true); val song = f(com.surge.dm.data.Category.MUSIC); val photo = f(com.surge.dm.data.Category.IMAGE, photo = true)
        for ((files, said) in listOf(listOf(video, sound) to "1 video found", listOf(video, sound, photo, photo) to "1 video and 2 photos found", listOf(photo) to "1 photo found", listOf(photo, photo, sound) to "2 photos found", listOf(song) to "1 song found", listOf(sound) to "1 file found"))
            assertEquals(said, com.surge.dm.ui.counted(files))
        assertTrue(com.surge.dm.ui.exact(listOf(video, sound, photo))); assertFalse("something from around it", com.surge.dm.ui.exact(listOf(video, f(com.surge.dm.data.Category.VIDEO, page = false)))); assertFalse(com.surge.dm.ui.exact(emptyList()))
    }

    /** Whatever the side bar leaves is shared half and half, until the user drags the line between them. Two clicks bring that back. */
    @Test fun theDetailsTakeHalf() {
        Ui.details = 1
        fun half(w: Int, side: Int) = assertEquals("at $w beside $side", (w - side - 20) / 2f, Columns.details.now.toFloat(), 1.5f)
        for (w in listOf(1240, 1920, 2560)) { scene.constraints = Constraints.fixed(w, 792); frames(20); half(w, Columns.SIDE) }
        Prefs.sideOpen.set(false); frames(60); half(2560, 76)
        scene.constraints = Constraints.fixed(1240, 792); frames(10); half(1240, 76)
        // Closed and opened, also the other way before it's done.
        Ui.details = null; frames(4); Ui.details = 1; frames(4); Ui.details = null; frames(60); Ui.details = 2; frames(60); half(1240, 76)
        val had = Columns.details.now
        drag(1240f - 10 - had - 5, 425f, 100)
        assertEquals(had - 100f, Columns.details.now.toFloat(), 14f); assertTrue(Prefs.detailsWidth.value > 0)
        val x = 1240f - 10 - Columns.details.now - 5
        click(x, 425f); frames(4); click(x, 425f); frames(30)
        half(1240, 76)
    }

    @Test fun closingAsksWhileSomethingIsDownloading() {
        Ui.close(); frames(10)
        assertTrue(Ui.leaving); assertFalse(Shutdown.closing.value); assertEquals(0, exits.get())
        // The question can be taken back, and nothing has happened.
        Ui.leaving = false; frames(5)
        assertTrue(DownloadStore.items.value.any { it.status == Status.DOWNLOADING })
        // Without downloads there is nothing to ask.
        DownloadStore.items.value.filter { it.status.isActive }.forEach { DownloadStore.remove(it.id) }
        assertTrue(TorrentEngine.seeding.value.isEmpty())
        assertFalse(com.surge.dm.ui.shutdownNeedsAsking())
    }
}
