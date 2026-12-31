package com.surge.dm.util

import com.surge.dm.App
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Kind
import com.surge.dm.engine.Updates
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.platform.VisibleForTesting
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
    fun problem(): String = link("problem.yml", "", emptyMap())
    fun idea(): String = link("idea.yml", "", emptyMap())

    fun crash(r: CrashLog.Report): String = link("problem.yml", r.title, mapOf("what" to "Surge closed unexpectedly. Before that, I was ", "details" to short(r.text)))

    /** A download that failed: what Surge said, and which site it was, but not what was downloaded. */
    fun failed(item: DownloadItem): String {
        val host = runCatching { URI(item.url).host }.getOrNull()?.removePrefix("www.")
        val kind = when (item.kind) { Kind.TORRENT -> "Torrent"; Kind.STREAM -> "Video or sound"; else -> "File" }
        val site = if (item.kind == Kind.TORRENT || host == null || local(host)) null else host
        val reason = clean(item.error.orEmpty(), item.fileName)
        return link("problem.yml", (if (site != null) "$site: " else "") + reason.lineSequence().first().take(90), mapOf(
            "what" to "A download failed.",
            "details" to listOfNotNull("$kind${site?.let { " from $it" }.orEmpty()}", "Surge said: $reason", "yt-dlp ${YtDlp.version(App.ctx)}".takeIf { item.kind == Kind.STREAM }).joinToString("\n"),
        ))
    }

    private fun local(host: String) = '.' !in host || host.endsWith(".local") || Regex("[\\d.]+|\\[.*]").matches(host)

    private fun link(form: String, title: String, fields: Map<String, String>): String {
        fun make(f: Map<String, String>) = FORM + "?template=$form" + (if (title.isBlank()) "" else "&title=" + code(title)) + f.entries.joinToString("") { "&${it.key}=" + code(it.value) }
        val all = LinkedHashMap(fields)
        if (form == "problem.yml") all["system"] = "Surge ${CrashLog.version()} on ${System.getProperty("os.name")} (${System.getProperty("os.version")})"
        while (true) {
            val url = make(all)
            val d = all["details"] ?: return url
            if (url.length <= MOST || d.length < 200) return url
            all["details"] = d.take((d.length * 0.9).toInt())
        }
    }
    private fun code(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")

    /** Of a crash, what says where it happened. Java's own report also lists the user's folders and settings: only its beginning is taken. */
    @VisibleForTesting internal fun short(text: String): String {
        val lines = clean(text).lines()
        if (lines.none { "Problematic frame" in it || it.startsWith("# A fatal error") }) return lines.joinToString("\n").trim()
        val top = lines.takeWhile { !it.startsWith("#") }.filter { it.isNotBlank() }
        val head = lines.filter { it.startsWith("#") && it.length > 3 && "core dump" !in it.lowercase() && "(link" !in it && "bug report" !in it.lowercase() }
        val from = lines.indexOfFirst { it.startsWith("Native frames:") || it.startsWith("Java frames:") || it.startsWith("Stack:") }
        val stack = if (from < 0) emptyList() else lines.drop(from).takeWhile { !it.startsWith("siginfo") && !it.startsWith("Register") && !it.startsWith("---------------  P") }.take(60)
        return (top + "" + head + "" + stack).joinToString("\n").trim()
    }

    /** Takes out what says something about the user: links, folders, addresses, and the [name] of the file. */
    @VisibleForTesting internal fun clean(text: String, name: String = ""): String {
        var t = text
        if (name.length > 3) t = t.replace(name, "(file)").replace(name.substringBeforeLast('.').takeIf { it.length > 3 } ?: name, "(file)")
        t = t.replace(Regex("magnet:\\?\\S+", RegexOption.IGNORE_CASE), "(magnet link)")
        t = t.replace(Regex("\\b(https?|ftp)://[^\\s\"'<>)]+", RegexOption.IGNORE_CASE)) { m -> runCatching { URI(m.value).host }.getOrNull()?.takeIf { !local(it) }?.let { "(link to ${it.removePrefix("www.")})" } ?: "(link)" }
        // C:\Users\Somebody\Downloads\Something.mp4, \\computer\share\…, /home/somebody/…: only what kind of file it was.
        t = t.replace(Regex("(?:\\b[A-Za-z]:|(?<![\\w\\\\])\\\\)[\\\\/][^\\r\\n\"<>|*?:()]*")) { m -> path(m.value) }
        t = t.replace(Regex("(?<![\\w.])/(?:home|Users|tmp|root)/[^\\s\"'<>|*?:()]*")) { m -> path(m.value) }
        t = t.replace(Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+"), "(address)")
        t = t.replace(Regex("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])"), "(address)")
        System.getProperty("user.name")?.takeIf { it.length > 2 && it.lowercase() !in listOf("root", "user", "admin") }?.let { t = t.replace(Regex("\\b" + Regex.escape(it) + "\\b", RegexOption.IGNORE_CASE), "(user)") }
        return t
    }
    private fun path(p: String): String {
        val end = p.trimEnd()
        val kind = Regex("\\.[A-Za-z0-9]{1,5}(?:\\.surge)?$").find(end)?.value
        // Surge's own parts are no secret, and say where it went wrong.
        val own = Regex("Programs[\\\\/]Surge[\\\\/](.*)", RegexOption.IGNORE_CASE).find(end)?.groupValues?.get(1)
        return (if (own != null) "Surge\\$own" else if (kind != null) "(file)$kind" else "(folder)") + p.substring(end.length)
    }
}
