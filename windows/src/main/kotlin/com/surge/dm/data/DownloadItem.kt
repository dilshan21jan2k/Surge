package com.surge.dm.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Kind {
    HTTP,
    TORRENT,
    /** A streamed video (HLS or DASH): many small pieces, joined into one file. */
    STREAM,
}

/**
 * The kinds of song files to choose from, each with its sizes in kbps, best first. M4A and Opus are what YouTube has;
 * MP3 is made from them. Nearly every song has the [rates]; a few also have a better one, the [rare] one.
 */
enum class SoundFormat(val label: String, val ext: String, val mime: String, val rates: List<Int>, val rare: List<Int> = emptyList()) {
    M4A("M4A", "m4a", "audio/mp4", listOf(128, 48), listOf(256)),
    OPUS("Opus", "opus", "audio/ogg", listOf(130, 65, 50), listOf(256)),
    MP3("MP3", "mp3", "audio/mpeg", listOf(320, 256, 192, 128));

    companion object {
        /** In place of a number of kbps: the highest quality there is. */
        const val BEST = 9999
    }
}

/**
 * The quality chosen for a stream. For HLS, [video] and [audio] are the links of the two playlists; for DASH
 * they are the names of the versions inside the manifest. [audio] is null when the sound is in the picture's pieces.
 */
data class StreamPick(
    val dash: Boolean,
    val video: String?,
    val audio: String?,
    val label: String = "",
    val bandwidth: Long = 0,
    val seconds: Double = 0.0,
    /**
     * The download's link is the video's own page (on YouTube or another site), not a playlist. Where the video really is gets looked
     * up when it starts, because such links only work for some hours. [height] is the wished size: 1080 for "1080p".
     */
    val page: Boolean = false,
    val height: Int = 0,
    /** Which video, if the page has several: 1 for the first. */
    val part: Int = 0,
    /** For the sound alone: which kind of file it becomes, and how many kbps are wished. Null: as the site has it. */
    val format: SoundFormat? = null,
    val kbps: Int = 0,
)

enum class Status {
    QUEUED, CONNECTING, DOWNLOADING, SAVING, PAUSED, COMPLETED, FAILED;

    val isActive: Boolean
        get() = this == QUEUED || this == CONNECTING || this == DOWNLOADING || this == SAVING
}

enum class Category { VIDEO, MUSIC, IMAGE, DOCUMENT, APP, ARCHIVE, TORRENT, OTHER }

/**
 * One part of the file, fetched by one connection.
 * [end] is inclusive and -1 while the size is unknown.
 */
data class Segment(val start: Long, val end: Long, val done: Long = 0) {
    val length: Long get() = if (end < 0) -1 else end - start + 1
    val complete: Boolean get() = end >= 0 && done >= length
}

data class DownloadItem(
    val id: Long,
    val kind: Kind = Kind.HTTP,
    /** http(s) link, or the magnet link for torrents */
    val url: String,
    val fileName: String,
    val dir: String,
    val threads: Int,
    val createdAt: Long,
    val status: Status = Status.QUEUED,
    val totalBytes: Long = -1,
    val downloadedBytes: Long = 0,
    val segments: List<Segment> = emptyList(),
    val resumable: Boolean = false,
    val mimeType: String? = null,
    val speed: Long = 0,
    val error: String? = null,
    val startedAt: Long = 0,
    val completedAt: Long = 0,
    /** Time spent actually downloading, for the average speed. */
    val activeMs: Long = 0,
    val referer: String? = null,
    val cookies: String? = null,
    val userAgent: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val authUser: String? = null,
    val authPass: String? = null,
    /** Expected hash as "SHA-256:abcd…", checked when the download finishes. */
    val checksum: String? = null,
    val checksumOk: Boolean? = null,
    val torrentFile: String? = null,
    val infoHash: String? = null,
    val uploadedBytes: Long = 0,
    /** Place in the queue: lower goes first. "Start now" and resumes go to the front, "Add to queue" to the back. */
    val queueKey: Long = 0,
    /** While waiting to try again after an error: when the next try starts (wall clock). */
    val retryAt: Long = 0,
    /** Tries in a row that failed without making progress. */
    val autoRetries: Int = 0,
    /**
     * Was downloading when Surge was shut down (by hand or by the scheduled stop): it waits, paused, and
     * continues by itself at the next scheduled start (or when Surge opens again, if no start is set).
     */
    val held: Boolean = false,
    /** For [Kind.STREAM]: which quality to save, and how many of its pieces are here. */
    val stream: StreamPick? = null,
    val pieces: Int = 0,
    val piecesDone: Int = 0,
    /** Address of a preview picture, if the page it was found on had one. */
    val picture: String? = null,
    /** Address of the same picture as big as the site has it, for the details. */
    val poster: String? = null,
    /** The name was made from the address, until the site says what it's called. */
    val guessed: Boolean = false,
) {
    /** Waiting to try again by itself after an error. */
    val retrying: Boolean get() = status == Status.QUEUED && error != null

    val file: File get() = File(dir, fileName)
    val tempFile: File get() = File(dir, "$fileName.surge")

    val progress: Float
        get() = if (pieces > 1 && status != Status.COMPLETED) (piecesDone.toFloat() / pieces).coerceIn(0f, 1f)
        else if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        else if (status == Status.COMPLETED) 1f else 0f

    val category: Category
        get() = if (kind == Kind.TORRENT && fileName.substringAfterLast('.', "").length !in 2..4) Category.TORRENT
        else if (fileName.isBlank() && stream?.page == true) (if (stream.format != null) Category.MUSIC else Category.VIDEO) // its name comes when it starts
        else categoryOf(fileName, mimeType)

    val host: String
        get() = if (kind == Kind.TORRENT) "BitTorrent"
        else runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.") ?: url

    val averageSpeed: Long
        get() = if (activeMs > 1000) downloadedBytes * 1000 / activeMs else speed

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind.name); put("url", url); put("fileName", fileName); put("dir", dir)
        put("threads", threads); put("createdAt", createdAt); put("status", status.name)
        put("totalBytes", totalBytes); put("downloadedBytes", downloadedBytes); put("resumable", resumable)
        put("startedAt", startedAt); put("completedAt", completedAt); put("activeMs", activeMs)
        put("uploadedBytes", uploadedBytes)
        if (queueKey != 0L) put("queueKey", queueKey)
        if (retryAt != 0L) put("retryAt", retryAt)
        if (autoRetries != 0) put("autoRetries", autoRetries)
        if (held) put("held", true)
        stream?.let { s ->
            put("stream", JSONObject().apply {
                put("dash", s.dash); putOpt("video", s.video); putOpt("audio", s.audio); put("label", s.label)
                put("bandwidth", s.bandwidth); put("seconds", s.seconds)
                if (s.page) { put("page", true); put("height", s.height); if (s.part > 0) put("part", s.part) }
                s.format?.let { put("format", it.name); put("kbps", s.kbps) }
            })
            put("pieces", pieces); put("piecesDone", piecesDone)
        }
        put("segments", JSONArray().apply {
            segments.forEach { put(JSONArray().put(it.start).put(it.end).put(it.done)) }
        })
        if (headers.isNotEmpty()) put("headers", JSONObject(headers as Map<*, *>))
        checksumOk?.let { put("checksumOk", it) }
        putOpt("picture", picture); putOpt("poster", poster)
        if (guessed) put("guessed", true)
        putOpt("mimeType", mimeType); putOpt("error", error)
        putOpt("referer", referer); putOpt("cookies", cookies); putOpt("userAgent", userAgent)
        putOpt("authUser", authUser); putOpt("authPass", authPass); putOpt("checksum", checksum)
        putOpt("torrentFile", torrentFile); putOpt("infoHash", infoHash)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadItem {
            fun str(k: String): String? = if (o.has(k) && !o.isNull(k)) o.getString(k) else null
            val segs = o.optJSONArray("segments")?.let { a ->
                List(a.length()) { i -> a.getJSONArray(i).let { Segment(it.getLong(0), it.getLong(1), it.getLong(2)) } }
            } ?: emptyList()
            val headers = o.optJSONObject("headers")?.let { h -> h.keys().asSequence().associateWith { h.getString(it) } }
                ?: emptyMap()
            return DownloadItem(
                id = o.getLong("id"),
                kind = runCatching { Kind.valueOf(o.getString("kind")) }.getOrDefault(Kind.HTTP),
                url = o.getString("url"),
                fileName = o.optString("fileName"),
                dir = o.optString("dir"),
                threads = o.optInt("threads", 8),
                createdAt = o.optLong("createdAt"),
                status = runCatching { Status.valueOf(o.getString("status")) }.getOrDefault(Status.PAUSED),
                totalBytes = o.optLong("totalBytes", -1),
                downloadedBytes = o.optLong("downloadedBytes"),
                segments = segs,
                resumable = o.optBoolean("resumable"),
                mimeType = str("mimeType"),
                error = str("error"),
                startedAt = o.optLong("startedAt"),
                completedAt = o.optLong("completedAt"),
                activeMs = o.optLong("activeMs"),
                referer = str("referer"),
                cookies = str("cookies"),
                userAgent = str("userAgent"),
                headers = headers,
                authUser = str("authUser"),
                authPass = str("authPass"),
                checksum = str("checksum"),
                checksumOk = if (o.has("checksumOk")) o.getBoolean("checksumOk") else null,
                torrentFile = str("torrentFile"),
                infoHash = str("infoHash"),
                uploadedBytes = o.optLong("uploadedBytes"),
                queueKey = o.optLong("queueKey"),
                retryAt = o.optLong("retryAt"),
                autoRetries = o.optInt("autoRetries"),
                held = o.optBoolean("held"),
                stream = o.optJSONObject("stream")?.let { s ->
                    fun link(k: String) = if (s.has(k) && !s.isNull(k)) s.getString(k) else null
                    StreamPick(s.optBoolean("dash"), link("video"), link("audio"), s.optString("label"), s.optLong("bandwidth"), s.optDouble("seconds", 0.0), s.optBoolean("page"), s.optInt("height"), s.optInt("part"),
                        SoundFormat.entries.firstOrNull { it.name == s.optString("format") }, s.optInt("kbps"))
                },
                pieces = o.optInt("pieces"),
                piecesDone = o.optInt("piecesDone"),
                picture = str("picture"),
                poster = str("poster"),
                guessed = o.optBoolean("guessed"),
            )
        }
    }
}

private val VIDEO = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp", "flv", "ts", "wmv", "mpg", "mpeg")
private val MUSIC = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr")
private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "avif")
private val DOCS = setOf("pdf", "doc", "docx", "srt", "vtt", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv", "odt", "rtf", "md")
private val APPS = setOf("apk", "apks", "xapk", "apkm", "aab", "exe", "msi", "dmg", "deb")
private val ARCHIVES = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso")

fun categoryOf(name: String, mime: String?): Category {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        ext in VIDEO -> Category.VIDEO
        ext in MUSIC -> Category.MUSIC
        ext in IMAGE -> Category.IMAGE
        ext in DOCS -> Category.DOCUMENT
        ext in APPS -> Category.APP
        ext in ARCHIVES -> Category.ARCHIVE
        ext == "torrent" -> Category.TORRENT
        mime == null -> Category.OTHER
        mime.startsWith("video/") -> Category.VIDEO
        mime.startsWith("audio/") -> Category.MUSIC
        mime.startsWith("image/") -> Category.IMAGE
        mime.startsWith("text/") || mime == "application/pdf" -> Category.DOCUMENT
        mime == "application/vnd.android.package-archive" -> Category.APP
        mime.contains("zip") || mime.contains("compressed") -> Category.ARCHIVE
        else -> Category.OTHER
    }
}
