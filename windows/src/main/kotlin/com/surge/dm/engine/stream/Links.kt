package com.surge.dm.engine.stream

import java.net.URI
import java.net.URL

/**
 * The full address of a link found in a page or playlist, or null if it isn't something to download
 * (javascript:, mailto:, data:, blob:, a jump inside the page…). Characters that are not allowed in a
 * link but show up in the wild (spaces, letters with accents, quotes) are encoded the way browsers do.
 */
fun resolveUrl(base: String?, link: String): String? {
    val raw = link.trim().replace(Regex("[\\t\\r\\n]"), "")
    if (raw.isEmpty() || raw.startsWith("#")) return null
    if (raw.startsWith("magnet:?", ignoreCase = true)) return raw
    val scheme = Regex("^([A-Za-z][A-Za-z0-9+.\\-]*):").find(raw)?.groupValues?.get(1)?.lowercase()
    if (scheme != null && scheme != "http" && scheme != "https") return null
    val full = runCatching {
        if (base.isNullOrBlank()) URL(raw) else URL(URL(base), encodeUrl(raw))
    }.getOrNull() ?: return null
    if (full.host.isNullOrBlank()) return null
    val clean = encodeUrl(full.toString()).substringBefore('#')
    // "https://site.com/../a" and the like: tidy the path when Java understands the address.
    return runCatching { URI(clean).normalize().toString().takeIf { "/../" !in it } }.getOrNull() ?: clean
}

private const val KEEP = "-._~:/?#[]@!$&'()*+,;=%"

private fun encodeUrl(url: String): String {
    if (url.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in KEEP }) return url
    val out = StringBuilder(url.length + 16)
    var i = 0
    while (i < url.length) {
        val cp = url.codePointAt(i)
        val n = Character.charCount(cp)
        val ch = cp.toChar()
        if (cp < 128 && (ch.isLetterOrDigit() || ch in KEEP)) out.append(ch)
        else String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).forEach { out.append('%').append("%02X".format(it.toInt() and 0xff)) }
        i += n
    }
    return out.toString()
}

/** The extension at the end of the link's path ("mp4"), in lower case, or "" if there is none. */
fun urlExtension(url: String): String {
    val path = url.substringBefore('#').substringBefore('?')
    // A full address has the site's name first; "file.zip" and "../a/file.zip" are links too.
    val inside = if ("://" in path || path.startsWith("//")) path.substringAfter("//").substringAfter('/', "") else path
    val last = inside.substringAfterLast('/')
    val ext = last.substringAfterLast('.', "").lowercase()
    return if (ext == "torrent" || ext.length in 1..6 && ext.all { it.isLetterOrDigit() }) ext else ""
}

fun hostOf(url: String): String =
    runCatching { URL(url).host }.getOrNull()?.lowercase()?.removePrefix("www.").orEmpty()
