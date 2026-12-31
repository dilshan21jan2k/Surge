package com.surge.dm.engine

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.platform.Context
import com.surge.dm.platform.VisibleForTesting
import com.surge.dm.platform.moveTo
import com.surge.dm.util.CrashLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * New versions of Surge itself. Every release on GitHub carries a small file, updates.json, that says which version
 * is the newest and what its installer must look like (size and SHA-256). Surge asks for it once a day, fetches the
 * installer in the background, and tells the user when it is ready. Nothing is installed without a click.
 */
object Updates {
    /** Surge's own page. */
    const val PAGE = "https://github.com/dilshan21jan2k/Surge"
    private const val NEWS = "$PAGE/releases/latest/download/updates.json"
    private const val DAY = 24 * 3_600_000L
    /** No installer of Surge is bigger than this. */
    private const val MOST = 600L shl 20

    /** A version that can be installed. */
    data class News(val version: String, val url: String, val size: Long, val sha: String, val notes: List<String>)

    sealed interface State {
        /** Nothing known yet, or nothing new. */
        data object None : State
        data object Looking : State
        data class Found(val news: News) : State
        data class Loading(val news: News, val share: Float) : State
        data class Ready(val news: News) : State
        /** The installer was started and is about to close Surge. */
        data class Installing(val news: News) : State
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null
    private lateinit var app: Context

    /** Tests have a site and an installer of their own. */
    @VisibleForTesting internal var from = NEWS
    @VisibleForTesting internal var allowed = "$PAGE/releases/download/"
    @VisibleForTesting internal var current: () -> String = CrashLog::version
    @VisibleForTesting internal var system = "windows"
    @VisibleForTesting internal var start: (File) -> Unit = { ProcessBuilder(it.path, "/S", "/UPDATE").directory(it.parentFile).start() }
    @VisibleForTesting internal var patienceMs = 90_000L
    @VisibleForTesting internal var firstLookMs = 20_000L

    private fun prefs() = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun folder() = File(app.cacheDir, "update")
    private fun file(n: News) = File(folder(), "SurgeSetup-${n.version}.exe")

    /** When Surge last heard from GitHub. */
    val lookedAt: Long get() = prefs().getLong("looked", 0)

    /** What is new in the version that is running, if it is known. */
    fun notesOfThis(): List<String> = saved()?.takeIf { it.version == current() }?.notes.orEmpty()

    /** The version that ran before this one, once after an update. */
    fun justUpdated(): Boolean {
        val before = prefs().getString("ran", null)
        if (before == current()) return false
        prefs().edit().putString("ran", current()).apply()
        return before != null && newer(current(), before)
    }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val known = saved()
        val waits = known?.takeIf { newer(it.version, current()) && file(it).length() == it.size }
        // Installers that were used, or that a newer one took the place of.
        folder().listFiles()?.forEach { f -> if (known == null || !newer(known.version, current()) || !f.name.startsWith(file(known).name)) f.delete() }
        _state.value = if (waits != null) State.Ready(waits) else if (known != null && newer(known.version, current())) State.Found(known) else State.None
    }

    /** Looks now and then for as long as Surge runs. */
    fun watch() {
        scope.launch {
            delay(firstLookMs)
            while (true) {
                if (due()) try { look() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                // Found earlier, but not fetched: the connection was metered, or got lost.
                if (state.value is State.Found && Prefs.autoUpdate.value && NetworkMonitor.online.value && !NetworkMonitor.metered.value) load()
                delay(30 * 60_000L)
            }
        }
    }

    private fun due() = NetworkMonitor.online.value && state.value.let { it is State.None || it is State.Found || it is State.Ready } && System.currentTimeMillis() - lookedAt !in 0 until DAY

    private val looking = Mutex()

    /** Asks GitHub. Returns whether there is something newer; throws if that couldn't be found out. [atLeastMs]: how long it is seen to look, when somebody watches. */
    suspend fun look(atLeastMs: Long = 0): Boolean = looking.withLock {
        val before = state.value
        if (before is State.Loading || before is State.Installing) return true
        if (before !is State.Ready) _state.value = State.Looking
        val began = System.nanoTime()
        try {
            // Never on the thread that asks: that is the one that draws the window.
            val answer = runCatching { read(runInterruptible(Dispatchers.IO) { Http.fetchText(RequestSpec(from), 15_000).first }) }
            answer.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            delay(atLeastMs - (System.nanoTime() - began) / 1_000_000)
            val news = answer.getOrThrow()
            prefs().edit().putLong("looked", System.currentTimeMillis()).apply()
            if (news != null) keep(news)
            if (news == null || !newer(news.version, current())) { _state.value = State.None; return false }
            if (before is State.Ready && before.news == news) return true
            _state.value = State.Found(news)
            if (Prefs.autoUpdate.value && !NetworkMonitor.metered.value) load()
            return true
        } catch (e: Exception) {
            if (state.value is State.Looking) _state.value = before.takeIf { it is State.Found } ?: State.None
            throw e
        }
    }

    /** Fetches the installer that was found. What is there of it already isn't fetched again. */
    @Synchronized fun load() {
        val news = (state.value as? State.Found)?.news ?: return
        if (work?.isActive == true) return
        _state.value = State.Loading(news, 0f)
        work = scope.launch {
            var tries = 0
            while (true) {
                try { fetch(news); _state.value = State.Ready(news); break }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (++tries >= 4) { _state.value = State.Found(news); break }
                    delay(tries * 5_000L)
                }
            }
        }
    }

    private suspend fun fetch(news: News) {
        val whole = file(news)
        if (whole.length() == news.size && sha(whole) == news.sha) return
        whole.parentFile.mkdirs()
        val part = File(whole.path + ".part")
        if (part.length() > news.size) part.delete()
        if (part.length() < news.size) {
            val have = part.length()
            val c = Http.open(RequestSpec(news.url), if (have > 0) "bytes=$have-" else null)
            try {
                Http.checkResponse(c)
                val goesOn = have > 0 && c.responseCode == 206
                if (goesOn) Http.checkContinues(c, have, news.size)
                RandomAccessFile(part, "rw").use { f ->
                    if (goesOn) f.seek(have) else f.setLength(0)
                    var at = if (goesOn) have else 0L
                    val buf = ByteArray(128 * 1024)
                    c.inputStream.use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val r = input.read(buf); if (r < 0) break
                            at += r
                            if (at > news.size) throw IOException("The update is bigger than it should be")
                            f.write(buf, 0, r)
                            _state.value = State.Loading(news, at.toFloat() / news.size)
                        }
                    }
                    if (at < news.size) throw IOException("The connection was lost")
                    runCatching { f.fd.sync() }
                }
            } finally { c.disconnect() }
        }
        if (sha(part) != news.sha) { part.delete(); throw IOException("The update arrived damaged") }
        if (!part.moveTo(whole)) throw IOException("Couldn't save the update")
    }

    /** Starts the installer. It closes Surge, puts the new version in its place and opens it again. False: it couldn't be started. */
    fun install(): Boolean {
        val news = (state.value as? State.Ready)?.news ?: return false
        val f = file(news)
        // Looked at once more: it may have been lying there for days.
        if (f.length() != news.size || sha(f) != news.sha) { f.delete(); _state.value = State.Found(news); return false }
        // These go on by themselves in the new version, even if Surge usually waits for a planned time.
        prefs().edit().putString("running", DownloadStore.items.value.filter { it.status.isActive }.joinToString(",") { "${it.id}" }).apply()
        _state.value = State.Installing(news)
        try { start(f) } catch (_: Exception) { _state.value = State.Ready(news); return false }
        // If nothing came of it (a virus scanner can say no), the update can be tried again.
        scope.launch { delay(patienceMs); if (state.value is State.Installing) _state.value = State.Ready(news) }
        return true
    }

    /** After the update: goes on with what was running before it. */
    fun goOn() {
        val ids = prefs().getString("running", null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        prefs().edit().remove("running").apply()
        val held = DownloadEngine.held().map { it.id }.toSet()
        ids.filter { it in held }.forEach { DownloadEngine.resume(it, now = false) }
    }

    private fun keep(n: News) = prefs().edit().putString("news", JSONObject().put(system, JSONObject().put("version", n.version).put("url", n.url).put("size", n.size).put("sha256", n.sha).put("notes", n.notes)).toString()).apply()
    private fun saved(): News? = prefs().getString("news", null)?.let { runCatching { read(it) }.getOrNull() }

    /** What updates.json says about this system; null if there is nothing for it. Anything that isn't as it should be is an error. */
    @VisibleForTesting internal fun read(text: String): News? {
        val o = JSONObject(text).optJSONObject(system) ?: return null
        val version = o.getString("version"); val url = o.getString("url"); val size = o.getLong("size"); val sha = o.getString("sha256").lowercase()
        if (!Regex("\\d{1,4}(\\.\\d{1,5}){1,3}").matches(version)) throw IOException("Not a version: $version")
        // Installers come from Surge's own page and from nowhere else.
        if (!url.startsWith(allowed) || ".." in url || '@' in url) throw IOException("The update isn't on Surge's page")
        if (size !in 1..MOST || !Regex("[0-9a-f]{64}").matches(sha)) throw IOException("The update isn't described properly")
        val notes = o.optJSONArray("notes")
        return News(version, url, size, sha, List(notes?.length() ?: 0) { notes!!.getString(it).trim() }.filter { it.isNotEmpty() }.take(30))
    }

    @VisibleForTesting internal fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 }); if (d != 0) return d > 0 }
        return false
    }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(256 * 1024)
        f.inputStream().use { while (true) { val r = it.read(buf); if (r < 0) break; d.update(buf, 0, r) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    @VisibleForTesting internal fun setForTests(s: State) { _state.value = s }
    @VisibleForTesting internal fun resetForTests() {
        work?.cancel(); work = null; _state.value = State.None
        from = NEWS; allowed = "$PAGE/releases/download/"; current = CrashLog::version; patienceMs = 90_000
        start = { ProcessBuilder(it.path, "/S", "/UPDATE").directory(it.parentFile).start() }
    }
}
