package com.surge.dm

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A small web server on this machine for tests: pages kept in memory, and the sample streams from the test resources. */
class TestSite {
    class Hit(val path: String, val headers: Map<String, String>)

    val hits = CopyOnWriteArrayList<Hit>()
    private class Answer(val body: ByteArray, val type: String?, val headers: Map<String, String>, val code: Int)
    private val pages = HashMap<String, Answer>()
    var delayMs = 0L
    /** This page alone takes its time. */
    @Volatile var slow: String? = null
    /** Answers what is sent to this site: the path and what was sent. */
    @Volatile var ask: (String, String) -> String? = { _, _ -> null }
    @Volatile var refuse: (HttpExchange) -> Int? = { null }
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { answer(it) }
        start()
    }
    val base get() = "http://127.0.0.1:${server.address.port}"
    init { com.surge.dm.engine.youtube.YouTube.previews = "$base/vi" }

    fun page(path: String, body: String, type: String? = "text/html; charset=utf-8", code: Int = 200, headers: Map<String, String> = emptyMap()) =
        file(path, body.toByteArray(), type, headers, code)

    fun file(path: String, body: ByteArray, type: String? = "application/octet-stream", headers: Map<String, String> = emptyMap(), code: Int = 200) {
        pages[path] = Answer(body, type, headers, code)
    }

    fun close() = server.stop(0)

    private fun answer(ex: HttpExchange) {
        try {
            val path = ex.requestURI.path
            hits += Hit(ex.requestURI.toString(), ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString() })
            refuse(ex)?.let { ex.sendResponseHeaders(it, -1); return }
            if (delayMs > 0) Thread.sleep(delayMs)
            if (ex.requestMethod == "POST") {
                val answer = ask(path, String(ex.requestBody.readBytes()))?.toByteArray()
                if (answer == null) { ex.sendResponseHeaders(404, -1); return }
                ex.sendResponseHeaders(200, answer.size.toLong())
                ex.responseBody.use { it.write(answer) }
                return
            }
            if (ex.requestURI.path == slow) Thread.sleep(1200)
            val a = pages[ex.requestURI.toString()] ?: pages[path]
                ?: File(STREAMS, path.removePrefix("/")).takeIf { it.isFile && path.startsWith("/") }?.let {
                    Answer(it.readBytes(), when (it.extension) { "m3u8" -> "application/vnd.apple.mpegurl"; "mpd" -> "application/dash+xml"; "ts" -> "video/mp2t"; else -> "application/octet-stream" }, emptyMap(), 200)
                }
            if (a == null) { ex.sendResponseHeaders(404, -1); return }
            a.type?.let { ex.responseHeaders.add("Content-Type", it) }
            a.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            var from = 0
            var to = a.body.size - 1
            val range = ex.requestHeaders.getFirst("Range")?.takeIf { a.code == 200 && a.body.isNotEmpty() }
            if (range != null) {
                val (x, y) = range.removePrefix("bytes=").split('-')
                from = x.toInt()
                if (y.isNotBlank()) to = minOf(y.toInt(), to)
                ex.responseHeaders.add("Content-Range", "bytes $from-$to/${a.body.size}")
            }
            val n = to - from + 1
            if (ex.requestMethod == "HEAD") { ex.sendResponseHeaders(a.code, -1); return }
            ex.sendResponseHeaders(if (range != null) 206 else a.code, if (n > 0) n.toLong() else -1)
            if (n > 0) ex.responseBody.use { it.write(a.body, from, n) }
        } catch (_: Exception) {
            // The client went away.
        } finally {
            ex.close()
        }
    }

    companion object {
        val STREAMS: File = listOf("src/test/resources/streams", "src/test/resources/streams").map(::File).first { it.isDirectory }
    }
}

/** Looks inside video files with ffmpeg, where it's installed. */
object Probe {
    val installed: Boolean by lazy { runCatching { ProcessBuilder("ffprobe", "-version").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() == 0 } }.getOrDefault(false) }

    private fun run(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return text
    }

    /** "h264 320x180 200 frames" per track, then the duration. */
    fun streams(f: File): List<Map<String, String>> =
        run("ffprobe", "-v", "error", "-count_frames", "-show_entries", "stream=codec_name,codec_type,width,height,nb_read_frames,start_time,duration,avg_frame_rate", "-of", "compact=p=0", f.path)
            .lines().filter { "codec_name=" in it }.map { l -> l.split('|').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') } }

    /** A fingerprint of every decoded picture, to prove that not a single one changed. */
    fun pictures(f: File): List<String> {
        val opts = if (f.extension == "m3u8") arrayOf("-allowed_extensions", "ALL") else emptyArray()
        return run("ffmpeg", "-v", "error", *opts, "-i", f.path, "-map", "0:v:0", "-fps_mode", "passthrough", "-f", "framemd5", "-")
            .lines().filter { it.startsWith("0,") }.map { it.substringAfterLast(',').trim() }
    }

    /** What a file says about itself, in small letters, and "picture" with its size. */
    fun tags(f: File): Map<String, String> {
        val o = org.json.JSONObject(run("ffprobe", "-v", "error", "-show_entries", "format=duration,bit_rate,format_name:format_tags:stream=codec_name,codec_type,width,height,sample_rate,channels,bit_rate:stream_tags", "-of", "json", f.path))
        val all = HashMap<String, String>()
        val format = o.getJSONObject("format")
        val streams = o.getJSONArray("streams").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        for (t in listOfNotNull(format.optJSONObject("tags")) + streams.filter { it.optString("codec_type") == "audio" }.mapNotNull { it.optJSONObject("tags") }) for (k in t.keys()) all[k.lowercase()] = t.getString(k)
        for (k in listOf("duration", "bit_rate", "format_name")) all[k] = format.optString(k)
        streams.firstOrNull { it.optString("codec_type") == "audio" }?.let { all["codec"] = it.optString("codec_name"); all["rate"] = it.optString("sample_rate"); all["kbps"] = it.optString("bit_rate") }
        streams.firstOrNull { it.optString("codec_type") == "video" }?.let { all["picture"] = "${it.optString("codec_name")} ${it.optInt("width")}x${it.optInt("height")}" }
        return all
    }

    /** A fingerprint of every packet of sound, to prove that it was only moved into another file. */
    fun packets(f: File): List<String> = run("ffmpeg", "-v", "error", "-i", f.path, "-map", "0:a:0", "-c", "copy", "-f", "framemd5", "-")
        .lines().filter { it.startsWith("0,") }.map { it.split(',')[5].trim() }

    /** The whole sound as samples, 16 bit. */
    fun sound(f: File, rate: Int, channels: Int): ShortArray {
        val p = ProcessBuilder("ffmpeg", "-v", "error", "-i", f.path, "-f", "s16le", "-ar", "$rate", "-ac", "$channels", "-").redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        val b = p.inputStream.readBytes()
        return ShortArray(b.size / 2).also { java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    /** Anything ffmpeg has to complain about while playing the whole file. */
    fun complaints(f: File): String = run("ffmpeg", "-v", "warning", "-i", f.path, "-f", "null", "-").trim()
        .lines().filter { !it.endsWith("stream 0, timescale not set") }.joinToString("\n") // it says this about its own M4A files with a cover too
}

/** Every test gets a Surge that was just installed. */
class FreshSurge(test: Class<*>) : org.junit.runners.BlockJUnit4ClassRunner(test) {
    override fun createTest(): Any {
        val home = java.nio.file.Files.createTempDirectory("surge-app").toFile()
        App.start(com.surge.dm.platform.Context(File(home, "data").apply { mkdirs() }, File(home, "cache").apply { mkdirs() }))
        return super.createTest()
    }
}

/** ffmpeg in the place of Surge's own reader, for sounds of other kinds. */
internal class TestSamples(f: File, override val rate: Int = 48_000, override val channels: Int = 2) : com.surge.dm.engine.stream.Samples {
    private val all = Probe.sound(f, rate, channels)
    private var at = 0
    override val progress get() = at.toFloat() / all.size
    override fun next(): ShortArray? = if (at >= all.size) null else all.copyOfRange(at, minOf(all.size, at + 960 * channels)).also { at += it.size }
    override fun close() = Unit
}

/** A post with photos, as Facebook's page names them, and with a video if [yt] is there to find it. It stands at "/posts/1" until [Posts.more][com.surge.dm.engine.youtube.Posts.more] is emptied. */
internal fun TestSite.post(names: List<String>, yt: FakeYtDlp? = null, text: String = "An evening at the harbour") {
    fun o(vararg p: Pair<String, Any?>) = org.json.JSONObject().apply { p.forEach { (k, v) -> put(k, if (v is List<*>) org.json.JSONArray(v) else v) } }
    com.surge.dm.engine.youtube.Sites.hosts += "127.0.0.1"; val posts = com.surge.dm.engine.youtube.Posts
    posts.more = mapOf(Regex("/posts/") to com.surge.dm.engine.youtube.Posts.Place.FACEBOOK); posts.facebook = base
    for (n in names.toSet()) file("/p/${n.substringBefore('?')}.jpg", File("src/test/resources/pictures/${n.substringBefore('?')}.jpg").readBytes(), "image/jpeg")
    file("/p/ferry.jpg", File("src/test/resources/pictures/ferry.jpg").readBytes(), "image/jpeg")
    val sizes = listOf(2048 to 1530, 2048 to 1352, 1738 to 2048, 1080 to 1350, 960 to 960)
    fun shot(i: Int, n: String) = base + "/p/${n.substringBefore('?')}.jpg?n=$i"
    val nodes = names.mapIndexed { i, n -> o("media" to o("__typename" to "Photo", "id" to "10$i", "viewer_image" to o("uri" to shot(i, n), "width" to sizes[i % 5].first, "height" to sizes[i % 5].second))) } +
        if (yt != null) listOf(o("media" to o("__typename" to "Video", "id" to "77"))) else emptyList()
    yt?.on("/watch/?v=77", out = listOf(
        o("_type" to "video", "title" to "Night ferry leaves the harbour", "uploader" to "Harbour Films", "duration" to 94, "thumbnail" to "$base/p/ferry.jpg").toString(),
        org.json.JSONArray(listOf(360 to 9, 720 to 31, 1080 to 64).map { (h, mb) -> siteFormat("http-${h}p", "$base/v$h.mp4", "mp4", "https", "height" to h, "filesize" to mb * 1_048_576L, "vcodec" to "avc1", "acodec" to "mp4a") }).toString(),
    ))
    val story = o("post_id" to "5", "attachments" to listOf(o("styles" to o("attachment" to if (nodes.size == 1) nodes[0] else o("all_subattachments" to o("count" to nodes.size, "nodes" to nodes))))),
        "comet_sections" to o("content" to o("story" to o("message" to o("text" to text), "actors" to listOf(o("name" to "Harbour Films"))))))
    page("/posts/1", "<title>Facebook</title><script type=\"application/json\" data-sjs>${o("data" to o("node" to story))}</script>")
}
