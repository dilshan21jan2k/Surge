package com.surge.dm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Hub
import com.surge.dm.engine.link.Incoming
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.LinkHost
import com.surge.dm.engine.link.Offer
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.ui.Frame
import com.surge.dm.ui.Over
import com.surge.dm.ui.Page
import com.surge.dm.ui.PairingCode
import com.surge.dm.ui.Surge
import com.surge.dm.ui.Ui
import com.surge.dm.ui.codeColors
import com.surge.dm.ui.components.Glyphs
import com.surge.dm.ui.components.scheme
import com.surge.dm.ui.theme.Colors
import com.surge.dm.ui.theme.SurgeTheme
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Connecting devices and sending downloads with the mouse and the keys, with a real device on the other side. */
@OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
@RunWith(FreshSurge::class)
class LinkWindowTest {
    private val work: File by lazy { java.nio.file.Files.createTempDirectory("surge-linkwin").toFile() }
    private lateinit var scene: ImageComposeScene
    private var t = 0L
    private val tasks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
    private val screen = object : kotlinx.coroutines.CoroutineDispatcher() { override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { tasks += block } }
    @get:org.junit.Rule val onScreen = org.junit.rules.TestRule { test, _ -> object : org.junit.runners.model.Statement() {
        override fun evaluate() { var bad: Throwable? = null; javax.swing.SwingUtilities.invokeAndWait { try { test.evaluate() } catch (e: Throwable) { bad = e } }; bad?.let { throw it } }
    } }

    /** The other device. */
    private inner class Phone : LinkHost {
        override val name = "Blue phone"; override val kind = Device.PHONE; override val version = "1"
        val hub = Hub(File(work, "phone.json"), this)
        val came = CopyOnWriteArrayList<Pair<Offer, List<ByteArray>>>()
        @Volatile var wait = false
        override fun receive(from: Device, offer: Offer): Incoming {
            while (wait) Thread.sleep(20)
            val folder = File(work, "phone${System.nanoTime()}")
            return object : Incoming {
                override val title = offer.item.optString("fileName"); override val files = offer.parts.indices.map { File(folder, "$it") }
                override fun finish() { came += offer to files.map { it.readBytes() } }
                override fun drop() { folder.deleteRecursively() }
            }
        }
    }
    private val phone by lazy { Phone() }

    @Before fun up() {
        NetworkMonitor.setForTests(online = true)
        Prefs.receiveFreely.set(true); Prefs.receiveDir.set(""); Prefs.downloadDir.set(File(work, "dl").apply { mkdirs() }.path)
        Prefs.sideOpen.set(true); Prefs.theme.set(1); Prefs.colors.set("slate"); listOf(Prefs.progressWidth, Prefs.addedWidth, Prefs.detailsWidth, Prefs.sideWidth).forEach { it.set(0) }
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        Link.resetForTests(); Ui.resetForTests(); Shutdown.visible = true
        scene = ImageComposeScene(1240, 792, Density(1f), screen) { SurgeTheme { Surge(Frame()) } }
        frames(40)
    }
    @After fun down() {
        scene.close(); phone.hub.stop(); Link.cancelAll(); val end = System.currentTimeMillis() + 5000; while (Link.busy && System.currentTimeMillis() < end) Thread.sleep(20)
        Link.resetForTests(); DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; Ui.resetForTests(); Shutdown.resetForTests(); work.deleteRecursively()
    }

    private fun work() { while (true) (tasks.poll() ?: return).run() }
    private fun frames(n: Int) = repeat(n) { work(); scene.render(t).close(); t += 16_666_667 }
    private fun <T> picture(look: (org.jetbrains.skia.Bitmap) -> T): T { work(); return scene.render(t).use { i -> t += 16_666_667; org.jetbrains.skia.Bitmap.makeFromImage(i).use(look) } }
    private fun save(name: String) = System.getProperty("surge.shots")?.let { d -> work(); scene.render(t).use { File(d, "$name.png").writeBytes(it.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes) } }
    private fun until(what: String, seconds: Int = 20, yes: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!yes()) { if (System.currentTimeMillis() > end) { save("vain"); fail("Waited in vain: $what; over ${Ui.over}, ${Link.transfers.value}, ${Notifier.message.value}") }; frames(1); Thread.sleep(8) }
    }
    private fun mouse(kind: PointerEventType, x: Float, y: Float, down: Boolean = false, button: PointerButton = PointerButton.Primary) = scene.sendPointerEvent(
        kind, Offset(x, y), buttons = PointerButtons(isPrimaryPressed = down && button == PointerButton.Primary, isSecondaryPressed = down && button == PointerButton.Secondary), button = if (kind == PointerEventType.Move) null else button, timeMillis = t / 1_000_000,
    )
    private fun click(x: Int, y: Int, button: PointerButton = PointerButton.Primary) {
        mouse(PointerEventType.Move, x + 0f, y + 0f); frames(2); mouse(PointerEventType.Press, x + 0f, y + 0f, true, button); frames(2); mouse(PointerEventType.Release, x + 0f, y + 0f, button = button); frames(30)
    }
    private fun type(text: String) = text.forEach { c ->
        val e = java.awt.event.KeyEvent(javax.swing.JPanel(), java.awt.event.KeyEvent.KEY_TYPED, t / 1_000_000, 0, java.awt.event.KeyEvent.VK_UNDEFINED, c)
        scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = c.code, nativeEvent = e)); frames(2)
    }
    private fun press(k: Key) { scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyDown)); frames(1); scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyUp)); frames(20) }

    /** What a scanner reads in this part of the window. */
    private fun scan(b: org.jetbrains.skia.Bitmap, x0: Int, y0: Int, w: Int, h: Int): String? = read(ByteArray(w * h) { i -> light(b.getColor(x0 + i % w, y0 + i / w)).toInt().toByte() }, w, h)
    private fun light(c: Int) = 0.299 * (c shr 16 and 255) + 0.587 * (c shr 8 and 255) + 0.114 * (c and 255)
    private fun read(light: ByteArray, w: Int, h: Int): String? = runCatching {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(light, w, h, 0, 0, w, h, false))), mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))).text
    }.getOrNull()

    private fun link() {
        phone.hub.start(); Link.hubForTests().start(); Link.hubForTests().join(Invitation.read(phone.hub.invite()!!.text)!!)
        until("connected") { Link.near.value.isNotEmpty() && phone.hub.online.value.isNotEmpty() }
    }
    /** A half-finished download, as it stays when it's paused. */
    private fun half(id: Long = 1): ByteArray {
        val all = Random(id).nextBytes(6 shl 20); val have = 4 shl 20
        val item = DownloadItem(id = id, kind = Kind.HTTP, url = "https://releases.example.com/film$id.bin", fileName = "film$id.bin", dir = Prefs.downloadDir.value, threads = 4, createdAt = id, status = Status.PAUSED, totalBytes = all.size.toLong(), downloadedBytes = have.toLong(),
            resumable = true, queueKey = id, segments = listOf(com.surge.dm.data.Segment(0, all.size - 1L, have.toLong())))
        item.tempFile.apply { parentFile.mkdirs(); writeBytes(all.copyOf(have)) }
        DownloadStore.add(item); return all.copyOf(have)
    }

    @Test fun `the code that is shown can be scanned from the window`() {
        click(120, 709); assertTrue(Ui.settings); assertEquals("the line in the side bar", Page.DEVICES, Ui.page)
        click(697, 422); until("a code") { Link.invitation.value != null }; frames(30); save("code")
        val read = picture { scan(it, 260, 200, 320, 320) }
        assertEquals("what stands there is the invitation", Link.invitation.value!!.text, read)
        phone.hub.start(); phone.hub.join(Invitation.read(read!!)!!)
        until("closed by itself") { Ui.over == null }
        assertEquals("Connected with Blue phone", Notifier.message.value?.second); assertEquals(listOf("Blue phone"), Link.devices.value.map { it.name })
        until("the code is gone") { Link.invitation.value == null }
        until("there") { Link.near.value.isNotEmpty() }; frames(40); save("devices")
        // Forgotten again, in the menu of its card.
        click(1058, 213); save("cardmenu"); click(945, 308); save("forget"); click(779, 467); until("forgotten") { Link.devices.value.isEmpty() }
    }

    @Test fun `the name of this PC is changed here and seen there`() {
        Prefs.deviceName.set(""); link(); val usual = Link.usualName
        assertEquals(usual, phone.hub.devices.value.single().name)
        Ui.openDevices(); frames(60); save("names"); click(800, NAME); save("naming")
        // All of it is marked, so what is typed takes its place.
        type("Study PC"); press(Key.Enter); until("seen there") { phone.hub.devices.value.single().name == "Study PC" }
        assertEquals("Study PC", Prefs.deviceName.value); frames(30); save("named")
        // Nothing at all: what Windows calls it.
        click(800, NAME); repeat(8) { press(Key.Backspace) }; save("unnamed"); press(Key.Enter); until("as before") { phone.hub.devices.value.single().name == usual }
        assertEquals("", Prefs.deviceName.value)
    }

    @Test fun `a code is over after five minutes and when the window closes, and there is a new one`() {
        Ui.openDevices(); frames(60); click(697, 422); until("a code") { Link.invitation.value != null }
        val first = Link.invitation.value!!.code
        Link.hubForTests().closeInvitation(); until("over") { Link.invitation.value == null }; frames(30); save("expired")
        click(423, 399); until("a new one") { Link.invitation.value != null }; assertTrue(first != Link.invitation.value!!.code || first == "000000")
        frames(30); click(917, 611); until("closed") { Ui.over == null }; assertTrue("the settings stay", Ui.settings)
        until("nobody can use it any more") { Link.invitation.value == null }
    }

    @Test fun `the code of another device is typed with the keys`() {
        phone.hub.start(); val code = phone.hub.invite()!!.code
        Ui.openDevices(); frames(60); click(858, 422); assertEquals(Over.TypeCode, Ui.over); frames(30)
        // A wrong one first. Enter does nothing before there are six.
        val wrong = "%06d".format((code.toInt() + 111_111) % 1_000_000)
        type(wrong.take(5)); press(Key.Enter); frames(20); assertEquals(Over.TypeCode, Ui.over); assertTrue(phone.hub.invitation.value!!.code == code)
        type("a " + wrong.last()); save("typed"); press(Key.Enter)
        until("the other one shows another code now") { phone.hub.invitation.value?.code.let { it != null && it != code } }
        until("it can be typed again", 30) { frames(5); picture { b -> (600..1000).any { x -> b.getColor(x, 430).let { c -> (c shr 16 and 255) > 150 && (c shr 8 and 255) < 70 } } } || Ui.over == null }
        assertEquals("still open", Over.TypeCode, Ui.over); assertTrue(Link.devices.value.isEmpty()); save("wrong")
        val now = phone.hub.invitation.value!!.code
        repeat(6) { press(Key.Backspace) }
        // Two parts, as it is shown.
        type(now.take(3) + " " + now.drop(3)); press(Key.Enter)
        until("linked", 30) { Ui.over == null }
        assertEquals("Connected with Blue phone", Notifier.message.value?.second); assertEquals(1, Link.devices.value.size)
    }

    @Test fun `a download moves with two clicks, and the window says how it went`() {
        val had = half(); link(); Ui.details = 1; frames(60); save("details")
        phone.wait = true
        click(980, 347); assertTrue("the window to choose", Ui.over is Over.Send); frames(20); save("send")
        click(772, 625); until("it's asked") { Link.transfers.value.any { it.phase == Phase.ASKING } }; assertTrue(Ui.over is Over.Transfers)
        frames(30); save("sending"); phone.wait = false
        until("moved") { DownloadStore.get(1) == null }; until("said in the window") { Link.transfers.value.singleOrNull()?.phase == Phase.DONE }; frames(40); save("moved")
        assertNull("not said twice", Link.notice.value)
        val (offer, files) = phone.came.single(); assertEquals("film1.bin", offer.item.getString("fileName")); assertTrue(files.any { f -> f.size == had.size && f.contentEquals(had) })
        click(620, 594); until("closed") { Ui.over == null }; until("over") { Link.transfers.value.isEmpty() }
    }

    @Test fun `it can be cancelled above the list, and stays as it was`() {
        half(); link(); val before = DownloadStore.get(1)!!; phone.wait = true
        // From the menu of the right mouse button.
        click(500, 187, PointerButton.Secondary); save("menu"); click(615, 256); assertTrue("${Ui.over}", Ui.over is Over.Send); frames(20)
        save("menusend"); click(772, 625); until("on its way") { Link.transfers.value.any { it.phase == Phase.ASKING } }
        frames(20); save("hide"); click(721, 612); assertNull(Ui.over); frames(40); save("banner")
        click(1169, 101); until("cancelled") { Link.transfers.value.none { !it.phase.over } }
        phone.wait = false
        until("its place is given back") { DownloadStore.get(1)?.status == Status.PAUSED && !com.surge.dm.engine.DownloadEngine.isLent(1) }
        assertEquals(before.downloadedBytes, DownloadStore.get(1)!!.downloadedBytes); assertTrue(phone.came.isEmpty())
    }

    @Test fun `several downloads that are marked go together, and nobody can send one twice`() {
        half(1); half(2); half(3); link(); phone.wait = true; frames(40)
        click(280, 187); click(280, 341); assertEquals(setOf(1L, 3L), Ui.selected); frames(20); save("marked")
        click(1107, 125); val s = Ui.over as Over.Send; assertEquals(listOf(1L, 3L), s.ids.sorted()); frames(20); save("several")
        Ui.over = null; frames(20)
        val sent = Link.send(listOf(1L, 3L), Link.near.value.first(), linkOnly = false, move = true); until("the first one") { Link.transfers.value.any { it.phase == Phase.ASKING } }
        frames(20); assertEquals("only the one that isn't", listOf(2L), com.surge.dm.ui.sendable(listOf(1, 2, 3))); assertEquals(2, sent.size)
        Link.unwatch(sent) // its window is closed: from here on it is said at the bottom left
        phone.wait = false; until("both moved") { DownloadStore.items.value.map { it.id } == listOf(2L) }
        until("said") { Link.notice.value?.good == true }
    }

    @Test fun `what arrives is said at the bottom left, for a moment, and a click shows it`() {
        half(); half(2); frames(20); val n = Link.Notice("4.00 MB arrived from Blue phone", "Paused · 2.00 MB still to download", 1)
        Link.setForTests(notice = n); frames(40); save("notice")
        // It waits for the mouse.
        mouse(PointerEventType.Move, 420f, 720f); val end = System.currentTimeMillis() + 7000; while (System.currentTimeMillis() < end) { frames(1); Thread.sleep(20) }; assertNotNull("as long as the mouse is on it", Link.notice.value)
        mouse(PointerEventType.Move, 800f, 300f); frames(5); until("gone after a while", 8) { Link.notice.value == null }; assertNull(Ui.details); frames(40)
        Link.setForTests(notice = n); frames(40); click(420, 720); assertNull(Link.notice.value); assertEquals(1L, Ui.details)
        // The cross only closes it.
        Ui.details = null; frames(60); Link.setForTests(notice = n); frames(40); click(613, 720); assertNull(Link.notice.value); assertNull(Ui.details)
    }

    @Test fun `it asks before it takes something, if it should`() {
        val q = Link.Question(Device("a", "Blue phone", Device.PHONE), "film.bin", 5_000_000, false)
        Link.setForTests(question = q); frames(40); save("question"); press(Key.Escape); frames(20); assertFalse("Escape is no answer", q.answer.isDone)
        click(777, 483); assertEquals(true, q.answer.getNow(null))
    }

    @Test fun `closing Surge asks while something is on its way, and an update waits for it`() {
        assertFalse(com.surge.dm.ui.shutdownNeedsAsking())
        Link.setForTests(listOf(Device("a", "Blue phone", Device.PHONE)), transfers = listOf(Transfer("t", "a", "film.bin", sending = false, move = true, phase = Phase.MOVING, done = 5, total = 10)))
        assertTrue(com.surge.dm.ui.shutdownNeedsAsking()); Ui.close(); frames(40); assertTrue(Ui.leaving); save("leave")
    }

    /** As a phone sees it: tilted, a little blurred, grainy and not fully bright. */
    private fun seen(px: IntArray, side: Int, scale: Float, tilt: Double, rnd: Random = Random(5)): ByteArray {
        val a = Math.toRadians(tilt); val ca = cos(a) / scale; val sa = sin(a) / scale
        fun lum(x: Int, y: Int) = if (x !in 0 until side || y !in 0 until side) 110.0 else light(px[y * side + x])
        return ByteArray(1280 * 960) { i ->
            var sum = 0.0
            for ((ox, oy) in LENS) { val cx = i % 1280 + ox * 0.5 - 640; val cy = i / 1280 + oy * 0.5 - 480; sum += lum(Math.floor(cx * ca + cy * sa + side / 2.0).toInt(), Math.floor(-cx * sa + cy * ca + side / 2.0).toInt()) }
            (25 + sum / 5 * 0.75 + rnd.nextInt(-12, 13)).toInt().coerceIn(0, 255).toByte()
        }
    }

    @Test fun `a phone reads the code in every color`() {
        val text = Invitation("3f".repeat(32), "Living room PC", listOf("192.168.1.23", "10.0.0.5"), 47821, "q83vEjRWeJASNFZ4mrze8A", "482913", 0).text
        val failed = ArrayList<String>(); val side = 352
        com.surge.dm.ui.theme.SystemLook.setForTests(false, 0xCA5010, 0x2E7D5B)
        for (c in Colors.entries) for (dark in listOf(1, 2)) {
            Prefs.colors.set(c.id); Prefs.theme.set(dark); var contrast = 0f
            val s = ImageComposeScene(side, side, Density(1f)) { SurgeTheme {
                val (ink, card) = codeColors(scheme); contrast = (card.luminance() + 0.05f) / (ink.luminance() + 0.05f)
                Box(Modifier.background(scheme.surfaceContainerHigh).padding(36.dp)) { PairingCode(text, rememberVectorPainter(Glyphs.Surge), 280.dp) }
            } }
            repeat(3) { s.render(it * 16_666_667L).close() }
            val px = s.render(50_000_000).use { i -> org.jetbrains.skia.Bitmap.makeFromImage(i).use { b -> IntArray(side * side) { b.getColor(it % side, it / side) } } }; s.close()
            assertTrue("${c.id} $dark: $contrast", contrast >= 5)
            for (scale in listOf(2f, 1.4f, 1f, 0.8f)) for (tilt in listOf(0.0, 8.0)) if (read(seen(px, side, scale, tilt), 1280, 960) != text) failed += "${c.id} $dark at $scale, tilted $tilt"
        }
        assertEquals(emptyList<String>(), failed)
    }

    private companion object { const val NAME = 541; val LENS = listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1) }
}
