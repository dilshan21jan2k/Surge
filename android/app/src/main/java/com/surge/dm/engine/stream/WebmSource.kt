package com.surge.dm.engine.stream

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max

/**
 * Reads the picture of a WebM file. YouTube only has its big sizes (1440p, 2160p) in this form for many videos.
 * The frames are VP9, which an MP4 can hold just as well, next to the AAC sound that all phones play.
 */
internal class WebmSource(file: File) : SampleSource {
    private val raf = RandomAccessFile(file, "r")
    private val size = raf.length()
    private val buf = ByteArray(1 shl 20)
    private var bufAt = 0L
    private var bufEnd = 0L
    private var at = 0L
    override val position: Long get() = at

    /** Nanoseconds of one tick; nearly always a millisecond. */
    private var tick = 1_000_000L
    private var number = -1L
    private var track: Track? = null
    private var entry = -1
    private var width = 0
    private var height = 0
    private var colour = intArrayOf(2, 2, 2, 0) // primaries, transfer, matrix, full range: "not said"
    private var cluster = 0L
    private var last = -1L

    override fun close() = raf.close()

    private fun byte(): Int {
        if (at >= bufEnd || at < bufAt) {
            if (at >= size) throw CantRepackException("The file ends too early")
            raf.seek(at)
            val n = raf.read(buf)
            bufAt = at
            bufEnd = at + n
        }
        return buf[(at++ - bufAt).toInt()].toInt() and 0xff
    }

    private fun bytes(n: Int): ByteArray {
        val out = ByteArray(n)
        val here = (bufEnd - at).coerceIn(0, n.toLong()).toInt().takeIf { at >= bufAt } ?: 0
        System.arraycopy(buf, (at - bufAt).toInt().coerceAtLeast(0).coerceAtMost(buf.size - here), out, 0, here)
        if (here < n) { raf.seek(at + here); raf.readFully(out, here, n - here) }
        at += n
        return out
    }

    /** A number whose first byte says how long it is. With [marker] that first bit stays in (for names of elements). */
    private fun vint(marker: Boolean): Long {
        val first = byte()
        var n = 1
        var mask = 0x80
        while (n <= 8 && first and mask == 0) { n++; mask = mask shr 1 }
        if (n > 8) throw CantRepackException("Not a WebM file")
        var v = (if (marker) first else first and mask - 1).toLong()
        var ones = first and mask - 1 == mask - 1
        repeat(n - 1) { val b = byte(); if (b != 0xff) ones = false; v = v shl 8 or b.toLong() }
        return if (!marker && ones) -1 else v // all ones: "the size isn't known"
    }

    private fun number(n: Long): Long { var v = 0L; repeat(n.toInt().coerceIn(0, 8)) { v = v shl 8 or byte().toLong() }; return v }

    override fun next(): Sample? {
        while (at < size) {
            val start = at
            val id = vint(true)
            val n = vint(false)
            val end = if (n < 0) size else at + n
            if (end > size && id != SEGMENT && id != CLUSTER) return null // cut off in the middle of a frame
            when (id) {
                SEGMENT -> Unit // go inside
                CLUSTER -> cluster = 0
                INFO -> inside(end) { i, l -> if (i == TICK) tick = number(l) else skip(l) }
                TRACKS -> { inside(end) { i, l -> if (i == TRACK) track(at + l) else skip(l) }; if (number < 0) throw CantRepackException("No picture Surge knows in the WebM file") }
                TIME -> cluster = number(n)
                BLOCK_SIMPLE -> frame(end, null)?.let { return it }
                BLOCK_GROUP -> {
                    var from = -1L; var to = 0L; var refers = false
                    inside(end) { i, l -> if (i == BLOCK) { from = at; to = at + l }; if (i == REFERENCE) refers = true; skip(l) }
                    if (from >= 0) { at = from; val s = frame(to, !refers); at = end; s?.let { return it } }
                }
                else -> { if (end <= start) return null; at = end }
            }
        }
        return null
    }

    private fun skip(n: Long) { at += max(0, n) }

    private inline fun inside(end: Long, use: (Long, Long) -> Unit) {
        while (at < end) {
            val id = vint(true)
            val n = vint(false)
            if (n < 0 || at + n > end) throw CantRepackException("Broken WebM file")
            val next = at + n
            use(id, n)
            at = next
        }
    }

    private fun track(end: Long) {
        var no = 0L; var kind = 0L; var codec = ""; var w = 0; var h = 0
        var locked = false
        val c = colour.copyOf()
        inside(end) { id, n ->
            when (id) {
                0xD7L -> no = number(n)
                0x83L -> kind = number(n)
                0x86L -> codec = String(bytes(n.toInt()), Charsets.ISO_8859_1).trimEnd('\u0000')
                0x6D80L -> inside(at + n) { i, l -> if (i == 0x6240L) inside(at + l) { j, _ -> if (j == 0x5035L) locked = true } }
                0xE0L -> inside(at + n) { i, l ->
                    when (i) {
                        0xB0L -> w = number(l).toInt()
                        0xBAL -> h = number(l).toInt()
                        0x55B0L -> inside(at + l) { j, m ->
                            when (j) {
                                0x55BBL -> c[0] = number(m).toInt()
                                0x55BAL -> c[1] = number(m).toInt()
                                0x55B1L -> c[2] = number(m).toInt()
                                0x55B9L -> c[3] = if (number(m) == 2L) 1 else 0
                            }
                        }
                    }
                }
            }
        }
        if (kind != 1L || number >= 0) return
        if (locked) throw ProtectedStreamException()
        if (codec != "V_VP9") throw CantRepackException("$codec doesn't go into an MP4")
        number = no; width = w; height = h; colour = c
    }

    private fun frame(end: Long, key: Boolean?): Sample? {
        val from = vint(false)
        val shift = (byte() shl 8 or byte()).toShort()
        val flags = byte()
        if (from != number) { at = end; return null }
        if (flags and 0x06 != 0) throw CantRepackException("Frames packed together")
        val data = bytes((end - at).toInt())
        if (data.isEmpty()) return null
        val t = track ?: Track(true, SCALE).also { track = it; it.width = width; it.height = height }
        val first = key ?: (flags and 0x80 != 0)
        if (entry < 0) entry = t.entry(describe(data))
        val time = max(Math.round((cluster + shift) * (tick / 1e9) * SCALE), last + 1)
        last = time
        return Sample(t, data, 0, data.size, time, 0, first, entry)
    }

    /** The "vp09" entry of an MP4. What it needs to know stands in the first bits of the first frame. */
    private fun describe(d: ByteArray): ByteArray {
        var p = 0
        fun bit(): Int { val v = if (p / 8 < d.size) d[p / 8].toInt() shr (7 - p % 8) and 1 else 0; p++; return v }
        fun bits(n: Int): Int { var v = 0; repeat(n) { v = v shl 1 or bit() }; return v }
        bits(2)
        val profile = bit() or (bit() shl 1)
        if (profile == 3) bit()
        var depth = 8
        var chroma = 1 // 4:2:0
        if (bit() == 0 && bit() == 0) { // a normal key frame
            bits(2)
            bits(24)
            if (profile >= 2) depth = if (bit() == 1) 12 else 10
            val space = bits(3)
            if (space != 7) { bit(); if (profile == 1 || profile == 3) { val x = bit(); val y = bit(); chroma = if (x == 1 && y == 0) 2 else if (x == 0) 3 else 1 } }
            else chroma = 3
        }
        val area = width.toLong() * height
        // The smallest level whose picture size fits; players only use it to judge whether they can cope.
        val level = when { area <= 122_880 -> 20; area <= 245_760 -> 21; area <= 552_960 -> 30; area <= 983_040 -> 31; area <= 2_228_224 -> 41; area <= 8_912_896 -> 51; else -> 61 }
        return box("vp09") {
            repeat(6) { u8(0) }; u16(1); repeat(4) { u32(0) }; u16(width); u16(height)
            u32(0x480000); u32(0x480000); u32(0); u16(1); repeat(32) { u8(0) }; u16(24); u16(0xffff)
            full("vpcC", 1, 0) { u8(profile); u8(level); u8(depth shl 4 or (chroma shl 1) or colour[3]); u8(colour[0]); u8(colour[1]); u8(colour[2]); u16(0) }
        }
    }

    companion object {
        private const val SCALE = 90_000
        private const val SEGMENT = 0x18538067L
        private const val INFO = 0x1549A966L
        private const val TICK = 0x2AD7B1L
        private const val TRACKS = 0x1654AE6BL
        private const val TRACK = 0xAEL
        private const val CLUSTER = 0x1F43B675L
        private const val TIME = 0xE7L
        private const val BLOCK_SIMPLE = 0xA3L
        private const val BLOCK_GROUP = 0xA0L
        private const val BLOCK = 0xA1L
        private const val REFERENCE = 0xFBL

        fun isWebm(b: ByteArray, n: Int) = n > 4 && b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() && b[2] == 0xDF.toByte() && b[3] == 0xA3.toByte()
    }
}
