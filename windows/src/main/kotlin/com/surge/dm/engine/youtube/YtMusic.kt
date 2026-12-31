package com.surge.dm.engine.youtube

import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.stream.Tags
import com.surge.dm.engine.stream.hostOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** A song as Spotify or YouTube Music describes it. */
internal data class Song(
    val id: String, val title: String,
    /** Everyone who sings on it; in Spotify's lists all of them in one text. */
    val artists: List<String>,
    val seconds: Double = 0.0, val album: String? = null, val year: String? = null, val explicit: Boolean = false,
    /** A small picture for lists, and the biggest one. */
    val picture: String? = null, val cover: String? = null,
) {
    val name: String get() = named(artists.joinToString(", "), title)

    /** What the finished file says about itself. If its cover can't be loaded, the [other] one has to do, or none. */
    suspend fun tags(other: String? = null): Tags = Tags(title, artists, album, year, runInterruptible(Dispatchers.IO) {
        listOfNotNull(cover, other).distinct().firstNotNullOfOrNull { c -> runCatching { Http.fetchBytes(RequestSpec(c), 3 shl 20) }.getOrNull()?.takeIf { it.isNotEmpty() } }
    })

    companion object {
        /** "Rick Astley - Never Gonna Give You Up", unless the title already names the artist. */
        fun named(artist: String, title: String): String {
            val a = artist.removeSuffix(" - Topic").trim()
            return if (a.isEmpty() || " ${YtMusic.plain(a)} " in " ${YtMusic.plain(title)} " && " - " in title) title else "$a - $title"
        }
    }
}

/**
 * YouTube Music's own catalogue. Its songs come from the record companies, so they are the album recordings and not
 * videos of them. yt-dlp can't tell their artist, album and length, so this asks YouTube Music itself.
 */
internal object YtMusic {
    internal var web = "https://www.youtube.com" // another address in tests
    /** The songs only: no videos, albums or playlists. */
    private const val SONGS = "EgWKAQIIAWoKEAoQAxAEEAkQBQ=="

    fun isMusic(url: String) = hostOf(url) == "music.youtube.com"
    fun link(id: String) = "https://music.youtube.com/watch?v=$id"

    private val known = object : LinkedHashMap<String, Song>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Song>) = size > 300
    }
    internal fun forget() = synchronized(known) { known.clear() }

    private suspend fun ask(what: String, vararg question: Pair<String, Any>): JSONObject {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.$day.01.00").put("hl", "en")
        val body = JSONObject().put("context", JSONObject().put("client", client))
        question.forEach { (k, v) -> body.put(k, v) }
        val text = try {
            runInterruptible(Dispatchers.IO) { Http.ask("$web/youtubei/v1/$what?prettyPrint=false&alt=json", body.toString(), mapOf("Origin" to web)) }
        } catch (e: FatalDownloadException) {
            throw IOException("YouTube Music didn't answer (HTTP ${e.code}). Try again later.")
        }
        return runCatching { JSONObject(text) }.getOrElse { throw IOException("YouTube Music didn't answer. Try again later.") }
    }

    /** The first songs YouTube Music shows for some words. */
    suspend fun search(words: String): List<Song> = all(ask("search", "query" to words, "params" to SONGS), "musicResponsiveListItemRenderer").mapNotNull { row ->
        if (row.optString("musicItemRendererDisplayPolicy").endsWith("GREY_OUT")) return@mapNotNull null // not in this country
        val id = row.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf { it.length == 11 } ?: return@mapNotNull null
        val columns = row.optJSONArray("flexColumns") ?: return@mapNotNull null
        fun runs(i: Int) = columns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs")
        val title = runs(0)?.optJSONObject(0)?.optString("text")?.ifBlank { null } ?: return@mapNotNull null
        song(id, title, runs(1), all(row, "musicInlineBadgeRenderer").any { "EXPLICIT" in it.toString() }, all(row, "musicThumbnailRenderer").firstOrNull()?.optJSONObject("thumbnail"))
    }

    /** One song by its video, or null if YouTube Music has nothing to say about it. */
    suspend fun about(id: String): Song? {
        synchronized(known) { known[id] }?.let { return it }
        val row = try {
            all(ask("next", "videoId" to id, "isAudioOnly" to true), "playlistPanelVideoRenderer").firstOrNull { it.optString("videoId") == id }
        } catch (_: IOException) { null } ?: return null
        val title = row.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")?.ifBlank { null } ?: return null
        return song(id, title, row.optJSONObject("longBylineText")?.optJSONArray("runs"), "EXPLICIT" in row.optString("badges"), row.optJSONObject("thumbnail"))
            .also { synchronized(known) { known[id] = it } }
    }

    /**
     * "Queen & David Bowie • Hot Space • 1982", or with the length at the end. Each name is a piece of its own, so
     * "Simon & Garfunkel" stay together. A video has "2M views • 7K likes" where a song has its album.
     */
    private fun song(id: String, title: String, about: JSONArray?, explicit: Boolean, thumbnail: JSONObject?): Song {
        val artists = ArrayList<String>()
        var album: String? = null; var year: String? = null; var seconds = 0.0; var group = 0
        for (i in 0 until (about?.length() ?: 0)) {
            val text = about!!.optJSONObject(i)?.optString("text")?.trim().orEmpty()
            when {
                text == "•" -> group++
                text.isEmpty() || text == "," || text == "&" -> Unit
                group == 0 -> artists += text
                Regex("(\\d+:)?\\d?\\d:\\d\\d").matches(text) -> seconds = text.split(':').fold(0.0) { n, x -> n * 60 + x.toInt() }
                Regex("(19|20)\\d\\d").matches(text) && i == about.length() - 1 -> year = text
                Regex("[\\d.,]+ ?[KMB]? (views?|likes?|plays?)", RegexOption.IGNORE_CASE).matches(text) -> Unit
                album == null -> album = text
            }
        }
        val pictures = thumbnail?.optJSONArray("thumbnails")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty().sortedBy { it.optInt("width") }
        val big = pictures.lastOrNull()?.optString("url")
        // The search only shows tiny covers, but the size is part of the address. (A video's preview isn't square and stays as it is.)
        fun sized(n: Int) = big?.let { sized(it, n) }
        return Song(id, title, artists.distinct(), seconds, album, year, explicit, sized(226), sized(544))
    }

    /** A cover, and not the preview of a video. */
    fun square(picture: String) = SIZE.find(picture)?.let { it.groupValues[1] == it.groupValues[2] } == true
    /** The size of a cover is part of its address. Asked for a bigger one than there is, Google sends the biggest. */
    fun sized(picture: String, n: Int) = picture.replace(SIZE, "=w$n-h$n")
    private val SIZE = Regex("=w(\\d+)-h(\\d+)")

    /** The list behind an album's or an artist's page, as a link yt-dlp can read. Other links stay as they are. */
    suspend fun listOf(url: String): String {
        val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#').trim('/')
        val page = Regex("^(?:browse|channel)/(MPREb_[\\w\\-]+|UC[\\w\\-]+|VL[\\w\\-]+)$").find(path)?.groupValues?.get(1) ?: return url
        val list = if (page.startsWith("VL")) page.drop(2) else {
            val answer = ask("browse", "browseId" to page)
            if (page.startsWith("MPREb")) {
                // The album's own list comes first; the others belong to albums shown below it.
                Regex("list=(OLAK5uy_[\\w\\-]+)").find(answer.optJSONObject("microformat")?.toString().orEmpty())?.groupValues?.get(1)
                    ?: Regex("\"playlistId\":\"(OLAK5uy_[\\w\\-]+)").find(answer.toString())?.groupValues?.get(1)
            } else all(answer, "musicShelfRenderer").firstNotNullOfOrNull { Regex("\"browseId\":\"VL([\\w\\-]+)").find(it.toString())?.groupValues?.get(1) }
        } ?: throw FatalDownloadException("YouTube Music shows no songs on this page. Open a song, an album or a playlist and copy its link.")
        return "https://www.youtube.com/playlist?list=$list"
    }

    /** Everything with this name, wherever it is in the answer. */
    private fun all(o: Any?, name: String, into: ArrayList<JSONObject> = ArrayList()): List<JSONObject> {
        when (o) {
            is JSONObject -> for (k in o.keys()) { val v = o.opt(k); if (k == name && v is JSONObject) into += v else all(v, name, into) }
            is JSONArray -> for (i in 0 until o.length()) all(o.opt(i), name, into)
        }
        return into
    }

    // ── The same song? ──

    /** Finds the recording of a song that is described elsewhere. */
    suspend fun find(song: Song): Song {
        val first = search(listOf(song.artists.joinToString(" "), song.title).joinToString(" "))
        best(song, first)?.let { return it }
        val more = search("${main(song.title)} ${song.artists.firstOrNull()?.substringBefore(", ").orEmpty()}")
        return best(song, (first + more).distinctBy { it.id })
            ?: throw FatalDownloadException("YouTube Music doesn't have “${song.title}”${song.artists.firstOrNull()?.let { " by $it" }.orEmpty()} in this version, so it can't be saved.")
    }

    /** Words that make it another recording. */
    private val OTHER = listOf(
        "live", "acoustic", "remix", "instrumental", "karaoke", "cover", "sped up", "speed up", "slowed", "nightcore", "reverb", "8d", "demo", "unplugged", "orchestral", "lofi", "lo fi", "mashup", "parody",
        "bass boosted", "music box", "a cappella", "acapella", "tribute", "commentary",
    )
    /** Words that can make it another recording. If the length is the same, it's the same one under another name. */
    private val MAYBE = listOf("mix", "extended", "piano", "session", "sessions", "edit", "medley", "stripped", "intro", "outro", "interlude", "reprise")

    /** "Heroes - 2017 Remaster" → "Heroes"; "Umbrella (feat. JAY-Z)" → "Umbrella" */
    private fun main(title: String) = title.replace(Regex("(?i)\\s*[(\\[](?:feat|ft|featuring|with)\\b.*?[)\\]]"), "").substringBefore(" - ").replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]\\s*$"), "").ifBlank { title }

    /** The hit that is the same recording, or null rather than a wrong one. */
    internal fun best(song: Song, hits: List<Song>): Song? {
        val names = { s: Song -> s.artists.flatMap { it.split(Regex(",\\s*|\\s+&\\s+")) + it }.map(::plain).filter { it.isNotBlank() }.toSet() }
        val wanted = names(song); val title = plain(song.title); val main = plain(main(song.title))
        fun has(text: String, words: String) = " $words " in " $text "
        /** Written in other letters: "残酷な天使のテーゼ" and "A Cruel Angel's Thesis". */
        fun foreign(a: String, b: String) = a.any { it.code > 0x24F } != b.any { it.code > 0x24F }
        fun score(i: Int, h: Song): Double {
            val t = plain(h.title); val m = plain(main(h.title))
            val away = if (song.seconds > 0 && h.seconds > 0) abs(h.seconds - song.seconds) else 5.0
            val exact = away <= 1.5 && i < 3
            val words = main.split(' ')
            val same = when {
                m == main || m.replace(" ", "") == main.replace(" ", "") -> 1.0
                else -> words.count { has(m, it) }.toDouble() / maxOf(words.size, m.split(' ').size)
            }
            val artist = names(h).let { n -> n.any { it in wanted } || wanted.any { w -> n.any { has(it, w) || has(w, it) } } }
            if (!artist && !(exact && same == 1.0 && foreign(wanted.joinToString(), names(h).joinToString()))) return 0.0
            val translated = same < 0.6 && exact && artist && foreign(main, m)
            if (same < 0.6 && !translated) return 0.0
            if (OTHER.any { has(t, it) != has(title, it) }) return 0.0
            var s = 40 * (if (translated) 0.6 else same) - i * 0.5 + (if (t == title) 6 else 0) - (if (MAYBE.any { has(t, it) != has(title, it) }) 15 else 0)
            s += when { away <= 2 -> 30.0; away <= 4 -> 24.0; away <= 8 -> 12.0; away <= 12 -> 2.0; else -> return 0.0 }
            if (song.album != null && h.album != null) s += if (plain(main(song.album)) == plain(main(h.album))) 12 else 0
            if (has(t, "remaster") || has(t, "remastered")) s += if ("remaster" in title) 4 else -4
            // A song often exists twice, once without its swear words.
            s += if (h.explicit == song.explicit) 6 else -6
            return s
        }
        return hits.mapIndexed { i, h -> h to score(i, h) }.filter { it.second >= 40 }.maxByOrNull { it.second }?.first
    }

    /** "Beyoncé – Déjà Vu!" → "beyonce deja vu" */
    internal fun plain(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD).replace(Regex("\\p{Mn}+"), "").replace(Regex("['’`]"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
