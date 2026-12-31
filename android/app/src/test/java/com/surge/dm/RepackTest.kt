package com.surge.dm

import com.surge.dm.engine.stream.CantRepackException
import com.surge.dm.engine.stream.Mp4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Pieces of a stream become one normal MP4 with exactly the same pictures and sound. */
class RepackTest {
    private val out = File("build/streams").apply { mkdirs() }

    private fun join(name: String, vararg parts: String) = File(out, name).also { f ->
        f.outputStream().use { o -> parts.forEach { p -> File(TestSite.STREAMS, p).inputStream().use { it.copyTo(o) } } }
    }

    private fun check(name: String, source: String?, pictures: Int, vararg inputs: File, seconds: Double = 8.0): File {
        val f = File(out, "$name.mp4")
        assertEquals(pictures > 0, Mp4.repack(inputs.toList(), f))
        assumeTrue(Probe.installed)
        val tracks = Probe.streams(f)
        println("$name ${f.length()} $tracks")
        assertEquals("", Probe.complaints(f))
        for (t in tracks) assertTrue("$name: $t", abs(t["duration"]!!.toDouble() - seconds) < 0.15 && t["start_time"]!!.toDouble() < 0.1)
        if (pictures > 0) {
            val v = tracks.single { it["codec_type"] == "video" }
            assertEquals(pictures.toString(), v["nb_read_frames"])
            assertEquals("320", v["width"]); assertEquals("180", v["height"])
            assertEquals("25/1", v["avg_frame_rate"])
            if (source != null) assertEquals(Probe.pictures(File(TestSite.STREAMS, source)), Probe.pictures(f))
        }
        return f
    }

    @Test fun transportStream() { check("ts", "ts/a.m3u8", 200, join("ts.bin", "ts/s0.ts", "ts/s1.ts", "ts/s2.ts", "ts/s3.ts")) }

    @Test fun separateSound() {
        val v = join("sv.bin", *Array(4) { "split/v1_$it.ts" })
        val a = join("sa.bin", *Array(5) { "split/v0_$it.ts" })
        val f = check("split", "split/v1.m3u8", 200, v, a)
        if (Probe.installed) assertEquals(2, Probe.streams(f).size)
        check("soundonly", null, 0, a)
    }

    @Test fun fragments() { check("cmaf", "cmaf/a.m3u8", 200, join("cmaf.bin", "cmaf/init.mp4", *Array(4) { "cmaf/s$it.m4s" })) }

    @Test fun dash() {
        val v = join("dv.bin", "dash/init-stream0.m4s", *Array(4) { "dash/chunk-stream0-0000${it + 1}.m4s" })
        val a = join("da.bin", "dash/init-stream1.m4s", *Array(5) { "dash/chunk-stream1-0000${it + 1}.m4s" })
        check("dash", "one/m-stream0.mp4", 200, v, a)
        check("whole", "one/m-stream0.mp4", 200, File(TestSite.STREAMS, "one/m-stream0.mp4"), File(TestSite.STREAMS, "one/m-stream1.mp4"))
    }

    /** YouTube's big sizes: VP9 in a WebM file, with its sound as an MP4. */
    @Test fun webm() {
        val sound = File(TestSite.STREAMS, "one/m-stream1.mp4")
        for (n in listOf("v", "live")) {
            val f = check("webm-$n", "yt/v.webm", 200, File(TestSite.STREAMS, "yt/$n.webm"), sound)
            if (Probe.installed) assertEquals(setOf("vp9", "aac"), Probe.streams(f).map { it["codec_name"] }.toSet())
        }
        // Cut off in the middle: what is there still plays.
        val part = File(out, "part.webm").apply { writeBytes(File(TestSite.STREAMS, "yt/v.webm").readBytes().let { it.copyOf(it.size / 2) }) }
        assertTrue(Mp4.repack(listOf(part), File(out, "part.mp4")))
        // A WebM with sound Surge can't put into an MP4, and no picture.
        val none = File(out, "none.webm").apply { writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x80.toByte(), 0x16, 0x54, 0xAE.toByte(), 0x6B, 0x80.toByte(), 0x1F, 0x43, 0xB6.toByte(), 0x75, 0x80.toByte())) }
        try { Mp4.repack(listOf(none), File(out, "none.mp4")); org.junit.Assert.fail() } catch (_: CantRepackException) { }
    }

    /** An advert in the middle restarts the clock: the video simply goes on. */
    @Test fun jumpingClock() {
        val f = check("jump", null, 250, join("jump.bin", "ts/s0.ts", "ts/s1.ts", "ts/s2.ts", "ts/s3.ts", "ts/s0.ts"), seconds = 10.0)
        if (Probe.installed) assertEquals(2, Probe.streams(f).size)
        check("jumpcmaf", null, 250, join("jumpcmaf.bin", "cmaf/init.mp4", "cmaf/s0.m4s", "cmaf/s1.m4s", "cmaf/s2.m4s", "cmaf/s3.m4s", "cmaf/init.mp4", "cmaf/s0.m4s"), seconds = 10.0)
    }

    /** Some sites put a few bytes of a picture in front of each piece. */
    @Test fun hiddenBehindPictureHeader() {
        val f = File(out, "png.bin")
        f.outputStream().use { o ->
            repeat(4) { i ->
                o.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(112) { 5 })
                o.write(File(TestSite.STREAMS, "ts/s$i.ts").readBytes())
            }
        }
        check("png", "ts/a.m3u8", 200, f)
    }

    @Test(expected = CantRepackException::class) fun hevcStaysAsItIs() { Mp4.repack(listOf(join("hevc.bin", "hevc/s0.ts")), File(out, "hevc.mp4")) }
}
