package com.surge.dm.engine.youtube

import android.content.Context
import android.os.Build
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.stream.resolveUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** A video or a song that is known by the page it's on: YouTube's, or one of another site. */
internal interface PageVideo {
    /** The page. */
    val link: String
    /** Which one, if the page has several: 1 for the first. 0 if it has just one. */
    val part: Int
    val title: String
    val seconds: Double
    /** Address of its preview picture. */
    val picture: String?
    /** The biggest one, if it's another. */
    val art: String? get() = null
    /** The addresses inside work until then (seconds since 1970). */
    val until: Long

    /** The sizes to choose from, best first. */
    fun picks(): List<StreamPick>
    fun soundPick(): StreamPick?
    /** The sound alone, in every kind of file it can be saved as. */
    fun soundPicks(): List<StreamPick> = listOfNotNull(soundPick())
    /** What to fetch for [pick]: "v" for the picture (or everything), "a" for sound that comes separately. */
    fun choose(pick: StreamPick): List<Pair<String, YtFormat>>
    /** The version with this id, if the site (still) offers it. */
    fun find(id: String): YtFormat?
    /** Describes what [choose] came up with. */
    fun describe(chosen: List<Pair<String, YtFormat>>): StreamPick?
}

/** A video of a site other than YouTube. Every site says different things about its files, and some say very little. */
internal class SiteVideo(
    override val link: String, override val part: Int, override val title: String, val by: String, override val seconds: Double,
    override val picture: String?, formats: List<YtFormat>, override val art: String? = null,
) : PageVideo {
    override val until: Long = System.currentTimeMillis() / 1000 + 1200

    // yt-dlp lists them from the worst to the best, by its own knowledge of the site.
    private val usable = formats.filter { it.direct || it.hls || it.pieces.isNotEmpty() }
    private val place = usable.withIndex().associate { (i, f) -> f to i }

    /** Goes into an MP4 next to a picture. */
    private fun aac(f: YtFormat) = f.sound!!.let { it.startsWith("mp4a") || it.startsWith("aac") || it == YtFormat.UNKNOWN && f.ext in setOf("m4a", "mp4", "aac") }
    private val sounds = usable.filter { it.picture == null && it.sound != null }
    private val pair = sounds.filter(::aac).maxWithOrNull(compareBy({ it.language }, { place[it] }))

    /** The best sound by itself. Rare formats only if there is nothing every phone plays. */
    val sound: YtFormat? = sounds.maxWithOrNull(compareBy({ if (aac(it) || it.sound!!.startsWith("mp3") || it.ext == "mp3") 2 else if (it.direct) 1 else 0 }, { it.language }, { place[it] }))

    /** For every size the version most phones play best, biggest first. */
    val pictures: List<YtFormat> = usable.filter { it.picture != null }
        .let { all -> all.filter { !it.hdr }.ifEmpty { all } }
        // Without sound only if there is none at all.
        .let { all -> if (pair == null && all.any { it.sound != null }) all.filter { it.sound != null } else all }
        .let { all -> all.filter { whole(it) || it.picture!!.let { c -> !c.startsWith("vp8") && !c.startsWith("vp08") && !c.startsWith("theora") } }.ifEmpty { all } }
        // Android 10 and 11 don't know VP9 in an MP4.
        .let { all -> if (Build.VERSION.SDK_INT >= 31) all else all.filter { whole(it) || !it.picture!!.startsWith("vp") && (!it.picture.startsWith("av01") || YouTube.playsAv1) }.ifEmpty { all } }
        .groupBy { if (it.short > 0) "${it.short}" else it.id }
        .map { (_, same) -> same.maxWithOrNull(compareBy({ fit(it) }, { it.fps > 32 }, { place[it] }))!! }
        // Facebook's "HD" and Instagram's "1", "2" and "3" are one of the sizes once more, TikTok's "download" is one with its mark on it.
        .let { all -> if (all.any { it.short > 0 }) all.filter { it.short > 0 || !Regex("hd|sd|download|\\d{1,3}").matches(it.id.lowercase()) } else all }
        .sortedWith(compareByDescending<YtFormat> { it.short }.thenByDescending { place[it] })

    /** One finished file with everything in it. */
    private fun whole(f: YtFormat) = f.direct && (f.sound != null || pair == null)

    private fun fit(f: YtFormat): Int {
        val codec = f.picture!!.let { c -> when { c == YtFormat.UNKNOWN || c.startsWith("avc") || c.startsWith("h264") -> 3; c.startsWith("vp") -> 2; c.startsWith("h265") || c.startsWith("hev") || c.startsWith("hvc") -> 1; c.startsWith("av01") -> 1; else -> 0 } }
        return codec * 10 + (if (whole(f)) 3 else if (f.direct) 2 else 1) - if ("watermark" in f.note.lowercase()) 100 else 0
    }

    private fun total(f: YtFormat): Long {
        val more = pair?.takeIf { f.picture != null && f.sound == null }
        if (f.size > 0 && (more == null || more.size > 0) && seconds > 0) return ((f.size + (more?.size ?: 0)) * 8 / seconds).toLong()
        return f.rate + (more?.rate ?: 0)
    }

    private fun label(f: YtFormat): String = when {
        f.short > 0 -> "${f.short}p" + if (f.fps > 32) Math.round(f.fps).toString() else ""
        pictures.size == 1 -> "Original"
        f.id.lowercase() in setOf("hd", "sd", "hq", "lq") -> f.id.uppercase()
        else -> f.id.replace('_', ' ').replaceFirstChar { it.uppercase() }.take(18)
    }

    private fun pickOf(f: YtFormat) = StreamPick(false, f.id, YouTube.SOUND, label(f), total(f), seconds, page = true, height = f.short, part = part)

    override fun picks(): List<StreamPick> = pictures.map(::pickOf)

    /** The smallest version with sound in it, for sites that don't offer the sound by itself. */
    private val mixed: YtFormat? = pictures.lastOrNull { it.sound != null && it.ext != "webm" && it.ext != "ogv" }

    override fun soundPick(): StreamPick? = when {
        sound != null -> StreamPick(false, null, YouTube.SOUND, if (pictures.isEmpty()) soundExt.uppercase() else "Audio only", total(sound), seconds, page = true, part = part)
        mixed != null -> StreamPick(false, null, YouTube.SOUND, "Audio only", 0, seconds, page = true, part = part)
        else -> null
    }

    /** What the sound's file is called at the end. */
    val soundExt: String get() = sound?.let { YouTube.soundExt(it) } ?: "m4a"

    override fun find(id: String) = usable.firstOrNull { it.id == id }

    override fun choose(pick: StreamPick): List<Pair<String, YtFormat>> {
        val p = if (pick.video == null) null
        else pictures.firstOrNull { it.id == pick.video && it.short == pick.height }
            ?: pictures.firstOrNull { it.short in 1..pick.height } ?: pictures.firstOrNull { it.short == 0 } ?: pictures.lastOrNull()
        if (p == null) return listOf("a" to (sound ?: mixed ?: throw FatalDownloadException(if (pick.video == null) "This video has no sound that can be saved by itself. Choose the video instead." else Sites.NOTHING)))
        return if (p.sound != null || pair == null) listOf("v" to p) else listOf("v" to p, "a" to pair)
    }

    override fun describe(chosen: List<Pair<String, YtFormat>>): StreamPick? = if (chosen[0].first == "a") soundPick() else pickOf(chosen[0].second)
}

/** An item of a playlist, an album or a profile, not looked at yet. */
internal class SiteEntry(
    val url: String, val title: String, val seconds: Double, val picture: String?,
    /** The list doesn't say what it's called; [title] is made from its address. */
    val guessed: Boolean = false,
)

/** What a page has: its [videos] and [photos], or a list of [entries] with pages of their own. */
internal class SiteFound(
    val title: String, val videos: List<SiteVideo>, val entries: List<SiteEntry>, val photos: List<SitePhoto> = emptyList(), val by: String = "",
    /** Something the user should know. */
    val note: String? = null,
)

/** Finds the videos and songs of the many sites yt-dlp can read. */
internal object Sites {
    const val NOTHING = "There is no video on this page that can be saved."
    /** Goes with a refusal that a real browser may not get: the page itself is still worth a look. */
    const val TRY_PAGE = -1
    private const val HOURS = 6 * 3600_000L

    private lateinit var app: Context
    internal val hosts: MutableSet<String> by lazy { runCatching { app.assets.open("youtube/sites").use { it.reader().readLines() } }.getOrDefault(emptyList()).filter { it.isNotBlank() }.toHashSet() }
    /** Short addresses that only lead to a longer one. */
    private val SHORT = setOf("t.co", "fb.watch", "redd.it", "v.redd.it", "pin.it", "b23.tv", "lnkd.in", "fb.me", "tinyurl.com", "bit.ly")
    /** The addresses some sites make when something is shared. They only lead to the real one, and yt-dlp's readers don't know them. */
    @Volatile internal var shared = Regex("^https?://(?:[\\w-]+\\.)?(?:facebook\\.com/share/|instagram\\.com/share/|reddit\\.com/(?:r|u|user)/[^/?#]+/s/|v[mt]\\.tiktok\\.com/|tiktok\\.com/t/)")
    /** Sites that are about listening. */
    private val MUSIC = setOf("soundcloud.com", "bandcamp.com", "mixcloud.com", "audiomack.com", "audius.co", "podcasts.apple.com", "hearthis.at", "jamendo.com", "freesound.org", "audioboom.com", "anchor.fm", "omny.fm", "iheart.com", "podbean.com")
    private val PLAYERS = Regex(
        "^https?://(?:player\\.vimeo\\.com/video/|(?:www\\.|geo\\.)?dailymotion\\.com/(?:embed/|player)|(?:www\\.)?facebook\\.com/plugins/video|(?:www\\.)?tiktok\\.com/(?:embed|player)/|streamable\\.com/|rumble\\.com/embed/|" +
            "(?:player|clips)\\.twitch\\.tv/|w\\.soundcloud\\.com/player|bandcamp\\.com/EmbeddedPlayer|ok\\.ru/videoembed/|(?:www\\.)?vk\\.com/video_ext|platform\\.twitter\\.com/embed/Tweet|(?:www\\.)?instagram\\.com/(?:p|reel|tv)/[^/]+/embed|" +
            "embed\\.ted\\.com/|archive\\.org/embed/|(?:www\\.)?loom\\.com/embed/|player\\.bilibili\\.com/|fast\\.wistia\\.(?:net|com)/embed/|(?:www\\.)?mixcloud\\.com/widget/)",
    )

    /** What was found lately, so that starting a download right after choosing it doesn't ask again. */
    private val known = object : LinkedHashMap<String, SiteVideo>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, SiteVideo>) = size > 60
    }

    fun init(context: Context) { app = context.applicationContext }

    /** The host itself, or one it belongs to: "clips.twitch.tv" is part of "twitch.tv". */
    private fun within(host: String, set: Set<String>): Boolean {
        var h = host
        while ('.' in h) { if (h in set) return true; h = h.substringAfter('.') }
        return false
    }

    /** yt-dlp has a reader for this site. (It may still not know this kind of page.) */
    fun knows(url: String): Boolean = ::app.isInitialized && !YouTube.isYouTube(url) && hostOf(url).let { within(it, hosts) || it in SHORT }

    fun isMusic(url: String) = within(hostOf(url), MUSIC)

    /** The player of a known site, shown inside another page. */
    fun isPlayer(url: String) = PLAYERS.containsMatchIn(url)

    /** "Vimeo" for vimeo.com, "bbc.co.uk" where the name alone would look odd. */
    fun name(url: String): String {
        val h = hostOf(url)
        return NAMES.entries.firstOrNull { h == it.key || h.endsWith("." + it.key) }?.value ?: h.removePrefix("m.").ifBlank { "The site" }
    }
    private val NAMES = mapOf(
        "tiktok.com" to "TikTok", "instagram.com" to "Instagram", "facebook.com" to "Facebook", "x.com" to "X", "twitter.com" to "X", "reddit.com" to "Reddit", "vimeo.com" to "Vimeo",
        "dailymotion.com" to "Dailymotion", "twitch.tv" to "Twitch", "soundcloud.com" to "SoundCloud", "bandcamp.com" to "Bandcamp", "pinterest.com" to "Pinterest", "tumblr.com" to "Tumblr",
        "bilibili.com" to "Bilibili", "vk.com" to "VK", "ok.ru" to "OK.ru", "rumble.com" to "Rumble", "kick.com" to "Kick", "snapchat.com" to "Snapchat", "linkedin.com" to "LinkedIn", "ted.com" to "TED", "imgur.com" to "Imgur",
    )

    /** Video pages (their number, and the key of an unlisted one), and where their public player is. */
    internal val publicPlayers = linkedMapOf(Regex("^https?://(?:www\\.)?vimeo\\.com/(?:channels/[^/?#]+/|groups/[^/?#]+/videos/|(?:album|showcase)/\\d+/video/|video/)?(\\d+)(?:/([0-9a-f]{6,}))?/?(?:[?#].*)?$") to "https://player.vimeo.com/video/")

    /**
     * Vimeo's own pages only answer programs that are signed in. Its player, the one other websites show, answers
     * everyone, as long as the video's owner allows that.
     */
    fun player(url: String): String {
        val (m, to) = publicPlayers.entries.firstNotNullOfOrNull { (page, to) -> page.find(url)?.let { it to to } } ?: return url
        val hash = m.groupValues[2].ifEmpty { Regex("[?&]h=([0-9a-f]{6,})").find(url)?.groupValues?.get(1).orEmpty() }
        return to + m.groupValues[1] + if (hash.isEmpty()) "" else "?h=$hash"
    }

    /** Follows "t.co/abc", "facebook.com/share/v/abc" and their like to the page they stand for. */
    suspend fun unshorten(url: String): String {
        if (hostOf(url) !in SHORT && !shared.containsMatchIn(url)) return url
        return runInterruptible(Dispatchers.IO) { runCatching { real(url) }.getOrNull() ?: url }
    }

    private fun real(url: String): String {
        val c = Http.open(RequestSpec(url, headers = Http.LIKE_A_BROWSER), null, timeoutMs = 12_000)
        try {
            val to = c.url.toString()
            // "Please log in first, then you get to…"
            if ("/login" in c.url.path) return Regex("[?&]next=([^&#]+)").find(to)?.let { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }?.takeIf { it.startsWith("http") && !shared.containsMatchIn(it) } ?: url
            if (!shared.containsMatchIn(to)) return to
            // Phones get a page instead of a redirect. It says which one it is.
            if (c.responseCode != 200) return url
            val head = org.jsoup.Jsoup.parse(String(with(Http) { c.inputStream.use { it.readNBytesCompat(2 shl 20) } }, Charsets.UTF_8), to)
            return (head.select("link[rel=canonical]").map { it.absUrl("href") } + head.select("meta[property=og:url]").map { it.absUrl("content") })
                .firstOrNull { it.startsWith("http") && !shared.containsMatchIn(it) && java.net.URI(it).path.orEmpty().length > 1 } ?: url
        } finally { c.disconnect() }
    }

    /**
     * Looks behind a link. Null if yt-dlp has no reader for this page. With [anyPage] it also searches pages of sites
     * it doesn't know for players it does know. With [photos] the pictures of a post without a video count, too.
     * [spec] can bring the cookies of a site the user is signed in to.
     */
    suspend fun look(spec: RequestSpec, anyPage: Boolean = false, photos: Boolean = false, onStep: (String) -> Unit = {}): SiteFound? {
        val name = name(spec.url)
        onStep(YouTube.step("Asking $name about this link…"))
        val lines = ask(spec, listOf("--playlist-end", "${YouTube.MAX_LIST}") + if (photos) listOf("--ignore-no-formats-error") else emptyList(), anyPage) ?: return null
        val found = read(lines, spec.url, photos = photos)
        if (found.videos.isEmpty() && found.entries.isEmpty() && found.photos.isEmpty()) throw FatalDownloadException(NOTHING, TRY_PAGE)
        remember(found.videos)
        YouTube.lookForUpdates()
        return found
    }

    /** One video when its download starts. Null if yt-dlp has no reader for this page. */
    suspend fun video(spec: RequestSpec, part: Int, onStep: (String) -> Unit = {}): PageVideo? = video(spec, part, onStep, follow = true)

    private suspend fun video(spec: RequestSpec, part: Int, onStep: (String) -> Unit, follow: Boolean): PageVideo? {
        synchronized(known) { known[key(spec.url, part)] }?.takeIf { it.until > System.currentTimeMillis() / 1000 }?.let { return it }
        val url = unshorten(spec.url)
        YouTube.videoId(url)?.let { return YouTube.video(it, onStep = onStep) }
        onStep(YouTube.step("Asking ${name(url)} about the video…"))
        if (Posts.place(url) != null) return post(spec, url, part, onStep)
        val lines = ask(spec.copy(url = url), if (part > 0) listOf("--playlist-items", "$part") else listOf("--playlist-end", "2"), true) ?: return null
        val found = read(lines, spec.url, part)
        found.entries.singleOrNull()?.takeIf { found.videos.isEmpty() && it.url != url }?.let { e ->
            YouTube.videoId(e.url)?.let { return YouTube.video(it, onStep = onStep) }
            // A list of just one.
            if (follow) return video(spec.copy(url = e.url), 0, onStep, follow = false)
        }
        // The link leads to a file that isn't a video.
        if (found.videos.isEmpty() && found.entries.isEmpty()) return null
        val v = found.videos.singleOrNull() ?: throw FatalDownloadException(
            SEVERAL,
        )
        synchronized(known) { known[key(spec.url, part)] = v }
        return v
    }

    /** The same way as when it was chosen: then it has the same files, and a download that waited goes on with its own. */
    private suspend fun post(spec: RequestSpec, url: String, part: Int, onStep: (String) -> Unit): PageVideo {
        val found = Posts.look(spec.copy(url = url), null, onStep)
        val all = if (part > 0) found.videos.filter { it.part == part } else found.videos
        if (all.size > 1) throw FatalDownloadException(SEVERAL)
        val v = all.singleOrNull()?.takeIf { it.pictures.isNotEmpty() || "/photo/" !in url }
            ?: throw FatalDownloadException(if (found.photos.isNotEmpty()) "This link holds photos. Paste it under Link to choose from them." else NOTHING)
        synchronized(known) { known[key(spec.url, part)] = v }
        return v
    }
    private const val SEVERAL = "This link holds several videos. Paste it under Link to choose from them."

    fun remember(videos: List<SiteVideo>) = synchronized(known) { videos.forEach { known[key(it.link, it.part)] = it } }
    fun forget(url: String, part: Int) { synchronized(known) { known.remove(key(url, part)) } }
    private fun key(url: String, part: Int) = "$part $url"

    private val PRINT = listOf(
        "--flat-playlist", "--no-playlist", "--extractor-retries", "1", "--format", "b*",
        "--print", "%(.{_type,id,title,uploader,channel,artist,duration,live_status,webpage_url,url,playlist_title,playlist_index,playlist_count,thumbnail,thumbnails})j",
        "--print", "%(formats.:.{format_id,url,protocol,ext,vcodec,acodec,width,height,resolution,fps,tbr,filesize,filesize_approx,dynamic_range,language_preference,format_note,has_drm,http_headers,cookies,fragments,fragment_base_url})j",
    )

    /** The lines yt-dlp prints, or null if it has no reader for this page. */
    private suspend fun ask(spec: RequestSpec, more: List<String>, anyPage: Boolean): List<String>? {
        if (!::app.isInitialized) return null
        val name = name(spec.url)
        val jar = spec.cookies?.takeIf { it.isNotBlank() }?.let { cookieFile(it, hostOf(spec.url)) }
        val args = buildList {
            addAll(listOf("--socket-timeout", "20", "--no-warnings"))
            // A shared link that didn't say where it leads: yt-dlp's reader for unknown pages can follow it, too.
            if (!anyPage && !shared.containsMatchIn(spec.url)) addAll(listOf("--ies", "default,-generic"))
            addAll(PRINT); addAll(more)
            spec.referer?.takeIf { it.isNotBlank() }?.let { addAll(listOf("--referer", it)) }
            jar?.let { addAll(listOf("--cookies", it.path)) }
            add("--"); add(player(spec.url))
        }
        try {
            var again = false
            while (true) {
                try {
                    return YtDlp.run(app, args, 120_000)
                } catch (e: YtDlp.Failed) {
                    if (Regex("No suitable extractor|Unsupported URL|determined to be primarily used for piracy").containsMatchIn(e.output)) return null
                    YouTube.explain(e.output, name)?.let { throw it }
                    // Not a known reason: the site may have changed. A newer yt-dlp may know how to read it now.
                    val fresh = !again && System.currentTimeMillis() - YtDlp.checkedAt(app) !in 0 until HOURS && try {
                        YtDlp.update(app) == YtDlp.Update.NEW
                    } catch (c: CancellationException) { throw c } catch (_: Exception) { false }
                    if (!fresh) throw FatalDownloadException(YouTube.unknown(e.output, name), TRY_PAGE)
                    again = true
                }
            }
        } finally {
            jar?.delete()
        }
    }

    /** The cookies typed in under Advanced, in the form yt-dlp reads. They only go to the site they were entered for. */
    private fun cookieFile(cookies: String, host: String): File {
        val f = File.createTempFile("jar", ".txt", app.cacheDir)
        val rows = cookies.split(';').map { it.trim() }.filter { '=' in it }.joinToString("") { c ->
            "." + host.removePrefix("m.") + "\tTRUE\t/\tFALSE\t0\t" + c.substringBefore('=').trim() + "\t" + c.substringAfter('=').trim().replace(Regex("[\\t\\r\\n]"), "") + "\n"
        }
        f.writeText("# Netscape HTTP Cookie File\n$rows")
        return f
    }

    /** "3.7K views · 248K reactions | " in front of a name on Facebook: old news a minute later. */
    private val COUNTED = Regex("^(?:[\\d.,]+\\s?[KMB]? (?:views?|reactions?|comments?|shares?|likes?|plays?)(?: · | \\| ))+(?=\\S)", RegexOption.IGNORE_CASE)

    /** Reads yt-dlp's answer: two lines for every item, what it is and its files. */
    internal fun read(lines: List<String>, page: String, part: Int = 0, photos: Boolean = false): SiteFound {
        val videos = ArrayList<SiteVideo>()
        val pictures = ArrayList<SitePhoto>()
        var by = ""
        val entries = LinkedHashMap<String, SiteEntry>()
        var listTitle = ""
        var live = false
        var i = 0
        while (i < lines.size) {
            val o = runCatching { JSONObject(lines[i]) }.getOrNull()
            i++
            if (o == null) continue
            val list = lines.getOrNull(i)?.takeIf { it.startsWith("[") }?.let { runCatching { JSONArray(it) }.getOrNull() }
            if (list != null) i++
            if (listTitle.isEmpty()) listTitle = o.text("playlist_title").orEmpty()
            var title = o.text("title")?.replace(Regex("\\s+"), " ")?.trim()?.replace(COUNTED, "")
            // yt-dlp numbers the videos of an ordinary page, even if there is only one.
            if (o.optString("id").endsWith("-1") && o.optInt("playlist_count", 0) <= 1) title = title?.removeSuffix(" (1)")
            val seconds = o.optDouble("duration", 0.0).takeIf { it > 0 } ?: 0.0
            val number = o.optInt("playlist_index", 0)
            if (o.optString("_type").startsWith("url") || list == null) {
                val url = (o.text("url") ?: o.text("webpage_url"))?.takeIf { it.startsWith("http") } ?: continue
                entries.getOrPut(url) { SiteEntry(url, title ?: slug(url) ?: "Item ${number.takeIf { it > 0 } ?: (entries.size + 1)}", seconds, picture(o, page), guessed = title == null) }
                continue
            }
            if (o.text("live_status") in setOf("is_live", "is_upcoming")) { live = true; continue }
            val formats = formats(list)
            if (photos) {
                if (by.isEmpty()) by = o.text("uploader") ?: o.text("channel").orEmpty()
                if (formats.isEmpty()) photo(o, page)?.let { pictures += it; if (listTitle.isEmpty()) listTitle = title.orEmpty().replaceFirst("Video by ", "Photo by ") }
            }
            if (formats.isEmpty()) continue
            // Several in one post have the same page: its number tells them apart.
            val several = o.optInt("playlist_count", 0) > 1 || number > 1
            val here = o.text("webpage_url")?.takeIf { it.startsWith("http") && !several && part == 0 && YouTube.videoId(it) != null }
            val v = SiteVideo(
                here ?: page, if (part > 0) part else if (several) number else 0, (title ?: "Video").let { if (it.length > 120) it.take(120).substringBeforeLast(' ').trimEnd() + "…" else it },
                o.text("uploader") ?: o.text("channel") ?: o.text("artist").orEmpty(), seconds, picture(o, page), formats, original(o, page),
            )
            if (v.pictures.isNotEmpty() || v.sound != null) videos += v
        }
        if (videos.isEmpty() && entries.isEmpty() && pictures.isEmpty() && live) throw FatalDownloadException("This is a live stream. It can be saved once the broadcast is over.")
        return SiteFound(listTitle, videos, entries.values.toList(), pictures, by)
    }

    /** What yt-dlp takes for the preview of a video is the photo itself if there is no video. */
    private fun photo(o: JSONObject, page: String): SitePhoto? {
        val all = o.optJSONArray("thumbnails")?.let { a -> List(a.length()) { a.optJSONObject(it) }.filterNotNull() }.orEmpty().mapNotNull { t -> whole(t.text("url"), o, page)?.let { SitePhoto(it, t.optInt("width"), t.optInt("height")) } }
        val top = Posts.biggest(all) ?: whole(o.text("thumbnail"), o, page)?.let { SitePhoto(it, 0, 0) } ?: return null
        return SitePhoto(top.url, top.width, top.height, Posts.preview(all))
    }

    /** "my-new-song" at the end of an address, as a name. */
    private fun slug(url: String): String? = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        .let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }.replace(Regex("[-_]+"), " ").trim()
        .takeIf { s -> s.length > 3 && s.any(Char::isLetter) && !s.any { it == '.' } }?.replaceFirstChar { it.uppercase() }

    private fun whole(u: String?, o: JSONObject, page: String) = u?.let { resolveUrl(o.text("webpage_url")?.takeIf { it.startsWith("http") } ?: page, it) }?.takeIf { it.startsWith("http") }

    /** The best picture the site has: yt-dlp sorts them. */
    private fun original(o: JSONObject, page: String): String? =
        whole(o.text("thumbnail"), o, page) ?: o.optJSONArray("thumbnails")?.let { a -> (a.length() - 1 downTo 0).firstNotNullOfOrNull { whole(a.optJSONObject(it)?.text("url"), o, page) } }

    /** A preview that is big enough, but not a poster of several megabytes. */
    private fun picture(o: JSONObject, page: String): String? {
        fun full(u: String?) = whole(u, o, page)
        val all = o.optJSONArray("thumbnails")?.let { a -> List(a.length()) { a.optJSONObject(it) }.filterNotNull() }.orEmpty().filter { full(it.text("url")) != null }
        return all.filter { it.optInt("width") in 320..1300 }.minByOrNull { it.optInt("width") }?.let { full(it.text("url")) }
            ?: full(o.text("thumbnail")) ?: all.lastOrNull()?.let { full(it.text("url")) }
    }

    private fun formats(list: JSONArray): List<YtFormat> {
        val out = ArrayList<YtFormat>()
        for (i in 0 until list.length()) {
            val f = list.optJSONObject(i) ?: continue
            val url = f.text("url") ?: continue
            val note = f.optString("format_note").let { if (it == "null") "" else it }
            val ext = f.optString("ext").lowercase()
            // yt-dlp doesn't notice Vimeo's protected videos, but their address says so.
            if (f.optBoolean("has_drm") || "/playlist/drm/" in url || ext in setOf("mhtml", "vtt", "srt", "json") || "DAMAGED" in note) continue
            var picture = f.text("vcodec")
            var sound = f.text("acodec")
            // Many sites don't say what's inside. Then the file's kind has to tell.
            val plain = ext in AUDIO || f.optString("resolution") == "audio only"
            if (picture == null) picture = if (plain) "none" else YtFormat.UNKNOWN
            if (sound == null) sound = YtFormat.UNKNOWN
            fun codec(c: String) = c.lowercase().takeIf { it != "none" }
            var w = f.optInt("width"); var h = f.optInt("height")
            if (w == 0 && h == 0) Regex("(?<!\\d)(\\d{3,4})p(?!\\w*x)").find("${f.optString("format_id")} ${f.optString("resolution")}")?.let { h = it.groupValues[1].toInt() }
            if (w == 0 && h > 0) w = (h * 16 + 8) / 9
            if (h == 0 && w > 0) h = w * 9 / 16
            val base = f.text("fragment_base_url")
            val pieces = f.optJSONArray("fragments")?.let { a -> List(a.length()) { a.optJSONObject(it) }.mapNotNull { p -> p?.let { (it.text("url") ?: it.text("path"))?.let { u -> resolveUrl(base ?: url, u) }?.let { u -> YtFormat.Part(u, p.optDouble("duration", 0.0).takeIf { d -> d > 0 } ?: 0.0) } } } }.orEmpty()
            val dash = f.optString("protocol").startsWith("http_dash")
            val headers = f.optJSONObject("http_headers")
            fun number(k: String) = f.optDouble(k, 0.0).takeIf { !it.isNaN() } ?: 0.0
            val media = YtFormat(
                f.optString("format_id"), if (dash && pieces.size == 1) pieces[0].url else url, if (dash && pieces.size == 1) "https" else f.optString("protocol"), ext, codec(picture), codec(sound), w, h, number("fps"),
                (number("tbr") * 1000).toLong(), (f.optLong("filesize", 0).takeIf { it > 0 } ?: -1), f.text("dynamic_range").let { it != null && it != "SDR" }, f.optInt("language_preference", -1),
                note, 0, headers?.keys()?.asSequence()?.filter { it !in DROPPED }?.associateWith { headers.getString(it) }.orEmpty(),
                pieces = if (dash && pieces.size > 1) pieces else emptyList(), cookies = f.text("cookies")?.let(::cookies),
            )
            if (media.picture == null && media.sound == null) continue
            if (media.direct || media.hls || media.pieces.isNotEmpty()) out += media
        }
        return out
    }

    private val AUDIO = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "weba", "mka", "alac", "aiff")
    private val DROPPED = setOf("Accept-Encoding", "Cookie", "Connection", "Host", "Range")
    private val ATTRIBUTES = setOf("domain", "path", "secure", "expires", "version", "httponly", "samesite", "max-age")

    /** "a=1; Domain=.x.com; Path=/; b=2; …" the way yt-dlp writes it, as a browser would send it: "a=1; b=2". */
    internal fun cookies(text: String): String? = Regex("\\s*(?:([^=;\\s]+)=(\"(?:[^\"\\\\]|\\\\.)*\"|[^;]*)|[^;]+)").findAll(text)
        .filter { it.groupValues[1].isNotEmpty() && it.groupValues[1].lowercase() !in ATTRIBUTES }
        .joinToString("; ") { m -> m.groupValues[1] + "=" + m.groupValues[2].trim().let { v -> if (v.length > 1 && v.startsWith('"')) v.substring(1, v.length - 1).replace(Regex("\\\\([0-7]{3})")) { o -> o.groupValues[1].toInt(8).toChar().toString() }.replace(Regex("\\\\(.)"), "$1") else v } }
        .ifBlank { null }

    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).ifBlank { null }
}
