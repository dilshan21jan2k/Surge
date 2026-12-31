package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Status
import com.surge.dm.engine.TorrentEngine
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

/**
 * A torrent as big as people download them, through Surge's own engine. Not part of the normal run: it needs a seeder
 * and room for the whole torrent.
 *
 *     SURGE_BIG_TORRENT=<.torrent> SURGE_BIG_PEERS=127.0.0.1:7100,... SURGE_BIG_DIR=<folder> [SURGE_BIG_SECONDS=...]
 *
 * With SURGE_BIG_STOPS=3, Surge is closed three times on the way and has to go on where it was.
 */
@RunWith(LibtorrentTestRunner::class)
@Config(sdk = [35])
class BigTorrentTest {
    private val torrent = System.getenv("SURGE_BIG_TORRENT")

    private fun memoryMb() = File("/proc/self/status").readLines().first { it.startsWith("RssAnon") }.filter { it.isDigit() }.toLong() / 1024

    @Test fun downloadsAllOfIt() {
        assumeTrue("no big torrent to download", torrent != null)
        System.setProperty("libtorrent4j.jni.path", File("src/test/native/libtorrent4j.so").absolutePath)
        val dir = File(System.getenv("SURGE_BIG_DIR")!!).apply { mkdirs() }
        val seconds = System.getenv("SURGE_BIG_SECONDS")?.toLong()
        val log = File(dir.parentFile, "big.log").apply { writeText("") }
        ShadowStatFs.registerStats(dir, 1 shl 28, 1 shl 28, 1 shl 28)
        val hash = org.libtorrent4j.TorrentInfo(File(torrent!!)).infoHashes().let { if (it.hasV1()) it.v1 else it.best }.toHex()
        val magnet = "magnet:?xt=urn:btih:$hash" + System.getenv("SURGE_BIG_PEERS")!!.split(',').joinToString("") { "&x.pe=$it" }
        DownloadStore.add(DownloadItem(id = 1, kind = Kind.TORRENT, url = magnet, fileName = "Magnet link", dir = dir.path, threads = 1,
            createdAt = System.currentTimeMillis(), status = Status.QUEUED, resumable = true))
        var peak = 0L
        runBlocking {
            val started = System.currentTimeMillis()
            var run = launch(Dispatchers.IO) { TorrentEngine.run(1) }
            val stops = System.getenv("SURGE_BIG_STOPS")?.toInt() ?: 0
            var stopped = 0
            while (run.isActive && (seconds == null || System.currentTimeMillis() - started < seconds * 1000)) {
                delay(2000)
                val item = DownloadStore.get(1)!!
                val live = LiveStore.stats.value[1]?.torrent
                peak = maxOf(peak, memoryMb())
                if (stopped < stops && item.totalBytes > 0 && item.downloadedBytes > item.totalBytes * (stopped + 1) / (stops + 1)) {
                    stopped++
                    run.cancelAndJoin()
                    TorrentEngine.pause(1)
                    val had = DownloadStore.get(1)!!.downloadedBytes
                    DownloadStore.update(1) { it.copy(status = Status.PAUSED) }
                    val closing = System.currentTimeMillis()
                    TorrentEngine.shutdown()
                    val closed = System.currentTimeMillis()
                    LiveStore.clear(1)
                    DownloadStore.update(1) { it.copy(status = Status.QUEUED) }
                    run = launch(Dispatchers.IO) { TorrentEngine.run(1) }
                    while (LiveStore.stats.value[1]?.torrent?.numPieces ?: 0 == 0 && run.isActive) delay(5)
                    val now = DownloadStore.get(1)!!.downloadedBytes
                    log.appendText("closed at ${had shr 20} MB in ${closed - closing} ms, went on at ${now shr 20} MB after ${System.currentTimeMillis() - closed} ms\n")
                    assertTrue("had $had, went on at $now", now >= had - (64 shl 20))
                }
                log.appendText("${(System.currentTimeMillis() - started) / 1000}s ${item.status} ${item.downloadedBytes shr 20} of ${item.totalBytes shr 20} MB, " +
                    "${item.speed shr 20} MB/s, ${live?.peers} peers, ${live?.pieces?.count { it }} of ${live?.numPieces} pieces, memory ${memoryMb()} MB\n")
            }
            run.cancelAndJoin()
            assertEquals(stops, stopped)
        }
        log.appendText("most memory: $peak MB\n")
        val item = DownloadStore.get(1)!!
        if (seconds == null) {
            assertEquals(Status.COMPLETED, item.status)
            if (System.getenv("SURGE_BIG_COMPARE") != null) { // whoever started this compares all files with the originals
                log.appendText("finished\n"); TorrentEngine.shutdown(); return
            }
            // The movie is zeros with a mark in each piece: look for all of them.
            val movie = File(dir, item.fileName).walk().filter { it.isFile }.maxBy { it.length() }
            val piece = org.libtorrent4j.TorrentInfo(File(torrent)).pieceLength()
            RandomAccessFile(movie, "r").use { f ->
                val mark = ByteArray(8)
                var at = 0L
                while (at + 5000 < movie.length()) {
                    f.seek(at + 4096); f.readFully(mark)
                    assertEquals(at, java.nio.ByteBuffer.wrap(mark).order(java.nio.ByteOrder.LITTLE_ENDIAN).long)
                    at += piece
                }
            }
            log.appendText("all marks are there\n")
        }
        TorrentEngine.shutdown()
    }
}
