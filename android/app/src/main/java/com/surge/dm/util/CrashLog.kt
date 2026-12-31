package com.surge.dm.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.surge.dm.data.Prefs
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Remembers why Surge last closed unexpectedly, so the next launch can say so and the report can be shared.
 *
 * Crashes in Kotlin code are written down by an uncaught-exception handler just before the process dies.
 * Native crashes and "app not responding" have no such hook: Android keeps those itself (Android 11 and
 * later), and they are read back from [ActivityManager.getHistoricalProcessExitReasons].
 */
object CrashLog {
    private lateinit var dir: File
    private val stamp get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Why the previous process ended, as far as Android tells. */
    enum class LastExit { NORMAL, CRASH, USER_STOPPED, UNKNOWN }

    data class Report(val time: Long, val title: String, val text: String)

    fun install(ctx: Context) {
        dir = File(ctx.filesDir, "crash").apply { mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
                val now = System.currentTimeMillis()
                File(dir, "last.txt").writeText(
                    header(ctx, now) + "Thread: ${thread.name}\n\n" + trace,
                )
                File(dir, "last.time").writeText(now.toString())
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** The version of Surge that is running. */
    fun version(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()

    private fun header(ctx: Context, time: Long): String {
        return "Surge ${version(ctx)}\n" +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "Device: ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "Time: ${stamp.format(Date(time))}\n"
    }

    /** How the last run ended. A crash or a force stop means the user should decide what continues. */
    fun lastExit(ctx: Context): LastExit {
        val ownCrash = ownCrashTime()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val info = runCatching {
                ctx.getSystemService(ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull()
            }.getOrNull() ?: return if (ownCrash > 0 && ownCrash > Prefs.crashSeenAt.value) LastExit.CRASH else LastExit.UNKNOWN
            return when (info.reason) {
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> LastExit.CRASH
                ApplicationExitInfo.REASON_USER_REQUESTED -> LastExit.USER_STOPPED
                else -> LastExit.NORMAL
            }
        }
        return if (ownCrash > 0 && ownCrash > Prefs.crashSeenAt.value) LastExit.CRASH else LastExit.UNKNOWN
    }

    private fun ownCrashTime(): Long =
        runCatching { File(dir, "last.time").readText().trim().toLong() }.getOrDefault(0L)

    /** The newest crash the user hasn't seen yet, or null. */
    fun pending(ctx: Context): Report? {
        val seen = Prefs.crashSeenAt.value
        val ownTime = ownCrashTime()
        val own = if (ownTime > seen) runCatching { File(dir, "last.txt").readText() }.getOrNull() else null

        var system: Report? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val exits = runCatching {
                ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, 8)
            }.getOrDefault(emptyList())
            val e = exits.firstOrNull {
                it.timestamp > seen && it.reason in setOf(
                    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
                )
            }
            if (e != null) {
                val kind = when (e.reason) {
                    ApplicationExitInfo.REASON_ANR -> "Surge stopped responding"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Surge crashed in native code"
                    else -> "Surge crashed"
                }
                // A Kotlin crash: our own report has the stack trace, and the same time give or take a second.
                if (e.reason == ApplicationExitInfo.REASON_CRASH && own != null && kotlin.math.abs(e.timestamp - ownTime) < 15_000) {
                    return Report(ownTime, kind, own)
                }
                // For native crashes Android 12 and later keep a record in a format of its own; older ones keep nothing.
                val trace = when (e.reason) {
                    ApplicationExitInfo.REASON_ANR -> runCatching { e.traceInputStream?.use { s -> readUpTo(s, 96 * 1024) } }.getOrNull()
                    ApplicationExitInfo.REASON_CRASH_NATIVE ->
                        runCatching { e.traceInputStream?.use { s -> Tombstone.describe(Tombstone.read(s)) } }.getOrNull()
                    else -> null
                }
                val text = header(ctx, e.timestamp) +
                    "Reason: $kind${e.description?.let { " ($it)" } ?: ""}\n" +
                    "Importance: ${e.importance}, memory ${e.pss / 1024} MB\n" +
                    (own?.let { "\n$it" } ?: "") +
                    (trace?.let { "\n$it" } ?: "")
                system = Report(e.timestamp, kind, text)
            }
        }
        return system ?: own?.let { Report(ownTime, "Surge crashed", it) }
    }

    private fun readUpTo(input: java.io.InputStream, max: Int): String {
        val buf = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = input.read(buf, n, max - n)
            if (r < 0) break
            n += r
        }
        return String(buf, 0, n)
    }

    fun markSeen(report: Report) {
        Prefs.crashSeenAt.set(maxOf(report.time, System.currentTimeMillis()))
    }
}
