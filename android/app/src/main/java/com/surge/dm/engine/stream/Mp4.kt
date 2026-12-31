package com.surge.dm.engine.stream

import java.io.ByteArrayOutputStream
import java.io.Closeable
import com.surge.dm.engine.FatalDownloadException
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The pieces use a format Surge can't put into an MP4. They are still playable the way they came. */
class CantRepackException(message: String) : Exception(message)

/** One frame of picture or sound. Times are in the track's own time scale. */
internal class Sample(val track: Track, val data: ByteArray, val offset: Int, val length: Int, val dts: Long, val cts: Int, val key: Boolean, val entry: Int)

private class Ints { var a = IntArray(1024); var n = 0; fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }
private class Longs { var a = LongArray(256); var n = 0; fun add(v: Long) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }

/** A track of the file being written, with the tables an MP4 needs to find every frame. */
internal class Track(val video: Boolean, val scale: Int) {
    /** Sample entries ("avc1", "mp4a"…) describing the format; more than one if it changes along the way. */
    val entries = ArrayList<ByteArray>()
    var width = 0
    var height = 0
    /** Where the presentation starts inside the first samples (from the source's own edit list). */
    var skip = 0L

    private val sizes = Ints()
    private val durations = Ints()
    private val shifts = Ints()
    private val keys = Ints()
    private val chunkAt = Longs()
    private val chunkCount = Ints()
    private val chunkEntry = Ints()
    var first = -1L
        private set
    private var firstShift = 0
    private var last = 0L

    val count: Int get() = sizes.n
    val seconds: Double get() = duration() / scale.toDouble()

    fun entry(e: ByteArray): Int {
        val i = entries.indexOfFirst { it.contentEquals(e) }
        if (i >= 0) return i
        entries += e
        return entries.lastIndex
    }

    fun add(s: Sample, at: Long, newChunk: Boolean) {
        if (first < 0) { first = s.dts; firstShift = s.cts }
        else durations.add((s.dts - last).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        last = max(last, s.dts)
        sizes.add(s.length)
        shifts.add(s.cts)
        if (s.key) keys.add(sizes.n)
        if (newChunk || chunkAt.n == 0 || chunkEntry.a[chunkEntry.n - 1] != s.entry) {
            chunkAt.add(at); chunkCount.add(1); chunkEntry.add(s.entry)
        } else chunkCount.a[chunkCount.n - 1]++
    }

    /** The last frame lasts as long as the one before it. */
    fun finish() {
        if (sizes.n > durations.n) durations.add(if (durations.n > 0) durations.a[durations.n - 1] else scale / 25)
    }

    private fun duration(): Long { var t = 0L; for (i in 0 until durations.n) t += durations.a[i]; return t }

    /** When this track starts to play, in seconds on the shared clock. */
    val start: Double get() = (max(first + firstShift, skip) - skip) / scale.toDouble()

    fun trak(id: Int, begin: Double): ByteArray {
        val mediaDuration = duration()
        val lead = max(firstShift.toLong(), skip - first).coerceAtLeast(0)
        val delay = Math.round((start - begin) * MOVIE_SCALE)
        // Frames that wait for a later one (B-frames) also end that much later, so only what is really skipped is taken off.
        val shown = (mediaDuration - max(0, lead - firstShift)).coerceAtLeast(1) * MOVIE_SCALE / scale
        return box("trak") {
            full("tkhd", 1, 7) {
                u64(0); u64(0); u32(id); u32(0); u64(delay + shown); u64(0); u16(0); u16(0)
                u16(if (video) 0 else 0x0100); u16(0); matrix(); u32(width shl 16); u32(height shl 16)
            }
            box("edts") {
                full("elst", 1, 0) {
                    u32(if (delay > 0) 2 else 1)
                    if (delay > 0) { u64(delay); u64(-1); u32(0x10000) }
                    u64(shown); u64(lead); u32(0x10000)
                }
            }
            box("mdia") {
                full("mdhd", 1, 0) { u64(0); u64(0); u32(scale); u64(mediaDuration); u16(0x55c4); u16(0) }
                full("hdlr", 0, 0) { u32(0); str(if (video) "vide" else "soun"); u32(0); u32(0); u32(0); str(if (video) "VideoHandler" else "SoundHandler"); u8(0) }
                box("minf") {
                    if (video) full("vmhd", 0, 1) { u64(0) } else full("smhd", 0, 0) { u32(0) }
                    box("dinf") { full("dref", 0, 0) { u32(1); full("url ", 0, 1) { } } }
                    box("stbl") {
                        full("stsd", 0, 0) { u32(entries.size); entries.forEach { raw(it) } }
                        full("stts", 0, 0) { runs(durations) }
                        if ((0 until shifts.n).any { shifts.a[it] != 0 }) full("ctts", 1, 0) { runs(shifts) }
                        if (video) full("stss", 0, 0) { u32(max(1, keys.n)); if (keys.n == 0) u32(1) else for (i in 0 until keys.n) u32(keys.a[i]) }
                        full("stsz", 0, 0) { u32(0); u32(sizes.n); for (i in 0 until sizes.n) u32(sizes.a[i]) }
                        full("stsc", 0, 0) {
                            val at = (0 until chunkCount.n).filter { it == 0 || chunkCount.a[it] != chunkCount.a[it - 1] || chunkEntry.a[it] != chunkEntry.a[it - 1] }
                            u32(at.size)
                            at.forEach { u32(it + 1); u32(chunkCount.a[it]); u32(chunkEntry.a[it] + 1) }
                        }
                        if (chunkAt.n > 0 && chunkAt.a[chunkAt.n - 1] > 0xffffffffL) full("co64", 0, 0) { u32(chunkAt.n); for (i in 0 until chunkAt.n) u64(chunkAt.a[i]) }
                        else full("stco", 0, 0) { u32(chunkAt.n); for (i in 0 until chunkAt.n) u32(chunkAt.a[i].toInt()) }
                    }
                }
            }
        }
    }

    private fun Out.runs(v: Ints) {
        val at = (0 until v.n).filter { it == 0 || v.a[it] != v.a[it - 1] }
        u32(at.size)
        at.forEachIndexed { i, from -> u32((at.getOrNull(i + 1) ?: v.n) - from); u32(v.a[from]) }
    }
}

private const val MOVIE_SCALE = 90_000L

/** Builds boxes, the building blocks of an MP4 file. */
internal class Out {
    private val b = ByteArrayOutputStream()
    fun u8(v: Int) = b.write(v)
    fun u16(v: Int) { u8(v ushr 8); u8(v) }
    fun u24(v: Int) { u8(v ushr 16); u16(v) }
    fun u32(v: Int) { u16(v ushr 16); u16(v) }
    fun u64(v: Long) { u32((v ushr 32).toInt()); u32(v.toInt()) }
    fun str(s: String) = b.write(s.toByteArray(Charsets.ISO_8859_1))
    fun raw(a: ByteArray) = b.write(a)
    fun matrix() { u32(0x10000); u32(0); u32(0); u32(0); u32(0x10000); u32(0); u32(0); u32(0); u32(0x40000000) }
    fun box(type: String, fill: Out.() -> Unit) = raw(com.surge.dm.engine.stream.box(type, fill))
    fun full(type: String, version: Int, flags: Int, fill: Out.() -> Unit) = box(type) { u8(version); u24(flags); fill() }
    fun bytes(): ByteArray = b.toByteArray()
}

internal fun box(type: String, fill: Out.() -> Unit): ByteArray {
    val body = Out().apply(fill).bytes()
    return Out().apply { u32(body.size + 8); str(type); raw(body) }.bytes()
}

/** Frames read one after another from a joined stream. */
internal interface SampleSource : Closeable {
    fun next(): Sample?
    /** How far into the source file reading is. */
    val position: Long
}

object Mp4 {
    /** What a joined file holds, judged by its first bytes. */
    enum class Format { TS, MP4, AAC, MP3, WEBM, UNKNOWN }

    fun sniff(file: File): Format = file.inputStream().use { input ->
        val b = ByteArray(16 * 1024)
        var n = 0
        while (n < b.size) { val r = input.read(b, n, b.size - n); if (r < 0) break; n += r }
        sniff(b, n)
    }

    private fun sniff(b: ByteArray, n: Int): Format {
        if (n < 12) return Format.UNKNOWN
        if (WebmSource.isWebm(b, n)) return Format.WEBM
        val type = String(b, 4, 4, Charsets.ISO_8859_1)
        if (type in setOf("ftyp", "styp", "moov", "moof", "sidx", "emsg", "free")) return Format.MP4
        if (TsSource.syncAt(b, 0, n) in 0..(n - 188)) return Format.TS
        var p = skipId3(b, 0, n)
        // Sound pieces can start with a tag longer than what was read; its type tells enough.
        if (p >= n - 2) p = 0
        if (b[p].toInt() and 0xff == 0xff && b[p + 1].toInt() and 0xf6 == 0xf0) return Format.AAC
        if (b[p].toInt() and 0xff == 0xff && b[p + 1].toInt() and 0xe0 == 0xe0) return Format.MP3
        return Format.UNKNOWN
    }

    internal fun skipId3(b: ByteArray, from: Int, end: Int): Int {
        var p = from
        while (p + 10 <= end && b[p] == 'I'.code.toByte() && b[p + 1] == 'D'.code.toByte() && b[p + 2] == '3'.code.toByte()) {
            p += 10 + ((b[p + 6].toInt() and 0x7f) shl 21 or ((b[p + 7].toInt() and 0x7f) shl 14) or ((b[p + 8].toInt() and 0x7f) shl 7) or (b[p + 9].toInt() and 0x7f))
        }
        return p
    }

    private fun source(file: File, soundOnly: Boolean): SampleSource = when (sniff(file)) {
        Format.TS -> TsSource(file)
        Format.MP4 -> if (isFragmented(file)) FragmentSource(file) else PlainSource(file, soundOnly)
        Format.AAC -> AacSource(file)
        Format.WEBM -> WebmSource(file)
        else -> throw CantRepackException("Unknown stream format")
    }

    /** Made for streaming: cut into pieces, without one table for the whole film. */
    fun isFragmented(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { f ->
            var at = 0L
            repeat(40) {
                if (at + 8 > f.length()) return false
                f.seek(at)
                var size = f.readInt().toLong() and 0xffffffffL
                val type = ByteArray(4).also(f::readFully).toString(Charsets.ISO_8859_1)
                if (size == 1L) size = f.readLong()
                if (type == "moof" || type == "sidx" || type == "styp") return true
                if (size < 8) return false
                at += size
            }
            false
        }
    }.getOrDefault(false)

    /**
     * Writes the frames of [inputs] (one file, or separate picture and sound) into [out] as a normal MP4.
     * Nothing is re-encoded, so it is quick and the quality stays exactly the same.
     * With [soundOnly] the picture is left out. [onProgress] gets 0..1. Returns true if the file has a picture, false if it is sound only.
     */
    fun repack(inputs: List<File>, out: File, soundOnly: Boolean = false, tags: Tags? = null, onProgress: (Float) -> Unit = {}): Boolean {
        val sources = ArrayList<SampleSource>()
        try {
            inputs.forEach { sources += source(it, soundOnly) }
            return write(sources, out, inputs.sumOf { it.length() }, soundOnly, tags, onProgress)
        } finally {
            sources.forEach { runCatching { it.close() } }
        }
    }

    private fun write(sources: List<SampleSource>, out: File, total: Long, soundOnly: Boolean, tags: Tags?, onProgress: (Float) -> Unit): Boolean {
        val tracks = ArrayList<Track>()
        RandomAccessFile(out, "rw").use { raf ->
            raf.setLength(0)
            val head = box("ftyp") { str("isom"); u32(0x200); str("isom"); str("iso2"); str("avc1"); str("mp41") }
            raf.write(head)
            raf.write(Out().apply { u32(1); str("mdat"); u64(0) }.bytes()) // the real length is filled in at the end
            val buf = ByteArray(1 shl 20)
            var used = 0
            var at = head.size + 16L
            fun flush() { raf.write(buf, 0, used); used = 0 }

            val heads = sources.map { it.next() }.toTypedArray()
            var previous: Track? = null
            var chunkBytes = 0L
            var n = 0
            while (true) {
                var pick = -1
                for (i in heads.indices) {
                    val s = heads[i] ?: continue
                    val best = if (pick >= 0) heads[pick]!! else null
                    if (best == null || s.dts.toDouble() / s.track.scale < best.dts.toDouble() / best.track.scale) pick = i
                }
                if (pick < 0) break
                val s = heads[pick]!!
                if (soundOnly && s.track.video) { heads[pick] = sources[pick].next(); continue }
                if (s.track !in tracks) tracks += s.track
                val fresh = s.track !== previous || chunkBytes > 1_000_000
                if (fresh) chunkBytes = 0
                s.track.add(s, at, fresh)
                previous = s.track
                chunkBytes += s.length
                if (used + s.length > buf.size) flush()
                if (s.length > buf.size) raf.write(s.data, s.offset, s.length)
                else { System.arraycopy(s.data, s.offset, buf, used, s.length); used += s.length }
                at += s.length
                heads[pick] = sources[pick].next()
                if (++n % 2000 == 0 && total > 0) onProgress((sources.sumOf { it.position }.toFloat() / total).coerceIn(0f, 1f))
            }
            flush()
            if (tracks.isEmpty()) throw if (soundOnly) FatalDownloadException("This video has no sound.") else CantRepackException("No picture or sound found in the stream")
            tracks.forEach { it.finish() }
            tracks.sortByDescending { it.video }
            val begin = tracks.minOf { it.start }
            val length = tracks.maxOf { it.start - begin + it.seconds }
            raf.write(box("moov") {
                full("mvhd", 1, 0) {
                    u64(0); u64(0); u32(MOVIE_SCALE.toInt()); u64((length * MOVIE_SCALE).toLong()); u32(0x10000); u16(0x0100); u16(0); u64(0)
                    matrix(); repeat(6) { u32(0) }; u32(tracks.size + 1)
                }
                tracks.forEachIndexed { i, t -> raw(t.trak(i + 1, begin)) }
                tags?.let { raw(it.mp4()) }
            })
            raf.seek(head.size + 8L)
            raf.write(Out().apply { u64(at - head.size) }.bytes())
        }
        onProgress(1f)
        return tracks.any { it.video }
    }
}

/**
 * Keeps a stream's clock going forward. When the pieces jump to another clock (an advert was cut in, or the
 * 26-hour counter wrapped), the new part continues right where the old one ended.
 */
internal class Clock(private val second: Long) {
    var offset = 0L
    var raw = Long.MIN_VALUE
        private set
    private var out = 0L

    fun map(time: Long, step: Long, other: Clock?): Long {
        if (raw != Long.MIN_VALUE && (time < raw - second / 2 || time > raw + 10 * second)) {
            // Picture and sound jump together: use the same shift for both, so they stay in step.
            offset = if (other != null && other.raw != Long.MIN_VALUE && other.offset != offset && abs(other.raw - time) < 10 * second) other.offset
            else out + step - time
        }
        val mapped = time + offset
        out = if (raw == Long.MIN_VALUE) mapped else max(mapped, out + 1)
        raw = time
        return out
    }
}

/** AAC sound frames: finds them in a byte stream and describes them for the MP4. */
internal class AacFrames {
    var track: Track? = null
        private set
    private var entry = 0
    private var header = -1
    private var clock = 0L
    private var left = ByteArray(0)

    /** Takes [n] more bytes; [at] is when the first frame starting in them plays, in seconds, or null if unknown. */
    fun feed(b: ByteArray, from: Int, n: Int, at: Double?, out: (Sample) -> Unit) {
        val data = if (left.isEmpty()) b.copyOfRange(from, from + n) else left + b.copyOfRange(from, from + n)
        // The time belongs to the first frame that starts in the new bytes, after the rest of the one before.
        val carried = left.size
        var timed = at == null
        var p = 0
        while (p + 7 <= data.size) {
            if (data[p] != 0xff.toByte() || data[p + 1].toInt() and 0xf6 != 0xf0) {
                val q = Mp4.skipId3(data, p, data.size)
                if (q > p) { p = min(q, data.size); continue }
                p++
                continue
            }
            val length = (data[p + 3].toInt() and 3 shl 11) or (data[p + 4].toInt() and 0xff shl 3) or (data[p + 5].toInt() and 0xff ushr 5)
            if (length < 7) { p++; continue }
            if (p + length > data.size) break
            val crc = if (data[p + 1].toInt() and 1 == 0) 2 else 0
            val id = (data[p + 2].toInt() and 0xfd shl 8) or (data[p + 3].toInt() and 0xc0)
            if (id != header) describe(data, p, id)
            val t = track!!
            if (!timed && p >= carried) {
                timed = true
                val wanted = Math.round(at!! * t.scale)
                // Small differences are rounding; bigger ones are real gaps.
                if (clock == 0L || abs(wanted - clock) > t.scale / 10) clock = max(wanted, if (t.count == 0) wanted else clock)
            }
            out(Sample(t, data, p + 7 + crc, length - 7 - crc, clock, 0, true, entry))
            clock += 1024L * ((data[p + 6].toInt() and 3) + 1)
            p += length
        }
        left = data.copyOfRange(min(p, data.size), data.size)
        if (left.size > 64 * 1024) left = ByteArray(0)
    }

    private fun describe(d: ByteArray, p: Int, id: Int) {
        header = id
        val profile = (d[p + 2].toInt() and 0xff ushr 6) + 1
        val rateIndex = d[p + 2].toInt() ushr 2 and 15
        val channels = (d[p + 2].toInt() and 1 shl 2) or (d[p + 3].toInt() and 0xff ushr 6)
        val rate = RATES.getOrNull(rateIndex) ?: throw CantRepackException("Unknown sound format")
        val t = track ?: Track(false, rate).also { track = it }
        val config = (profile shl 11) or (rateIndex shl 7) or (channels shl 3)
        entry = t.entry(box("mp4a") {
            repeat(6) { u8(0) }; u16(1); u64(0); u16(if (channels == 7) 8 else max(1, channels)); u16(16); u32(0); u16(rate and 0xffff); u16(0)
            full("esds", 0, 0) {
                u8(3); u8(25); u16(0); u8(0)
                u8(4); u8(17); u8(0x40); u8(0x15); u24(0); u32(0); u32(0)
                u8(5); u8(2); u16(config)
                u8(6); u8(1); u8(2)
            }
        })
    }

    private companion object {
        val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}

/** Plain AAC pieces (sound tracks of some HLS streams). */
internal class AacSource(file: File) : SampleSource {
    private val input = file.inputStream().buffered(256 * 1024)
    private val frames = AacFrames()
    private val ready = ArrayDeque<Sample>()
    private val buf = ByteArray(64 * 1024)
    private var start: Double? = null
    override var position = 0L
        private set

    override fun next(): Sample? {
        while (ready.isEmpty()) {
            val n = input.read(buf)
            if (n < 0) return null
            if (position == 0L) start = appleTime(buf, n) ?: 0.0
            frames.feed(buf, 0, n, if (position == 0L) start else null) { ready += it }
            position += n
        }
        return ready.removeFirst()
    }

    /** The first tag of such pieces tells their time on the picture's clock (33 bits, 90 000 a second). */
    private fun appleTime(b: ByteArray, n: Int): Double? {
        val key = "com.apple.streaming.transportStreamTimestamp\u0000".toByteArray(Charsets.ISO_8859_1)
        val end = min(n, Mp4.skipId3(b, 0, n)) - key.size - 8
        val at = (0..end).firstOrNull { i -> key.indices.all { b[i + it] == key[it] } } ?: return null
        var v = 0L
        for (i in 0 until 8) v = v shl 8 or (b[at + key.size + i].toLong() and 0xff)
        return (v and 0x1ffffffffL) / 90_000.0
    }

    override fun close() = input.close()
}
