package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Status
import com.surge.dm.engine.TorrentEngine
import android.provider.Settings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random

/** A torrent that was stopped halfway goes on from there: nothing that is on the phone is fetched twice. */
@RunWith(LibtorrentTestRunner::class)
@Config(sdk = [35])
class TorrentResumeTest {
    private val native = File("src/test/native/libtorrent4j.so").absoluteFile
    private val work: File by lazy { Files.createTempDirectory("surge-resume").toFile() }
    private val seeders = mutableListOf<SessionManager>()
    private var tracker: HttpServer? = null
    @Volatile private var asked = 0
    private val port = 47901
    /** Four senders with addresses of their own, as Surge connects to each address once. */
    private val hosts = 1..4
    private val piece = 4 shl 20
    private val data = Random(11).nextBytes(64 shl 20)
    private val dl: File by lazy { File(work, "dl").apply { mkdirs() } }
    private lateinit var info: TorrentInfo

    @Before
    fun setUp() {
        TorrentEngine.saveEveryMs = 1_000
        assumeTrue("the torrent library for Linux is not in src/test/native", native.isFile)
        System.setProperty("libtorrent4j.jni.path", native.path)
        ShadowStatFs.registerStats(work, 1 shl 20, 1 shl 20, 1 shl 20)
        ShadowStatFs.registerStats(dl, 1 shl 20, 1 shl 20, 1 shl 20)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }

        tracker = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/announce") { x ->
                asked++
                val out = ByteArrayOutputStream()
                out.write("d8:intervali60e12:min intervali1e5:peers${hosts.count() * 6}:".toByteArray())
                hosts.forEach { out.write(byteArrayOf(127, 0, 0, it.toByte(), (port shr 8).toByte(), port.toByte())) }
                out.write("e".toByteArray())
                x.sendResponseHeaders(200, out.size().toLong()); x.responseBody.use { it.write(out.toByteArray()) }
            }
            start()
        }
        val seed = File(work, "seed").apply { mkdirs() }
        File(seed, "big.bin").writeBytes(data)
        val torrent = torrent("http://127.0.0.1:${tracker!!.address.port}/announce")
        info = TorrentInfo.bdecode(torrent)
        hosts.forEach { host ->
            val s = SessionManager(false).also { seeders += it }
            s.start(SessionParams(SettingsPack().listenInterfaces("127.0.0.$host:$port").uploadRateLimit(2 shl 20).apply {
                setEnableDht(false); setEnableLsd(false)
                setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
                setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
                setBoolean(settings_pack.bool_types.allow_multiple_connections_per_ip.swigValue(), true)
            }))
            TorrentEngine.treatLocalPeersAlike(s)
            s.download(info, seed)
        }
        val until = System.currentTimeMillis() + 30_000
        while (seeders.any { it.find(info.infoHash())?.status()?.isSeeding != true }) {
            check(System.currentTimeMillis() < until) { "The senders never got ready" }
            Thread.sleep(100)
        }
        DownloadStore.add(DownloadItem(
            id = 1, kind = Kind.TORRENT, url = "file.torrent", fileName = "big.bin", dir = dl.path, threads = 1,
            createdAt = 1, status = Status.QUEUED, resumable = true, torrentFile = TorrentEngine.saveTorrentFile(1, torrent),
        ))
    }

    @After
    fun tearDown() {
        seeders.forEach { runCatching { it.stop() } }
        tracker?.stop(0)
        TorrentEngine.shutdown()
        work.deleteRecursively()
    }

    private fun torrent(announce: String): ByteArray {
        val hashes = data.indices.step(piece).map { MessageDigest.getInstance("SHA-1").digest(data.copyOfRange(it, minOf(it + piece, data.size))) }
        val out = ByteArrayOutputStream()
        out.write("d8:announce${announce.length}:${announce}4:infod6:lengthi${data.size}e4:name7:big.bin12:piece lengthi${piece}e6:pieces${hashes.size * 20}:".toByteArray())
        hashes.forEach(out::write)
        out.write("ee".toByteArray())
        return out.toByteArray()
    }

    private val item get() = DownloadStore.get(1)!!
    private fun sent(): Long = seeders.sumOf { it.find(info.infoHash()).status().allTimeUpload() }

    /** Lets Surge download until [bytes] are there, then stops as a pause does. */
    private suspend fun downloadUntil(scope: CoroutineScope, bytes: Long) {
        val job: Job = scope.launch(Dispatchers.IO) { TorrentEngine.run(1) }
        val began = System.currentTimeMillis()
        while (item.downloadedBytes < bytes) {
            check(System.currentTimeMillis() < began + 45_000) { "stuck: $item ${LiveStore.stats.value[1]?.torrent?.let { "${it.state} peers ${it.peers} connections ${it.connections}" }} asked the tracker $asked times" }
            delay(50)
        }
        job.cancelAndJoin()
        TorrentEngine.pause(1)
        DownloadStore.update(1) { it.copy(status = Status.PAUSED) }
    }

    /** Goes on to the end. Returns the lowest progress that was shown on the way. */
    private suspend fun finish(scope: CoroutineScope): Long {
        DownloadStore.update(1) { it.copy(status = Status.QUEUED) }
        var lowest = Long.MAX_VALUE
        val watch = scope.launch(Dispatchers.Default) { DownloadStore.items.collect { l -> l.firstOrNull { it.id == 1L }?.let { lowest = minOf(lowest, it.downloadedBytes) } } }
        withTimeout(90_000) { TorrentEngine.run(1) }
        watch.cancelAndJoin()
        assertEquals(Status.COMPLETED, item.status)
        assertArrayEquals("the finished file", data, File(dl, "big.bin").readBytes())
        return lowest
    }

    private fun extra(): Long = sent() - data.size
    private val safe get() = File(RuntimeEnvironment.getApplication().filesDir, "torrents/1.safe")
    private val progress get() = File(RuntimeEnvironment.getApplication().filesDir, "torrents/1.state")
    private fun say(what: String, before: Long, lowest: Long) =
        println("RESUME $what: had ${before shr 10} KB, progress fell to ${lowest shr 10} KB, fetched twice ${extra() shr 10} KB of ${data.size shr 10} KB")

    private fun restartPhone() = RuntimeEnvironment.getApplication().contentResolver.let {
        Settings.Global.putInt(it, Settings.Global.BOOT_COUNT, Settings.Global.getInt(it, Settings.Global.BOOT_COUNT, 0) + 1)
    }

    @Test(timeout = 180_000)
    fun goesOnAfterTheAppWasClosed() = runBlocking {
        downloadUntil(this, data.size / 2L)
        val before = item.downloadedBytes
        TorrentEngine.shutdown()
        val lowest = finish(this)
        say("closed", before, lowest)
        // What was still on its way when it stopped: four senders keep sending 8 MB a second until Surge has closed, which takes
        // longer on a busy computer. A piece that was partly here and is fetched again shows in the progress below.
        assertTrue("fetched twice: ${extra() shr 10} KB", extra() < 6 shl 20)
        assertTrue("progress fell from $before to $lowest", lowest >= before - (1 shl 20))
        assertFalse("nothing left behind", progress.exists())
    }

    /** What is on the storage when Android ends the app without a word: the last saved state, and all data written so far. */
    @Test(timeout = 180_000)
    fun goesOnAfterAndroidEndedTheApp() = runBlocking {
        val state = File(work, "state"); val file = File(work, "file")
        val job = launch(Dispatchers.IO) { TorrentEngine.run(1) }
        withTimeout(60_000) { while (item.downloadedBytes < data.size / 2) delay(50) }
        progress.copyTo(state) // first, as the data can only be ahead of it
        File(dl, "big.bin").copyTo(file)
        val before = item.downloadedBytes; val sentBefore = sent()
        job.cancelAndJoin()
        TorrentEngine.shutdown()
        val lost = sent() - sentBefore // what came after the "end" isn't there any more
        state.copyTo(progress, overwrite = true)
        file.copyTo(File(dl, "big.bin"), overwrite = true)
        DownloadStore.update(1) { it.copy(downloadedBytes = before) }
        val lowest = finish(this)
        println("RESUME ended by Android: had ${before shr 10} KB, went on at ${lowest shr 10} KB, fetched twice ${(extra() - lost) shr 10} KB")
        // Saved every second here, at 8 MB a second.
        assertTrue("fetched twice: ${(extra() - lost) shr 10} KB", extra() - lost < 20 shl 20)
        assertTrue("progress fell from $before to $lowest", lowest >= before - (20 shl 20))
    }

    /** After a restart of the phone it goes on from what had reached the storage for certain. */
    @Test(timeout = 180_000)
    fun goesOnAfterAPhoneRestart() = runBlocking {
        downloadUntil(this, data.size / 2L)
        val before = item.downloadedBytes
        TorrentEngine.shutdown()
        restartPhone()
        val lowest = finish(this)
        say("phone restarted", before, lowest)
        assertTrue("fetched twice: ${extra() shr 10} KB", extra() < 6 shl 20)
        assertTrue("progress fell from $before to $lowest", lowest >= before - (1 shl 20))
        assertFalse("nothing left behind", safe.exists())
    }

    /** Without a state to rely on, the files are checked. That isn't shown as a start from 0. */
    @Test(timeout = 180_000)
    fun checksTheFilesWithoutASavedState() = runBlocking {
        downloadUntil(this, data.size / 2L)
        val before = item.downloadedBytes
        TorrentEngine.shutdown()
        assertTrue(progress.delete()); assertTrue(safe.delete())
        val lowest = finish(this)
        say("no saved state", before, lowest)
        assertTrue("only pieces that were partly there", extra() < 4L * piece + (1 shl 20))
        assertTrue("progress fell from $before to $lowest", lowest >= before - 4L * piece - (1 shl 20))
    }

    @Test(timeout = 240_000)
    fun stoppedAgainAndAgain() = runBlocking {
        val random = Random(5)
        repeat(7) { round ->
            DownloadStore.update(1) { it.copy(status = Status.QUEUED) }
            val job = launch(Dispatchers.IO) { TorrentEngine.run(1) }
            // Every other time so soon that the files are still being looked at.
            delay(if (round % 2 == 1) random.nextLong(20, 400) else 1_500)
            job.cancelAndJoin()
            TorrentEngine.pause(1)
            DownloadStore.update(1) { it.copy(status = Status.PAUSED) }
            if (round % 3 != 0) TorrentEngine.shutdown()
            if (round == 4) { restartPhone() }
        }
        val before = item.downloadedBytes
        val lowest = finish(this)
        say("stopped 7 times", before, lowest)
        assertTrue("fetched twice: ${extra() shr 10} KB", extra() < 4L * piece + (2 shl 20))
    }

    @Test(timeout = 180_000)
    fun fetchesAgainWhatWasDeletedMeanwhile() = runBlocking {
        downloadUntil(this, data.size / 4L)
        TorrentEngine.shutdown()
        assertTrue(File(dl, "big.bin").delete())
        finish(this)
        assertTrue(extra() >= data.size / 4L - (4 shl 20))
    }

    /** "Download again" keeps the .torrent file and the data, and looks through all of it. */
    @Test(timeout = 180_000)
    fun startingOverKeepsWhatIsRight() = runBlocking {
        downloadUntil(this, data.size / 2L)
        TorrentEngine.remove(1, deleteFiles = false, again = true)
        assertTrue(File(item.torrentFile!!).isFile)
        assertFalse(progress.exists() || safe.exists())
        finish(this)
        assertTrue("fetched twice: ${extra() shr 10} KB", extra() < 4L * piece + (1 shl 20))
    }
}
