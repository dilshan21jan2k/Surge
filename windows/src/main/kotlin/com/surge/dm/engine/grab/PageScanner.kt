package com.surge.dm.engine.grab

import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.stream.resolveUrl
import com.surge.dm.engine.stream.urlExtension
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** How a link was found, which decides how much to trust it. */
enum class Why {
    /** A player on the page uses it, or the page announces it as its video or music. */
    MEDIA,
    /** The page links to it. */
    LINK,
    /** A "Download" button or form that doesn't say what's behind it. Worth asking the server. */
    BUTTON,
    /** Shown as a picture. */
    IMAGE,
    /** Mentioned somewhere in the page's code. */
    SCRIPT,
}

/** Something that may be a file. [name] is what the page calls it; [type] what it says it is. */
data class Candidate(
    val url: String, val why: Why, val name: String? = null, val type: String? = null, val referer: String? = null,
    /** Set when the hidden browser found it: what the browser itself would send. */
    val cookies: String? = null, val agent: String? = null,
    /** A small picture the page shows for it. */
    val picture: String? = null,
)

/** What one page holds. [frames] are other pages shown inside it, [redirect] where it sends the visitor by itself, [videos] YouTube videos. */
class PageScan(
    val title: String, val candidates: List<Candidate>, val frames: List<String>, val redirect: String?, val videos: List<String> = emptyList(),
    /** The picture the page shows of itself when it's shared. */
    val cover: String? = null,
)

/** Finds every link to a file in the source of a web page (or a podcast feed), without running it. */
object PageScanner {
    fun scan(page: com.surge.dm.engine.Page): PageScan {
        val feed = page.type.contains("rss") || page.type.contains("atom") ||
            (page.type.endsWith("xml") && !page.type.contains("html")) || Regex("^\\s*(<\\?xml[^>]*>\\s*)?(<!--.*?-->\\s*)*<(rss|feed)\\b", RegexOption.DOT_MATCHES_ALL).containsMatchIn(String(page.bytes, 0, minOf(1000, page.bytes.size), Charsets.ISO_8859_1))
        val doc = page.bytes.inputStream().use { Jsoup.parse(it, page.charset, page.url, if (feed) Parser.xmlParser() else Parser.htmlParser()) }
        return if (feed) feed(doc, page.url) else html(doc, page.url)
    }

    fun scan(html: String, url: String): PageScan = html(Jsoup.parse(html, url), url)

    /** Media links in a piece of text a page's script loaded (JSON, mostly). */
    fun links(code: String, page: String): List<Candidate> = Found(page, page).also { code(code, it) }.all.values.toList()

    private class Found(val base: String, val page: String) {
        val all = LinkedHashMap<String, Candidate>()

        fun add(link: String?, why: Why, name: String? = null, type: String? = null, picture: String? = null) {
            if (link.isNullOrBlank() || link.length > 8000) return
            val url = resolveUrl(base, link) ?: return
            if (url == page || url.substringBefore('?') in NEVER) return
            val clean = name?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }
            val shown = picture?.takeIf { it.isNotBlank() && !it.startsWith("data:") }?.let { resolveUrl(base, it) }?.takeIf { it.startsWith("http") }
            val old = all[url]
            all[url] = if (old == null) Candidate(url, why, clean, type, page, picture = shown)
            // Seen twice: keep the surer reason and the better name.
            else old.copy(why = minOf(old.why, why), name = old.name ?: clean, type = old.type ?: type, picture = old.picture ?: shown)
        }
    }

    private fun html(doc: Document, page: String): PageScan {
        val base = doc.selectFirst("base[href]")?.attr("href")?.let { resolveUrl(page, it) } ?: page
        val out = Found(base, page)
        val frames = LinkedHashSet<String>()
        val videos = LinkedHashSet<String>()

        fun meta(vararg names: String) = names.firstNotNullOfOrNull { n ->
            doc.select("meta[property=$n], meta[name=$n], meta[itemprop=$n]").firstOrNull { it.attr("content").isNotBlank() }?.attr("content")?.trim()
        }
        val title = title(doc, meta("og:title", "twitter:title"))

        // The players on the page.
        for (el in doc.select("video, audio")) {
            val name = el.attr("title").ifBlank { el.attr("aria-label") }
            val kind = if (el.normalName() == "audio") "audio/*" else "video/*"
            val poster = el.attr("poster").ifBlank { el.attr("data-poster") }.ifBlank { null }
            for (a in listOf("src", "data-src", "data-lazy-src")) out.add(el.attr(a), Why.MEDIA, name, kind, poster)
            for (s in el.select("source")) {
                val quality = s.attr("label").ifBlank { s.attr("title") }.ifBlank { s.attr("size").ifBlank { s.attr("res") }.let { if (it.all(Char::isDigit) && it.isNotEmpty()) "${it}p" else it } }
                for (a in listOf("src", "data-src")) out.add(s.attr(a), Why.MEDIA, listOf(name, quality).filter { it.isNotBlank() }.joinToString(" "), s.attr("type").ifBlank { kind }, poster)
            }
            for (t in el.select("track[src]")) if (t.attr("kind").lowercase() in setOf("", "subtitles", "captions")) {
                out.add(t.attr("src"), Why.LINK, listOf(name, t.attr("label").ifBlank { t.attr("srclang") }).filter { it.isNotBlank() }.joinToString(" "), "text/vtt")
            }
            out.add(el.attr("poster"), Why.IMAGE)
        }
        for (el in doc.select("embed[src], object[data]")) {
            val link = el.attr("src").ifBlank { el.attr("data") }
            val ext = urlExtension(link)
            if (Ext.known(ext)) out.add(link, Why.MEDIA, el.attr("title"), el.attr("type").ifBlank { null })
            else if (el.attr("type").contains("html") || ext.isEmpty()) resolveUrl(base, link)?.let { frames += it }
        }

        // What the page announces to search engines and other apps.
        for (n in listOf("og:video:secure_url", "og:video:url", "og:video", "og:audio:secure_url", "og:audio:url", "og:audio", "twitter:player:stream", "contentUrl")) {
            for (m in doc.select("meta[property=$n], meta[name=$n], meta[itemprop=$n]")) {
                val link = m.attr("content")
                val ext = urlExtension(link)
                if (ext in Ext.PAGE || ext.isEmpty() && (n.startsWith("og:video") && meta("og:video:type").orEmpty().contains("html"))) resolveUrl(base, link)?.let { frames += it }
                else out.add(link, Why.MEDIA, type = if ("audio" in n) "audio/*" else "video/*")
            }
        }
        for (n in listOf("og:image:secure_url", "og:image", "twitter:image")) doc.select("meta[property=$n], meta[name=$n]").forEach { out.add(it.attr("content"), Why.IMAGE) }
        for (s in doc.select("script[type*=ld+json]")) {
            val json = unescape(s.data())
            // Only sure to belong together if the block is about one video.
            val shown = Regex("\"thumbnailUrl\"\\s*:\\s*\\[?\\s*\"([^\"]+)\"").findAll(json).map { it.groupValues[1] }.toSet().singleOrNull()
            for (m in Regex("\"(contentUrl|embedUrl|url)\"\\s*:\\s*\"([^\"]+)\"").findAll(json)) {
                val ext = urlExtension(m.groupValues[2])
                when {
                    m.groupValues[1] == "contentUrl" -> out.add(m.groupValues[2], if (ext in Ext.IMAGE) Why.IMAGE else Why.MEDIA, picture = shown)
                    m.groupValues[1] == "embedUrl" -> resolveUrl(base, m.groupValues[2])?.let { frames += it }
                    ext in Ext.MEDIA -> out.add(m.groupValues[2], Why.MEDIA)
                }
            }
        }
        for (l in doc.select("link[href]")) {
            val rel = l.attr("rel").lowercase()
            val ext = urlExtension(l.attr("href"))
            if (("preload" in rel || "prefetch" in rel) && (l.attr("as") in setOf("video", "audio") || ext in Ext.MEDIA)) out.add(l.attr("href"), Why.MEDIA)
            if (rel == "enclosure") out.add(l.attr("href"), Why.LINK, l.attr("title"), l.attr("type").ifBlank { null })
        }

        // Links.
        for (a in doc.select("a[href], area[href]")) {
            val link = a.attr("href").trim()
            val text = a.text().trim().ifEmpty { a.attr("title").ifBlank { a.attr("aria-label") }.ifBlank { a.selectFirst("img[alt]")?.attr("alt").orEmpty() } }.trim()
            if (link.startsWith("magnet:", ignoreCase = true)) { out.add(link, Why.LINK, usefulName(text)); continue }
            val ext = urlExtension(link)
            val inQuery = queryFile(link)
            val shown = a.selectFirst("img")?.let { img -> listOf("data-src", "data-lazy-src", "data-original", "src").firstNotNullOfOrNull { k -> img.attr(k).takeIf { it.isNotBlank() && !it.startsWith("data:") } } }
                ?.takeIf { !ICON.containsMatchIn(it.substringBefore('?')) && urlExtension(it) != "svg" }
            when {
                // ".../setup.zip/download", the way SourceForge does it, or "get.php?file=setup.zip".
                a.hasAttr("download") && !link.startsWith("blob:") -> out.add(link, Why.BUTTON, a.attr("download").ifBlank { usefulName(text) }, picture = shown)
                ext in Ext.PAGE || ext.isEmpty() || !Ext.known(ext) -> when {
                    inQuery != null -> out.add(link, Why.BUTTON, inQuery)
                    ext.isEmpty() && Regex("\\.(\\w{2,5})/download/?(\\?|$)").find(link)?.groupValues?.get(1)?.lowercase()?.let(Ext::known) == true ->
                        out.add(link, Why.BUTTON, null)
                    looksLikeButton(a, link, text) -> out.add(link, Why.BUTTON, usefulName(text))
                    ext == "ts" || (ext !in Ext.PAGE && ext.length in 2..4 && ext.any(Char::isLetter) && isListing(doc)) -> out.add(link, Why.LINK, usefulName(text))
                }
                ext in Ext.IMAGE -> out.add(link, Why.LINK, null, "image/*", shown)
                else -> out.add(link, Why.LINK, usefulName(text), picture = shown)
            }
        }
        // "Download" buttons that are small forms.
        for (f in doc.select("form")) {
            if (f.attr("method").equals("post", true)) continue
            val label = f.select("button, input[type=submit]").joinToString(" ") { it.text() + " " + it.attr("value") }
            if (!DOWNLOAD.containsMatchIn(label) && !DOWNLOAD.containsMatchIn(f.attr("action"))) continue
            if (f.select("input").any { it.attr("type").lowercase() in setOf("text", "search", "password", "email", "") }) continue
            val query = f.select("input[type=hidden][name]").joinToString("&") {
                java.net.URLEncoder.encode(it.attr("name"), "UTF-8") + "=" + java.net.URLEncoder.encode(it.attr("value"), "UTF-8")
            }
            val action = f.attr("action").ifBlank { page.substringBefore('?') }
            out.add(if (query.isEmpty()) action else action + (if ('?' in action) "&" else "?") + query, Why.BUTTON)
        }

        // Links kept in attributes for the page's own scripts: data-video, data-mp4, data-url, data-setup…
        for (el in doc.allElements) for (a in el.attributes()) {
            val key = a.key.lowercase()
            if (!(key.startsWith("data-") || key.startsWith(":") || key in setOf("content-url", "file", "url", "onclick", "flashvars"))) continue
            val value = a.value
            if (value.length < 5) continue
            Direct.unhide(value)?.let { out.add(it, Why.BUTTON, usefulName(el.text())); }
            if (value.length < 2000 && ' ' !in value.trim() && '"' !in value && '{' !in value) {
                val ext = urlExtension(value)
                if (ext in Ext.MEDIA) out.add(value, Why.MEDIA, usefulName(el.attr("title")))
                else if (ext in Ext.FILE && ext !in Ext.QUIET) out.add(value, Why.LINK, usefulName(el.text()))
                else if (key == "data-href" && looksLikeButton(el, value, el.text())) out.add(value, Why.BUTTON, usefulName(el.text()))
            } else code(value, out)
        }

        // Pictures. The full-size one if there are several.
        for (img in doc.select("img, picture source, amp-img, [data-bg], [data-background-image]")) {
            val w = img.attr("width").trimEnd('p', 'x').toIntOrNull()
            val h = img.attr("height").trimEnd('p', 'x').toIntOrNull()
            if ((w != null && w < 90) || (h != null && h < 90)) continue
            val set = listOf("srcset", "data-srcset", "data-lazy-srcset").firstNotNullOfOrNull { k -> img.attr(k).takeIf { it.isNotBlank() } }
            val link = set?.let(::largest)
                ?: listOf("data-original", "data-full", "data-large-file", "data-src", "data-lazy-src", "data-lazy", "data-bg", "data-background-image", "src")
                    .firstNotNullOfOrNull { k -> img.attr(k).takeIf { it.isNotBlank() && !it.startsWith("data:") } } ?: continue
            if (ICON.containsMatchIn(link.substringBefore('?')) || urlExtension(link) in Ext.PAGE) continue
            // A small picture that opens the big one: the big one is already in the list.
            if (img.parents().firstOrNull { it.normalName() == "a" }?.let { urlExtension(it.attr("href")) in Ext.IMAGE } == true) continue
            out.add(link, Why.IMAGE, img.attr("alt").takeIf { it.length in 3..80 }, "image/*")
        }

        // Links inside the page's code.
        for (s in doc.select("script")) if (!s.attr("type").contains("ld+json")) code(s.data(), out)
        for (n in doc.select("noscript")) if (n.childNodeSize() > 0) code(n.data() + n.html(), out)
        Regex("magnet:\\?xt=urn:bt[im]h:[^\\s\"'<>]+").findAll(doc.text()).forEach { out.add(it.value, Why.LINK) }

        for (f in doc.select("iframe, frame, include-fragment[src], turbo-frame[src]")) {
            val link = listOf("src", "data-src", "data-lazy-src", "data-litespeed-src").firstNotNullOfOrNull { f.attr(it).takeIf { v -> v.isNotBlank() && !v.startsWith("about:") } }
            if (link != null) resolveUrl(base, link)?.let { frames += it }
            f.attr("srcdoc").takeIf { it.length > 10 }?.let { inner -> html(Jsoup.parse(inner, base), page).candidates.forEach { c -> out.all.putIfAbsent(c.url, c) } }
        }
        // Small stand-ins that only load YouTube's player when tapped.
        for (el in doc.select("lite-youtube, [data-youtube-id], [data-youtube], [data-ytid], .rll-youtube-player[data-id]")) {
            val id = listOf("videoid", "data-youtube-id", "data-youtube", "data-ytid", "data-id").firstNotNullOfOrNull { k -> el.attr(k).ifBlank { null } } ?: continue
            YouTube.videoId(if ("://" in id) id else YouTube.watch(id))?.let { videos += it }
        }
        val pages = frames.filter { f ->
            YouTube.videoId(f)?.let { videos += it }
            f.startsWith("http") && f != page && !YouTube.isYouTube(f) && ADS.none { hostOf(f).endsWith(it) } && urlExtension(f) !in Ext.IMAGE
        }

        val refresh = doc.select("meta[http-equiv]").firstOrNull { it.attr("http-equiv").equals("refresh", true) }?.attr("content")
            ?.let { Regex("^\\s*(\\d+)[^;,]*[;,]\\s*(?:url\\s*=\\s*)?['\"]?([^'\"]+)", RegexOption.IGNORE_CASE).find(it) }
            ?.takeIf { (it.groupValues[1].toIntOrNull() ?: 99) <= 15 }?.let { resolveUrl(base, it.groupValues[2]) }?.takeIf { it != page }
        val list = out.all.values.filter { c -> !(Direct.isStreamPiece(c.url) && c.why != Why.LINK) }
        val cover = meta("og:image:secure_url", "og:image", "twitter:image")?.let { resolveUrl(base, it) }?.takeIf { it.startsWith("http") && !ICON.containsMatchIn(it.substringBefore('?')) }
        return PageScan(title, list, pages, refresh, videos.toList(), cover)
    }

    /** A podcast or other feed: its episodes. */
    private fun feed(doc: Document, page: String): PageScan {
        val out = Found(page, page)
        fun Element.child(tag: String) = children().firstOrNull { it.normalName() == tag }
        val channel = doc.selectFirst("channel, feed")
        val cover = channel?.child("itunes:image")?.attr("href")?.ifBlank { null } ?: channel?.child("image")?.child("url")?.text()?.ifBlank { null } ?: channel?.child("logo")?.text()?.ifBlank { null }
        for (item in doc.select("item, entry")) {
            val name = item.child("title")?.text()
            val shown = item.children().firstOrNull { it.normalName() == "itunes:image" || it.normalName() == "media:thumbnail" }?.let { it.attr("href").ifBlank { it.attr("url") } }?.ifBlank { null } ?: cover
            for (e in item.select("enclosure[url]")) out.add(e.attr("url"), Why.MEDIA, name, e.attr("type").ifBlank { null }, shown)
            for (e in item.select("link[rel=enclosure]")) out.add(e.attr("href"), Why.MEDIA, name, e.attr("type").ifBlank { null })
            for (e in item.getElementsByTag("media:content")) out.add(e.attr("url"), if (e.attr("type").startsWith("image") || e.attr("medium") == "image") Why.IMAGE else Why.MEDIA, name, e.attr("type").ifBlank { null })
            for (e in item.select("link, guid, torrent|magnetURI")) e.text().trim().let { t -> if (t.startsWith("magnet:") || Ext.known(urlExtension(t)) && t.startsWith("http")) out.add(t, Why.LINK, name) }
        }
        val title = (doc.selectFirst("channel > title") ?: doc.selectFirst("feed > title"))?.text().orEmpty()
        return PageScan(title, out.all.values.toList(), emptyList(), null)
    }

    /** Finds links to media and files inside JavaScript or JSON. */
    private fun code(raw: String, out: Found) {
        if (raw.length < 8 || raw.length > 6_000_000) return
        val text = unescape(raw)
        for (m in CODE_LINK.findAll(text)) {
            val link = m.value.trimEnd('.', ',', ')', ';', '\\')
            val ext = urlExtension(link)
            when {
                Direct.isStreamPiece(link) -> Unit
                ext in Ext.MEDIA -> out.add(link, Why.SCRIPT)
                ext in Ext.FILE && ext !in Ext.QUIET -> out.add(link, Why.SCRIPT)
            }
        }
        // Without the site's name in front: "/videos/one.mp4". Only when it's a whole quoted text.
        for (m in CODE_PATH.findAll(text)) {
            val link = m.groupValues[1]
            if (!link.startsWith("http") && !Direct.isStreamPiece(link) && '*' !in link) out.add(link, Why.SCRIPT)
        }
        for (m in Regex("magnet:\\?xt=urn:bt[im]h:[^\\s\"'<>\\\\]+").findAll(text)) out.add(m.value, Why.SCRIPT)
    }

    private val CODE_LINK = Regex("(?:https?:)?//[A-Za-z0-9\\-]{1,63}(?:\\.[A-Za-z0-9\\-]{1,63}){1,10}(?::\\d+)?/[^\\s\"'<>`|\\{\\}\\^]+")
    private val CODE_PATH = Regex("[\"'`]([\\w./%~@+&=\\-]{1,600}\\.(?:${(Ext.MEDIA - "mid").joinToString("|")})(?:\\?[^\"'`\\s<>]*)?)[\"'`]", RegexOption.IGNORE_CASE)

    /** `https:\/\/a.b\u002Fc&amp;d` the way it was meant. */
    internal fun unescape(s: String): String {
        if ('\\' !in s && '&' !in s && "%3A%2F%2F" !in s) return s
        var t = s
        if ('\\' in t) {
            fun plain(code: String) = code.toInt(16).toChar().let { if (it == '"' || it < ' ') " " else it.toString() }
            t = Regex("\\\\+u([0-9a-fA-F]{4})").replace(t) { m -> plain(m.groupValues[1]) }
            t = Regex("\\\\+x([0-9a-fA-F]{2})").replace(t) { m -> plain(m.groupValues[1]) }
            t = t.replace(Regex("\\\\+/"), "/").replace(Regex("\\\\+\""), "\"")
        }
        return t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#x2F;", "/").replace("&#47;", "/")
    }

    private fun title(doc: Document, social: String?): String {
        val t = social ?: doc.selectFirst("title")?.text().orEmpty().ifBlank { doc.selectFirst("h1")?.text().orEmpty() }
        val site = doc.selectFirst("meta[property=og:site_name]")?.attr("content").orEmpty()
        val clean = t.replace(Regex("\\s+"), " ").trim().removeSuffix(" on Vimeo")
        return if (site.length > 2) clean.replace(Regex("\\s*[|\\-–—·:]\\s*" + Regex.escape(site) + "$", RegexOption.IGNORE_CASE), "").ifBlank { clean } else clean
    }

    /** "big.jpg 1200w, small.jpg 300w" → big.jpg */
    private fun largest(srcset: String): String? = Regex("(\\S+)(?:\\s+([\\d.]+)[wx])?\\s*(?:,\\s+|,(?=https?:|/)|$)").findAll(srcset.trim())
        .map { it.groupValues[1].trimEnd(',') to (it.groupValues[2].toDoubleOrNull() ?: 1.0) }.filter { !it.first.startsWith("data:") }.maxByOrNull { it.second }?.first

    /** A file named in the link's question part: "get.php?file=setup.zip". */
    private fun queryFile(link: String): String? = Regex("[?&](?:file|filename|f|name|path|src|url|dl|download)=([^&#]+)").findAll(link).firstNotNullOfOrNull { m ->
        val v = runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull() ?: return@firstNotNullOfOrNull null
        v.substringBefore('?').substringAfterLast('/').takeIf { Ext.known(it.substringAfterLast('.', "").lowercase()) }
    }

    private val DOWNLOAD = Regex("(?i)(^|[^a-z])(download|direct link|get file|save file|telecharger|télécharger|descargar|baixar|herunterladen|scarica|скачать|ダウンロード|下载|下載|다운로드)([^a-z]|$)")
    private val NOT_FILES = Regex("(?i)(app[- ]?store|play\\.google\\.com|apps\\.apple\\.com|/(help|support|faq|about|login|signin|register|blog|news|pricing|terms|privacy)(/|$|\\?))")

    private fun looksLikeButton(a: Element, link: String, text: String): Boolean {
        if (link.startsWith("#") || link.startsWith("javascript:") || NOT_FILES.containsMatchIn(link)) return false
        if (text.length in 1..80 && DOWNLOAD.containsMatchIn(text)) return true
        if (Regex("(?i)(^|[-_ ])(download|dl)([-_ ]|btn|button|link|$)").containsMatchIn(a.id() + " " + a.className())) return true
        return Regex("(?i)(/(download|dl|getfile|get_file|attachment|attachments)(/|\\.php|\\?|$)|[?&](download|dl|export)=)").containsMatchIn(link)
    }

    /** The plain list of files a web server shows for a folder. */
    private fun isListing(doc: Document) = doc.title().let { it.startsWith("Index of", true) || it.startsWith("Directory listing", true) }

    private val DULL = Regex("(?i)^(\\W|download|here|click|this|file|link|direct|free|now|get|save|mirror|open|view|watch|play|original|full|size|the|a|for|[\\d.,]+ ?[kmgt]i?b?)*+$")

    /** The text of a link if it says more than "Download". */
    internal fun usefulName(text: String?): String? = text?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.length in 3..120 && !DULL.matches(it) }

    private val ICON = Regex("(?i)(favicon|sprite|spacer|pixel|blank|loading|spinner|placeholder|avatar|emoji|/icons?/|[-_/]icon[-_.]|badge|gravatar|1x1|captcha|tracking)")
    private val NEVER = setOf("https://", "http://")

    /** Adverts, comments, captchas and social buttons shown inside pages. */
    internal val ADS = listOf(
        "doubleclick.net", "googlesyndication.com", "googletagmanager.com", "google-analytics.com", "googletagservices.com", "adservice.google.com",
        "recaptcha.net", "hcaptcha.com", "challenges.cloudflare.com", "facebook.com", "platform.twitter.com", "disqus.com", "addthis.com", "sharethis.com",
        "accounts.google.com", "amazon-adsystem.com", "adnxs.com", "criteo.com", "taboola.com", "outbrain.com", "exoclick.com", "popads.net",
        "juicyads.com", "propellerads.com", "adsterra.com", "scorecardresearch.com", "hotjar.com", "cookiebot.com", "onetrust.com", "stripe.com", "paypal.com",
    )
}
