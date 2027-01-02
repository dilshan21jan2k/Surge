package com.surge.dm

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Hub
import com.surge.dm.engine.link.Incoming
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.LinkException
import com.surge.dm.engine.link.LinkHost
import com.surge.dm.engine.link.Offer
import com.surge.dm.ui.SurgeApp
import com.surge.dm.ui.theme.SurgeTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** From the sign at the top of the home page to the arrived downloads, with a PC that's really there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h892dp-xhdpi")
class LinkAppTest : LinkHost {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val work = Files.createTempDirectory("surge-linkapp").toFile()
    private val dl = File(work, "dl").apply { mkdirs() }
    private val hub = Hub(File(work, "pc.json"), this)
    private val came = CopyOnWriteArrayList<Pair<Offer, List<File>>>()
    private val files = listOf("one.bin", "two.bin", "three.bin").associateWith { Random(it.length).nextBytes(3 shl 20) }
    override val name = "Home PC"; override val kind = Device.PC; override val version = "1"
    override fun receive(from: Device, offer: Offer): Incoming {
        val folder = File(work, "pc${System.nanoTime()}")
        return object : Incoming {
            override val title = offer.item.optString("fileName"); override val files = offer.parts.indices.map { File(folder, "$it") }
            override fun finish() { came += offer to files }
            override fun drop() { folder.deleteRecursively() }
        }
    }

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true); Prefs.dynamicColor.set(false); Prefs.batteryHintDismissed.set(true)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        files.entries.forEachIndexed { i, (n, b) ->
            File(dl, n).writeBytes(b)
            DownloadStore.add(DownloadItem(i + 1L, url = "https://a.example/$n", fileName = n, dir = dl.path, threads = 4, createdAt = i + 1L, status = Status.COMPLETED, totalBytes = b.size.toLong(), downloadedBytes = b.size.toLong(), completedAt = 100L - i))
        }
        Link.resetForTests(); Shutdown.onScreenShown(); hub.start()
    }
    @After fun tearDown() {
        hub.stop(); Link.resetForTests(); Shutdown.resetForTests(); Prefs.batteryHintDismissed.set(false)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; work.deleteRecursively()
    }
    private fun settle(n: Int = 8) = repeat(n) { rule.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(8) }
    private fun until(what: String, yes: () -> Boolean) { val end = System.nanoTime() + 20_000_000_000; while (!yes()) { assertTrue("in vain: $what; ${Link.transfers.value}; ${Link.notice.value}", System.nanoTime() < end); settle(1) } }
    private fun there(t: String) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(t: String) { rule.onAllNodesWithText(t).onLast().performClick(); settle() }

    @Test fun `the other device takes this phone's code, and forgets it again`() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { SurgeApp(null, null, {}) } }; settle()
        rule.onNodeWithContentDescription("Connect a device").performClick(); settle(10)
        rule.onRoot().performTouchInput { swipeUp() }; settle(12); tap("Show this phone's code")
        until("a code") { Link.invitation.value != null }; settle()
        val code = Link.invitation.value!!.code
        assertTrue(there(code.take(3) + " " + code.drop(3)))
        // It types a wrong one, and the phone shows a new one.
        assertTrue(runCatching { hub.join("%06d".format((code.toInt() + 1) % 1_000_000)) }.exceptionOrNull() is LinkException)
        until("a new code") { Link.invitation.value?.code.let { it != null && it != code } }; settle()
        val other = hub.join(Link.invitation.value!!.code)
        until("linked") { !there("This phone's code") && there("Home PC") && there("Connected") }
        assertEquals(null, Link.invitation.value)
        // And scanned, by one that is known already.
        rule.onRoot().performTouchInput { swipeUp() }; settle(12); tap("Show code"); until("a code") { Link.invitation.value != null }
        hub.join(Invitation.read(Link.invitation.value!!.text)!!)
        until("linked again") { !there("This phone's code") && Link.near.value.size == 1 }
        assertEquals(1, Link.devices.value.size)
        hub.forget(other.id)
        until("it knows") { there("Removed there") }
    }

    @Test fun `the open page stays when Android builds the screen anew`() {
        rule.mainClock.autoAdvance = false
        val again = StateRestorationTester(rule)
        again.setContent { SurgeTheme { SurgeApp(null, null, {}) } }; settle()
        fun anew() { again.emulateSavedInstanceStateRestore(); settle() }
        rule.onNodeWithContentDescription("Connect a device").performClick(); settle(10)
        anew(); assertTrue(there("Type the code instead"))
        tap("Type the code instead"); anew(); assertTrue(there("Type the code") && there("Scan code"))
        tap("Cancel"); anew()
        rule.onNodeWithContentDescription("Back").performClick(); settle(10); assertTrue(there("two.bin"))
        rule.onNodeWithContentDescription("Settings").performClick(); settle(10); tap("Downloads"); anew(); assertTrue(there("Downloads at the same time"))
        repeat(2) { rule.onNodeWithContentDescription("Back").performClick(); settle(10) }
        assertTrue(there("two.bin"))
        // The details of a download that is gone by then: back to the list.
        rule.onNodeWithText("two.bin").performTouchInput { longClick() }; settle(); rule.mainClock.advanceTimeBy(500)
        fun details() = rule.onAllNodesWithText("Active time", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        assertTrue(!details()); tap("Details"); anew(); assertTrue(details() && !there("three.bin"))
        DownloadStore.remove(2); anew(); assertTrue(there("three.bin") && !details())
    }

    @Test fun `linked with the typed code, then one and two more are moved`() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { SurgeApp(null, null, {}) } }; settle()
        rule.onNodeWithContentDescription("Connect a device").performClick(); settle(10)
        tap("Type the code instead")
        // A wrong one first.
        val code = hub.invite()!!.code
        rule.onNode(hasSetTextAction()).performTextInput("%06d".format((code.toInt() + 1) % 1_000_000)); settle()
        tap("Connect"); until("an answer") { there("Type the code") && !there("Connecting…") }
        assertTrue(Link.devices.value.isEmpty())
        tap("Cancel"); tap("Type the code instead")
        rule.onNode(hasSetTextAction()).performTextInput(hub.invite()!!.code); settle()
        tap("Connect"); until("linked") { there("Home PC") && there("Connected") && Link.near.value.isNotEmpty() && !there("Connecting…") }
        rule.onNodeWithContentDescription("Back").performClick(); settle(10)

        // One, by sliding it to the right.
        rule.onNodeWithText("one.bin").performTouchInput { swipeRight() }; settle(12)
        tap("Move"); tap("Move to Home PC")
        until("moved") { there("Moved to Home PC") }
        tap("Done"); settle(10)
        assertTrue(!there("one.bin") && !File(dl, "one.bin").exists())
        assertTrue(came.single().second.single().readBytes().contentEquals(files["one.bin"]!!))

        // Two at once, by marking them.
        rule.onNodeWithText("two.bin").performTouchInput { longClick() }; settle(); tap("Select"); tap("three.bin")
        rule.onNodeWithContentDescription("Send to Home PC").performClick(); settle(10)
        assertTrue(there("2 downloads")); tap("Share with Home PC")
        until("shared") { there("Shared with Home PC") }
        tap("Done"); settle(10)
        assertEquals(setOf("two.bin", "three.bin"), came.drop(1).map { it.first.item.getString("fileName") }.toSet())
        assertTrue(there("two.bin") && there("three.bin") && File(dl, "two.bin").exists())

        // The PC says goodbye: nothing offers to send any more.
        hub.stop(); until("gone") { Link.near.value.isEmpty() }; settle()
        assertEquals(0, rule.onAllNodesWithContentDescription("Connected with Home PC").fetchSemanticsNodes().size)
        rule.onNodeWithText("two.bin").performTouchInput { swipeRight() }; settle(12)
        assertTrue(!there("What to send"))
    }
}
