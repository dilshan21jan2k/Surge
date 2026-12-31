package com.surge.dm.engine.youtube

import com.surge.dm.data.StreamPick
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.PageScanner
import com.surge.dm.engine.stream.hostOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject

internal class SongList(val title: String, val songs: List<Song>, val one: Boolean)

/** A song from a Spotify link, with the same recording from YouTube Music. */
internal class SpotifySong(val song: Song, val match: Song, val video: YtVideo) : PageVideo {
    override val link get() = Spotify.link(song.id)
    override val part get() = 0
    override val title get() = song.name
    override val seconds get() = video.seconds
    override val picture get() = song.picture ?: match.picture
    override val art get() = details.cover
    override val until get() = video.until
    override fun picks() = emptyList<StreamPick>()
    override fun soundPick() = video.soundPick()
    override fun soundPicks() = video.soundPicks()
    override fun choose(pick: StreamPick) = video.choose(pick.copy(video = null))
    override fun find(id: String) = video.find(id)
    override fun describe(chosen: List<Pair<String, YtFormat>>) = video.describe(chosen)
    /** Spotify's own details, and YouTube Music's where Spotify's are missing. */
    val details: Song get() = song.copy(album = song.album ?: match.album, cover = song.cover ?: match.cover)
}

/**
 * Spotify's own files are copy-protected, and Surge leaves them alone. What Spotify tells everyone about a link (title,
 * artist, length, cover) is enough to find the same recording on YouTube Music, and that is what gets saved.
 */
internal object Spotify {
    const val MAX_LIST = 100
    internal var web = "https://open.spotify.com" // another address in tests

    private val HOSTS = setOf("open.spotify.com", "play.spotify.com", "spotify.link", "spotify.app.link")
    private val LINK = Regex("(?:open|play)\\.spotify\\.com/(?:intl-[\\w-]+/)?(?:embed/)?(?:user/[^/?#]+/)?([a-z]+)/([A-Za-z0-9]{22})(?![A-Za-z0-9])")
    private val songs = object : LinkedHashMap<String, Song>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Song>) = size > 300
    }
    /** The song on YouTube Music. */
    private val found = object : LinkedHashMap<String, Song>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Song>) = size > 300
    }

    fun isSpotify(url: String) = hostOf(url) in HOSTS
    fun link(id: String) = "https://open.spotify.com/track/$id"

    /** "track" to "4PTG…", or null. */
    private fun parts(url: String): Pair<String, String>? = LINK.find(url)?.let { it.groupValues[1] to it.groupValues[2] }

    fun trackId(url: String): String? = parts(url)?.takeIf { it.first == "track" }?.second

    /** The links the app shares can be short ones that only lead to the real one. */
    private suspend fun whole(url: String): Pair<String, String> {
        val p = parts(url) ?: runInterruptible(Dispatchers.IO) {
            val page = Http.fetchPage(RequestSpec(url))
            parts(page.url) ?: parts(PageScanner.unescape(String(page.bytes, Charsets.UTF_8)))
        }
        return when (p?.first) {
            "track", "album", "playlist", "artist" -> p
            "episode", "show" -> throw FatalDownloadException("Surge can save songs from Spotify links, but not podcasts.")
            else -> throw FatalDownloadException("Open a song, an album or a playlist in Spotify, choose Share and copy its link.")
        }
    }

    /** What is behind a link: a song, or the songs of an album, a playlist or an artist. */
    suspend fun look(url: String): SongList {
        val (kind, id) = whole(url)
        val e = entity(kind, id)
        if (kind == "track") return song(e, id).let { SongList(it.name, listOf(it), one = true) }
        val album = kind == "album"
        // An album's songs share its cover. The songs of other lists each have their own.
        val pictures = if (album) images(e) else null to null
        val name = e.text("title") ?: e.text("name")
        val list = e.optJSONArray("trackList") ?: JSONArray()
        val all = (0 until list.length()).mapNotNull { i ->
            val t = list.optJSONObject(i) ?: return@mapNotNull null
            val track = Regex("spotify:track:([A-Za-z0-9]{22})").matchEntire(t.optString("uri"))?.groupValues?.get(1) ?: return@mapNotNull null
            Song(
                track, t.text("title") ?: return@mapNotNull null, listOfNotNull(t.text("subtitle")), t.optDouble("duration", 0.0) / 1000,
                name.takeIf { album }, null, t.optBoolean("isExplicit"), pictures.first, pictures.second,
            )
        }.distinctBy { it.id }
        if (all.isEmpty()) throw FatalDownloadException("There are no songs in this list that can be saved.")
        return SongList(listOfNotNull(name, e.text("subtitle").takeIf { album }).joinToString(" · "), all, one = false)
    }

    /** The song itself, with the video that has its sound. */
    suspend fun song(url: String, needs: List<String> = emptyList(), onStep: (String) -> Unit = {}): SpotifySong {
        val (kind, id) = whole(url)
        if (kind != "track") throw FatalDownloadException("This link holds several songs. Paste it under Link to choose from them.")
        onStep("Asking Spotify about the song…")
        val song = known(id)
        onStep("Looking for the song on YouTube Music…")
        val match = synchronized(found) { found[id] } ?: YtMusic.find(song).also { synchronized(found) { found[id] = it } }
        return SpotifySong(song, match, YouTube.video(match.id, song = true, onStep, needs))
    }

    /** Asks YouTube for new addresses of the same song the next time. */
    fun forget(url: String, never: Boolean = false) { trackId(url)?.let { id -> synchronized(found) { found[id] }?.let { YouTube.forget(it.id, never) } } }
    internal fun forgetAll() { synchronized(songs) { songs.clear() }; synchronized(found) { found.clear() } }

    /** The cover of a song in a playlist, which doesn't come with one. */
    suspend fun picture(url: String): String? {
        val id = trackId(url) ?: return null
        return runCatching { (synchronized(songs) { songs[id] } ?: song(entity("track", id), id)).picture }.getOrNull()
    }

    /** A song with its album and year, which only its normal page tells. */
    private suspend fun known(id: String): Song {
        val song = synchronized(songs) { songs[id] } ?: song(entity("track", id), id)
        if (song.album != null) return song
        // "Rick Astley · Whenever You Need Somebody · Song · 1987"
        val about = runInterruptible(Dispatchers.IO) {
            runCatching { Regex("<meta property=\"og:description\" content=\"([^\"]*)\"").find(Http.fetchText(RequestSpec("$web/track/$id"), 10_000).first)?.groupValues?.get(1) }.getOrNull()
        }?.let { org.jsoup.parser.Parser.unescapeEntities(it, true) }?.split(" · ").orEmpty()
        if (about.size < 4) return song
        return song.copy(album = about[about.size - 3], year = about.last().takeIf { Regex("\\d{4}").matches(it) } ?: song.year).also { synchronized(songs) { songs[id] = it } }
    }

    /** The page for showing Spotify's player on other websites carries what it shows as data. */
    private suspend fun entity(kind: String, id: String): JSONObject {
        val (html, _) = runInterruptible(Dispatchers.IO) { Http.fetchText(RequestSpec("$web/embed/$kind/$id"), 15_000) }
        val page = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(html)
            ?.let { runCatching { JSONObject(it.groupValues[1]) }.getOrNull() }?.optJSONObject("props")?.optJSONObject("pageProps")
        page?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity")?.let { return it }
        throw FatalDownloadException(when (page?.optInt("status")) {
            404 -> "Spotify doesn't know this link. Private playlists can't be read either."
            403 -> "Spotify doesn't show this in your country."
            else -> "Spotify didn't say what's behind this link. Try again later."
        })
    }

    private fun song(e: JSONObject, id: String): Song {
        val who = e.optJSONArray("artists")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.text("name") } }.orEmpty()
        val (small, big) = images(e)
        val year = e.optJSONObject("releaseDate")?.text("isoString")?.take(4)
        val s = Song(id, e.text("title") ?: e.text("name") ?: throw FatalDownloadException("Spotify didn't say what's behind this link. Try again later."), who, e.optDouble("duration", 0.0) / 1000, null, year, e.optBoolean("isExplicit"), small, big)
        synchronized(songs) { songs[id] = s }
        return s
    }

    private fun images(e: JSONObject): Pair<String?, String?> {
        val a = e.optJSONObject("visualIdentity")?.optJSONArray("image") ?: return null to null
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("url").startsWith("http") }.sortedBy { it.optInt("maxWidth") }
        return (all.firstOrNull { it.optInt("maxWidth") >= 200 } ?: all.lastOrNull())?.optString("url") to all.lastOrNull()?.optString("url")
    }

    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).replace('\u00A0', ' ').trim().ifBlank { null }
}
