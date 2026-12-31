package com.surge.dm.engine.grab

import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.stream.urlExtension
import java.util.Base64

/** Kinds of links, judged by their ending alone. */
internal object Ext {
    val STREAM = setOf("m3u8", "mpd")
    val VIDEO = setOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "flv", "wmv", "mpg", "mpeg", "3gp", "ogv", "f4v", "vob", "m2ts")
    val AUDIO = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "wma", "mka", "m4b", "aiff", "amr", "mid")
    val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp", "heic", "tif", "tiff")
    val FILE = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso", "img", "dmg", "cab", "lz", "lzma",
        "apk", "apks", "xapk", "apkm", "aab", "exe", "msi", "deb", "rpm", "pkg", "appimage", "ipa", "jar", "bin", "run", "msix", "snap", "flatpak",
        "pdf", "epub", "mobi", "azw3", "djvu", "fb2", "cbz", "cbr", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "txt", "csv", "md",
        "srt", "vtt", "ass", "sub", "torrent", "ttf", "otf", "psd", "ai", "eps", "sketch", "blend", "stl", "obj", "sql", "db", "sqlite", "patch", "sig", "asc", "sha256", "whl", "gem", "crx", "xpi", "vsix",
    )
    /** Too common as parts of a page to list, unless the page links to them on purpose. */
    val QUIET = setOf("vtt", "txt", "md", "ttf", "otf", "bin", "sig", "asc", "sha256", "csv", "sql", "db", "obj")
    /** Pages, and the parts pages are made of. */
    val PAGE = setOf(
        "html", "htm", "xhtml", "shtml", "php", "php3", "phtml", "asp", "aspx", "jsp", "jspx", "cfm", "cgi", "do", "action",
        "js", "mjs", "css", "json", "map", "svg", "ico", "woff", "woff2", "eot", "xml", "rss", "atom", "webmanifest", "wasm",
    )
    val MEDIA = STREAM + VIDEO + AUDIO

    fun known(ext: String) = ext in MEDIA || ext in FILE || ext in IMAGE
}

/** Links to share pages that have a direct link behind them, which can be worked out without loading the page. */
internal object Direct {
    fun rewrite(url: String): String {
        val host = hostOf(url)
        val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        fun query(name: String) = Regex("[?&]$name=([^&#]+)").find(url)?.groupValues?.get(1)
        when {
            host == "drive.google.com" || host == "docs.google.com" -> {
                val id = Regex("(?:^|/)d/([\\w\\-]{20,})").find(path)?.groupValues?.get(1) ?: query("id") ?: return url
                val key = query("resourcekey")?.let { "&resourcekey=$it" }.orEmpty()
                return when {
                    path.startsWith("document/") -> "https://docs.google.com/document/d/$id/export?format=docx"
                    path.startsWith("spreadsheets/") -> "https://docs.google.com/spreadsheets/d/$id/export?format=xlsx"
                    path.startsWith("presentation/") -> "https://docs.google.com/presentation/d/$id/export/pptx"
                    path.startsWith("file/") || path == "open" || path == "uc" ->
                        "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t$key"
                    else -> url
                }
            }
            host == "dropbox.com" && (path.startsWith("s/") || path.startsWith("scl/")) ->
                return if (Regex("[?&]dl=\\d").containsMatchIn(url)) url.replace(Regex("([?&])dl=\\d"), "$1dl=1")
                else url.substringBefore('#') + (if ('?' in url) "&" else "?") + "dl=1"
            host == "github.com" -> Regex("^([^/]+/[^/]+)/blob/(.+)$").find(path)?.let {
                return "https://raw.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}"
            }
            host == "gitlab.com" && "/-/blob/" in path -> return url.replaceFirst("/-/blob/", "/-/raw/")
        }
        return url
    }

    private val LOCKED = setOf(
        "netflix.com", "primevideo.com", "disneyplus.com", "hulu.com", "max.com", "hbomax.com", "open.spotify.com", "tv.apple.com",
        "music.apple.com", "peacocktv.com", "paramountplus.com", "crunchyroll.com",
    )

    /** Why nothing can be saved from this site, or null if it's worth trying. */
    fun refusal(url: String): String? = when {
        hostOf(url) in LOCKED -> "This site locks its videos and music (DRM), so no download app can save them."
        else -> null
    }

    /** Some sites hide a link in Base64. Returns the link, or null if [value] isn't one. */
    fun unhide(value: String): String? {
        val v = value.trim()
        if (!v.startsWith("aHR0c") || v.length > 4000) return null
        return runCatching { String(Base64.getDecoder().decode(v.replace('-', '+').replace('_', '/').trimEnd('=').let { it.padEnd((it.length + 3) / 4 * 4, '=') })) }
            .getOrNull()?.takeIf { it.startsWith("http") && it.all { c -> c.code in 33..126 } }
    }

    /** Addresses inside the user's own network. A page on the internet has no business pointing there. */
    fun isPrivate(host: String): Boolean {
        val h = host.trim('[', ']').lowercase()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".localhost") || h == "::1" || h.startsWith("fe80:") || Regex("^f[cd][0-9a-f]{2}:").containsMatchIn(h)) return true
        val p = h.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) || (p[0] == 169 && p[1] == 254)
    }

    /** Pieces of a stream: hundreds of small files that are useless one by one. */
    fun isStreamPiece(url: String): Boolean {
        val ext = urlExtension(url)
        if (ext in setOf("m4s", "cmfv", "cmfa", "cmft", "m4f")) return true
        val name = url.substringBefore('?').substringAfterLast('/').lowercase()
        return (ext == "ts" || ext == "aac" || ext == "mp4" || ext == "vtt") &&
            Regex("(^|[_.\\-])(seg|segment|chunk|frag|fragment|init|media|part)[_.\\-]?\\d*([_.\\-]|$)|^\\d{1,6}\\.ts$|-\\d+-v\\d|_\\d{3,6}\\.ts$").containsMatchIn(name) && ext != "mp4" ||
            ext == "mp4" && Regex("(^|[_.\\-])(init|seg|segment|chunk|frag)[_.\\-]?\\d*\\.mp4$").containsMatchIn(name)
    }
}
