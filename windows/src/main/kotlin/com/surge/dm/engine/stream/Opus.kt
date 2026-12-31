package com.surge.dm.engine.stream

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.OutputStream

/** Takes the Opus sound out of a WebM file, packet by packet. */
internal class WebmOpus(file: File) : Closeable {
    private val input = BufferedInputStream(file.inputStream(), 1 shl 18)
    /** How far the reading is, in bytes. */
    var position = 0L
        private set
    /** The "OpusHead" that players need to begin. */
    lateinit var head: ByteArray
        private set
    private var track = -1L
    private var first: ByteArray? = null

    init {
        try {
            if (id() != 0x1A45DFA3L) throw CantRepackException("Not a WebM file")
            skip(size())
            first = packet()
            if (track < 0) throw CantRepackException("No Opus sound in this file")
        } catch (e: Exception) { input.close(); throw e }
    }

    fun next(): ByteArray? = first?.also { first = null } ?: packet()

    /** The parts lie one after the other, so going into one just means to read on. */
    private fun packet(): ByteArray? {
        while (true) {
            val id = try { id() } catch (_: EOFException) { return null }
            val size = size()
            when (id) {
                0x18538067L, 0x1F43B675L, 0xA0L -> Unit // Segment, Cluster, BlockGroup
                0x1654AE6BL -> tracks(bytes(size))
                0xA3L, 0xA1L -> { // SimpleBlock, Block
                    val b = try { bytes(size) } catch (_: EOFException) { return null }
                    val (number, n) = number(b, 0)
                    if (number != track) continue
                    if (b[n + 2].toInt() and 6 != 0) throw CantRepackException("This sound is packed in an unusual way")
                    if (b.size > n + 3) return b.copyOfRange(n + 3, b.size)
                }
                else -> try { skip(size) } catch (_: EOFException) { return null }
            }
        }
    }

    private fun tracks(b: ByteArray) = parts(b) { id, entry ->
        if (id != 0xAEL || track >= 0) return@parts
        var number = 0L; var opus = false; var private = ByteArray(0)
        parts(entry) { k, v ->
            when (k) {
                0xD7L -> number = v.fold(0L) { n, x -> n shl 8 or (x.toLong() and 255) }
                0x86L -> opus = String(v).trimEnd('\u0000') == "A_OPUS"
                0x63A2L -> private = v
            }
        }
        if (opus && private.size >= 19) { track = number; head = private }
    }

    private fun parts(b: ByteArray, each: (Long, ByteArray) -> Unit) {
        var at = 0
        while (at < b.size) {
            val n = Integer.numberOfLeadingZeros(b[at].toInt() and 255) - 23
            if (n > 4 || at + n >= b.size) return
            var id = 0L
            repeat(n) { id = id shl 8 or (b[at + it].toLong() and 255) }
            val (size, m) = number(b, at + n)
            val from = at + n + m
            if (size < 0 || from + size > b.size) return
            each(id, b.copyOfRange(from, from + size.toInt()))
            at = from + size.toInt()
        }
    }

    /** A number of 1 to 8 bytes, and how many it took. */
    private fun number(b: ByteArray, at: Int): Pair<Long, Int> {
        val f = b[at].toInt() and 255
        val n = Integer.numberOfLeadingZeros(f) - 23
        var v = (f and (0xFF ushr n)).toLong()
        for (i in 1 until n) v = v shl 8 or (b[at + i].toLong() and 255)
        return v to n
    }

    private fun byte(): Int = input.read().also { if (it < 0) throw EOFException(); position++ }
    private fun id(): Long {
        val f = byte()
        var v = f.toLong()
        repeat((Integer.numberOfLeadingZeros(f) - 24).also { if (it > 3) throw CantRepackException("This file is damaged") }) { v = v shl 8 or byte().toLong() }
        return v
    }
    private fun size(): Long {
        val f = byte()
        val n = Integer.numberOfLeadingZeros(f) - 23
        if (n > 8) throw CantRepackException("This file is damaged")
        var v = (f and (0xFF ushr n)).toLong()
        repeat(n - 1) { v = v shl 8 or byte().toLong() }
        return v
    }
    private fun bytes(n: Long): ByteArray {
        if (n > 16 shl 20) throw CantRepackException("This file is damaged")
        val b = ByteArray(n.toInt())
        var at = 0
        while (at < b.size) { val r = input.read(b, at, b.size - at); if (r < 0) throw EOFException(); at += r }
        position += n
        return b
    }
    private fun skip(n: Long) {
        var left = n
        while (left > 0) { val s = input.skip(left); if (s <= 0) { byte(); left-- } else { left -= s; position += s } }
    }

    override fun close() = input.close()
}

/** Writes an ".opus" file, the usual home of Opus sound. Nothing is converted: the sound stays exactly the same. */
internal object OpusFile {
    fun write(from: File, out: File, tags: Tags?, onProgress: (Float) -> Unit = {}) {
        WebmOpus(from).use { sound ->
            Pages(BufferedOutputStream(out.outputStream(), 1 shl 18)).use { o ->
                o.packet(sound.head, 0); o.page()
                o.packet((tags ?: Tags("", emptyList())).opus(), 0); o.page()
                var time = 0L; var sent = 0L; var n = 0
                while (true) {
                    val p = sound.next() ?: break
                    // One page for every second, so that players can jump around.
                    if (time - sent >= 48_000) { o.page(); sent = time }
                    time += samples(p)
                    o.packet(p, time)
                    if (++n % 500 == 0) onProgress((sound.position.toFloat() / from.length()).coerceIn(0f, 1f))
                }
                if (n == 0) throw CantRepackException("There is no sound in this file")
                o.page(last = true)
            }
        }
        onProgress(1f)
    }

    /** How long a packet plays, in 1/48000 of a second. Its first byte says so. */
    internal fun samples(p: ByteArray): Int {
        val kind = p[0].toInt() and 255 ushr 3
        val one = when {
            kind < 12 -> intArrayOf(480, 960, 1920, 2880)[kind and 3]
            kind < 16 -> intArrayOf(480, 960)[kind and 1]
            else -> intArrayOf(120, 240, 480, 960)[kind and 3]
        }
        return one * when (p[0].toInt() and 3) { 0 -> 1; 3 -> if (p.size > 1) p[1].toInt() and 63 else 0; else -> 2 }
    }

    /** The pages of an Ogg file. */
    private class Pages(private val out: OutputStream) : Closeable {
        private val serial = 0x53757267 // "Surg"
        private var number = 0
        private val lengths = ByteArray(255)
        private var n = 0
        private val body = ByteArrayOutputStream()
        private var time = -1L
        private var goesOn = false

        fun packet(p: ByteArray, end: Long) {
            var at = 0
            while (true) {
                if (n == 255) page()
                val len = minOf(255, p.size - at)
                lengths[n++] = len.toByte()
                body.write(p, at, len)
                at += len
                if (len < 255) { time = end; return }
            }
        }

        fun page(last: Boolean = false) {
            if (n == 0) return
            val h = ByteArray(27 + n)
            "OggS".toByteArray().copyInto(h)
            h[5] = ((if (goesOn) 1 else 0) or (if (number == 0) 2 else 0) or (if (last) 4 else 0)).toByte()
            for (i in 0 until 8) h[6 + i] = (time ushr (8 * i)).toByte()
            for (i in 0 until 4) { h[14 + i] = (serial ushr (8 * i)).toByte(); h[18 + i] = (number ushr (8 * i)).toByte() }
            h[26] = n.toByte()
            lengths.copyInto(h, 27, 0, n)
            val b = body.toByteArray()
            var crc = 0
            for (x in h) crc = crc shl 8 xor CRC[(crc ushr 24 xor x.toInt()) and 255]
            for (x in b) crc = crc shl 8 xor CRC[(crc ushr 24 xor x.toInt()) and 255]
            for (i in 0 until 4) h[22 + i] = (crc ushr (8 * i)).toByte()
            out.write(h); out.write(b)
            goesOn = lengths[n - 1] == 255.toByte()
            number++; n = 0; time = -1; body.reset()
        }

        override fun close() = out.close()
    }

    private val CRC = IntArray(256) { i -> var r = i shl 24; repeat(8) { r = if (r < 0) r shl 1 xor 0x04C11DB7 else r shl 1 }; r }
}
