package com.surge.dm

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.text.style.URLSpan
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Shutdown
import com.surge.dm.util.extractUrl
import com.surge.dm.util.sharedLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

/** Whatever way another app sends a link, and whatever Surge is showing at that moment: it ends up in the add window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class SharedLinkTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    // Nothing answers there, so the window shows an error, as with a link that didn't work.
    private val one = "http://127.0.0.1:1/one.zip"
    private val two = "http://127.0.0.1:1/two.zip"

    @Before fun setUp() {
        Shutdown.resetForTests(); NetworkMonitor.setForTests(online = false, metered = true)
        Prefs.autoRetry.set(false); Prefs.downloadDir.set("/storage/emulated/0/Download/Surge")
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
    }
    @After fun tearDown() {
        scenario?.close(); Shutdown.resetForTests(); NetworkMonitor.setForTests(online = true)
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = false) }
    }

    private fun share(text: CharSequence?) = Intent(RuntimeEnvironment.getApplication(), MainActivity::class.java)
        .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    private fun start(intent: Intent) { rule.mainClock.autoAdvance = false; scenario = ActivityScenario.launch(intent) }
    /** Surge is open already, and another app shares something. */
    private fun again(intent: Intent) = scenario!!.onActivity { a -> a.javaClass.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }.invoke(a, intent) }
    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size
    /** In the link box, not in the list of downloads behind the window. */
    private fun inBox(link: String) = rule.onAllNodes(hasText(link) and hasSetTextAction()).fetchSemanticsNodes().size
    private fun step() { rule.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(); Thread.sleep(10) }
    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) { step(); if (check()) return }
        throw AssertionError("Not there in time: $what")
    }

    @Test fun opensWithTheLink() { start(share("Look at this: $one")); until("the link") { inBox(one) == 1 } }

    /** The window was still open, with a link that hadn't worked. */
    @Test fun whileTheWindowIsOpen() {
        start(share(one)); until("the first") { inBox(one) == 1 && count("Try again") == 1 }
        again(share(two)); until("the second") { inBox(two) == 1 && inBox(one) == 0 }
        again(share(one)); until("the first once more") { inBox(one) == 1 && inBox(two) == 0 }
        repeat(20) { step() }; assertEquals("and it stays", 1, inBox(one))
    }

    /** Download was tapped, and the window hadn't quite closed when the next link came (the same one, even). */
    @Test fun whileTheWindowCloses() {
        start(share(one)); until("the first") { inBox(one) == 1 }
        repeat(10) { step() }
        rule.onNodeWithText("Download").performClick()
        again(share(two)); until("the second") { inBox(two) == 1 }
        repeat(30) { step() }; assertEquals("the old window's end doesn't close the new one", 1, inBox(two))
        rule.onNodeWithText("Download").performClick(); again(share(two))
        repeat(30) { step() }; assertEquals(1, inBox(two))
        assertEquals(listOf(one, two), DownloadStore.items.value.map { it.url }.sorted())
    }

    /** Android builds the screen anew, for instance when the text size of the phone changes. */
    @Test fun screenBuiltAnew() {
        start(share(one)); until("the link") { inBox(one) == 1 }
        scenario!!.recreate(); until("still there") { inBox(one) == 1 }
        again(share(two)); until("the next") { inBox(two) == 1 && inBox(one) == 0 }
        rule.onNodeWithText("Cancel").performClick(); until("closed") { inBox(two) == 0 }
        scenario!!.recreate(); repeat(20) { step() }
        assertEquals("closed is closed", 0, inBox(two) + count("New download"))
    }

    @Test fun nothingInIt() {
        start(share("Good morning")); repeat(5) { step() }
        assertEquals("There's no link in what was shared", ShadowToast.getTextOfLatestToast()); assertEquals(0, count("New download"))
    }

    @Test fun fromTheRecentApps() {
        start(share(one).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)); repeat(20) { step() }
        assertEquals(0, inBox(one)); assertNull(ShadowToast.getLatestToast())
    }

    @Test fun waysToSendIt() {
        fun of(make: Intent.() -> Unit) = sharedLink(Intent(Intent.ACTION_SEND).apply(make))
        val link = "https://youtu.be/M34P44nuRRc?si=abc"
        assertEquals("styled text isn't a String", link, of { putExtra(Intent.EXTRA_TEXT, SpannableString("Watch $link")) })
        assertEquals("behind words", link, of { putExtra(Intent.EXTRA_TEXT, SpannableString("Watch this").apply { setSpan(URLSpan(link), 0, 5, 0) }) })
        assertEquals("subject", link, of { putExtra(Intent.EXTRA_TEXT, "A film"); putExtra(Intent.EXTRA_SUBJECT, link) })
        assertEquals("clip", link, of { clipData = ClipData.newPlainText("", link) })
        assertEquals("clip with an address", link, of { clipData = ClipData.newRawUri("", Uri.parse(link)) })
        assertEquals("page", "https://a.org/f?a=1&b=2", of { putExtra(Intent.EXTRA_TEXT, "A film"); putExtra(Intent.EXTRA_HTML_TEXT, "<p><a href=\"https://a.org/f?a=1&amp;b=2\">A film</a></p>") })
        assertEquals("address", link, of { data = Uri.parse(link) })
        assertEquals("short", "https://youtu.be/M34P44nuRRc", of { putExtra(Intent.EXTRA_TEXT, "Watch youtu.be/M34P44nuRRc.") })
        assertEquals("short", "https://www.example.com", of { putExtra(Intent.EXTRA_TEXT, "See www.example.com") })
        assertEquals("the real one goes first", link, of { putExtra(Intent.EXTRA_TEXT, "example.com/a and $link") })
        for (none in listOf("Good morning", "me@example.com/x", "version 1.0.28/a", "and/or", "")) assertNull(none, of { putExtra(Intent.EXTRA_TEXT, none) })
        assertNull(of { }); assertNull(of { putExtra(Intent.EXTRA_TEXT, 5) })
    }

    @Test fun linksInText() {
        for ((text, link) in listOf(
            "HTTPS://Example.org/A" to "https://Example.org/A",
            "<https://a.org/b>" to "https://a.org/b",
            "“https://a.org/b”" to "https://a.org/b",
            "(see https://a.org/b)." to "https://a.org/b",
            "https://en.wikipedia.org/wiki/Surge_(film)" to "https://en.wikipedia.org/wiki/Surge_(film)",
            "【Film】https://a.org/b，copy" to "https://a.org/b",
            "https://a.org/b\u200B and more" to "https://a.org/b",
            "Now: https://a.org/b!" to "https://a.org/b",
            "https://a.org/b?x=1&y=[2]" to "https://a.org/b?x=1&y=[2]",
            "https://a.org/ü/日本.zip" to "https://a.org/ü/日本.zip",
            "magnet:?xt=urn:btih:abc&dn=A+B" to "magnet:?xt=urn:btih:abc&dn=A+B",
        )) assertEquals(link, extractUrl(text))
        assertNull(extractUrl("youtu.be/abc")); assertTrue(extractUrl("no link") == null)
    }
}
