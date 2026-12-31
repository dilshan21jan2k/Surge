package com.surge.dm.engine.youtube

import android.content.Context
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/**
 * Runs yt-dlp, the open-source program that knows how YouTube hands out its videos. YouTube changes that every
 * few weeks, so yt-dlp is not built into Surge's own code: it is a separate file that can be replaced with a
 * newer release at any time. It is written in Python, so a small Python comes along, and QuickJS for the
 * puzzles in YouTube's player script. Surge only asks it where a video is; the downloading is done by Surge.
 *
 * Starting all that takes a phone longer than the question itself. So a [Helper] stays ready for a few minutes, with
 * yt-dlp loaded, and the next questions go to that one.
 */
internal object YtDlp {
    /** What yt-dlp said when it couldn't do its work. */
    class Failed(val output: String) : IOException(output.lineSequence().lastOrNull { it.startsWith("ERROR") } ?: output.lineSequence().lastOrNull { it.isNotBlank() } ?: "yt-dlp stopped")

    private const val RELEASES = "https://github.com/yt-dlp/yt-dlp/releases/latest/download"
    /** Where new releases come from. Tests use their own server. */
    internal var releases = RELEASES
    /** Starts yt-dlp from [folder]. Tests use the computer's own Python. */
    internal var command: ((Context, File) -> ProcessBuilder)? = null

    private val setup = Mutex()
    private val updating = Mutex()
    /** Each run needs some 60 MB of memory. */
    private val gate = Semaphore(2)
    @Volatile private var ready: File? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Helpers with nothing to do, the last used one first. */
    private val waiting = ArrayDeque<Helper>()
    /** So long a helper waits for the next question. Tests are less patient. */
    internal var patience = 4 * 60_000L
    /** How often in a row a new helper ended without an answer. Then yt-dlp is started for every question, as it's meant to be. */
    @Volatile internal var failures = 0; private set
    /** How many questions the helpers have answered. */
    @Volatile internal var helped = 0; private set

    private fun home(ctx: Context) = File(ctx.noBackupFilesDir, "youtube")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("youtube", Context.MODE_PRIVATE)

    /** Release in use, like "2026.12.12"; the one that came with Surge if none was unpacked yet. */
    fun version(ctx: Context): String = prefs(ctx).getString("version", null) ?: bundledVersion(ctx)

    val unpacked: Boolean get() = ready != null

    private fun bundledVersion(ctx: Context): String = runCatching { ctx.assets.open("youtube/version").use { it.reader().readText().trim() } }.getOrDefault("")

    /** Unpacks Python and yt-dlp the first time, and after an update of Surge. Returns yt-dlp's folder. */
    private suspend fun prepare(ctx: Context): File = setup.withLock {
        ready?.takeIf { File(it, "__main__.py").exists() }?.let { return it }
        runInterruptible(Dispatchers.IO) {
            val home = home(ctx)
            home.mkdirs()
            val helper = ctx.assets.open("youtube/helper.py").use { it.readBytes() }
            File(home, "helper.py").let { if (!it.exists() || !it.readBytes().contentEquals(helper)) it.writeBytes(helper) }
            home.listFiles { f -> f.name.endsWith(".new") || f.name.endsWith(".old") }?.forEach { it.deleteRecursively() }
            if (command == null) {
                val python = python(ctx)
                if (!python.exists()) {
                    val fresh = File(home, python.name + ".new")
                    ctx.assets.open("youtube/python.zip").use { unzip(it, fresh) }
                    File(ctx.applicationInfo.nativeLibraryDir, "libpyparts.so").inputStream().use { unzip(it, fresh, add = true) }
                    home.listFiles { f -> f.name.startsWith("python-") && f != fresh }?.forEach { it.deleteRecursively() }
                    if (!fresh.renameTo(python)) throw IOException("Couldn't unpack the video reader. Is the phone's storage full?")
                }
            }
            val program = File(home, "yt-dlp")
            val bundled = bundledVersion(ctx)
            if (!File(program, "__main__.py").exists() || newer(bundled, version(ctx))) {
                val fresh = File(home, "yt-dlp.new")
                ctx.assets.open("youtube/yt-dlp").use { unzip(it, fresh) }
                swap(fresh, program)
                prefs(ctx).edit().putString("version", bundled).remove("sha").apply()
            }
            ready = program
            program
        }
    }

    /** Named after the app's install time: another APK can bring another Python. */
    private fun python(ctx: Context) = File(home(ctx), "python-" + ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString(36))

    private fun swap(fresh: File, target: File) {
        val old = File(target.path + ".old")
        old.deleteRecursively()
        if (target.exists() && !target.renameTo(old)) throw IOException("Couldn't replace the video reader")
        if (!fresh.renameTo(target)) { old.renameTo(target); throw IOException("Couldn't replace the video reader") }
        old.deleteRecursively()
    }

    /**
     * Unpacks an archive into a new folder, or with [add] next to what is there. yt-dlp's own file starts with a
     * line for the shell, which is skipped.
     */
    internal fun unzip(source: InputStream, to: File, add: Boolean = false) {
        if (!add) to.deleteRecursively()
        if (!to.isDirectory && !to.mkdirs()) throw IOException("Couldn't unpack the video reader. Is the phone's storage full?")
        val root = to.canonicalPath + File.separator
        val input = BufferedInputStream(source, 64 * 1024)
        input.mark(2)
        if (input.read() == '#'.code && input.read() == '!'.code) {
            var n = 0
            while (true) { val c = input.read(); if (c < 0 || ++n > 4096) throw IOException("Not an archive"); if (c == '\n'.code) break }
        } else input.reset()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (Thread.interrupted()) throw InterruptedException()
                val f = File(to, e.name)
                if (!f.canonicalPath.startsWith(root)) throw IOException("Unexpected file in the archive")
                if (e.isDirectory) { f.mkdirs(); continue }
                f.parentFile?.mkdirs()
                f.outputStream().use { zip.copyTo(it, 64 * 1024) }
            }
        }
    }

    private fun builder(ctx: Context, program: File): ProcessBuilder = command?.invoke(ctx, program) ?: run {
        // Android only starts programs from the folder the system installed them to, so these two live there.
        val native = ctx.applicationInfo.nativeLibraryDir
        val python = python(ctx)
        ProcessBuilder("$native/libpython.so", program.path, "--js-runtimes", "quickjs:$native/libqjs.so").apply {
            environment()["LD_LIBRARY_PATH"] = "$python/lib"
            environment()["PYTHONHOME"] = python.path
            environment()["SSL_CERT_FILE"] = "$python/cert.pem"
        }
    }

    private fun ProcessBuilder.settle(ctx: Context) = apply {
        val cache = cache(ctx)
        environment()["HOME"] = cache.path
        environment()["TMPDIR"] = cache.path
        environment()["PYTHONUTF8"] = "1"
    }

    private fun cache(ctx: Context) = File(ctx.cacheDir, "youtube").apply { mkdirs() }
    private fun always(ctx: Context) = listOf("--ignore-config", "--no-plugin-dirs", "--cache-dir", cache(ctx).path)

    private class Answer(val code: Int, val lines: List<String>, val messages: String)

    /** The helper ended before it answered. */
    private class Gone : IOException("The video reader stopped")

    /** A Python with yt-dlp loaded that answers one question after the other (see assets/youtube/helper.py). */
    private class Helper(private val process: Process) {
        private val input = DataInputStream(process.inputStream.buffered(64 * 1024))
        var asked = 0; private set
        @Volatile var since = 0L

        fun ask(args: List<String>): Answer {
            try {
                asked++
                process.outputStream.run { write((JSONArray(args).toString().replace("\n", " ") + "\n").toByteArray()); flush() }
                val head = StringBuilder()
                while (true) { val c = input.read(); if (c < 0 || head.length > 60) throw Gone(); if (c == '\n'.code) break; head.append(c.toChar()) }
                val (code, out, err) = head.split(' ').map { it.toInt() }
                fun text(n: Int) = String(ByteArray(n).also(input::readFully), Charsets.UTF_8)
                return Answer(code, text(out).removeSuffix("\n").let { if (it.isEmpty()) emptyList() else it.split('\n') }, text(err))
            } catch (_: Exception) {
                throw Gone()
            }
        }

        val alive: Boolean get() = process.isAlive

        /** The helper takes the programs it started with it. If it doesn't listen any more, the system ends it. */
        fun stop() {
            process.destroy()
            if (process.isAlive) thread(name = "yt-dlp end") { if (!runCatching { process.waitFor(1, TimeUnit.SECONDS) }.getOrDefault(false)) process.destroyForcibly() }
        }
    }

    /** Starts a helper, or returns null if [command] starts something else than yt-dlp's own folder. */
    private fun start(ctx: Context, program: File): Helper? {
        val b = builder(ctx, program).settle(ctx)
        val at = b.command().indexOf(program.path)
        if (at < 0) return null
        b.command().add(at, File(home(ctx), "helper.py").path)
        return Helper(b.redirectError(File("/dev/null")).start())
    }

    /** Gets a helper ready if none is: a link will probably be asked about in a moment. */
    fun warm(ctx: Context) {
        if (failures >= 2 || synchronized(waiting) { waiting.any { it.alive } }) return
        scope.launch {
            try {
                val program = prepare(ctx)
                // If somebody is asking already, that helper will do; and none may start while yt-dlp is being replaced.
                if (gate.tryAcquire()) try {
                    if (gate.availablePermits == 1 && synchronized(waiting) { waiting.none { it.alive } }) start(ctx, program)?.let(::rest)
                } finally { gate.release() }
            } catch (_: IOException) {
            }
        }
    }

    /** [helper] waits for the next question, but not forever: it takes some 50 MB of memory. */
    private fun rest(helper: Helper) {
        if (helper.asked >= 100 || !helper.alive) return helper.stop()
        val now = System.nanoTime()
        helper.since = now
        synchronized(waiting) { waiting.addFirst(helper) }
        scope.launch {
            delay(patience)
            if (helper.since == now && synchronized(waiting) { waiting.remove(helper) }) helper.stop()
        }
    }

    /** Ends the helpers that have nothing to do. */
    fun dismiss() = synchronized(waiting) { waiting.toList().also { waiting.clear() } }.forEach { it.stop() }

    /** Runs yt-dlp and returns the lines it printed. Throws [Failed] with its messages if there were none. */
    suspend fun run(ctx: Context, args: List<String>, timeoutMs: Long = 120_000): List<String> = gate.withPermit {
        val program = prepare(ctx)
        // Android may have ended a helper that was waiting; a new one is worth a second try.
        while (failures < 2) {
            val old = synchronized(waiting) { waiting.removeFirstOrNull() }
            val helper = old ?: runInterruptible(Dispatchers.IO) { start(ctx, program) } ?: break
            try {
                val answer = finish(timeoutMs, helper::stop) { helper.ask(always(ctx) + args) }
                failures = 0; helped++
                rest(helper)
                return@withPermit answer.result()
            } catch (e: Gone) {
                helper.stop()
                if (old == null) failures++
            } catch (e: Exception) {
                if (e !is Failed) helper.stop()
                throw e
            }
        }
        execute(ctx, program, args.map { it.replace("@quick", "visionos") }, timeoutMs)
    }

    private fun Answer.result(): List<String> {
        if (lines.isEmpty() || code != 0 && lines.all { it.isBlank() }) throw Failed(messages.ifBlank { "ERROR: yt-dlp stopped (code $code)" })
        return lines
    }

    /** Does [work], which waits for a program. Only the end of that program ends a read that waits, so [stop] has to end it. */
    internal suspend fun <T> finish(timeoutMs: Long, stop: () -> Unit, work: () -> T): T {
        val over = AtomicBoolean()
        val stopped = AtomicBoolean()
        return withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                // On a thread of its own: the one that asked may be busy.
                val stopper = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { if (!over.getAndSet(true)) { stopped.set(true); stop() } }
                }
                val result = withContext(Dispatchers.IO) {
                    try {
                        work().also { over.set(true) }
                    } catch (e: IOException) {
                        // Ended from here? The cancellation can get to this thread a little later than that.
                        if (stopped.get()) awaitCancellation()
                        throw e
                    }
                }
                stopper.cancel()
                result
            }
        } ?: throw Failed("ERROR: Timed out").also { stop() }
    }

    /** Starts yt-dlp for this one question. */
    private suspend fun execute(ctx: Context, program: File, args: List<String>, timeoutMs: Long): List<String> {
        val process = runInterruptible(Dispatchers.IO) { builder(ctx, program).settle(ctx).apply { command().addAll(always(ctx) + args) }.start() }
        val messages = StringBuffer()
        try {
            process.outputStream.close()
            val reader = thread(name = "yt-dlp messages") {
                runCatching { process.errorStream.bufferedReader().forEachLine { if (messages.length < 64 * 1024) messages.append(it).append('\n') } }
            }
            return finish(timeoutMs, process::destroy) {
                val lines = process.inputStream.bufferedReader().readLines()
                val code = process.waitFor()
                reader.join(2000)
                Answer(code, lines, messages.toString())
            }.result()
        } finally {
            process.destroy()
            if (!runCatching { process.waitFor(50, TimeUnit.MILLISECONDS) }.getOrDefault(true)) process.destroyForcibly()
        }
    }

    enum class Update { NEW, CURRENT }

    /** When the last look for a new release was. */
    fun checkedAt(ctx: Context): Long = prefs(ctx).getLong("checked", 0)

    /**
     * Gets the newest release if there is one. It is only used once its checksum is right and it has shown that it
     * runs with the Python in Surge; otherwise the present one stays.
     */
    suspend fun update(ctx: Context): Update = updating.withLock {
        val program = prepare(ctx)
        val sums = runInterruptible(Dispatchers.IO) { Http.fetchText(RequestSpec("$releases/SHA2-256SUMS"), 15_000).first }
        val sha = sums.lineSequence().map { it.trim().split(Regex("\\s+")) }.firstOrNull { it.size == 2 && it[1].trimStart('*') == "yt-dlp" }?.get(0)?.lowercase()
            ?.takeIf { it.length == 64 } ?: throw IOException("Couldn't read yt-dlp's list of releases")
        val now = System.currentTimeMillis()
        if (sha == (prefs(ctx).getString("sha", null) ?: bundledSha(ctx).takeIf { version(ctx) == bundledVersion(ctx) })) {
            prefs(ctx).edit().putLong("checked", now).apply()
            return Update.CURRENT
        }
        val fresh = File(home(ctx), "update.new")
        try {
            runInterruptible(Dispatchers.IO) {
                val bytes = Http.fetchBytes(RequestSpec("$releases/yt-dlp"), 40 shl 20)
                val got = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                if (got != sha) throw IOException("The new yt-dlp arrived damaged")
                unzip(bytes.inputStream(), fresh)
            }
            val version = execute(ctx, fresh, listOf("--version"), 120_000).first().trim()
            if (!Regex("\\d{4}\\.\\d{2}\\.\\d{2}[\\d.]*").matches(version)) throw IOException("The new yt-dlp doesn't run")
            if (newer(version, version(ctx))) {
                // Runs that are going on read parts of the program as they need them: let them end first.
                gate.withPermit { gate.withPermit { dismiss(); runInterruptible(Dispatchers.IO) { swap(fresh, program) }; failures = 0 } }
                prefs(ctx).edit().putString("version", version).putString("sha", sha).putLong("checked", now).apply()
                return Update.NEW
            }
            prefs(ctx).edit().putLong("checked", now).apply()
            return Update.CURRENT
        } finally {
            fresh.deleteRecursively()
        }
    }

    private fun bundledSha(ctx: Context): String = runCatching { ctx.assets.open("youtube/sha256").use { it.reader().readText().trim() } }.getOrDefault("")

    /** Compares release dates like "2026.12.12" or "2026.12.12.1". */
    internal fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d > 0
        }
        return false
    }

    /** Forgets everything unpacked in memory, for tests. */
    internal fun forget() { dismiss(); ready = null; failures = 0; helped = 0 }
}
