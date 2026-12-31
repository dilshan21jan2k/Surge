package com.surge.dm.util

import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.engine.Updates
import com.surge.dm.engine.youtube.YtDlp
import java.net.URI
import java.net.URLEncoder

/**
 * Problems and ideas go to Surge's page on GitHub. Surge only opens the form there, filled in; the user reads it,
 * changes it and sends it, or doesn't. Everybody can read what is sent, so nothing personal may be in it:
 * no links, no names of files, nobody's folders.
 */
object Reports {
    private const val FORM = "${Updates.PAGE}/issues/new"
    /** GitHub refuses addresses that are longer than about 8000 characters. */
    private const val MOST = 7000

    /** Anything that doesn't work. */
    fun problem(ctx: Context): String = link(ctx, "problem.yml", "", emptyMap())
    fun idea(ctx: Context): String = link(ctx, "idea.yml", "", mapOf("where" to "Android"))

    fun crash(ctx: Context, r: CrashLog.Report): String = link(ctx, "problem.yml", r.title, mapOf(
        "what" to "Surge closed unexpectedly. Before that, I was ",
        "details" to clean(r.text, DownloadStore.items.value.map { it.fileName }, DownloadStore.items.value.map { it.dir } + Prefs.downloadDir.value).trim(),
    ))

    /** A download that failed: what Surge said, and which site it was, but not what was downloaded. */
    fun failed(ctx: Context, item: DownloadItem): String {
        val host = runCatching { URI(item.url).host }.getOrNull()?.removePrefix("www.")
        val kind = when (item.kind) { Kind.TORRENT -> "Torrent"; Kind.STREAM -> "Video or sound"; else -> "File" }
        val site = if (item.kind == Kind.TORRENT || host == null || local(host)) null else host
        val reason = clean(item.error ?: "Something went wrong", listOf(item.fileName), listOf(item.dir))
        return link(ctx, "problem.yml", (if (site != null) "$site: " else "") + reason.lineSequence().first().take(90), mapOf(
            "what" to "A download failed.",
            "details" to listOfNotNull("$kind${site?.let { " from $it" }.orEmpty()}", "Surge said: $reason", "yt-dlp ${YtDlp.version(ctx)}".takeIf { item.kind == Kind.STREAM }).joinToString("\n"),
        ))
    }

    private fun local(host: String) = '.' !in host || host.endsWith(".local") || Regex("[\\d.]+|\\[.*]").matches(host)

    /** "Surge 1.0.29 on Android 16 (Pixel 9)" */
    private fun system(ctx: Context): String {
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        val phone = if (maker == "Google" || Build.MODEL.startsWith(maker, true)) Build.MODEL else "$maker ${Build.MODEL}"
        return "Surge ${CrashLog.version(ctx)} on Android ${Build.VERSION.RELEASE} ($phone)"
    }

    private fun link(ctx: Context, form: String, title: String, fields: Map<String, String>): String {
        fun make(f: Map<String, String>) = "$FORM?template=$form" + (if (title.isBlank()) "" else "&title=" + code(title)) + f.entries.joinToString("") { "&${it.key}=" + code(it.value) }
        val all = LinkedHashMap(fields)
        if (form == "problem.yml") all["system"] = system(ctx)
        val details = all["details"] ?: return make(all)
        // Too long: first fewer lines of each stack, whose beginnings say the most, then a plain cut.
        for (most in listOf(200, 60, 40, 25, 15, 8)) {
            all["details"] = shorter(details, most)
            make(all).let { if (it.length <= MOST) return it }
        }
        while (true) {
            all["details"] = all.getValue("details").let { it.take((it.length * 0.9).toInt()) }
            make(all).let { if (it.length <= MOST || all.getValue("details").length < 200) return it }
        }
    }

    private fun code(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Of every stack in [text], the first [most] lines. */
    @VisibleForTesting internal fun shorter(text: String, most: Int): String {
        var n = 0
        val out = StringBuilder()
        for (line in text.lineSequence()) {
            val frame = line.trimStart().let { it.startsWith("at ") || it.startsWith("#") || it.startsWith("- ") }
            n = if (frame) n + 1 else 0
            if (n <= most) out.append(line).append('\n') else if (n == most + 1) out.append("    …\n")
        }
        return out.toString().trim()
    }

    /** Takes out what says something about the user: links, addresses, the [names] of files and the [folders] they are in. */
    @VisibleForTesting internal fun clean(text: String, names: List<String> = emptyList(), folders: List<String> = emptyList()): String {
        var t = text
        // Folders may have any sign in their names; as a plain path they are found below.
        for (f in folders.filter { it.count { c -> c == '/' } > 1 }.distinct().sortedByDescending { it.length }) t = t.replace(f, "/storage/-")
        for (name in names.flatMap { listOf(it, it.substringBeforeLast('.')) }.filter { it.length > 3 }.distinct().sortedByDescending { it.length }) t = t.replace(name, "(file)")
        t = t.replace(Regex("magnet:\\?\\S+", RegexOption.IGNORE_CASE), "(magnet link)")
        t = t.replace(Regex("\\b(?:content|file)://[^\\s\"'<>)]+", RegexOption.IGNORE_CASE), "(file)")
        t = t.replace(Regex("\\b(https?|ftp|wss?|udp)://[^\\s\"'<>)]+", RegexOption.IGNORE_CASE)) { m ->
            runCatching { URI(m.value).host }.getOrNull()?.takeIf { !local(it) }?.let { "(link to ${it.removePrefix("www.")})" } ?: "(link)"
        }
        // Surge's own parts are no secret, and say where it went wrong: /data/app/~~x==/com.surge.dm-y==/lib/arm64/libtorrent4j.so
        t = t.replace(Regex("/data/app/[^\\s\"'()]*/")) { "" }
        // /storage/emulated/0/Download/Something new.mp4: only what kind of file it was. Names have spaces, so all up to the next sign goes.
        t = t.replace(Regex("(?<![\\w.])/(?:storage|sdcard|mnt|data)/[^\\r\\n\"<>|*?:()]*")) { m ->
            val end = m.value.trimEnd()
            (Regex("\\.[A-Za-z0-9]{1,5}(?:\\.surge)?$").find(end)?.let { "(file)${it.value}" } ?: "(folder)") + m.value.substring(end.length)
        }.replace("(folder)(file)", "(file)")
        t = t.replace(Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+"), "(address)")
        t = t.replace(Regex("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])"), "(address)")
        t = t.replace(Regex("(?<![\\w:])(?:[0-9a-fA-F]{1,4}:){3,7}(?::?[0-9a-fA-F]{1,4})+(?![\\w:])"), "(address)")
        return t
    }
}
