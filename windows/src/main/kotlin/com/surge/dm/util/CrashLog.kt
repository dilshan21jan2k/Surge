package com.surge.dm.util

import com.surge.dm.data.Prefs
import com.surge.dm.platform.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Remembers why Surge last closed unexpectedly, so the next start can say so and the report can be shared.
 * Errors in Surge's own code are written down as they happen. If one of the C libraries fails, Java leaves a report
 * of its own (hs_err…) in the same folder.
 */
object CrashLog {
    private var dir = File(System.getProperty("java.io.tmpdir"))
    private val stamp get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Why the previous run ended. Without a report it was closed, or the computer lost power. */
    enum class LastExit { NORMAL, CRASH, USER_STOPPED, UNKNOWN }

    /** [window]: only the window closed, and downloads went on. */
    data class Report(val time: Long, val title: String, val text: String, val window: Boolean = false)

    fun folder(ctx: Context) = File(ctx.filesDir, "crash").apply { mkdirs() }

    fun install(ctx: Context) {
        dir = folder(ctx)
        Thread.setDefaultUncaughtExceptionHandler { thread, e -> write(thread, e) }
    }

    /** Surge goes on after an error on the side; one in the window itself ends it (see Main). */
    fun write(thread: Thread, e: Throwable) {
        System.err.println("In ${thread.name}:"); e.printStackTrace()
        runCatching {
            val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
            val now = System.currentTimeMillis()
            File(dir, "last.txt").writeText(header(now) + "Thread: ${thread.name}\n\n" + trace)
            File(dir, "last.time").writeText(now.toString())
        }
    }

    private fun header(time: Long): String =
        "Surge ${version()} for Windows\n${System.getProperty("os.name")} ${System.getProperty("os.version")}, Java ${System.getProperty("java.version")}\nTime: ${stamp.format(Date(time))}\n"

    fun version(): String = CrashLog::class.java.getResource("/version.txt")?.readText()?.trim() ?: "?"

    private fun native(): File? = dir.listFiles { f -> f.name.startsWith("hs_err") }?.maxByOrNull { it.lastModified() }?.takeIf { it.lastModified() > Prefs.crashSeenAt.value }

    @Suppress("UNUSED_PARAMETER")
    fun lastExit(ctx: Context): LastExit = if (native() != null || ownCrashTime() > Prefs.crashSeenAt.value) LastExit.CRASH else LastExit.UNKNOWN

    private fun ownCrashTime(): Long = runCatching { File(dir, "last.time").readText().trim().toLong() }.getOrDefault(0L)

    /** The newest crash the user hasn't seen yet, or null. */
    @Suppress("UNUSED_PARAMETER")
    fun pending(ctx: Context): Report? {
        val own = ownCrashTime()
        val lib = native()
        if (lib != null && lib.lastModified() >= own) return Report(lib.lastModified(), "Surge crashed in native code", header(lib.lastModified()) + "\n" + runCatching { lib.readText().take(96 * 1024) }.getOrDefault(""))
        if (own <= Prefs.crashSeenAt.value) return null
        return Report(own, "Surge crashed", runCatching { File(dir, "last.txt").readText() }.getOrDefault(""))
    }

    /** An error while the window was painted. */
    fun window(e: Throwable): Report {
        write(Thread.currentThread(), e)
        val text = runCatching { File(dir, "last.txt").readText() }.getOrDefault("$e")
        closedWell()
        return Report(System.currentTimeMillis(), "Surge's window crashed", text, window = true)
    }

    /** Surge ends the way it should: whatever went wrong on the side didn't end it. */
    fun closedWell() = Prefs.crashSeenAt.set(System.currentTimeMillis())

    fun markSeen(report: Report) {
        Prefs.crashSeenAt.set(maxOf(report.time, System.currentTimeMillis()))
        dir.listFiles { f -> f.name.startsWith("hs_err") }?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
    }
}
