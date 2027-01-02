package com.surge.dm.engine

import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.platform.Context
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.LinkException
import com.surge.dm.util.normalizeMagnet
import com.surge.dm.util.sanitizeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/**
 * Changes a download only while the calling run is still live. A run that was just stopped (paused, or sent
 * back to the queue) can be in the middle of connecting: without this it would set "Downloading" again after
 * the pause, and the download would look busy with nothing running.
 */
internal suspend fun updateIfRunning(id: Long, persistNow: Boolean = false, change: (DownloadItem) -> DownloadItem) {
    val job = coroutineContext.job
    DownloadStore.update(id, persistNow) { if (job.isActive) change(it) else it }
}

/** Queue, start/pause/delete, and the "Wi-Fi only" rule, for both HTTP and torrent downloads. */
object DownloadEngine {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    /** Runs that were stopped and are still closing their files. A new run of the same download waits for them. */
    private val closing = ConcurrentHashMap<Long, Job>()
    /** In which order the running downloads started, to know which go back to the queue when the limit is lowered. */
    private val startOrder = ConcurrentHashMap<Long, Long>()
    private val startSeq = AtomicLong(0)
    private val connections = ConcurrentHashMap<Long, MutableSet<HttpURLConnection>>()
    private val lastId = AtomicLong(0)
    private val lastKey = AtomicLong(0)
    private var retryTimer: Job? = null
    /** Set while Surge shuts down: nothing new starts until the user starts something again. */
    @Volatile private var halted = false
    private var doneCheck: Job? = null
    /** How long the queue must stay empty before "After the last download" acts. */
    internal var doneGraceMs = 3000L

    /** Tries in a row without progress before a download is marked failed (about 4½ hours of trying). */
    const val MAX_AUTO_RETRIES = 30
    /** Progress that counts as "it worked for a while": the tries start over from the first, short pause. */
    private const val PROGRESS_RESET = 1L shl 20
    private val BACKOFF_SECONDS = longArrayOf(15, 30, 60, 120, 300)

    fun init(context: Context) {
        app = context.applicationContext
        TorrentEngine.init(app)
        NetworkMonitor.init(app) { onNetworkChanged() }
        // Downloads the store brought back as queued (the app was closed by the system) continue by themselves.
        if (DownloadStore.items.value.any { it.status == Status.QUEUED }) kick()
    }

    /** Starts the background service if anything still needs it (called when the app comes to the front). */
    fun ensureService() {
        if (!::app.isInitialized) return
        if (DownloadStore.items.value.any { it.status.isActive } || TorrentEngine.seeding.value.isNotEmpty()) {
            DownloadService.ensureRunning(app)
        }
    }

    /** The pause before try [attempt] (1-based): 15 s, 30 s, 1 min, 2 min, 5 min, then every 10 minutes. */
    internal fun retryDelayMs(attempt: Int): Long = (BACKOFF_SECONDS.getOrNull(attempt - 1) ?: 600L) * 1000

    private fun nextKey(): Long {
        val now = System.currentTimeMillis()
        return lastKey.updateAndGet { max(it + 1, now) }
    }

    /** Queue place ahead of everything waiting (newest first): "Start now", resume, retry. */
    private fun front(): Long = -nextKey()

    /** Queue place behind everything waiting (oldest first): "Add to queue". */
    private fun back(): Long = nextKey()

    val waitingForNetwork: Boolean
        get() = !NetworkMonitor.online.value || (Prefs.wifiOnly.value && NetworkMonitor.metered.value)

    internal fun newId(): Long {
        val now = System.currentTimeMillis()
        return lastId.updateAndGet { max(it + 1, now) }
    }

    fun addHttp(
        spec: RequestSpec,
        fileName: String,
        dir: String,
        threads: Int,
        mime: String? = null,
        checksum: String? = null,
        startNow: Boolean = true,
        picture: String? = null,
        poster: String? = null,
    ): Long {
        val id = newId()
        DownloadStore.add(
            DownloadItem(
                id = id,
                url = spec.url.trim(),
                fileName = if (fileName.isBlank()) "" else sanitizeFileName(fileName),
                dir = dir,
                threads = threads.coerceIn(1, 32),
                createdAt = System.currentTimeMillis(),
                mimeType = mime,
                referer = spec.referer,
                cookies = spec.cookies,
                userAgent = spec.userAgent,
                headers = spec.headers,
                authUser = spec.user,
                authPass = spec.pass,
                checksum = checksum,
                picture = picture,
                poster = poster,
                queueKey = if (startNow) front() else back(),
            )
        )
        DownloadStore.get(id)?.let(Thumbs::prepare)
        kick(if (startNow) id else null)
        return id
    }

    /**
     * Adds a streamed video. [spec] is the playlist's link (or the video's own page), [pick] the quality to save.
     * A video known by its page may come without a name: it gets its title when it starts.
     */
    fun addStream(spec: RequestSpec, pick: StreamPick, fileName: String, dir: String, threads: Int, startNow: Boolean = true, picture: String? = null, guessed: Boolean = false, poster: String? = null): Long {
        val id = newId()
        DownloadStore.add(
            DownloadItem(
                id = id,
                kind = Kind.STREAM,
                url = spec.url.trim(),
                fileName = if (fileName.isBlank() && pick.page) "" else sanitizeFileName(fileName.ifBlank { "video.mp4" }),
                dir = dir,
                threads = threads.coerceIn(1, 32),
                createdAt = System.currentTimeMillis(),
                resumable = true,
                mimeType = pick.format?.mime ?: if (pick.video == null) "audio/mp4" else "video/mp4",
                referer = spec.referer,
                cookies = spec.cookies,
                userAgent = spec.userAgent,
                headers = spec.headers,
                authUser = spec.user,
                authPass = spec.pass,
                stream = pick,
                picture = picture,
                poster = poster,
                guessed = guessed,
                queueKey = if (startNow) front() else back(),
            )
        )
        DownloadStore.get(id)?.let(Thumbs::prepare)
        kick(if (startNow) id else null)
        return id
    }

    /** Adds a torrent by the link to its .torrent file. If that turns out not to be one, it's saved as a plain file. */
    fun addTorrentLink(spec: RequestSpec, name: String, dir: String, threads: Int, startNow: Boolean = true) {
        scope.launch {
            runCatching {
                when (val t = Http.fetchTorrent(spec)) {
                    is TorrentLink.Magnet -> addTorrent(t.uri, null, name, dir, startNow)
                    is TorrentLink.File -> addTorrent(null, t.bytes, TorrentEngine.parse(t.bytes).name, dir, startNow)
                }
            }.onFailure { addHttp(spec, name, dir, threads, startNow = startNow) }
        }
    }

    fun addTorrent(magnet: String?, torrentBytes: ByteArray?, name: String, dir: String, startNow: Boolean = true): Long {
        val id = newId()
        val torrentFile = torrentBytes?.let { TorrentEngine.saveTorrentFile(id, it) }
        DownloadStore.add(
            DownloadItem(
                id = id,
                kind = Kind.TORRENT,
                url = magnet?.let(::normalizeMagnet) ?: "",
                fileName = name,
                dir = dir,
                threads = 1,
                createdAt = System.currentTimeMillis(),
                torrentFile = torrentFile,
                resumable = true,
                queueKey = if (startNow) front() else back(),
            )
        )
        kick(if (startNow) id else null)
        return id
    }

    /**
     * Makes sure the service runs and starts what the limit allows. [wanted] is a download the user asked to start
     * now: if every slot is taken it waits at the front of the queue, and the user is told why it didn't start.
     */
    private fun kick(wanted: Long? = null) {
        halted = false
        DownloadService.ensureRunning(app)
        schedule()
        if (wanted != null && !jobs.containsKey(wanted) && !waitingForNetwork &&
            DownloadStore.get(wanted)?.status == Status.QUEUED
        ) {
            val n = Prefs.maxConcurrent.value
            toast(if (n == 1) "Up next. One download at a time is set in Settings." else "Up next. $n downloads are already running.")
        }
    }

    private fun toast(text: String) {
        Notifier.say(text)
    }

    fun pause(id: Long) {
        stop(id)
        DownloadStore.update(id, persistNow = true) {
            if (it.status.isActive) it.copy(status = Status.PAUSED, speed = 0, error = null, retryAt = 0, autoRetries = 0) else it
        }
        schedule()
    }

    /** Resumes a paused or failed download, or tries a waiting one again right away. */
    fun resume(id: Long, now: Boolean = true) {
        if (isLent(id)) return
        DownloadStore.update(id, persistNow = true) {
            if (it.status == Status.PAUSED || it.status == Status.FAILED || it.retrying) {
                it.copy(status = Status.QUEUED, error = null, retryAt = 0, autoRetries = 0, held = false, queueKey = if (now) front() else back())
            } else it
        }
        kick(if (now) id else null)
    }

    fun pauseAll() {
        DownloadStore.items.value.filter { it.status.isActive && it.status != Status.SAVING }.forEach { pause(it.id) }
    }

    fun resumeAll() {
        DownloadStore.items.value
            .filter { (it.status == Status.PAUSED || it.status == Status.FAILED) && !isLent(it.id) }
            .sortedWith(listOrder)
            .forEach { item ->
                DownloadStore.update(item.id) {
                    it.copy(status = Status.QUEUED, error = null, retryAt = 0, autoRetries = 0, held = false, queueKey = back())
                }
            }
        kick()
    }

    /** Downloads kept at the last shutdown, waiting for the next start. */
    fun held(): List<DownloadItem> = DownloadStore.items.value.filter { it.held && it.status == Status.PAUSED && !isLent(it.id) }

    /** The scheduled start (or "Start now"): the kept downloads continue, in their old order. Returns how many. */
    fun resumeHeld(): Int {
        val kept = held().sortedWith(listOrder)
        if (kept.isEmpty() || !::app.isInitialized) return 0
        kept.forEach { item ->
            DownloadStore.update(item.id) {
                it.copy(status = Status.QUEUED, held = false, error = null, retryAt = 0, autoRetries = 0, queueKey = back())
            }
        }
        DownloadStore.update(kept.last().id, persistNow = true) { it }
        kick()
        return kept.size
    }

    /**
     * Stops every download, for a shutdown. With [hold], the ones that were downloading or waiting are kept and
     * continue at the next start; otherwise they are simply paused. One that is already being saved under its
     * name is left to finish (it takes a moment). Nothing new starts until the user starts something.
     */
    @Synchronized
    fun stopAll(hold: Boolean, forNextStart: Boolean = false) {
        if (!::app.isInitialized) return
        halted = true
        retryTimer?.cancel()
        doneCheck?.cancel()
        // Top of the list first, and kept in that order: they come back in the same order.
        val active = DownloadStore.items.value.filter { it.status.isActive && it.status != Status.SAVING }.sortedWith(listOrder)
        active.forEach { stop(it.id) }
        active.asReversed().forEach { item ->
            DownloadStore.update(item.id) {
                // Left as they are, they go on at the next start if "Continue after a restart" is on.
                if (forNextStart && it.status.isActive) it.copy(status = Status.QUEUED, speed = 0)
                else if (it.status.isActive && it.status != Status.SAVING) it.copy(
                    status = Status.PAUSED, speed = 0, error = null, retryAt = 0, autoRetries = 0, held = hold,
                    queueKey = if (hold) front() else it.queueKey,
                ) else it
            }
        }
        DownloadStore.flush()
    }

    /** Whether a download is being saved under its final name right now (a shutdown waits for it). */
    val saving: Boolean get() = DownloadStore.items.value.any { it.status == Status.SAVING }

    /** Nothing is downloading, waiting in the queue, waiting to try again, or on its way to or from another device. */
    val idle: Boolean get() = jobs.isEmpty() && DownloadStore.items.value.none { it.status.isActive } && !Link.busy

    // ── To and from other devices (see engine/link) ──

    /** Downloads on their way to another device, and whether they were running before. They don't change until that's over. */
    private val lent = ConcurrentHashMap<Long, Boolean>()
    fun isLent(id: Long): Boolean = lent.containsKey(id)

    /** Pauses a download so that it can be sent, and waits until nobody writes to its files any more. */
    internal fun lend(id: Long): DownloadItem {
        val item = DownloadStore.get(id) ?: throw LinkException("This download isn't in the list any more")
        if (item.status == Status.SAVING) throw LinkException("It's just being finished. Try again in a moment.")
        val running = item.status.isActive
        lent[id] = running
        stop(id)
        // "Held": if Surge is ended meanwhile, it goes on at the next start.
        DownloadStore.update(id, persistNow = true) {
            if (it.status.isActive) it.copy(status = Status.PAUSED, speed = 0, error = null, retryAt = 0, autoRetries = 0, held = running) else it
        }
        schedule() // its place is free for another one
        closing[id]?.let { last -> runBlocking { last.join() } }
        return DownloadStore.get(id) ?: throw LinkException("This download isn't in the list any more")
    }

    /** It stays here after all, or too: goes on if it was running before. */
    internal fun giveBack(id: Long) {
        // While Surge shuts down it only stays marked, and goes on at the next start.
        if (lent.remove(id) == true && !halted && !Link.closing) resume(id)
    }

    /** The other device has it now. */
    internal fun handOver(id: Long) {
        lent.remove(id)
        delete(id, deleteFile = true)
    }

    /** A download that came from another device, which removes its own once this is through. It waits at the top of the list until it's resumed. */
    internal fun takeIn(item: DownloadItem) {
        DownloadStore.add(if (item.status == Status.COMPLETED) item else item.copy(status = Status.PAUSED, queueKey = front()))
        if (!DownloadStore.secure()) {
            DownloadStore.remove(item.id)
            throw LinkException("The other device can't save its list of downloads. Its storage may be full.")
        }
        if (item.status == Status.COMPLETED) Thumbs.completed(item) else Thumbs.prepare(item)
    }

    fun restart(id: Long) {
        if (isLent(id)) return
        stop(id)
        val item = DownloadStore.get(id) ?: return
        if (item.kind == Kind.TORRENT) {
            TorrentEngine.remove(id, deleteFiles = false, again = true)
            DownloadStore.update(id, persistNow = true) {
                it.copy(
                    status = Status.QUEUED, downloadedBytes = 0, error = null, speed = 0, completedAt = 0,
                    retryAt = 0, autoRetries = 0, held = false, queueKey = front(),
                )
            }
        } else {
            dropParts(item, again = true)
            DownloadStore.update(id, persistNow = true) {
                it.copy(
                    status = Status.QUEUED, segments = emptyList(), downloadedBytes = 0, totalBytes = -1,
                    error = null, speed = 0, completedAt = 0, activeMs = 0, checksumOk = null, piecesDone = 0,
                    retryAt = 0, autoRetries = 0, held = false, queueKey = front(),
                )
            }
        }
        LiveStore.clear(id)
        kick(id)
    }

    fun delete(id: Long, deleteFile: Boolean) {
        val item = DownloadStore.get(id) ?: return
        if (isLent(id)) return toast("It's on its way to another device. Cancel that first.")
        if (item.kind != Kind.TORRENT && item.fileName.isNotBlank() && deleteFile && item.status == Status.COMPLETED && item.file.exists() && !item.file.delete()) {
            // Windows doesn't delete a file that a program has open.
            Notifier.say("${item.fileName} is open in another program. Close it there, then delete it again.")
            return
        }
        stop(id)
        if (item.kind == Kind.TORRENT) TorrentEngine.remove(id, deleteFile) else dropParts(item, again = false)
        DownloadStore.remove(id)
        Thumbs.delete(id)
        LiveStore.clear(id)
        schedule()
        if (item.kind == Kind.TORRENT) TorrentEngine.stopIfIdle() // now that this one doesn't count any more
    }

    /** Downloads to start over, and what to remove once the run that may still write it has ended. */
    private val wipe = ConcurrentHashMap<Long, List<File>>()

    /** Removes what was downloaded so far of an unfinished file. */
    private fun dropParts(item: DownloadItem, again: Boolean) {
        val files = mutableListOf<File>()
        // Without parts of its own, a file with this name is another download's.
        if (item.fileName.isNotBlank() && item.segments.isNotEmpty()) files += item.tempFile
        if (item.kind == Kind.STREAM) files += StreamDownloader.saveFile(item)
        // Windows doesn't delete a file that is still being written.
        val left = files.filter { it.exists() && !it.delete() }
        if (again) { wipe[item.id] = left; return }
        if (left.isEmpty() && item.kind != Kind.STREAM) return
        val last = closing[item.id]
        scope.launch { last?.join(); remove(left); if (item.kind == Kind.STREAM) StreamDownloader.tempDir(app, item).deleteRecursively() }
    }

    /** A virus scanner may be looking at a file just now: a few tries. */
    private suspend fun remove(files: List<File>) = files.forEach { f ->
        repeat(30) { if (f.delete() || !f.exists()) return@forEach; delay(200) }
    }

    fun updateChecksum(id: Long, ok: Boolean) = DownloadStore.update(id, persistNow = true) { it.copy(checksumOk = ok) }

    private fun stop(id: Long) {
        jobs.remove(id)?.let { job ->
            closing[id] = job
            job.invokeOnCompletion { closing.remove(id, job) }
            job.cancel()
        }
        startOrder.remove(id)
        // Closing the sockets unblocks threads waiting inside read(). Not on the main thread: closing a TLS
        // socket writes to the network, which Android refuses there (and the socket would stay open).
        connections.remove(id)?.let { conns -> scope.launch { conns.forEach { runCatching { it.disconnect() } } } }
        if (DownloadStore.get(id)?.kind == Kind.TORRENT) TorrentEngine.pause(id)
    }

    private fun onNetworkChanged() {
        // Torrents keep their sockets on the old network otherwise, and go quiet until they time out.
        TorrentEngine.onNetworkChanged()
        if (waitingForNetwork) {
            // Put running downloads back at the front of the queue; they continue when the right network is back.
            jobs.keys.toList().forEach { id ->
                stop(id)
                DownloadStore.update(id, persistNow = true) {
                    if (it.status.isActive) it.copy(status = Status.QUEUED, speed = 0, queueKey = front()) else it
                }
            }
        } else {
            schedule()
        }
    }

    /** "Downloads at the same time" changed: start more, or send the newest extra ones back to the queue. */
    @Synchronized
    fun onLimitChanged() {
        if (!::app.isInitialized) return
        val extra = jobs.size - Prefs.maxConcurrent.value
        if (extra > 0) {
            startOrder.entries
                .filter { DownloadStore.get(it.key)?.status != Status.SAVING }
                .sortedByDescending { it.value }
                .take(extra)
                .forEach { (id, _) ->
                    stop(id)
                    DownloadStore.update(id, persistNow = true) {
                        if (it.status.isActive) it.copy(status = Status.QUEUED, speed = 0, queueKey = front()) else it
                    }
                }
        }
        schedule()
    }

    /** The groups of the "In progress" list, top to bottom: running, waiting in the queue, paused, failed. */
    fun listGroup(status: Status): Int = when (status) {
        Status.CONNECTING, Status.DOWNLOADING, Status.SAVING -> 0
        Status.QUEUED -> 1
        Status.PAUSED -> 2
        Status.FAILED -> 3
        Status.COMPLETED -> 4
    }

    /** The order of the "In progress" list, which is also the queue order: waiting downloads start top first. */
    val listOrder: Comparator<DownloadItem> =
        compareBy<DownloadItem>({ listGroup(it.status) }, { it.queueKey }, { it.createdAt })

    /** [ids] moved one place up (or down) in the list, each within its group; the others keep their order. */
    private fun moved(group: List<DownloadItem>, ids: Set<Long>, up: Boolean): List<DownloadItem> {
        val order = group.toMutableList()
        fun swap(i: Int, j: Int) { val t = order[i]; order[i] = order[j]; order[j] = t }
        if (up) {
            for (i in 1 until order.size) if (order[i].id in ids && order[i - 1].id !in ids) swap(i, i - 1)
        } else {
            for (i in order.size - 2 downTo 0) if (order[i].id in ids && order[i + 1].id !in ids) swap(i, i + 1)
        }
        return order
    }

    private fun groups(): Collection<List<DownloadItem>> = DownloadStore.items.value
        .filter { it.status != Status.COMPLETED }
        .sortedWith(listOrder)
        .groupBy { listGroup(it.status) }
        .values

    /** Whether "move up" (or down) would change anything for these downloads. */
    fun canMove(ids: Set<Long>, up: Boolean): Boolean =
        ids.isNotEmpty() && groups().any { g -> moved(g, ids, up).map { it.id } != g.map { it.id } }

    /**
     * Moves the selected downloads one place up or down in the queue. A selected block moves together, and a
     * download moves among its own group: one waiting in the queue can pass other waiting ones, not a running one.
     */
    @Synchronized
    fun move(ids: Set<Long>, up: Boolean) {
        for (group in groups()) {
            val order = moved(group, ids, up)
            if (order.map { it.id } == group.map { it.id }) continue
            // Hand the group's own places out again in the new order (made distinct, so the order sticks).
            val keys = group.map { it.queueKey }.sorted().toMutableList()
            for (i in 1 until keys.size) if (keys[i] <= keys[i - 1]) keys[i] = keys[i - 1] + 1
            order.forEachIndexed { i, item ->
                if (item.queueKey != keys[i]) DownloadStore.update(item.id) { it.copy(queueKey = keys[i]) }
            }
        }
        DownloadStore.update(ids.firstOrNull() ?: return, persistNow = true) { it }
        schedule()
    }

    /** Number of downloads running right now (each one takes a slot of "Downloads at the same time"). */
    val running: Int get() = jobs.size

    /**
     * Starts queued downloads, front of the queue first, until "Downloads at the same time" is reached.
     * Downloads waiting to try again after an error start when their time comes.
     */
    @Synchronized
    fun schedule() {
        if (!::app.isInitialized || halted) return
        val now = System.currentTimeMillis()
        if (!waitingForNetwork) {
            val slots = Prefs.maxConcurrent.value - jobs.size
            if (slots > 0) {
                DownloadStore.items.value
                    .filter { it.status == Status.QUEUED && !jobs.containsKey(it.id) && it.retryAt <= now }
                    .sortedWith(compareBy<DownloadItem>({ it.queueKey }, { it.createdAt }))
                    .take(slots)
                    .forEach { start(it.id) }
            }
        }
        retryTimer?.cancel()
        val next = DownloadStore.items.value.filter { it.status == Status.QUEUED && it.retryAt > now }.minOfOrNull { it.retryAt }
        retryTimer = next?.let { at -> scope.launch { delay(at - now + 100); schedule() } }
    }

    private fun start(id: Long) {
        val order = startSeq.incrementAndGet()
        val previous = closing[id]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // A run that was just stopped may still be writing its last bytes: let it finish first.
            previous?.join()
            wipe.remove(id)?.let { left ->
                remove(left)
                DownloadStore.get(id)?.takeIf { it.kind == Kind.STREAM }?.let { StreamDownloader.tempDir(app, it).deleteRecursively() }
                // The run before may have written down where it stood only now.
                DownloadStore.update(id) { it.copy(downloadedBytes = 0, piecesDone = 0, activeMs = 0, segments = emptyList()) }
            }
            val startBytes = DownloadStore.get(id)?.downloadedBytes ?: 0
            // A shared link is never a file. Surge up to 1.0.4 took it for one when it couldn't follow it.
            DownloadStore.update(id) {
                if (it.kind == Kind.HTTP && it.downloadedBytes == 0L && Sites.shared.containsMatchIn(it.url)) it.copy(kind = Kind.STREAM, stream = YouTube.usual(), mimeType = "video/mp4", error = null, retryAt = 0)
                else it.copy(error = null, retryAt = 0)
            }
            val conns: MutableSet<HttpURLConnection> = ConcurrentHashMap.newKeySet()
            connections[id] = conns
            try {
                when (DownloadStore.get(id)?.kind) {
                    Kind.TORRENT -> TorrentEngine.run(id)
                    Kind.HTTP -> HttpDownloader.run(app, id) { conn, add -> if (add) conns.add(conn) else conns.remove(conn) }
                    Kind.STREAM -> try {
                        StreamDownloader.run(app, id) { conn, add -> if (add) conns.add(conn) else conns.remove(conn) }
                    } catch (_: StreamDownloader.NotAPage) {
                        // A link of a video site that leads to something else: save what it is.
                        DownloadStore.update(id, persistNow = true) { it.copy(kind = Kind.HTTP, stream = null, mimeType = null) }
                        LiveStore.update(id) { it.copy(note = null) }
                        HttpDownloader.run(app, id) { conn, add -> if (add) conns.add(conn) else conns.remove(conn) }
                    }
                    null -> Unit
                }
                DownloadStore.update(id) { if (it.autoRetries != 0) it.copy(autoRetries = 0) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onFailed(id, e, startBytes)
            } finally {
                connections.remove(id, conns)
            }
        }
        jobs[id] = job
        startOrder[id] = order
        job.invokeOnCompletion {
            jobs.remove(id, job)
            startOrder.remove(id, order)
            schedule()
            afterRun(id)
        }
        job.start()
    }

    /**
     * A download ended. With something chosen for "After the last download", that happens once nothing is left to download: after
     * one finished (or failed for good) and the queue stayed empty for a moment (the next one may be starting).
     */
    private fun afterRun(id: Long) {
        val status = DownloadStore.get(id)?.status
        if (halted || Prefs.whenDone.value == 0 || (status != Status.COMPLETED && status != Status.FAILED)) return
        synchronized(this) {
            doneCheck?.cancel()
            doneCheck = scope.launch {
                delay(doneGraceMs)
                while (Link.busy) delay(1000)
                if (idle && !halted && Prefs.whenDone.value != 0) Shutdown.auto(app, Shutdown.Reason.ALL_DONE)
            }
        }
    }

    /**
     * A download stopped with an error. Network trouble, a busy server and the like are tried again by
     * themselves, with longer and longer pauses, so a download left overnight still finishes. Errors that
     * won't go away by waiting (file not found, no space, no access) fail right away.
     */
    private fun onFailed(id: Long, e: Throwable, startBytes: Long) {
        val reason = if (e is LinkageError) "A part of Surge is missing. Installing Surge again puts it back; your downloads stay." else e.inWords() ?: e.javaClass.simpleName
        val item = DownloadStore.get(id) ?: return
        if (e !is FatalDownloadException && e !is Error && waitingForNetwork) {
            // The connection dropped because the network went away: continue as soon as it's back.
            DownloadStore.update(id, persistNow = true) {
                it.copy(status = Status.QUEUED, error = null, speed = 0, retryAt = 0, queueKey = front())
            }
            return
        }
        val tries = if (item.downloadedBytes - startBytes >= PROGRESS_RESET) 1 else item.autoRetries + 1
        if (e is FatalDownloadException || e is Error || !Prefs.autoRetry.value || tries > MAX_AUTO_RETRIES) {
            DownloadStore.update(id, persistNow = true) {
                it.copy(status = Status.FAILED, error = reason, speed = 0, retryAt = 0, autoRetries = 0)
            }
            DownloadStore.get(id)?.let { Notifier.failed(app, it, reason) }
            return
        }
        val asked = generateSequence(e) { it.cause }.filterIsInstance<RetryLaterException>().firstOrNull()?.afterMs ?: -1
        val wait = max(retryDelayMs(tries), asked.coerceAtMost(30 * 60_000L))
        DownloadStore.update(id, persistNow = true) {
            it.copy(status = Status.QUEUED, error = reason, speed = 0, retryAt = System.currentTimeMillis() + wait, autoRetries = tries)
        }
    }

    fun partialFiles(): List<File> = DownloadStore.items.value
        .filter { it.kind == Kind.HTTP && it.status != Status.COMPLETED && it.fileName.isNotBlank() }
        .map { it.tempFile }
}
