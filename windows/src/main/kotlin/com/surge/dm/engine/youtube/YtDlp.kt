package com.surge.dm.engine.youtube

import com.surge.dm.platform.moveTo
import com.surge.dm.platform.Context
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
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
 * Starting Python and yt-dlp takes longer than most questions, so a [Helper] is kept waiting with both loaded.
 */
internal object YtDlp {
    /** What yt-dlp said when it couldn't do its work. */
    class Failed(val output: String) : IOException(output.lineSequence().lastOrNull { it.startsWith("ERROR") } ?: output.lineSequence().lastOrNull { it.isNotBlank() } ?: "yt-dlp stopped")

    private const val RELEASES = "https://github.com/yt-dlp/yt-dlp/releases/latest/download"
    /** Where new releases come from. Tests use their own server. */
    internal var releases = RELEASES
    /** Starts yt-dlp from [folder]. Tests use the computer's own Python. */
    internal var command: ((Context, File) -> ProcessBuilder)? = null
    /** Starts Python with yt-dlp's [Helper]. Tests that have a yt-dlp of their own do without it. */
    internal var helper: ((File, File) -> ProcessBuilder)? = { script, program -> python().apply { command().addAll(listOf(script.path, program.path)) } }

    private val setup = Mutex()
    private val updating = Mutex()
    /** Each run needs some 60 MB of memory. */
    private val gate = Semaphore(2)
    @Volatile private var ready: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Helpers without work. Whoever holds a permit of [gate] may take one. */
    private val waiting = ArrayDeque<Helper>()
    private val helpers: MutableSet<Helper> = ConcurrentHashMap.newKeySet()
    @Volatile private var broken = 0
    @Volatile private var closed = false
    private val warming = AtomicBoolean()
    /** How long a helper waits for the next question before it is let go. */
    internal var patienceMs = 10 * 60_000L

    private fun home(ctx: Context) = File(ctx.noBackupFilesDir, "youtube")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("youtube", Context.MODE_PRIVATE)

    /** Release in use, like "2026.12.12"; the one that came with Surge if none was unpacked yet. */
    fun version(ctx: Context): String = prefs(ctx).getString("version", null) ?: bundledVersion(ctx)

    val unpacked: Boolean get() = ready != null

    private fun bundledVersion(ctx: Context): String = runCatching { ctx.assets.open("youtube/version").use { it.reader().readText().trim() } }.getOrDefault("")

    /** Unpacks yt-dlp the first time, and after an update of Surge. Returns yt-dlp's folder. */
    private suspend fun prepare(ctx: Context): File = setup.withLock {
        ready?.takeIf { File(it, "__main__.py").exists() }?.let { return it }
        runInterruptible(Dispatchers.IO) {
            val home = home(ctx)
            home.mkdirs()
            home.listFiles { f -> f.name.endsWith(".new") || f.name.endsWith(".old") }?.forEach { it.deleteRecursively() }
            val program = File(home, "yt-dlp")
            val bundled = bundledVersion(ctx)
            if (!File(program, "__main__.py").exists() || newer(bundled, version(ctx))) {
                val fresh = File(home, "yt-dlp.new")
                ctx.assets.open("youtube/yt-dlp").use { unzip(it, fresh) }
                swap(fresh, program)
                prefs(ctx).edit().putString("version", bundled).remove("sha").apply()
                forgetPuzzles(ctx)
            }
            val script = YtDlp::class.java.getResource("/youtube/helper.py")!!.readBytes()
            File(home, "helper.py").let { if (!it.exists() || !it.readBytes().contentEquals(script)) it.writeBytes(script) }
            oldPuzzles(ctx)
            ready = program
            program
        }
    }

    private fun swap(fresh: File, target: File) {
        val old = File(target.path + ".old")
        old.deleteRecursively()
        if (target.exists() && !target.moveTo(old)) throw IOException("Couldn't replace the video reader")
        if (!fresh.moveTo(target)) { old.moveTo(target); throw IOException("Couldn't replace the video reader") }
        old.deleteRecursively()
    }

    /**
     * Unpacks an archive into a new folder, or with [add] next to what is there. yt-dlp's own file starts with a
     * line for the shell, which is skipped.
     */
    internal fun unzip(source: InputStream, to: File, add: Boolean = false) {
        if (!add) to.deleteRecursively()
        if (!to.isDirectory && !to.mkdirs()) throw IOException("Couldn't unpack the video reader. Is the disk full?")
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

    // Python and QuickJS come with Surge, in a folder of their own.
    private val tools: File? get() = System.getProperty("surge.tools")?.let(::File)
    private fun python() = tools?.let { ProcessBuilder(File(it, "python/python.exe").path, "-I", "-X", "utf8") } ?: ProcessBuilder("python3", "-I", "-X", "utf8")
    private fun builder(ctx: Context, program: File): ProcessBuilder = command?.invoke(ctx, program) ?: python().apply { command().add(program.path); command().addAll(puzzler()) }
    /** What solves the puzzles. */
    private fun puzzler(): List<String> = tools?.let { listOf("--js-runtimes", "quickjs:" + File(it, "qjs.exe").path) }.orEmpty()

    private fun cache(ctx: Context) = File(ctx.cacheDir, "youtube").apply { mkdirs() }
    private fun usual(ctx: Context) = listOf("--ignore-config", "--no-plugin-dirs", "--cache-dir", cache(ctx).path)
    private fun ProcessBuilder.settle(ctx: Context) = apply {
        val cache = cache(ctx)
        environment()["HOME"] = cache.path
        environment()["TMPDIR"] = cache.path; environment()["TEMP"] = cache.path; environment()["TMP"] = cache.path
        // Settings of a Python the user has installed are not for this one.
        environment().keys.removeAll { it.startsWith("PYTHON", true) }
        environment()["PYTHONUTF8"] = "1"
    }

    /**
     * Runs yt-dlp and returns the lines it printed. Throws [Failed] with its messages if there were none. With [keep],
     * open connections and cookies are kept for the next question of the same kind.
     */
    suspend fun run(ctx: Context, args: List<String>, timeoutMs: Long = 120_000, keep: Boolean = false, onLine: (String) -> Unit = {}): List<String> = gate.withPermit {
        val program = prepare(ctx)
        if (canHelp) try {
            return@withPermit ask(ctx, program, args, timeoutMs, keep, onLine)
        } catch (_: Broken) {
            broken++ // then the slow way
        }
        execute(ctx, program, args, timeoutMs, onLine)
    }

    // ── The helper ──

    private val canHelp get() = command == null && helper != null && broken < 3 && !closed

    /** Python with yt-dlp loaded, waiting for questions (resources/youtube/helper.py). */
    private class Helper(val process: Process) {
        val questions = process.outputStream.bufferedWriter()
        val answers = process.inputStream.bufferedReader()
        @Volatile var since = System.nanoTime()
    }
    /** The helper ended without an answer. That says nothing about the question. */
    private class Broken : Exception()

    private fun hire(ctx: Context, program: File): Helper {
        val process = try { helper!!(File(home(ctx), "helper.py"), program).settle(ctx).redirectError(ProcessBuilder.Redirect.DISCARD).start() } catch (_: IOException) { throw Broken() }
        return Helper(process).also { helpers += it; if (closed) dismiss(it) }
    }

    private fun dismiss(h: Helper) {
        helpers -= h
        runCatching { h.process.descendants().forEach { it.destroy() } } // a puzzle being solved
        h.process.destroy()
        runCatching { h.questions.close() }
    }

    /** Gets a helper ready, if none is waiting: a link will probably be asked about soon. Asks nobody anything. */
    fun warm(ctx: Context) {
        if (!canHelp || synchronized(waiting) { waiting.isNotEmpty() } || !warming.compareAndSet(false, true)) return
        scope.launch {
            try {
                // Not next to questions that are being asked: their helper waits here afterwards.
                if (gate.tryAcquire()) try { if (synchronized(waiting) { waiting.isEmpty() } && helpers.isEmpty()) rest(hire(ctx, prepare(ctx))) } finally { gate.release() }
            } catch (c: CancellationException) { throw c } catch (_: Exception) { } finally { warming.set(false) }
        }
    }

    private fun rest(h: Helper) {
        h.since = System.nanoTime()
        synchronized(waiting) { if (closed) dismiss(h) else waiting.addLast(h) }
        scope.launch {
            delay(patienceMs)
            if (System.nanoTime() - h.since >= patienceMs * 1_000_000 && synchronized(waiting) { waiting.remove(h) }) dismiss(h)
        }
    }

    /** Lets all helpers go that have no work. */
    private fun dismissAll() = synchronized(waiting) { waiting.toList().also { waiting.clear() } }.onEach(::dismiss)

    /** Surge is ending. */
    fun close() {
        closed = true
        helpers.toList().forEach(::dismiss)
    }

    private suspend fun ask(ctx: Context, program: File, args: List<String>, timeoutMs: Long, keep: Boolean, onLine: (String) -> Unit): List<String> {
        val h = generateSequence { synchronized(waiting) { waiting.removeLastOrNull() } }.firstOrNull { it.process.isAlive.also { ok -> if (!ok) dismiss(it) } } ?: hire(ctx, program)
        val messages = StringBuilder()
        val lines = ArrayList<String>()
        var done = false
        try {
            val code = withTimeoutOrNull(timeoutMs) {
                coroutineScope {
                    // Only the end of the program ends a read that waits, so stopping this question stops the helper.
                    val stopper = launch { try { awaitCancellation() } finally { if (!done) dismiss(h) } }
                    val code = withContext(Dispatchers.IO) {
                        try {
                            h.questions.write(JSONObject().put("args", JSONArray(usual(ctx) + puzzler() + args)).put("keep", keep).toString() + "\n")
                            h.questions.flush()
                            while (true) {
                                val o = JSONObject(h.answers.readLine() ?: throw Broken())
                                if (o.has("end")) { done = true; return@withContext o.getInt("end") }
                                if (o.has("o")) o.getString("o").let { lines += it; onLine(it) }
                                else if (o.has("e") && messages.length < 64 * 1024) messages.append(o.getString("e")).append('\n')
                            }
                            @Suppress("UNREACHABLE_CODE") 0
                        } catch (e: Exception) {
                            ensureActive()
                            throw if (e is IOException || e is JSONException) Broken() else e
                        }
                    }
                    stopper.cancel()
                    code
                }
            } ?: throw Failed("ERROR: Timed out")
            if (lines.isEmpty() || code != 0 && lines.all { it.isBlank() }) throw Failed(messages.toString().ifBlank { "ERROR: yt-dlp stopped (code $code)" })
            return lines
        } finally {
            if (done) rest(h) else { dismiss(h); if (!h.process.waitFor(50, TimeUnit.MILLISECONDS)) h.process.destroyForcibly() }
        }
    }

    /** Answers to the puzzle in YouTube's player that were kept. A new yt-dlp makes its own. */
    fun forgetPuzzles(ctx: Context) { File(cache(ctx), "challenge-solver").deleteRecursively() }

    /** Each player brings a new puzzle every few days, and each is some 4 MB. */
    private fun oldPuzzles(ctx: Context) {
        val old = System.currentTimeMillis() - 10 * 24 * 3600_000L
        File(cache(ctx), "challenge-solver").listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }

    private suspend fun execute(ctx: Context, program: File, args: List<String>, timeoutMs: Long, onLine: (String) -> Unit): List<String> {
        val process = builder(ctx, program).settle(ctx).apply { command().addAll(usual(ctx)); command().addAll(args) }.start()
        val messages = StringBuffer()
        val lines = ArrayList<String>()
        try {
            process.outputStream.close()
            val reader = thread(name = "yt-dlp messages") {
                runCatching { process.errorStream.bufferedReader().forEachLine { if (messages.length < 64 * 1024) messages.append(it).append('\n') } }
            }
            val code = withTimeoutOrNull(timeoutMs) {
                coroutineScope {
                    // Only the end of the program ends a read that waits, so stopping this run stops the program.
                    val stopper = launch { try { awaitCancellation() } finally { process.destroy() } }
                    val code = withContext(Dispatchers.IO) {
                        try {
                            process.inputStream.bufferedReader().forEachLine { lines += it; onLine(it) }
                        } catch (e: IOException) {
                            ensureActive()
                            throw e
                        }
                        process.waitFor()
                    }
                    stopper.cancel()
                    code
                }
            } ?: throw Failed("ERROR: Timed out")
            reader.join(2000)
            if (lines.isEmpty() || code != 0 && lines.all { it.isBlank() }) throw Failed(messages.toString().ifBlank { "ERROR: yt-dlp stopped (code $code)" })
            return lines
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
            val version = execute(ctx, fresh, listOf("--version"), 120_000) {}.first().trim()
            if (!Regex("\\d{4}\\.\\d{2}\\.\\d{2}[\\d.]*").matches(version)) throw IOException("The new yt-dlp doesn't run")
            if (newer(version, version(ctx))) {
                // Runs that are going on read parts of the program as they need them: let them end first.
                gate.withPermit { gate.withPermit {
                    runInterruptible(Dispatchers.IO) { dismissAll().forEach { it.process.waitFor(3, TimeUnit.SECONDS) }; swap(fresh, program); forgetPuzzles(ctx) }
                } }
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
    internal fun forget() { dismissAll(); ready = null; broken = 0; closed = false }
    /** The programs that are there now, for tests. */
    internal val staff: List<Process> get() = helpers.map { it.process }
}
