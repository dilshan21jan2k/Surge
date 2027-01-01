package com.surge.dm.engine.grab

import com.surge.dm.data.Category
import com.surge.dm.data.StreamPick
import com.surge.dm.data.categoryOf
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.Http
import com.surge.dm.engine.ProbeResult
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.RetryLaterException
import com.surge.dm.engine.grab.HiddenBrowser.Companion.STREAM_TYPE
import com.surge.dm.engine.grab.HiddenBrowser.Companion.site
import com.surge.dm.engine.stream.Dash
import com.surge.dm.engine.stream.Hls
import com.surge.dm.engine.stream.Quality
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.stream.urlExtension
import com.surge.dm.engine.youtube.PageVideo
import com.surge.dm.engine.youtube.Posts
import com.surge.dm.engine.youtube.SiteFound
import com.surge.dm.engine.youtube.SiteVideo
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.Song
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtFound
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.util.FileNames
import com.surge.dm.util.parseMagnet
import com.surge.dm.util.sanitizeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** One file found behind a link, with everything needed to download it. */
data class GrabFile(
    val url: String,
    val name: String,
    val category: Category,
    /** Bytes, or -1 if the server doesn't say. For streams see [StreamPick.bandwidth]. */
    val size: Long = -1,
    val mime: String? = null,
    val referer: String? = null,
    val cookies: String? = null,
    val agent: String? = null,
    /** Streamed videos: the qualities to choose from, best first. */
    val qualities: List<StreamPick> = emptyList(),
    /** The web page itself, offered last. */
    val page: Boolean = false,
    /** On the site the link belongs to, so the login typed in for it counts here too. */
    val ownSite: Boolean = false,
    /** The sound of a video that is in the list itself. */
    val soundOnly: Boolean = false,
    /** One of many videos of a list. They share one choice of quality. */
    val ofList: Boolean = false,
    /** The picture of a song that is in the list itself. */
    val videoToo: Boolean = false,
    /** The list doesn't say what it's called. It gets its real name when the download starts. */
    val guessed: Boolean = false,
    /** Address of a picture that shows what it is, and of one that shows the page it's on. */
    val picture: String? = null,
    val cover: String? = null,
    /** One of the photos of a post, and how big it is if the site says so. */
    val photo: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    internal val order: Long = 0,
) {
    /** A video and its sound have the same link, and so have several videos of one post. */
    val key: String get() = url + (qualities.firstOrNull()?.part?.takeIf { it > 0 }?.let { "#$it" } ?: "") + if (soundOnly) "#sound" else if (videoToo) "#video" else ""

    /** A song that can be saved as several kinds of files. */
    val song: Boolean get() = qualities.any { it.format != null }
    /** What it's called once [pick] is chosen: the ending goes with the kind of file. */
    fun nameFor(pick: StreamPick?): String = when {
        pick?.format != null -> name.substringBeforeLast('.') + "." + pick.format.ext
        pick != null && pick.video == null && name.endsWith(".mp4") -> name.removeSuffix(".mp4") + ".m4a"
        else -> name
    }

    val torrent: Boolean get() = category == Category.TORRENT
    val magnet: Boolean get() = url.startsWith("magnet:", ignoreCase = true)
    val host: String get() = if (magnet) "Magnet link" else hostOf(url)
}

fun StreamPick.guessedSize(): Long = if (bandwidth > 0 && seconds > 0) (bandwidth / 8.0 * seconds).toLong() else -1

/** What a scan knows so far. */
data class Grab(
    val url: String,
    val title: String = "",
    val files: List<GrabFile> = emptyList(),
    val busy: Boolean = true,
    /** Things the user should know, like a video that can't be saved. */
    val notes: List<String> = emptyList(),
    /** What is being done right now, if it takes longer than usual. */
    val step: String = "",
)

sealed interface GrabResult {
    /** The link is one file. */
    data class Single(val probe: ProbeResult, val url: String) : GrabResult
    /** The link is a web page (or a playlist): here is what's on it. */
    data class Page(val grab: Grab) : GrabResult
}

/**
 * Finds out what is behind a link. A file is just that. A web page is read in three ways at the same time: its
 * source is searched, a hidden browser runs it and watches what its players load, and the server is asked about
 * every link found, so that only real files (with their size) end up in the list.
 */
class Grabber(private val spec: RequestSpec, private val browser: PageBrowser?) {
    private val link = Direct.rewrite(spec.url.trim())
    private val home = site(hostOf(link))
    private val insideNetwork = Direct.isPrivate(hostOf(link))

    private val files = ArrayList<GrabFile>()
    private val notes = LinkedHashSet<String>()
    private val seen: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The parts of streams that are already in the list. */
    private val inner: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pages: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val busyHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val asked = AtomicInteger()
    private val pictures = AtomicInteger()
    private val followed = AtomicInteger()
    private val order = AtomicInteger()
    private val clips = AtomicInteger()
    /** Sites whose players inside this page were read by yt-dlp. */
    private val players: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Pictures the page shows for its files, by the file's address. */
    private val shown = ConcurrentHashMap<String, String>()
    @Volatile private var cover: String? = null
    private val gate = Semaphore(6)
    @Volatile private var title = ""
    /** While the page itself is being read: done as soon as its title is known. */
    @Volatile private var reading: CompletableDeferred<Unit>? = null
    @Volatile private var pageCookies: String? = null
    @Volatile private var busy = true
    @Volatile private var step = ""
    private lateinit var push: (Grab) -> Unit

    /** Throws like [Http.probe] if the link can't be opened at all. */
    fun run(): Flow<GrabResult> = channelFlow {
        push = { trySend(GrabResult.Page(it)) }
        if (Spotify.isSpotify(link)) {
            step = "Asking Spotify about this link…"
            show()
            val found = Spotify.look(link)
            title = found.title
            if (found.one) {
                val s = Spotify.song(Spotify.link(found.songs[0].id)) { step = it; show() }
                put(GrabFile(s.link, sanitizeFileName(s.title) + ".m4a", Category.MUSIC, mime = "audio/mp4", qualities = s.soundPicks(), picture = s.picture))
                note("Found on YouTube Music: “${s.match.title}” by ${s.match.artists.joinToString(", ")}" + s.match.album?.let { ", from “$it”" }.orEmpty() + ".")
            } else {
                songs(found.songs, Spotify::link)
                note("The sound comes from YouTube Music.")
                if (found.songs.size >= Spotify.MAX_LIST) note("Spotify only shows the first ${Spotify.MAX_LIST} songs of a list.")
            }
            finish()
            return@channelFlow
        }
        Direct.refusal(link)?.let { throw FatalDownloadException(it) }
        val music = YtMusic.isMusic(link)
        if (YouTube.isYouTube(link)) {
            if (music) step = "Asking YouTube Music about this link…"
            show()
            // What the song is called and the files it has come from two different places. Ask both at once.
            val about = if (music) YouTube.videoId(link)?.let { async { YtMusic.about(it) } } else null
            when (val found = YouTube.look(if (music) YtMusic.listOf(link) else link, song = music) { step = it; show() }) {
                is YtFound.One -> if (music) {
                    val v = found.video
                    val s = (about?.await() ?: YtMusic.about(v.id)) ?: Song(v.id, v.title, listOf(v.channel.removeSuffix(" - Topic")), picture = v.picture)
                    title = listOfNotNull(s.title, s.artists.joinToString(", ").ifBlank { null }, s.album).joinToString(" · ")
                    val name = sanitizeFileName(s.name)
                    val sounds = v.soundPicks()
                    if (sounds.isNotEmpty()) put(GrabFile(YtMusic.link(v.id), "$name.m4a", Category.MUSIC, mime = "audio/mp4", qualities = sounds, picture = s.picture ?: v.picture, order = 0))
                    // An album's songs only have their cover for a picture.
                    if (s.album == null || sounds.isEmpty()) put(GrabFile(YtMusic.link(v.id), "$name.mp4", Category.VIDEO, mime = "video/mp4", qualities = v.picks(), videoToo = sounds.isNotEmpty(), picture = v.picture, order = 1))
                } else { title = listOf(found.video.title, found.video.channel).filter { it.isNotBlank() }.joinToString(" · "); add(found.video) }
                is YtFound.Many -> if (music) {
                    title = found.title.removePrefix("Album - ").ifBlank { "YouTube Music" }
                    songs(found.entries.map { Song(it.id, it.title, listOf(it.channel.removeSuffix(" - Topic")), it.seconds, picture = YouTube.preview(it.id)) }, YtMusic::link)
                    if (found.entries.size >= YouTube.MAX_LIST) note("Only the first ${YouTube.MAX_LIST} songs are shown.")
                } else {
                    title = found.title.ifBlank { "YouTube" }
                    found.entries.forEachIndexed { i, e ->
                        put(GrabFile(YouTube.watch(e.id), sanitizeFileName(e.title) + ".mp4", Category.VIDEO, mime = "video/mp4", qualities = YouTube.wishes(e.seconds), ofList = true, picture = YouTube.preview(e.id), order = i.toLong()), quiet = true)
                    }
                    if (found.entries.size >= YouTube.MAX_LIST) note("Only the first ${YouTube.MAX_LIST} videos are shown.")
                }
            }
            finish()
            return@channelFlow
        }
        var first = spec.copy(url = link)
        // A site yt-dlp can read: that finds the video itself, in every size. If it has nothing to say about this
        // page, or the site turns it away, the page is searched like any other.
        val known = Sites.knows(link) && !Ext.known(urlExtension(link))
        var refusal: FatalDownloadException? = null
        if (known) {
            show()
            val whole = Sites.unshorten(link)
            if (YouTube.isYouTube(whole)) { step = ""; Grabber(spec.copy(url = whole), browser).run().collect { send(it) }; return@channelFlow }
            // Of a post, only what was posted. Searching its page would bring up every piece its player loads.
            if (Posts.place(whole) != null) {
                val found = Posts.look(first.copy(url = whole), browser) { step = it; show() }
                add(found)
                finish()
                measure()
                return@channelFlow
            }
            try {
                val found = Sites.look(first.copy(url = whole)) { step = it; show() }
                if (found != null) {
                    add(found)
                    finish()
                    return@channelFlow
                }
            } catch (e: FatalDownloadException) {
                if (e.code != Sites.TRY_PAGE) throw e
                refusal = e
            } catch (e: IOException) {
                refusal = FatalDownloadException(e.message ?: Sites.NOTHING)
            }
            step = ""
            show()
            Sites.player(whole).let { if (it != whole) first = spec.copy(url = it, referer = spec.referer ?: whole) }
        }
        fun code(e: Throwable) = (e as? FatalDownloadException)?.code ?: (e as? RetryLaterException)?.code ?: 0
        val probe = try {
            try { Http.probe(first) } catch (e: FatalDownloadException) {
                // Turned away, but maybe not if it's asked for like a page. (Files keep to what their download will say, too.)
                if (code(e) !in setOf(400, 403, 406)) throw e
                runCatching { Http.probe(first.copy(headers = Http.LIKE_A_BROWSER + first.headers)) }.getOrNull()?.takeIf { isPage(it.mime.orEmpty(), it.url.ifBlank { link }) && !it.named } ?: throw e
            }
        } catch (e: Exception) {
            val code = code(e)
            // Some sites turn away everything that isn't a browser. So ask with one.
            if (browser == null || code !in setOf(400, 403, 405, 406, 416, 429, 503) && !(code == 401 && known) || Ext.known(urlExtension(link))) throw refusal ?: e
            show()
            watch(browser, first)
            finish(refusal)
            if (files.isEmpty()) throw refusal ?: e
            return@channelFlow
        }
        val mime = probe.mime.orEmpty()
        val at = probe.url.ifBlank { link }
        when {
            isPlaylist(mime, at) || isPlaylist("", link) -> {
                show()
                stream(Candidate(link, Why.MEDIA, null, null, spec.referer), 0)
                finish()
                if (files.isEmpty()) {
                    if (notes.isNotEmpty()) throw FatalDownloadException(notes.first())
                    send(GrabResult.Single(probe, link))
                }
            }
            isPage(mime, at) && !probe.named -> {
                show()
                page(first)
                // Nothing here but pictures: yt-dlp also knows players that stand on pages of their own.
                if (!known && !insideNetwork && synchronized(files) { files.none { !it.page && it.category != Category.IMAGE } } && notes.isEmpty()) {
                    try {
                        Sites.look(first, anyPage = true) { step = "Looking closer…"; show() }?.let { add(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
                finish(refusal)
            }
            else -> send(GrabResult.Single(probe, link))
        }
    }.conflate().flowOn(Dispatchers.IO)

    private suspend fun page(first: RequestSpec) = coroutineScope {
        val titled = CompletableDeferred<Unit>().also { reading = it }
        val watching = browser?.let { launch { watch(it, first) } }
        val source = runCatching { Http.fetchPage(first) }
        source.onFailure { titled.complete(Unit); if (it is CancellationException) throw it; if (watching == null) throw it }
        source.getOrNull()?.let { p ->
            pageCookies = p.cookies
            var scan = PageScanner.scan(p)
            // The browser may already know the title the page gives itself while running.
            if (title.isBlank() || !WAITING.containsMatchIn(scan.title) && !WAITING.containsMatchIn(title)) title = scan.title
            titled.complete(Unit)
            pages += p.url
            val go = scan.redirect
            if (go != null && pages.add(go)) {
                // "Your download starts in a moment…", or the page has moved.
                if (Ext.known(urlExtension(go)) || Regex("(?i)download").containsMatchIn(go)) check(Candidate(go, Why.BUTTON, null, null, p.url), 0, 0)
                else runCatching { PageScanner.scan(Http.fetchPage(first.copy(url = go, referer = p.url))) }.getOrNull()?.let { next ->
                    scan = next
                    if (next.title.isNotBlank()) title = next.title
                }
            }
            show()
            take(scan, 0)
        }
        watching?.join()
        source.getOrNull()?.let { p ->
            val name = sanitizeFileName(title.ifBlank { hostOf(link) }) + ".html"
            put(GrabFile(p.url, name, Category.DOCUMENT, p.bytes.size.toLong(), "text/html", spec.referer, page = true, order = Long.MAX_VALUE))
        }
        Unit
    }

    /** Checks everything a page scan found, and the pages shown inside that page. */
    private suspend fun take(scan: PageScan, depth: Int): Unit = coroutineScope {
        if (depth == 0) remember(scan)
        for (id in scan.videos) launch { youTube(id) }
        for (c in scan.candidates) {
            val n = order.incrementAndGet()
            launch { check(c, n, depth) }
        }
        if (depth < 2) for (f in scan.frames.take(8)) if (pages.add(f)) launch {
            if (!allowed(f)) return@launch
            if (Sites.isPlayer(f) && player(f)) return@launch
            val inside = gate.withPermit {
                runCatching { Http.fetchPage(specFor(Candidate(f, Why.LINK, referer = scan.candidates.firstOrNull()?.referer ?: link)), timeoutMs = 10_000) }.getOrNull()
            } ?: return@launch
            if (isPlaylist(inside.type, inside.url)) { check(Candidate(f, Why.MEDIA, referer = link), order.incrementAndGet(), depth); return@launch }
            if (inside.type.contains("html")) take(PageScanner.scan(inside).let { s ->
                // The frame's own pictures are its buttons and previews.
                PageScan("", s.candidates.filter { it.why != Why.IMAGE }, s.frames, null, s.videos)
            }, depth + 1)
        }
    }

    /** Runs the page in the hidden browser and checks what its scripts and players load. */
    private suspend fun watch(browser: PageBrowser, page: RequestSpec) = coroutineScope {
        browser.visit(page).collect { s ->
            val found = when (s) {
                is Seen.Link -> listOf(Candidate(s.url, s.why, s.name, s.type, s.page ?: page.url))
                is Seen.Code -> PageScanner.links(s.text, s.url)
                is Seen.Html -> PageScanner.scan(s.html, s.url).let { scan ->
                    if (s.main && scan.title.isNotBlank() && (title.isBlank() || WAITING.containsMatchIn(title)) && !WAITING.containsMatchIn(scan.title)) { title = scan.title; show() }
                    if (s.main) remember(scan)
                    for (id in scan.videos) launch { youTube(id) }
                    for (f in scan.frames) if (Sites.isPlayer(f) && pages.add(f)) launch { player(f) }
                    if (s.main) scan.candidates else scan.candidates.filter { it.why != Why.IMAGE }
                }
            }
            for (c in found) {
                val n = order.incrementAndGet()
                launch { check(c.copy(cookies = browser.cookies(c.url), agent = browser.userAgent), n, 0) }
            }
        }
    }

    /** A YouTube video shown inside another page. */
    private suspend fun youTube(id: String) {
        if (!seen.add("youtube $id") || clips.incrementAndGet() > MAX_CLIPS) return
        try {
            add(YouTube.video(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note("A YouTube video on this page can't be saved: ${e.message}")
        }
    }

    /** The player of another site shown inside this page. False if it has to be looked at some other way. */
    private suspend fun player(link: String): Boolean {
        if (clips.incrementAndGet() > MAX_CLIPS) return false
        val found = try {
            Sites.look(RequestSpec(link, referer = this.link)) ?: return false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        // The hidden browser may have seen the same player load its video.
        val host = site(hostOf(link))
        players += host
        synchronized(files) { files.removeAll { f -> f.qualities.none { it.page } && f.referer?.let { site(hostOf(it)) } == host && (f.category == Category.VIDEO || f.category == Category.MUSIC) } }
        add(found, alone = false)
        return true
    }

    private suspend fun add(found: SiteFound, alone: Boolean = true) {
        for (v in found.videos) {
            val own = YouTube.videoId(v.link)
            if (own != null) youTube(own) else add(v, beside = found.photos.isNotEmpty())
        }
        val music = Sites.isMusic(link)
        val cookies = spec.cookies
        found.entries.forEachIndexed { i, e ->
            put(GrabFile(
                e.url, sanitizeFileName(e.title) + if (music) ".m4a" else ".mp4", if (music) Category.MUSIC else Category.VIDEO, mime = if (music) "audio/mp4" else "video/mp4",
                qualities = if (music) YouTube.wishes(e.seconds).takeLast(1) else YouTube.wishes(e.seconds), ofList = true, guessed = e.guessed, picture = e.picture, order = i.toLong(),
                cookies = cookies.takeIf { site(hostOf(e.url)) == home },
            ), quiet = true)
        }
        if (found.entries.size >= YouTube.MAX_LIST) note("Only the first ${YouTube.MAX_LIST} are shown.")
        if (found.photos.isNotEmpty()) {
            val base = Posts.title(found.title, found.by)
            val name = if (base.startsWith("Post by ")) "Photo" + base.removePrefix("Post") else base
            found.photos.forEachIndexed { i, p ->
                // Facebook's addresses end in what the photo was; "dst-jpg" says what it is sent as.
                val ext = Regex("[=_]dst-(jpg|png|webp)").find(p.url)?.groupValues?.get(1) ?: urlExtension(p.url).takeIf { it in Ext.IMAGE }?.replace("jpeg", "jpg") ?: "jpg"
                put(GrabFile(
                    p.url, sanitizeFileName(name) + (if (found.photos.size > 1) " (${i + 1})" else "") + ".$ext", Category.IMAGE, mime = if (ext == "jpg") "image/jpeg" else "image/$ext", referer = "https://${hostOf(link)}/",
                    picture = p.small ?: p.url, photo = true, width = p.width, height = p.height, order = i.toLong(),
                ), quiet = true)
            }
        }
        found.note?.let(::note)
        if (alone) {
            val v = found.videos.singleOrNull()?.takeIf { found.entries.isEmpty() && found.photos.isEmpty() }
            title = if (v != null) listOf(v.title, v.by.takeIf { !v.title.endsWith(it) }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ") else if (found.photos.isNotEmpty()) listOf(found.title, found.by.takeIf { !found.title.endsWith(it) }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ") else found.title.ifBlank { found.videos.firstOrNull()?.by.orEmpty() }.ifBlank { Sites.name(link) }
        }
        show()
    }

    /** Asks how big the photos of a post are, and what kind of files. They can be chosen meanwhile. */
    private suspend fun measure() = coroutineScope {
        for (f in synchronized(files) { files.filter { it.photo } }) launch {
            val p = gate.withPermit { try { Http.probe(RequestSpec(f.url, f.referer), 12_000) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } } ?: return@launch
            val mime = p.mime?.takeIf { it.startsWith("image/") } ?: return@launch
            val ext = when (mime) { "image/jpeg", "image/jpg" -> "jpg"; "image/heif" -> "heic"; else -> mime.removePrefix("image/").takeIf { it in Ext.IMAGE } } ?: return@launch
            synchronized(files) { val i = files.indexOfFirst { it.key == f.key }; if (i >= 0) files[i] = files[i].copy(size = p.size, mime = mime, name = f.name.substringBeforeLast('.') + ".$ext") }
            show()
        }
    }

    /** A video known by its page, and its sound. [beside]: there are photos, and the sound alone is only what they're shown with. */
    private fun add(v: PageVideo, beside: Boolean = false) {
        val n = order.incrementAndGet()
        var name = sanitizeFileName(v.title)
        if (v.part > 0 && synchronized(files) { files.any { it.name.substringBeforeLast('.') == name } }) name += " (${v.part})"
        val picks = v.picks()
        // Cookies typed in under Advanced come along: the site is asked again when the download starts.
        val cookies = spec.cookies.takeIf { v is SiteVideo && site(hostOf(v.link)) == home }
        if (picks.isNotEmpty()) put(GrabFile(v.link, "$name.mp4", Category.VIDEO, mime = "video/mp4", cookies = cookies, referer = spec.referer.takeIf { cookies != null }, qualities = picks, picture = v.picture, order = n * 2L))
        v.soundPicks().takeIf { it.isNotEmpty() }?.let {
            val ext = (v as? SiteVideo)?.soundExt ?: "m4a"
            put(GrabFile(v.link, "$name.$ext", Category.MUSIC, mime = if (ext == "m4a") "audio/mp4" else null, cookies = cookies, qualities = it, soundOnly = picks.isNotEmpty() || beside, picture = v.picture, order = n * 2L + 1))
        }
    }

    /** The songs of an album or a playlist. */
    private fun songs(all: List<Song>, link: (String) -> String) = all.forEachIndexed { i, s ->
        put(GrabFile(link(s.id), sanitizeFileName(s.name) + ".m4a", Category.MUSIC, mime = "audio/mp4", qualities = YouTube.songs(s.seconds), ofList = true, picture = s.picture, order = i.toLong()), quiet = true)
    }

    /** Which picture belongs to which file. A script often names a video before the page itself is read. */
    private fun remember(scan: PageScan) {
        if (cover == null) cover = scan.cover
        for (c in scan.candidates) c.picture?.let { shown.putIfAbsent(Direct.rewrite(c.url).substringBefore('#'), it) }
        synchronized(files) { for (i in files.indices) files[i] = dressed(files[i]) }
    }

    private fun dressed(f: GrabFile) =
        if (f.picture != null || f.page) f else f.copy(picture = shown[f.url], cover = cover.takeIf { f.category == Category.VIDEO || f.category == Category.MUSIC })

    /** Asks the server what a link really is, and lists it if it's a file. */
    private suspend fun check(c: Candidate, n: Int, depth: Int) {
        val url = Direct.rewrite(c.url).substringBefore('#')
        c.picture?.let { shown.putIfAbsent(url, it) }
        if (url in inner || !seen.add(url)) return
        if (url.startsWith("magnet:", true)) {
            val info = parseMagnet(url) ?: return
            if (synchronized(files) { files.any { it.magnet && parseMagnet(it.url)?.hash.equals(info.hash, true) } }) return
            put(GrabFile(url, sanitizeFileName(info.name ?: c.name ?: title.ifBlank { "Magnet link" }), Category.TORRENT, order = n.toLong()))
            return
        }
        if (!allowed(url) || synchronized(files) { files.size >= MAX_FILES }) return
        // What YouTube's own player loads, piece by piece; the video itself is found by its page.
        if (hostOf(url).endsWith("googlevideo.com") || YouTube.isYouTube(url)) return
        if (c.referer != null && c.referer != link && site(hostOf(c.referer)) in players) return
        val ext = urlExtension(url)
        if (c.type == STREAM_TYPE || isPlaylist(c.type.orEmpty(), url)) { gate.withPermit { stream(c.copy(url = url), n) }; return }
        if (ext == "ts" && c.why != Why.LINK) return // a piece of a stream, whatever its name
        val picture = c.why == Why.IMAGE || ext in Ext.IMAGE
        // A page with a thousand files: ask about the first ones, list the rest by name alone. Asking for
        // everything would take ages, and many servers would answer "too many requests".
        val many = if (picture) pictures.incrementAndGet() > MAX_PICTURES else asked.incrementAndGet() > MAX_ASKED
        val host = hostOf(url)
        if (many || host in busyHosts) { if (Ext.known(ext) && c.why != Why.SCRIPT) list(c, url, null, n); return }
        val probe = gate.withPermit {
            if (host in busyHosts) null
            else try {
                Http.probe(specFor(c.copy(url = url)), 12_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when ((e as? FatalDownloadException)?.code ?: (e as? RetryLaterException)?.code ?: 0) {
                    429 -> { busyHosts += host; null }
                    404, 410 -> return
                    else -> if (e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.MalformedURLException) return else null
                }
            }
        }
        kotlin.coroutines.coroutineContext.ensureActive()
        if (probe == null) {
            // No useful answer. Links the page offers on purpose are still shown; the download may work.
            if (Ext.known(ext) && (c.why == Why.LINK || c.why == Why.MEDIA)) list(c, url, null, n)
            return
        }
        val mime = probe.mime.orEmpty()
        when {
            isPlaylist(mime, probe.url) -> gate.withPermit { stream(c.copy(url = url), n) }
            isPage(mime, probe.url) && !probe.named -> if (depth == 0 && (c.why == Why.BUTTON || (Ext.known(ext) && c.why == Why.LINK))) follow(c.copy(url = url), n)
            !probe.named && (mime in CODE_TYPES || (mime == "image/svg+xml")) -> Unit
            probe.size == 0L -> Unit
            probe.size in 1 until (if (mime.startsWith("image/")) 6_000 else if (c.why == Why.MEDIA || c.why == Why.SCRIPT) 3_000 else 1) -> Unit
            c.why == Why.IMAGE && mime.isNotEmpty() && !mime.startsWith("image/") -> Unit
            else -> list(c, url, probe, n)
        }
    }

    /** A "Download" link that leads to another page: the file is usually one step further. */
    private suspend fun follow(c: Candidate, n: Int) {
        if (followed.incrementAndGet() > MAX_FOLLOWED || !pages.add(c.url)) return
        val next = gate.withPermit { runCatching { Http.fetchPage(specFor(c), timeoutMs = 10_000) }.getOrNull() } ?: return
        if (!pages.add(next.url) && next.url != c.url) return
        val scan = PageScanner.scan(next)
        val go = scan.redirect
        if (go != null) check(Candidate(go, Why.BUTTON, c.name, null, next.url), n, 1)
        // Links that stand on every page of the site are in the list already; new ones are what the button was for.
        val fresh = scan.candidates.filter { (it.why == Why.LINK || it.why == Why.MEDIA || it.why == Why.BUTTON) && urlExtension(it.url) !in Ext.IMAGE }
        take(PageScan("", fresh.take(30).map { it.copy(name = it.name ?: c.name) }, emptyList(), null), 1)
    }

    /** The hidden browser can be quicker than the page's own source. Files are named after the page, so they wait for its title. */
    private suspend fun awaitTitle() { if (title.isBlank()) withTimeoutOrNull(3_000) { reading?.await() } }

    /** Reads a playlist and lists the video behind it, with the qualities to choose from. */
    private suspend fun stream(c: Candidate, n: Int) {
        val spec = specFor(c)
        val (text, at) = runCatching { Http.fetchText(spec, 12_000) }.getOrElse { return }
        val picks: List<StreamPick>
        val dash = !Hls.isPlaylist(text)
        if (!dash) {
            var qualities = listOf(Quality(c.url, null))
            var list = text to at
            if (Hls.isMaster(text)) {
                inner += Hls.links(text, at)
                qualities = Hls.qualities(text, at)
                val top = qualities.firstOrNull() ?: return
                list = runCatching { Http.fetchText(spec.copy(url = (top.video ?: top.audio)!!), 12_000) }.getOrElse { return }
                synchronized(files) { files.removeAll { it.url in inner } }
            }
            val media = Hls.media(list.first, list.second)
            if (media.locked || Regex("#EXT-X-SESSION-KEY:.*METHOD=SAMPLE-AES").containsMatchIn(text)) return note("A video here is protected (DRM) and can't be saved.")
            if (media.pieces.isEmpty()) return
            if (media.live) return note("A live stream is on this page. It can be saved once the broadcast is over.")
            // Subtitles come as playlists too.
            if (media.pieces.all { urlExtension(it.url) in setOf("vtt", "webvtt", "jpg", "jpeg", "png") }) return
            picks = qualities.map { StreamPick(false, it.video, it.audio, it.label, it.bandwidth, media.seconds) }
        } else {
            if (!Dash.isManifest(text)) return
            val mpd = runCatching { Dash(text, at) }.getOrElse { return }
            if (mpd.locked) return note("A video here is protected (DRM) and can't be saved.")
            if (mpd.live) return note("A live stream is on this page. It can be saved once the broadcast is over.")
            picks = mpd.qualities().map { StreamPick(true, it.video, it.audio, it.label, it.bandwidth, mpd.seconds) }
        }
        if (picks.isEmpty()) return
        awaitTitle()
        val seconds = picks[0].seconds
        val sound = picks.all { it.video == null }
        val base = listOf(c.name, title.ifBlank { null }).firstNotNullOfOrNull { PageScanner.usefulName(it) } ?: pathName(c.url) ?: hostOf(c.url)
        synchronized(files) {
            val path = c.url.substringBefore('?')
            val file = path.substringAfterLast('/')
            val sizes = picks.map { it.label }
            if (c.url in inner || files.any { f ->
                val other = f.url.substringBefore('?')
                val apart = if (f.qualities.isEmpty()) 9.0 else kotlin.math.abs(f.qualities[0].seconds - seconds)
                // The same address, or the same video on a second server.
                other == path && apart < 0.5 || apart < 0.002 && hostOf(f.url) != hostOf(c.url) && other.substringAfterLast('/') == file && f.qualities.map { it.label } == sizes
            }) return
            put(
                GrabFile(
                    c.url, sanitizeFileName(base) + if (sound) ".m4a" else ".mp4", if (sound) Category.MUSIC else Category.VIDEO,
                    mime = if (sound) "audio/mp4" else "video/mp4", referer = spec.referer, cookies = spec.cookies, agent = spec.userAgent,
                    qualities = picks, order = n.toLong(),
                )
            )
        }
    }

    private suspend fun list(c: Candidate, url: String, probe: ProbeResult?, n: Int) {
        awaitTitle()
        val spec = specFor(c.copy(url = url))
        val mime = probe?.mime ?: c.type?.takeIf { '*' !in it && it != STREAM_TYPE }
        val given = probe?.fileName ?: FileNames.choose(null, url, null, mime)
        var name = given
        if (probe?.named != true) {
            val ext = given.substringAfterLast('.', "").takeIf { it.length in 1..6 && '.' in given }
            val wanted = c.name?.let { w -> if (ext != null && w.endsWith(".$ext", true)) w.dropLast(ext.length + 1) else w }
            if (wanted != null && c.why == Why.BUTTON && c.name.substringAfterLast('.', "").lowercase().let(Ext::known)) name = sanitizeFileName(c.name)
            else if (isDull(given.substringBeforeLast('.'))) {
                val better = PageScanner.usefulName(wanted) ?: title.ifBlank { null }
                val quality = QUALITY.find(listOfNotNull(c.name, url).joinToString(" "))?.value?.lowercase()
                if (better != null) name = sanitizeFileName(better + (quality?.takeIf { it !in better.lowercase() }?.let { " $it" } ?: "")) + (ext?.let { ".$it" } ?: "")
            }
        }
        val category = when {
            mime == "application/x-bittorrent" -> Category.TORRENT
            else -> categoryOf(name, mime ?: c.type)
        }
        synchronized(files) {
            // The same file under a second address, usually with another access token.
            val size = probe?.size ?: -1
            val path = url.substringBefore('?')
            if (files.any { f -> !f.page && f.size == size && ((size > 0 && f.name == name && hostOf(f.url) == hostOf(url)) || (f.url.substringBefore('?') == path && f.name == name)) }) return
            put(GrabFile(url, name, category, probe?.size ?: -1, mime, spec.referer, spec.cookies, spec.userAgent, order = n.toLong()))
        }
    }

    private fun put(f: GrabFile, quiet: Boolean = false) {
        synchronized(files) {
            // Playlists may hold something twice, and so may posts. Once is enough to choose it.
            if (files.any { it.key == f.key }) return
            files += dressed(f.copy(ownSite = !f.magnet && site(hostOf(f.url)) == home))
            if (!quiet) files.sortWith(compareBy<GrabFile> { if (it.videoToo) 1 else if (it.song && !it.soundOnly) 0 else rank(it) }.thenBy { it.order })
        }
        if (!quiet) show()
    }

    private fun rank(f: GrabFile) = when {
        f.page -> 9
        f.category == Category.VIDEO -> if (f.qualities.isNotEmpty()) 0 else 1
        f.category == Category.MUSIC -> 2
        f.category == Category.IMAGE -> 4
        else -> 3
    }

    private fun note(text: String) { synchronized(files) { notes += text }; show() }

    private fun show() = push(synchronized(files) { Grab(link, title, files.toList(), busy, notes.toList(), step) })

    /** [refusal]: why the site's own video couldn't be read. Only worth telling if no other way found one. */
    private fun finish(refusal: Exception? = null) {
        step = ""
        busy = false
        if (refusal != null && synchronized(files) { files.none { !it.page && (it.category == Category.VIDEO || it.category == Category.MUSIC) } }) {
            // What the page itself showed (a protected video, say) is the better reason.
            val seen = synchronized(files) { notes.firstOrNull() }
            if (synchronized(files) { files.none { !it.page } }) throw if (seen == null) refusal else FatalDownloadException(seen)
            if (seen == null) note(refusal.message.orEmpty()) else show()
        } else show()
    }

    private fun allowed(url: String) = insideNetwork || !Direct.isPrivate(hostOf(url))

    /** The user's own login data only goes to the site they entered it for. */
    private fun specFor(c: Candidate): RequestSpec {
        val own = site(hostOf(c.url)) == home
        return RequestSpec(
            url = c.url,
            referer = c.referer ?: link,
            cookies = c.cookies ?: (if (own) spec.cookies else null) ?: pageCookies.takeIf { hostOf(c.url) == hostOf(link) },
            userAgent = c.agent ?: spec.userAgent,
            headers = if (own) spec.headers else emptyMap(),
            user = if (own) spec.user else null,
            pass = if (own) spec.pass else null,
        )
    }

    companion object {
        private const val MAX_FILES = 1000
        private const val MAX_ASKED = 80
        private const val MAX_PICTURES = 60
        private const val MAX_FOLLOWED = 6
        private const val MAX_CLIPS = 12
        private val CODE_TYPES = setOf("text/css", "text/javascript", "application/javascript", "application/x-javascript", "application/json", "application/ld+json", "application/xml", "text/xml", "application/manifest+json")
        private val QUALITY = Regex("(?i)(?<!\\d)(2160|1440|1080|720|480|360|240)p(?![a-z])")
        private val WAITING = Regex("(?i)^(just a moment|attention required|checking your browser|please wait|loading|redirecting|access denied|one moment)")

        fun isPage(mime: String, url: String) = mime == "text/html" || mime == "application/xhtml+xml" || mime.contains("rss") || mime.contains("atom") ||
            ((mime == "text/xml" || mime == "application/xml") && urlExtension(url) in setOf("", "rss", "atom", "php"))

        fun isPlaylist(mime: String, url: String) = mime.contains("mpegurl", true) || mime.contains("dash+xml", true) || urlExtension(url) in Ext.STREAM

        /** Names that say nothing: "video", "index", "720p", or a jumble of letters and digits. */
        internal fun isDull(base: String): Boolean {
            val b = base.lowercase().trim('_', '-', ' ', '.')
            if (Regex("^(video|movie|clip|file|download|index|master|playlist|manifest|stream|output|main|media|source|original|default|hls|dash|play|player|v|sd|hd|uhd|low|high|medium|mobile|get|dl|audio|track|[\\d_.x\\-]+[pk]?)$").matches(b)) return true
            if (Regex("^[0-9a-f\\-]{16,}$").matches(b)) return true
            return b.length >= 20 && ' ' !in b && b.count { it.isDigit() } >= 4 && b.none { it == '-' || it == '_' || it == '.' }
        }

        private fun pathName(url: String): String? = url.substringBefore('?').substringAfter("://").split('/').drop(1).reversed()
            .map { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it).substringBeforeLast('.') }.firstOrNull { it.length > 2 && !isDull(it) }
    }
}
