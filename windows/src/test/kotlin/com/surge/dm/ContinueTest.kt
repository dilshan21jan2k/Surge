package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * A download that is interrupted goes on where it was. If that isn't possible it stops, keeps what is there and says
 * why: it never starts over by itself, because that costs all the data again.
 */
@RunWith(FreshSurge::class)
class ContinueTest {
    private lateinit var server: HttpServer
    private val dir: File by lazy { Files.createTempDirectory("surge-continue").toFile() }
    private var data = Random(3).nextBytes(12 shl 20)
    private val sent = AtomicLong()

    /** Requests that are cut off after so many bytes: the first ones, in order. */
    private var cuts = ArrayDeque<Int>()
    /** Whether the server gives a part when asked for one. */
    @Volatile private var ranges: (String) -> Boolean = { true }
    @Volatile private var slow = 0L

    @Before
    fun setUp() {
        NetworkMonitor.setForTests(online = true)
        Prefs.retries.set(2); Prefs.autoRetry.set(false); Prefs.smartSplit.set(true); Prefs.speedLimitKb.set(0); Prefs.maxConcurrent.set(3)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/", ::serve)
        server.start()
    }

    @After
    fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil { DownloadEngine.running == 0 }
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun serve(ex: HttpExchange) {
        val body = data
        val asked = ex.requestHeaders.getFirst("Range")
        val range = asked?.takeIf(ranges)
        val (from, to) = range?.removePrefix("bytes=")?.split('-')?.let { (a, b) -> a.toInt() to minOf(b.toIntOrNull() ?: Int.MAX_VALUE, body.size - 1) } ?: (0 to body.size - 1)
        val probe = asked == "bytes=0-0" || ex.requestMethod == "HEAD"
        val cut = if (probe) Int.MAX_VALUE else synchronized(cuts) { cuts.removeFirstOrNull() } ?: Int.MAX_VALUE
        try {
            if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/${body.size}")
            ex.sendResponseHeaders(if (range != null) 206 else 200, if (ex.requestMethod == "HEAD") -1 else to - from + 1L)
            var pos = from
            while (ex.requestMethod != "HEAD" && pos <= to && pos - from < cut) {
                val n = minOf(32 * 1024, to - pos + 1)
                ex.responseBody.write(body, pos, n)
                pos += n
                if (!probe) sent.addAndGet(n.toLong())
                if (slow > 0) Thread.sleep(slow)
            }
        } catch (_: Exception) {
        } finally {
            ex.close()
        }
    }

    private fun waitUntil(ms: Long = 30_000, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
        return check()
    }

    private fun add(name: String = "film.bin", threads: Int = 4) =
        DownloadEngine.addHttp(RequestSpec("http://127.0.0.1:${server.address.port}/$name"), name, dir.path, threads)

    private fun finish(id: Long, status: Status = Status.COMPLETED): DownloadItem {
        waitUntil { DownloadStore.get(id)!!.status in setOf(Status.COMPLETED, Status.FAILED) }
        val item = DownloadStore.get(id)!!
        assertEquals(item.error, status, item.status)
        waitUntil { DownloadEngine.running == 0 }
        return item
    }

    /** Most of a buffer can be on its way when a connection ends, once for every connection. */
    private fun assertNothingTwice(extra: Long = 3 shl 20) = assertTrue("sent ${sent.get() shr 10} KB for ${data.size shr 10} KB", sent.get() <= data.size + extra)

    /** The answer to the first question sounds like "no parts", but the server can do it when asked for the rest. */
    @Test(timeout = 60_000)
    fun triesToGoOnEvenIfNotPromised() {
        ranges = { it != "bytes=0-0" }
        cuts += 8 shl 20
        val item = finish(add())
        assertArrayEquals(data, item.file.readBytes())
        assertTrue(item.resumable)
        assertNothingTwice()
    }

    /** A server that only ever sends the whole file: stop, and leave the decision to the user. */
    @Test(timeout = 90_000)
    fun neverStartsOverByItself() {
        ranges = { false }
        cuts += 8 shl 20
        val id = add()
        val item = finish(id, Status.FAILED)
        assertTrue(item.error, item.error!!.contains("can't continue"))
        assertTrue("${item.downloadedBytes}", item.downloadedBytes in (7L shl 20)..(8L shl 20))
        assertEquals(data.size.toLong(), item.tempFile.length())
        assertNothingTwice() // fetching it again would be 8 MB more
        // Trying again doesn't cost it either.
        DownloadEngine.resume(id)
        waitUntil(5_000) { DownloadStore.get(id)!!.status != Status.FAILED }
        assertEquals(item.downloadedBytes, finish(id, Status.FAILED).downloadedBytes)
        DownloadEngine.restart(id)
        waitUntil(5_000) { DownloadStore.get(id)!!.status != Status.FAILED }
        assertArrayEquals(data, finish(id).file.readBytes())
    }

    /** So little that nobody minds. */
    @Test(timeout = 60_000)
    fun aSmallFileIsSimplyFetchedAgain() {
        data = data.copyOf(2 shl 20)
        ranges = { false }
        cuts += 1 shl 20
        assertArrayEquals(data, finish(add()).file.readBytes())
    }

    /** For a moment the server sends the whole file instead of the rest. That used to end the download for good. */
    @Test(timeout = 60_000)
    fun aServerThatForgetsHowForAMoment() {
        val whole = AtomicInteger(2)
        cuts.addAll(listOf(1 shl 20, 1 shl 20, 1 shl 20, 1 shl 20))
        ranges = { r -> !(r != "bytes=0-0" && cuts.isEmpty() && whole.getAndDecrement() > 0) }
        assertArrayEquals(data, finish(add()).file.readBytes())
    }

    @Test(timeout = 60_000)
    fun anotherFileUnderTheSameLink() {
        slow = 25
        val id = add()
        waitUntil { DownloadStore.get(id)!!.downloadedBytes > 5 shl 20 }
        DownloadEngine.pause(id)
        waitUntil { DownloadEngine.running == 0 }
        slow = 0
        val before = data
        data = Random(4).nextBytes(13 shl 20)
        DownloadEngine.resume(id)
        val item = finish(id, Status.FAILED)
        assertTrue(item.error, item.error!!.contains("has changed"))
        data = before
        DownloadEngine.resume(id)
        waitUntil(5_000) { DownloadStore.get(id)!!.status != Status.FAILED }
        assertArrayEquals(data, finish(id).file.readBytes())
    }

    /** Two downloads that are to be saved under the same name: the second used to delete what the first had. */
    @Test(timeout = 60_000)
    fun theSameNameTwice() {
        slow = 25
        val a = add()
        waitUntil { DownloadStore.get(a)!!.downloadedBytes > 5 shl 20 }
        DownloadEngine.pause(a)
        waitUntil { DownloadEngine.running == 0 }
        slow = 0
        val had = DownloadStore.get(a)!!.downloadedBytes
        val b = finish(add())
        assertEquals("film (1).bin", b.fileName)
        val c = add(); DownloadEngine.pause(c); DownloadEngine.delete(c, deleteFile = true)
        sent.set(0)
        DownloadEngine.resume(a)
        val item = finish(a)
        assertEquals("film.bin", item.fileName)
        assertArrayEquals(data, item.file.readBytes())
        assertTrue(sent.get() <= data.size - had + (3 shl 20))
    }

    @Test(timeout = 60_000)
    fun theUnfinishedFileIsGone() {
        slow = 25
        val id = add()
        waitUntil { DownloadStore.get(id)!!.downloadedBytes > 5 shl 20 }
        DownloadEngine.pause(id)
        waitUntil { DownloadEngine.running == 0 }
        waitUntil { DownloadStore.get(id)!!.tempFile.delete() }
        Thread.sleep(300) // the server notices the closed connections
        sent.set(0)
        DownloadEngine.resume(id)
        assertTrue(finish(id, Status.FAILED).error!!.contains("is gone from"))
        assertEquals(0, sent.get())
    }

    /** Windows refuses to delete a file that is still being written. */
    @Test(timeout = 60_000)
    fun deletedWhileItRuns() {
        slow = 25
        val id = add()
        waitUntil { DownloadStore.get(id)!!.downloadedBytes > 5 shl 20 }
        DownloadEngine.delete(id, deleteFile = true)
        assertTrue("${files()} stayed", waitUntil { files().isEmpty() })
    }

    @Test(timeout = 60_000)
    fun againWhileItRuns() {
        slow = 25
        val id = add()
        waitUntil { DownloadStore.get(id)!!.downloadedBytes > 5 shl 20 }
        slow = 0
        DownloadEngine.restart(id)
        val item = finish(id)
        assertArrayEquals(data, item.file.readBytes())
        assertEquals(listOf("film.bin"), files())
    }

    /** What is in the folder. (Wine shows the mark for files from the internet as a file of its own.) */
    private fun files() = dir.list()!!.filter { ":" !in it }

    /** Surge was ended between giving the finished file its name and writing that down. */
    @Test(timeout = 60_000)
    fun endedAtTheVeryLastMoment() {
        File(dir, "done.bin").writeBytes(data)
        DownloadStore.add(DownloadItem(
            id = 77, url = "http://127.0.0.1:${server.address.port}/done.bin", fileName = "done.bin", dir = dir.path, threads = 4, createdAt = 1, status = Status.PAUSED,
            totalBytes = data.size.toLong(), downloadedBytes = data.size.toLong(), segments = listOf(Segment(0, data.size - 1L, data.size.toLong())), resumable = true,
        ))
        DownloadEngine.resume(77)
        assertEquals("done.bin", finish(77).fileName)
        assertEquals(0, sent.get())
        assertEquals(listOf("done.bin"), files())
    }

    /** A video list that names one big file, from a server that hides that it can send parts. */
    @Test(timeout = 60_000)
    fun aVideoInOneBigPiece() {
        val base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/v.m3u8") { ex ->
            val list = "#EXTM3U\n#EXT-X-TARGETDURATION:60\n#EXTINF:60,\nbig.ts\n#EXT-X-ENDLIST\n".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/x-mpegurl")
            ex.sendResponseHeaders(200, list.size.toLong()); ex.responseBody.use { it.write(list) }
        }
        cuts.addAll(listOf(5 shl 20, 3 shl 20))
        val id = DownloadEngine.addStream(RequestSpec("$base/v.m3u8"), StreamPick(false, "$base/v.m3u8", null), "clip.mp4", dir.path, 4)
        waitUntil { DownloadStore.get(id)!!.status in setOf(Status.COMPLETED, Status.FAILED) }
        // Random bytes are no video, so putting it together may fail; what counts is what was fetched for it.
        assertTrue("sent ${sent.get()}", sent.get() in data.size.toLong()..data.size + (2L shl 20))
    }
}
