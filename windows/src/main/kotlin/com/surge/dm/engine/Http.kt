package com.surge.dm.engine

import com.surge.dm.util.formatBytes
import com.surge.dm.data.DownloadItem
import com.surge.dm.util.FileNames
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Errors that retrying won't fix (404, 403, server refuses ranges, no space...). [code] is the HTTP status, if any. */
class FatalDownloadException(message: String, val code: Int = 0) : Exception(message)

/**
 * The server is busy or briefly down (429 "too many requests", 503, 502, 504...). Trying again later works;
 * [afterMs] is how long the server asked us to wait (Retry-After), or -1.
 */
class RetryLaterException(message: String, val code: Int, val afterMs: Long = -1) : IOException(message)

/** The server answered with a redirect to a magnet link (common on torrent sites' "download" buttons). */
class MagnetRedirectException(val magnet: String) : Exception("This link leads to a magnet link, not a file")

/** What a "link to a .torrent file" turned out to be. */
sealed interface TorrentLink {
    class File(val bytes: ByteArray) : TorrentLink
    data class Magnet(val uri: String) : TorrentLink
}

data class RequestSpec(
    val url: String,
    val referer: String? = null,
    val cookies: String? = null,
    val userAgent: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val user: String? = null,
    val pass: String? = null,
)

fun DownloadItem.spec() = RequestSpec(url, referer, cookies, userAgent, headers, authUser, authPass)

data class ProbeResult(
    val size: Long,
    val resumable: Boolean,
    val fileName: String,
    val mime: String?,
    val host: String,
    /** Where redirects ended up. */
    val url: String = "",
    /** The server itself said what the file is called (so it means it as a download). */
    val named: Boolean = false,
)

/** A web page or playlist as it arrived. [url] is where redirects ended up: links inside are relative to it. */
class Page(val bytes: ByteArray, val url: String, val type: String, val charset: String?, val cookies: String? = null)

object Http {
    const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
    /** Some pages say more to a computer. (The phone app says it is a phone otherwise.) */
    const val DESKTOP_UA = DEFAULT_UA

    /** What a browser accepts when it opens a page. */
    const val HTML = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"

    /**
     * What a browser says along with the address when someone opens a page in it. Some sites (Facebook is one) answer
     * "bad request" to whoever calls itself a browser and leaves this out.
     */
    val LIKE_A_BROWSER = mapOf(
        "Accept" to HTML, "Accept-Language" to "en-US,en;q=0.9", "Upgrade-Insecure-Requests" to "1",
        "Sec-Fetch-Site" to "none", "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-User" to "?1", "Sec-Fetch-Dest" to "document",
    )

    /** Asks a question in JSON and returns the answer. */
    fun ask(url: String, json: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15_000): String {
        val c = com.surge.dm.platform.Net.open(URL(url))
        try {
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("User-Agent", DEFAULT_UA)
            c.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(json.toByteArray()) }
            checkResponse(c)
            return String(c.inputStream.use { it.readNBytesCompat(12 shl 20) })
        } finally {
            c.disconnect()
        }
    }

    /** Opens a connection, following redirects by hand so http <-> https hops work too. */
    fun open(spec: RequestSpec, range: String?, method: String = "GET", timeoutMs: Int = 0): HttpURLConnection {
        var url = URL(spec.url)
        repeat(10) {
            val c = com.surge.dm.platform.Net.open(url).apply {
                connectTimeout = if (timeoutMs > 0) timeoutMs else 20_000
                readTimeout = if (timeoutMs > 0) timeoutMs else 30_000
                instanceFollowRedirects = false
                requestMethod = method
                setRequestProperty("User-Agent", spec.userAgent?.takeIf { it.isNotBlank() } ?: DEFAULT_UA)
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Encoding", "identity")
                spec.referer?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Referer", it) }
                spec.cookies?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Cookie", it) }
                if (!spec.user.isNullOrEmpty()) {
                    val token = java.util.Base64.getEncoder().encodeToString("${spec.user}:${spec.pass.orEmpty()}".toByteArray())
                    setRequestProperty("Authorization", "Basic $token")
                }
                spec.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                range?.let { setRequestProperty("Range", it) }
            }
            val code = c.responseCode
            if (code in 300..399 && code != 304) {
                val location = c.getHeaderField("Location")
                c.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect without a location")
                if (location.trim().startsWith("magnet:", ignoreCase = true)) throw MagnetRedirectException(location.trim())
                url = URL(url, location)
            } else {
                return c
            }
        }
        throw IOException("Too many redirects")
    }

    fun checkStatus(code: Int, retryAfter: String? = null) {
        val wait = parseRetryAfter(retryAfter)
        when {
            code in 200..299 -> Unit
            code == 401 -> throw FatalDownloadException("Login required (HTTP 401). Add a username and password under Advanced.", code)
            code == 403 -> throw FatalDownloadException("Access denied (HTTP 403). The link may have expired.", code)
            code == 404 || code == 410 -> throw FatalDownloadException("File not found (HTTP $code)", code)
            code == 416 -> throw FatalDownloadException("The server rejected the byte range (HTTP 416)", code)
            code == 429 -> throw RetryLaterException("Server busy, too many requests (HTTP 429)", code, wait)
            code == 408 || code == 425 -> throw RetryLaterException("Server timed out (HTTP $code)", code, wait)
            code in 400..499 -> throw FatalDownloadException("Request rejected (HTTP $code)", code)
            code == 503 -> throw RetryLaterException("Server unavailable (HTTP 503)", code, wait)
            else -> throw RetryLaterException("Server error (HTTP $code)", code, wait)
        }
    }

    /** Checks the answer of an open connection, including the server's Retry-After wish. */
    fun checkResponse(c: HttpURLConnection) = checkStatus(c.responseCode, c.getHeaderField("Retry-After"))

    /** "120" (seconds) or an HTTP date, in milliseconds from now; -1 if missing or unreadable. */
    fun parseRetryAfter(value: String?): Long {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) return -1
        v.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
        return runCatching {
            val f = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
            (f.parse(v)!!.time - System.currentTimeMillis()).coerceAtLeast(0)
        }.getOrDefault(-1)
    }

    /** "bytes 200-999/1000": where the answer begins (-1 if it isn't said) and how big the whole file is (-1 if unknown). */
    fun contentRange(c: HttpURLConnection): Pair<Long, Long> {
        val m = Regex("(?:(\\d+)-\\d+|\\*)/(\\d+|\\*)").find(c.getHeaderField("Content-Range").orEmpty()) ?: return -1L to -1L
        return (m.groupValues[1].toLongOrNull() ?: -1L) to (m.groupValues[2].toLongOrNull() ?: -1L)
    }

    /** The rest of a file must begin where it was left, and belong to the same file. */
    fun checkContinues(c: HttpURLConnection, from: Long, size: Long) {
        val (start, total) = contentRange(c)
        if (size > 0 && total > 0 && total != size) {
            throw FatalDownloadException("The file on the server has changed since this download began, so the rest doesn't fit. Use Download again to get the new one.")
        }
        if (start >= 0 && start != from) throw IOException("The server sent another part of the file than Surge asked for")
    }

    /** This little is fetched once more without asking. Anything bigger is only started over if the user says so. */
    const val SMALL = 4L shl 20

    fun cantContinue(have: Long) = FatalDownloadException(
        "This server can't continue a stopped download. The ${formatBytes(have)} so far are kept, but the file only works if all of it is downloaded again: use Download again."
    )

    /** Asks for the first byte only, to learn the size, the name, and whether parts are supported. */
    fun probe(spec: RequestSpec, timeoutMs: Int = 0): ProbeResult {
        val c = open(spec, "bytes=0-0", timeoutMs = timeoutMs)
        try {
            val code = c.responseCode
            checkResponse(c)
            val mime = c.contentType?.substringBefore(';')?.trim()?.lowercase()
                ?.takeIf { it.isNotBlank() && it != "application/octet-stream" && it != "binary/octet-stream" }
            val size: Long
            val resumable: Boolean
            if (code == 206) {
                size = c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1
                resumable = size > 0
            } else {
                size = c.contentLengthLong
                resumable = false
            }
            val finalUrl = c.url.toString()
            var disposition = c.getHeaderField("Content-Disposition")
            // Some servers only name the file on a plain request; ask once more if the link itself has no name.
            if (mime != "text/html" && FileNames.fromContentDisposition(disposition) == null && !FileNames.linkHasName(finalUrl, spec.url)) {
                headDisposition(spec)?.let { disposition = it }
            }
            val name = FileNames.choose(disposition, finalUrl, spec.url, mime)
            return ProbeResult(size, resumable, name, mime, c.url.host.removePrefix("www."), finalUrl, FileNames.fromContentDisposition(disposition) != null)
        } finally {
            c.disconnect()
        }
    }

    private fun headDisposition(spec: RequestSpec): String? = runCatching {
        val h = open(spec, null, "HEAD")
        try {
            if (h.responseCode in 200..299) h.getHeaderField("Content-Disposition") else null
        } finally {
            h.disconnect()
        }
    }.getOrNull()

    /** Loads a web page or a playlist, unpacking it if the server compressed it anyway. */
    fun fetchPage(spec: RequestSpec, accept: String? = null, limit: Int = 12 shl 20, timeoutMs: Int = 15_000): Page {
        val more = (if (accept == null) LIKE_A_BROWSER.let { if (spec.referer.isNullOrBlank()) it else it + ("Sec-Fetch-Site" to "cross-site") } else mapOf("Accept" to accept)).filterKeys { k -> spec.headers.keys.none { it.equals(k, true) } }
        val c = open(spec.copy(headers = more + spec.headers), null, timeoutMs = timeoutMs)
        try {
            checkResponse(c)
            var bytes = c.inputStream.use { it.readNBytesCompat(limit) }
            if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
                bytes = java.util.zip.GZIPInputStream(bytes.inputStream()).use { it.readNBytesCompat(limit) }
            }
            val type = c.contentType.orEmpty()
            return Page(
                bytes, c.url.toString(), type.substringBefore(';').trim().lowercase(),
                Regex("charset=\"?([\\w\\-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1),
                // What the site asks a browser to remember; its download links may expect it.
                c.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }
                    .map { it.substringBefore(';').trim() }.filter { '=' in it }.distinctBy { it.substringBefore('=') }.joinToString("; ").ifBlank { null },
            )
        } finally {
            c.disconnect()
        }
    }

    /** A playlist's text, and the address its links are relative to. */
    fun fetchText(spec: RequestSpec, timeoutMs: Int = 0): Pair<String, String> =
        fetchPage(spec, "*/*", 24 shl 20, timeoutMs).let { String(it.bytes, Charsets.UTF_8) to it.url }

    fun fetchBytes(spec: RequestSpec, limit: Int = 20 shl 20): ByteArray {
        val c = open(spec, null)
        try {
            checkResponse(c)
            val bytes = c.inputStream.use { it.readNBytesCompat(limit + 1) }
            if (bytes.size > limit) throw FatalDownloadException("File is too large")
            return bytes
        } finally {
            c.disconnect()
        }
    }

    /**
     * Loads a .torrent file from a link. Handles what torrent sites tend to do: redirect to a magnet link,
     * send the file gzip-compressed even when asked not to, or show a web page (login, captcha) instead.
     */
    fun fetchTorrent(spec: RequestSpec): TorrentLink {
        val torrentSpec = if (spec.headers.keys.any { it.equals("Accept", true) }) spec
        else spec.copy(headers = spec.headers + ("Accept" to "application/x-bittorrent, */*"))
        val c = try {
            open(torrentSpec, null)
        } catch (e: MagnetRedirectException) {
            return TorrentLink.Magnet(e.magnet)
        }
        try {
            checkResponse(c)
            val type = c.contentType.orEmpty().lowercase()
            var bytes = c.inputStream.use { it.readNBytesCompat((10 shl 20) + 1) }
            if (bytes.size > 10 shl 20) throw FatalDownloadException("That file is too large to be a .torrent file")
            if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
                bytes = java.util.zip.GZIPInputStream(bytes.inputStream()).use { it.readNBytesCompat((10 shl 20) + 1) }
            }
            val text = bytes.take(512).toByteArray().toString(Charsets.ISO_8859_1).trimStart()
            if (text.startsWith("magnet:?", ignoreCase = true)) {
                return TorrentLink.Magnet(String(bytes, Charsets.UTF_8).trim().lineSequence().first().trim())
            }
            if (bytes.isEmpty()) throw FatalDownloadException("The link gave an empty file")
            if (bytes[0] != 'd'.code.toByte()) {
                if (type.startsWith("text/html") || text.startsWith("<")) {
                    throw FatalDownloadException("That link opened a web page, not a .torrent file. The site may want you to sign in or tap through first.")
                }
                throw FatalDownloadException("That link didn't give a .torrent file")
            }
            return TorrentLink.File(bytes)
        } finally {
            c.disconnect()
        }
    }

    internal fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < n) {
            val r = read(buf, 0, minOf(buf.size, n - out.size()))
            if (r < 0) break
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }
}

/** What went wrong, for people. Of a server that isn't found, Windows and Java only give the name. */
fun Throwable.inWords(): String? {
    val lost = generateSequence(this) { it.cause }.take(5).filterIsInstance<java.net.UnknownHostException>().firstOrNull() ?: return message
    val host = Regex("[\\p{L}\\d-]+(?:\\.[\\p{L}\\d-]+)+").findAll(lost.message.orEmpty()).lastOrNull()?.value ?: "the server"
    return "Couldn't reach $host. Check your internet connection."
}
