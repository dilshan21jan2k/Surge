package com.surge.dm

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.material.icons.rounded.PowerSettingsNew
import com.surge.dm.data.ConnLive
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.PeerLive
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.data.TorrentLive
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.ui.AddDownloadSheet
import com.surge.dm.ui.AddMode
import com.surge.dm.ui.AddRequest
import com.surge.dm.ui.DetailScreen
import com.surge.dm.ui.HomeScreen
import com.surge.dm.ui.SettingsPage
import com.surge.dm.ui.SettingsPageScreen
import com.surge.dm.ui.SettingsScreen
import com.surge.dm.ui.theme.SurgeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h900dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createComposeRule()

    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val now = System.currentTimeMillis()
    private val dir = "/storage/emulated/0/Download/Surge"
    private val mb = 1024L * 1024

    @Before
    fun seed() {
        @Suppress("UNCHECKED_CAST")
        (NetworkMonitor::class.java.getDeclaredField("_online").apply { isAccessible = true }.get(null) as MutableStateFlow<Boolean>).value = true
        Prefs.dynamicColor.set(false)
        // Stop anything an earlier test (or auto-resume) started, so it can't change the samples below.
        DownloadStore.items.value.forEach { com.surge.dm.engine.DownloadEngine.delete(it.id, deleteFile = false) }

        val size1 = 812 * mb
        val part = size1 / 8
        val fr = listOf(1.0, 0.82, 0.64, 0.51, 0.38, 0.47, 0.22, 0.09)
        val segs = fr.mapIndexed { i, f ->
            val start = i * part
            val end = if (i == 7) size1 - 1 else start + part - 1
            Segment(start, end, ((end - start + 1) * f).toLong())
        }
        val done1 = segs.sumOf { it.done }
        add(DownloadItem(1, url = "https://cdn.example.org/films/Big.Buck.Bunny.4K.60fps.mp4", fileName = "Big.Buck.Bunny.4K.60fps.mp4",
            dir = dir, threads = 8, createdAt = now - 90_000, status = Status.DOWNLOADING, totalBytes = size1, downloadedBytes = done1,
            segments = segs, resumable = true, mimeType = "video/mp4", speed = 6_700_000, startedAt = now - 75_000, activeMs = 75_000))
        LiveStore.update(1) {
            it.copy(
                history = List(90) { i -> (4_500_000 + 2_000_000 * sin(i / 7.0) + Random(i).nextInt(900_000)).toFloat() },
                connections = segs.mapIndexed { i, s -> ConnLive(s.start, s.end, s.done, if (s.complete) 0 else 600_000L + i * 97_000, !s.complete) },
                activeConnections = 7, peakSpeed = 7_900_000,
            )
        }

        val size2 = 6_100 * mb
        val pieces = 1525
        val rnd = Random(7)
        val have = BooleanArray(pieces) { i -> (i < 260) || (i in 600..720) || rnd.nextFloat() < 0.08f }
        add(DownloadItem(2, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=ubuntu-26.04-desktop-amd64.iso",
            fileName = "ubuntu-26.04-desktop-amd64.iso", dir = dir, threads = 1, createdAt = now - 300_000, status = Status.DOWNLOADING,
            totalBytes = size2, downloadedBytes = (size2 * have.count { it } / pieces), speed = 3_200_000, startedAt = now - 290_000,
            activeMs = 290_000, infoHash = "0123456789abcdef0123456789abcdef01234567", uploadedBytes = 41 * mb))
        LiveStore.update(2) {
            it.copy(
                history = List(90) { i -> (2_400_000 + 900_000 * sin(i / 4.0) + Random(i + 50).nextInt(500_000)).toFloat() },
                peakSpeed = 4_100_000,
                torrent = TorrentLive(
                    state = "Downloading", peers = 38, seeds = 112, connections = 41, uploadRate = 180_000,
                    numPieces = pieces, pieceSize = 4 * 1024 * 1024, pieces = have,
                    downloadingPieces = setOf(261, 262, 263, 721, 722, 900, 1201),
                    files = listOf("ubuntu-26.04-desktop-amd64.iso" to size2),
                    fileProgress = longArrayOf(size2 * have.count { b -> b } / pieces),
                    peerList = List(6) { p -> PeerLive("91.12.${p * 17}.${40 + p}", listOf("qBittorrent 5.1", "Transmission 4.1", "libtorrent 2.1", "Deluge 2.2")[p % 4], 900_000L - p * 120_000, 20_000L * p, 1f - p * 0.15f) },
                    availability = 4.7f,
                ),
            )
        }

        val pausedPieces = 1480
        val few = BooleanArray(pausedPieces) { i -> i % 53 == 0 || i < 4 }
        add(DownloadItem(9, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:1123456789abcdef0123456789abcdef01234567&dn=tears.of.steel.2012.1080p.mkv",
            fileName = "tears.of.steel.2012.1080p.mkv", dir = dir, threads = 1, createdAt = now - 400_000, status = Status.PAUSED,
            totalBytes = 5_920 * mb, downloadedBytes = 108 * mb, infoHash = "1123456789abcdef0123456789abcdef01234567"))
        LiveStore.update(9) {
            it.copy(torrent = TorrentLive(state = "Paused", numPieces = pausedPieces, pieceSize = 4 * 1024 * 1024, pieces = few,
                downloadingPieces = setOf(5, 160, 300, 700, 1100)))
        }
        add(DownloadItem(3, url = "https://dl.example.com/android-studio-2026.2-linux.tar.gz", fileName = "android-studio-2026.2-linux.tar.gz",
            dir = dir, threads = 8, createdAt = now - 3_600_000, status = Status.PAUSED, totalBytes = 1_280 * mb, downloadedBytes = 790 * mb,
            segments = List(8) { i -> Segment(i * 160 * mb, (i + 1) * 160 * mb - 1, (160 * mb * (0.4 + i * 0.07)).toLong()) }, resumable = true))
        add(DownloadItem(4, url = "https://media.example.fm/ep212.mp3", fileName = "Episode 212 - The Long Road.mp3", dir = dir, threads = 8,
            createdAt = now - 60_000, status = Status.QUEUED))
        add(DownloadItem(5, url = "https://files.example.net/q3-report.pdf", fileName = "q3-report.pdf", dir = dir, threads = 4,
            createdAt = now - 7_200_000, status = Status.FAILED, error = "The server refused access (403 Forbidden)."))
        add(DownloadItem(6, url = "https://github.com/example/app/releases/download/v12.4/app-release.apk", fileName = "app-release-12.4.apk",
            dir = dir, threads = 8, createdAt = now - 86_400_000, status = Status.COMPLETED, totalBytes = 24 * mb, downloadedBytes = 24 * mb,
            completedAt = now - 86_000_000, activeMs = 6_000))
        add(DownloadItem(7, url = "https://music.example.com/summer-mix.flac", fileName = "Summer Mix 2026.flac", dir = dir, threads = 8,
            createdAt = now - 172_800_000, status = Status.COMPLETED, totalBytes = 318 * mb, downloadedBytes = 318 * mb,
            completedAt = now - 172_000_000, activeMs = 52_000))
        add(DownloadItem(8, url = "https://uni.example.edu/notes/lecture-09.pdf", fileName = "Lecture 09 - Signals.pdf", dir = dir, threads = 8,
            createdAt = now - 259_200_000, status = Status.COMPLETED, totalBytes = 3 * mb, downloadedBytes = 3 * mb,
            completedAt = now - 259_100_000, activeMs = 1_200))
    }

    private fun add(item: DownloadItem) = DownloadStore.add(item)

    private fun save(name: String) {
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shot(name: String, root: Int = 0, content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { content() } }
        rule.mainClock.advanceTimeBy(1_500)
        val node = if (root == 0) rule.onRoot() else rule.onAllNodes(isRoot())[root]
        val bmp = node.captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Config(qualifiers = "w412dp-h1100dp-xhdpi") @Test fun homePulled() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onRoot().performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 300f, durationMillis = 300) }
        rule.mainClock.advanceTimeBy(1_500)
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "1b-home-pulled.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    /** The About page fits the screen: nothing on it can scroll. */
    private fun assertNothingScrolls() {
        val scrollers = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNodes()
        scrollers.forEach {
            org.junit.Assert.assertEquals(0f, it.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].maxValue(), 0.5f)
        }
    }
    @Test fun about() { shot("10-about") { SettingsPageScreen(SettingsPage.ABOUT, {}) }; assertNothingScrolls() }
    @Config(qualifiers = "w360dp-h640dp-xhdpi") @Test fun aboutSmallPhone() {
        shot("10d-about-small") { SettingsPageScreen(SettingsPage.ABOUT, {}) }
        assertNothingScrolls()
        rule.onNodeWithText("Dilshan Karunarathne").assertExists()
    }
    @Config(qualifiers = "w412dp-h780dp-xhdpi") @Test fun aboutShorterPhone() {
        shot("10e-about-780") { SettingsPageScreen(SettingsPage.ABOUT, {}) }
        assertNothingScrolls()
    }
    @Test fun aboutDark() { Prefs.theme.set(2); shot("10b-about-dark") { SettingsPageScreen(SettingsPage.ABOUT, {}) }; Prefs.theme.set(0) }
    private fun aboutThenTap(text: String) {
        rule.setContent { SurgeTheme { SettingsPageScreen(SettingsPage.ABOUT, {}) } }
        rule.onNodeWithText(text).performClick()
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
    }
    @Test fun aboutCreator() {
        // Tapping the creator opens the sheet with the profile link.
        aboutThenTap("Dilshan Karunarathne")
        rule.onNodeWithText("Open GitHub profile").assertExists()
        // Problems and ideas go to the forms on Surge's page, with the version filled in.
        for ((button, form) in listOf("Report a problem" to "problem.yml", "Suggest an idea" to "idea.yml")) {
            rule.onNodeWithText(button).performClick()
            val opened = nextOpened()!!
            org.junit.Assert.assertTrue(opened.dataString!!.startsWith("https://github.com/dilshan21jan2k/Surge/issues/new?template=$form"))
            org.junit.Assert.assertEquals("in the browser", "https", opened.selector?.data?.scheme)
        }
    }
    private fun nextOpened() = org.robolectric.Shadows.shadowOf(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity
    @Test fun aboutGitHubTile() {
        aboutThenTap("GitHub")
        org.junit.Assert.assertEquals("https://github.com/dilshan21jan2k/Surge", nextOpened()?.dataString)
    }

    // ── New versions of Surge ──

    private val news = com.surge.dm.engine.Updates.News("1.0.30", "https://github.com/dilshan21jan2k/Surge/releases/download/android-1.0.30/Surge.apk", 31_446_454, "0".repeat(64),
        listOf("Surge updates itself: new versions are fetched in the background, and one tap installs them. Your downloads go on afterwards.", "\"Report a problem\" and \"Suggest an idea\" open a form on Surge's page, already filled in."))
    private fun updating(state: com.surge.dm.engine.Updates.State, name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        com.surge.dm.engine.Updates.setForTests(state); Prefs.updateLater.set("")
        try { shot(name, content = content) } finally { com.surge.dm.engine.Updates.setForTests(com.surge.dm.engine.Updates.State.None) }
    }
    @Test fun updateReadyHome() = updating(com.surge.dm.engine.Updates.State.Ready(news), "70-update-ready") { HomeScreen({}, {}, {}) }
    @Test fun updateReadyHomeDark() { Prefs.theme.set(2); try { updating(com.surge.dm.engine.Updates.State.Ready(news), "71-update-ready-dark") { HomeScreen({}, {}, {}) } } finally { Prefs.theme.set(0) } }
    @Test fun updateFoundEmpty() { clearAll(); updating(com.surge.dm.engine.Updates.State.Found(news), "72-update-found-empty") { HomeScreen({}, {}, {}) } }
    @Test fun updateLoadingHome() = updating(com.surge.dm.engine.Updates.State.Loading(news, 0.42f, true), "73-update-loading") { HomeScreen({}, {}, {}) }
    @Test fun updatePageNothing() = updating(com.surge.dm.engine.Updates.State.None, "74-update-page") { SettingsPageScreen(SettingsPage.UPDATES, {}) }
    @Test fun updatePageReady() = updating(com.surge.dm.engine.Updates.State.Ready(news), "75-update-page-ready") { SettingsPageScreen(SettingsPage.UPDATES, {}) }
    @Test fun updateDialogBody() = updating(com.surge.dm.engine.Updates.State.Ready(news), "76-update-dialog") {
        androidx.compose.material3.Surface { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(24.dp)) { com.surge.dm.ui.UpdateDialogContent(news, allowed = false) } }
    }
    /** "Later" puts it away; "Update" asks once more, and only then something happens. */
    @Test fun updateButtons() {
        val up = com.surge.dm.engine.Updates
        up.setForTests(com.surge.dm.engine.Updates.State.Ready(news)); Prefs.updateLater.set(""); up.mayInstall = { false }
        try {
            rule.setContent { com.surge.dm.ui.theme.SurgeTheme { HomeScreen({}, {}, {}) } }
            rule.mainClock.advanceTimeBy(1000); rule.onNodeWithText("Update").performClick(); rule.mainClock.advanceTimeBy(1000)
            rule.onNodeWithText("Update to Surge 1.0.30?").assertExists(); org.junit.Assert.assertNull(nextOpened())
            rule.onNodeWithText("Continue").performClick(); rule.mainClock.advanceTimeBy(1000)
            org.junit.Assert.assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, nextOpened()!!.action)
            rule.onNodeWithText("Later").performClick(); rule.mainClock.advanceTimeBy(2000); rule.onNodeWithText("Surge 1.0.30 is ready").assertDoesNotExist()
        } finally { up.resetForTests() }
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi") @Test fun aboutLicenses() {
        aboutThenTap("Licenses")
        rule.onNodeWithText("SIL Open Font License 1.1").assertExists()
        // On a small screen the last lines are out of sight at first, and scrolling brings them in.
        val last = rule.onNodeWithText("Octicons (GitHub mark)")
        rule.onNodeWithText("Google Sans Flex").assertExists()
        last.performScrollTo()
        last.assertIsDisplayed()
    }
    /** The window keeps clear of the screen's edges: its height in parts of the screen, and a picture of it over the page. */
    private fun licenseWindow(name: String): Float {
        aboutThenTap("Licenses")
        val page = rule.onAllNodes(isRoot())[0].fetchSemanticsNode().size
        val window = rule.onNode(androidx.compose.ui.test.isDialog()).fetchSemanticsNode()
        val surface = rule.onNodeWithText("Surge is free software under the GNU General Public License 3. It is built with these open-source parts:").fetchSemanticsNode()
        val view = (surface.root as androidx.compose.ui.platform.ViewRootForTest).view
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("WINDOW $name ${window.size} of $page")
        return window.size.height / page.height.toFloat()
    }
    @Config(qualifiers = "w320dp-h893dp-night-xhdpi") @Test fun licensesHeight() {
        val share = licenseWindow("70-licenses")
        org.junit.Assert.assertTrue("$share of the screen", share in 0.5f..0.68f)
    }
    @Config(qualifiers = "w360dp-h640dp-xhdpi") @Test fun licensesHeightSmallPhone() {
        val share = licenseWindow("71-licenses-small")
        org.junit.Assert.assertTrue("$share of the screen", share in 0.5f..0.76f)
    }
    /** Robolectric can't draw a dialog window, so the sheet is drawn over the page as it appears on a phone. */
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun aboutCreatorLook() = shot("10c-about-creator") {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
            SettingsPageScreen(SettingsPage.ABOUT, {})
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.material3.BottomSheetDefaults.ScrimColor)
            )
            androidx.compose.material3.Surface(
                modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                shape = androidx.compose.material3.BottomSheetDefaults.ExpandedShape,
                color = androidx.compose.material3.BottomSheetDefaults.ContainerColor,
            ) {
                androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    androidx.compose.material3.BottomSheetDefaults.DragHandle()
                    com.surge.dm.ui.CreatorSheetContent()
                }
            }
        }
    }
    @Test fun appearance() = shot("11-appearance") { SettingsPageScreen(SettingsPage.APPEARANCE, {}) }
    @Test fun torrentsPage() = shot("12-torrents") { SettingsPageScreen(SettingsPage.TORRENTS, {}) }

    private fun clearAll() = DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }

    @Test fun emptyHome() { clearAll(); shot("13-empty") { HomeScreen({}, {}, {}) } }
    @Test fun emptyHomePulled() {
        clearAll()
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onRoot().performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 300f, durationMillis = 300) }
        rule.mainClock.advanceTimeBy(1_500)
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "14-empty-pulled.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun sheetLink() = shot("15-sheet-link") { AddDownloadSheet(AddRequest(url = "https://cdn.example.org/films/Big.Buck.Bunny.4K.60fps.mp4"), {}, preview = true) }
    @Test fun sheetTorrent() = shot("16-sheet-torrent") { AddDownloadSheet(AddRequest(mode = AddMode.TORRENT), {}, preview = true) }
    @Test fun sheetBatch() = shot("17-sheet-batch") { AddDownloadSheet(AddRequest(mode = AddMode.BATCH), {}, preview = true) }
    @Test fun sheetAdvanced() {
        rule.setContent { SurgeTheme { AddDownloadSheet(AddRequest(url = "https://cdn.example.org/films/Big.Buck.Bunny.4K.60fps.mp4"), {}, preview = true) } }
        rule.onNodeWithText("Advanced", substring = true).performClick()
        rule.mainClock.advanceTimeBy(1500)
        rule.waitForIdle()
        save("19-sheet-advanced")
    }
    @Test fun systemFontSticks() {
        // The font choice is saved and read back when the app starts again.
        Prefs.systemFont.set(true)
        Prefs.init(org.robolectric.RuntimeEnvironment.getApplication(), dir)
        org.junit.Assert.assertTrue(Prefs.systemFont.value)
        Prefs.systemFont.set(false)
    }

    @Test fun seedingDetail() {
        add(DownloadItem(10, kind = Kind.TORRENT, url = "magnet:?xt=urn:btih:2223456789abcdef0123456789abcdef01234567", fileName = "debian-13.2-amd64-netinst.iso",
            dir = dir, threads = 1, createdAt = now - 900_000, status = Status.COMPLETED, totalBytes = 754 * mb, downloadedBytes = 754 * mb,
            completedAt = now - 60_000, uploadedBytes = 212 * mb, activeMs = 120_000, infoHash = "2223456789abcdef0123456789abcdef01234567"))
        LiveStore.update(10) { it.copy(torrent = TorrentLive(state = "Seeding", peers = 9, seeds = 40, uploadRate = 310_000, numPieces = 3016, pieceSize = 262_144, pieces = BooleanArray(3016) { true })) }
        shot("18-seeding") { DetailScreen(10, {}) }
    }
    @Config(qualifiers = "w412dp-h1900dp-xhdpi") @Test fun home() = shot("1-home") { HomeScreen({}, {}, {}) }

    @Config(qualifiers = "w412dp-h1300dp-xhdpi") @Test fun homeSelecting() {
        Prefs.batteryHintDismissed.set(true)
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.mainClock.advanceTimeBy(1_000)
        // Long-press selects; then a tap adds another.
        rule.onNodeWithText("Episode 212 - The Long Road.mp3").performTouchInput { longClick() }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("android-studio-2026.2-linux.tar.gz").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("2 selected").assertExists()
        rule.onNodeWithContentDescription("Move up in the queue").assertExists()
        rule.onNodeWithContentDescription("Move down in the queue").assertExists()
        save("21-home-selecting")
        // Back to normal with the close button.
        rule.mainClock.autoAdvance = true
        rule.onNodeWithContentDescription("Clear selection").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("2 selected").assertDoesNotExist()
        rule.onNodeWithContentDescription("Settings").assertExists()
        rule.onNodeWithText("In progress").assertExists()
        Prefs.batteryHintDismissed.set(false)
    }

    /**
     * Scrolling the downloads moves only the list: the search bar stays where it is, and the "In progress"
     * heading stays whole, pinned right under it, while the downloads go beneath.
     */
    @Config(qualifiers = "w412dp-h640dp-xhdpi") @Test fun searchStaysPut() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.mainClock.advanceTimeBy(1_000)
        fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        val search = rule.onNodeWithText("Search downloads").fetchSemanticsNode().boundsInRoot
        val card = top("Big.Buck.Bunny.4K.60fps.mp4")
        rule.onRoot().performTouchInput { swipeUp(startY = centerY + 250f, endY = centerY - 250f, durationMillis = 300) }
        rule.mainClock.advanceTimeBy(2_000)
        org.junit.Assert.assertEquals(search.top, top("Search downloads"), 0.5f)
        // The list did scroll...
        org.junit.Assert.assertTrue(top("Big.Buck.Bunny.4K.60fps.mp4") < card)
        // ...and the heading is still there in full, below the search bar.
        rule.onNodeWithText("In progress").assertExists()
        org.junit.Assert.assertTrue(top("In progress") >= search.bottom)
        save("1c-home-scrolled")
    }
    /** "Download again" of something unfinished would throw away what is there: it asks first. */
    @Test fun startingOverAsksFirst() {
        val half = com.surge.dm.data.DownloadItem(id = 990, url = "https://a.example/film.mkv", fileName = "film.mkv", dir = "/tmp/none", threads = 4, createdAt = 1, status = Status.PAUSED,
            totalBytes = 2_000_000_000, downloadedBytes = 1_200_000_000, segments = listOf(com.surge.dm.data.Segment(0, 1_999_999_999, 1_200_000_000)), resumable = true)
        DownloadStore.add(half)
        rule.setContent { SurgeTheme { DetailScreen(990, onBack = {}) } }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Download again").performClick()
        rule.onNodeWithText("Start over?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(half.downloadedBytes, DownloadStore.get(990)!!.downloadedBytes)
        assertEquals(Status.PAUSED, DownloadStore.get(990)!!.status)
        DownloadStore.remove(990)
    }

    @Config(qualifiers = "w412dp-h1300dp-xhdpi") @Test fun swipeLeftAsksToDelete() {
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithText("q3-report.pdf").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Delete download?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        org.junit.Assert.assertNotNull(DownloadStore.get(5))
        rule.onNodeWithText("q3-report.pdf").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        org.junit.Assert.assertNull(DownloadStore.get(5))
    }
    @Config(qualifiers = "w412dp-h1500dp-xhdpi") @Test fun scheduling() {
        Prefs.scheduleStart.set(true)
        shot("22-scheduling") { SettingsPageScreen(SettingsPage.SCHEDULE, {}) }
        rule.onNodeWithText("Start downloads at").assertExists()
        rule.onNodeWithText("Shut down when finished").assertExists()
        Prefs.scheduleStart.set(false)
    }
    @Config(qualifiers = "w412dp-h1500dp-xhdpi") @Test fun schedulingTimeOpensAClock() {
        Prefs.startAt.set(90)
        rule.setContent { SurgeTheme { SettingsPageScreen(SettingsPage.SCHEDULE, {}) } }
        rule.waitForIdle()
        rule.onNodeWithText(com.surge.dm.util.formatMinutes(androidx.test.core.app.ApplicationProvider.getApplicationContext(), 90)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("OK").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("OK").assertDoesNotExist()
        Prefs.startAt.set(60)
    }
    @Test fun powerButtonAsksFirst() {
        rule.setContent { SurgeTheme { HomeScreen({}, {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Shut down").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Shut down Surge?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Shut down Surge?").assertDoesNotExist()
        org.junit.Assert.assertFalse(com.surge.dm.engine.Shutdown.closing.value)
    }
    /** Robolectric can't draw a dialog window, so the dialog is drawn over the page as it appears on a phone. */
    @Test fun shutdownLook() {
        Prefs.scheduleStart.set(true)
        shot("23-shutdown") {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                HomeScreen({}, {}, {})
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f)),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    androidx.compose.material3.Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = androidx.compose.ui.Modifier.padding(horizontal = 40.dp),
                    ) {
                        androidx.compose.foundation.layout.Column(
                            androidx.compose.ui.Modifier.padding(24.dp),
                            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                        ) {
                            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.PowerSettingsNew, null,
                                tint = androidx.compose.material3.MaterialTheme.colorScheme.secondary)
                            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(16.dp))
                            androidx.compose.material3.Text("Shut down Surge?", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
                            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(16.dp))
                            com.surge.dm.ui.ShutdownDialogBody(true) {}
                            androidx.compose.foundation.layout.Row(
                                androidx.compose.ui.Modifier.fillMaxWidth().padding(top = 16.dp),
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                            ) {
                                androidx.compose.material3.TextButton({}) { androidx.compose.material3.Text("Cancel") }
                                androidx.compose.material3.TextButton({}) { androidx.compose.material3.Text("Shut down") }
                            }
                        }
                    }
                }
            }
        }
        Prefs.scheduleStart.set(false)
    }
    @Config(qualifiers = "w412dp-h1300dp-xhdpi") @Test fun homeKept() {
        // Shut down with downloads kept: they wait for the scheduled start.
        Prefs.batteryHintDismissed.set(true)
        Prefs.scheduleStart.set(true)
        Prefs.startAt.set(60)
        listOf(1L, 4L).forEach { id -> DownloadStore.update(id) { it.copy(status = Status.PAUSED, held = true, speed = 0) } }
        shot("24-home-kept") { HomeScreen({}, {}, {}) }
        rule.onNodeWithText("2 downloads continue", substring = true).assertExists()
        rule.onAllNodes(androidx.compose.ui.test.hasText("Scheduled")).fetchSemanticsNodes().let { org.junit.Assert.assertEquals(2, it.size) }
        Prefs.scheduleStart.set(false)
        Prefs.batteryHintDismissed.set(false)
    }
    @Test fun homeDark() { Prefs.theme.set(2); shot("2-home-dark") { HomeScreen({}, {}, {}) }; Prefs.theme.set(0) }
    @Config(qualifiers = "w412dp-h2700dp-xhdpi") @Test fun detailHttp() = shot("3-detail-http") { DetailScreen(1, {}) }
    @Config(qualifiers = "w412dp-h2700dp-xhdpi") @Test fun detailTorrent() = shot("4-detail-torrent") { DetailScreen(2, {}) }
    @Test fun settings() = shot("5-settings") { SettingsScreen({}, {}) }
    @Test fun storage() = shot("6-storage") { SettingsPageScreen(SettingsPage.STORAGE, {}) }
    @Config(qualifiers = "w412dp-h1600dp-xhdpi") @Test fun downloads() = shot("7-settings-downloads") { SettingsPageScreen(SettingsPage.DOWNLOADS, {}) }

    @Config(qualifiers = "w412dp-h1300dp-xhdpi") @Test fun retryingDetail() {
        add(DownloadItem(11, url = "https://files.example.org/films/night.train.2026.1080p.mkv", fileName = "night.train.2026.1080p.mkv",
            dir = dir, threads = 2, createdAt = now - 900_000, status = Status.QUEUED, totalBytes = 4_475 * mb, downloadedBytes = 466 * mb,
            segments = listOf(Segment(0, 2_237 * mb - 1, 300 * mb), Segment(2_237 * mb, 4_475 * mb - 1, 166 * mb)), resumable = true,
            activeMs = 143_000, error = "Server busy, too many requests (HTTP 429)", retryAt = now + 4 * 60_000, autoRetries = 4))
        shot("19-retrying") { DetailScreen(11, {}) }
    }

    @Config(qualifiers = "w412dp-h1100dp-xhdpi") @Test fun homeRetrying() {
        DownloadStore.update(4) { it.copy(error = "Server busy, too many requests (HTTP 429)", retryAt = now + 90_000, autoRetries = 2) }
        shot("19b-home-retrying") { HomeScreen({}, {}, {}) }
    }

    @Test fun crashReport() = shot("20-crash") {
        val report = com.surge.dm.util.CrashLog.Report(
            now - 3_600_000, "Surge crashed",
            "Surge 1.0.7\nAndroid 16 (API 36)\nDevice: Google Pixel 9\nTime: 2026-12-20 23:14:05\nThread: main\n\n" +
                "java.lang.IllegalStateException: example\n\tat com.surge.dm.engine.DownloadService.onStartCommand(DownloadService.kt:61)\n" +
                "\tat android.app.ActivityThread.handleServiceArgs(ActivityThread.java:5121)",
        )
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f)),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            androidx.compose.material3.Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = androidx.compose.ui.Modifier.padding(24.dp),
            ) {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(24.dp)) {
                    androidx.compose.material3.Text("Surge closed unexpectedly", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(16.dp))
                    com.surge.dm.ui.CrashDialogContent(report)
                    androidx.compose.foundation.layout.Row(
                        androidx.compose.ui.Modifier.fillMaxWidth().padding(top = 16.dp),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                    ) {
                        androidx.compose.material3.TextButton({}) { androidx.compose.material3.Text("Copy") }
                        androidx.compose.material3.TextButton({}) { androidx.compose.material3.Text("Close") }
                        androidx.compose.material3.TextButton({}) { androidx.compose.material3.Text("Report") }
                    }
                }
            }
        }
    }
    @Config(qualifiers = "w412dp-h1500dp-xhdpi") @Test fun addTorrent() = shot("8-add-torrent") {
        AddDownloadSheet(AddRequest(url = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.example.org%3A1337", mode = AddMode.TORRENT), {}, preview = true)
    }
    @Config(qualifiers = "w412dp-h1500dp-xhdpi") @Test fun addLink() = shot("9-add-link") {
        AddDownloadSheet(AddRequest(url = "https://cdn.example.org/films/Big.Buck.Bunny.4K.60fps.mp4"), {}, preview = true)
    }
}
