package com.surge.dm.engine.stream

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max

/** Reads "fragmented" MP4: the format of newer HLS streams and of DASH, a header followed by many small parts. */
internal class FragmentSource(file: File) : SampleSource {
    private val raf = RandomAccessFile(file, "r")
    private val size = raf.length()
    private var at = 0L
    override val position: Long get() = at

    private val ready = ArrayDeque<Sample>()

    /** What the header says about a track, by its number in the source. */
    private class Info(val track: Track) {
        val entries = ArrayList<Int>()
        var duration = 0; var size = 0; var flags = 0
        var next = -1L
        val clock = Clock(track.scale.toLong())
    }
    private var tracks = HashMap<Int, Info>()
    private var video: Info? = null
    private var audio: Info? = null

    override fun next(): Sample? {
        while (ready.isEmpty()) if (!step()) return null
        return ready.removeFirst()
    }

    override fun close() = raf.close()

    private fun step(): Boolean {
        if (at + 8 > size) return false
        raf.seek(at)
        var length = raf.readInt().toLong() and 0xffffffffL
        val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
        var head = 8
        if (length == 1L) { length = raf.readLong(); head = 16 }
        if (length == 0L) length = size - at
        if (length < head || !type.all { it.code in 32..126 || it.code == 0xa9 }) return false
        val start = at
        if (type == "moov" || type == "moof") {
            if (at + length > size) return false
            if (length > 64 shl 20) throw CantRepackException("Header too large")
            val b = ByteArray((length - head).toInt()).also { raf.readFully(it) }
            val box = Mp4Box(b, type, 0, b.size)
            if (type == "moov") header(box) else fragment(box, start, start + length)
        }
        at = start + length
        return true
    }

    private fun header(moov: Mp4Box) {
        val seen = HashMap<Int, Info>()
        for (trak in moov.boxes().filter { it.type == "trak" }) {
            val head = TrackHead.of(trak) ?: continue
            if ((head.stbl.one("stsz")?.i32(8) ?: 0) > 0) throw CantRepackException("Not a fragmented file")
            // Another header later on (after an advert) goes on in the same track if the clock is the same.
            val old = if (head.video) video else audio
            if (old != null && old.track.scale != head.scale) throw CantRepackException("The stream changes its time scale")
            val info = old ?: Info(head.track()).also { if (head.video) video = it else audio = it }
            info.entries.clear()
            head.entries.forEach { info.entries += info.track.entry(it) }
            seen[head.id] = info
        }
        moov.one("mvex")?.boxes()?.filter { it.type == "trex" }?.forEach { t ->
            seen[t.i32(4)]?.apply { duration = t.i32(12); size = t.i32(16); flags = t.i32(20) }
        }
        if (seen.isNotEmpty()) tracks = seen
    }

    private class Run(val info: Info, val entry: Int, val base: Long, val offsetGiven: Boolean, val offset: Int, val n: Int) {
        val sizes = IntArray(n); val durations = IntArray(n); val shifts = IntArray(n); val keys = BooleanArray(n)
        var time = 0L
    }

    private fun fragment(moof: Mp4Box, start: Long, end: Long) {
        val runs = ArrayList<Run>()
        var absolute = false
        for (traf in moof.boxes().filter { it.type == "traf" }) {
            val parts = traf.boxes()
            if (parts.any { it.type == "senc" } && tracks.isEmpty()) throw ProtectedStreamException()
            val tfhd = parts.firstOrNull { it.type == "tfhd" } ?: continue
            val f = tfhd.i32(0)
            val info = tracks[tfhd.i32(4)] ?: tracks.values.singleOrNull() ?: continue
            var i = 8
            var base = start
            if (f and 1 != 0) { base = tfhd.i64(i); i += 8; absolute = true }
            var desc = 1
            if (f and 2 != 0) { desc = tfhd.i32(i); i += 4 }
            var duration = info.duration
            if (f and 8 != 0) { duration = tfhd.i32(i); i += 4 }
            var length = info.size
            if (f and 0x10 != 0) { length = tfhd.i32(i); i += 4 }
            var flags = info.flags
            if (f and 0x20 != 0) flags = tfhd.i32(i)
            val entry = info.entries.getOrElse(desc - 1) { info.entries.first() }
            var time = parts.firstOrNull { it.type == "tfdt" }?.let { if (it.u8(0) == 1) it.i64(4) else it.u32(4) } ?: max(0, info.next)
            for (trun in parts.filter { it.type == "trun" }) {
                val t = trun.i32(0)
                val n = trun.i32(4)
                var p = 8
                val given = t and 1 != 0
                val offset = if (given) trun.i32(p).also { p += 4 } else 0
                val firstFlags = if (t and 4 != 0) trun.i32(p).also { p += 4 } else null
                val run = Run(info, entry, base, given, offset, n)
                run.time = time
                for (k in 0 until n) {
                    run.durations[k] = if (t and 0x100 != 0) trun.i32(p).also { p += 4 } else duration
                    run.sizes[k] = if (t and 0x200 != 0) trun.i32(p).also { p += 4 } else length
                    val fl = if (t and 0x400 != 0) trun.i32(p).also { p += 4 } else if (k == 0 && firstFlags != null) firstFlags else flags
                    run.shifts[k] = if (t and 0x800 != 0) trun.i32(p).also { p += 4 } else 0
                    run.keys[k] = fl and 0x10000 == 0
                    time += run.durations[k]
                }
                info.next = time
                runs += run
            }
        }
        // Positions counted from the start of the site's own file don't fit the joined one: the first frame
        // always comes right after the header of the data box that follows.
        val shift = if (absolute) (runs.filter { it.offsetGiven }.minOfOrNull { it.base + it.offset } ?: 0L).let { end + dataHeader(end) - it } else 0L
        var p = end + dataHeader(end)
        for (run in runs) {
            if (run.offsetGiven) p = run.base + run.offset + shift
            val total = run.sizes.sumOf { it.toLong() }
            if (total > 512 shl 20 || p + total > size || p < 0) { if (p + total > size) break; throw CantRepackException("Broken fragment") }
            val data = ByteArray(total.toInt())
            raf.seek(p)
            raf.readFully(data)
            p += total
            var o = 0
            var raw = run.time
            val other = if (run.info === video) audio else video
            for (k in 0 until run.n) {
                val dts = run.info.clock.map(raw, max(1, run.durations[k]).toLong(), other?.clock?.takeIf { other.track.scale == run.info.track.scale })
                ready += Sample(run.info.track, data, o, run.sizes[k], dts, run.shifts[k], run.keys[k], run.entry)
                o += run.sizes[k]
                raw += run.durations[k]
            }
        }
        // Picture and sound of one fragment come as two blocks; mix them by time so players can read ahead smoothly.
        if (runs.map { it.info }.distinct().size > 1) {
            val sorted = ready.sortedBy { it.dts.toDouble() / it.track.scale }
            ready.clear()
            ready.addAll(sorted)
        }
    }

    private fun dataHeader(at: Long): Int {
        if (at + 8 > size) return 8
        raf.seek(at)
        return if (raf.readInt() == 1) 16 else 8
    }
}
