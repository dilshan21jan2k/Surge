package com.surge.dm

import android.content.pm.ApplicationInfo
import android.os.Looper
import android.view.View
import android.view.inspector.WindowInspector
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import androidx.activity.ComponentActivity
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The preview of a back swipe goes on for a few frames after the finger. A menu that closes meanwhile (the swipe counts
 * as a tap next to it) still gets those frames, and that made the app crash with androidx.navigationevent 1.1.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class BackSwipeTest {
    /** The manifest asks for the new back gesture, which Robolectric doesn't read. */
    @get:Rule(order = 0) val likeTheManifest = object : ExternalResource() {
        override fun before() {
            val info = RuntimeEnvironment.getApplication().applicationInfo
            ApplicationInfo::class.java.getMethod("setEnableOnBackInvokedCallback", Boolean::class.java).invoke(info, true)
        }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    private var open by mutableStateOf(true)
    private var closed = 0

    /** What Android itself calls for a swipe over the topmost window. */
    private fun callback(view: View): OnBackAnimationCallback? {
        val dispatcher = view.findOnBackInvokedDispatcher() ?: return null
        val top = Class.forName("android.window.WindowOnBackInvokedDispatcher").getMethod("getTopCallback")
        return top.invoke(dispatcher) as? OnBackAnimationCallback
    }
    private fun at(progress: Float) = BackEvent(progress * 400, 600f, progress, BackEvent.EDGE_LEFT)

    private fun menu(): OnBackAnimationCallback {
        rule.setContent { DropdownMenu(open, onDismissRequest = { closed++; open = false }) { DropdownMenuItem({ Text("Delete") }, {}) } }
        rule.onNodeWithText("Delete").assertExists()
        val swipe = WindowInspector.getGlobalWindowViews().reversed().firstNotNullOfOrNull(::callback)
        assertNotNull("the menu listens to back swipes", swipe)
        return swipe!!
    }

    @Test fun menuClosesDuringTheSwipe() {
        val swipe = menu()
        rule.runOnUiThread { swipe.onBackStarted(at(0f)); swipe.onBackProgressed(at(0.3f)) }
        rule.runOnUiThread { open = false }
        rule.waitForIdle(); shadowOf(Looper.getMainLooper()).idle()
        rule.onAllNodesWithText("Delete").fetchSemanticsNodes().let { assertEquals(0, it.size) }
        rule.runOnUiThread { swipe.onBackProgressed(at(0.4f)); swipe.onBackProgressed(at(0f)); swipe.onBackCancelled(); swipe.onBackInvoked() }
        assertEquals("nothing left to close", 0, closed)
    }

    @Test fun swipeClosesTheMenu() {
        val swipe = menu()
        rule.runOnUiThread { swipe.onBackStarted(at(0f)); swipe.onBackProgressed(at(0.6f)); swipe.onBackCancelled() }
        rule.waitForIdle(); assertEquals("a swipe taken back", 0, closed)
        rule.runOnUiThread { swipe.onBackStarted(at(0f)); swipe.onBackProgressed(at(0.8f)); swipe.onBackInvoked() }
        rule.waitForIdle(); assertEquals(1, closed)
        rule.onAllNodesWithText("Delete").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }
}
