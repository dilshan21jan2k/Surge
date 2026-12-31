package com.surge.dm.engine.stream

import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.platform.Native
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The LAME encoder (native/lame.c), which makes MP3 files. */
internal object Lame {
    @JvmStatic fun ready() = Native.load("surgemedia")

    @JvmStatic external fun open(rate: Int, channels: Int, kbps: Int): Long
    /** [count] samples in all, left and right in turns. Returns how many bytes it wrote to [out]. */
    @JvmStatic external fun encode(lame: Long, pcm: ShortArray, count: Int, out: ByteArray): Int
    @JvmStatic external fun flush(lame: Long, out: ByteArray): Int
    /** The first frame, which tells players how long the song is. It's only known at the end. */
    @JvmStatic external fun info(lame: Long, out: ByteArray): Int
    @JvmStatic external fun close(lame: Long)
}

/** Sound as plain samples. */
internal interface Samples : Closeable {
    /** Known after the first [next]. */
    val rate: Int
    val channels: Int
    /** How much of the song has been read, 0..1. */
    val progress: Float
    fun next(): ShortArray?
}

/** Turns any sound Surge can read into an MP3. */
internal object Mp3File {
    internal var decoder: (File) -> Samples = ::MediaSamples

    fun write(from: File, out: File, kbps: Int, tags: Tags?, onProgress: (Float) -> Unit = {}) {
        try {
            decoder(from).use { sound ->
                Lame.ready()
                RandomAccessFile(out, "rw").use { f ->
                    f.setLength(0)
                    tags?.let { f.write(it.id3()) }
                    val start = f.filePointer
                    var lame = 0L; var channels = 0; var rate = 0; var n = 0
                    var buffer = ByteArray(0)
                    try {
                        while (true) {
                            var s = sound.next() ?: break
                            val c = sound.channels
                            if (c > 2) s = ShortArray(s.size / c * 2) { i -> s[i / 2 * c + i % 2] }
                            if (lame == 0L) {
                                rate = sound.rate; channels = c.coerceAtMost(2)
                                lame = Lame.open(rate, channels, kbps)
                                if (lame == 0L) throw IOException("$rate Hz isn't possible")
                            } else if (sound.rate != rate || c.coerceAtMost(2) != channels) throw IOException("the sound changes its kind")
                            if (buffer.size < s.size * 5 / 4 + 7200) buffer = ByteArray(s.size * 5 / 4 + 7200)
                            val k = Lame.encode(lame, s, s.size, buffer)
                            if (k < 0) throw IOException("the encoder stopped ($k)")
                            f.write(buffer, 0, k)
                            if (++n % 50 == 0) onProgress(sound.progress)
                        }
                        if (lame == 0L) throw IOException("there is no sound")
                        f.write(buffer, 0, Lame.flush(lame, buffer).coerceAtLeast(0))
                        val k = Lame.info(lame, buffer)
                        if (k in 1..buffer.size) { f.seek(start); f.write(buffer, 0, k) }
                    } finally { if (lame != 0L) Lame.close(lame) }
                }
            }
        } catch (e: IOException) {
            // A full disk is not the converter's fault.
            if (out.parentFile?.usableSpace == 0L) throw e
            throw FatalDownloadException("Surge couldn't turn the song into an MP3 (${e.message}). Choose M4A or Opus instead.")
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: IllegalStateException) { // the decoder's own errors
            throw FatalDownloadException("Surge couldn't turn the song into an MP3. Choose M4A or Opus instead.")
        }
        onProgress(1f)
    }
}
