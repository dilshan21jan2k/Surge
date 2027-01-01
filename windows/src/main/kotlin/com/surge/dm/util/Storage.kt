package com.surge.dm.util

import com.surge.dm.data.Category
import com.surge.dm.data.categoryOf
import com.surge.dm.platform.Context
import com.surge.dm.platform.Native
import com.surge.dm.platform.Win
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

object Storage {
    /** Windows's own "Downloads", wherever it was moved to. */
    val defaultDir: String by lazy { File(Win.downloads() ?: File(System.getProperty("user.home"), "Downloads").path, "Surge").path }

    /**
     * Makes the folder if it isn't there. True if it is there afterwards, no matter who made it: several downloads
     * often start in the same moment, and "couldn't make it" can just mean that another one was faster.
     */
    @Synchronized fun folder(dir: File): Boolean = dir.isDirectory || dir.mkdirs() || dir.isDirectory

    fun canWrite(dir: String): Boolean = runCatching {
        val d = File(dir)
        folder(d)
        val probe = File(d, ".surge-${System.nanoTime()}.tmp")
        val ok = probe.createNewFile()
        probe.delete()
        ok
    }.getOrDefault(false)

    /** "name.ext", or "name (1).ext" etc. if that is taken. */
    fun uniqueFile(dir: File, name: String): File {
        fun free(f: File) = !f.exists() && !File(f.path + ".surge").exists()
        val first = File(dir, name)
        if (free(first)) return first
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val f = File(dir, "$base ($i)$ext")
            if (free(f)) return f
            i++
        }
    }

    fun pretty(path: String): String = path

    private fun existing(dir: String): File? { var f: File? = File(dir).absoluteFile; while (f != null && !f.exists()) f = f.parentFile; return f }

    @com.surge.dm.platform.VisibleForTesting internal var freeForTests: Long? = null

    fun freeSpace(dir: String): Long = freeForTests ?: existing(dir)?.usableSpace?.takeIf { it > 0 || existing(dir)!!.totalSpace > 0 } ?: -1

    fun totalSpace(dir: String): Long = existing(dir)?.totalSpace?.takeIf { it > 0 } ?: -1

    /** The oldest kind of disk, found on USB sticks, can't hold files of 4 GB and more. */
    fun tooBig(dir: String, size: Long): Boolean = size >= 0xFFFFFFFFL &&
        runCatching { Files.getFileStore(existing(dir)!!.toPath()).type().uppercase().let { it == "FAT32" || it == "FAT" || it == "VFAT" || it == "MSDOS" } }.getOrDefault(false)

    private val MIME = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "mov" to "video/quicktime", "avi" to "video/x-msvideo", "ts" to "video/mp2t", "3gp" to "video/3gpp",
        "flv" to "video/x-flv", "wmv" to "video/x-ms-wmv", "mpg" to "video/mpeg", "mpeg" to "video/mpeg", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "flac" to "audio/flac", "ogg" to "audio/ogg",
        "opus" to "audio/ogg", "wav" to "audio/x-wav", "wma" to "audio/x-ms-wma", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp", "bmp" to "image/bmp",
        "svg" to "image/svg+xml", "heic" to "image/heic", "avif" to "image/avif", "pdf" to "application/pdf", "epub" to "application/epub+zip", "txt" to "text/plain", "csv" to "text/csv", "srt" to "application/x-subrip",
        "vtt" to "text/vtt", "md" to "text/markdown", "rtf" to "text/rtf", "html" to "text/html", "json" to "application/json", "xml" to "text/xml", "doc" to "application/msword", "xls" to "application/vnd.ms-excel", "ppt" to "application/vnd.ms-powerpoint",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt" to "application/vnd.oasis.opendocument.text", "zip" to "application/zip", "rar" to "application/vnd.rar", "7z" to "application/x-7z-compressed", "gz" to "application/gzip", "tgz" to "application/gzip", "tar" to "application/x-tar",
        "bz2" to "application/x-bzip2", "xz" to "application/x-xz", "iso" to "application/x-iso9660-image", "exe" to "application/vnd.microsoft.portable-executable", "msi" to "application/x-msi", "apk" to "application/vnd.android.package-archive",
        "torrent" to "application/x-bittorrent",
    )
    private val EXT: Map<String, String> = MIME.entries.reversed().associate { it.value to it.key }

    fun mimeOf(name: String, fallback: String? = null): String = MIME[name.substringAfterLast('.', "").lowercase()] ?: fallback ?: "application/octet-stream"
    fun extensionOf(mime: String): String? = EXT[mime]

    /**
     * A finished file (or the files of a torrent) gets the mark "from the internet", as every browser gives it. Windows then
     * checks a program before its first start, and Office opens a document without running what's in it.
     */
    @Suppress("UNUSED_PARAMETER")
    fun scan(ctx: Context, file: File) {
        if (!Native.windows) return
        val all = if (file.isDirectory) file.walkTopDown().filter { it.isFile }.take(5000) else sequenceOf(file)
        all.filter { f -> categoryOf(f.name, null).let { it == Category.APP || it == Category.DOCUMENT || it == Category.ARCHIVE || it == Category.OTHER } }
            .forEach { f -> runCatching { val at = f.lastModified(); FileOutputStream("${f.path}:Zone.Identifier").use { it.write("[ZoneTransfer]\r\nZoneId=3\r\n".toByteArray()) }; f.setLastModified(at) } }
    }

    /** Not for people to see: it comes and goes with the download. */
    fun hide(f: File) { if (Native.windows) runCatching { Files.setAttribute(f.toPath(), "dos:hidden", true) } }
}
