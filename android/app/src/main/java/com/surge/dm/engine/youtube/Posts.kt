package com.surge.dm.engine.youtube

import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.RetryLaterException
import com.surge.dm.engine.grab.PageBrowser
import com.surge.dm.engine.grab.Seen
import com.surge.dm.engine.stream.hostOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/** A photo of a post, as big as the site has it. [small] is enough to choose by. */
internal class SitePhoto(val url: String, val width: Int, val height: Int, val small: String? = null, val id: String = "") {
    val area: Int get() = width * height
}

/**
 * One post of Facebook, Instagram or TikTok: its video, or its photos, and nothing else that happens to be on the page.
 *
 * yt-dlp finds the videos. Photos it leaves out (Instagram's it knows, but takes for previews), so those are read from
 * what the page tells the site's own scripts. Instagram's page names everything at once, and it soon has enough of
 * somebody who asks several times. If a site only answers to real browsers, the hidden one gets the page.
 */
internal object Posts {
    enum class Place(
        /** Addresses of a single post. */
        internal val post: Regex,
        /** Those of them that are always a video. */
        internal val video: Regex,
    ) {
        FACEBOOK(
            Regex(
                "^https?://(?:(?:[\\w-]+\\.)?facebook\\.com/(?:reel/\\d|watch/?(?:live/?)?\\?(?:[^#]*&)?v=\\d|video\\.php\\?|share/|story\\.php\\?|permalink\\.php\\?|photo(?:\\.php)?/?\\?|media/set|" +
                    "groups/[^/?#]+/(?:posts|permalink)/|[^/?#]+/(?:posts|photos|videos|reels?)/[^?#]*[^/?#])|fb\\.watch/\\w)",
            ),
            Regex("/(?:reels?|videos)/|/watch|/video\\.php|//fb\\.watch/|/share/[rv]/"),
        ),
        INSTAGRAM(Regex("^https?://(?:[\\w-]+\\.)?instagram\\.com/(?:[^/?#]+/)?(?:p|tv|reels?|share)/[^/?#]"), Regex("/(?:tv|reels?)/")),
        TIKTOK(Regex("^https?://(?:(?:www\\.|m\\.)?tiktok\\.com/(?:@[^/?#]*/(?:video|photo)/\\d|t/\\w|v/\\d)|(?:vm|vt)\\.tiktok\\.com/\\w)"), Regex("/(?:video|v)/")),
    }

    /** Posts of other sites that are read like one of these. For tests. */
    @Volatile internal var more: Map<Regex, Place> = emptyMap()

    /** Where albums and videos of Facebook's posts are. */
    internal var facebook = "https://www.facebook.com"

    fun place(url: String): Place? = Place.entries.firstOrNull { it.post.containsMatchIn(url) } ?: more.entries.firstOrNull { it.key.containsMatchIn(url) }?.value

    /** What a page says about its post. */
    internal class Read(
        val title: String, val by: String = "", val photos: List<SitePhoto> = emptyList(),
        /** Videos of the post that have a page of their own. */
        val videoPages: List<String> = emptyList(),
        val videos: List<SiteVideo> = emptyList(),
        /** How many photos and videos the post has. The site may not show all of them. */
        val total: Int = 0,
        /** Where the rest of them is, and bigger versions. */
        val album: String? = null,
        val note: String? = null,
    ) {
        val empty get() = photos.isEmpty() && videoPages.isEmpty() && videos.isEmpty()
    }

    /** What the post at [link] holds. Throws if it can't be read, with the reason. */
    suspend fun look(link: RequestSpec, browser: PageBrowser?, onStep: (String) -> Unit = {}): SiteFound {
        val place = place(link.url) ?: throw FatalDownloadException(Sites.NOTHING)
        // What sharing adds to these addresses only says who shared it.
        val spec = if (place == Place.FACEBOOK) link else link.copy(url = link.url.substringBefore('#').substringBefore('?'))
        val name = Sites.name(spec.url)
        var why: Exception? = null
        suspend fun <T> attempt(work: suspend () -> T?): T? = try { work() } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (e is FatalDownloadException && e.code != Sites.TRY_PAGE) throw e
            // The first reason is the one worth telling.
            if (why == null || (why as? FatalDownloadException)?.message == Sites.NOTHING) why = e
            null
        }
        // The page is quick to read and knows if the post has photos at all. Of a video, yt-dlp knows more.
        val pageFirst = place == Place.INSTAGRAM || !place.video.containsMatchIn(spec.url)
        if (pageFirst) {
            onStep("Asking $name about this link…")
            attempt { page(spec, place)?.let { finish(spec, it, onStep) } }?.let { return it }
        }
        val asked = attempt { Sites.look(spec, photos = place == Place.INSTAGRAM, onStep = onStep) }
        if (asked != null && (asked.photos.isNotEmpty() || asked.entries.isNotEmpty() || asked.videos.any { it.pictures.isNotEmpty() })) return asked
        /** A photo post on TikTok has a sound, too. yt-dlp finds that alone. */
        fun both(f: SiteFound) = if (asked == null || f.videos.isNotEmpty()) f else SiteFound(f.title, asked.videos, emptyList(), f.photos, f.by, f.note)
        if (!pageFirst) attempt { page(spec, place)?.let { finish(spec, it, onStep) } }?.let { return both(it) }
        if (browser != null) {
            onStep("Looking closer…")
            val seen = attempt { browser.visit(spec).mapNotNull { s -> (s as? Seen.Html)?.takeIf { it.main }?.let { runCatching { read(place, it.html, spec.url) }.getOrNull()?.takeIf { r -> !r.empty } } }.firstOrNull() }
            if (seen != null) return both(found(seen))
        }
        if (asked != null && asked.videos.isNotEmpty()) return asked
        throw why ?: FatalDownloadException(Sites.NOTHING)
    }

    private fun found(r: Read) = SiteFound(r.title, r.videos, emptyList(), r.photos, r.by, note(r, r.photos)).also { Sites.remember(it.videos) }

    private fun note(r: Read, photos: List<SitePhoto>): String? =
        if (photos.isEmpty() || r.total <= photos.size + r.videoPages.size) r.note
        else "This post has ${r.total} photos. Facebook only shows the first ${photos.size} to people who aren't signed in."

    /** Gets what the page only points to: the other photos, and the post's videos. */
    private suspend fun finish(spec: RequestSpec, r: Read, onStep: (String) -> Unit): SiteFound? = coroutineScope {
        if (r.empty) return@coroutineScope null
        val rest = async(Dispatchers.IO) {
            if (r.album == null || r.photos.isEmpty() || r.total <= r.photos.size + r.videoPages.size && r.photos.all { maxOf(it.width, it.height) >= FINE }) return@async r.photos
            val all = try { runInterruptible { get(spec.copy(url = r.album)) }.let { (html, _) -> read(Place.FACEBOOK, html, r.album) }?.photos.orEmpty() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            val here = r.photos.associateBy { it.id }
            val there = all.associateBy { it.id }
            // Of some photos the post has the bigger version, of others the album.
            fun best(p: SitePhoto) = listOfNotNull(here[p.id], there[p.id]).maxBy { it.area }
            if (all.size <= r.photos.size) r.photos.map(::best) else all.map(::best) + r.photos.filter { it.id !in there }
        }
        var refusal: Exception? = null
        val videos = r.videoPages.take(MAX_VIDEOS).map { link ->
            async {
                try { Sites.look(spec.copy(url = link), onStep = onStep)?.videos.orEmpty() } catch (e: CancellationException) { throw e } catch (e: Exception) { refusal = e; emptyList() }
            }
        }.awaitAll().flatten().filter { it.pictures.isNotEmpty() }
        val photos = rest.await()
        if (videos.isEmpty() && photos.isEmpty() && r.videos.isEmpty()) throw refusal ?: FatalDownloadException(Sites.NOTHING, Sites.TRY_PAGE)
        SiteFound(r.title, videos.ifEmpty { r.videos }, emptyList(), photos, r.by, note(r, photos)).also { Sites.remember(it.videos) }
    }

    /** Reads the post's page. Null if it doesn't say anything Surge understands. */
    private suspend fun page(spec: RequestSpec, place: Place): Read? = runInterruptible(Dispatchers.IO) {
        // TikTok only describes its photo posts at the address a video would have.
        val (html, at) = get(if (place == Place.TIKTOK) spec.copy(url = video(spec.url)) else spec)
        if (Regex("^https?://[^/]+/(?:accounts/)?(?:login|checkpoint)").containsMatchIn(at)) throw FatalDownloadException("${Sites.name(spec.url)} only shows this to people who are signed in, so Surge can't read it.", Sites.TRY_PAGE)
        read(place, html, spec.url) ?: if (place == Place.FACEBOOK && textOnly(html)) throw FatalDownloadException("There is no video or photo in this post that can be saved.", Sites.TRY_PAGE) else null
    }

    /** ".../@name/photo/123?…" as ".../@name/video/123", without what the sharing added. */
    internal fun video(url: String): String = url.substringBefore('?').substringBefore('#').replace("/photo/", "/video/")

    /** The page as a computer's browser gets it: that one says the most. And where it came from in the end. */
    private fun get(spec: RequestSpec): Pair<String, String> {
        val asked = spec.copy(userAgent = spec.userAgent?.takeIf { it.isNotBlank() } ?: Http.DESKTOP_UA)
        val p = try { Http.fetchPage(asked) } catch (e: RetryLaterException) {
            throw if (e.code == 429) IOException("${Sites.name(spec.url)} is getting too many requests from this connection. Try again later.") else e
        }
        val html = String(p.bytes, Charsets.UTF_8)
        // TikTok sometimes wants a little sum done first, as every browser would.
        val solved = solve(html) ?: return html to p.url
        val again = Http.fetchPage(asked.copy(cookies = listOfNotNull(spec.cookies?.ifBlank { null }, p.cookies, solved).joinToString("; ")))
        return String(again.bytes, Charsets.UTF_8) to again.url
    }

    /** "Which number, added to this text, has that checksum?" The answer goes into a cookie. Null if nothing was asked. */
    internal fun solve(html: String): String? = runCatching {
        fun part(id: String) = Regex("<[^>]*\\bid=\"$id\"[^>]*>").find(html)?.value?.let { Regex("\\bclass=\"([^\"]*)\"").find(it)?.groupValues?.get(1) }?.ifBlank { null }
        val question = part("cs") ?: return null
        val name = part("wci") ?: return null
        val asked = JSONObject(String(Base64.getDecoder().decode(question.trimEnd('=').let { it + "=".repeat((4 - it.length % 4) % 4) })))
        val v = asked.getJSONObject("v")
        val text = Base64.getDecoder().decode(v.getString("a"))
        val sum = Base64.getDecoder().decode(v.getString("c"))
        val start = MessageDigest.getInstance("SHA-256").apply { update(text) }
        val n = (0..1_000_000).first { i -> (start.clone() as MessageDigest).digest("$i".toByteArray()).contentEquals(sum) }
        asked.put("d", Base64.getEncoder().encodeToString("$n".toByteArray()))
        val answer = name + "=" + Base64.getEncoder().encodeToString(asked.toString().replace("\\/", "/").toByteArray())
        listOfNotNull(answer, part("rci")?.let { r -> part("rs")?.let { "$r=$it" } }).joinToString("; ")
    }.getOrNull()

    internal fun read(place: Place, html: String, url: String): Read? = when (place) {
        Place.FACEBOOK -> facebook(html, url)
        Place.INSTAGRAM -> instagram(html, url)
        Place.TIKTOK -> tiktok(html, url)
    }?.takeIf { !it.empty }

    // ── Facebook ──

    private fun facebook(html: String, url: String): Read? {
        var post: JSONObject? = null
        var album: JSONObject? = null
        var albumTitle: String? = null
        var single: JSONObject? = null
        var delivery: JSONObject? = null
        val photo = Regex("[?&]fbid=(\\d+)|/photos/(?:[^?#]*/)?(\\d{6,})").find(url)?.let { it.groupValues[1] + it.groupValues[2] }
        val film = Regex("[?&]v=(\\d+)|/(?:reels?|videos)/(?:[^/?#]+/)?(\\d{6,})").find(url)?.let { it.groupValues[1] + it.groupValues[2] }
        for (b in blocks(html, "\"styles\"", "\"edges\"", "\"currMedia\"", "\"viewer_image\"", "browser_native_")) walk(b) { parent, key, o ->
            // "data.node" is what the address stands for. Everything else (more from this page, replies) has other names.
            if (post == null && parent == "data" && key.startsWith("node") && (o.has("comet_sections") || o.has("attachments"))) post = o
            if (album == null && o.optJSONArray("edges") != null && (key == "media" && parent == "album" || key == "grid_media")) album = o
            if (albumTitle == null && key == "album") albumTitle = o.path("title", "text")?.toString()
            if (photo != null && o.optString("id") == photo && o.optString("__typename", "Photo") == "Photo" && biggest(o) != null && (single == null || biggest(o)!!.area > biggest(single!!)!!.area)) single = o
            if ((o.text("browser_native_hd_url") ?: o.text("browser_native_sd_url")) != null && (delivery == null || film != null && o.optString("id") == film)) delivery = o
        }
        val story = post
        if (story != null) {
            val photos = LinkedHashMap<String, SitePhoto>()
            val videos = LinkedHashSet<String>()
            var total = 0
            var token: String? = null
            fun media(m: JSONObject) {
                val id = m.text("id") ?: return
                if (m.optString("__typename") == "Video") videos += id
                // Not the preview of a link.
                else if (m.optString("__typename") == "Photo") biggest(m)?.let { p -> if ((photos[id]?.area ?: -1) < p.area) photos[id] = p }
            }
            var at: JSONObject? = story
            // A post that only passes on another one: what it shows is the other one's.
            repeat(3) {
                val s = at ?: return@repeat
                if (photos.isNotEmpty() || videos.isNotEmpty()) return@repeat
                val inside = s.path("comet_sections", "content", "story") as? JSONObject
                for (list in listOfNotNull(s.optJSONArray("attachments"), inside?.optJSONArray("attachments"))) for (a in list.objects()) {
                    val shown = a.path("styles", "attachment") as? JSONObject ?: a
                    val several = shown.optJSONObject("all_subattachments")
                    if (several != null) {
                        several.optJSONArray("nodes")?.objects()?.forEach { n -> n.optJSONObject("media")?.let(::media) }
                        total = maxOf(total, several.optInt("count"))
                        token = token ?: shown.text("mediaset_token")
                    } else shown.optJSONObject("media")?.let(::media)
                }
                at = s.optJSONObject("attached_story") ?: inside?.optJSONObject("attached_story")
            }
            if (photos.isNotEmpty() || videos.isNotEmpty()) {
                val inside = story.path("comet_sections", "content", "story") as? JSONObject
                val text = listOfNotNull(inside, story).firstNotNullOfOrNull { it.path("message", "text")?.toString()?.ifBlank { null } } ?: message(story)
                val by = listOfNotNull(inside, story).firstNotNullOfOrNull { (it.optJSONArray("actors")?.optJSONObject(0))?.text("name") }.orEmpty()
                return Read(
                    title(text, by), by, photos.values.toList(), videos.map { "$facebook/watch/?v=$it" }, total = total,
                    album = (token ?: story.text("post_id")?.let { "pcb.$it" })?.takeIf { Regex("[\\w.]+").matches(it) }?.let { "$facebook/media/set/?set=$it&type=3" },
                )
            }
        }
        album?.let { a ->
            val photos = a.optJSONArray("edges")!!.objects().mapNotNull { it.optJSONObject("node") }.filter { it.optString("__typename") == "Photo" }.mapNotNull(::biggest)
            if (photos.isNotEmpty() && photo == null) return Read(
                albumTitle?.ifBlank { null } ?: "Facebook album", photos = photos,
                note = "Facebook only shows small versions of these photos to people who aren't signed in.".takeIf { photos.all { p -> maxOf(p.width, p.height) in 1 until 700 } },
            )
        }
        single?.let { s ->
            val by = (s.path("owner", "name") ?: "").toString()
            return Read(title(s.path("message", "text")?.toString(), by), by, listOfNotNull(biggest(s)))
        }
        delivery?.let { d ->
            val files = listOf("sd", "hd").mapNotNull { q -> d.text("browser_native_${q}_url")?.let { file(q, it) } }
            val name = Regex("<meta property=\"og:title\" content=\"([^\"]*)\"").find(html)?.groupValues?.get(1)?.let { org.jsoup.parser.Parser.unescapeEntities(it, true) }
            return Read(title(name, "Facebook"), videos = listOf(SiteVideo(url, 0, title(name, "Facebook"), "", d.optDouble("playable_duration_in_ms", 0.0).takeIf { it > 0 }?.div(1000) ?: 0.0, d.path("preferred_thumbnail", "image", "uri")?.toString(), files)))
        }
        return null
    }

    /** The post is there, but it's only words, or a link to somewhere else. */
    private fun textOnly(html: String): Boolean {
        var found = false
        for (b in blocks(html, "\"comet_sections\"")) walk(b) { parent, key, o -> if (parent == "data" && key.startsWith("node") && o.has("comet_sections")) found = true }
        return found
    }

    /** What was written, if it isn't where it usually is. */
    private fun message(o: JSONObject): String? {
        var text: String? = null
        walk(o) { _, key, m -> if (text == null && key == "message") text = m.text("text") }
        return text
    }

    /** Facebook has every photo in several sizes, under changing names. */
    private fun biggest(o: JSONObject): SitePhoto? {
        val all = o.keys().asSequence().mapNotNull { o.optJSONObject(it) }.mapNotNull { i -> i.text("uri")?.takeIf { it.startsWith("http") }?.let { SitePhoto(it, i.optInt("width"), i.optInt("height")) } }.toList()
        val top = all.maxByOrNull { it.area } ?: return null
        return SitePhoto(top.url, top.width, top.height, all.filter { it.width >= 300 }.minByOrNull { it.area }?.url, o.optString("id"))
    }

    // ── Instagram ──

    private fun instagram(html: String, url: String): Read? {
        val code = Regex("/(?:p|tv|reels?)/([\\w-]+)").find(url)?.groupValues?.get(1)
        var post: JSONObject? = null
        for (b in blocks(html, "\"image_versions2\"")) walk(b) { _, key, o ->
            if ((o.has("carousel_media") || o.has("image_versions2")) && (o.optString("code") == code || key == "if_not_gated_logged_out") && post == null) post = o
        }
        val p = post ?: return null
        val by = listOf("full_name", "username").firstNotNullOfOrNull { p.path("user", it)?.toString()?.ifBlank { null } }.orEmpty()
        val text = p.path("caption", "text")?.toString()
        val items = p.optJSONArray("carousel_media")?.objects()?.ifEmpty { null } ?: listOf(p)
        val photos = ArrayList<SitePhoto>(); val videos = ArrayList<SiteVideo>()
        items.forEachIndexed { i, m ->
            val sizes = (m.path("image_versions2", "candidates") as? JSONArray)?.objects().orEmpty().mapNotNull { c -> c.text("url")?.let { SitePhoto(it, c.optInt("width"), c.optInt("height")) } }
            val w = m.optInt("original_width"); val h = m.optInt("original_height")
            // The finished file comes under three numbers, and is as big as the video is.
            val whole = m.optJSONArray("video_versions")?.objects().orEmpty().firstNotNullOfOrNull { v -> v.text("url")?.let { u -> file("whole", u, v.optInt("width").takeIf { it > 0 } ?: w, v.optInt("height").takeIf { it > 0 } ?: h) } }
            val files = m.text("video_dash_manifest")?.let(::representations).orEmpty() + listOfNotNull(whole)
            val small = preview(sizes)
            if (files.isNotEmpty()) videos += SiteVideo(url, if (items.size > 1) i + 1 else 0, title(text, by, "Video"), by, m.optDouble("video_duration", 0.0).takeIf { it > 0 } ?: 0.0, small, files)
            else biggest(sizes)?.let { photos += SitePhoto(it.url, it.width.takeIf { n -> n > 0 } ?: w, it.height.takeIf { n -> n > 0 } ?: h, small) }
        }
        return Read(title(text, by), by, photos, videos = videos)
    }

    /** Instagram often leaves out how big its versions are. Then the address tells: "s640x640" is a smaller one, nothing at all the original. */
    private fun bound(p: SitePhoto): Int = if (p.width > 0) p.width else Regex("[_=][sp](\\d{2,4})x\\d").find(p.url)?.groupValues?.get(1)?.toInt() ?: Int.MAX_VALUE
    internal fun biggest(all: List<SitePhoto>): SitePhoto? = all.maxByOrNull(::bound)
    /** Enough to choose by. */
    internal fun preview(all: List<SitePhoto>): String? = all.filter { bound(it) in 320 until Int.MAX_VALUE }.minByOrNull(::bound)?.url

    /** The sizes of a video as a DASH list names them. Here every one is a finished file, picture and sound apart. */
    internal fun representations(xml: String): List<YtFormat> = Regex("<Representation\\s([^>]*)>(.*?)</Representation>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
        fun a(name: String) = Regex("(?:^|\\s)$name=\"([^\"]*)\"").find(m.groupValues[1])?.groupValues?.get(1).orEmpty()
        val link = Regex("<BaseURL>([^<]+)</BaseURL>").find(m.groupValues[2])?.groupValues?.get(1)?.trim()?.replace("&amp;", "&")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
        val sound = a("mimeType").startsWith("audio")
        val codec = a("codecs").ifBlank { YtFormat.UNKNOWN }
        val fps = a("frameRate").split('/').mapNotNull { it.toDoubleOrNull() }.let { if (it.size == 2 && it[1] > 0) it[0] / it[1] else it.firstOrNull() ?: 0.0 }
        YtFormat("dash-" + a("id"), link, "https", if (sound) "m4a" else "mp4", codec.takeIf { !sound }, codec.takeIf { sound }, a("width").toIntOrNull() ?: 0, a("height").toIntOrNull() ?: 0, fps,
            a("bandwidth").toLongOrNull() ?: 0, a("FBContentLength").toLongOrNull() ?: -1, false, -1, "", 0, emptyMap())
    }.sortedBy { it.rate }.toList()

    // ── TikTok ──

    private fun tiktok(html: String, url: String): Read? {
        val from = html.indexOf("__UNIVERSAL_DATA_FOR_REHYDRATION__").takeIf { it >= 0 }?.let { html.indexOf('>', it) + 1 } ?: return null
        val all = runCatching { JSONObject(html.substring(from, html.indexOf("</script>", from))) }.getOrNull() ?: return null
        var post: JSONObject? = null
        var status = 0
        walk(all) { _, key, o ->
            if (key == "itemStruct" && post == null && (o.has("imagePost") || o.has("video"))) post = o
            if (key.endsWith("video-detail") || key.endsWith("video.detail")) status = o.optInt("statusCode")
        }
        val p = post ?: if (status != 0) throw FatalDownloadException(if (status in setOf(10216, 10222)) "This post is private." else "TikTok says this post isn't available.") else return null
        val by = (p.path("author", "nickname") ?: p.path("author", "uniqueId") ?: "").toString()
        val text = p.text("desc") ?: p.path("imagePost", "title")?.toString()
        val title = title(text, by)
        fun JSONObject?.link() = this?.let { it.optJSONArray("urlList") ?: it.optJSONArray("UrlList") }?.let { a -> (0 until a.length()).map(a::optString).filter { it.startsWith("http") } }.orEmpty()
        val photos = (p.path("imagePost", "images") as? JSONArray)?.objects().orEmpty().mapNotNull { i ->
            // The same photo in several kinds of files: every phone shows a JPEG.
            val links = i.optJSONObject("imageURL").link()
            (links.firstOrNull { Regex("\\.jpe?g(?:\\?|$)").containsMatchIn(it) } ?: links.firstOrNull())?.let { SitePhoto(it, i.optInt("imageWidth"), i.optInt("imageHeight")) }
        }
        val page = video(url)
        if (photos.isNotEmpty()) {
            val sound = p.path("music", "playUrl")?.toString()?.takeIf { it.startsWith("http") }
            val kind = if (sound != null && Regex("mime_type=audio_mpeg|\\.mp3").containsMatchIn(sound)) "mp3" else "m4a"
            val s = sound?.let { SiteVideo(page, 0, title(text, by, "Sound"), by, (p.path("music", "duration") as? Number)?.toDouble() ?: 0.0, photos[0].url, listOf(YtFormat("sound", it, "https", kind, null, YtFormat.UNKNOWN, 0, 0, 0.0, 0, -1, false, -1, "", 0, REFERER_TIKTOK))) }
            return Read(title, by, photos, videos = listOfNotNull(s))
        }
        val v = p.optJSONObject("video") ?: return null
        val files = (v.optJSONArray("bitrateInfo")?.objects().orEmpty().mapNotNull { b -> b.optJSONObject("PlayAddr")?.let { a -> a.link().lastOrNull()?.let { file(b.optString("GearName"), it, a.optInt("Width"), a.optInt("Height"), b.optLong("Bitrate"), a.optLong("DataSize", -1)) } } } +
            listOfNotNull(v.text("playAddr")?.let { file("play", it, v.optInt("width"), v.optInt("height")) }))
        if (files.isEmpty()) return null
        return Read(title, by, videos = listOf(SiteVideo(page, 0, title(text, by, "Video"), by, v.optDouble("duration", 0.0).takeIf { it > 0 } ?: 0.0, v.text("cover"), files)))
    }

    private val REFERER_TIKTOK = mapOf("Referer" to "https://www.tiktok.com/")

    // ── What they have in common ──

    /** A finished file with picture and sound. */
    private fun file(id: String, url: String, w: Int = 0, h: Int = 0, rate: Long = 0, size: Long = -1) =
        YtFormat(id.ifBlank { "file" }, url, "https", "mp4", YtFormat.UNKNOWN, YtFormat.UNKNOWN, w, h, 0.0, rate, if (size > 0) size else -1, false, -1, "", 0, if ("tiktok" in hostOf(url)) REFERER_TIKTOK else emptyMap())

    /** The first line of what was written, short enough for a file's name. Without one it's the [kind] of thing. */
    internal fun title(text: String?, by: String, kind: String = "Post"): String {
        val line = text?.lineSequence()?.map { it.replace(Regex("\\s+"), " ").trim() }?.firstOrNull { l -> l.any(Char::isLetterOrDigit) }
            ?: return if (by.isBlank()) kind else "$kind by $by"
        return if (line.length <= 80) line else line.take(80).let { if (' ' in it.drop(40)) it.substringBeforeLast(' ') else it }.trimEnd(' ', ',', '.', '-', '–', '·') + "…"
    }

    /** What a page hands to its own scripts, as far as it mentions one of [words]. */
    private fun blocks(html: String, vararg words: String): Sequence<JSONObject> = sequence {
        var at = 0
        while (true) {
            val tag = html.indexOf("<script type=\"application/json\"", at); if (tag < 0) break
            val from = html.indexOf('>', tag) + 1
            val to = html.indexOf("</script>", from); if (from == 0 || to < 0) break
            at = to
            val text = html.substring(from, to)
            if (words.any { it in text }) runCatching { JSONObject(text) }.getOrNull()?.let { yield(it) }
        }
    }

    /** Every object inside, in the order they stand there, with its name and that of the object around it. */
    private fun walk(o: Any?, parent: String = "", key: String = "", seen: (String, String, JSONObject) -> Unit) {
        when (o) {
            is JSONObject -> { seen(parent, key, o); for (k in o.keys()) walk(o.opt(k), key, k, seen) }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), parent, key, seen)
        }
    }

    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).ifBlank { null }
    private fun JSONObject.path(vararg keys: String): Any? { var o: Any? = this; for (k in keys) o = (o as? JSONObject)?.opt(k)?.takeIf { it != JSONObject.NULL } ?: return null; return o }
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)

    private const val MAX_VIDEOS = 10
    /** As big as Facebook's albums show a photo. */
    private const val FINE = 960
}
