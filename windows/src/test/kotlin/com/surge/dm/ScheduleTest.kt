package com.surge.dm

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Shutdown
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Scheduling and shutting down: the daily start and stop times, keeping downloads across a shutdown and
 * continuing them at the start, and "Shut down when finished". A real HTTP server on this machine serves files.
 */
@RunWith(FreshSurge::class)
class ScheduleTest {
    private val ctx get() = App.ctx
    private lateinit var server: HttpServer
    private val dir: File by lazy { Files.createTempDirectory("surge-schedule").toFile() }
    private val data = Random(3).nextBytes(2 * 1024 * 1024 + 77)
    private val exits = AtomicInteger()
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun setUp() {
        NetworkMonitor.setForTests(online = true)
        Prefs.maxConcurrent.set(3)
        Shutdown.resetForTests()
        Shutdown.endProcess = { exits.incrementAndGet() }
        Shutdown.countdownSeconds = 1
        Shutdown.clock = { System.nanoTime() / 1_000_000 }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/slow/") { serve(it, delayMs = 150) }
        server.createContext("/fast/") { serve(it) }
        server.start()
    }

    @After
    fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitUntil(10_000) { DownloadEngine.running == 0 }
        Prefs.scheduleStart.set(false)
        Prefs.scheduleStop.set(false)
        Prefs.startAt.set(60)
        Prefs.stopAt.set(7 * 60)
        Prefs.whenDone.set(0)
        DownloadEngine.doneGraceMs = 3000
        Shutdown.resetForTests()
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun serve(ex: HttpExchange, delayMs: Long = 0) {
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
                    val n = minOf(32 * 1024, end - pos + 1)
                    out.write(data, pos, n)
                    out.flush()
                    pos += n
                    if (delayMs > 0) Thread.sleep(delayMs)
                }
            }
        } catch (_: Exception) {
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
    private fun busy(id: Long) = item(id).status.let { it == Status.CONNECTING || it == Status.DOWNLOADING || it == Status.SAVING }
    private fun add(path: String, startNow: Boolean = true) =
        DownloadEngine.addHttp(RequestSpec("$base$path"), path.substringAfterLast('/'), dir.path, 2, startNow = startNow)

    private fun utcAt(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long = Calendar.getInstance(utc).apply {
        clear()
        set(y, mo - 1, d, h, mi)
    }.timeInMillis

    /** [h]:[mi] today, local time. */
    private fun today(h: Int, mi: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, mi); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun nextTimeOfDay() {
        val now = utcAt(2026, 12, 21, 10, 0)
        assertEquals(utcAt(2026, 12, 22, 1, 0), Scheduler.nextAt(60, now, utc))
        assertEquals(utcAt(2026, 12, 21, 11, 30), Scheduler.nextAt(11 * 60 + 30, now, utc))
        // Right now counts as passed: the next one is tomorrow.
        assertEquals(utcAt(2026, 12, 22, 10, 0), Scheduler.nextAt(10 * 60, now, utc))
        assertEquals(utcAt(2027, 1, 1, 0, 30), Scheduler.nextAt(30, utcAt(2026, 12, 31, 23, 0), utc))
    }

    @Test
    fun downloadWindow() {
        Prefs.scheduleStart.set(true)
        Prefs.scheduleStop.set(true)
        Prefs.startAt.set(60)
        Prefs.stopAt.set(7 * 60)
        assertTrue(Scheduler.inWindow(today(3, 0)))
        assertFalse(Scheduler.inWindow(today(8, 0)))
        assertFalse(Scheduler.inWindow(today(0, 30)))
        // Overnight: 23:00 to 07:00.
        Prefs.startAt.set(23 * 60)
        assertTrue(Scheduler.inWindow(today(2, 0)))
        assertTrue(Scheduler.inWindow(today(23, 30)))
        assertFalse(Scheduler.inWindow(today(12, 0)))
        // Without a stop time there is no window.
        Prefs.scheduleStop.set(false)
        assertFalse(Scheduler.inWindow(today(23, 30)))
    }

    /** Surge looks at the clock itself; what came due while the computer slept is made up for. */
    @Test(timeout = 60_000)
    fun theClockStartsAndStops() {
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        Prefs.scheduleStop.set(true); Prefs.stopAt.set(7 * 60); Prefs.scheduleStart.set(true); Prefs.startAt.set(60)
        Shutdown.visible = true
        Scheduler.lookedAt(today(6, 59)); Scheduler.tick(ctx, today(6, 59) + 30_000)
        assertTrue("not yet", busy(a))
        Scheduler.tick(ctx, today(7, 0))
        assertEquals(Status.PAUSED, item(a).status); assertTrue(item(a).held)
        waitUntil(5_000) { DownloadEngine.running == 0 }
        Shutdown.cancelCountdown()
        Scheduler.tick(ctx, today(0, 30)); assertEquals("the clock was set back", Status.PAUSED, item(a).status)
        // Asleep from 0:30 to 1:20.
        Scheduler.tick(ctx, today(1, 20))
        assertTrue(waitUntil(5_000) { busy(a) })
        // Asleep over the start and the stop: the later one counts.
        Scheduler.lookedAt(today(0, 30)); Scheduler.tick(ctx, today(8, 0))
        assertEquals(Status.PAUSED, item(a).status)
    }

    /** Windows is asked to start Surge at the time, even if that wakes the computer. */
    @Test
    fun theEntryForWindows() {
        val x = com.surge.dm.engine.WindowsTask.xml("C:\\Users\\A & B\\Surge.exe", 65)
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(x.toByteArray(Charsets.UTF_16).inputStream())
        fun text(tag: String) = doc.getElementsByTagName(tag).item(0).textContent
        assertEquals("C:\\Users\\A & B\\Surge.exe", text("Command")); assertEquals("--scheduled", text("Arguments"))
        assertTrue(text("StartBoundary").endsWith("T01:05:00")); assertEquals("true", text("WakeToRun"))
    }

    @Test(timeout = 60_000)
    fun shutDownKeepsDownloadsForTheScheduledStart() {
        Prefs.maxConcurrent.set(1)
        Prefs.scheduleStart.set(true)
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        val b = add("/slow/b.bin", startNow = false)
        val c = add("/slow/c.bin", startNow = false)
        val byHand = add("/slow/d.bin", startNow = false)
        DownloadEngine.pause(byHand)

        Shutdown.now(ctx, keep = true)
        assertTrue("the process ends", waitUntil(10_000) { exits.get() == 1 })
        assertTrue(Shutdown.closing.value)
        for (id in listOf(a, b, c)) {
            assertEquals(Status.PAUSED, item(id).status)
            assertTrue(item(id).held)
        }
        assertFalse("paused by hand stays paused", item(byHand).held)
        // Written to disk before the process ended.
        val saved = File(ctx.filesDir, "downloads.json").readText()
        assertEquals(3, Regex("\"held\":true").findAll(saved).count())
        Thread.sleep(400)
        assertEquals("nothing starts by itself", 0, DownloadEngine.running)

        // The scheduled start: they continue, in the order they had.
        Scheduler.onStartAlarm(ctx)
        assertTrue(waitUntil(5_000) { busy(a) })
        assertEquals(Status.QUEUED, item(b).status)
        assertFalse(item(b).held)
        val order = DownloadStore.items.value.filter { it.id in setOf(a, b, c) }.sortedWith(DownloadEngine.listOrder).map { it.id }
        assertEquals(listOf(a, b, c), order)
        assertEquals(Status.PAUSED, item(byHand).status)
    }

    @Test(timeout = 60_000)
    fun shutDownWithoutKeeping() {
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        Shutdown.now(ctx, keep = false)
        assertTrue(waitUntil(10_000) { exits.get() == 1 })
        assertEquals(Status.PAUSED, item(a).status)
        assertFalse(item(a).held)
    }

    @Test(timeout = 60_000)
    fun shutsDownWhenTheLastDownloadFinishes() {
        Prefs.whenDone.set(1)
        DownloadEngine.doneGraceMs = 300
        val a = add("/fast/a.bin")
        val b = add("/fast/b.bin")
        assertTrue(waitUntil(30_000) { exits.get() == 1 })
        assertEquals(Status.COMPLETED, item(a).status)
        assertEquals(Status.COMPLETED, item(b).status)
    }

    /** Never while somebody uses the computer. With a countdown, in which they can come back or say no. */
    @Test(timeout = 60_000)
    fun waitsForThePersonAtTheComputer() {
        Prefs.whenDone.set(3)
        val off = AtomicInteger(); Shutdown.turnOff = { off.incrementAndGet() }
        val idle = java.util.concurrent.atomic.AtomicLong(0); Shutdown.idle = { idle.get() }
        DownloadEngine.doneGraceMs = 100; Shutdown.countdownSeconds = 2; Shutdown.awayMs = 60_000
        val a = add("/fast/a.bin")
        assertTrue(waitUntil(30_000) { item(a).status == Status.COMPLETED })
        Thread.sleep(3_000)
        assertEquals("in use", 0, off.get()); assertEquals(null, Shutdown.countdown.value)
        // They left: the countdown runs. Then they come back.
        idle.set(70_000)
        assertTrue(waitUntil(3_000) { Shutdown.countdown.value != null }); assertEquals(3, Shutdown.countdown.value!!.what)
        idle.set(0)
        assertTrue(waitUntil(5_000) { Shutdown.countdown.value == null })
        assertEquals(0, off.get()); assertFalse(Shutdown.closing.value)
        // Something new is downloading when they leave: that comes first.
        val b = add("/slow/b.bin")
        assertTrue(waitUntil(5_000) { busy(b) }); idle.set(70_000); Thread.sleep(3_000)
        assertEquals(0, off.get()); assertTrue(busy(b))
        assertTrue(waitUntil(30_000) { exits.get() == 1 && off.get() == 1 })
        assertEquals(Status.COMPLETED, item(b).status)
    }

    @Test(timeout = 60_000)
    fun sleepLeavesSurgeOpen() {
        Prefs.whenDone.set(2)
        val sleeps = AtomicInteger(); Shutdown.sleep = { sleeps.incrementAndGet() }
        DownloadEngine.doneGraceMs = 100; Shutdown.countdownSeconds = 1
        val a = add("/fast/a.bin")
        assertTrue(waitUntil(30_000) { sleeps.get() == 1 })
        assertEquals(Status.COMPLETED, item(a).status); assertEquals(0, exits.get()); assertFalse(Shutdown.closing.value)
    }

    /** "Cancel" in the countdown is the end of it, until there is a last download again. */
    @Test(timeout = 60_000)
    fun cancelled() {
        Prefs.whenDone.set(1)
        DownloadEngine.doneGraceMs = 100; Shutdown.countdownSeconds = 3
        add("/fast/a.bin")
        assertTrue(waitUntil(30_000) { Shutdown.countdown.value != null })
        Shutdown.cancelCountdown(); Thread.sleep(4_000)
        assertEquals(0, exits.get()); assertEquals(null, Shutdown.countdown.value)
    }

    @Test(timeout = 60_000)
    fun staysOpenWhenFinishedIfNotAsked() {
        DownloadEngine.doneGraceMs = 300
        val a = add("/fast/a.bin")
        assertTrue(waitUntil(30_000) { item(a).status == Status.COMPLETED })
        Thread.sleep(1_000)
        assertEquals(0, exits.get())
        assertFalse(Shutdown.closing.value)
    }

    @Test(timeout = 60_000)
    fun scheduledStopWithSurgeOnScreen() {
        Prefs.scheduleStop.set(true)
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        Shutdown.visible = true
        Scheduler.onStopAlarm(ctx)
        // Downloads stop at the set time; closing waits for the user a few seconds.
        assertTrue(waitUntil(3_000) { Shutdown.countdown.value?.reason == Shutdown.Reason.SCHEDULED_STOP })
        assertEquals(Status.PAUSED, item(a).status)
        assertTrue(item(a).held)
        Thread.sleep(400)
        assertEquals(0, DownloadEngine.running)
        // "Keep open": Surge stays.
        Shutdown.cancelCountdown()
        Thread.sleep(400)
        assertEquals(0, exits.get())
        assertFalse(Shutdown.closing.value)
    }

    @Test(timeout = 60_000)
    fun scheduledStopInTheBackground() {
        Prefs.scheduleStop.set(true)
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        Scheduler.onStopAlarm(ctx)
        assertTrue(waitUntil(10_000) { exits.get() == 1 })
        assertTrue(item(a).held)
    }

    @Test(timeout = 60_000)
    fun theCountdownShutsDown() {
        Prefs.scheduleStop.set(true)
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        Shutdown.visible = true
        Scheduler.onStopAlarm(ctx)
        assertTrue(waitUntil(10_000) { exits.get() == 1 })
        assertTrue(item(a).held)
    }

    @Test
    fun nothingToStopLeavesSurgeAlone() {
        Prefs.scheduleStop.set(true)
        Scheduler.onStopAlarm(ctx)
        Thread.sleep(400)
        assertEquals(0, exits.get())
        assertEquals(null, Shutdown.countdown.value)
    }

    @Test(timeout = 60_000)
    fun aMissedStartIsMadeUpFor() {
        // The phone was off at the start time and is back on before the stop time.
        val now = Calendar.getInstance()
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        Prefs.scheduleStart.set(true)
        Prefs.scheduleStop.set(true)
        Prefs.startAt.set((m - 120 + 1440) % 1440)
        Prefs.stopAt.set((m + 120) % 1440)
        val a = add("/slow/a.bin", startNow = false)
        DownloadEngine.pause(a)
        DownloadStore.update(a) { it.copy(held = true) }
        Scheduler.onAppStart(ctx)
        assertTrue(waitUntil(5_000) { busy(a) })
    }
}
