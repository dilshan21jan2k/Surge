package com.surge.dm

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Http
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The download queue against a real HTTP server on this machine: "Downloads at the same time" is never
 * exceeded, "Too many requests" (HTTP 429) makes Surge use fewer connections instead of failing, and
 * errors are tried again later by themselves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueAndRetryTest {
    private lateinit var server: HttpServer
    private val dir: File by lazy { Files.createTempDirectory("surge-queue").toFile() }
    private val data = Random(7).nextBytes(3 * 1024 * 1024 + 123)
    private val busy = AtomicInteger()
    private val refusals = AtomicInteger()
    private val firstRefusals = AtomicInteger(2)

    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun setUp() {
        NetworkMonitor.setForTests(online = true)
        ShadowStatFs.registerStats(dir, 1 shl 20, 1 shl 20, 1 shl 20) // 4 GB free
        Prefs.retries.set(5)
        Prefs.autoRetry.set(true)
        Prefs.smartSplit.set(true)
        Prefs.speedLimitKb.set(0)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        // Plenty of bandwidth, but slow enough that downloads are still running when we look.
        server.createContext("/slow/") { serve(it, delayEvery = 32 * 1024, delayMs = 150) }
        // Like the server in the bug report: more than two connections at once get "429 Too Many Requests".
        server.createContext("/limited") { ex ->
            if (busy.incrementAndGet() > 2) {
                busy.decrementAndGet()
                refusals.incrementAndGet()
                ex.responseHeaders.add("Retry-After", "1")
                ex.sendResponseHeaders(429, -1)
                ex.close()
                return@createContext
            }
            try { serve(ex, delayEvery = 32 * 1024, delayMs = 20) } finally { busy.decrementAndGet() }
        }
        // Answers the size check, then says 429 to the first two requests for the file itself.
        server.createContext("/busy") { ex ->
            val probe = ex.requestMethod == "HEAD" || ex.requestHeaders.getFirst("Range") == "bytes=0-0"
            if (!probe && firstRefusals.getAndDecrement() > 0) {
                refusals.incrementAndGet()
                ex.responseHeaders.add("Retry-After", "1")
                ex.sendResponseHeaders(429, -1)
                ex.close()
            } else serve(ex)
        }
        server.createContext("/broken") { ex -> ex.sendResponseHeaders(500, -1); ex.close() }
        server.createContext("/missing") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        server.start()
    }

    @After
    fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil(10_000) { DownloadEngine.running == 0 }
        Prefs.maxConcurrent.set(3)
        server.stop(0)
        dir.deleteRecursively()
    }

    /** Serves [data] with byte ranges, like a normal file server. */
    private fun serve(ex: HttpExchange, delayEvery: Int = 0, delayMs: Long = 0) {
        val range = ex.requestHeaders.getFirst("Range")
        var start = 0
        var end = data.size - 1
        if (range != null) {
            val (a, b) = range.removePrefix("bytes=").split('-')
            start = a.toInt()
            if (b.isNotBlank()) end = minOf(b.toInt(), data.size - 1)
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${data.size}")
        }
        ex.responseHeaders.add("Accept-Ranges", "bytes")
        ex.responseHeaders.add("Content-Type", "application/octet-stream")
        val len = end - start + 1
        if (ex.requestMethod == "HEAD") {
            ex.responseHeaders.add("Content-Length", len.toString())
            ex.sendResponseHeaders(200, -1)
            ex.close()
            return
        }
        try {
            ex.sendResponseHeaders(if (range != null) 206 else 200, len.toLong())
            ex.responseBody.use { out ->
                var pos = start
                while (pos <= end) {
                    val n = minOf(if (delayEvery > 0) delayEvery else 64 * 1024, end - pos + 1)
                    out.write(data, pos, n)
                    out.flush()
                    pos += n
                    if (delayMs > 0) Thread.sleep(delayMs)
                }
            }
        } catch (_: Exception) {
            // The client went away (pause, or a connection stepping back).
        } finally {
            ex.close()
        }
    }

    private fun waitUntil(ms: Long, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (check()) return true
            Thread.sleep(50)
        }
        return check()
    }

    private fun item(id: Long): DownloadItem = DownloadStore.get(id)!!
    private fun running(): List<DownloadItem> = DownloadStore.items.value.filter {
        it.status == Status.CONNECTING || it.status == Status.DOWNLOADING || it.status == Status.SAVING
    }

    private fun add(path: String, name: String, threads: Int = 2, startNow: Boolean = true) =
        DownloadEngine.addHttp(RequestSpec("$base$path"), name, dir.path, threads, startNow = startNow)

    @Test(timeout = 60_000)
    fun startNowNeverGoesOverTheLimit() {
        Prefs.maxConcurrent.set(2)
        val ids = (1..5).map { add("/slow/$it.bin", "file$it.bin") }
        var most = 0
        repeat(30) {
            most = maxOf(most, DownloadEngine.running, running().size)
            Thread.sleep(50)
        }
        assertEquals("downloads running at once", 2, most)
        assertEquals(3, ids.count { item(it).status == Status.QUEUED })

        // "Resume" / "Retry" on a waiting one doesn't push past the limit either.
        val waiting = ids.last { item(it).status == Status.QUEUED }
        DownloadEngine.pause(waiting)
        DownloadEngine.resume(waiting)
        repeat(20) {
            most = maxOf(most, DownloadEngine.running, running().size)
            Thread.sleep(50)
        }
        assertEquals(2, most)

        // Lowering the limit sends the newest extra download back to the queue.
        Prefs.maxConcurrent.set(1)
        DownloadEngine.onLimitChanged()
        assertTrue("one left running", waitUntil(5_000) { DownloadEngine.running == 1 && running().size == 1 })
        assertEquals(4, ids.count { item(it).status == Status.QUEUED })

        // Raising it starts more again.
        Prefs.maxConcurrent.set(3)
        DownloadEngine.onLimitChanged()
        assertTrue(waitUntil(5_000) { DownloadEngine.running == 3 })
    }

    @Test(timeout = 60_000)
    fun startNowGoesToTheFrontOfTheQueue() {
        Prefs.maxConcurrent.set(1)
        val first = add("/slow/a.bin", "a.bin")
        assertTrue(waitUntil(5_000) { item(first).status == Status.DOWNLOADING })
        val queued = add("/slow/b.bin", "b.bin", startNow = false)
        val urgent = add("/slow/c.bin", "c.bin", startNow = true)
        Thread.sleep(300)
        assertEquals(Status.QUEUED, item(urgent).status)
        assertEquals(Status.QUEUED, item(queued).status)

        DownloadEngine.pause(first)
        assertTrue("the \"start now\" one goes next", waitUntil(5_000) { item(urgent).status.let { it == Status.CONNECTING || it == Status.DOWNLOADING } })
        assertEquals(Status.QUEUED, item(queued).status)
    }

    @Test(timeout = 90_000)
    fun tooManyRequestsMeansFewerConnectionsNotAFailure() {
        val id = add("/limited", "limited.bin", threads = 6)
        assertTrue("finished", waitUntil(60_000) { item(id).status == Status.COMPLETED || item(id).status == Status.FAILED })
        val done = item(id)
        assertEquals(done.error, Status.COMPLETED, done.status)
        assertArrayEquals(data, File(dir, done.fileName).readBytes())
        assertTrue("the server turned connections away", refusals.get() > 0)
        assertTrue("remembers to use fewer connections, got ${done.threads}", done.threads in 1..2)
    }

    @Test(timeout = 60_000)
    fun lastConnectionWaitsWhenTheServerIsBusy() {
        // The first two requests (the probe and its retry) get 429 with "Retry-After: 1".
        val id = add("/busy", "busy.bin", threads = 1)
        assertTrue(waitUntil(30_000) { item(id).status == Status.COMPLETED || item(id).status == Status.FAILED })
        assertEquals(item(id).error, Status.COMPLETED, item(id).status)
        assertArrayEquals(data, File(dir, item(id).fileName).readBytes())
        assertEquals("both refusals were waited out", 2, refusals.get())
    }

    @Test(timeout = 60_000)
    fun serverErrorsAreTriedAgainLater() {
        Prefs.retries.set(0)
        val id = add("/broken", "broken.bin", threads = 1)
        assertTrue(waitUntil(10_000) { item(id).retrying })
        val waiting = item(id)
        assertEquals(Status.QUEUED, waiting.status)
        assertEquals(1, waiting.autoRetries)
        assertNotNull(waiting.error)
        val wait = waiting.retryAt - System.currentTimeMillis()
        assertTrue("next try in about 15 s, was $wait ms", wait in 10_000..16_000)
        // It doesn't hold a slot while it waits.
        assertTrue(waitUntil(2_000) { DownloadEngine.running == 0 })

        // "Retry now" tries at once (and fails again: the second try waits longer).
        DownloadEngine.resume(id)
        assertTrue(waitUntil(10_000) { item(id).retrying && item(id).autoRetries == 1 && item(id).retryAt > 0 })
    }

    @Test(timeout = 30_000)
    fun missingFileFailsAtOnce() {
        val id = add("/missing", "missing.bin", threads = 1)
        assertTrue(waitUntil(10_000) { item(id).status == Status.FAILED })
        assertTrue(item(id).error!!.contains("404"))
    }

    @Test
    fun movingInTheQueue() {
        val now = System.currentTimeMillis()
        fun paused(id: Long, name: String) = DownloadStore.add(
            DownloadItem(id, url = "$base/x/$name", fileName = name, dir = dir.path, threads = 1, createdAt = now + id, status = Status.PAUSED),
        )
        listOf("a", "b", "c", "d").forEachIndexed { i, n -> paused(100L + i, n) }
        fun order() = DownloadStore.items.value.filter { it.id >= 100 }.sortedWith(DownloadEngine.listOrder).map { it.fileName }
        assertEquals(listOf("a", "b", "c", "d"), order())

        DownloadEngine.move(setOf(102L), up = true)
        assertEquals(listOf("a", "c", "b", "d"), order())
        // Two selected next to each other move down together.
        DownloadEngine.move(setOf(101L, 102L), up = false)
        assertEquals(listOf("a", "d", "c", "b"), order())
        // Already at the top: nothing to do.
        assertTrue(!DownloadEngine.canMove(setOf(100L), up = true))
        assertTrue(DownloadEngine.canMove(setOf(100L), up = false))
        // A paused download stays below running and queued ones: it moves only among the paused.
        DownloadStore.update(103L) { it.copy(status = Status.FAILED) }
        assertEquals(listOf("a", "c", "b", "d"), order())
        assertTrue(!DownloadEngine.canMove(setOf(103L), up = true))
    }

    @Test
    fun retryPausesGrow() {
        val pauses = (1..8).map { DownloadEngine.retryDelayMs(it) / 1000 }
        assertEquals(listOf(15L, 30L, 60L, 120L, 300L, 600L, 600L, 600L), pauses)
        // 30 tries in a row without progress take hours before giving up.
        val total = (1..DownloadEngine.MAX_AUTO_RETRIES).sumOf { DownloadEngine.retryDelayMs(it) }
        assertTrue(total > 4 * 3600_000L)
    }

    @Test
    fun retryAfterHeader() {
        assertEquals(120_000L, Http.parseRetryAfter("120"))
        assertEquals(-1L, Http.parseRetryAfter(null))
        assertEquals(-1L, Http.parseRetryAfter("soon"))
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
        val inAMinute = Http.parseRetryAfter(fmt.format(Date(System.currentTimeMillis() + 60_000)))
        assertTrue("was $inAMinute", inAMinute in 55_000..61_000)
    }

    /** Android refuses plain http:// links unless the app says in its manifest that it uses them. */
    @Test fun plainHttpIsAllowed() {
        val info = org.robolectric.RuntimeEnvironment.getApplication().applicationInfo
        assertTrue(info.flags and android.content.pm.ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0)
    }
}
