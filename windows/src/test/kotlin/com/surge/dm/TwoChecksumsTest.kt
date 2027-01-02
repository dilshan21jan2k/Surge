package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Status
import com.surge.dm.engine.TorrentEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Torrents with two sets of checksums, v1 and v2. libtorrent used to give them up with "v1 and v2 hashes do not describe
 * the same data", and forgot everything that was there, as soon as a piece arrived damaged twice.
 */
abstract class TwoChecksums(private val port: Int) {
    protected val work: File by lazy { Files.createTempDirectory("surge-two").toFile() }
    protected val dl: File by lazy { File(work, "dl").apply { mkdirs() } }
    /** Different for each class: classes that run at the same time would otherwise find each other, as they share the same torrent. */
    protected val data = Random(port).nextBytes(32 shl 20)
    protected val piece = 1 shl 20
    protected lateinit var swarm: TorrentSwarm

    @Before
    fun setUp() {
        TorrentEngine.saveEveryMs = 1_000
        assumeTrue("the torrent library is not there", TorrentEngine.library.isFile)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        swarm = TorrentSwarm(work, port, data, piece)
    }

    @After
    fun tearDown() {
        swarm.close()
        TorrentEngine.shutdown()
        work.deleteRecursively()
    }

    protected val item get() = DownloadStore.get(1)!!
    protected val progress get() = File(App.ctx.filesDir, "torrents/1.state")

    protected fun add(torrent: ByteArray, magnet: String? = null) = DownloadStore.add(DownloadItem(
        id = 1, kind = Kind.TORRENT, url = magnet ?: "file.torrent", fileName = "big.bin", dir = dl.path, threads = 1, createdAt = 1,
        status = Status.QUEUED, resumable = true, torrentFile = if (magnet == null) TorrentEngine.saveTorrentFile(1, torrent) else null,
    ))

    protected suspend fun finish(what: String, expected: ByteArray = data) {
        var lowest = Long.MAX_VALUE; var highest = 0L
        DownloadStore.update(1) { it.copy(status = Status.QUEUED) }
        kotlinx.coroutines.coroutineScope {
            val watch = launch(Dispatchers.Default) { DownloadStore.items.collect { l -> l.firstOrNull { it.id == 1L }?.let { lowest = minOf(lowest, it.downloadedBytes); highest = maxOf(highest, it.downloadedBytes) } } }
            try {
                withTimeout(50_000) { TorrentEngine.run(1) }
            } finally {
                watch.cancelAndJoin()
                println("TWO $what: ${item.status}, highest ${highest shr 10} KB, now ${item.downloadedBytes shr 10} KB, sent ${swarm.sent() shr 10} KB of ${expected.size shr 10} KB")
            }
        }
        assertEquals(Status.COMPLETED, item.status)
        assertArrayEquals(expected, File(dl, "big.bin").readBytes())
    }

    protected suspend fun downloadUntil(scope: CoroutineScope, bytes: Long) {
        val job = scope.launch(Dispatchers.IO) { TorrentEngine.run(1) }
        val began = System.currentTimeMillis()
        while (item.downloadedBytes < bytes) {
            check(System.currentTimeMillis() < began + 40_000) { "stuck: $item ${LiveStore.stats.value[1]?.torrent?.let { "${it.state} peers ${it.peers}" }} asked ${swarm.asked}" }
            delay(50)
        }
        job.cancelAndJoin()
        TorrentEngine.pause(1)
        DownloadStore.update(1) { it.copy(status = Status.PAUSED) }
    }
}

@RunWith(FreshSurge::class)
class DamagedPiecesTest : TwoChecksums(47951) {
    /** [data] with one byte changed in every piece, in this block. */
    private fun damaged(block: Int) = data.copyOf().also { d -> for (p in 0 until d.size / piece) { val at = p * piece + block * 16384 + 5; d[at] = (d[at] + 1).toByte() } }

    /** Twelve of fourteen people send damaged data, so the same piece fails again and again until somebody else sends it. */
    private fun damagedAgainAndAgain(magnet: ((TorrentInfo) -> String)?) = runBlocking {
        val t = swarm.hybrid()
        assertTrue(TorrentInfo.bdecode(t).let { it.infoHashes().hasV1() && it.infoHashes().hasV2() })
        swarm.share(t, List(12) { { damaged(3 + it * 4) } } + List(2) { { data } }, unchecked = 12) { if (it < 12) 4 shl 20 else 2 shl 20 }
        add(t, magnet?.invoke(TorrentInfo.bdecode(t)))
        finish("damaged again and again")
    }
    @Test(timeout = 90_000) fun damagedPiecesDontEndIt() = damagedAgainAndAgain(null)
    @Test(timeout = 90_000) fun damagedPiecesDontEndAMagnet() = damagedAgainAndAgain { "magnet:?xt=urn:btih:${it.infoHashes().v1.toHex()}&tr=${swarm.announce}" }

    /** What 1.0.24 left behind after the error: half of the file, and a list and a state that say nothing is here. */
    @Test(timeout = 90_000)
    fun findsWhatAnOlderVersionForgot() = runBlocking {
        val t = swarm.hybrid()
        swarm.share(t, List(4) { { data } })
        add(t)
        File(dl, "big.bin").writeBytes(data.copyOf(data.size / 2).copyOf(data.size))
        File(progress.path.replace(".state", ".progress")).writeBytes(ByteArray(300))
        finish("forgotten by 1.0.24")
        assertTrue("sent ${swarm.sent() shr 10} KB", swarm.sent() < data.size / 2 + (3 shl 20))
        Unit
    }

    /** If libtorrent knows of less than was downloaded, for whatever reason, the files are looked at before anything is fetched again. */
    @Test(timeout = 90_000)
    fun looksBeforeItFetchesAgain() = runBlocking {
        val t = swarm.hybrid()
        swarm.share(t, List(4) { { data } })
        add(t)
        downloadUntil(this, 3L * piece)
        TorrentEngine.shutdown()
        val early = progress.readBytes()
        DownloadStore.update(1) { it.copy(status = Status.QUEUED) }
        downloadUntil(this, data.size * 2L / 3)
        TorrentEngine.shutdown()
        val had = item.downloadedBytes; val sent = swarm.sent()
        progress.writeBytes(early)
        assertTrue(File(progress.path.replace(".state", ".safe")).delete())
        finish("state that knows less")
        assertTrue("had ${had shr 10} KB, fetched ${(swarm.sent() - sent) shr 10} KB", swarm.sent() - sent < data.size - had + (8 shl 20))
        Unit
    }
}

/** Closing Surge halfway through such torrents, however they were added. */
@RunWith(FreshSurge::class)
class TwoChecksumsTest : TwoChecksums(47931) {
    private fun stoppedAndStarted(what: String, t: ByteArray = swarm.hybrid(), magnet: ((TorrentInfo) -> String)?) = runBlocking {
        swarm.share(t, List(4) { { data } })
        add(t, magnet?.invoke(TorrentInfo.bdecode(t)))
        downloadUntil(this, data.size / 2L)
        val before = item.downloadedBytes
        TorrentEngine.shutdown()
        println("TWO $what: closed at ${before shr 10} KB, state saved: ${progress.isFile}, .torrent file kept: ${item.torrentFile != null}")
        finish(what)
        assertTrue("sent ${swarm.sent() shr 10} KB", swarm.sent() < data.size + (3 shl 20))
        Unit
    }

    @Test(timeout = 90_000) fun closedHalfwayFromAFile() = stoppedAndStarted("closed, .torrent file", magnet = null)
    @Test(timeout = 90_000) fun closedHalfwayFromAMagnet() = stoppedAndStarted("closed, magnet v1") { "magnet:?xt=urn:btih:${it.infoHashes().v1.toHex()}&tr=${swarm.announce}" }
    @Test(timeout = 90_000) fun closedHalfwayFromAMagnetWithBoth() = stoppedAndStarted("closed, magnet v1+v2") {
        "magnet:?xt=urn:btih:${it.infoHashes().v1.toHex()}&xt=urn:btmh:1220${org.libtorrent4j.Sha256Hash(it.infoHashes().swig().v2).toHex()}&tr=${swarm.announce}"
    }

    private fun v2(t: TorrentInfo) = "urn:btmh:1220" + org.libtorrent4j.Sha256Hash(t.infoHashes().swig().v2).toHex()
    /** The link only names the v2 side of a torrent that has both. */
    @Test(timeout = 90_000) fun closedHalfwayFromAMagnetWithV2() = stoppedAndStarted("closed, magnet v2") { "magnet:?xt=${v2(it)}&tr=${swarm.announce}" }
    @Test(timeout = 90_000) fun onlyV2FromAFile() = stoppedAndStarted("only v2, .torrent file", swarm.v2Only(), null)
    @Test(timeout = 90_000) fun onlyV2FromAMagnet() = stoppedAndStarted("only v2, magnet", swarm.v2Only()) { "magnet:?xt=${v2(it)}&tr=${swarm.announce}" }

    /** The two sets of checksums really are of different files. Everybody shares the one that v1 describes. */
    @Test(timeout = 90_000)
    fun checksumsThatDontAgree() = runBlocking {
        val shared = Random(22).nextBytes(data.size)
        val t = swarm.hybrid()
        val old = swarm.v1Hashes()
        val at = String(t, Charsets.ISO_8859_1).indexOf(String(old, Charsets.ISO_8859_1))
        assertTrue(at > 0)
        swarm.v1Hashes(shared).copyInto(t, at)
        swarm.share(t, List(4) { { shared } })
        add(t)
        finish("checksums of different files", shared)
    }
}

/** People who refuse Surge right after a restart, because they still hold the old connection, are asked again later. */
@RunWith(FreshSurge::class)
class KeepsPeopleTest : TwoChecksums(47971) {
    /** How many of the people in the link are in the saved state. (Others can be there too: people tell each other about Surge itself.) */
    private fun saved(): Int {
        val state = org.libtorrent4j.Vectors.bytes2byte_vector(progress.readBytes().drop(12).toByteArray())
        val peers = org.libtorrent4j.swig.libtorrent.read_resume_data_ex(state, org.libtorrent4j.swig.error_code()).peers
        val all = List(peers.size) { org.libtorrent4j.TcpEndpoint(peers[it]).let { p -> "${p.address()}:${p.port()}" } }
        println("TWO saved people: $all")
        return (2..5).count { "127.0.0.$it:${47969 + it}" in all }
    }

    @Test(timeout = 90_000)
    fun nobodyIsForgotten() = runBlocking {
        // On a busy computer all four may still hold the old connection and refuse at once. Nobody would be asked again for a minute then.
        TorrentEngine.retrySeconds = 5
        val t = swarm.hybrid()
        swarm.share(t, List(4) { { data } }, onePerAddress = true) { 256 shl 10 }
        // Only the link names the people: no tracker, no DHT.
        add(t, "magnet:?xt=urn:btih:${TorrentInfo.bdecode(t).infoHashes().v1.toHex()}" + (2..5).joinToString("") { "&x.pe=127.0.0.$it:${47969 + it}" })
        val kept = List(6) { round ->
            downloadUntil(this, item.downloadedBytes + (1 shl 20))
            delay(500)
            TorrentEngine.shutdown()
            saved().also { println("TWO closing ${round + 1}: ${item.downloadedBytes shr 10} KB, $it people in the saved state") }
        }
        assertEquals(List(6) { 4 }, kept)
    }

    @After fun asBefore() { TorrentEngine.retrySeconds = 60 }

    /** Whoever sent eight good pieces used to be taken for the worst of all, and was forgotten first. */
    @Test(timeout = 90_000)
    fun theBestAreKept() = runBlocking {
        val t = swarm.hybrid()
        swarm.share(t, List(2) { { data } }, onePerAddress = true)
        add(t, "magnet:?xt=urn:btih:${TorrentInfo.bdecode(t).infoHashes().v1.toHex()}" + (2..3).joinToString("") { "&x.pe=127.0.0.$it:${47969 + it}" })
        downloadUntil(this, data.size * 7L / 8)
        TorrentEngine.shutdown()
        println("TWO after ${item.downloadedBytes shr 20} good pieces from 2 people: ${saved()} in the saved state")
        assertEquals(2, saved())
        finish("goes on with both")
    }

    /** Nobody can be reached for a while (no internet, but Android didn't notice): it goes on once they are back. */
    @Test(timeout = 90_000)
    fun goesOnAfterALongOutage() = runBlocking {
        TorrentEngine.retrySeconds = 1
        try {
            val t = swarm.hybrid()
            swarm.share(t, List(2) { { data } }) { 1 shl 20 }
            add(t, "magnet:?xt=urn:btih:${TorrentInfo.bdecode(t).infoHashes().v1.toHex()}" + (2..3).joinToString("") { "&x.pe=127.0.0.$it:${47969 + it}" })
            val job = launch(Dispatchers.IO) { TorrentEngine.run(1) }
            while (item.downloadedBytes < data.size / 3) delay(50)
            swarm.leave()
            delay(25_000) // time for about six attempts each
            val before = item.downloadedBytes
            swarm.share(t, List(2) { { data } })
            val back = System.currentTimeMillis()
            withTimeout(40_000) { job.join() }
            println("TWO after an outage at ${before shr 10} KB: ${item.status}, ${(System.currentTimeMillis() - back) / 1000} s after they were back")
            assertEquals(Status.COMPLETED, item.status)
            assertArrayEquals(data, File(dl, "big.bin").readBytes())
        } finally {
            TorrentEngine.retrySeconds = 60
        }
    }
}
