package com.surge.dm.engine.stream

import java.io.File
import java.io.RandomAccessFile

/** A box inside bytes held in memory. */
internal class Mp4Box(val b: ByteArray, val type: String, val from: Int, val end: Int) {
    fun u8(i: Int) = b[from + i].toInt() and 0xff
    fun u16(i: Int) = u8(i) shl 8 or u8(i + 1)
    fun i32(i: Int) = u16(i) shl 16 or u16(i + 2)
    fun u32(i: Int) = i32(i).toLong() and 0xffffffffL
    fun i64(i: Int) = u32(i) shl 32 or u32(i + 4)
    val length get() = end - from
    fun boxes(skip: Int = 0): List<Mp4Box> {
        val out = ArrayList<Mp4Box>()
        var p = from + skip
        while (p + 8 <= end) {
            var n = (b[p].toLong() and 0xff shl 24) or (b[p + 1].toLong() and 0xff shl 16) or (b[p + 2].toLong() and 0xff shl 8) or (b[p + 3].toLong() and 0xff)
            var head = 8
            if (n == 1L && p + 16 <= end) { head = 16; n = Mp4Box(b, "", p + 8, end).i64(0) }
            if (n == 0L) n = (end - p).toLong()
            if (n < head || p + n > end) break
            out += Mp4Box(b, String(b, p + 4, 4, Charsets.ISO_8859_1), p + head, (p + n).toInt())
            p += n.toInt()
        }
        return out
    }
    fun one(type: String) = boxes().firstOrNull { it.type == type }
}

/** What an MP4 says about one of its tracks before the frames come. */
internal class TrackHead(val id: Int, val video: Boolean, val scale: Int, val entries: List<ByteArray>, val stbl: Mp4Box, private val width: Int, private val height: Int, private val skip: Long) {
    fun track() = Track(video, scale).also { it.width = width; it.height = height; it.skip = skip }

    companion object {
        /** Null for anything that isn't picture or sound. */
        fun of(trak: Mp4Box): TrackHead? {
            val mdia = trak.one("mdia") ?: return null
            val kind = mdia.one("hdlr")?.let { String(it.b, it.from + 8, 4, Charsets.ISO_8859_1) }
            if (kind != "vide" && kind != "soun") return null
            val tkhd = trak.one("tkhd") ?: return null
            val mdhd = mdia.one("mdhd") ?: return null
            val scale = mdhd.i32(if (mdhd.u8(0) == 1) 20 else 12)
            val stbl = mdia.one("minf")?.one("stbl") ?: return null
            val entries = stbl.one("stsd")?.boxes(8).orEmpty()
            if (entries.isEmpty() || scale <= 0) return null
            if (entries.any { it.type == "encv" || it.type == "enca" }) throw ProtectedStreamException()
            var skip = 0L
            trak.one("edts")?.one("elst")?.let { e ->
                val v1 = e.u8(0) == 1
                val step = if (v1) 20 else 12
                for (i in 0 until e.i32(4)) {
                    if (8 + (i + 1) * step > e.length) break
                    val media = if (v1) e.i64(8 + i * step + 8) else e.i32(8 + i * step + 4).toLong()
                    if (media >= 0) { skip = media; break }
                }
            }
            val video = kind == "vide"
            return TrackHead(
                tkhd.i32(if (tkhd.u8(0) == 1) 20 else 12), video, scale, entries.map { it.b.copyOfRange(it.from - 8, it.end) }, stbl,
                if (video) tkhd.u16(tkhd.length - 8) else 0, if (video) tkhd.u16(tkhd.length - 4) else 0, skip,
            )
        }
    }
}

/** Reads an ordinary MP4 (or MOV): one table for the whole film says where every frame is. Its first picture and its first sound. */
internal class PlainSource(file: File, soundOnly: Boolean) : SampleSource {
    private val raf = RandomAccessFile(file, "r")
    private val size = raf.length()
    private val lanes = ArrayList<Lane>()
    override var position = 0L
        private set

    init {
        try {
            val moov = moov() ?: throw CantRepackException("The file has no table of its frames")
            val heads = moov.boxes().filter { it.type == "trak" }.mapNotNull(TrackHead::of)
            listOfNotNull(heads.firstOrNull { it.video }.takeIf { !soundOnly }, heads.firstOrNull { !it.video }).forEach { lanes += Lane(it) }
        } catch (e: IndexOutOfBoundsException) {
            raf.close(); throw CantRepackException("The table of frames is broken")
        } catch (e: Exception) {
            raf.close(); throw e
        }
    }

    private fun moov(): Mp4Box? {
        var at = 0L
        while (at + 8 <= size) {
            raf.seek(at)
            var length = raf.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
            var head = 8
            if (length == 1L) { length = raf.readLong(); head = 16 }
            if (length == 0L) length = size - at
            if (length < head) return null
            if (type == "moov") {
                if (at + length > size) return null
                if (length > 64 shl 20) throw CantRepackException("Header too large")
                val b = ByteArray((length - head).toInt()).also { raf.readFully(it) }
                return Mp4Box(b, type, 0, b.size)
            }
            at += length
        }
        return null
    }

    /** One track: walks through its tables frame by frame. */
    private inner class Lane(head: TrackHead) {
        val track = head.track()
        private val entries = head.entries.map { track.entry(it) }
        private val stsz = head.stbl.one("stsz") ?: throw CantRepackException("The file doesn't say how long its frames are")
        private val same = stsz.i32(4)
        private val count = stsz.i32(8)
        private val times = head.stbl.one("stts") ?: throw CantRepackException("The file has no times")
        private val shifts = head.stbl.one("ctts")
        private val stss = head.stbl.one("stss")
        private val stsc = head.stbl.one("stsc") ?: throw CantRepackException("The file has no blocks")
        private val near = head.stbl.one("stco")
        private val far = head.stbl.one("co64")
        private val chunks = (near ?: far ?: throw CantRepackException("The file has no blocks")).i32(4)

        private var k = 0
        private var chunk = -1
        private var left = 0 // frames left in this block
        private var row = 0
        private var at = 0L
        private var entry = 0
        private var timeRow = 0; private var timeLeft = 0; private var step = 0
        private var shiftRow = 0; private var shiftLeft = 0; private var shift = 0
        private var keyRow = 0
        var dts = 0L
            private set

        private var window = ByteArray(0)
        private var windowAt = -1L

        private fun length(i: Int) = if (same > 0) same else stsz.i32(12 + i * 4)

        /** Moves on to the block that holds the next frame. False after the last one. */
        private fun ready(): Boolean {
            if (k >= count) return false
            while (left == 0) {
                if (++chunk >= chunks) return false
                while (row + 1 < stsc.i32(4) && stsc.i32(8 + (row + 1) * 12) <= chunk + 1) row++
                left = stsc.i32(8 + row * 12 + 4)
                entry = entries.getOrElse(stsc.i32(8 + row * 12 + 8) - 1) { entries.first() }
                at = near?.u32(8 + chunk * 4) ?: far!!.i64(8 + chunk * 8)
            }
            return at >= 0 && at + length(k) <= size
        }
        val more: Boolean get() = ready()

        fun next(): Sample {
            val n = length(k)
            if (n < 0 || n > 64 shl 20) throw CantRepackException("Broken table of frames")
            if (windowAt < 0 || at < windowAt || at + n > windowAt + window.size) {
                // The frames of a block lie one after another: read many at once.
                var total = 0
                for (i in 0 until left) { if (k + i >= count) break; val l = length(k + i); if (i > 0 && total + l > 1 shl 20 || at + total + l > size) break; total += l }
                window = ByteArray(maxOf(total, n))
                raf.seek(at); raf.readFully(window)
                windowAt = at
            }
            while (timeLeft == 0 && timeRow < times.i32(4)) { timeLeft = times.i32(8 + timeRow * 8); step = times.i32(12 + timeRow * 8); timeRow++ }
            if (timeLeft > 0) timeLeft--
            if (shifts != null) {
                while (shiftLeft == 0 && shiftRow < shifts.i32(4)) { shiftLeft = shifts.i32(8 + shiftRow * 8); shift = shifts.i32(12 + shiftRow * 8); shiftRow++ }
                if (shiftLeft > 0) shiftLeft--
            }
            val key = if (stss == null) true else {
                while (keyRow < stss.i32(4) && stss.i32(8 + keyRow * 4) < k + 1) keyRow++
                keyRow < stss.i32(4) && stss.i32(8 + keyRow * 4) == k + 1
            }
            val s = Sample(track, window, (at - windowAt).toInt(), n, dts, shift, key, entry)
            position = maxOf(position, at + n)
            dts += step; at += n; k++; left--
            return s
        }
    }

    override fun next(): Sample? = try {
        lanes.filter { it.more }.minByOrNull { it.dts.toDouble() / it.track.scale }?.next()
    } catch (e: IndexOutOfBoundsException) {
        throw CantRepackException("The table of frames is broken")
    }

    override fun close() = raf.close()
}
