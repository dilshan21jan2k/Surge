package com.surge.dm.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.link.Link
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Shutting Surge down for good (until it is opened again, or the scheduled start): every download stops, seeding
 * stops, libtorrent closes, the background service and its notification go, the screens close and the process
 * ends. Downloads that were running can be kept: they continue at the next start.
 */
object Shutdown {
    enum class Reason { USER, SCHEDULED_STOP, ALL_DONE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Set when the screens should close; MainActivity finishes when it sees it. */
    private val _closing = MutableStateFlow(false)
    val closing: StateFlow<Boolean> = _closing

    /** The scheduled stop, held back a few seconds while Surge is on screen so it can be stopped. */
    private val _countdown = MutableStateFlow<Reason?>(null)
    val countdown: StateFlow<Reason?> = _countdown

    /** Surge is on screen (between MainActivity's onStart and onStop). */
    @Volatile var visible = false
        private set

    /** "Shut down when finished": everything is done, and Surge closes as soon as it isn't used anymore. */
    @Volatile private var due = false
    private var waiting: Job? = null
    /** When Surge left the screen, and when it last opened something itself (a file, a picker), or 0. */
    @Volatile private var hiddenAt = 0L
    @Volatile private var openedAt = 0L

    /** Someone who leaves for a moment, to copy the next link, finds Surge as it was. */
    @androidx.annotation.VisibleForTesting
    internal var leftGraceMs = 30_000L
    @androidx.annotation.VisibleForTesting
    internal var openedGraceMs = 5 * 60_000L

    /** Also counts while the phone sleeps. (In tests that clock stands still.) */
    @androidx.annotation.VisibleForTesting
    internal var clock: () -> Long = SystemClock::elapsedRealtime

    @Volatile private var screens = 0
    @Volatile private var started = false

    /** Tests replace this: ending the process would end the test run. */
    @androidx.annotation.VisibleForTesting
    internal var endProcess: () -> Unit = { Process.killProcess(Process.myPid()) }

    /** Shuts down now. [keep]: downloads that were running continue at the next start. */
    fun now(ctx: Context, keep: Boolean, reason: Reason = Reason.USER) {
        if (started) return
        started = true
        _countdown.value = null
        val app = ctx.applicationContext
        scope.launch {
            Link.close()
            DownloadEngine.stopAll(hold = keep)
            // A download being saved under its name takes a moment (longer with a checksum to verify).
            repeat(300) { if (DownloadEngine.saving) delay(100) }
            runCatching { TorrentEngine.shutdown() }
            DownloadStore.flush()
            Scheduler.arm(app)
            when (reason) {
                Reason.SCHEDULED_STOP -> Notifier.stoppedBySchedule(app)
                Reason.ALL_DONE -> Notifier.allDone(app)
                Reason.USER -> Unit
            }
            runCatching { app.stopService(Intent(app, DownloadService::class.java)) }
            runCatching { NotificationManagerCompat.from(app).cancel(Notifier.PROGRESS_ID) }
            Log.i("Surge", "Shutting down ($reason)")
            _closing.value = true
            // An open screen ends the process once it has closed (so Android doesn't bring it back).
            // Without one, or if it doesn't close, end it from here.
            delay(if (screens > 0) 3000 else 200)
            end()
        }
    }

    /**
     * The scheduled stop, or "Shut down when finished". At the stop time downloads stop at once either way; if
     * Surge is on screen, closing it waits a few seconds so the user can keep it open. When everything is
     * finished, Surge never closes in front of the user, only once it's in the background and not in use.
     */
    fun auto(ctx: Context, reason: Reason) {
        if (started) return
        if (reason == Reason.ALL_DONE) {
            due = true
            closeOnceUnused(ctx.applicationContext)
            return
        }
        if (reason == Reason.SCHEDULED_STOP) {
            DownloadEngine.stopAll(hold = true)
            TorrentEngine.stopAllSeeding()
        }
        if (visible) _countdown.value = reason else now(ctx, keep = true, reason)
    }

    private fun closeOnceUnused(app: Context) = synchronized(this) {
        waiting?.cancel()
        waiting = scope.launch {
            while (true) {
                if (!due || visible) return@launch // leaving the screen starts this again
                val left = if (hiddenAt == 0L) 0 else hiddenAt + leftGraceMs - clock()
                val pause = if (left > 0) left else if (usedElsewhere(app) || Link.busy) minOf(openedGraceMs, 60_000L) else break
                val from = clock()
                delay(pause)
                // Much later than planned: Android had put Surge to sleep, and it may be waking up because the
                // user is opening it right now.
                if (clock() - from > pause + 5_000) delay(3_000)
            }
            due = false
            // New downloads since then: when those are done, it's asked again.
            if (DownloadEngine.idle && Prefs.shutdownWhenDone.value) now(app, keep = true, Reason.ALL_DONE)
        }
    }

    /**
     * Not on screen, but the user is busy with something Surge opened: choosing a torrent file, or watching a
     * finished video. (A player reads the file through Surge, so ending Surge would end the player too.)
     */
    private fun usedElsewhere(app: Context): Boolean {
        if (openedAt > 0 && clock() - openedAt < openedGraceMs) return true
        val me = ActivityManager.RunningAppProcessInfo()
        return runCatching { ActivityManager.getMyMemoryState(me); me.importanceReasonCode == ActivityManager.RunningAppProcessInfo.REASON_PROVIDER_IN_USE }.getOrDefault(false)
    }

    /** Surge opened another app or a picker. */
    fun onOpenedSomething() { openedAt = clock() }

    /** "Keep open" in the countdown. */
    fun cancelCountdown() {
        _countdown.value = null
    }

    /** The countdown ran out, or "Shut down now". */
    fun confirmCountdown(ctx: Context) {
        val reason = _countdown.value ?: return
        now(ctx, keep = true, reason)
    }

    fun onScreenCreated() { screens++ }

    fun onScreenDestroyed(finishing: Boolean) {
        screens--
        if (finishing && _closing.value && screens <= 0) Handler(Looper.getMainLooper()).postDelayed({ end() }, 150)
    }

    fun onScreenShown() {
        visible = true
        Link.update()
        openedAt = 0
        synchronized(this) { waiting?.cancel() }
    }

    /** Surge left the screen while the scheduled stop was counting down: no one to ask, go ahead. */
    fun onScreenHidden(ctx: Context) {
        visible = false
        Link.update()
        hiddenAt = clock()
        if (_countdown.value != null) confirmCountdown(ctx)
        else if (due) closeOnceUnused(ctx.applicationContext)
    }

    @Volatile private var ended = false

    private fun end() {
        if (ended) return
        ended = true
        endProcess()
    }

    @get:androidx.annotation.VisibleForTesting
    internal val openedSomethingForTests: Boolean get() = openedAt > 0

    @androidx.annotation.VisibleForTesting
    internal fun resetForTests() {
        started = false
        ended = false
        _closing.value = false
        _countdown.value = null
        visible = false
        due = false
        synchronized(this) { waiting?.cancel() }
        hiddenAt = 0
        openedAt = 0
        leftGraceMs = 30_000
        openedGraceMs = 5 * 60_000
        screens = 0
    }
}
