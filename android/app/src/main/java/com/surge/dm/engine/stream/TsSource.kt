package com.surge.dm.engine.stream

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/** Takes H.264 picture and AAC sound out of an MPEG transport stream, the classic format of HLS pieces. */
internal class TsSource(file: File) : SampleSource {
    private val input = file.inputStream()
    private val buf = ByteArray(PACKET * 4096)
    private var pos = 0
    private var end = 0
    private var eof = false
    private var read = 0L
    /** The last packet was followed by another one. */
    private var steady = false
    override val position: Long get() = read - (end - pos)

    private val ready = ArrayDeque<Sample>()
    private var programPid = -1
    private var videoPid = -1
    private var audioPid = -1

    private val videoClock = Clock(SECOND)
    private val audioClock = Clock(SECOND)
    private val picture = Pes()
    private val sound = Pes()
    private val aac = AacFrames()
    private var video: Track? = null
    private var entry = 0
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var setsChanged = false
    private var lastDts = 0L
    private var step = 3003L

    /** Bytes of one frame (or a few sound frames), spread over many packets, with their time stamps. */
    private class Pes { val data = Bytes(); var pts = -1L; var dts = -1L; var open = false }
    private class Bytes : ByteArrayOutputStream(256 * 1024) { val array: ByteArray get() = buf; val size: Int get() = count }

    override fun next(): Sample? {
        while (ready.isEmpty()) {
            if (!packet()) {
                if (picture.open) { emitPicture(); picture.open = false }
                if (sound.open) { emitSound(); sound.open = false }
                return ready.removeFirstOrNull()
            }
        }
        return ready.removeFirst()
    }

    override fun close() = input.close()

    private fun fill(): Boolean {
        if (eof) return false
        System.arraycopy(buf, pos, buf, 0, end - pos)
        end -= pos
        pos = 0
        while (end < buf.size) {
            val n = input.read(buf, end, buf.size - end)
            if (n < 0) { eof = true; break }
            end += n
            read += n
        }
        return end - pos >= PACKET
    }

    private fun packet(): Boolean {
        if (end - pos < PACKET * 4 && !eof) fill()
        if (end - pos < PACKET) return false
        val next = end - pos <= PACKET || buf[pos + PACKET] == SYNC
        if (buf[pos] != SYNC || !(next || steady)) {
            // Lost the rhythm (some sites hide pieces behind a fake picture header): find it again.
            val at = syncAt(buf, pos, end)
            if (at < 0) { pos = if (eof) end else max(pos, end - PACKET * 3); return !eof || end - pos >= PACKET }
            pos = at
        }
        steady = next
        val p = pos
        pos += PACKET
        val start = buf[p + 1].toInt() and 0x40 != 0
        val pid = (buf[p + 1].toInt() and 0x1f shl 8) or (buf[p + 2].toInt() and 0xff)
        val control = buf[p + 3].toInt() ushr 4 and 3
        if (buf[p + 1].toInt() and 0x80 != 0 || control and 1 == 0) return true // broken, or no content
        var at = p + 4
        if (control == 3) at += 1 + (buf[p + 4].toInt() and 0xff)
        val stop = p + PACKET
        if (at >= stop) return true
        when (pid) {
            0 -> if (start) programs(at, stop)
            programPid -> if (start) streams(at, stop)
            videoPid -> collect(picture, start, at, stop, ::emitPicture)
            audioPid -> collect(sound, start, at, stop, ::emitSound)
        }
        return true
    }

    private fun programs(from: Int, stop: Int) {
        val t = from + 1 + (buf[from].toInt() and 0xff)
        if (t + 12 > stop) return
        val sectionEnd = minOf(stop, t + 3 + section(t) - 4)
        var i = t + 8
        while (i + 4 <= sectionEnd) {
            val number = u16(i)
            if (number != 0) { programPid = u16(i + 2) and 0x1fff; return }
            i += 4
        }
    }

    private fun section(t: Int) = u16(t + 1) and 0xfff
    private fun u16(i: Int) = (buf[i].toInt() and 0xff shl 8) or (buf[i + 1].toInt() and 0xff)

    private fun streams(from: Int, stop: Int) {
        val t = from + 1 + (buf[from].toInt() and 0xff)
        if (t + 12 > stop || buf[t].toInt() != 2) return
        val sectionEnd = minOf(stop, t + 3 + section(t) - 4)
        var i = t + 12 + (u16(t + 10) and 0xfff)
        var v = -1
        var a = -1
        while (i + 5 <= sectionEnd) {
            val pid = u16(i + 1) and 0x1fff
            when (val type = buf[i].toInt() and 0xff) {
                0x1b -> if (v < 0) v = pid
                0x0f -> if (a < 0) a = pid
                0x01, 0x02, 0x10, 0x24, 0x33 -> throw CantRepackException("Video type $type")
                0x03, 0x04, 0x11, 0x81, 0x87 -> throw CantRepackException("Sound type $type")
                0xdb, 0xcf, 0xc1, 0xc2 -> throw ProtectedStreamException()
            }
            i += 5 + (u16(i + 3) and 0xfff)
        }
        // A new part of the stream (after an advert) may number its tracks differently.
        if (v >= 0) videoPid = v
        if (a >= 0) audioPid = a
    }

    private fun collect(pes: Pes, start: Boolean, from: Int, stop: Int, emit: () -> Unit) {
        if (!start) { if (pes.open) pes.data.write(buf, from, stop - from); return }
        if (from + 9 > stop || buf[from].toInt() != 0 || buf[from + 1].toInt() != 0 || buf[from + 2].toInt() != 1) return
        val flags = buf[from + 7].toInt() ushr 6 and 3
        val body = from + 9 + (buf[from + 8].toInt() and 0xff)
        if (flags != 0 || !pes.open) {
            if (pes.open) emit()
            pes.data.reset()
            pes.open = flags != 0
            if (flags != 0) {
                pes.pts = stamp(from + 9)
                pes.dts = if (flags == 3) stamp(from + 14) else pes.pts
            }
        }
        if (pes.open && body < stop) pes.data.write(buf, body, stop - body)
    }

    private fun stamp(i: Int): Long =
        (buf[i].toLong() and 0x0e shl 29) or (buf[i + 1].toLong() and 0xff shl 22) or (buf[i + 2].toLong() and 0xfe shl 14) or
            (buf[i + 3].toLong() and 0xff shl 7) or (buf[i + 4].toLong() and 0xfe ushr 1)

    private fun emitSound() {
        val at = audioClock.map(sound.pts, 1920, videoClock.takeIf { videoPid >= 0 })
        aac.feed(sound.data.array, 0, sound.data.size, at / SECOND.toDouble()) { ready += it }
    }

    /** Turns one packet of picture data into frames: start codes become lengths, and the format headers move to the file's index. */
    private fun emitPicture() {
        val d = picture.data.array
        val n = picture.data.size
        class Frame { val out = ByteArrayOutputStream(n + 64); var key = false; var slices = false }
        val frames = ArrayList<Frame>()
        var frame = Frame()
        var i = startCode(d, 0, n)
        while (i < n) {
            val next = startCode(d, i, n)
            var stop = if (next < n) next - 3 else n
            while (stop > i && d[stop - 1].toInt() == 0) stop-- // padding, or the first zero of a 4-byte start code
            if (stop > i) {
                when (val type = d[i].toInt() and 0x1f) {
                    9 -> if (frame.slices) { frames += frame; frame = Frame() }
                    7 -> d.copyOfRange(i, stop).let { if (!it.contentEquals(sps)) { sps = it; setsChanged = true } }
                    8 -> d.copyOfRange(i, stop).let { if (!it.contentEquals(pps)) { pps = it; setsChanged = true } }
                    10, 11, 12 -> Unit
                    else -> {
                        if (type == 5 || (type == 6 && i + 1 < stop && d[i + 1].toInt() == 6)) frame.key = true
                        if (type in 1..5) frame.slices = true
                        val length = stop - i
                        frame.out.write(length ushr 24); frame.out.write(length ushr 16); frame.out.write(length ushr 8); frame.out.write(length)
                        frame.out.write(d, i, length)
                    }
                }
            }
            i = next
        }
        if (frame.slices) frames += frame
        if (frames.isEmpty()) return
        val s = sps ?: return // can't be shown before the first format header
        val p = pps ?: return
        val track = video ?: Track(true, SECOND.toInt()).also { video = it }
        if (setsChanged || track.entries.isEmpty()) {
            setsChanged = false
            entry = track.entry(avc1(s, p, track))
        }
        val shift = (picture.pts - picture.dts).let { if (it < 0) it + (1L shl 33) else it }.coerceIn(0, 10 * SECOND)
        val dts = videoClock.map(picture.dts, step, audioClock.takeIf { audioPid >= 0 })
        if (track.count > 0 && dts - lastDts in 300..SECOND) step = dts - lastDts
        lastDts = dts
        frames.forEachIndexed { k, f ->
            val bytes = f.out.toByteArray()
            ready += Sample(track, bytes, 0, bytes.size, dts + k * step / frames.size, shift.toInt(), f.key, entry)
        }
    }

    /** Index just after the next 00 00 01, or [n]. */
    private fun startCode(d: ByteArray, from: Int, n: Int): Int {
        var i = from
        while (i + 2 < n) {
            val c = d[i + 2].toInt()
            when {
                c > 1 || c < 0 -> i += 3
                c == 1 && d[i].toInt() == 0 && d[i + 1].toInt() == 0 -> return i + 3
                else -> i++
            }
        }
        return n
    }

    private fun avc1(sps: ByteArray, pps: ByteArray, track: Track): ByteArray {
        val info = Sps(sps)
        if (track.width == 0) { track.width = info.width; track.height = info.height }
        return box("avc1") {
            repeat(6) { u8(0) }; u16(1); u64(0); u64(0); u16(info.width); u16(info.height)
            u32(0x480000); u32(0x480000); u32(0); u16(1); repeat(32) { u8(0) }; u16(0x18); u16(0xffff)
            box("avcC") {
                u8(1); u8(sps[1].toInt()); u8(sps[2].toInt()); u8(sps[3].toInt()); u8(0xff)
                u8(0xe1); u16(sps.size); raw(sps); u8(1); u16(pps.size); raw(pps)
                if (info.high) { u8(0xfc or info.chroma); u8(0xf8 or info.lumaDepth); u8(0xf8 or info.chromaDepth); u8(0) }
            }
        }
    }

    /** Picture size and color format from the H.264 sequence header. */
    private class Sps(nal: ByteArray) {
        private val d = ByteArrayOutputStream().apply {
            var zeros = 0
            for (b in nal) {
                if (zeros >= 2 && b.toInt() == 3) { zeros = 0; continue }
                zeros = if (b.toInt() == 0) zeros + 1 else 0
                write(b.toInt())
            }
        }.toByteArray()
        private var bit = 32
        var chroma = 1; var lumaDepth = 0; var chromaDepth = 0
        val high: Boolean
        val width: Int
        val height: Int

        private fun u(n: Int): Int { var v = 0; repeat(n) { v = v shl 1 or (if (bit / 8 < d.size) d[bit / 8].toInt() ushr (7 - bit % 8) and 1 else 0); bit++ }; return v }
        private fun ue(): Int { var z = 0; while (u(1) == 0 && z < 31) z++; return (1 shl z) - 1 + u(z) }
        private fun se(): Int { val k = ue(); return if (k and 1 == 1) (k + 1) / 2 else -k / 2 }

        init {
            val profile = d[1].toInt() and 0xff
            high = profile in setOf(100, 110, 122, 144)
            ue()
            var planes = 0
            if (profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
                chroma = ue()
                if (chroma == 3) planes = u(1)
                lumaDepth = ue(); chromaDepth = ue(); u(1)
                if (u(1) == 1) repeat(if (chroma == 3) 12 else 8) { i ->
                    if (u(1) == 1) {
                        var last = 8
                        var next = 8
                        repeat(if (i < 6) 16 else 64) { if (next != 0) next = (last + se() + 256) % 256; if (next != 0) last = next }
                    }
                }
            }
            ue()
            when (ue()) { 0 -> ue(); 1 -> { u(1); se(); se(); repeat(ue().coerceAtMost(255)) { se() } } }
            ue(); u(1)
            val mbs = ue() + 1
            val units = ue() + 1
            val frameOnly = u(1)
            if (frameOnly == 0) u(1)
            u(1)
            var l = 0; var r = 0; var t = 0; var b = 0
            if (u(1) == 1) { l = ue(); r = ue(); t = ue(); b = ue() }
            val type = if (planes == 1) 0 else chroma
            val cx = if (type == 1 || type == 2) 2 else 1
            val cy = (if (type == 1) 2 else 1) * (2 - frameOnly)
            width = mbs * 16 - cx * (l + r)
            height = (2 - frameOnly) * units * 16 - cy * (t + b)
        }
    }

    companion object {
        const val PACKET = 188
        const val SECOND = 90_000L
        const val SYNC: Byte = 0x47

        /** Where transport packets start in [from, end): three sync marks in a row, or fewer right at the end. -1 if nowhere. */
        fun syncAt(b: ByteArray, from: Int, end: Int): Int {
            for (i in from until end) {
                if (b[i] != SYNC || i + PACKET >= end) continue
                if (b[i + PACKET] == SYNC && (i + 2 * PACKET >= end || b[i + 2 * PACKET] == SYNC)) return i
            }
            return -1
        }
    }
}
