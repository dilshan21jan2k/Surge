package com.surge.dm.engine.stream

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The stream is locked with DRM: only the site's own player can open it. */
class ProtectedStreamException : Exception("This video is protected (DRM), so it can't be saved")

data class ByteRange(val start: Long, val length: Long)

/** AES-128 key of a piece, as the playlist describes it. Without an [iv], the piece's number is used. */
data class AesKey(val url: String, val iv: ByteArray?) {
    override fun equals(other: Any?) = other is AesKey && url == other.url && iv.contentEquals(other.iv)
    override fun hashCode() = url.hashCode()
}

/** One small file of a stream: a few seconds of video, or the header ([init]) the others need. */
data class Piece(
    val url: String,
    val seconds: Double,
    val range: ByteRange? = null,
    val key: AesKey? = null,
    val seq: Long = 0,
    val init: Boolean = false,
    /** What the server expects to be asked with, if that's special. */
    val headers: Map<String, String> = emptyMap(),
)

data class MediaPlaylist(val pieces: List<Piece>, val live: Boolean, val locked: Boolean) {
    val seconds: Double get() = pieces.sumOf { it.seconds }
}

/** One choice of quality of a stream. [video] and [audio] are playlist links (HLS) or Representation ids (DASH). */
data class Quality(
    val video: String?,
    val audio: String?,
    val width: Int = 0,
    val height: Int = 0,
    val bandwidth: Long = 0,
    val fps: Double = 0.0,
) {
    val label: String
        get() = when {
            height > 0 -> "${shortSide}p" + if (fps > 32) fps.roundToInt().toString() else ""
            video == null -> "Audio only"
            bandwidth > 0 -> if (bandwidth >= 1_000_000) "%.1f Mbps".format(java.util.Locale.US, bandwidth / 1e6) else "${bandwidth / 1000} kbps"
            else -> "Original"
        }

    /** "1080p" means the short side, so an upright 1080×1920 video is 1080p too. */
    val shortSide: Int get() = if (width in 1 until height) width else height
}

/** HLS (.m3u8): the format most video sites use. */
object Hls {
    fun isPlaylist(text: String) = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("#EXTM3U")

    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    /** Every playlist a master playlist refers to. */
    fun links(text: String, base: String): List<String> = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
        .mapNotNull { l -> if (l.startsWith("#")) Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1) else l }.mapNotNull { resolveUrl(base, it) }.toList()

    /** The qualities a master playlist offers, best first. */
    fun qualities(text: String, base: String): List<Quality> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        class Sound(val group: String, val url: String?, val default: Boolean)
        val sounds = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map { attributes(it.substringAfter(':')) }
            .filter { it["TYPE"] == "AUDIO" }
            .map { Sound(it["GROUP-ID"].orEmpty(), it["URI"]?.let { u -> resolveUrl(base, u) }, it["DEFAULT"] == "YES") }
        val out = ArrayList<Quality>()
        lines.forEachIndexed { i, line ->
            if (!line.startsWith("#EXT-X-STREAM-INF:")) return@forEachIndexed
            val url = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }?.let { resolveUrl(base, it) } ?: return@forEachIndexed
            val a = attributes(line.substringAfter(':'))
            val (w, h) = a["RESOLUTION"]?.lowercase()?.split('x')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 2 } ?: listOf(0, 0)
            val group = a["AUDIO"]
            val sound = sounds.filter { it.group == group }.let { g -> g.firstOrNull { it.default } ?: g.firstOrNull() }
            val codecs = a["CODECS"].orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val soundOnly = h == 0 && codecs.isNotEmpty() && codecs.all { it.startsWith("mp4a") || it.startsWith("ac-3") || it.startsWith("ec-3") || it == "opus" }
            out += Quality(
                video = if (soundOnly) null else url,
                // A sound entry without its own link means the sound is already inside the video pieces.
                audio = if (soundOnly) url else sound?.url?.takeIf { it != url },
                width = w, height = h,
                bandwidth = (a["AVERAGE-BANDWIDTH"] ?: a["BANDWIDTH"])?.toLongOrNull() ?: 0,
                fps = a["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0,
            )
        }
        return best(out)
    }

    /** The pieces of one quality, in playing order. */
    fun media(text: String, base: String): MediaPlaylist {
        val pieces = ArrayList<Piece>()
        var seconds = 0.0
        var range: ByteRange? = null
        var lastEnd = 0L
        var key: AesKey? = null
        var locked = false
        var seq = 0L
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTINF:") -> seconds = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-BYTERANGE:") -> range = byteRange(line.substringAfter(':'), lastEnd)
                line.startsWith("#EXT-X-KEY:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val format = a["KEYFORMAT"] ?: "identity"
                    when (a["METHOD"]) {
                        "NONE", null -> key = null
                        "AES-128" -> {
                            val url = a["URI"]?.let { resolveUrl(base, it) }
                            if (format != "identity" || url == null) locked = true
                            else key = AesKey(url, a["IV"]?.let(::hex16))
                        }
                        // SAMPLE-AES and the like are the DRM systems (FairPlay, Widevine, PlayReady).
                        else -> locked = true
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val url = a["URI"]?.let { resolveUrl(base, it) } ?: continue
                    pieces += Piece(url, 0.0, a["BYTERANGE"]?.let { byteRange(it, 0) }, key?.takeIf { it.iv != null }, seq, init = true)
                }
                line.startsWith("#") -> Unit
                else -> {
                    val url = resolveUrl(base, line)
                    if (url != null) pieces += Piece(url, seconds, range, key, seq)
                    range?.let { lastEnd = it.start + it.length }
                    seq++
                    seconds = 0.0
                    range = null
                }
            }
        }
        // Some sites forget the end mark on finished videos: ten minutes or more of pieces is worth saving as it is.
        val open = !text.contains("#EXT-X-ENDLIST") && !text.contains("PLAYLIST-TYPE:VOD")
        return MediaPlaylist(pieces, live = open && pieces.sumOf { it.seconds } < 600, locked = locked)
    }

    private fun byteRange(value: String, next: Long): ByteRange? {
        val v = value.trim()
        val length = v.substringBefore('@').toLongOrNull() ?: return null
        return ByteRange(v.substringAfter('@', "").toLongOrNull() ?: next, length)
    }

    /** `BANDWIDTH=1280000,CODECS="avc1.4d,mp4a.40.2"` */
    internal fun attributes(s: String): Map<String, String> =
        Regex("([A-Za-z0-9\\-]+)\\s*=\\s*(\"[^\"]*\"|[^,]*)").findAll(s)
            .associate { it.groupValues[1].uppercase() to it.groupValues[2].trim().removeSurrounding("\"") }

    private fun hex16(s: String): ByteArray? {
        val h = s.removePrefix("0x").removePrefix("0X").padStart(32, '0')
        return runCatching { ByteArray(16) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
    }
}

/** MPEG-DASH (.mpd): picture and sound come as separate files. */
class Dash(text: String, private val base: String) {
    private val mpd: Element = Jsoup.parse(text, base, Parser.xmlParser()).children().firstOrNull { it.name() == "MPD" }
        ?: throw IllegalArgumentException("Not a DASH manifest")

    private fun Element.name() = tagName().substringAfterLast(':')
    private fun Element.all(tag: String) = children().filter { it.name() == tag }
    private fun Element.one(tag: String) = children().firstOrNull { it.name() == tag }
    private fun Element.opt(name: String) = attr(name).ifBlank { null }

    val live: Boolean = mpd.attr("type") == "dynamic"
    private val periods = mpd.all("Period")

    private class Rep(val period: Element, val set: Element, val el: Element)

    private fun reps(period: Element) = period.all("AdaptationSet").flatMap { set -> set.all("Representation").map { Rep(period, set, it) } }

    private fun Rep.attr(name: String) = el.opt(name) ?: set.opt(name)
    private fun Rep.mime() = (attr("mimeType") ?: attr("contentType").orEmpty()).lowercase()
    private fun Rep.locked() = el.one("ContentProtection") != null || set.one("ContentProtection") != null
    private fun Rep.id() = el.attr("id").ifBlank { "${el.attr("bandwidth")}-${el.attr("height")}" }

    private val first = periods.firstOrNull()?.let(::reps).orEmpty()

    /** Every picture or sound version is locked with DRM. */
    val locked: Boolean = first.isNotEmpty() && first.none { it.mime().startsWith("video") && !it.locked() } &&
        first.none { it.mime().startsWith("audio") && !it.locked() }

    val seconds: Double = duration(mpd.opt("mediaPresentationDuration")) ?: periods.sumOf { duration(it.opt("duration")) ?: 0.0 }

    fun qualities(): List<Quality> {
        val open = first.filter { !it.locked() }
        // Phones play MP4 sound and picture everywhere; WebM versions of the same video are left out.
        val sound = open.filter { it.mime() == "audio/mp4" }.maxByOrNull { it.el.attr("bandwidth").toLongOrNull() ?: 0 }
        val videos = open.filter { it.mime() == "video/mp4" }.map {
            val rate = it.attr("frameRate").orEmpty()
            Quality(
                video = it.id(), audio = sound?.id(),
                width = it.attr("width")?.toIntOrNull() ?: 0, height = it.attr("height")?.toIntOrNull() ?: 0,
                bandwidth = (it.el.attr("bandwidth").toLongOrNull() ?: 0) + (sound?.el?.attr("bandwidth")?.toLongOrNull() ?: 0),
                fps = rate.split('/').mapNotNull { n -> n.toDoubleOrNull() }.let { n -> if (n.size == 2 && n[1] > 0) n[0] / n[1] else n.firstOrNull() ?: 0.0 },
            )
        }
        if (videos.isNotEmpty()) return best(videos)
        return listOfNotNull(sound?.let { Quality(null, it.id(), bandwidth = it.el.attr("bandwidth").toLongOrNull() ?: 0) })
    }

    /** The pieces of one version, across all periods. A piece with no [Piece.seconds] and no range is a whole file. */
    fun pieces(id: String): List<Piece> {
        val main = first.firstOrNull { it.id() == id } ?: return emptyList()
        return periods.flatMap { p ->
            val same = reps(p)
            val rep = same.firstOrNull { it.id() == id }
                ?: same.firstOrNull { it.mime() == main.mime() && it.attr("height") == main.attr("height") }
                ?: return@flatMap emptyList()
            if (rep.locked()) throw ProtectedStreamException()
            piecesOf(rep)
        }
    }

    private fun piecesOf(rep: Rep): List<Piece> {
        var b = base
        for (level in listOf(mpd, rep.period, rep.set, rep.el)) level.one("BaseURL")?.text()?.let { b = resolveUrl(b, it) ?: b }
        val levels = listOf(rep.el, rep.set, rep.period)
        val periodSeconds = duration(rep.period.opt("duration")) ?: (seconds - (duration(rep.period.opt("start")) ?: 0.0))

        val templates = levels.mapNotNull { it.one("SegmentTemplate") }
        if (templates.isNotEmpty()) {
            fun attr(name: String) = templates.firstNotNullOfOrNull { it.opt(name) }
            val scale = attr("timescale")?.toDoubleOrNull() ?: 1.0
            val from = attr("startNumber")?.toLongOrNull() ?: 1L
            fun fill(t: String, number: Long, time: Long) = Regex("\\$(RepresentationID|Number|Time|Bandwidth)?(%0(\\d+)d)?\\$").replace(t) { m ->
                val v = when (m.groupValues[1]) {
                    "RepresentationID" -> rep.el.attr("id")
                    "Number" -> number.toString()
                    "Time" -> time.toString()
                    "Bandwidth" -> rep.el.attr("bandwidth")
                    else -> "$"
                }
                v.padStart(m.groupValues[3].toIntOrNull() ?: 0, '0')
            }
            val out = ArrayList<Piece>()
            attr("initialization")?.let { t -> resolveUrl(b, fill(t, from, 0))?.let { out += Piece(it, 0.0, init = true) } }
            val media = attr("media") ?: return out
            val timeline = templates.firstNotNullOfOrNull { it.one("SegmentTimeline") }
            var number = from
            if (timeline != null) {
                var time = 0L
                val s = timeline.all("S")
                s.forEachIndexed { i, el ->
                    el.opt("t")?.toLongOrNull()?.let { time = it }
                    val d = el.attr("d").toLongOrNull()?.takeIf { it > 0 } ?: return@forEachIndexed
                    var repeat = el.attr("r").toLongOrNull() ?: 0
                    if (repeat < 0) {
                        // "Until the next entry", or until the end of the period.
                        val end = s.getOrNull(i + 1)?.attr("t")?.toLongOrNull() ?: (periodSeconds * scale + (attr("presentationTimeOffset")?.toDoubleOrNull() ?: 0.0)).toLong()
                        repeat = ceil((end - time) / d.toDouble()).toLong() - 1
                    }
                    repeat(repeat.coerceIn(0, 200_000).toInt() + 1) {
                        resolveUrl(b, fill(media, number, time))?.let { out += Piece(it, d / scale) }
                        time += d
                        number++
                    }
                }
            } else {
                val d = attr("duration")?.toDoubleOrNull()?.takeIf { it > 0 } ?: return out
                val count = ceil(periodSeconds * scale / d - 1e-6).toLong().coerceIn(1, 200_000)
                repeat(count.toInt()) { resolveUrl(b, fill(media, number++, 0))?.let { out += Piece(it, d / scale) } }
            }
            return out
        }

        val lists = levels.mapNotNull { it.one("SegmentList") }
        if (lists.isNotEmpty()) {
            val scale = lists.firstNotNullOfOrNull { it.opt("timescale") }?.toDoubleOrNull() ?: 1.0
            val d = lists.firstNotNullOfOrNull { it.opt("duration") }?.toDoubleOrNull() ?: 0.0
            val out = ArrayList<Piece>()
            lists.firstNotNullOfOrNull { it.one("Initialization") }?.let { i ->
                (i.opt("sourceURL")?.let { resolveUrl(b, it) } ?: b).let { out += Piece(it, 0.0, range(i.opt("range")), init = true) }
            }
            lists.first { it.one("SegmentURL") != null || it === lists.last() }.all("SegmentURL").forEach { s ->
                out += Piece(s.opt("media")?.let { resolveUrl(b, it) } ?: b, d / scale, range(s.opt("mediaRange")))
            }
            return out
        }
        return listOf(Piece(b, 0.0))
    }

    private fun range(v: String?): ByteRange? {
        val (a, z) = v?.split('-')?.mapNotNull { it.trim().toLongOrNull() }?.takeIf { it.size == 2 } ?: return null
        return ByteRange(a, z - a + 1)
    }

    companion object {
        fun isManifest(text: String) = Regex("<(\\w+:)?MPD[\\s>]").containsMatchIn(text.take(4000))

        /** "PT1H2M3.5S" in seconds. */
        fun duration(v: String?): Double? {
            val m = Regex("^P(?:(\\d+)D)?(?:T(?:([\\d.]+)H)?(?:([\\d.]+)M)?(?:([\\d.]+)S)?)?$").find(v?.trim() ?: return null) ?: return null
            fun n(i: Int) = m.groupValues[i].toDoubleOrNull() ?: 0.0
            return n(1) * 86400 + n(2) * 3600 + n(3) * 60 + n(4)
        }
    }
}

/** Best quality first; versions that look the same in the list are shown once, the better one. */
private fun best(all: List<Quality>): List<Quality> =
    all.sortedWith(compareByDescending<Quality> { it.shortSide }.thenByDescending { it.fps }.thenByDescending { it.bandwidth }).distinctBy { it.label }
