package com.surge.dm.engine

import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * New versions of Surge itself. Every release on GitHub carries a small file, updates.json, that says which version
 * is the newest and what its apk must look like (size and SHA-256). Surge asks for it once a day, fetches the apk in
 * the background, and shows when it is ready. Nothing is installed without a tap, and Android itself only accepts an
 * apk that is signed with the same key as the Surge that is running.
 */
object Updates {
    /** Surge's own page. */
    const val PAGE = "https://github.com/dilshan21jan2k/Surge"
    private const val NEWS = "$PAGE/releases/latest/download/updates.json"
    private const val DAY = 24 * 3_600_000L
    /** No version of Surge is bigger than this. */
    private const val MOST = 600L shl 20
    /** After "Later", the home page says nothing about it for so long. */
    private const val LATER = 3 * DAY
    /** Allowing Surge to install something shouldn't take longer than this; after that, the user is asked again. */
    private const val ALLOWING = 10 * 60_000L

    /** A version that can be installed. */
    data class News(val version: String, val url: String, val size: Long, val sha: String, val notes: List<String>)

    sealed interface State {
        /** Nothing known yet, or nothing new. */
        data object None : State
        data object Looking : State
        data class Found(val news: News) : State
        /** [asked]: the user wanted it now, and likes to see how far it is. */
        data class Loading(val news: News, val share: Float, val asked: Boolean) : State
        data class Ready(val news: News) : State
        /** Android has it, and is about to close Surge. */
        data class Installing(val news: News) : State
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state

    /** Android wants to ask the user itself: its question, for the screen to open. */
    private val _question = MutableStateFlow<Intent?>(null)
    val question: StateFlow<Intent?> = _question

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val looking = Mutex()
    private var work: Job? = null
    private lateinit var app: Context

    /** Tests have a site and an installer of their own. */
    @VisibleForTesting internal var from = NEWS
    @VisibleForTesting internal var allowed = "$PAGE/releases/download/"
    @VisibleForTesting internal var current: () -> String = { CrashLog.version(app) }
    @VisibleForTesting internal var start: (File) -> Unit = { ApkInstaller.start(app, it) }
    @VisibleForTesting internal var mayInstall: () -> Boolean = { ApkInstaller.allowed(app) }
    @VisibleForTesting internal var patienceMs = 5 * 60_000L
    @VisibleForTesting internal var pauseMs = 5_000L
    /** Off in tests: they don't ask GitHub. */
    @VisibleForTesting internal var byItself = true

    private fun prefs() = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun folder() = File(app.noBackupFilesDir, "update")
    private fun file(n: News) = File(folder(), "Surge-${n.version}.apk")

    /** When Surge last heard from GitHub. */
    val lookedAt: Long get() = prefs().getLong("looked", 0)

    /** What is new in the version that is running, if it is known. */
    fun notesOfThis(): List<String> = saved()?.takeIf { it.version == current() }?.notes.orEmpty()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val known = saved()?.takeIf { newer(it.version, current()) }
        // Files that were installed, or that a newer version took the place of.
        folder().listFiles()?.forEach { f -> if (known == null || !f.name.startsWith(file(known).name)) f.delete() }
        _state.value = if (known == null) State.None else if (file(known).length() == known.size) State.Ready(known) else State.Found(known)
    }

    /** Looks now and then for as long as Surge runs, and as soon as there is a connection, or a better one. */
    fun watch(): Job? = if (!byItself) null else scope.launch {
        launch { while (true) { delay(30 * 60_000L); routine() } }
        combine(NetworkMonitor.online, NetworkMonitor.metered, ::Pair).collectLatest { (online, _) ->
            if (online) { delay(pauseMs); routine() }
        }
    }

    /** Surge came to the front. */
    fun onShown() {
        if (!::app.isInitialized) return
        Notifier.clearUpdated(app)
        scope.launch {
            // Back from Android's settings, where the user allowed Surge to install its update: that is what they were about to do.
            val wanted = System.currentTimeMillis() - prefs().getLong("wanted", 0) in 0..ALLOWING
            if (prefs().contains("wanted")) prefs().edit().remove("wanted").apply()
            if (wanted && mayInstall()) install()
            if (byItself) { delay(2_000); routine() }
        }
    }

    private suspend fun routine() {
        if (due()) try { look() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        // Found earlier, but not fetched: that was on mobile data, or the connection got lost.
        if (state.value is State.Found && Prefs.autoUpdate.value && NetworkMonitor.online.value && !NetworkMonitor.metered.value) load()
    }

    @VisibleForTesting internal fun due() = NetworkMonitor.online.value && System.currentTimeMillis() - lookedAt !in 0 until DAY

    /** Asks GitHub. Returns whether there is something newer; throws if that couldn't be found out. */
    suspend fun look(): Boolean = looking.withLock {
        val before = state.value
        if (before is State.Loading || before is State.Installing) return true
        if (before !is State.Ready) _state.value = State.Looking
        try {
            val news = read(runInterruptible(Dispatchers.IO) { Http.fetchText(RequestSpec(from), 15_000).first })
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

    /** Fetches the version that was found. What is there of it already isn't fetched again. [asked]: by a tap of the user. */
    @Synchronized fun load(asked: Boolean = false) {
        val news = (state.value as? State.Found)?.news ?: return
        work?.cancel()
        _state.value = State.Loading(news, 0f, asked)
        work = scope.launch {
            var tries = 0
            while (true) {
                try { fetch(news, asked); _state.value = State.Ready(news); break }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (++tries >= 4) { _state.value = State.Found(news); break }
                    delay(tries * pauseMs)
                }
            }
        }
    }

    private suspend fun fetch(news: News, asked: Boolean) {
        val whole = file(news)
        if (whole.length() == news.size && sha(whole) == news.sha) return
        folder().mkdirs()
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
                            val r = input.read(buf)
                            if (r < 0) break
                            at += r
                            if (at > news.size) { f.setLength(0); throw IOException("The update is bigger than it should be") }
                            f.write(buf, 0, r)
                            _state.value = State.Loading(news, at.toFloat() / news.size, asked)
                        }
                    }
                    if (at < news.size) throw IOException("The connection was lost")
                    runCatching { f.fd.sync() }
                }
            } finally { c.disconnect() }
        }
        if (sha(part) != news.sha) { part.delete(); throw IOException("The update arrived damaged") }
        if (!part.renameTo(whole)) throw IOException("Couldn't save the update")
    }

    /** Whether Android lets Surge install its updates. The user allows that once, in Android's settings. */
    fun allowedToInstall(): Boolean = mayInstall()

    /** Where the user allows it. Afterwards the update goes on by itself (see [onShown]); Android may close Surge when that is allowed. */
    fun askToAllow(): Intent {
        prefs().edit().putLong("wanted", System.currentTimeMillis()).commit()
        return ApkInstaller.permission(app)
    }

    /**
     * Hands the new version to Android, which closes Surge, puts the new version in its place and starts it for a
     * moment in the background: what was downloading goes on then (see [goOn]). False: it couldn't be started.
     */
    suspend fun install(): Boolean = withContext(Dispatchers.IO) {
        val news = synchronized(this@Updates) {
            val n = (state.value as? State.Ready)?.news ?: return@withContext false
            _state.value = State.Installing(n)
            n
        }
        val f = file(news)
        // Looked at once more: it may have been lying there for days.
        if (f.length() != news.size || sha(f) != news.sha) { f.delete(); _state.value = State.Found(news); return@withContext false }
        val running = DownloadStore.items.value.filter { it.status.isActive }.joinToString(",") { "${it.id}" }
        prefs().edit().putString("installing", news.version).putString("running", running).commit()
        DownloadStore.flush()
        try { start(f) } catch (_: Exception) { failed(null); return@withContext false }
        // If nothing came of it, it can be tried again.
        scope.launch { delay(patienceMs); if (state.value == State.Installing(news)) _state.value = State.Ready(news) }
        true
    }

    /** Android asks the user first, with a window of its own. */
    fun ask(window: Intent) { _question.value = window }
    fun asked() { _question.value = null }

    /** Android didn't install it. [damaged]: this file won't ever do. Null: it never came that far. */
    fun failed(damaged: Boolean?) {
        prefs().edit().remove("installing").remove("running").apply()
        val news = (state.value as? State.Installing)?.news ?: return
        if (damaged == true) file(news).delete()
        _state.value = if (damaged == true) State.Found(news) else State.Ready(news)
    }

    /** Whether the version that runs now was just installed by Surge itself. True only until [goOn]. */
    private fun arrived() = prefs().getString("installing", null).let { it != null && it == current() }

    /**
     * Surge starts for the first time after it has updated itself: what was running before goes on, also where Android
     * reports the update as if the user had stopped Surge. Returns whether that was so.
     */
    fun goOn(): Boolean {
        val arrived = arrived()
        if (arrived) {
            prefs().getString("running", null)?.split(',')?.mapNotNull { it.toLongOrNull() }
                ?.filter { DownloadStore.get(it)?.status == com.surge.dm.data.Status.PAUSED }
                ?.forEach { DownloadEngine.resume(it, now = false) }
            prefs().edit().putString("arrived", current()).apply()
        }
        if (prefs().contains("installing")) prefs().edit().remove("installing").remove("running").apply()
        return arrived
    }

    /** Once after an update that Surge has installed: the version it has now. */
    fun news(): String? = prefs().getString("arrived", null)?.also { prefs().edit().remove("arrived").apply() }?.takeIf { it == current() }

    /** "Later": the home page leaves it at that for a few days. It stays in the settings. */
    fun later(news: News) { Prefs.updateLater.set(news.version); Prefs.updateLaterAt.set(System.currentTimeMillis()) }
    fun putOff(version: String, at: Long, news: News) = version == news.version && System.currentTimeMillis() - at in 0 until LATER

    private fun keep(n: News) {
        val o = JSONObject().put("version", n.version).put("url", n.url).put("size", n.size).put("sha256", n.sha).put("notes", JSONArray(n.notes))
        prefs().edit().putString("news", JSONObject().put("android", o).toString()).apply()
    }
    private fun saved(): News? = prefs().getString("news", null)?.let { runCatching { read(it) }.getOrNull() }

    /** What updates.json says about Android; null if there is nothing for it. Anything that isn't as it should be is an error. */
    @VisibleForTesting internal fun read(text: String): News? {
        val o = JSONObject(text).optJSONObject("android") ?: return null
        val version = o.getString("version"); val url = o.getString("url"); val size = o.getLong("size"); val sha = o.getString("sha256").lowercase()
        if (!Regex("\\d{1,4}(\\.\\d{1,5}){1,3}").matches(version)) throw IOException("Not a version: $version")
        // Updates come from Surge's own page and from nowhere else.
        if (!url.startsWith(allowed) || ".." in url || '@' in url) throw IOException("The update isn't on Surge's page")
        if (size !in 1..MOST || !Regex("[0-9a-f]{64}").matches(sha)) throw IOException("The update isn't described properly")
        val notes = o.optJSONArray("notes")
        return News(version, url, size, sha, List(notes?.length() ?: 0) { notes!!.getString(it).trim() }.filter { it.isNotEmpty() }.take(30))
    }

    @VisibleForTesting internal fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d > 0
        }
        return false
    }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        f.inputStream().use { while (true) { val r = it.read(buf); if (r < 0) break; d.update(buf, 0, r) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    @VisibleForTesting internal fun setForTests(s: State) { _state.value = s }
    @VisibleForTesting internal fun resetForTests() {
        work?.cancel(); work = null
        _state.value = State.None; _question.value = null
        prefs().edit().clear().commit(); folder().deleteRecursively()
        from = NEWS; allowed = "$PAGE/releases/download/"; patienceMs = 5 * 60_000; pauseMs = 5_000
        current = { CrashLog.version(app) }; start = { ApkInstaller.start(app, it) }; mayInstall = { ApkInstaller.allowed(app) }
    }
}
