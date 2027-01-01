package com.surge.dm.engine

import com.surge.dm.platform.moveTo
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import com.surge.dm.platform.Context
import com.surge.dm.platform.Native
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.LiveStore
import com.surge.dm.data.PeerLive
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.TorrentLive
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.isMagnet
import com.surge.dm.util.normalizeMagnet
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.CacheFlushedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.load_torrent_limits
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.address
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.file_progress_flags_t
import org.libtorrent4j.swig.info_hash_t
import org.libtorrent4j.swig.ip_filter
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.PeerInfo
import org.libtorrent4j.swig.partial_piece_info_vector
import org.libtorrent4j.swig.peer_info_vector
import org.libtorrent4j.swig.status_flags_t
import org.libtorrent4j.swig.torrent_info
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.Reference
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.coroutines.coroutineContext

/** Summary of a .torrent file, for the "New download" sheet. */
data class TorrentMeta(val name: String, val size: Long, val files: Int, val pieces: Int, val pieceSize: Int)

object TorrentEngine {
    /**
     * Where the DHT starts looking for other nodes. libtorrent alone only knows the first one; if it is
     * slow or blocked on a network, magnet links without trackers never find anyone. These are the
     * routers big clients use. Once Surge has run once, it also remembers nodes from the last session.
     */
    private const val DHT_ROUTERS = "dht.libtorrent.org:25401,router.bittorrent.com:6881," +
        "router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.aelitis.com:6881"

    /** libtorrent's own limit (30 MiB). libtorrent4j lowers it to 2 MiB, which rejects big torrents' metadata. */
    private const val MAX_METADATA_SIZE = 3 * 1024 * 10240
    private const val MAX_ATTEMPTS = 20
    @com.surge.dm.platform.VisibleForTesting
    internal var retrySeconds = 60
    /** After this long without anybody connected, trackers and DHT are asked again. On their own they may take an hour. */
    private const val ASK_AGAIN_MS = 3 * 60_000L
    private const val MAX_WAITING_FOR_DISK = 100 * 1024 * 1024
    private const val DISK_THREADS = 8
    /** How often the state of a running torrent is saved: this much is lost at most if Surge is ended. */
    @com.surge.dm.platform.VisibleForTesting
    internal var saveEveryMs = 10_000L
    private const val SAVE_WAIT_MS = 3_000L
    /** At the start of a saved state: which start of the computer it is from (4 bytes), and how much of the torrent was here (8). */
    private const val STATE_HEAD = 12
    /** How often it is saved in a way that also survives a loss of power, see [safeFile]. */
    @com.surge.dm.platform.VisibleForTesting
    internal var syncEveryMs = 30_000L
    private val SETTLED get() = setOf(TorrentStatus.State.DOWNLOADING, TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING)
    private val UNCHOKE_SLOTS: Int get() = settings_pack.int_types.unchoke_slots_limit.swigValue()
    private val ALLOWED_FAST: Int get() = settings_pack.int_types.allowed_fast_set_size.swigValue()
    /** libtorrent's own defaults. */
    private const val DEFAULT_UPLOAD_SLOTS = 8
    private const val DEFAULT_ALLOWED_FAST = 5
    /** Bit mask of libtorrent's global peer class (id 0). */
    private const val GLOBAL_PEER_CLASS = 1L

    private lateinit var app: Context
    @Volatile private var session: SessionManager? = null

    /**
     * Whoever talks to libtorrent holds this (see [withSession]) and keeps nothing of the session afterwards: closing
     * it frees its memory, so [closeSession] waits until everybody has let go.
     */
    private val inUse = ReentrantReadWriteLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Magnet downloads whose metadata just arrived and is being written to a .torrent file: info hash → id. */
    private val writingTorrent = ConcurrentHashMap<String, Long>()

    private val alerts = object : AlertListener {
        override fun types() = intArrayOf(AlertType.CACHE_FLUSHED.swig(), AlertType.SAVE_RESUME_DATA.swig(), AlertType.SAVE_RESUME_DATA_FAILED.swig())

        override fun alert(alert: Alert<*>) {
            if (alert !is TorrentAlert<*>) return
            val names = runCatching { names(alert.handle()) }.getOrNull() ?: return
            val hash = names.firstOrNull(asked::containsKey) ?: return
            if (alert is CacheFlushedAlert) {
                runCatching { if (writingTorrent.containsKey(hash)) alert.handle().saveResumeData(TorrentHandle.SAVE_INFO_DICT) else alert.handle().saveResumeData() }
                    .onFailure { asked.remove(hash) }
                return
            }
            val done = { asked.computeIfPresent(hash) { _, n -> if (n > 1) n - 1 else null } }
            // Waiting for the storage takes a while, and libtorrent's messages mustn't pile up meanwhile.
            val later = try { if (alert is SaveResumeDataAlert) saved(names, alert) else null } catch (_: Exception) { null }
            if (later == null) done() else storage.execute {
                // Taken out of the list meanwhile, or starting over: then there is nothing to remember.
                try { if (asked.containsKey(hash)) runCatching(later) } finally { done() }
            }
        }

        /** Returns what is left to do with the storage. The message is only valid here, so everything is copied out of it. */
        private fun saved(names: List<String>, alert: SaveResumeDataAlert): (() -> Unit)? {
            keepTorrentFile(names, alert)
            val item = DownloadStore.items.value.firstOrNull { it.infoHash in names && it.kind == Kind.TORRENT && it.status != Status.COMPLETED } ?: return null
            val state = AddTorrentParams.writeResumeDataBuf(alert.params())
            val written = runCatching { alert.handle().fileProgress(file_progress_flags_t()) }.getOrNull()
            val done = written?.sum() ?: -1L
            return {
                writeProgress(progressFile(item.id), state, done)
                val at = clock()
                if (written != null && at - (syncedAt[item.id] ?: -syncEveryMs) >= syncEveryMs && bringToStorage(item, written)) {
                    writeProgress(safeFile(item.id), state, done)
                    syncedAt[item.id] = at
                }
            }
        }

        private fun keepTorrentFile(names: List<String>, alert: SaveResumeDataAlert) {
            val id = names.firstNotNullOfOrNull(writingTorrent::remove) ?: return
            runCatching {
                // A complete .torrent file (info, trackers, web seeds), so the download can be resumed
                // after a restart without asking peers for the metadata again.
                val flags = libtorrent.getAllow_missing_piece_layer()
                val bytes = Vectors.byte_vector2bytes(libtorrent.write_torrent_file(alert.params().swig(), flags).bencode())
                val path = saveTorrentFile(id, bytes)
                DownloadStore.update(id, persistNow = true) { it.copy(torrentFile = path) }
            }
        }
    }

    private fun clock() = System.nanoTime() / 1_000_000

    /**
     * A torrent can have two info hashes, v1 and v2, and go by either: a magnet link often gives only one of them, and
     * libtorrent calls the torrent by the other as soon as it has the metadata. Everything here is filed under the first
     * of these, which is v1 where there is one; looking something up has to try both.
     */
    private fun names(ih: info_hash_t): List<String> = buildList {
        if (ih.has_v1()) add(Sha1Hash(ih.v1).toHex())
        if (ih.has_v2()) add(Sha1Hash(ih.get_best()).toHex())
        Reference.reachabilityFence(ih) // its hashes are read up to here
    }

    private fun names(h: TorrentHandle): List<String> = names(h.swig().info_hashes())
    private fun nameOf(ih: info_hash_t) = Sha1Hash.parseHex(names(ih).first())

    /** How many answers to [askToSave] are still to come, by info hash. */
    private val asked = ConcurrentHashMap<String, Int>()

    /**
     * What libtorrent knows about an unfinished torrent: which pieces are here, which blocks of the pieces it was in
     * the middle of, its trackers and peers. Without it, every start would have to check all files from 0% and fetch
     * every piece that was only partly there once more. (Version 1.0.24 called these ".progress". It could save one that
     * says that nothing is here, after libtorrent had stopped with an error. They aren't read: the files are checked.)
     */
    private fun progressFile(id: Long) = File(torrentsDir, "$id.state")

    /**
     * The same, but only written once all data it speaks of has really reached the storage. Until Windows gets round to
     * that, written data is only in memory. So this one holds even if the computer crashes or loses power.
     */
    private fun safeFile(id: Long) = File(torrentsDir, "$id.safe")

    /** The files of the torrents that ran since Surge was started, below their folder. */
    private val paths = ConcurrentHashMap<Long, List<String>>()
    /** How much of each file was there when it was last brought to the storage, and when that was. */
    private val synced = ConcurrentHashMap<Long, LongArray>()
    private val syncedAt = ConcurrentHashMap<Long, Long>()
    private val storage = Executors.newSingleThreadExecutor { r -> Thread(r, "torrent-storage").apply { isDaemon = true } }

    /** Waits until what was written to the files of a torrent is on the storage. [written]: how much of each file is here. */
    private fun bringToStorage(item: DownloadItem, written: LongArray): Boolean {
        val files = paths[item.id]?.takeIf { it.size == written.size } ?: return false
        val before = synced[item.id]
        for ((i, path) in files.withIndex()) {
            if (written[i] == 0L || before != null && before[i] == written[i]) continue
            val f = File(item.dir, path)
            // Windows only does this for somebody who may write.
            if (f.isFile) java.io.RandomAccessFile(f, "rw").use { it.fd.sync() } // throws if it can't: then there is no safe state this time
        }
        synced[item.id] = written
        return true
    }

    /** Tells the starts of the computer apart. Data that was written shortly before it lost power may be gone. */
    private fun bootCount(): Int = com.surge.dm.platform.Boot.id

    private fun writeProgress(file: File, data: ByteArray, done: Long) {
        val fresh = File(file.path + ".new")
        FileOutputStream(fresh).use { out ->
            out.write(ByteBuffer.allocate(STATE_HEAD).putInt(bootCount()).putLong(done).array())
            out.write(data)
            out.fd.sync()
        }
        fresh.moveTo(file) // the old one stays until the new one is whole
    }

    /**
     * The saved state of a torrent. Null if there is none that can be relied on: then the files are checked. That also goes
     * for one that knows of much less than [had] bytes, see [forgotMuch].
     */
    private fun readProgress(id: Long, hash: Sha1Hash, had: Long, ti: torrent_info): Known? =
        readState(progressFile(id), hash, had, ti, sameBoot = true) ?: readState(safeFile(id), hash, had, ti, sameBoot = false)

    private class Known(val params: add_torrent_params, val raw: ByteArray, val done: Long)

    private fun readState(file: File, hash: Sha1Hash, had: Long, ti: torrent_info, sameBoot: Boolean): Known? = runCatching {
        val bytes = file.takeIf { it.isFile }?.readBytes()?.takeIf { it.size > STATE_HEAD } ?: return null
        val head = ByteBuffer.wrap(bytes, 0, STATE_HEAD)
        if (head.int != bootCount() && sameBoot) return null
        val done = head.long
        if (done >= 0 && forgotMuch(had, done, ti.total_size(), ti.piece_length())) return null
        val ec = error_code()
        val raw = bytes.copyOfRange(STATE_HEAD, bytes.size)
        val p = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(raw), ec)
        if (ec.value() == 0 && hash.toHex() in names(p.info_hashes)) Known(p, raw, done) else null
    }.getOrNull()

    /** Whether libtorrent knows so much less than was downloaded that looking through the files is better than fetching it again. */
    private fun forgotMuch(had: Long, done: Long, size: Long, pieceSize: Int) = had - done > maxOf(4L * pieceSize, size / 100)

    private fun forgetProgress(id: Long) {
        progressFile(id).delete()
        safeFile(id).delete()
        paths.remove(id); synced.remove(id); syncedAt.remove(id)
    }

    /**
     * How to add a torrent whose .torrent file is here. (SessionManager.download(TorrentInfo) would leave out the
     * trackers and web seeds: in this version of libtorrent they are not part of the TorrentInfo any more.)
     */
    private fun paramsFor(id: Long, file: File, hash: Sha1Hash, dir: File): add_torrent_params {
        val ec = error_code()
        val torrent = libtorrent.load_torrent_file(file.path, ec, load_torrent_limits())
        if (ec.value() != 0) throw FatalDownloadException("The .torrent file is damaged. Add the torrent again.")
        val known = readProgress(id, hash, DownloadStore.get(id)?.downloadedBytes ?: 0, torrent.ti_ptr())?.params
        val p = known ?: torrent
        if (known != null) {
            known.set_ti(torrent.ti_ptr())
            if (known.trackers.isEmpty()) { known.trackers = torrent.trackers; known.tracker_tiers = torrent.tracker_tiers }
            if (known.url_seeds.isEmpty()) known.url_seeds = torrent.url_seeds
        }
        Reference.reachabilityFence(torrent) // its lists are read up to here
        p.save_path = dir.absolutePath
        p.flags = p.flags.or_(TorrentFlags.AUTO_MANAGED).and_(TorrentFlags.PAUSED.inv())
        return p
    }

    /** Asks for the state of a torrent; it arrives in [alerts] a moment later and is written to its file. */
    private fun askToSave(id: Long, h: TorrentHandle, hash: String) {
        // In the middle of a check libtorrent only knows the pieces it has looked at. Saved like that, the others
        // would count as missing and be fetched again; what was saved before (or nothing) is better.
        val st = h.status(status_flags_t())
        try {
            if (st.state() !in SETTLED) return
            // After an error libtorrent may have forgotten what is here. What was saved before it is right.
            if (st.errorCode()?.isError == true) return
        } finally { st.swig().delete() }
        // The .torrent file couldn't be written before: once more.
        if (DownloadStore.get(id)?.torrentFile == null) writingTorrent[hash] = id
        asked.merge(hash, 1, Int::plus)
        // libtorrent keeps the blocks of unfinished pieces in memory, and only what is on the storage counts as being
        // here. So these are written first, and the state is saved when that is done (see [alerts]).
        runCatching { h.flushCache() }.onFailure { asked.remove(hash) }
    }

    /** Finished torrents that are still being shared (only when "Seed when finished" is on). */
    private val _seeding = MutableStateFlow<Set<Long>>(emptySet())
    val seeding: StateFlow<Set<Long>> = _seeding
    private val _seedUpload = MutableStateFlow(0L)
    val seedUpload: StateFlow<Long> = _seedUpload
    private var seedWatcher: Job? = null

    internal val library = Native.file(if (Native.windows) "libtorrent4j" else "torrent4j")

    fun init(ctx: Context) {
        // libtorrent4j looks for its library in Windows's folders unless it is told where it is.
        System.setProperty("libtorrent4j.jni.path", library.path)
        app = ctx.applicationContext
        // Left over from older versions, which fetched metadata into a temporary folder.
        scope.launch { runCatching { File(app.cacheDir, "magnet").deleteRecursively() } }
        // States of torrents that are finished or gone.
        scope.launch {
            torrentsDir.listFiles { f -> ".state" in f.name || ".safe" in f.name || ".progress" in f.name }?.forEach { f ->
                val item = f.name.substringBefore('.').toLongOrNull()?.let(DownloadStore::get)
                if (item == null || item.status == Status.COMPLETED || f.extension != "state" && f.extension != "safe") f.delete()
            }
        }
        // Stop or allow uploading as torrents start and finish, and when the setting changes.
        scope.launch {
            combine(DownloadStore.items, Prefs.seedWhileDownloading.flow) { _, _ -> uploadSlots() }
                .distinctUntilChanged()
                .collect { refreshUploads() }
        }
    }

    /**
     * How many peers libtorrent may upload to. With "Seed while downloading" off, none while any torrent
     * is downloading, and downloading carries on (peers still send to us). See [withUploadSlots].
     */
    @com.surge.dm.platform.VisibleForTesting
    internal fun uploadSlots(): Int {
        val downloading = DownloadStore.items.value.any { it.kind == Kind.TORRENT && it.status.isActive }
        return if (downloading && !Prefs.seedWhileDownloading.value) 0 else DEFAULT_UPLOAD_SLOTS
    }

    @com.surge.dm.platform.VisibleForTesting
    internal fun sessionUploadSlots(): Int? = withSession { s -> runCatching { s.settings()?.getInteger(UNCHOKE_SLOTS) }.getOrNull() }

    /**
     * Sets how many peers may download from us. With 0: no peer is unchoked, libtorrent then also skips its
     * "optimistic" unchoke, and new peers get no "allowed fast" pieces (which they could take while choked).
     */
    @com.surge.dm.platform.VisibleForTesting
    internal fun withUploadSlots(pack: SettingsPack, slots: Int): SettingsPack = pack
        .setInteger(UNCHOKE_SLOTS, slots)
        .setInteger(ALLOWED_FAST, if (slots == 0) 0 else DEFAULT_ALLOWED_FAST)

    private fun refreshUploads() {
        withSession { s ->
            runCatching {
                val pack = s.settings()
                val want = uploadSlots()
                if (pack.getInteger(UNCHOKE_SLOTS) != want) s.applySettings(withUploadSlots(pack, want))
            }
        }
    }

    private val torrentsDir: File get() = File(app.filesDir, "torrents").apply { mkdirs() }

    /** What the DHT learned last time (nodes near us), so the next start finds peers in seconds. */
    private val stateFile: File get() = File(torrentsDir, "session.dat")

    fun parse(bytes: ByteArray): TorrentMeta {
        val ti = TorrentInfo.bdecode(bytes)
        return TorrentMeta(ti.name(), ti.totalSize(), ti.numFiles(), ti.numPieces(), ti.pieceLength())
    }

    fun saveTorrentFile(id: Long, bytes: ByteArray): String {
        val f = File(torrentsDir, "$id.torrent")
        f.writeBytes(bytes)
        return f.path
    }

    private fun settingsPack(): SettingsPack = SettingsPack()
        .connectionsLimit(Prefs.torrentConnections.value)
        .downloadRateLimit(Prefs.speedLimitKb.value * 1024)
        .activeDownloads(Prefs.maxConcurrent.value)
        .activeLimit(Prefs.maxConcurrent.value + 2)
        .apply {
            setDhtBootstrapNodes(DHT_ROUTERS)
            setMaxMetadataSize(MAX_METADATA_SIZE)
            // Ask every tracker in the list, not just the first one that answers. Magnet links often
            // carry a dozen trackers and the first few are frequently dead.
            setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
            setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
            // Data on its way to the disk waits in memory.
            setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), MAX_WAITING_FOR_DISK)
            setInteger(settings_pack.int_types.aio_threads.swigValue(), DISK_THREADS)
            // libtorrent gives up on somebody for good after 3 failed attempts. A few minutes without internet, and
            // everybody would be gone. It waits [retrySeconds] longer after each attempt.
            setInteger(settings_pack.int_types.max_failcount.swigValue(), MAX_ATTEMPTS)
            setInteger(settings_pack.int_types.min_reconnect_time.swigValue(), retrySeconds)
            withUploadSlots(this, uploadSlots())
        }

    /** Starts libtorrent if it isn't running. Not from inside [withSession]. */
    @Synchronized
    private fun openSession() {
        if (session?.isRunning == true) return
        val params = runCatching { stateFile.takeIf { it.isFile }?.readBytes()?.let(::SessionParams) }.getOrNull()
            ?: SessionParams()
        params.settings = settingsPack()
        val s = SessionManager(false)
        s.addListener(alerts)
        s.start(params)
        treatLocalPeersAlike(s)
        session = s
    }

    /** Closes libtorrent, once nobody is using it any more. Its state is saved for next time. */
    private fun closeSession() {
        val s = session ?: return
        session = null // nobody new gets hold of it
        inUse.write { } // and those who did are done
        // Where every unfinished torrent stands. The answers take milliseconds; a torrent without one is checked next time.
        DownloadStore.items.value.filter { it.kind == Kind.TORRENT && it.status != Status.COMPLETED && it.infoHash != null }.forEach { item ->
            syncedAt.remove(item.id)
            runCatching {
                s.find(Sha1Hash.parseHex(item.infoHash!!))?.takeIf { it.isValid }?.let { askToSave(item.id, it, item.infoHash) }
            }
        }
        val until = clock() + SAVE_WAIT_MS
        while (asked.isNotEmpty() && clock() < until) Thread.sleep(20)
        asked.clear()
        saveState(s)
        runCatching { s.stop() }
    }

    private inline fun <T> withSession(use: (SessionManager) -> T): T? = inUse.read { session?.let(use) }

    private inline fun <T> withTorrent(hashHex: String?, use: (SessionManager, TorrentHandle) -> T): T? = withSession { s ->
        hashHex?.let { s.find(Sha1Hash.parseHex(it)) }?.takeIf { it.isValid }?.let { use(s, it) }
    }

    /** Does [use] with the torrent, once libtorrent has taken it in (adding is asynchronous). */
    private suspend fun <T : Any> ask(hash: Sha1Hash, use: (SessionManager, TorrentHandle) -> T): T {
        repeat(120) {
            coroutineContext.ensureActive()
            try {
                withSession { s -> s.find(hash)?.takeIf { it.isValid }?.let { use(s, it) } }?.let { return it }
            } catch (e: RuntimeException) {
                coroutineContext.ensureActive() // removed while it was being asked: this download has been stopped
                throw e
            }
            delay(250)
        }
        throw IOException("libtorrent did not accept the torrent")
    }

    /**
     * libtorrent puts peers on local networks (home Wi-Fi, 192.168.x, 10.x and the like) in a class of their
     * own that ignores upload slots and speed limits. Put every address in the normal class instead, so
     * "Seed while downloading" and the speed limit hold for those peers too.
     */
    @com.surge.dm.platform.VisibleForTesting
    internal fun treatLocalPeersAlike(s: SessionManager) {
        runCatching {
            val ec = error_code()
            val f = ip_filter()
            f.add_rule(address.from_string("0.0.0.0", ec), address.from_string("255.255.255.255", ec), GLOBAL_PEER_CLASS)
            f.add_rule(address.from_string("::", ec), address.from_string("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", ec), GLOBAL_PEER_CLASS)
            s.swig().set_peer_class_filter(f)
        }
    }

    private fun saveState(s: SessionManager) {
        runCatching { s.saveState()?.takeIf { it.isNotEmpty() }?.let { stateFile.writeBytes(it) } }
    }

    /** Wi-Fi ↔ mobile data: move the sockets to the new network right away. */
    fun onNetworkChanged() {
        withSession { s -> runCatching { s.reopenNetworkSockets() } }
    }

    fun applySettings() {
        withSession { s ->
            runCatching {
                s.applySettings(s.settings()
                    .connectionsLimit(Prefs.torrentConnections.value)
                    .downloadRateLimit(Prefs.speedLimitKb.value * 1024))
            }
        }
    }

    fun pause(id: Long) {
        val hash = DownloadStore.get(id)?.infoHash
        withTorrent(hash) { _, h ->
            runCatching {
                h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                h.pause()
                // Android may close Surge any time from now on.
                syncedAt.remove(id)
                askToSave(id, h, hash!!)
            }
        }
    }

    /** Takes a torrent out. [again]: it's about to start over, so its .torrent file is still needed. */
    fun remove(id: Long, deleteFiles: Boolean, again: Boolean = false) {
        _seeding.update { it - id }
        val item = DownloadStore.get(id) ?: return
        item.infoHash?.let { writingTorrent.remove(it); asked.remove(it) }
        // The same torrent can be in the list twice. It's one and the same for libtorrent, and so are its files.
        val shared = item.infoHash != null && DownloadStore.items.value.any { it.id != id && it.infoHash == item.infoHash && it.dir == item.dir }
        if (!shared) withTorrent(item.infoHash) { s, h ->
            runCatching { if (deleteFiles) s.remove(h, SessionHandle.DELETE_FILES) else s.remove(h) }
        }
        forgetProgress(id)
        if (!again) item.torrentFile?.let { File(it).delete() }
        if (deleteFiles && !shared && item.fileName.isNotBlank()) {
            // libtorrent is deleting the same files at this moment.
            runCatching { File(item.dir, item.fileName).deleteRecursively() }
        }
        stopIfIdle()
    }

    /** Stops sharing a finished torrent. The downloaded files stay. */
    fun stopSeeding(id: Long) {
        if (id !in _seeding.value) return
        withTorrent(DownloadStore.get(id)?.infoHash) { s, h -> runCatching { s.remove(h) } }
        _seeding.update { it - id }
        LiveStore.update(id) { l -> l.copy(torrent = l.torrent?.copy(state = "Finished", peerList = emptyList(), uploadRate = 0)) }
        if (_seeding.value.isEmpty()) _seedUpload.value = 0
        stopIfIdle()
    }

    fun stopAllSeeding() = _seeding.value.toList().forEach(::stopSeeding)

    /** Keeps the numbers of seeding torrents fresh: upload speed, peers, total uploaded. */
    private fun watchSeeds() {
        if (seedWatcher?.isActive == true) return
        seedWatcher = scope.launch {
            while (_seeding.value.isNotEmpty()) {
                var total = 0L
                for (id in _seeding.value) {
                    val now = withTorrent(DownloadStore.get(id)?.infoHash) { _, h -> runCatching { snapshot(h, uploaders = true) } }
                    if (now == null) { _seeding.update { it - id }; continue }
                    val st = now.getOrNull() ?: continue
                    total += st.uploadRate
                    LiveStore.update(id) { l ->
                        l.copy(torrent = (l.torrent ?: TorrentLive()).copy(
                            state = "Seeding", peers = st.peers, seeds = st.seeds,
                            connections = st.connections, uploadRate = st.uploadRate, peerList = st.peerList,
                        ))
                    }
                    DownloadStore.update(id) { it.copy(uploadedBytes = st.uploaded) }
                }
                _seedUpload.value = total
                delay(2000)
            }
            _seedUpload.value = 0
        }
    }

    /** Surge is shutting down: stop sharing, and close libtorrent (its state is saved for next time). */
    fun shutdown() {
        stopAllSeeding()
        synchronized(this) { closeSession() }
    }

    /** Shuts libtorrent down when no torrent needs it, to save battery. Takes a second or more, so in the background. */
    fun stopIfIdle() {
        if (session == null) return
        scope.launch {
            synchronized(this@TorrentEngine) {
                val busy = _seeding.value.isNotEmpty() || DownloadStore.items.value.any {
                    it.kind == Kind.TORRENT && (it.status.isActive || it.status == Status.PAUSED)
                }
                if (!busy) closeSession()
            }
        }
    }

    /** What libtorrent says about a torrent at one moment, copied: nothing in here belongs to libtorrent any more. */
    private class Snapshot(
        val error: String?, val hasMetadata: Boolean, val state: String, val downloading: Boolean, val finished: Boolean, val checking: Boolean,
        val peers: Int, val seeds: Int, val connections: Int, val availability: Float,
        val speed: Long, val uploadRate: Long, val uploaded: Long, val wanted: Long, val done: Long,
        val pieces: BooleanArray, val peerList: List<PeerLive>,
    )

    /**
     * Asks for a torrent's status. The answers are copied and their memory in libtorrent is given back right away
     * (deleting them also keeps the garbage collector from doing so while they are being read). [numPieces]: how many
     * pieces to look at. [uploaders]: show the peers that take the most from us, not those that give the most.
     */
    private fun snapshot(h: TorrentHandle, numPieces: Int = 0, uploaders: Boolean = false): Snapshot {
        val peers = runCatching {
            val all = peer_info_vector()
            try {
                h.swig().get_peer_info(all)
                List(all.size) { PeerInfo(all[it]) }
            } finally { all.delete() }
        }.getOrDefault(emptyList())
            .sortedByDescending { if (uploaders) it.upSpeed() else it.downSpeed() }.take(15)
            .map { PeerLive(it.ip(), it.client(), it.downSpeed().toLong(), it.upSpeed().toLong(), it.progress()) }
        // "Accurate": blocks of pieces that are only partly here count too. A piece can be 16 MB.
        val st = h.status(if (numPieces > 0) TorrentHandle.QUERY_PIECES.or_(TorrentHandle.QUERY_ACCURATE_DOWNLOAD_COUNTERS) else status_flags_t())
        try {
            val err = st.errorCode()
            val bits = if (numPieces > 0) st.pieces() else null
            val have = bits?.size() ?: 0
            val state = st.state()
            return Snapshot(
                error = if (err != null && err.isError) err.message ?: "Torrent error" else null,
                hasMetadata = st.hasMetadata(), state = stateText(st), downloading = state == TorrentStatus.State.DOWNLOADING,
                checking = state == TorrentStatus.State.CHECKING_FILES || state == TorrentStatus.State.CHECKING_RESUME_DATA,
                finished = st.isFinished || state == TorrentStatus.State.SEEDING || state == TorrentStatus.State.FINISHED,
                peers = st.numPeers(), seeds = st.numSeeds(), connections = st.numConnections(), availability = st.distributedCopies(),
                speed = st.downloadPayloadRate().toLong(), uploadRate = st.uploadPayloadRate().toLong(), uploaded = st.allTimeUpload(),
                wanted = st.totalWanted(), done = st.totalWantedDone(),
                pieces = BooleanArray(numPieces) { i -> i < have && bits!!.getBit(i) }, peerList = peers,
            )
        } finally { st.swig().delete() }
    }

    /** The pieces that are being downloaded at the moment. */
    private fun downloadingPieces(h: TorrentHandle): Set<Int> = runCatching {
        val queue = partial_piece_info_vector()
        try {
            h.swig().get_download_queue(queue)
            (0 until queue.size).mapTo(HashSet()) { queue[it].piece_index }
        } finally { queue.delete() }
    }.getOrDefault(emptySet())

    /** What a torrent consists of. A copy too: libtorrent's own goes away together with the torrent. */
    private class Contents(val name: String, val size: Long, val pieces: Int, val pieceSize: Int, val files: List<Pair<String, Long>>)

    private fun contents(ti: TorrentInfo): Contents {
        val fs = ti.files()
        return Contents(ti.name(), ti.totalSize(), ti.numPieces(), ti.pieceLength(), List(fs.numFiles()) { fs.filePath(it) to fs.fileSize(it) })
    }

    /** Waits, for as long as it takes, until peers have sent the metadata (the list of files). */
    private suspend fun awaitMetadata(id: Long, hash: Sha1Hash, baseActive: Long, startedAt: Long): Contents {
        while (true) {
            val (st, nodes, contents) = ask(hash) { s, h ->
                val st = snapshot(h)
                Triple(st, runCatching { s.dhtNodes() }.getOrDefault(0L), if (st.hasMetadata) h.torrentFile()?.takeIf { it.isValid }?.let(::contents) else null)
            }
            if (st.error != null) throw IOException(st.error)
            if (contents != null) return contents

            LiveStore.update(id) {
                it.copy(
                    torrent = (it.torrent ?: TorrentLive()).copy(
                        state = when {
                            st.peers > 0 -> "Fetching metadata"
                            nodes == 0L -> "Connecting to DHT"
                            else -> "Finding peers"
                        },
                        peers = st.peers, seeds = st.seeds, connections = st.connections, peerList = st.peerList,
                    ),
                    activeConnections = st.connections,
                )
            }
            updateIfRunning(id) {
                it.copy(status = Status.CONNECTING, speed = 0, activeMs = baseActive + (System.currentTimeMillis() - startedAt))
            }
            delay(1000)
        }
    }

    private fun stateText(st: TorrentStatus): String = when (st.state()) {
        TorrentStatus.State.CHECKING_FILES -> "Checking files · ${(st.progress() * 100).toInt()}%"
        TorrentStatus.State.CHECKING_RESUME_DATA -> "Checking files"
        TorrentStatus.State.DOWNLOADING_METADATA -> "Fetching metadata"
        TorrentStatus.State.DOWNLOADING -> if (st.numPeers() == 0) "Finding peers" else "Downloading"
        TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING -> "Finishing"
        else -> "Starting"
    }

    // ── To and from other devices (see engine/link) ──

    /** A file of a torrent, and which places of it are here. Null: all of it, or nobody knows. */
    data class PackedFile(val index: Int, val file: File, val places: List<LongRange>?)

    /** A torrent to go on with elsewhere. [state] is what libtorrent knows about it, [done] how much of it that says is here. */
    class Packed(val torrent: ByteArray, val state: ByteArray?, val done: Long, val files: List<PackedFile>)

    /** Packs a torrent that is stopped. Null if it has no list of files yet. */
    fun pack(item: DownloadItem, linkOnly: Boolean): Packed? {
        // Its state was asked for when it was stopped. The answer comes in a moment.
        val until = clock() + 10_000
        while (item.infoHash != null && asked.containsKey(item.infoHash) && clock() < until) Thread.sleep(20)
        val torrent = DownloadStore.get(item.id)?.torrentFile?.let(::File)?.takeIf { it.isFile } ?: return null
        if (linkOnly) return Packed(torrent.readBytes(), null, -1, emptyList())
        val ti = TorrentInfo(torrent)
        val fs = ti.files()
        val files = (0 until fs.numFiles()).filter { !fs.padFileAt(it) }.associateWith { File(item.dir, fs.filePath(it)) }
        if (item.status == Status.COMPLETED) {
            if (files.any { (i, f) -> f.length() != fs.fileSize(i) }) throw com.surge.dm.engine.link.LinkException("Not all files of ${item.fileName} are in their folder any more")
            return Packed(torrent.readBytes(), null, -1, files.map { (i, f) -> PackedFile(i, f, null) })
        }
        val known = item.infoHash?.let { readProgress(item.id, Sha1Hash.parseHex(it), item.downloadedBytes, ti.swig()) }
        if (known != null) {
            val here = places(known.params, ti)
            var at = 0
            val packed = files.mapNotNull { (i, f) ->
                val start = fs.fileOffset(i); val end = start + fs.fileSize(i)
                while (at < here.size && here[at].last < start) at++
                val own = ArrayList<LongRange>()
                var k = at
                while (k < here.size && here[k].first < end) { own += maxOf(here[k].first, start) - start..minOf(here[k].last, end - 1) - start; k++ }
                if (f.exists()) PackedFile(i, f, own) else if (own.isEmpty()) null else PackedFile(i, f, null)
            }
            // A file is shorter than what should be in it: then libtorrent's word isn't worth anything.
            if (packed.none { p -> p.places == null || p.places.isNotEmpty() && p.file.length() <= p.places.last().last }) return Packed(torrent.readBytes(), known.raw, known.done, packed)
        }
        // As they are. The other device looks through them.
        return Packed(torrent.readBytes(), null, -1, files.filter { (_, f) -> f.length() > 0 }.map { (i, f) -> PackedFile(i, f, null) })
    }

    /** What of a torrent is here, as places in the long row that all its files make: whole pieces, and blocks of unfinished ones. */
    private fun places(p: add_torrent_params, ti: TorrentInfo): List<LongRange> {
        val size = ti.pieceLength().toLong(); val total = ti.totalSize()
        val all = ArrayList<LongRange>()
        val have = p.get_have_pieces()
        for (i in 0 until minOf(have.size(), ti.numPieces())) if (have.get_bit(i)) all += i * size until minOf((i + 1) * size, total)
        for ((i, blocks) in p.get_unfinished_pieces()) for (b in 0 until blocks.size()) if (blocks.get_bit(b)) {
            val from = i * size + b * BLOCK
            val to = minOf(from + BLOCK, (i + 1) * size, total)
            if (from < to) all += from until to
        }
        Reference.reachabilityFence(p) // its lists are read up to here
        all.sortBy { it.first }
        val joined = ArrayList<LongRange>()
        for (r in all) { val last = joined.lastOrNull(); if (last != null && r.first <= last.last + 1) joined[joined.lastIndex] = last.first..maxOf(last.last, r.last) else joined += r }
        return joined
    }

    /** The parts in which torrents go from one to another. */
    private const val BLOCK = 16 * 1024L

    /** What a .torrent file says: its files below the folder where it's put, and the names that libtorrent gives it. */
    class Plan(val name: String, val size: Long, val files: List<String>, val hashes: List<String>)

    fun plan(torrent: ByteArray): Plan {
        val ti = TorrentInfo(torrent)
        return contents(ti).let { c -> Plan(c.name, c.size, c.files.map { it.first }, names(ti.infoHashes().swig())) }
    }

    /** A torrent has come from another device, and its files are on the storage. Returns where its .torrent file is now. */
    fun takeIn(id: Long, torrent: ByteArray, state: ByteArray?, done: Long): String {
        if (state != null) { writeProgress(progressFile(id), state, done); writeProgress(safeFile(id), state, done) }
        return saveTorrentFile(id, torrent)
    }

    /** It didn't come after all. */
    fun forget(id: Long) { forgetProgress(id); File(torrentsDir, "$id.torrent").delete() }

    suspend fun run(id: Long) {
        val item = DownloadStore.get(id) ?: return
        openSession()
        updateIfRunning(id) {
            it.copy(status = Status.CONNECTING, error = null, speed = 0,
                startedAt = it.startedAt.takeIf { t -> t > 0 } ?: System.currentTimeMillis())
        }
        refreshUploads() // before any peer connects, not a moment later
        val dir = File(item.dir)
        if (!Storage.folder(dir)) {
            throw FatalDownloadException("Can't create ${Storage.pretty(dir.path)}.")
        }

        // 1. Add the torrent to the session, or wake it up if it is already there (paused).
        //    A magnet link goes in as it is: the same torrent first asks peers for the metadata and then
        //    downloads, keeping every peer it found. (Fetching the metadata separately and adding the torrent
        //    again afterwards, as older versions did, threw those peers away and could race the removal.)
        val fromFile: TorrentInfo? = item.torrentFile?.let(::File)?.takeIf { it.isFile }
            ?.let { f -> runCatching { TorrentInfo(f) }.getOrNull() }
        val magnet = item.url.takeIf { isMagnet(it) }?.let(::normalizeMagnet)
        val hash: Sha1Hash = when {
            fromFile != null -> nameOf(fromFile.infoHashes().swig())
            magnet != null -> runCatching { nameOf(AddTorrentParams.parseMagnetUri(magnet).infoHashes.swig()) }
                .getOrElse { throw FatalDownloadException("That magnet link isn't valid") }
            else -> throw FatalDownloadException("The .torrent file is missing or damaged. Add the torrent again.")
        }
        DownloadStore.update(id, persistNow = true) { it.copy(infoHash = hash.toHex(), resumable = true) }
        if (fromFile != null) {
            DownloadStore.update(id, persistNow = true) { it.copy(fileName = fromFile.name(), totalBytes = fromFile.totalSize()) }
        }

        withSession { s ->
            val existing = s.find(hash)?.takeIf { it.isValid }
            when {
                existing != null -> {
                    // After an error (storage full, say) it would stay stopped otherwise.
                    existing.swig().clear_error()
                    existing.setFlags(TorrentFlags.AUTO_MANAGED)
                    existing.resume()
                }
                fromFile != null -> s.swig().async_add_torrent(paramsFor(id, File(item.torrentFile!!), hash, dir))
                else -> s.download(magnet!!, dir, TorrentFlags.AUTO_MANAGED)
            }
        }

        // 2. A magnet link has no file list yet: wait until peers have sent it.
        val startedAt = System.currentTimeMillis()
        val baseActive = item.activeMs
        ask(hash) { _, h ->
            if (Prefs.sequential.value) h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            h.resume()
        }
        val contents = fromFile?.let(::contents) ?: awaitMetadata(id, hash, baseActive, startedAt).also { meta ->
            DownloadStore.update(id, persistNow = true) { it.copy(fileName = meta.name, totalBytes = meta.size) }
            // Keep a .torrent file, so a restart doesn't have to fetch the metadata again.
            writingTorrent[hash.toHex()] = id
            withTorrent(hash.toHex()) { _, h ->
                asked.merge(hash.toHex(), 1, Int::plus)
                runCatching { h.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
            }
            // libtorrent answers within milliseconds; wait a moment so a quick download can't stop the session first.
            repeat(40) { if (writingTorrent.containsKey(hash.toHex())) delay(50) }
            withSession(::saveState)
        }

        paths[id] = contents.files.map { it.first }

        // 3. Follow progress until every wanted byte is in.
        var spaceChecked = false
        // What is known to be here. If libtorrent knows of much less, it looks through the files before it goes on.
        var known = item.downloadedBytes
        var checked = false
        var savedDone = -1L
        var savedAt = clock()
        var alone = clock()
        while (true) {
            val (st, downloading, fileProgress) = ask(hash) { _, h ->
                Triple(
                    snapshot(h, contents.pieces), downloadingPieces(h),
                    runCatching { h.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrDefault(LongArray(0)),
                )
            }
            if (st.error != null) throw IOException(st.error)
            if (st.checking) checked = true
            if (st.downloading) {
                if (!checked && forgotMuch(known, st.done, contents.size, contents.pieceSize)) {
                    checked = true
                    withTorrent(hash.toHex()) { _, h -> runCatching { h.forceRecheck() } }
                    delay(200)
                    continue
                }
                if (st.done > known) { known = st.done; checked = false } else if (checked) known = st.done
            }
            if (st.downloading && !spaceChecked) {
                // What is there already has been counted by now.
                spaceChecked = true
                val missing = st.wanted - st.done
                val free = Storage.freeSpace(dir.path)
                if (free in 0 until missing) {
                    pause(id)
                    throw FatalDownloadException("Not enough space: needs ${formatBytes(missing)}, ${formatBytes(free)} free")
                }
            }

            LiveStore.update(id) {
                it.copy(
                    torrent = TorrentLive(
                        state = st.state,
                        peers = st.peers,
                        seeds = st.seeds,
                        connections = st.connections,
                        uploadRate = st.uploadRate,
                        numPieces = contents.pieces,
                        pieceSize = contents.pieceSize,
                        pieces = st.pieces,
                        downloadingPieces = downloading,
                        files = contents.files,
                        fileProgress = fileProgress,
                        peerList = st.peerList,
                        availability = st.availability,
                    ),
                    activeConnections = st.connections,
                )
            }
            LiveStore.pushSpeed(id, st.speed)
            val now = clock()
            if (!st.downloading || st.peers > 0) alone = now
            else if (now - alone >= ASK_AGAIN_MS) {
                alone = now
                withTorrent(hash.toHex()) { _, h -> runCatching { h.forceReannounce(); h.forceDHTAnnounce() } }
            }
            if (st.downloading && st.done != savedDone && now - savedAt >= saveEveryMs) {
                savedDone = st.done
                savedAt = now
                withTorrent(hash.toHex()) { _, h -> runCatching { askToSave(id, h, hash.toHex()) } }
            }
            updateIfRunning(id) {
                it.copy(
                    status = if (st.downloading) Status.DOWNLOADING else Status.CONNECTING,
                    // While the files are being checked, libtorrent counts from 0 again. That is not what is missing.
                    downloadedBytes = if (st.checking) it.downloadedBytes else st.done,
                    totalBytes = st.wanted.takeIf { t -> t > 0 } ?: it.totalBytes,
                    speed = st.speed,
                    uploadedBytes = st.uploaded,
                    activeMs = baseActive + (System.currentTimeMillis() - startedAt),
                )
            }
            if (st.wanted > 0 && st.done >= st.wanted && st.finished) break
            delay(1000)
        }

        // 4. Done. Keep sharing if the user wants to seed; otherwise stop, to save data and battery.
        val seed = withTorrent(hash.toHex()) { s, h ->
            if (Prefs.seedWhenFinished.value) {
                runCatching {
                    h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                    h.resume()
                }
                true
            } else {
                runCatching { s.remove(h) }
                false
            }
        } ?: false
        if (seed) {
            _seeding.update { it + id }
            watchSeeds()
        }
        val target = File(item.dir, contents.name)
        forgetProgress(id)
        Storage.scan(app, target)
        DownloadStore.update(id, persistNow = true) {
            it.copy(
                status = Status.COMPLETED, completedAt = System.currentTimeMillis(), speed = 0,
                downloadedBytes = it.totalBytes, mimeType = if (target.isFile) Storage.mimeOf(target.name) else null,
            )
        }
        LiveStore.update(id) { l -> l.copy(torrent = l.torrent?.copy(state = if (seed) "Seeding" else "Finished", peerList = emptyList())) }
        DownloadStore.get(id)?.let { Thumbs.completed(it); Notifier.completed(app, it) }
        if (seed) DownloadService.ensureRunning(app)
        stopIfIdle()
    }
}
