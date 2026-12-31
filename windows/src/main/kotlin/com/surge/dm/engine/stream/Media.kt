package com.surge.dm.engine.stream

import com.surge.dm.platform.Native
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Looks into videos and songs (native/media.c, made of FFmpeg's readers). One thread at a time. */
internal class Media(private val source: Source) : Closeable {
    /** Where the bytes come from. Called from the C side. */
    interface Source : Closeable {
        val size: Long
        /** Up to [n] bytes from [at] into [to]; 0 or less at the end. */
        fun read(at: Long, to: ByteArray, n: Int): Int
    }

    /** Lets others rename the file meanwhile, which a finished download does. */
    class Disk(file: File) : Source {
        private val c = FileChannel.open(file.toPath(), StandardOpenOption.READ)
        override val size: Long get() = c.size()
        override fun read(at: Long, to: ByteArray, n: Int): Int = c.read(ByteBuffer.wrap(to, 0, n), at)
        override fun close() = c.close()
    }

    private var h = 0L

    init {
        try {
            Native.load("surgemedia")
            h = open(source, source.size)
            if (h == 0L) throw IOException("not a video or sound that can be read")
        } catch (e: Throwable) { source.close(); throw e }
    }

    val length: Long get() = length(h)
    fun cover(): ByteArray? = cover(h)
    /** Width, height and the pixels. */
    fun frame(ms: Long, side: Int): IntArray? = frame(h, ms, side)
    fun sound(): IntArray? = sound(h)
    fun samples(): ShortArray? = samples(h)
    val at: Long get() = at(h)

    override fun close() { if (h != 0L) close(h); h = 0; source.close() }

    companion object {
        @JvmStatic private external fun open(source: Source, size: Long): Long
        @JvmStatic private external fun close(h: Long)
        @JvmStatic private external fun length(h: Long): Long
        @JvmStatic private external fun cover(h: Long): ByteArray?
        @JvmStatic private external fun frame(h: Long, ms: Long, side: Int): IntArray?
        @JvmStatic private external fun sound(h: Long): IntArray?
        @JvmStatic private external fun samples(h: Long): ShortArray?
        @JvmStatic private external fun at(h: Long): Long
    }
}

/** The sound of a file as plain samples. */
internal class MediaSamples(file: File) : Samples {
    private val media = Media(Media.Disk(file))
    private val kind = try { media.sound() ?: throw IOException("no sound") } catch (e: IOException) { media.close(); throw e }
    private val length = media.length
    override val rate get() = kind[0]
    override val channels get() = kind[1]
    override val progress get() = if (length > 0) (media.at.toFloat() / length).coerceIn(0f, 1f) else 0f
    override fun next(): ShortArray? = media.samples()
    override fun close() = media.close()
}
