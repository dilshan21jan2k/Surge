package com.surge.dm.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.surge.dm.data.Prefs
import java.util.Calendar
import java.util.TimeZone

/**
 * Scheduling: at the start time Surge starts by itself and the downloads kept at the last shutdown continue;
 * at the stop time whatever runs is stopped, kept for the next start, and Surge shuts down.
 *
 * Both are exact alarms: Android only starts a foreground service from the background for an exact alarm (or for
 * an app left out of battery optimization). The permission is granted at install (USE_EXACT_ALARM); should it
 * ever be missing, an inexact alarm is set instead, which Android may deliver some minutes late.
 */
object Scheduler {
    const val ACTION_START = "com.surge.dm.action.SCHEDULED_START"
    const val ACTION_STOP = "com.surge.dm.action.SCHEDULED_STOP"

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

    /** Whether alarms can go off on the minute. */
    fun canExact(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        runCatching { ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }.getOrDefault(false)

    /** Sets the alarms to match the settings, or clears them. Cheap; called whenever something may have changed. */
    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        set(ctx, am, ACTION_START, 10, nextStart())
        set(ctx, am, ACTION_STOP, 11, nextStop())
    }

    private fun set(ctx: Context, am: AlarmManager, action: String, code: Int, at: Long?) {
        val pi = PendingIntent.getBroadcast(
            ctx, code, Intent(ctx, ScheduleReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (at == null) { am.cancel(pi); return }
        try {
            if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            // The permission was taken back between the check and the call.
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        }
    }

    /** Surge (the process) just started: set the alarms, and catch up on a start missed while the phone was off. */
    fun onAppStart(ctx: Context) {
        arm(ctx)
        if (inWindow() && DownloadEngine.held().isNotEmpty()) DownloadEngine.resumeHeld()
    }

    fun onStartAlarm(ctx: Context) {
        arm(ctx)
        if (!Prefs.scheduleStart.value) return
        val n = DownloadEngine.resumeHeld()
        Log.i("Surge", "Scheduled start: $n downloads continue")
    }

    fun onStopAlarm(ctx: Context) {
        arm(ctx)
        if (!Prefs.scheduleStop.value) return
        // Nothing to stop: leave the user alone.
        if (DownloadEngine.idle && TorrentEngine.seeding.value.isEmpty()) return
        Shutdown.auto(ctx, Shutdown.Reason.SCHEDULED_STOP)
    }
}

/** The scheduled start and stop. Not exported: only Surge's own alarms reach it. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Scheduler.ACTION_START -> Scheduler.onStartAlarm(ctx)
            Scheduler.ACTION_STOP -> Scheduler.onStopAlarm(ctx)
        }
    }
}

/**
 * Alarms are lost when the phone restarts or Surge is updated, and are off when the clock or time zone
 * changes: set them again. (The app starting for this also catches up on a start missed while the phone was off.)
 */
class RearmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.arm(ctx)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // Surge has updated itself, and Android closed it for that: say that it's done, and let the downloads go on.
            // (Right after an update Android allows the service to start in the background.)
            Updates.news()?.let { if (!Shutdown.visible) Notifier.updated(ctx, it) }
            DownloadEngine.ensureService()
        }
    }
}
