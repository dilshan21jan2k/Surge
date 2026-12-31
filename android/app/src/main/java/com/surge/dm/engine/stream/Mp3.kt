package com.surge.dm.engine.stream

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.surge.dm.engine.FatalDownloadException
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The LAME encoder (cpp/lame.c). Android can play MP3, but not make it. */
internal object Lame {
    /** Tests bring a version for the computer they run on. */
    @JvmStatic internal var path: String? = null
    private var loaded = false

    @JvmStatic @Synchronized fun ready() {
        if (loaded) return
        val p = path
        if (p != null) System.load(p) else System.loadLibrary("surgelame")
        loaded = true
    }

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

/** Lets the phone decode a sound file. */
internal class PhoneSamples(file: File) : Samples {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val length: Long
    private val info = MediaCodec.BufferInfo()
    private var fed = false
    private var done = false
    override var rate = 0; private set
    override var channels = 0; private set
    override var progress = 0f; private set

    init {
        try {
            extractor.setDataSource(file.path)
            val i = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: throw IOException("no sound")
            extractor.selectTrack(i)
            val format = extractor.getTrackFormat(i)
            length = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
            format.setInteger(MediaFormat.KEY_AAC_MAX_OUTPUT_CHANNEL_COUNT, 2)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            read(format)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try { codec.configure(format, null, null, 0); codec.start() } catch (e: Exception) { codec.release(); throw e }
        } catch (e: Exception) { extractor.release(); throw e }
    }

    private fun read(f: MediaFormat) { rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }

    override fun next(): ShortArray? {
        var idle = 0
        while (!done) {
            if (!fed) {
                val i = codec.dequeueInputBuffer(5_000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                    else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { read(codec.outputFormat); continue }
            if (o < 0) { if (++idle > 2_000) throw IOException("the decoder stopped"); continue }
            idle = 0
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
            val s = ShortArray(info.size / 2)
            if (s.isNotEmpty()) {
                val b = codec.getOutputBuffer(o)!!
                b.position(info.offset)
                b.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().get(s)
                if (length > 0) progress = (info.presentationTimeUs.toFloat() / length).coerceIn(0f, 1f)
            }
            codec.releaseOutputBuffer(o, false)
            if (s.isNotEmpty()) return s
        }
        return null
    }

    override fun close() { runCatching { codec.stop() }; codec.release(); extractor.release() }
}

/** Turns any sound the phone can play into an MP3. */
internal object Mp3File {
    /** Tests, which run without a phone, put another decoder here. */
    internal var decoder: (File) -> Samples = ::PhoneSamples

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
            throw FatalDownloadException("This phone couldn't turn the song into an MP3 (${e.message}). Choose M4A or Opus instead.")
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: IllegalStateException) { // the decoder's own errors
            throw FatalDownloadException("This phone couldn't turn the song into an MP3. Choose M4A or Opus instead.")
        }
        onProgress(1f)
    }
}
