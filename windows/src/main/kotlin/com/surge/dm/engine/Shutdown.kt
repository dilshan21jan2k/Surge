package com.surge.dm.engine

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.platform.Context
import com.surge.dm.platform.SystemClock
import com.surge.dm.platform.VisibleForTesting
import com.surge.dm.platform.Win
import com.surge.dm.util.CrashLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shutting Surge down for good (until it is opened again, or the scheduled start): every download stops, seeding
 * stops, libtorrent closes and the program ends. Downloads that were running can be kept: they continue at the next
 * start. Also what happens after the last download: Surge closes, or the computer sleeps or turns off.
 */
object Shutdown {
    enum class Reason { USER, SCHEDULED_STOP, ALL_DONE }

    /** Something is about to happen by itself, [seconds] from now, unless somebody stops it. */
    data class Countdown(val reason: Reason, val what: Int, val seconds: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Set when the windows should close. */
    private val _closing = MutableStateFlow(false)
    val closing: StateFlow<Boolean> = _closing

    private val _countdown = MutableStateFlow<Countdown?>(null)
    val countdown: StateFlow<Countdown?> = _countdown
    private var counting: Job? = null

    /** Surge's window is open and not minimized. */
    @Volatile var visible = false

    @Volatile private var started = false
    /** Open once everything is saved. */
    private var saved = CountDownLatch(1)
    /** Somebody who hasn't touched the computer for this long isn't using it. */
    @VisibleForTesting internal var awayMs = 90_000L
    @VisibleForTesting internal var countdownSeconds = 60
    @VisibleForTesting internal var idle: () -> Long = Win::idleMs
    @VisibleForTesting internal var busy: () -> Boolean = Win::fullScreen
    @VisibleForTesting internal var clock: () -> Long = SystemClock::elapsedRealtime
    /** Tests replace these. */
    @VisibleForTesting internal var endProcess: () -> Unit = { Runtime.getRuntime().halt(0) }
    @VisibleForTesting internal var sleep: () -> Unit = { Win.sleep() }
    @VisibleForTesting internal var turnOff: () -> Unit = { Win.turnOff() }

    /** Shuts down now. [keep]: downloads that were running continue at the next start. */
    fun now(ctx: Context, keep: Boolean, reason: Reason = Reason.USER, before: () -> Unit = {}) {
        synchronized(this) { if (started) return; started = true; counting?.cancel() }
        _countdown.value = null
        val app = ctx.applicationContext
        _closing.value = true // the windows go at once; the rest takes a moment
        scope.launch {
            Link.close()
            DownloadEngine.stopAll(hold = keep)
            // A download being saved under its name takes a moment (longer with a checksum to verify).
            repeat(600) { if (DownloadEngine.saving) delay(100) }
            runCatching { TorrentEngine.shutdown() }
            YtDlp.close()
            DownloadStore.flush()
            Scheduler.arm(app)
            if (reason == Reason.SCHEDULED_STOP) Notifier.stoppedBySchedule(app)
            runCatching(before)
            CrashLog.closedWell()
            saved.countDown()
            endProcess()
        }
    }

    /** Windows is ending the session and only waits a few seconds: put everything in order right here. Downloads go on next time. */
    fun forWindows() {
        // Asked twice (Windows tells every window, and Java itself), or shutting down already: the first one does it, the others wait for it.
        val first = synchronized(this) { !started.also { started = true } }
        if (!first) { saved.await(4, TimeUnit.SECONDS); return }
        try {
            runCatching { DownloadEngine.stopAll(hold = false, forNextStart = true) }
            runCatching { TorrentEngine.shutdown() }
            YtDlp.close()
            DownloadStore.flush()
            CrashLog.closedWell()
        } finally { saved.countDown() }
    }

    /**
     * The scheduled stop, or the last download is done. At the stop time downloads stop at once either way; closing
     * Surge waits for the countdown if somebody is there to see it.
     */
    fun auto(ctx: Context, reason: Reason) {
        if (started) return
        if (reason == Reason.SCHEDULED_STOP) {
            DownloadEngine.stopAll(hold = true)
            TorrentEngine.stopAllSeeding()
            fun close() = if (visible) count(ctx, reason, 1) else now(ctx, keep = true, reason)
            // What is on its way to or from another device still gets there.
            if (!Link.busy) close() else scope.launch {
                while (Link.busy) delay(1000)
                DownloadEngine.stopAll(hold = true)
                if (!started) close()
            }
        } else count(ctx, reason, Prefs.whenDone.value)
    }

    private fun count(ctx: Context, reason: Reason, what: Int) = synchronized(this) {
        counting?.cancel()
        counting = scope.launch {
            val byHand = reason == Reason.ALL_DONE
            while (true) {
                // After the last download, never in front of somebody who is using the computer, or watching a film on it.
                while (byHand && (idle() < awayMs || busy())) delay(1000)
                if (byHand && (!DownloadEngine.idle || Prefs.whenDone.value != what)) { _countdown.value = null; return@launch }
                val until = clock() + countdownSeconds * 1000L
                var back = false
                while (true) {
                    val left = until - clock()
                    if (left <= 0) break
                    _countdown.value = Countdown(reason, what, ((left + 999) / 1000).toInt())
                    delay(200)
                    if (byHand && !DownloadEngine.idle) { _countdown.value = null; return@launch }
                    // Somebody came back. (The mouse on its way to "Cancel" counts too; that then ends it for good.)
                    if (byHand && idle() < 1000 && !back) back = true
                    if (back && idle() > awayMs) back = false
                }
                if (back && idle() < awayMs) { _countdown.value = null; continue }
                break
            }
            _countdown.value = null
            act(ctx, reason, what)
        }
    }

    private fun act(ctx: Context, reason: Reason, what: Int) {
        when (what) {
            1 -> now(ctx, keep = true, reason)
            2 -> { DownloadStore.flush(); sleep() }
            3 -> now(ctx, keep = true, reason) { turnOff() }
        }
    }

    /** "Cancel", or "Keep open". */
    fun cancelCountdown() = synchronized(this) { counting?.cancel(); _countdown.value = null }

    /** "Now". */
    fun confirmCountdown(ctx: Context) {
        val c = synchronized(this) { _countdown.value?.also { counting?.cancel(); _countdown.value = null } } ?: return
        scope.launch { act(ctx, c.reason, c.what) }
    }

    @VisibleForTesting
    internal fun resetForTests() {
        synchronized(this) { counting?.cancel() }
        started = false; saved = CountDownLatch(1); _closing.value = false; _countdown.value = null; visible = false
        awayMs = 90_000; countdownSeconds = 60; idle = { Long.MAX_VALUE }; busy = { false }; clock = SystemClock::elapsedRealtime
    }
}
