package com.surge.dm.engine

import com.surge.dm.data.Prefs
import com.surge.dm.platform.Context
import com.surge.dm.platform.Native
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.TimeZone

/**
 * Scheduling: at the start time Surge starts by itself and the downloads kept at the last shutdown continue;
 * at the stop time whatever runs is stopped, kept for the next start, and Surge shuts down.
 */
object Scheduler {

    /** The next moment it is [minutes] past midnight (local time), strictly after [now]. */
    fun nextAt(minutes: Int, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    fun nextStart(now: Long = System.currentTimeMillis()): Long? =
        if (Prefs.scheduleStart.value) nextAt(Prefs.startAt.value, now) else null

    fun nextStop(now: Long = System.currentTimeMillis()): Long? =
        if (Prefs.scheduleStop.value) nextAt(Prefs.stopAt.value, now) else null

    /** Between the start and the stop time (both set): the stop comes before the next start. */
    fun inWindow(now: Long = System.currentTimeMillis()): Boolean {
        if (!Prefs.scheduleStart.value || !Prefs.scheduleStop.value || Prefs.startAt.value == Prefs.stopAt.value) return false
        return nextAt(Prefs.stopAt.value, now) < nextAt(Prefs.startAt.value, now)
    }

    /** The settings changed: tell Windows, too, which starts Surge if it isn't running. */
    fun arm(ctx: Context) {
        val want = if (Prefs.scheduleStart.value) Prefs.startAt.value else -1
        val notes = ctx.getSharedPreferences("notes", Context.MODE_PRIVATE)
        if (!Native.windows || notes.getInt("task", -1) == want) return
        scope.launch { arming.withLock { if (runCatching { if (want >= 0) WindowsTask.set(ctx, want) else WindowsTask.remove() }.getOrDefault(false)) notes.edit().putInt("task", want).apply() } }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val arming = Mutex()

    /** The last moment that was looked at. What lies between that and now has come due, even if the computer slept through it. */
    @Volatile private var seen = 0L
    private var watch: kotlinx.coroutines.Job? = null

    /** Surge just started: watch the clock, and catch up on a start missed while the computer was off. */
    fun onAppStart(ctx: Context) {
        arm(ctx)
        if (inWindow() && DownloadEngine.held().isNotEmpty()) DownloadEngine.resumeHeld()
        seen = System.currentTimeMillis()
        watch?.cancel()
        watch = scope.launch { while (true) { delay(5_000); tick(ctx) } }
    }

    /** What came due since the last time. If it's both (after a long sleep), the later one counts. */
    internal fun tick(ctx: Context, now: Long = System.currentTimeMillis()) {
        val before = seen
        seen = now
        if (now <= before) return // the clock was set back
        val start = nextStart(before)?.takeIf { it <= now }
        val stop = nextStop(before)?.takeIf { it <= now }
        if (start != null && (stop == null || start > stop)) onStartAlarm(ctx)
        else if (stop != null) onStopAlarm(ctx)
    }
    /** Tests bring their own time. */
    internal fun lookedAt(at: Long) { watch?.cancel(); seen = at }

    @Suppress("UNUSED_PARAMETER")
    fun onStartAlarm(ctx: Context) {
        if (Prefs.scheduleStart.value) DownloadEngine.resumeHeld()
    }

    fun onStopAlarm(ctx: Context) {
        if (!Prefs.scheduleStop.value) return
        // Nothing to stop: leave the user alone.
        if (DownloadEngine.idle && TorrentEngine.seeding.value.isEmpty()) return
        Shutdown.auto(ctx, Shutdown.Reason.SCHEDULED_STOP)
    }
}

/** An entry in Windows's own Task Scheduler, which starts Surge every day at a certain time and wakes the computer for it. */
internal object WindowsTask {
    private const val NAME = "Surge scheduled start"

    fun set(ctx: Context, minutes: Int): Boolean {
        val exe = System.getProperty("surge.exe") ?: return false
        val f = java.io.File(ctx.cacheDir, "task.xml")
        f.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml(exe, minutes).toByteArray(Charsets.UTF_16LE))
        return run("/Create", "/F", "/TN", NAME, "/XML", f.path).also { f.delete() }
    }

    fun remove(): Boolean { run("/Delete", "/F", "/TN", NAME); return true }

    internal fun xml(exe: String, minutes: Int): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return """<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo><Description>Starts Surge, so that the downloads kept for later go on at the time set in Surge.</Description></RegistrationInfo>
  <Triggers><CalendarTrigger><StartBoundary>2026-01-01T%02d:%02d:00</StartBoundary><ScheduleByDay><DaysInterval>1</DaysInterval></ScheduleByDay></CalendarTrigger></Triggers>
  <Principals><Principal id="me"><LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals>
  <Settings><MultipleInstancesPolicy>Parallel</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><StartWhenAvailable>true</StartWhenAvailable><WakeToRun>true</WakeToRun><ExecutionTimeLimit>PT0S</ExecutionTimeLimit></Settings>
  <Actions Context="me"><Exec><Command>${esc(exe)}</Command><Arguments>--scheduled</Arguments></Exec></Actions>
</Task>""".format(minutes / 60, minutes % 60)
    }

    private fun run(vararg words: String): Boolean {
        val p = ProcessBuilder("schtasks.exe", *words).redirectErrorStream(true).start()
        p.outputStream.close(); p.inputStream.use { it.readAllBytes() }
        return p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0
    }
}
