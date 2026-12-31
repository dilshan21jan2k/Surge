package com.surge.dm.util

import java.io.File
import java.security.MessageDigest

object Checksum {
    val algorithms = listOf("MD5", "SHA-1", "SHA-256")

    fun compute(file: File, algorithm: String, onProgress: (Float) -> Unit = {}): String {
        val md = MessageDigest.getInstance(algorithm)
        val total = file.length().coerceAtLeast(1)
        var read = 0L
        file.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                read += n
                onProgress(read.toFloat() / total)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Guesses the algorithm from the length of a hex hash. */
    fun guessAlgorithm(hash: String): String? = when (hash.trim().length) {
        32 -> "MD5"
        40 -> "SHA-1"
        64 -> "SHA-256"
        else -> null
    }
}
