package com.surge.dm

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.Updates
import com.surge.dm.engine.Updates.State
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** New versions of Surge: found, fetched, checked and handed to the installer. */
@RunWith(FreshSurge::class)
class UpdatesTest {
    private lateinit var site: TestSite
    private val installer = ByteArray(3_000_000) { (it * 31 + it / 977).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val started = java.util.concurrent.CopyOnWriteArrayList<File>()
    private val folder get() = File(App.ctx.cacheDir, "update")

    @Before fun up() {
        site = TestSite()
        NetworkMonitor.setForTests(online = true); Prefs.autoUpdate.set(true)
        Updates.resetForTests(); setUp()
        offer("1.0.7")
    }
    private fun setUp() {
        Updates.from = site.base + "/latest/updates.json"; Updates.allowed = site.base + "/download/"
        Updates.current = { "1.0.6" }; Updates.start = { started += it }
    }
    @After fun down() { Updates.resetForTests(); site.close() }

    private fun offer(version: String, body: ByteArray = installer, sha: String = sha(body), url: String = site.base + "/download/$version/SurgeSetup.exe", size: Long = body.size.toLong()) {
        site.page("/latest/updates.json", """{"windows":{"version":"$version","url":"$url","size":$size,"sha256":"$sha","notes":["One thing"," Another "]},"android":{"version":"9.9.9"}}""", "application/json")
        site.file("/download/$version/SurgeSetup.exe", body)
    }
    private fun wait(ms: Long = 10_000, what: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { if (what()) return true; Thread.sleep(10) }; return what() }
    private fun ready() = wait { Updates.state.value is State.Ready }

    @Test fun foundFetchedAndStarted() = runBlocking {
        assertTrue(Updates.look())
        assertTrue("${Updates.state.value}", ready())
        val news = (Updates.state.value as State.Ready).news
        assertEquals(listOf("One thing", "Another"), news.notes)
        assertTrue(started.isEmpty()) // never by itself
        assertTrue(Updates.install())
        assertTrue(started.single().readBytes().contentEquals(installer))
        assertTrue(Updates.state.value is State.Installing)
        assertFalse(Updates.install())
    }

    @Test fun nothingNew() = runBlocking {
        for (v in listOf("1.0.6", "1.0.5", "0.9")) { offer(v); assertFalse(v, Updates.look()); assertEquals(State.None, Updates.state.value) }
        for ((a, b) in listOf("1.0.10" to "1.0.9", "1.1" to "1.0.99", "2.0" to "1.9.9")) { assertTrue(Updates.newer(a, b)); assertFalse(Updates.newer(b, a)) }
        assertFalse(Updates.newer("1.0", "1.0.0"))
    }

    /** A page that isn't there yet, or an answer that isn't what it should be, changes nothing. */
    @Test fun wrongAnswers() = runBlocking {
        val good = sha(installer)
        val bad = listOf<() -> Unit>(
            { offer("1.0.7", url = "https://example.com/SurgeSetup.exe") }, { offer("1.0.7", url = site.base + "/download/../x.exe") },
            { offer("1.0.7", sha = "abc") }, { offer("1.0.7", size = 0) }, { offer("1.0.7", size = 9_000_000_000) }, { offer("1.0.7;calc") },
            { site.page("/latest/updates.json", "<html>Not found</html>") }, { site.page("/latest/updates.json", "", code = 404) },
        )
        for ((i, b) in bad.withIndex()) { b(); try { Updates.look(); fail("$i") } catch (_: Exception) { }; assertEquals("$i", State.None, Updates.state.value) }
        assertEquals(64, good.length)
        // Only for phones.
        site.page("/latest/updates.json", """{"android":{"version":"9.9.9"}}"""); assertFalse(Updates.look())
        assertTrue(started.isEmpty()); assertTrue(folder.listFiles().orEmpty().isEmpty())
    }

    /** As tools/release.py writes it. */
    @Test fun readsARealRelease() {
        Updates.resetForTests()
        val at = "${Updates.PAGE}/releases/download/windows-1.0.6/SurgeSetup.exe"; val sum = "f33cf22221db8b53ef35fb1aabd5db19fcebd7be355346fdfdc1728f5ba10356"
        fun json(url: String) = "{\n  \"windows\": {\n    \"version\": \"1.0.6\",\n    \"url\": \"$url\",\n    \"size\": 91228711,\n    \"sha256\": \"$sum\",\n    \"notes\": [\n      \"“Restart to update” installs them.\"\n    ]\n  }\n}\n"
        val n = Updates.read(json(at))!!
        assertEquals(Updates.News("1.0.6", at, 91228711, sum, listOf("“Restart to update” installs them.")), n)
        for (other in listOf(at.replace("dilshan21jan2k", "somebody"), at.replace("https:", "http:"), at.replace("github.com", "github.com.example.org"))) try { Updates.read(json(other)); fail(other) } catch (_: java.io.IOException) { }
    }

    /** Something else than what was announced is never kept, and never run. */
    @Test fun damagedIsThrownAway() = runBlocking {
        offer("1.0.7", sha = sha(ByteArray(5)))
        Updates.look()
        assertTrue(wait { site.hits.count { it.path.endsWith(".exe") } >= 1 && folder.listFiles().orEmpty().isEmpty() })
        assertFalse(Updates.state.value is State.Ready)
        Updates.resetForTests(); setUp(); offer("1.0.7"); Updates.look(); assertTrue(ready())
        // Changed while it was waiting on the disk.
        val f = folder.listFiles()!!.single(); f.writeBytes(installer.copyOf().also { it[1000] = (it[1000] + 1).toByte() })
        assertFalse(Updates.install()); assertTrue(started.isEmpty()); assertTrue(Updates.state.value is State.Found)
    }

    /** Half of it is there from the last time. */
    @Test fun goesOnWhereItStopped() = runBlocking {
        folder.mkdirs(); File(folder, "SurgeSetup-1.0.7.exe.part").writeBytes(installer.copyOf(1_800_000))
        Updates.look(); assertTrue(ready())
        assertEquals("bytes=1800000-", site.hits.single { it.path.endsWith(".exe") }.headers["range"])
        assertTrue(Updates.install()); assertTrue(started.single().readBytes().contentEquals(installer))
    }

    @Test fun asksFirstIfThatIsWanted() = runBlocking {
        Prefs.autoUpdate.set(false); Updates.look()
        assertTrue(Updates.state.value is State.Found)
        Prefs.autoUpdate.set(true); NetworkMonitor.setForTests(online = true, metered = true); Updates.look()
        assertTrue(Updates.state.value is State.Found); assertTrue(site.hits.none { it.path.endsWith(".exe") })
        Updates.load(); assertTrue(ready())
    }

    /** Surge was closed with an update waiting; and what is left after it was installed. */
    @Test fun waitsAndCleansUp() = runBlocking {
        Updates.look(); assertTrue(ready())
        Updates.init(App.ctx); assertTrue(Updates.state.value is State.Ready)
        assertEquals(emptyList<String>(), Updates.notesOfThis())
        Updates.justUpdated() // 1.0.6 has run
        Updates.current = { "1.0.7" }; Updates.init(App.ctx)
        assertEquals(State.None, Updates.state.value); assertTrue(folder.listFiles().orEmpty().isEmpty())
        assertEquals(listOf("One thing", "Another"), Updates.notesOfThis())
        assertTrue(Updates.justUpdated()); assertFalse(Updates.justUpdated())
    }

    /** The installer didn't do anything, or couldn't be started. */
    @Test fun canBeTriedAgain() = runBlocking {
        Updates.look(); assertTrue(ready()); Updates.patienceMs = 100
        Updates.install(); assertTrue(ready())
        Updates.start = { throw java.io.IOException("blocked") }; assertFalse(Updates.install()); assertTrue(Updates.state.value is State.Ready)
    }
}
