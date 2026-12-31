package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Status
import com.surge.dm.engine.TorrentEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.libtorrent4j.LibTorrent
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.settings_pack
import org.robolectric.shadows.ShadowStatFs
import com.surge.dm.util.formatBytes
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Runs Surge's real torrent engine against a second libtorrent session on this machine:
 * a magnet link (no .torrent file) must fetch its metadata from the seeder and then download.
 * Needs the torrent library for this machine (tools/torrent_library.sh ... host); skipped when it isn't there.
 */
@RunWith(LibtorrentTestRunner::class)
@Config(sdk = [35])
class TorrentEngineTest {
    private val native = File("src/test/native/libtorrent4j.so").absoluteFile
    private val work: File by lazy { Files.createTempDirectory("surge-torrent").toFile() }
    private var seeder: SessionManager? = null
    private val others = mutableListOf<SessionManager>()
    private var torrentBytes = ByteArray(0)

    @Before
    fun setUp() {
        assumeTrue("the torrent library for Linux is not in src/test/native", native.isFile)
        System.setProperty("libtorrent4j.jni.path", native.path)
        ShadowStatFs.registerStats(work, 1 shl 20, 1 shl 20, 1 shl 20)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
    }

    @After
    fun tearDown() {
        runCatching { seeder?.stop() }
        others.forEach { runCatching { it.stop() } }
        TorrentEngine.shutdown()
        work.deleteRecursively()
    }

    private fun localPack(port: Int) = SettingsPack().listenInterfaces("127.0.0.1:$port").apply {
        setEnableDht(false)
        setEnableLsd(false)
        setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
        setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
        setBoolean(settings_pack.bool_types.allow_multiple_connections_per_ip.swigValue(), true)
    }

    private fun startSeeder(port: Int, uploadSlots: Int? = null): Pair<TorrentInfo, ByteArray> {
        val seedDir = File(work, "seed").apply { mkdirs() }
        val data = Random(7).nextBytes(3 * 1024 * 1024 + 12_345)
        val file = File(seedDir, "sample.bin").apply { writeBytes(data) }
        torrentBytes = singleFileTorrent(file.name, data)
        val ti = TorrentInfo.bdecode(torrentBytes)
        val sp = localPack(port).let { if (uploadSlots != null) TorrentEngine.withUploadSlots(it, uploadSlots) else it }
        val s = SessionManager(false).also { seeder = it }
        s.start(SessionParams(sp))
        // As Surge does: peers on this machine count like any other, so the upload slots apply to them.
        if (uploadSlots != null) TorrentEngine.treatLocalPeersAlike(s)
        s.download(ti, seedDir)
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            val st = s.find(ti.infoHash())?.status()
            if (st != null && (st.state() == TorrentStatus.State.SEEDING || st.isSeeding)) return ti to data
            Thread.sleep(200)
        }
        error("The test seeder never started seeding")
    }

    /**
     * A .torrent for one file, built by hand. (libtorrent's own TorrentBuilder reads through memory-mapped
     * files and installs a crash-signal handler that a desktop JVM can't share; Surge never creates torrents.)
     */
    private fun singleFileTorrent(name: String, data: ByteArray, pieceLength: Int = 256 * 1024): ByteArray {
        val pieces = java.io.ByteArrayOutputStream()
        var off = 0
        while (off < data.size) {
            val end = minOf(off + pieceLength, data.size)
            pieces.write(java.security.MessageDigest.getInstance("SHA-1").digest(data.copyOfRange(off, end)))
            off = end
        }
        val out = java.io.ByteArrayOutputStream()
        fun str(v: String) = out.write("${v.toByteArray().size}:$v".toByteArray())
        out.write("d4:infod".toByteArray())
        str("length"); out.write("i${data.size}e".toByteArray())
        str("name"); str(name)
        str("piece length"); out.write("i${pieceLength}e".toByteArray())
        str("pieces"); out.write("${pieces.size()}:".toByteArray()); out.write(pieces.toByteArray())
        out.write("ee".toByteArray())
        return out.toByteArray()
    }

    private fun addMagnet(id: Long, magnet: String, dir: File, status: Status = Status.PAUSED) = DownloadStore.add(
        DownloadItem(
            id = id, kind = Kind.TORRENT, url = magnet, fileName = "Magnet link", dir = dir.path, threads = 1,
            createdAt = System.currentTimeMillis(), status = status, resumable = true,
        )
    )

    @Test(timeout = 180_000)
    fun magnetFetchesMetadataFromPeersThenDownloads() = runBlocking {
        val (ti, data) = startSeeder(47881)
        val dl = File(work, "dl").apply { mkdirs() }
        ShadowStatFs.registerStats(dl, 1 shl 20, 1 shl 20, 1 shl 20)
        // "&amp;" as copied from a web page must not hide the peer address.
        addMagnet(1, "magnet:?xt=urn:btih:${ti.infoHash().toHex()}&amp;dn=sample.bin&amp;x.pe=127.0.0.1:47881", dl, Status.QUEUED)

        // "Seed while downloading" is off by default: the whole time it downloads, Surge offers no upload slots.
        com.surge.dm.data.Prefs.seedWhileDownloading.set(false)
        val slots = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        val watch = launch(Dispatchers.IO) {
            while (true) {
                val v = TorrentEngine.sessionUploadSlots()
                if (v != null && DownloadStore.get(1)?.status?.isActive == true) slots += v
                delay(10)
            }
        }
        withTimeout(150_000) { TorrentEngine.run(1) }
        watch.cancelAndJoin()
        assertEquals("upload slots seen while downloading", setOf(0), slots.toSet())

        val item = DownloadStore.get(1)!!
        assertEquals(Status.COMPLETED, item.status)
        assertEquals("sample.bin", item.fileName)
        assertEquals(ti.infoHash().toHex(), item.infoHash)
        assertArrayEquals(data, File(dl, "sample.bin").readBytes())
        // The metadata was kept as a .torrent file, so a restart doesn't need peers to resume.
        assertNotNull("torrent file recorded", item.torrentFile)
        val saved = File(item.torrentFile!!)
        assertTrue("torrent file written", saved.isFile)
        assertEquals(ti.infoHash(), TorrentInfo(saved).infoHash())
        // With nothing left to do the session shut down, keeping what the DHT learned for next time.
        assertTrue(File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "torrents/session.dat").isFile)
    }

    /**
     * Surge stops sharing while it downloads by giving libtorrent no upload slots. A seeder set up that way
     * must send nothing at all (libtorrent then skips its "optimistic" unchoke too), and must start sending
     * once the slots come back during the same session, as they do in Surge when the download finishes.
     */
    @Test(timeout = 150_000)
    fun noUploadSlotsMeansNothingIsSent() {
        val (ti, data) = startSeeder(47883, uploadSlots = 0)
        val dir = File(work, "leech").apply { mkdirs() }
        val leecher = SessionManager(false).also { others += it }
        leecher.start(SessionParams(localPack(47884)))
        // Its own copy of the metadata: the two sessions must not share one native torrent_info.
        val own = TorrentInfo.bdecode(torrentBytes)
        leecher.download(own, dir, null, null, listOf(org.libtorrent4j.TcpEndpoint("127.0.0.1", 47883)), org.libtorrent4j.TorrentFlags.AUTO_MANAGED)
        var h = leecher.find(ti.infoHash())
        val until = System.currentTimeMillis() + 10_000
        while (h == null && System.currentTimeMillis() < until) { Thread.sleep(100); h = leecher.find(ti.infoHash()) }
        assertNotNull(h)
        h!!
        val seen = System.currentTimeMillis() + 20_000
        while (h.status().numPeers() == 0 && System.currentTimeMillis() < seen) Thread.sleep(200)
        Thread.sleep(10_000)
        val before = h.status()
        assertTrue("the peers met (peers: ${before.numPeers()})", before.numPeers() >= 1)
        assertEquals("bytes received from a seeder with no upload slots", 0L, before.totalDone())

        val s = seeder!!
        s.applySettings(TorrentEngine.withUploadSlots(s.settings(), 8))
        val deadline = System.currentTimeMillis() + 90_000
        while (!h.status().isFinished && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertTrue("finished after upload slots came back", h.status().isFinished)
        assertArrayEquals(data, File(dir, "sample.bin").readBytes())
    }

    /**
     * Deleting a torrent that is being followed: libtorrent before 2.1.3 could then free it on the thread that was just
     * reading its status, and damage its list of peers. Closing the session meanwhile must be safe as well.
     */
    @Test(timeout = 150_000)
    fun removingTorrentsWhileTheyAreFollowed() = runBlocking {
        val (ti, _) = startSeeder(47885)
        val dl = File(work, "dl3").apply { mkdirs() }
        ShadowStatFs.registerStats(dl, 1 shl 20, 1 shl 20, 1 shl 20)
        val saved = TorrentEngine.saveTorrentFile(77, torrentBytes)
        val magnet = "magnet:?xt=urn:btih:${ti.infoHash().toHex()}&x.pe=127.0.0.1:47885"
        val failures = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        // Others read all the time, as the settings and the list of downloads do.
        val watch = launch(Dispatchers.IO) { while (true) { TorrentEngine.sessionUploadSlots(); TorrentEngine.applySettings(); delay(1) } }
        repeat(24) { round ->
            val id = 100L + round
            addMagnet(id, magnet, dl, Status.QUEUED)
            if (round % 2 == 0) DownloadStore.update(id) { it.copy(torrentFile = File(saved).copyTo(File(work, "$id.torrent")).path) }
            val job = launch(Dispatchers.IO) {
                try { TorrentEngine.run(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { failures += e }
            }
            delay(Random(round).nextLong(5, 400))
            // What DownloadEngine.delete does.
            job.cancel()
            TorrentEngine.pause(id)
            TorrentEngine.remove(id, deleteFiles = round % 3 == 0)
            DownloadStore.remove(id)
            if (round % 4 == 3) TorrentEngine.stopIfIdle()
            withTimeout(20_000) { job.join() }
        }
        watch.cancelAndJoin()
        assertEquals("errors of torrents that were only removed", emptyList<Throwable>(), failures.toList())
        // And it still works: the same torrent downloads to the end.
        addMagnet(200, magnet, dl, Status.QUEUED)
        withTimeout(60_000) { TorrentEngine.run(200) }
        assertEquals(Status.COMPLETED, DownloadStore.get(200)!!.status)
    }

    @Test(timeout = 90_000)
    fun saysSoWhenThereIsTooLittleSpace() = runBlocking {
        val (_, data) = startSeeder(47886)
        val dl = File(work, "dl4").apply { mkdirs() }
        ShadowStatFs.registerStats(dl, 1000, 100, 100) // 400 KB free
        addMagnet(300, "", dl, Status.QUEUED)
        DownloadStore.update(300) { it.copy(torrentFile = TorrentEngine.saveTorrentFile(300, torrentBytes)) }
        val error = runCatching { withTimeout(60_000) { TorrentEngine.run(300) } }.exceptionOrNull()
        assertTrue("$error", error is com.surge.dm.engine.FatalDownloadException)
        assertEquals("Not enough space: needs ${formatBytes(data.size.toLong())}, ${formatBytes(409_600)} free", error!!.message)
    }

    /** libtorrent4j's Java classes number the settings themselves; the numbers must be those of the library. */
    @Test
    fun javaClassesFitTheLibrary() {
        assertEquals("2.1.3.0", LibTorrent.version())
        var n = 0
        for (type in listOf(settings_pack.string_types::class.java, settings_pack.bool_types::class.java, settings_pack.int_types::class.java)) {
            val number = type.getMethod("swigValue")
            for (f in type.fields) {
                // The end marks, and peers in web browsers, which Surge's library is built without.
                if (f.type != type || f.name.endsWith("_setting_internal") || "webtorrent" in f.name || "websocket" in f.name) continue
                assertEquals(f.name, org.libtorrent4j.swig.libtorrent.name_for_setting(number.invoke(f.get(null)) as Int)); n++
            }
        }
        assertEquals("settings compared", 215, n)
        assertEquals(-1, LibTorrent.findMetricIdx("no such thing"))
        assertTrue(LibTorrent.findMetricIdx("net.recv_bytes") >= 0)
    }

    @Test(timeout = 120_000)
    fun waitingForMetadataStopsAtOnceWhenPaused() = runBlocking {
        val dl = File(work, "dl2").apply { mkdirs() }
        // Nobody listens on this port, so the metadata can never arrive.
        addMagnet(2, "magnet:?xt=urn:btih:${"ab".repeat(20)}&dn=nobody&x.pe=127.0.0.1:47999", dl)
        val job = launch(Dispatchers.IO) { TorrentEngine.run(2) }
        val deadline = System.currentTimeMillis() + 20_000
        while (LiveStore.stats.value[2]?.torrent?.state == null && System.currentTimeMillis() < deadline) delay(100)
        val state = LiveStore.stats.value[2]?.torrent?.state
        assertTrue("state while waiting: $state", state in setOf("Connecting to DHT", "Finding peers", "Fetching metadata"))
        assertEquals("ab".repeat(20), DownloadStore.get(2)?.infoHash) // known before the metadata, so pause works

        val t = System.currentTimeMillis()
        job.cancelAndJoin()
        assertTrue("stopped in ${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 3_000)
        TorrentEngine.remove(2, deleteFiles = false)
    }
}
