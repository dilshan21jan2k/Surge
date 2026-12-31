package com.surge.dm.util

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * Works out a proper file name for a direct link, the way desktop download managers do:
 *
 * 1. The server's Content-Disposition header (filename*, filename, encoded forms).
 * 2. A name carried in the link itself (signed cloud links, ?file=, ?filename=...).
 * 3. The last part of the link that looks like a file name (has an extension).
 * 4. The last part of the link, with an extension taken from the file type.
 */
object FileNames {
    private val SCRIPT_EXT = setOf("php", "asp", "aspx", "jsp", "cgi", "do", "action", "ashx", "pl", "py", "cfm", "html", "htm")
    private val NAME_KEYS = listOf("filename", "file_name", "file", "fn", "name", "title", "dn", "f", "download", "attachment")
    private val DISPOSITION_KEYS = setOf("response-content-disposition", "content-disposition", "rscd", "contentdisposition")
    private val EXT = Regex("\\.([A-Za-z0-9]{1,6})$")

    private val MIME_EXT = mapOf(
        "video/mp4" to "mp4", "video/x-matroska" to "mkv", "video/webm" to "webm", "video/quicktime" to "mov",
        "video/x-msvideo" to "avi", "video/mp2t" to "ts", "video/3gpp" to "3gp", "video/x-flv" to "flv",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/aac" to "aac", "audio/flac" to "flac", "audio/x-flac" to "flac",
        "audio/ogg" to "ogg", "audio/opus" to "opus", "audio/wav" to "wav", "audio/x-wav" to "wav",
        "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp",
        "application/pdf" to "pdf", "application/zip" to "zip", "application/x-zip-compressed" to "zip",
        "application/x-rar-compressed" to "rar", "application/vnd.rar" to "rar", "application/x-7z-compressed" to "7z",
        "application/gzip" to "gz", "application/x-tar" to "tar", "application/x-iso9660-image" to "iso",
        "application/vnd.android.package-archive" to "apk", "application/x-bittorrent" to "torrent",
        "application/epub+zip" to "epub", "text/plain" to "txt", "text/csv" to "csv",
        "application/msword" to "doc", "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt", "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    )

    /** The best name for a download. [finalUrl] is where redirects ended up, [originalUrl] what the user pasted. */
    fun choose(contentDisposition: String?, finalUrl: String?, originalUrl: String?, mime: String?): String {
        val urls = listOfNotNull(finalUrl, originalUrl).distinct()
        val name = fromContentDisposition(contentDisposition)
            ?: urls.firstNotNullOfOrNull { fromQuery(it) }
            ?: urls.firstNotNullOfOrNull { fromPath(it, needExtension = true) }
            ?: urls.firstNotNullOfOrNull { fromPath(it, needExtension = false) }
            ?: "download"
        return finish(name, mime)
    }

    /** True when the link itself already carries a real file name, so no extra request is worth making. */
    fun linkHasName(finalUrl: String?, originalUrl: String?): Boolean =
        listOfNotNull(finalUrl, originalUrl).any { fromQuery(it) != null || fromPath(it, needExtension = true) != null }

    // ---- Content-Disposition -------------------------------------------------------------

    fun fromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val params = parseParams(header)
        val extended = params["filename*"]?.let(::decodeExtValue)
        val plain = params["filename"]?.let(::decodePlain)
        return (extended ?: plain)?.let(::lastSegment)?.takeIf { it.isNotBlank() }
    }

    /** Splits `attachment; filename="a; b.mkv"; size=3` into parameters, honouring quotes. */
    private fun parseParams(header: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        var i = 0
        while (i < header.length) {
            val ch = header[i]
            when {
                ch == '\\' && quoted && i + 1 < header.length -> { cur.append(ch).append(header[i + 1]); i++ }
                ch == '"' -> { quoted = !quoted; cur.append(ch) }
                ch == ';' && !quoted -> { parts += cur.toString(); cur.setLength(0) }
                else -> cur.append(ch)
            }
            i++
        }
        parts += cur.toString()
        for (part in parts) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = part.substring(0, eq).trim().lowercase()
            var value = part.substring(eq + 1).trim()
            if (value.length >= 2 && value.startsWith('"')) {
                val end = value.lastIndexOf('"')
                value = (if (end > 0) value.substring(1, end) else value.substring(1)).replace(Regex("\\\\(.)"), "$1")
            }
            if (key !in out) out[key] = value
        }
        return out
    }

    /** RFC 5987: `UTF-8''Caf%C3%A9.pdf` or `utf-8'en'...`. */
    private fun decodeExtValue(v: String): String? {
        val m = Regex("^([^']*)'[^']*'(.*)$").find(v.trim().removeSurrounding("\""))
        val charset = m?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "UTF-8"
        val raw = m?.groupValues?.get(2) ?: v
        return percentDecode(raw, charset)?.takeIf { it.isNotBlank() }
    }

    /** Plain filename=, which servers fill with percent-encoding, RFC 2047 words or raw UTF-8. */
    private fun decodePlain(v: String): String? {
        var s = v.trim()
        if (s.isEmpty()) return null
        decodeEncodedWords(s)?.let { s = it }
        if (Regex("%[0-9A-Fa-f]{2}").containsMatchIn(s)) percentDecode(s, "UTF-8", plusIsSpace = false)?.let { s = it }
        return fixMojibake(s)
    }

    /** `=?UTF-8?B?TXkgU29uZy5tcDM=?=` and `=?UTF-8?Q?My_Song.mp3?=`. */
    private fun decodeEncodedWords(s: String): String? {
        val re = Regex("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=")
        if (!re.containsMatchIn(s)) return null
        return runCatching {
            // Whitespace between two encoded words is not part of the text.
            re.replace(s.replace(Regex("\\?=\\s+=\\?"), "?==?")) { m ->
                val cs = Charset.forName(m.groupValues[1])
                val text = m.groupValues[3]
                if (m.groupValues[2].equals("B", true)) String(Base64.getDecoder().decode(text), cs)
                else percentDecode(text.replace('_', ' ').replace('=', '%'), cs.name()) ?: text
            }
        }.getOrNull()
    }

    // ---- The link -----------------------------------------------------------------------------

    private fun fromQuery(url: String): String? {
        val query = runCatching { URI(url.trim().replace(" ", "%20")).rawQuery }.getOrNull() ?: return null
        val params = query.split('&').mapNotNull { p ->
            val eq = p.indexOf('=')
            if (eq <= 0) null else p.substring(0, eq).lowercase() to p.substring(eq + 1)
        }
        params.firstOrNull { it.first in DISPOSITION_KEYS }?.let { (_, v) ->
            percentDecode(v, "UTF-8", plusIsSpace = true)?.let(::fromContentDisposition)?.let { return it }
        }
        for (key in NAME_KEYS) {
            val v = params.firstOrNull { it.first == key }?.second ?: continue
            val name = percentDecode(v, "UTF-8", plusIsSpace = true)?.let(::lastSegment)?.trim() ?: continue
            if (looksLikeFile(name)) return name
        }
        return null
    }

    private fun fromPath(url: String, needExtension: Boolean): String? {
        val path = runCatching { URI(url.trim().replace(" ", "%20")).rawPath }.getOrNull() ?: return null
        val segments = path.split('/').filter { it.isNotBlank() }.reversed()
            .mapNotNull { percentDecode(it, "UTF-8", plusIsSpace = false)?.trim() }
        return if (needExtension) segments.firstOrNull(::looksLikeFile)
        else segments.firstOrNull { seg -> EXT.find(seg)?.groupValues?.get(1)?.lowercase() !in SCRIPT_EXT }
    }

    private fun looksLikeFile(name: String): Boolean {
        val ext = EXT.find(name)?.groupValues?.get(1)?.lowercase() ?: return false
        return ext !in SCRIPT_EXT && !ext.all { it.isDigit() } && name.length > ext.length + 1
    }

    // ---- Helpers ------------------------------------------------------------------------------

    private fun finish(name: String, mime: String?): String {
        var n = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").replace(Regex("\\s+"), " ").trim().trim('.')
        if (n.isBlank()) n = "download"
        if (EXT.find(n) == null || !looksLikeFile(n)) extensionFor(mime)?.let { n = "$n.$it" }
        if (n.length > 150) {
            val ext = EXT.find(n)?.value.orEmpty()
            n = n.take(150 - ext.length).trimEnd() + ext
        }
        return n
    }

    fun extensionFor(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return MIME_EXT[m] ?: runCatching { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(m) }.getOrNull()
    }

    private fun lastSegment(s: String) = s.substringAfterLast('/').substringAfterLast('\\')

    private fun percentDecode(s: String, charset: String, plusIsSpace: Boolean = false): String? = runCatching {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '%' && i + 2 < s.length && s[i + 1].isHex() && s[i + 2].isHex() -> { out.write(s.substring(i + 1, i + 3).toInt(16)); i += 2 }
                ch == '+' && plusIsSpace -> out.write(' '.code)
                else -> out.write(ch.toString().toByteArray(Charsets.UTF_8))
            }
            i++
        }
        strictDecode(out.toByteArray(), Charset.forName(charset)) ?: String(out.toByteArray(), Charsets.ISO_8859_1)
    }.getOrNull()

    private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun strictDecode(bytes: ByteArray, cs: Charset): String? = runCatching {
        cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    /** "CafÃ©.pdf" (UTF-8 read as Latin-1) back to "Café.pdf". */
    private fun fixMojibake(s: String): String {
        if (s.none { it.code in 0x80..0xFF } || s.any { it.code > 0xFF }) return s
        return strictDecode(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) ?: s
    }
}
