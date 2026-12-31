package com.surge.dm.engine

import com.surge.dm.App
import com.surge.dm.data.Category
import com.surge.dm.data.Prefs
import com.surge.dm.data.categoryOf
import com.surge.dm.engine.grab.Ext
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.stream.urlExtension
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.util.isMagnet
import com.surge.dm.util.normalizeMagnet
import com.surge.dm.util.parseMagnet
import java.net.URLDecoder

/**
 * Offers to download a link that was copied in any program. It only looks at the words of the link, on this
 * computer: nothing is asked from the internet, kept or started before somebody says "Download".
 */
object CopiedLinks {
    private var last: Pair<String, Long>? = null

    /** Something was copied. [own]: what Surge copied itself. */
    fun look(text: String?, own: String?, now: Long = System.currentTimeMillis()) {
        if (!Prefs.watchCopied.value || text == null || text == own) return
        val link = read(text) ?: return
        // Some programs put the same thing on the clipboard several times in a row.
        synchronized(this) { if (last?.first == link.url && now - last!!.second < 2_000) return; last = link.url to now }
        val where = if (isMagnet(link.url)) "Magnet link" else hostOf(link.url)
        // Finding out what's behind it goes faster with yt-dlp loaded. Nobody is asked anything yet.
        if (link.kind != Category.TORRENT && !Ext.known(urlExtension(link.url))) YtDlp.warm(App.ctx)
        Notifier.show(Notice(
            "Copied link", link.name, if (link.name == where) if (link.many) "Playlist or album" else "" else where, link = link,
            actions = if (link.many) listOf("See what's in it" to NoticeAction.COPIED_OPTIONS) else listOf("Download" to NoticeAction.DOWNLOAD_COPIED, "Options" to NoticeAction.COPIED_OPTIONS),
            click = NoticeAction.COPIED_OPTIONS, ms = 30_000,
        ))
    }

    /** What the copied text links to, if it's just one link, and to something that can be downloaded. */
    internal fun read(text: String): CopiedLink? {
        val t = text.trim()
        if (t.length > 8_000) return null
        if (isMagnet(t)) return normalizeMagnet(t).let { m -> parseMagnet(m)?.takeIf { !it.hash.isNullOrBlank() }?.let { CopiedLink(m, it.name ?: "Magnet link", Category.TORRENT) } }
        if (!Regex("(?i)https?://[^\\s/?#]+\\S*").matches(t)) return null
        val host = hostOf(t)
        if (host.isEmpty() || host == "localhost" || host.startsWith("127.")) return null
        YouTube.videoId(t)?.let { return if (YtMusic.isMusic(t)) CopiedLink(t, "Song on YouTube Music", Category.MUSIC) else CopiedLink(t, "Video on YouTube", Category.VIDEO) }
        if (Spotify.isSpotify(t)) return Regex("/(track|album|playlist|episode)[/:]").find("$t/")?.groupValues?.get(1)?.let {
            CopiedLink(t, when (it) { "track" -> "Song on Spotify"; "episode" -> "Episode on Spotify"; "album" -> "Album on Spotify"; else -> "Playlist on Spotify" }, Category.MUSIC, many = it == "album" || it == "playlist")
        }
        if (YouTube.isYouTube(t)) return if ("list=" in t) CopiedLink(t, "Playlist on YouTube", Category.VIDEO, many = true) else null
        val ext = urlExtension(t)
        if (Ext.known(ext) && ext !in Ext.IMAGE && ext !in Ext.QUIET) {
            val name = runCatching { URLDecoder.decode(t.substringBefore('#').substringBefore('?').substringAfterLast('/').replace("+", "%2B"), Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
            return CopiedLink(t, name.take(200), if (ext == "torrent") Category.TORRENT else categoryOf(name, null))
        }
        // Known sites have articles, profiles and posts without videos too, and nobody wants to be asked about those.
        val path = "/" + t.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        val music = Sites.isMusic(t)
        if (Sites.isPlayer(t) || Sites.knows(t) && (if (music) path.trim('/').count { it == '/' } >= 1 else VIDEO.containsMatchIn(path)))
            return CopiedLink(t, (if (music) "Music on " else "Video on ") + Sites.name(t), if (music) Category.MUSIC else Category.VIDEO)
        return null
    }
    private val VIDEO = Regex("(?i)/(videos?|watch|reels?|clips?|shorts?|episodes?|films?|movies?|v|tv|embed)([/.\\-]|$)|^/share/r/|^/\\d{6,}/?$")
}
