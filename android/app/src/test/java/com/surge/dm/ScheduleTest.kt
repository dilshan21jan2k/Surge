package com.surge.dm

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowStatFs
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
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleTest {
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var server: HttpServer
    private val dir: File by lazy { Files.createTempDirectory("surge-schedule").toFile() }
    private val data = Random(3).nextBytes(2 * 1024 * 1024 + 77)
    private val exits = AtomicInteger()
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun setUp() {
        NetworkMonitor.setForTests(online = true)
        ShadowStatFs.registerStats(dir, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.maxConcurrent.set(3)
        Shutdown.resetForTests()
        Shutdown.endProcess = { exits.incrementAndGet() }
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
        Prefs.shutdownWhenDone.set(false)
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

    @Test
    fun alarmsFollowTheSettings() {
        val am = shadowOf(ctx.getSystemService(AlarmManager::class.java))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Prefs.scheduleStart.set(true)
        Prefs.startAt.set(60)
        Prefs.scheduleStop.set(true)
        Prefs.stopAt.set(7 * 60)
        Scheduler.arm(ctx)
        assertEquals(setOf(Scheduler.nextAt(60), Scheduler.nextAt(7 * 60)), am.scheduledAlarms.map { it.triggerAtMs }.toSet())
        assertTrue(am.scheduledAlarms.all { it.isAllowWhileIdle })
        // Setting them again replaces them instead of adding more.
        Scheduler.arm(ctx)
        assertEquals(2, am.scheduledAlarms.size)
        // Turning the stop off takes its alarm away.
        Prefs.scheduleStop.set(false)
        Scheduler.arm(ctx)
        assertEquals(listOf(Scheduler.nextAt(60)), am.scheduledAlarms.map { it.triggerAtMs })
        // Without "Alarms & reminders" the start is still set, just not to the minute.
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        Scheduler.arm(ctx)
        assertEquals(1, am.scheduledAlarms.size)
        Prefs.scheduleStart.set(false)
        Scheduler.arm(ctx)
        assertEquals(0, am.scheduledAlarms.size)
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
        Prefs.shutdownWhenDone.set(true)
        DownloadEngine.doneGraceMs = 300
        val a = add("/fast/a.bin")
        val b = add("/fast/b.bin")
        assertTrue(waitUntil(30_000) { exits.get() == 1 })
        assertEquals(Status.COMPLETED, item(a).status)
        assertEquals(Status.COMPLETED, item(b).status)
    }

    /** Finished while the user looks at Surge: it stays, and closes only after they have left it for a while. */
    @Test(timeout = 60_000)
    fun neverShutsDownOnScreen() {
        Prefs.shutdownWhenDone.set(true)
        DownloadEngine.doneGraceMs = 200; Shutdown.leftGraceMs = 1_000
        Shutdown.onScreenShown()
        val a = add("/fast/a.bin")
        assertTrue(waitUntil(30_000) { item(a).status == Status.COMPLETED })
        Thread.sleep(1_500)
        assertEquals(0, exits.get()); assertFalse(Shutdown.closing.value); assertEquals(null, Shutdown.countdown.value)
        // Gone for a moment only.
        Shutdown.onScreenHidden(ctx); Thread.sleep(300); Shutdown.onScreenShown(); Thread.sleep(1_500)
        assertEquals(0, exits.get())
        // Something new is still running when they leave: it finishes first.
        val b = add("/slow/b.bin")
        assertTrue(waitUntil(5_000) { busy(b) })
        Shutdown.onScreenHidden(ctx); Thread.sleep(1_500)
        assertEquals(0, exits.get()); assertTrue(busy(b))
        DownloadEngine.pause(b); Shutdown.onScreenShown()
        val c = add("/fast/c.bin")
        assertTrue(waitUntil(30_000) { item(c).status == Status.COMPLETED }); Thread.sleep(400)
        val left = System.currentTimeMillis()
        Shutdown.onScreenHidden(ctx)
        assertTrue(waitUntil(10_000) { exits.get() == 1 }); assertTrue(System.currentTimeMillis() - left >= 1_000)
    }

    /** Choosing a file or watching a video that Surge opened counts as using it. */
    @Test(timeout = 60_000)
    fun waitsWhileSomethingItOpenedIsInUse() {
        Prefs.shutdownWhenDone.set(true)
        DownloadEngine.doneGraceMs = 200; Shutdown.leftGraceMs = 100; Shutdown.openedGraceMs = 2_500
        Shutdown.onScreenShown(); Shutdown.onOpenedSomething(); Shutdown.onScreenHidden(ctx)
        val opened = System.currentTimeMillis()
        val a = add("/fast/a.bin")
        assertTrue(waitUntil(30_000) { exits.get() == 1 })
        assertEquals(Status.COMPLETED, item(a).status); assertTrue(System.currentTimeMillis() - opened >= 2_400)
    }

    /** Everything Surge's screens open goes through one place. */
    @Test
    fun noticesWhatItOpens() {
        val window = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).create().start()
        Prefs.shutdownWhenDone.set(true)
        window.get().startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://example.org/")))
        assertTrue(Shutdown.openedSomethingForTests)
        window.stop().destroy() // or it still listens in the tests after this one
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
        Shutdown.onScreenShown()
        Scheduler.onStopAlarm(ctx)
        // Downloads stop at the set time; closing waits for the user a few seconds.
        assertEquals(Shutdown.Reason.SCHEDULED_STOP, Shutdown.countdown.value)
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
    fun leavingDuringTheCountdownShutsDown() {
        Prefs.scheduleStop.set(true)
        val a = add("/slow/a.bin")
        assertTrue(waitUntil(5_000) { busy(a) })
        Shutdown.onScreenShown()
        Scheduler.onStopAlarm(ctx)
        Shutdown.onScreenHidden(ctx)
        assertTrue(waitUntil(10_000) { exits.get() == 1 })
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
