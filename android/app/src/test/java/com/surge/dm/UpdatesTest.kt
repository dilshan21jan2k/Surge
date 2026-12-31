package com.surge.dm

import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ActivityScenario
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.InstallReceiver
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RearmReceiver
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.Updates
import com.surge.dm.engine.Updates.State
import com.surge.dm.util.CrashLog
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** New versions of Surge: found, fetched, checked and handed to Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdatesTest {
    private lateinit var site: TestSite
    private val app get() = RuntimeEnvironment.getApplication()
    private val apk = ByteArray(3_000_000) { (it * 31 + it / 977).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val started = CopyOnWriteArrayList<File>()
    private val folder get() = File(app.noBackupFilesDir, "update")

    @Before fun up() {
        site = TestSite(); Shutdown.resetForTests()
        NetworkMonitor.setForTests(online = true); Prefs.autoUpdate.set(true); Prefs.updateLater.set("")
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        Updates.resetForTests(); setUp()
        offer("1.0.30")
    }
    private fun setUp() {
        Updates.from = site.base + "/latest/updates.json"; Updates.allowed = site.base + "/download/"
        Updates.current = { "1.0.29" }; Updates.start = { started += it }; Updates.mayInstall = { true }; Updates.pauseMs = 50
    }
    @After fun down() { Updates.resetForTests(); site.close(); NetworkMonitor.setForTests(online = true); Shutdown.resetForTests(); DownloadStore.items.value.forEach { DownloadStore.remove(it.id) } }

    private fun offer(version: String, body: ByteArray = apk, sha: String = sha(body), url: String = site.base + "/download/$version/Surge.apk", size: Long = body.size.toLong()) {
        site.page("/latest/updates.json", """{"android":{"version":"$version","url":"$url","size":$size,"sha256":"$sha","notes":["One thing"," Another "]},"windows":{"version":"9.9.9"}}""", "application/json")
        site.file("/download/$version/Surge.apk", body)
    }
    private fun wait(ms: Long = 10_000, what: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); if (what()) return true; Thread.sleep(10) }; return what() }
    private fun ready() = wait { Updates.state.value is State.Ready }

    @Test fun foundFetchedAndStarted() = runBlocking {
        assertTrue(Updates.look())
        assertTrue("${Updates.state.value}", ready())
        assertEquals(listOf("One thing", "Another"), (Updates.state.value as State.Ready).news.notes)
        assertTrue(started.isEmpty()) // never by itself
        assertTrue(Updates.install())
        assertTrue(started.single().readBytes().contentEquals(apk))
        assertTrue(Updates.state.value is State.Installing)
        assertFalse(Updates.install())
    }

    @Test fun nothingNew() = runBlocking {
        for (v in listOf("1.0.29", "1.0.28", "0.9")) { offer(v); assertFalse(v, Updates.look()); assertEquals(State.None, Updates.state.value) }
        for ((a, b) in listOf("1.0.30" to "1.0.9", "1.1" to "1.0.99", "2.0" to "1.9.9")) { assertTrue(Updates.newer(a, b)); assertFalse(Updates.newer(b, a)) }
        assertFalse(Updates.newer("1.0", "1.0.0"))
        // Once a day is enough.
        assertFalse(Updates.due())
    }

    /** A page that isn't there, or an answer that isn't what it should be, changes nothing. */
    @Test fun wrongAnswers() = runBlocking {
        val bad = listOf<() -> Unit>(
            { offer("1.0.30", url = "https://example.com/Surge.apk") }, { offer("1.0.30", url = site.base + "/download/../x.apk") },
            { offer("1.0.30", sha = "abc") }, { offer("1.0.30", size = 0) }, { offer("1.0.30", size = 9_000_000_000) }, { offer("1.0.30/../x") },
            { site.page("/latest/updates.json", "<html>Not found</html>") }, { site.page("/latest/updates.json", "", code = 404) },
        )
        for ((i, b) in bad.withIndex()) { b(); try { Updates.look(); fail("$i") } catch (_: Exception) { }; assertEquals("$i", State.None, Updates.state.value) }
        assertTrue(Updates.due())
        // Only for computers.
        site.page("/latest/updates.json", """{"windows":{"version":"9.9.9"}}"""); assertFalse(Updates.look())
        assertTrue(started.isEmpty()); assertTrue(folder.listFiles().orEmpty().isEmpty())
    }

    /** As it stands on Surge's page, written by tools/release.py. */
    @Test fun readsTheRealFile() {
        Updates.resetForTests()
        val text = javaClass.getResource("/updates.json")!!.readText()
        val n = Updates.read(text)!!
        assertEquals("https://github.com/dilshan21jan2k/Surge/releases/download/android-1.0.29/Surge.apk", n.url)
        assertEquals("1.0.29", n.version); assertTrue(n.size > 0 && n.sha.length == 64 && n.notes.isNotEmpty() && n.notes.none { it.startsWith("-") })
        for (other in listOf("dilshan21jan2k" to "somebody", "https:" to "http:", "github.com" to "github.com.example.org")) try { Updates.read(text.replace(other.first, other.second)); fail("$other") } catch (_: java.io.IOException) { }
    }

    /** Something else than what was announced is never kept, and never installed. */
    @Test fun damagedIsThrownAway() = runBlocking {
        offer("1.0.30", sha = sha(ByteArray(5)))
        Updates.look()
        assertTrue(wait { site.hits.count { it.path.endsWith(".apk") } == 4 && Updates.state.value is State.Found })
        assertTrue(folder.listFiles().orEmpty().isEmpty())
        offer("1.0.30"); Updates.look(); assertTrue(ready())
        // Changed while it was waiting.
        folder.listFiles()!!.single().writeBytes(apk.copyOf().also { it[1000] = (it[1000] + 1).toByte() })
        assertFalse(Updates.install()); assertTrue(started.isEmpty()); assertTrue(Updates.state.value is State.Found)
    }

    /** Half of it is there from the last time. */
    @Test fun goesOnWhereItStopped() = runBlocking {
        folder.mkdirs(); File(folder, "Surge-1.0.30.apk.part").writeBytes(apk.copyOf(1_800_000))
        Updates.look(); assertTrue(ready())
        assertEquals("bytes=1800000-", site.hits.single { it.path.endsWith(".apk") }.headers["range"])
        assertTrue(Updates.install()); assertTrue(started.single().readBytes().contentEquals(apk))
    }

    @Test fun onlyWhatIsWanted() = runBlocking {
        Prefs.autoUpdate.set(false); Updates.look()
        assertTrue(Updates.state.value is State.Found)
        Prefs.autoUpdate.set(true); NetworkMonitor.setForTests(online = true, metered = true); Updates.look()
        assertTrue(Updates.state.value is State.Found); assertTrue(site.hits.none { it.path.endsWith(".apk") })
        Updates.load(asked = true); assertTrue(ready())
        val news = (Updates.state.value as State.Ready).news
        Updates.later(news); assertTrue(Updates.putOff(Prefs.updateLater.value, Prefs.updateLaterAt.value, news))
        assertFalse(Updates.putOff(Prefs.updateLater.value, Prefs.updateLaterAt.value - 4 * 86_400_000L, news))
        assertFalse(Updates.putOff(Prefs.updateLater.value, Prefs.updateLaterAt.value, news.copy(version = "1.0.31")))
    }

    /** Without a connection nothing happens; as soon as there is one, Surge looks, and once it is free of charge, it fetches. */
    @Test fun looksWhenThereIsAConnection() = runBlocking {
        NetworkMonitor.setForTests(online = false); Updates.byItself = true
        val watching = Updates.watch()!!
        try {
            Thread.sleep(300); assertTrue(site.hits.isEmpty())
            NetworkMonitor.setForTests(online = true, metered = true)
            assertTrue(wait { Updates.state.value is State.Found }); Thread.sleep(300)
            assertEquals(1, site.hits.size)
            NetworkMonitor.setForTests(online = true, metered = false)
            assertTrue(ready()); assertEquals(1, site.hits.count { it.path.endsWith(".json") })
        } finally { watching.cancel(); Updates.byItself = false }
    }

    /** Surge was closed with an update waiting; and what is left after it was installed. */
    @Test fun waitsAndCleansUp() = runBlocking {
        Updates.look(); assertTrue(ready())
        Updates.init(app); assertTrue(Updates.state.value is State.Ready)
        assertEquals(emptyList<String>(), Updates.notesOfThis())
        Updates.current = { "1.0.30" }; Updates.init(app)
        assertEquals(State.None, Updates.state.value); assertTrue(folder.listFiles().orEmpty().isEmpty())
        assertEquals(listOf("One thing", "Another"), Updates.notesOfThis())
        assertFalse("installed by hand", Updates.goOn()); assertNull(Updates.news())
    }

    /** What was downloading goes on, what was paused stays paused, also where Android says that the user had stopped Surge. */
    @Test fun downloadsGoOn() = runBlocking {
        fun add(id: Long, s: Status) = DownloadStore.add(DownloadItem(id = id, url = "http://127.0.0.1:1/$id.zip", fileName = "$id.zip", dir = folder.path, threads = 1, createdAt = 1, status = s))
        NetworkMonitor.setForTests(online = false)
        add(1, Status.QUEUED); add(2, Status.PAUSED); add(3, Status.COMPLETED)
        NetworkMonitor.setForTests(online = true); Updates.look(); assertTrue(ready()); NetworkMonitor.setForTests(online = false)
        assertTrue(Updates.install())
        // Android closes Surge, and starts the new one.
        DownloadStore.update(1) { it.copy(status = Status.PAUSED) }
        Updates.current = { "1.0.30" }; Updates.init(app)
        assertTrue(Updates.goOn())
        assertEquals(Status.QUEUED, DownloadStore.get(1)!!.status); assertEquals(Status.PAUSED, DownloadStore.get(2)!!.status)
        // Only once.
        DownloadStore.update(1) { it.copy(status = Status.PAUSED) }; assertFalse(Updates.goOn()); assertEquals(Status.PAUSED, DownloadStore.get(1)!!.status)
        // And a word about it.
        val nm = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        RearmReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals("Version 1.0.30 is installed. Tap to open it.", nm.allNotifications.single { it.extras.getString("android.title") == "Surge is up to date" }.extras.getString("android.text"))
        assertNull(Updates.news())
    }

    /** The update never came to be: nothing is started that the user had stopped since. */
    @Test fun notInstalledAfterAll() = runBlocking {
        Updates.look(); assertTrue(ready())
        DownloadStore.add(DownloadItem(id = 1, url = "http://127.0.0.1:1/1.zip", fileName = "1.zip", dir = folder.path, threads = 1, createdAt = 1, status = Status.PAUSED))
        Updates.install(); Updates.init(app)
        assertFalse(Updates.goOn()); assertEquals(Status.PAUSED, DownloadStore.get(1)!!.status); assertTrue(Updates.state.value is State.Ready)
    }

    private fun answer(status: Int, more: Intent.() -> Unit = {}) = InstallReceiver().onReceive(app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, status).apply(more))

    @Test fun whatAndroidAnswers() = runBlocking {
        Updates.look(); assertTrue(ready())
        // The user said no: it can be tried again, and nothing needs to be said.
        Updates.install(); answer(PackageInstaller.STATUS_FAILURE_ABORTED); assertTrue(Updates.state.value is State.Ready); assertEquals(0, ShadowToast.shownToastCount())
        Updates.install(); answer(PackageInstaller.STATUS_FAILURE_STORAGE); assertTrue(Updates.state.value is State.Ready)
        assertEquals("There isn't enough space for the update", ShadowToast.getTextOfLatestToast())
        Updates.install(); answer(PackageInstaller.STATUS_FAILURE_INVALID); assertTrue(Updates.state.value is State.Found); assertTrue(folder.listFiles().orEmpty().isEmpty())
        // No answer at all, or it couldn't even be started.
        Updates.look(); assertTrue(ready()); Updates.patienceMs = 100; Updates.install(); assertTrue(ready())
        Updates.start = { throw java.io.IOException("no space") }; assertFalse(Updates.install()); assertTrue(Updates.state.value is State.Ready)
    }

    /** Android wants to ask the user itself: its window opens as soon as Surge is on the screen. */
    @Test fun androidAsks() = runBlocking {
        Updates.look(); assertTrue(ready()); Updates.install()
        val scenario = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java))
        try {
            answer(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, Intent("the.question")) }
            var opened: Intent? = null
            assertTrue(wait { scenario.onActivity { a -> shadowOf(a).nextStartedActivity?.let { if (it.action == "the.question") opened = it } }; opened != null })
            assertNull(Updates.question.value)
        } finally { scenario.close() }
    }

    /** The first time, the user has to allow it in Android's settings. Back in Surge, the update goes on, even if Android closed Surge meanwhile. */
    @Test fun allowedFirst() = runBlocking {
        Updates.look(); assertTrue(ready()); Updates.mayInstall = { false }
        val page = Updates.askToAllow()
        assertEquals("package:com.surge.dm", page.dataString)
        Updates.onShown(); Thread.sleep(300); assertTrue("still not allowed", started.isEmpty())
        Updates.askToAllow(); Updates.mayInstall = { true }
        Updates.init(app); Updates.onShown(); assertTrue(wait { started.size == 1 })
        // Opening Surge doesn't install anything otherwise.
        Updates.failed(null); Updates.onShown(); Thread.sleep(300); assertEquals(1, started.size)
    }

    /** What is really given to Android. */
    @Test fun handedToAndroid() = runBlocking {
        Updates.resetForTests(); setUp(); Updates.start = { com.surge.dm.engine.ApkInstaller.start(app, it) }
        Updates.look(); assertTrue(ready()); assertTrue(Updates.install())
        val s = app.packageManager.packageInstaller.mySessions.single()
        assertEquals("com.surge.dm", s.appPackageName); assertNotNull(CrashLog.version(app))
    }
}
