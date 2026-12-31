package com.surge.dm.engine.youtube

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import com.surge.dm.data.SoundFormat
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.grab.HiddenBrowser.Companion.site
import com.surge.dm.engine.stream.hostOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** One version of a video as YouTube offers it: picture, sound, or both. */
internal class YtFormat(
    val id: String,
    val url: String,
    val protocol: String,
    val ext: String,
    /** "avc1.640028", "vp09…", "av01…"; null if there is no picture. */
    val picture: String?,
    val sound: String?,
    val width: Int,
    val height: Int,
    val fps: Double,
    /** Bits per second. */
    val rate: Long,
    val size: Long,
    val hdr: Boolean,
    /** Above zero: the language the video was made in, not a dubbed one. */
    val language: Int,
    val note: String,
    /** When YouTube starts to serve it (seconds since 1970): a video with adverts makes everyone wait a moment. */
    val from: Long,
    val headers: Map<String, String>,
    /** The files it's cut into, if the site lists them one by one. */
    val pieces: List<Part> = emptyList(),
    /** What the site wants to be shown along with [headers]; only on its own servers. */
    val cookies: String? = null,
) {
    class Part(val url: String, val seconds: Double)

    companion object {
        /** There is a picture (or a sound), but the site doesn't say what kind. */
        const val UNKNOWN = "?"
    }

    /**
     * The "1080" of "1080p", the way YouTube counts: an upright 1080×1920 video is 1080p too, and so is a
     * wide film of 1920×800.
     */
    val short: Int = Regex("(?<!\\d)(\\d{3,4})p").find(note)?.groupValues?.get(1)?.toInt() ?: run {
        val (long, small) = if (width >= height) width to height else height to width
        val n = maxOf(small, long * 9 / 16)
        listOf(144, 240, 360, 480, 720, 1080, 1440, 2160, 4320).firstOrNull { kotlin.math.abs(it - n) <= it / 40 } ?: n
    }
    /** What to ask with. The site's cookies stay on the site that gave them out. */
    fun headersFor(link: String): Map<String, String> =
        if (cookies != null && site(hostOf(link)) == site(hostOf(url))) headers + ("Cookie" to cookies) else headers

    val direct: Boolean get() = protocol == "https" || protocol == "http"
    val hls: Boolean get() = protocol.startsWith("m3u8")
}

internal class YtVideo(val id: String, override val title: String, val channel: String, override val seconds: Double, val formats: List<YtFormat>) : PageVideo {
    override val link: String get() = YouTube.watch(id)
    override val part: Int get() = 0
    override val picture: String get() = YouTube.preview(id)
    /** The links work for about six hours. */
    /** The quick answer: without YouTube's rarer versions, like surround sound. */
    var quick = false

    override val until: Long = formats.mapNotNull { Regex("[?&/]expire[=/](\\d{9,11})").find(it.url)?.groupValues?.get(1)?.toLong() }.minOrNull() ?: (System.currentTimeMillis() / 1000 + 3600)

    /** The best sound that fits in an MP4. */
    val sound: YtFormat? = formats.filter { it.picture == null && it.sound != null && it.direct && it.ext == "m4a" }
        .maxWithOrNull(compareBy<YtFormat>({ it.language }, { "DRC" !in it.note }, { it.rate }))

    /**
     * For every size the version most phones play best, biggest first. Android 10 and 11 don't know VP9 in an MP4
     * (their own player shows nothing), so there it has to be AV1, which not every video has and not every phone can play.
     */
    val pictures: List<YtFormat> = formats
        .filter { it.picture != null && it.short >= 100 && !it.hdr && "AI-upscaled" !in it.note && "DAMAGED" !in it.note }
        .let { all -> if (Build.VERSION.SDK_INT >= 31) all else all.filter { !it.picture!!.startsWith("vp") && (!it.picture.startsWith("av01") || YouTube.playsAv1) }.ifEmpty { all } }
        .filter { (it.direct && (it.ext == "mp4" || it.ext == "webm") && (it.sound != null || sound != null)) || (it.hls && it.sound != null) }
        .groupBy { it.short }.toSortedMap(compareByDescending { it })
        .map { (_, same) -> same.maxWithOrNull(compareBy({ fit(it) }, { it.fps > 32 }, { it.language }, { it.rate }))!! }

    /** Separate picture and sound beat a ready-made mix. H.264 plays everywhere; above 1080p there is only VP9 and AV1. */
    private fun fit(f: YtFormat): Int = when {
        f.hls -> 1
        f.sound != null -> if (f.short > 360) 1 else 2
        f.picture!!.startsWith("avc") -> 6
        f.picture.startsWith("vp") -> 5
        f.picture.startsWith("av01") -> 4
        else -> 0
    }

    override fun find(id: String) = formats.firstOrNull { it.id == id && (it.direct || it.hls) }

    override fun picks(): List<StreamPick> = pictures.map { p ->
        val rate = p.rate + if (p.sound == null) sound?.rate ?: 0 else 0
        val whole = (p.size + if (p.sound == null) sound?.size ?: -1 else 0).takeIf { p.size > 0 && (p.sound != null || (sound?.size ?: -1) > 0) }
        StreamPick(
            false, YouTube.PICTURE, YouTube.SOUND, "${p.short}p" + if (p.fps > 32) Math.round(p.fps).toString() else "",
            if (whole != null && seconds > 0) (whole * 8 / seconds).toLong() else rate, seconds, page = true, height = p.short,
        )
    }

    override fun soundPick(): StreamPick? = sound?.let {
        StreamPick(false, null, YouTube.SOUND, "Sound only", if (it.size > 0 && seconds > 0) (it.size * 8 / seconds).toLong() else it.rate, seconds, page = true)
    }

    /** The sound in the video's own language, of one kind, best first. */
    private fun sounds(like: (YtFormat) -> Boolean): List<YtFormat> = formats.filter { it.picture == null && it.sound != null && it.direct && "DRC" !in it.note && like(it) }
        .let { all -> val own = all.maxOfOrNull { it.language }; all.filter { it.language == own } }.sortedByDescending { it.rate }
    private val aac = sounds { it.ext == "m4a" }
    private val opus = sounds { it.ext == "webm" && it.sound!!.startsWith("opus") }

    private fun List<YtFormat>.near(kbps: Int) = minByOrNull { kotlin.math.abs(it.rate / 1000 - kbps) }

    override fun soundPicks(): List<StreamPick> {
        fun real(kind: SoundFormat, from: List<YtFormat>) = (kind.rare + kind.rates).let { rates -> rates.mapNotNull { k ->
            // Not every video has every size.
            val f = from.near(k)?.takeIf { rates.minByOrNull { r -> kotlin.math.abs(it.rate / 1000 - r) } == k } ?: return@mapNotNull null
            YouTube.song(kind, k, seconds, if (f.size > 0 && seconds > 0) (f.size * 8 / seconds).toLong() else f.rate)
        } }
        val made = if (aac.isEmpty() && opus.isEmpty()) emptyList() else SoundFormat.MP3.rates.map { YouTube.song(SoundFormat.MP3, it, seconds) }
        return real(SoundFormat.M4A, aac) + real(SoundFormat.OPUS, opus) + made
    }

    /** What to fetch for a song. An MP3 is made from the better one of the two kinds; the few videos without Opus give an M4A. */
    private fun song(pick: StreamPick): YtFormat? = when (pick.format) {
        SoundFormat.OPUS -> opus.near(pick.kbps) ?: aac.near(pick.kbps)
        SoundFormat.MP3 -> listOfNotNull(opus.firstOrNull(), aac.firstOrNull()).maxByOrNull { if (it.ext == "webm") it.rate * 5 / 4 else it.rate }
        else -> aac.near(pick.kbps) ?: opus.near(pick.kbps)
    }

    /** What to fetch for [pick]: the wished size, or the next smaller one. */
    override fun choose(pick: StreamPick): List<Pair<String, YtFormat>> {
        if (pick.format != null) song(pick)?.let { return listOf("a" to it) }
        if (pick.video == null) {
            // Very old videos only come as one ready-made mix.
            return listOf("a" to (sound ?: throw FatalDownloadException("YouTube has no separate sound for this video. Choose the video instead.")))
        }
        val p = pictures.firstOrNull { it.short <= pick.height } ?: pictures.lastOrNull() ?: throw FatalDownloadException(YouTube.NOTHING)
        return if (p.sound != null) listOf("v" to p) else listOf("v" to p, "a" to sound!!)
    }

    override fun describe(chosen: List<Pair<String, YtFormat>>): StreamPick? =
        if (chosen[0].first == "a") soundPick() else picks().firstOrNull { it.height == chosen[0].second.short }
}

/** A video of a playlist or a channel, not looked at yet. */
internal class YtEntry(val id: String, val title: String, val seconds: Double, val channel: String = "")

internal sealed interface YtFound {
    class One(val video: YtVideo) : YtFound
    class Many(val title: String, val entries: List<YtEntry>) : YtFound
}

/** Finds the files behind a YouTube link. */
internal object YouTube {
    const val PICTURE = "picture"
    const val SOUND = "sound"
    const val NOTHING = "YouTube didn't offer this video in a form that can be saved."
    const val MAX_LIST = 500
    private val HOSTS = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com")
    private const val DAY = 24 * 3600_000L

    internal var playsAv1: Boolean by object {
        private var known: Boolean? = null
        operator fun getValue(o: Any?, p: Any?): Boolean = known ?: runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c -> !c.isEncoder && c.supportedTypes.any { it.equals("video/av01", true) } }
        }.getOrDefault(false).also { known = it }
        operator fun setValue(o: Any?, p: Any?, v: Boolean) { known = v }
    }

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** What was found lately, so that starting a download right after choosing it doesn't ask again. */
    private val known = object : LinkedHashMap<String, YtVideo>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, YtVideo>) = size > 30
    }

    fun init(context: Context) { app = context.applicationContext }

    fun watch(id: String) = "https://www.youtube.com/watch?v=$id"

    /** A small preview in the video's own shape. YouTube has one for every video. */
    fun preview(id: String) = "$previews/$id/mqdefault.jpg"
    /** Tests put their own server here. */
    internal var previews = "https://i.ytimg.com/vi"

    /** The same in full size. Which ones there are depends on what was uploaded, so they have to be tried. */
    fun originals(id: String) = listOf("maxresdefault", "hq720", "sddefault", "hqdefault").map { "$previews/$id/$it.jpg" }

    fun isYouTube(url: String) = hostOf(url) in HOSTS

    /** The ending for a file with only sound. */
    fun soundExt(f: YtFormat): String = when {
        f.ext in setOf("mp3", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "aiff") -> f.ext
        f.ext == "webm" || f.ext == "weba" -> "webm"
        f.sound?.startsWith("mp3") == true -> "mp3"
        else -> "m4a"
    }

    /** The video a link leads to, or null if it leads to a list or somewhere else. */
    fun videoId(url: String): String? {
        val host = hostOf(url)
        if (host !in HOSTS) return null
        val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        val id = when {
            host == "youtu.be" -> path.substringBefore('/')
            path.trimEnd('/') == "watch" -> Regex("[?&]v=([^&#]+)").find(url)?.groupValues?.get(1)
            else -> Regex("^(?:shorts|live|embed|v|e)/([^/?#&]+)").find(path)?.groupValues?.get(1)
        }
        return id?.takeIf { Regex("[\\w\\-]{11}").matches(it) }
    }

    /** A playlist or a channel: its address, ready for yt-dlp. */
    private fun listLink(url: String): String? {
        if (hostOf(url) == "youtu.be") return null
        val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#').trim('/')
        val list = Regex("[?&]list=([\\w\\-]+)").find(url)?.groupValues?.get(1)
        return when {
            list != null && !list.startsWith("RD") -> "https://www.youtube.com/playlist?list=$list"
            // A channel's start page shows a bit of everything. Its videos are on a tab of their own.
            Regex("^(@[^/]+|channel/[^/]+|c/[^/]+|user/[^/]+)$").matches(path) -> "https://www.youtube.com/$path/videos"
            Regex("^(@[^/]+|channel/[^/]+|c/[^/]+|user/[^/]+)/(videos|shorts|streams)$").matches(path) -> "https://www.youtube.com/$path"
            else -> null
        }
    }

    /** The choices for videos that weren't looked at yet: whatever comes closest is taken when they start. */
    fun wishes(seconds: Double): List<StreamPick> = listOf(1080, 2160, 1440, 720, 480, 360).sortedDescending()
        .map { StreamPick(false, PICTURE, SOUND, "${it}p", 0, seconds, page = true, height = it) } + StreamPick(false, null, SOUND, "Sound only", 0, seconds, page = true)

    /** A song as a file of this [kind]. Without a [rate] from YouTube, the size is judged by the kbps. */
    fun song(kind: SoundFormat, kbps: Int, seconds: Double, rate: Long = kbps * 1000L) =
        StreamPick(false, null, SOUND, "${kind.label} · $kbps kbps", rate, seconds, page = true, format = kind, kbps = kbps)

    /** Every kind of song file, for songs that weren't looked at yet. The best there is may differ from song to song. */
    fun songs(seconds: Double): List<StreamPick> = SoundFormat.entries.flatMap { f ->
        f.rates.mapIndexed { i, k -> song(f, k, seconds).let { if (i == 0 && f.rare.isNotEmpty()) it.copy(kbps = SoundFormat.BEST, label = "${f.label} · best quality") else it } }
    }

    /** What a song really is, once it's known what YouTube has: [f] was chosen for [pick]. */
    fun real(pick: StreamPick, f: YtFormat, seconds: Double): StreamPick {
        val kind = if (pick.format == SoundFormat.MP3) SoundFormat.MP3 else if (f.ext == "webm") SoundFormat.OPUS else SoundFormat.M4A
        val kbps = if (kind == SoundFormat.MP3) pick.kbps else (kind.rare + kind.rates).minByOrNull { kotlin.math.abs(f.rate / 1000 - it) }!!
        return song(kind, kbps, seconds, if (f.size > 0 && seconds > 0) (f.size * 8 / seconds).toLong() else f.rate)
    }

    fun usual(seconds: Double = 0.0): StreamPick = wishes(seconds).first { it.height == 1080 }

    /** Looks behind a link. [onStep] says what takes so long. */
    suspend fun look(url: String, song: Boolean = false, onStep: (String) -> Unit = {}): YtFound {
        videoId(url)?.let { return YtFound.One(video(it, song, onStep)) }
        val list = listLink(url) ?: throw FatalDownloadException("Open a video, a playlist or a channel on YouTube and copy its link.")
        onStep(step("Reading the list…"))
        var title = ""
        val args = listOf("--flat-playlist", "--playlist-end", "$MAX_LIST", "--print", "%(.{id,title,duration,playlist_title,live_status,channel,uploader})j")
        val entries = ask(list, args) { lines ->
            val found = LinkedHashMap<String, YtEntry>()
            for (line in lines) {
                val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                val id = o.optString("id")
                val name = o.text("title")
                if (title.isEmpty()) title = o.text("playlist_title").orEmpty()
                // Deleted and private videos stay in a playlist without a name.
                if (!Regex("[\\w\\-]{11}").matches(id) || name == null || name == "[Deleted video]" || name == "[Private video]") continue
                if (o.text("live_status") in setOf("is_live", "is_upcoming")) continue
                found[id] = YtEntry(id, name, o.optDouble("duration", 0.0).takeIf { it > 0 } ?: 0.0, o.text("channel") ?: o.text("uploader").orEmpty())
            }
            found
        }
        if (entries.isEmpty()) throw FatalDownloadException("There are no videos in this list that can be saved.")
        return YtFound.Many(title, entries.values.toList())
    }

    /**
     * One video with everything it's offered in. For a [song] the sound is enough. A download that goes on [needs] the
     * versions it began with, by their ids.
     */
    suspend fun video(id: String, song: Boolean = false, onStep: (String) -> Unit = {}, needs: List<String> = emptyList()): YtVideo {
        fun good(v: YtVideo) = v.pictures.isNotEmpty() || song && v.soundPicks().isNotEmpty()
        fun complete(v: YtVideo) = needs.all { v.find(it) != null }
        val before = synchronized(known) { known[id] }?.takeIf { good(it) && it.until > System.currentTimeMillis() / 1000 + 600 }
        if (before != null && (!before.quick || complete(before))) return before
        onStep(step(if (song) "Asking YouTube Music for the song…" else "Asking YouTube about the video…"))
        val fast = if (before != null || synchronized(doubted) { id in doubted }) null else quick(id)
        // Everything a usual video or song has. If something is missing, the thorough way may know more.
        val full = fast != null && fast.sound != null && (song || fast.pictures.any { it.sound == null }) && fast.soundPicks().any { it.format == SoundFormat.OPUS } && complete(fast)
        val video = if (full) fast!! else try {
            onStep(step("YouTube makes this one harder to read. This can take a moment…"))
            ask(watch(id), PRINT, listOf(emptyList(), OTHER_PLAYERS)) { read(it).takeIf(::good) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fast?.takeIf { good(it) && complete(it) } ?: throw e
        }
        synchronized(known) { known[id] = video }
        if (!video.quick) synchronized(doubted) { doubted.remove(id) }
        lookForUpdates()
        return video
    }

    /** Until then YouTube wants to see its web page opened first. */
    @Volatile private var pageFirst = 0L
    /** Videos whose quick links didn't work. */
    private val doubted = HashSet<String>()

    /**
     * Most of the time a video takes goes into a puzzle in YouTube's player, which protects its links. The players of some
     * devices get theirs without one, so those are asked first. Not every video is shown to them. Null means: ask thoroughly.
     */
    private suspend fun quick(id: String): YtVideo? {
        if (!::app.isInitialized) return null
        for (page in if (System.currentTimeMillis() < pageFirst) listOf(true) else listOf(false, true)) {
            val way = listOf("--socket-timeout", "10", "--no-warnings", "--extractor-retries", "1", "--extractor-args", "youtube:player_client=@quick;player_skip=${if (page) "" else "webpage,"}configs,js,initial_data;skip=hls,dash,translated_subs")
            val lines = try {
                YtDlp.run(app, way + PRINT + listOf("--", watch(id)), 45_000)
            } catch (e: YtDlp.Failed) {
                if (page || "not a bot" !in e.output) return null
                pageFirst = System.currentTimeMillis() + 30 * 60_000L
                continue
            }
            return try { read(lines).also { it.quick = true } } catch (_: FatalDownloadException) { null }
        }
        return null
    }

    /**
     * The links stopped working before their time (the phone changed networks, for one): ask for new ones. If they
     * [never] worked at all, the next ones have to come the thorough way.
     */
    fun forget(id: String, never: Boolean = false) {
        synchronized(known) { known.remove(id) }
        if (never) synchronized(doubted) { doubted.add(id) }
    }

    /** Everything remembered, for tests. */
    internal fun forgetAll() { synchronized(known) { known.clear() }; synchronized(doubted) { doubted.clear() }; pageFirst = 0 }

    /** Somebody is about to paste a link. */
    fun warm() { if (::app.isInitialized) YtDlp.warm(app) }

    internal fun step(usual: String) = if (YtDlp.unpacked) usual else "Getting ready. This takes a moment the first time…"

    /**
     * Asks yt-dlp, trying the [ways] one after the other until [use] can do something with the answer. If none
     * works, YouTube may have changed something yt-dlp doesn't know yet: gets its newest release and asks again.
     */
    private suspend fun <T : Any> ask(url: String, args: List<String>, ways: List<List<String>> = listOf(emptyList()), use: (List<String>) -> T?): T {
        if (!::app.isInitialized) throw FatalDownloadException(NOTHING)
        var why: Exception? = null
        suspend fun round(): T? {
            for (way in ways) {
                try {
                    use(YtDlp.run(app, listOf("--socket-timeout", "20", "--no-warnings") + way + args + listOf("--", url)))?.let { return it }
                    if (why == null) why = FatalDownloadException(NOTHING)
                } catch (e: YtDlp.Failed) {
                    val known = explain(e.output)
                    // A private video stays private, whoever asks.
                    if (known is FatalDownloadException) throw known
                    if (why == null || why is FatalDownloadException && known != null) why = known ?: FatalDownloadException(unknown(e.output))
                }
            }
            return null
        }
        round()?.let { return it }
        // No answer at all, or too many questions: a newer release wouldn't change that.
        if (why !is FatalDownloadException) throw why!!
        val new = try {
            YtDlp.update(app) == YtDlp.Update.NEW
        } catch (c: CancellationException) { throw c } catch (_: Exception) { false }
        if (new) { why = null; round()?.let { return it } }
        throw why!!
    }

    private val PRINT = listOf(
        "--no-playlist", "--format", "b*",
        "--print", "%(.{id,title,channel,uploader,duration,live_status})j",
        "--print", "%(formats.:.{format_id,url,protocol,ext,vcodec,acodec,width,height,fps,tbr,filesize,dynamic_range,language_preference,format_note,has_drm,available_at,http_headers})j",
    )
    /** These still answer when YouTube finds the usual ones too busy. They end at 1080p. */
    private val OTHER_PLAYERS = listOf("--extractor-args", "youtube:player_client=web_embedded,ios_producer")

    private val looking = AtomicBoolean()

    /** Once a day, after a video was looked up, and not on mobile data. */
    internal fun lookForUpdates() {
        val since = System.currentTimeMillis() - YtDlp.checkedAt(app)
        if (since in 0 until DAY || NetworkMonitor.metered.value || !looking.compareAndSet(false, true)) return
        scope.launch { try { YtDlp.update(app) } catch (_: Exception) { } finally { looking.set(false) } }
    }

    internal fun read(lines: List<String>): YtVideo {
        val about = lines.firstNotNullOfOrNull { l -> runCatching { JSONObject(l) }.getOrNull() } ?: throw FatalDownloadException(NOTHING)
        when (about.text("live_status")) {
            "is_live" -> throw FatalDownloadException("This is a live stream. It can be saved once the broadcast is over.")
            "is_upcoming" -> throw FatalDownloadException("This video hasn't started yet.")
            "post_live" -> throw FatalDownloadException("This live stream has just ended. YouTube is still preparing the video, so try again in a few hours.")
        }
        val list = lines.firstNotNullOfOrNull { l -> runCatching { org.json.JSONArray(l) }.getOrNull() }
        val formats = ArrayList<YtFormat>()
        for (i in 0 until (list?.length() ?: 0)) {
            val f = list!!.optJSONObject(i) ?: continue
            val url = f.text("url") ?: continue
            if (f.optBoolean("has_drm")) continue
            fun codec(k: String) = f.text(k)?.takeIf { it != "none" }
            val headers = f.optJSONObject("http_headers")
            formats += YtFormat(
                f.optString("format_id"), url, f.optString("protocol"), f.optString("ext"), codec("vcodec"), codec("acodec"),
                f.optInt("width"), f.optInt("height"), f.optDouble("fps", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                (f.optDouble("tbr", 0.0).takeIf { !it.isNaN() } ?: 0.0).times(1000).toLong(), f.optLong("filesize", -1).takeIf { it > 0 } ?: -1,
                f.text("dynamic_range").let { it != null && it != "SDR" }, f.optInt("language_preference", -1), f.optString("format_note"),
                f.optLong("available_at"), headers?.keys()?.asSequence()?.filter { it in KEPT }?.associateWith { headers.getString(it) }.orEmpty(),
            )
        }
        return YtVideo(
            about.optString("id"), about.text("title") ?: "YouTube video", about.text("channel") ?: about.text("uploader").orEmpty(),
            about.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0, formats,
        )
    }

    private val KEPT = setOf("User-Agent", "Origin", "Referer")

    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).ifBlank { null }

    /**
     * Says in plain words why YouTube refused. [FatalDownloadException] if waiting won't help, another exception if
     * it may; null if the reason isn't known, which can mean that yt-dlp is out of date.
     */
    internal fun explain(output: String, who: String = "YouTube"): Exception? {
        val other = who != "YouTube"
        val t = output.replace('’', '\'')
        fun has(vararg words: String) = words.any { t.contains(it, ignoreCase = true) }
        return when {
            has("not a bot") -> IOException("$who wants to make sure this connection isn't a robot. Try again, or use another network. On mobile data it often helps to turn flight mode on and off.")
            has("confirm your age", "age-restricted", "inappropriate for some users") -> FatalDownloadException("This video has an age limit. $who only shows it to people who are signed in, so Surge can't save it.")
            has("private video", "video is private") -> FatalDownloadException("This video is private.")
            has("members-only", "join this channel", "available to this channel's members") -> FatalDownloadException("This video is only for members of the channel.")
            has("requires payment", "requires purchase", "YouTube Premium", "rent or buy") -> FatalDownloadException("This video has to be paid for, so it can't be saved.")
            has("DRM protected", "DRM-protected", "DRM protection", "is DRM") -> FatalDownloadException("This video is protected (DRM), so it can't be saved.")
            has("in your country", "from your location", "geo restrict") -> FatalDownloadException("$who doesn't show this video in your country.")
            has("live event will begin", "premieres in", "premiere will begin", "offline.") -> FatalDownloadException("This video hasn't started yet.")
            has("has been removed", "no longer available", "account associated with this video has been terminated", "video unavailable", "video is unavailable", "video is not available", "does not exist", "This playlist type is unviewable") ->
                FatalDownloadException("$who says this video isn't available.", if (other) Sites.TRY_PAGE else 0)
            has("HTTP Error 429", "Too Many Requests", "rate-limited", "rate limited") -> IOException("$who is getting too many requests from this connection. Try again later.")
            has("getaddrinfo", "timed out", "Network is unreachable", "Connection refused", "Connection reset", "Failed to resolve", "No address associated", "HTTP Error 5", "Remote end closed", "CONNECT tunnel", "Tunnel connection failed") ->
                IOException("Couldn't reach $who. Check your internet connection.")
            other && has("login", "log in", "logged in", "logged-in", "sign in", "signed in", "registered users", "authentication", "--cookies", "--username", "--netrc", "private account", "follow this account") ->
                FatalDownloadException("$who only shows this to people who are signed in, so Surge can't read it.", Sites.TRY_PAGE)
            other && has("no video", "no media", "No formats", "Requested format is not available", "is not a video", "no videos") -> FatalDownloadException(Sites.NOTHING, Sites.TRY_PAGE)
            else -> null
        }
    }

    internal fun unknown(output: String, who: String = "YouTube"): String {
        if (who != "YouTube" && Regex("TLS fingerprint|impersonat|HTTP Error 40[13]", RegexOption.IGNORE_CASE).containsMatchIn(output)) return "$who turned Surge away. It may only answer to web browsers, or to people who are signed in."
        val line = output.lineSequence().lastOrNull { it.startsWith("ERROR") }.orEmpty()
            .removePrefix("ERROR:").replace(Regex("^\\s*\\[[^]]+]\\s*(?:[\\w\\-]{6,}:\\s*)?"), "").substringBefore("; please report").substringBefore(". See ").trim()
        return if (line.isEmpty()) (if (who == "YouTube") NOTHING else Sites.NOTHING) else "$who couldn't be read: ${line.take(160)}"
    }
}
