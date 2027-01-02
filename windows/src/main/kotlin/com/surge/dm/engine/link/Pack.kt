package com.surge.dm.engine.link

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.StreamDownloader
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.platform.Context
import com.surge.dm.platform.moveTo
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.sanitizeFileName
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Base64

// Nearly the same in Surge for Android. What differs there: where the pieces of a video are kept, and how a file is renamed.

/** What the other device has to know about a download to fetch it. */
private val LINK = listOf("kind", "url", "fileName", "threads", "stream", "headers", "picture", "guessed", "mimeType", "referer", "cookies", "userAgent", "authUser", "authPass", "checksum")
/** And to go on with it. */
private val PROGRESS = listOf("totalBytes", "downloadedBytes", "resumable", "segments", "pieces", "piecesDone", "activeMs", "checksumOk", "infoHash")

private fun describe(item: DownloadItem, linkOnly: Boolean): JSONObject {
    val all = item.toJson()
    return JSONObject().apply {
        (if (linkOnly) LINK else LINK + PROGRESS).forEach { k -> if (all.has(k)) put(k, all.get(k)) }
        putOpt("art", item.poster)
        if (!linkOnly && item.status == Status.COMPLETED) put("finished", true)
    }
}

/** The places of an unfinished file that are here. */
internal fun placesOf(segments: List<Segment>, size: Long): List<LongRange> {
    val places = ArrayList<LongRange>()
    for (s in segments.filter { it.done > 0 }.sortedBy { it.start }) {
        val end = minOf(s.start + s.done, size)
        val last = places.lastOrNull()
        if (end <= s.start) continue
        if (last != null && s.start <= last.last + 1) places[places.lastIndex] = last.first..maxOf(last.last, end - 1) else places += s.start until end
    }
    return places
}

/** A download that goes to another device. [linkOnly]: without what is here of it. */
internal class Departure(private val app: Context, override val itemId: Long, private val linkOnly: Boolean, move: Boolean) : Outgoing {
    private fun finished() = DownloadStore.get(itemId)?.status == Status.COMPLETED

    override val title: String = DownloadStore.get(itemId)?.let { it.fileName.ifBlank { it.url } }.orEmpty()
    /** A finished file doesn't go away just because its link was sent. */
    override val move: Boolean = move && !(linkOnly && finished())

    override fun open(): Pack {
        // Paused, and nobody writes to its files any more. Its link alone can go while it's being downloaded.
        val item = if (linkOnly && !move) DownloadStore.get(itemId) ?: throw LinkException("This download isn't in the list any more") else DownloadEngine.lend(itemId)
        val torrent = if (item.kind == Kind.TORRENT) TorrentEngine.pack(item, linkOnly) else null
        val parts = if (linkOnly) emptyList() else when {
            torrent != null -> buildList {
                torrent.state?.let { add(Part("state", it.size.toLong(), bytes = it)) }
                torrent.files.forEach { (index, file, places) -> add(Part("file", file.length().takeIf { places != null || file.exists() } ?: 0, index = index, ranges = places, file = file)) }
            }
            item.kind == Kind.TORRENT -> emptyList() // a magnet link that hasn't found anybody yet
            item.status == Status.COMPLETED -> {
                if (!item.file.isFile) throw LinkException("${item.fileName} isn't in its folder any more")
                listOf(Part("file", item.file.length(), file = item.file))
            }
            item.kind == Kind.STREAM -> StreamDownloader.tempDir(app, item).listFiles { f -> PIECE.matches(f.name) }.orEmpty().sortedBy { it.name }.map { Part("piece", it.length(), it.name, file = it) }
            item.downloadedBytes > 0 && item.fileName.isNotBlank() && item.segments.isNotEmpty() -> {
                if (!item.tempFile.isFile) throw LinkException("The unfinished file isn't in its folder any more. You can still send only the link.")
                val size = item.tempFile.length()
                listOf(Part("part", size, ranges = placesOf(item.segments, size), file = item.tempFile))
            }
            else -> emptyList()
        }
        val bare = parts.isEmpty()
        val o = describe(item, bare)
        torrent?.let { o.put("torrent", Base64.getEncoder().encodeToString(it.torrent)); if (!bare) o.put("stateDone", it.done) }
        if (bare && item.url.isBlank() && torrent == null) throw LinkException("This download has no link that could be sent")
        return Pack(o, parts, bare)
    }

    override fun delivered() {
        if (move && !(linkOnly && finished())) DownloadEngine.handOver(itemId) else DownloadEngine.giveBack(itemId)
    }
    override fun returned() = DownloadEngine.giveBack(itemId)

    companion object {
        /** What StreamDownloader calls the pieces of a video, and its notes about them. */
        internal val PIECE = Regex("""[A-Za-z]{1,10}\d{5,9}(\.part)?|[A-Za-z]{1,10}\.(bin|txt)""")
    }
}

/** A download that comes from another device. Nothing of it is in the list before all of it is here. */
internal class Arrival(private val app: Context, private val offer: Offer) : Incoming {
    private val id = DownloadEngine.newId()
    private val came = offer.item
    private val finished = came.optBoolean("finished")
    private val item: DownloadItem
    private val plan: TorrentEngine.Plan?
    private val torrent: ByteArray? = came.optString("torrent").takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) }
    /** Folders made for it, the innermost first. They go again if it doesn't arrive. */
    private val folders = ArrayList<File>()
    override val files: List<File>
    override val title: String get() = item.fileName.ifBlank { item.url }

    /** The download as it is in the list, once it has arrived. */
    val result: DownloadItem get() = DownloadStore.get(id) ?: item
    private val note = File(notes(app), "$id")

    init {
        if (Kind.entries.none { it.name == came.optString("kind") }) throw LinkException(OLD)
        // Only what belongs there: where files are on this computer isn't for others to say.
        val known = JSONObject().apply { (LINK + PROGRESS).forEach { k -> if (came.has(k)) put(k, came.get(k)) } }
        if (came.has("art")) known.put("poster", came.get("art"))
        val wanted = DownloadItem.fromJson(known.put("id", id).put("createdAt", System.currentTimeMillis()))
        val home = File(Prefs.receiveDir.value.ifBlank { Prefs.downloadDir.value })
        plan = torrent?.let { t -> runCatching { TorrentEngine.plan(t) }.getOrElse { throw LinkException("The .torrent file is damaged") } }
        if (plan != null && DownloadStore.items.value.any { it.kind == Kind.TORRENT && it.infoHash in plan.hashes }) throw LinkException("This torrent is already in the list on the other device")
        if (!Storage.folder(home)) throw LinkException("The other device can't write to ${Storage.pretty(home.path)}")
        // Room for all of it, and not only for what comes now.
        val need = maxOf(offer.bytes, if (finished) 0 else offer.bytes - wanted.downloadedBytes + maxOf(wanted.totalBytes, 0))
        val free = Storage.freeSpace(home.path)
        if (!offer.linkOnly && free in 0 until need) throw LinkException("Not enough space on the other device: needs ${formatBytes(need)}, ${formatBytes(free)} free")

        val name = wanted.fileName.ifBlank { null }?.let(::sanitizeFileName)
        when {
            plan != null -> {
                // Files with this name belong to something else: it gets a folder of its own.
                val dir = if (offer.linkOnly || !File(home, plan.name).exists()) home else Storage.uniqueFile(home, plan.name)
                item = wanted.copy(dir = dir.path, fileName = plan.name, infoHash = if (offer.linkOnly) null else plan.hashes.first())
                files = offer.parts.map { p ->
                    when (p.role) {
                        "file" -> File(dir, plan.files.getOrNull(p.index) ?: throw LinkException("The torrent has other files"))
                        "state" -> File(notes(app), "$id.state")
                        else -> throw LinkException(OLD)
                    }
                }
            }
            offer.linkOnly -> { item = wanted.copy(dir = home.path, fileName = name.orEmpty()); files = emptyList() }
            finished || offer.parts.any { it.role == "part" } -> {
                if (offer.parts.size != 1) throw LinkException(OLD)
                item = wanted.copy(dir = home.path, fileName = Storage.uniqueFile(home, name ?: "download").name)
                files = listOf(item.tempFile)
            }
            else -> {
                if (wanted.kind != Kind.STREAM || offer.parts.any { it.role != "piece" || !Departure.PIECE.matches(it.name) && it.name != "version.txt" }) throw LinkException(OLD)
                item = wanted.copy(dir = home.path, fileName = name.orEmpty())
                files = offer.parts.map { File(StreamDownloader.tempDir(app, item), it.name) }
            }
        }
        if (files.toSet().size != files.size || files.any { it.exists() }) throw LinkException("There are files with the same names already")
        for (f in files) {
            var d = f.parentFile
            val fresh = ArrayList<File>()
            while (d != null && !d.exists() && d !in folders) { fresh += d; d = d.parentFile }
            folders.addAll(0, fresh)
        }
        // If Surge is ended in the middle, this says what to clean up.
        note.parentFile?.mkdirs()
        note.writeText(JSONArray().put(JSONArray((files + listOfNotNull(item.file.takeIf { finished && plan == null })).map { it.path })).put(JSONArray(folders.map { it.path })).toString())
    }

    override fun finish() {
        var done = item
        when {
            plan != null -> {
                val state = offer.parts.indexOfFirst { it.role == "state" }.takeIf { it >= 0 }?.let { files[it].readBytes() }
                done = done.copy(torrentFile = TorrentEngine.takeIn(id, torrent!!, state, came.optLong("stateDone", -1)), totalBytes = plan.size, resumable = true)
            }
            // First of all: a finished video is one file, and not in pieces any more.
            finished -> if (!item.tempFile.moveTo(item.file)) throw IOException("Can't write to ${Storage.pretty(item.dir)}")
            item.kind == Kind.STREAM && files.isNotEmpty() -> Storage.hide(StreamDownloader.tempDir(app, item))
        }
        if (finished) done = done.copy(status = Status.COMPLETED, completedAt = System.currentTimeMillis(), downloadedBytes = done.totalBytes)
        try { DownloadEngine.takeIn(done) } catch (e: Exception) {
            if (finished && plan == null) item.file.delete()
            if (plan != null) TorrentEngine.forget(id)
            throw e
        }
        if (finished) Storage.scan(app, done.file)
        File(notes(app), "$id.state").delete()
        note.delete()
    }

    override fun drop() = clean(files, folders, note)

    companion object {
        private const val OLD = "The other device needs a newer version of Surge for this"
        private fun notes(app: Context) = File(app.noBackupFilesDir, "arriving")

        private fun clean(files: List<File>, folders: List<File>, note: File) {
            files.forEach { it.delete() }
            folders.forEach { it.delete() } // only if it's empty
            note.delete()
        }

        /** Surge 1.0.9 left finished videos that came from another device under the name they have while they arrive. */
        fun nameVideos() = DownloadStore.items.value
            .filter { it.kind == Kind.STREAM && it.status == Status.COMPLETED && it.fileName.isNotBlank() && !it.file.exists() && it.tempFile.isFile && it.tempFile.length() == it.totalBytes }
            .forEach { it.tempFile.moveTo(it.file) }

        /** What was on its way when Surge was ended. */
        fun cleanUp(app: Context) = notes(app).listFiles()?.filter { it.extension != "state" }?.forEach { note ->
            val (files, folders) = runCatching { JSONArray(note.readText()).let { a -> List(2) { i -> a.getJSONArray(i).let { l -> List(l.length()) { File(l.getString(it)) } } } } }.getOrDefault(listOf(emptyList(), emptyList()))
            if (note.name.toLongOrNull()?.let(DownloadStore::get) == null) clean(files, folders, note) else note.delete()
        }
    }
}
