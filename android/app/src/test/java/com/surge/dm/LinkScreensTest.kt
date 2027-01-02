package com.surge.dm

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.LinkQuestion
import com.surge.dm.ui.SendSheet
import com.surge.dm.ui.ShowCodeSheet
import com.surge.dm.ui.SettingsPage
import com.surge.dm.ui.SettingsPageScreen
import com.surge.dm.ui.SurgeApp
import com.surge.dm.ui.TransferSheet
import com.surge.dm.ui.codeIn
import com.surge.dm.ui.theme.SurgeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

/** The screens for linked devices. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h892dp-xhdpi")
class LinkScreensTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val mb = 1L shl 20
    private val now = System.currentTimeMillis()
    private val dir = "/storage/emulated/0/Download/Surge"
    private val pc = Device("a".repeat(64), "Home PC", Device.PC)
    private val laptop = Device("b".repeat(64), "Laptop", Device.PC)
    private val asked = ArrayList<List<Long>>()
    private val watched = ArrayList<List<String>>()

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true)
        Prefs.dynamicColor.set(false); Prefs.batteryHintDismissed.set(true); Prefs.receiveDir.set(""); Prefs.receiveFreely.set(true)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        val iso = 6_042 * mb; val part = iso / 8
        val segs = listOf(1.0, 0.88, 0.71, 0.64, 0.55, 0.47, 0.39, 0.24).mapIndexed { i, f -> Segment(i * part, (i + 1) * part - 1, (part * f).toLong()) }
        fun add(i: DownloadItem) = DownloadStore.add(i)
        add(DownloadItem(1, url = "https://releases.ubuntu.com/24.04.3/ubuntu.iso", fileName = "ubuntu-24.04.3-desktop-amd64.iso", dir = dir, threads = 8, createdAt = now - 215_000,
            status = Status.DOWNLOADING, totalBytes = iso, downloadedBytes = segs.sumOf { it.done }, segments = segs, resumable = true, speed = 19_300_000, startedAt = now - 215_000, activeMs = 215_000))
        add(DownloadItem(2, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:c9e15763f722f23e98a29decdfae341b98d53056", fileName = "Fedora-Workstation-Live-43", dir = dir, threads = 1, createdAt = now - 200_000,
            status = Status.PAUSED, totalBytes = 2_764 * mb, downloadedBytes = 922 * mb))
        add(DownloadItem(3, url = "https://a.example/LibreOffice.apk", fileName = "LibreOffice Viewer.apk", dir = dir, threads = 8, createdAt = now - 60_000, status = Status.QUEUED))
        add(DownloadItem(4, url = "https://a.example/one-piece", fileName = "no-ranges.bin", dir = dir, threads = 8, createdAt = now - 50_000, status = Status.PAUSED, totalBytes = 80 * mb, downloadedBytes = 20 * mb, resumable = false))
        add(DownloadItem(5, url = "https://a.example/docs.pdf", fileName = "Python-3.14.2-documentation.pdf", dir = dir, threads = 4, createdAt = now - 990_000, status = Status.COMPLETED, totalBytes = 14 * mb, downloadedBytes = 14 * mb, completedAt = now - 5_000_000))
        add(DownloadItem(6, url = "https://a.example/books.zip", fileName = "gutenberg-books.zip", dir = dir, threads = 4, createdAt = now - 999_000, status = Status.COMPLETED, totalBytes = 356 * mb, downloadedBytes = 356 * mb, completedAt = now - 9_000_000))
        Link.setForTests(listOf(pc))
    }
    @After fun tearDown() { Link.resetForTests(); DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; Prefs.batteryHintDismissed.set(false); Prefs.theme.set(0) }

    private fun settle(n: Int = 8) = repeat(n) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(8) }
    private fun show(content: @Composable () -> Unit) { rule.mainClock.autoAdvance = false; rule.setContent { SurgeTheme { content() } }; settle() }
    /** The window on top, with what it shows. */
    private fun save(name: String) {
        val top = (rule.onAllNodes(isRoot()).fetchSemanticsNodes().last().root as androidx.compose.ui.platform.ViewRootForTest).view.rootView
        val b = Bitmap.createBitmap(top.width, top.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { top.draw(android.graphics.Canvas(b).apply { drawColor(0xFF8A8C90.toInt()) }) }
        File(out, "link-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun tap(text: String) { rule.onAllNodesWithText(text).onLast().performClick(); settle() }
    private fun scrollToEnd() { rule.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp() }; settle(12) }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun sign(text: String) = rule.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    private fun home() = show { HomeScreen({}, {}, {}, {}, { asked += it }, { watched += it }) }
    private fun sending(id: Long, phase: Phase, item: Long = id, title: String = DownloadStore.get(item)!!.fileName, move: Boolean = true, done: Long = 2_150 * mb, total: Long = 3_686 * mb, error: String? = null, lost: Boolean = false) =
        Transfer("t$id", pc.id, title, true, move, false, item, phase, done, total, if (phase == Phase.MOVING) 41_200_000 else 0, error, lost)

    @Test fun `without a PC nothing but its sign at the top`() {
        Link.setForTests(listOf(pc), near = emptyList())
        home(); save("home-alone")
        assertTrue(sign("Shut down") && sign("Connect a device") && sign("Settings"))
        // Between the two others.
        val x = listOf("Shut down", "Connect a device", "Settings").map { rule.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot.left }
        assertEquals(x.sorted(), x)
        rule.onNodeWithText("Fedora-Workstation-Live-43").performTouchInput { swipeRight() }; settle()
        assertTrue(asked.isEmpty())
        rule.onNodeWithText("Fedora-Workstation-Live-43").performTouchInput { longClick() }; settle()
        assertTrue(there("1 selected") && !sign("Send to Home PC"))
    }

    @Test fun `slide right asks what to send`() {
        home(); save("home")
        assertTrue(sign("Connected with Home PC"))
        val card = rule.onNodeWithText("Fedora-Workstation-Live-43")
        card.performTouchInput { down(centerLeft); moveBy(androidx.compose.ui.geometry.Offset(60f, 0f)); moveBy(androidx.compose.ui.geometry.Offset(200f, 0f)) }; settle(2); save("slide")
        assertTrue(there("Send to Home PC"))
        card.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(300f, 0f)); up() }; settle(12)
        assertEquals(listOf(listOf(2L)), asked)
        assertTrue("it's back in its place", rule.onNodeWithText("Fedora-Workstation-Live-43").fetchSemanticsNode().boundsInRoot.left < 300)
        // A finished one too, and to the left it's still deleting.
        rule.onNodeWithText("Python-3.14.2-documentation.pdf").performTouchInput { swipeRight() }; settle(12)
        assertEquals(listOf(5L), asked.last())
        rule.onNodeWithText("Fedora-Workstation-Live-43").performTouchInput { swipeLeft() }; settle(12)
        assertTrue(there("Delete download?"))
    }

    /** What is downloading is drawn anew all the time, also while it slides back. */
    private fun whileItDownloads(frames: Int = 60) = repeat(frames) {
        DownloadStore.update(1) { it.copy(downloadedBytes = it.downloadedBytes + 100_000) }
        org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(16)
    }

    /** A screen that is drawn all the time costs battery. What came from another device may wait for days. */
    @Test fun `while nothing moves nothing is drawn`() {
        DownloadStore.items.value.filter { it.status != Status.PAUSED }.forEach { DownloadStore.remove(it.id) }
        val details = androidx.compose.runtime.mutableStateOf<Long?>(null)
        show { details.value?.let { com.surge.dm.ui.DetailScreen(it, {}) } ?: HomeScreen({}, {}, {}, {}, {}, {}) }
        fun busy() = androidx.compose.runtime.Recomposer.runningRecomposers.value.any { it.hasPendingWork }
        for (now in listOf(null, 2L, 4L)) {
            details.value = now; settle(20)
            var still = 0; repeat(200) { if (still < 20) { rule.mainClock.advanceTimeBy(50); org.robolectric.shadows.ShadowLooper.idleMainLooper(); still = if (busy()) 0 else still + 1 } }
            assertEquals("rests with the details of $now", 20, still)
        }
        // And it does draw while something is downloading.
        DownloadStore.update(4) { it.copy(status = Status.DOWNLOADING) }; settle(); assertTrue(busy())
        DownloadStore.update(4) { it.copy(status = Status.PAUSED) }; settle(20); assertTrue(!busy())
    }

    @Test fun `sliding a running download asks one thing, once`() {
        home()
        val card = rule.onNodeWithText("ubuntu-24.04.3-desktop-amd64.iso")
        card.performTouchInput { swipeRight() }; whileItDownloads(); settle()
        assertEquals(listOf(listOf(1L)), asked)
        assertTrue("sending isn't deleting", !there("Delete download?"))
        // To the left it asks whether to delete, and after Cancel it doesn't ask again.
        card.performTouchInput { swipeLeft() }; whileItDownloads(); assertTrue(there("Delete download?"))
        rule.onAllNodesWithText("Cancel").onLast().performClick(); whileItDownloads(); settle()
        assertTrue("it asked again", !there("Delete download?"))
        assertEquals(1, asked.size)
        // And once more, both ways.
        card.performTouchInput { swipeRight() }; whileItDownloads(); assertEquals(2, asked.size)
        card.performTouchInput { swipeLeft() }; whileItDownloads(); assertTrue(there("Delete download?"))
    }

    @Test @Config(qualifiers = "w360dp-h800dp-xhdpi") fun `several are marked and go together`() {
        home()
        rule.onNodeWithText("Fedora-Workstation-Live-43").performTouchInput { longClick() }; settle()
        tap("ubuntu-24.04.3-desktop-amd64.iso"); tap("LibreOffice Viewer.apk")
        save("select")
        rule.onNodeWithContentDescription("3 selected").assertIsDisplayed()
        assertTrue("too narrow for more than the number", there("3") && !there("3 selec"))
        val x = listOf("Delete", "Send to Home PC", "Move up in the queue").map { rule.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot }
        assertTrue("the PC is right of Delete", x[0].right <= x[1].left && x[1].right <= x[2].left && x[0].top == x[1].top)
        rule.onNodeWithContentDescription("Send to Home PC").performClick(); settle()
        assertEquals(setOf(1L, 2L, 3L), asked.single().toSet())
        assertTrue(!there("selected"))
    }

    @Test fun `the dot of a connected device is green in light and dark`() {
        home()
        fun greens(): Int {
            val b = rule.onNodeWithContentDescription("Connected with Home PC").captureToImage().asAndroidBitmap()
            return (0 until b.width).sumOf { x -> (0 until b.height).count { y -> val c = b.getPixel(x, y); android.graphics.Color.green(c) > 130 && android.graphics.Color.green(c) - android.graphics.Color.red(c) > 70 && android.graphics.Color.green(c) - android.graphics.Color.blue(c) > 40 } }
        }
        Prefs.theme.set(1); settle(); save("dot-light"); assertTrue("${greens()}", greens() > 60)
        Prefs.theme.set(2); settle(); save("dot-dark"); assertTrue("${greens()}", greens() > 60)
        Link.setForTests(listOf(pc), near = emptyList()); settle()
        assertTrue(sign("Connect a device"))
    }

    /** With several connected, neither a PC nor a phone stands for all of them. */
    @Test fun `marked with two devices connected`() {
        Link.setForTests(listOf(pc, laptop))
        home()
        rule.onNodeWithText("Fedora-Workstation-Live-43").performTouchInput { longClick() }; settle()
        save("select-two"); assertTrue(sign("Send to another device"))
        val phone = Device("c".repeat(64), "Pixel 8", Device.PHONE)
        assertEquals(listOf("Rounded.Computer", "Rounded.Smartphone", "Rounded.Devices", "Rounded.Devices"),
            listOf(listOf(pc), listOf(phone), listOf(pc, laptop), listOf(phone, pc)).map { com.surge.dm.ui.deviceIcon(it).name })
    }

    @Test fun `finished ones have it in their menu`() {
        home()
        rule.onNodeWithText("Python-3.14.2-documentation.pdf").performTouchInput { longClick() }; settle(); save("menu")
        tap("Select")
        assertTrue(there("1 selected"))
        tap("ubuntu-24.04.3-desktop-amd64.iso"); scrollToEnd(); tap("gutenberg-books.zip")
        save("select-finished")
        rule.onNodeWithContentDescription("Send to Home PC").performClick(); settle()
        assertEquals(setOf(5L, 6L, 1L), asked.single().toSet())
        scrollToEnd(); rule.onNodeWithText("gutenberg-books.zip").performTouchInput { longClick() }; settle()
        tap("Send to Home PC")
        assertEquals(listOf(6L), asked.last())
    }

    @Test fun `on its way`() {
        Link.setForTests(listOf(pc), transfers = listOf(sending(1, Phase.MOVING), sending(2, Phase.WAITING)))
        DownloadStore.update(1) { it.copy(status = Status.PAUSED, speed = 0, held = true) }
        home(); save("home-sending")
        assertTrue(there("Moving to Home PC") && there("Sending to Home PC") && there("+1"))
        rule.onNodeWithText("Moving to Home PC").performClick(); settle()
        assertEquals(listOf("t1", "t2"), watched.single())
        rule.onNodeWithContentDescription("Show how it's sent").performClick(); settle()
        assertEquals(listOf("t1"), watched.last())
        rule.onAllNodesWithText("ubuntu-24.04.3-desktop-amd64.iso").onLast().performTouchInput { swipeRight() }; settle(12)
        assertTrue("not twice", asked.isEmpty())
    }

    @Test fun `in the details`() {
        show { DetailScreen(1, {}, { asked += it }, { watched += it }) }; save("details")
        tap("Send to Home PC"); assertEquals(listOf(listOf(1L)), asked)
        Link.setForTests(listOf(pc), transfers = listOf(sending(1, Phase.MOVING))); settle()
        save("details-sending")
        rule.onNodeWithText("Sending · 58%").performClick(); settle()
        assertEquals(listOf(listOf("t1")), watched)
        assertTrue(!there("Send to Home PC"))
    }

    private fun sheet(vararg ids: Long) = show { SendSheet(ids.toList(), {}, {}, preview = true) }

    @Test fun `a half-finished one is moved, with what is here`() {
        sheet(1); save("send-half")
        assertTrue(there("Link and downloaded part") && there("downloads only the rest") && there("only after everything has arrived"))
        rule.onNodeWithText("Move to Home PC").assertIsEnabled()
        rule.onNodeWithText("Move").assertIsSelected()
        tap("Share"); assertTrue(there("Share with Home PC") && there("It pauses while it's being sent"))
        tap("Only the link"); assertTrue(there("Stays on this phone, and Home PC gets it too."))
    }

    @Test fun `a finished one is shared, and its link alone never removes it`() {
        sheet(5); save("send-finished")
        rule.onNodeWithText("Share").assertIsSelected()
        tap("Move"); assertTrue(there("Move to Home PC"))
        tap("Only the link"); assertTrue(!there("Move or share") && there("Share with Home PC"))
    }

    @Test fun `nothing here yet, or nothing that helps`() {
        sheet(3); assertTrue(there("Nothing is downloaded yet") && !there("Only the link"))
    }
    @Test fun `a site without ranges`() {
        sheet(4); save("send-whole"); assertTrue(there("This site only sends the file as a whole"))
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun `several with two devices, and one goes away`() {
        Link.setForTests(listOf(pc, laptop))
        sheet(1, 2, 5); save("send-several")
        assertTrue(there("3 downloads") && there("Links and downloaded data"))
        tap("Laptop"); assertTrue(there("Send to Laptop") && there("Share with Laptop"))
        Link.setForTests(listOf(pc, laptop), near = listOf(pc)); settle(); save("send-away")
        rule.onNodeWithText("Share with Laptop").assertIsNotEnabled()
        assertTrue(there("Laptop can't be reached right now"))
    }

    @Test fun `how it goes`() {
        val all = mutableListOf(sending(1, Phase.MOVING))
        Link.setForTests(listOf(pc), transfers = all)
        DownloadStore.update(1) { it.copy(status = Status.PAUSED, speed = 0) }
        show { TransferSheet(listOf("t1"), {}, preview = true) }; save("going")
        assertTrue(there("58%") && there("Paused on this phone") && there("can go on from 61%") && there("Removed from this phone") && there("Hide"))
        Link.setForTests(listOf(pc), transfers = listOf(sending(1, Phase.WAITING, lost = true))); settle(); save("going-lost")
        assertTrue(there("Connection lost"))
        DownloadStore.remove(1)
        Link.setForTests(listOf(pc), transfers = listOf(sending(1, Phase.DONE, item = 1, title = "ubuntu-24.04.3-desktop-amd64.iso"))); settle(); save("going-done")
        assertTrue(there("Moved to Home PC") && there("Done") && !there("Cancel"))
    }

    @Test fun `how it goes wrong, and several`() {
        Link.setForTests(listOf(pc), transfers = listOf(sending(1, Phase.DONE), sending(2, Phase.MOVING), sending(3, Phase.WAITING)))
        show { TransferSheet(listOf("t1", "t2", "t3"), {}, preview = true) }; save("going-several")
        assertTrue(there("Moving 3 downloads to Home PC") && there("2 of 3") && there("Cancel all"))
        Link.setForTests(listOf(pc), transfers = listOf(sending(1, Phase.DONE), sending(2, Phase.FAILED, error = "Not enough space on the other device: needs 2.70 GB, 1.10 GB free"), sending(3, Phase.DONE))); settle(); save("going-failed")
        assertTrue(there("1 of 3 not sent") && there("Not enough space") && there("Nothing is lost") && there("Try again"))
    }

    @Test fun `no device yet`() {
        Link.setForTests()
        var scans = 0; var types = 0; var shows = 0
        show { SettingsPageScreen(SettingsPage.DEVICES, {}, { scans++ }, { types++ }, { shows++ }) }; save("devices-none")
        tap("Scan code"); scrollToEnd(); tap("Type the code instead"); tap("Show this phone's code")
        assertEquals(Triple(1, 1, 1), Triple(scans, types, shows)); save("devices-none-end")
    }

    @Test fun `this phone's code`() {
        Link.setForTests(invitation = Invitation("3f".repeat(32), "Pixel 8", listOf("192.168.1.24"), 47821, "q83vEjRWeJASNFZ4mrze8A", "482913", now + 300_000))
        val linked = ArrayList<String>()
        show { ShowCodeSheet({}, { linked += it.name }, preview = true) }; save("code")
        assertTrue(there("482 913") && linked.isEmpty())
        Link.setForTests(); settle(); assertTrue(there("The code has expired") && there("New code")); save("code-over")
        Link.setForTests(listOf(pc.copy(since = now - 9_000_000), Device("d".repeat(64), "Pixel 7", Device.PHONE, since = System.currentTimeMillis()))); settle()
        assertEquals(listOf("Pixel 7"), linked)
    }

    @Test fun `no Wi-Fi, no code`() {
        Link.setForTests()
        show { ShowCodeSheet({}, {}, preview = true) }
        assertTrue(there("This phone isn't in a Wi-Fi") && there("Try again"))
    }

    @Test fun `connected devices`() {
        Link.setForTests(listOf(pc, laptop, Device("c".repeat(64), "Old PC", Device.PC, gone = true)), near = listOf(pc))
        show { SettingsPageScreen(SettingsPage.DEVICES, {}) }; save("devices")
        assertTrue(there("Connected") && there("Not connected") && there("Removed there"))
        rule.onAllNodesWithContentDescription("More").onFirst().performClick(); settle()
        tap("Forget"); assertTrue(there("Forget Home PC?")); tap("Cancel")
        tap("Receive without asking"); assertTrue(!Prefs.receiveFreely.value)
    }

    @Test fun `a name for this phone`() {
        Prefs.deviceName.set("")
        show { SettingsPageScreen(SettingsPage.DEVICES, {}) }
        val usual = Link.usualName; assertTrue(there("This phone") && there(usual)); save("name")
        tap("Name"); assertTrue(there("Your other devices see this phone under this name.")); save("name-dialog")
        rule.onNode(hasSetTextAction()).performTextReplacement("My old phone"); settle(); tap("Save")
        assertTrue(there("My old phone") && Link.name == "My old phone")
        // Nothing typed: its usual name again.
        tap("Name"); rule.onNode(hasSetTextAction()).performTextReplacement(""); settle(); tap("Save")
        assertEquals("", Prefs.deviceName.value); assertEquals(usual, Link.name); assertTrue(there(usual))
    }

    @Test fun `the whole app, with notices and the question`() {
        show { SurgeApp(null, null, {}) }
        rule.onNodeWithContentDescription("Connected with Home PC").performClick(); settle(10)
        assertTrue(there("Connected devices") && there("Receive without asking"))
        rule.onNodeWithContentDescription("Back").performClick(); settle(10)
        rule.onNodeWithText("Fedora-Workstation-Live-43").performTouchInput { swipeRight() }; settle(12)
        assertTrue(there("What to send")); save("app-send")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; settle()
        Link.setForTests(listOf(pc), notice = Link.Notice("3.60 GB arrived from Home PC", "Downloading the other 2.30 GB", 1)); settle(4); save("app-notice")
        assertTrue(there("3.60 GB arrived from Home PC"))
        rule.onNodeWithText("3.60 GB arrived from Home PC").performClick(); settle(10)
        assertNull(Link.notice.value); assertTrue(there("Connections per download") || there("Pause"))
        val q = Link.Question(pc, "holiday.mp4", 412 * mb, false)
        Link.setForTests(listOf(pc), question = q); settle(); save("app-question")
        tap("Accept"); assertTrue(q.answer.get())
    }

    @Test fun `typing the code`() {
        Link.setForTests()
        show { SurgeApp(null, null, {}) }
        rule.onNodeWithContentDescription("Connect a device").performClick(); settle(10)
        tap("Type the code instead")
        rule.onNodeWithText("Connect").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("48 29a1"); settle()
        rule.onNodeWithText("Connect").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("37"); settle(); save("type")
        rule.onNodeWithText("Connect").assertIsEnabled()
    }

    @Test fun `the camera reads the code`() {
        val text = "surge://connect?v=1&k=${"3f".repeat(32)}&t=q83vEjRWeJASNFZ4mrze8A&p=47821&a=192.168.1.23,10.0.0.5&n=Home+PC"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)
        val w = 1280; val h = 720; val stride = 1344; val dot = 6
        val rnd = Random(3)
        // Tilted a little, with noise, not fully black and white, and with a wider row as some cameras have it.
        val light = ByteArray(stride * h - (stride - w)) { i ->
            val x = i % stride; val y = i / stride
            val a = Math.toRadians(7.0); val cx = x - 640.0; val cy = y - 360.0
            val u = Math.floor((cx * Math.cos(a) + cy * Math.sin(a)) / dot + code.width / 2.0).toInt(); val v = Math.floor((-cx * Math.sin(a) + cy * Math.cos(a)) / dot + code.height / 2.0).toInt()
            val dark = u in 0 until code.width && v in 0 until code.height && code[u, v]
            ((if (dark) 50 else 190) + rnd.nextInt(-25, 25)).toByte()
        }
        assertEquals(text, codeIn(light, stride, w, h))
        assertNull(codeIn(ByteArray(stride * h) { rnd.nextInt(256).toByte() }, stride, w, h))
    }
}
