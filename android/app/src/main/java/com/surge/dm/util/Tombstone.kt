package com.surge.dm.util

import java.io.InputStream

/**
 * Reads what Android writes down when an app crashes in native code (a "tombstone"), and tells the parts that say
 * where and why in plain text. Android hands it out as a protocol buffer: system/core/debuggerd/proto/tombstone.proto.
 */
object Tombstone {
    private const val MAX_SIZE = 16 * 1024 * 1024
    private const val MAX_FRAMES = 64
    /** Of the other threads, those in one of Surge's own libraries are worth seeing too. */
    private const val MAX_OTHER_THREADS = 6
    private const val MAX_OTHER_FRAMES = 14
    private const val OWN_LIBRARIES = "com.surge.dm"

    private val ARCHITECTURES = listOf("arm", "arm64", "x86", "x86_64", "riscv64")

    fun read(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < MAX_SIZE) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** The report in plain text, or null if [bytes] isn't a tombstone. */
    fun describe(bytes: ByteArray): String? = runCatching {
        val t = Message(bytes)
        val threads = t.all(16).map { Message(it) }.mapNotNull { entry -> entry.bytes(2)?.let(::Message) }
        if (threads.isEmpty()) return null
        val crashed = t.number(6)
        val signal = t.bytes(10)?.let(::Message)
        buildString {
            append("Processor: ${ARCHITECTURES.getOrNull(t.number(1).toInt()) ?: "?"}, Surge had been running for ${t.number(20)} s\n")
            if (signal != null) {
                append("Signal: ${signal.number(1)} (${signal.text(2)}), code ${signal.number(3).toInt()} (${signal.text(4)})")
                if (signal.number(8) != 0L) append(", address ${hex(signal.number(9))}")
                append('\n')
            }
            t.text(14).trim().takeIf { it.isNotEmpty() }?.let { append("Message: $it\n") }
            for (cause in t.all(15).map(::Message)) {
                cause.text(1).takeIf { it.isNotEmpty() }?.let { append("Cause: $it\n") }
                // For memory that was used after it had been freed: who took it, and who had freed it.
                val heap = cause.bytes(2)?.let(::Message)?.bytes(3)?.let(::Message) ?: continue
                frames(heap.all(4), MAX_OTHER_FRAMES).takeIf { it.isNotEmpty() }?.let { append("  taken by thread ${heap.number(3)}:\n$it") }
                frames(heap.all(6), MAX_OTHER_FRAMES).takeIf { it.isNotEmpty() }?.let { append("  freed by thread ${heap.number(5)}:\n$it") }
            }
            val thread = threads.firstOrNull { it.number(1) == crashed }
            append("\nCrashed thread: ${thread?.text(2) ?: "?"} ($crashed)\n")
            append(thread?.let { frames(it.all(4), MAX_FRAMES) } ?: "  not in the report\n")
            threads.filter { it !== thread }
                .map { it to frames(it.all(4), MAX_OTHER_FRAMES) }
                .filter { (_, frames) -> OWN_LIBRARIES in frames }
                .take(MAX_OTHER_THREADS)
                .forEach { (other, frames) -> append("\nThread: ${other.text(2)} (${other.number(1)})\n$frames") }
        }
    }.getOrNull()

    private fun frames(all: List<ByteArray>, max: Int): String = buildString {
        all.take(max).forEachIndexed { i, bytes ->
            val f = Message(bytes)
            append("  #%02d pc %012x  %s".format(i, f.number(1), f.text(6).ifEmpty { "<unknown>" }))
            if (f.text(4).isNotEmpty()) append(" (${f.text(4)}+${f.number(5)})")
            if (f.text(8).isNotEmpty()) append(" [${f.text(8).take(12)}]")
            append('\n')
        }
        if (all.size > max) append("  … ${all.size - max} more\n")
    }

    private fun hex(n: Long) = "0x" + java.lang.Long.toHexString(n)

    /** One protocol buffer message: its fields by number, numbers and byte strings apart. */
    private class Message(private val b: ByteArray) {
        private val numbers = HashMap<Int, Long>()
        private val strings = HashMap<Int, MutableList<ByteArray>>()

        init {
            var at = 0
            fun varint(): Long {
                var n = 0L
                var shift = 0
                while (true) {
                    val x = b[at++].toInt()
                    n = n or ((x and 0x7f).toLong() shl shift)
                    if (x >= 0) return n
                    shift += 7
                    require(shift < 64)
                }
            }
            fun fixed(size: Int): Long = (0 until size).fold(0L) { n, i -> n or ((b[at + i].toLong() and 0xff) shl (8 * i)) }.also { at += size }
            while (at < b.size) {
                val tag = varint()
                val field = (tag ushr 3).toInt()
                require(field > 0)
                when ((tag and 7).toInt()) {
                    0 -> numbers[field] = varint()
                    1 -> numbers[field] = fixed(8)
                    5 -> numbers[field] = fixed(4)
                    2 -> {
                        val size = varint()
                        require(size in 0..(b.size - at).toLong())
                        strings.getOrPut(field) { mutableListOf() } += b.copyOfRange(at, at + size.toInt())
                        at += size.toInt()
                    }
                    else -> throw IllegalArgumentException("not a tombstone")
                }
            }
        }

        fun number(field: Int): Long = numbers[field] ?: 0
        fun all(field: Int): List<ByteArray> = strings[field].orEmpty()
        fun bytes(field: Int): ByteArray? = strings[field]?.lastOrNull()
        fun text(field: Int): String = bytes(field)?.toString(Charsets.UTF_8).orEmpty()
    }
}
