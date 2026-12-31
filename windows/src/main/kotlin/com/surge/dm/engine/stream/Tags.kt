package com.surge.dm.engine.stream

import java.io.ByteArrayOutputStream
import java.util.Base64

/** What a music player shows about a song, written into the file in the way each kind of file wants it. */
class Tags(val title: String, val artists: List<String>, val album: String? = null, val year: String? = null, cover: ByteArray? = null) {
    private val artist = artists.joinToString(", ")
    private val jpeg = cover != null && cover.size > 3 && cover[0] == 0xFF.toByte() && cover[1] == 0xD8.toByte()
    private val png = cover != null && cover.size > 8 && cover[1] == 'P'.code.toByte() && cover[2] == 'N'.code.toByte() && cover[3] == 'G'.code.toByte()
    /** Players only know these two kinds of pictures. */
    val cover: ByteArray? = cover.takeIf { jpeg || png }
    private val mime = if (png) "image/png" else "image/jpeg"

    /** For MP4: the way iTunes writes it. */
    internal fun mp4(): ByteArray = box("udta") {
        full("meta", 0, 0) {
            full("hdlr", 0, 0) { u32(0); str("mdir"); str("appl"); u32(0); u32(0); u8(0) }
            box("ilst") {
                fun item(name: String, kind: Int, data: ByteArray) = box(name) { box("data") { u32(kind); u32(0); raw(data) } }
                fun text(name: String, value: String?) { if (!value.isNullOrBlank()) item(name, 1, value.toByteArray()) }
                text("\u00A9nam", title); text("\u00A9ART", artist); text("\u00A9alb", album); text("\u00A9day", year)
                cover?.let { item("covr", if (png) 14 else 13, it) }
            }
        }
    }

    /** For MP3: ID3 version 2.3, which every player and car radio reads. */
    internal fun id3(): ByteArray {
        val frames = ByteArrayOutputStream()
        fun frame(id: String, data: ByteArray) {
            frames.write(id.toByteArray())
            for (s in intArrayOf(24, 16, 8, 0)) frames.write(data.size ushr s)
            frames.write(0); frames.write(0); frames.write(data)
        }
        fun text(id: String, value: String?) { if (!value.isNullOrBlank()) frame(id, byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)) }
        text("TIT2", title); text("TPE1", artists.joinToString("/")); text("TALB", album); text("TYER", year)
        cover?.let { frame("APIC", byteArrayOf(0) + mime.toByteArray() + byteArrayOf(0, 3, 0) + it) }
        val n = frames.size()
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0, (n ushr 21 and 127).toByte(), (n ushr 14 and 127).toByte(), (n ushr 7 and 127).toByte(), (n and 127).toByte()) + frames.toByteArray()
    }

    /** For Opus: "NAME=value" lines, the picture as text among them. */
    internal fun opus(): ByteArray {
        val lines = ArrayList<String>()
        lines += "TITLE=$title"
        artists.forEach { lines += "ARTIST=$it" }
        album?.let { lines += "ALBUM=$it" }
        year?.let { lines += "DATE=$it" }
        cover?.let { c ->
            val (width, height) = runCatching {
                javax.imageio.ImageIO.createImageInputStream(c.inputStream()).use { s -> javax.imageio.ImageIO.getImageReaders(s).next().let { r -> r.input = s; (r.getWidth(0) to r.getHeight(0)).also { r.dispose() } } }
            }.getOrDefault(0 to 0)
            val block = Out().apply {
                u32(3); u32(mime.length); str(mime); u32(0)
                u32(width); u32(height); u32(24); u32(0); u32(c.size); raw(c)
            }.bytes()
            lines += "METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(block)
        }
        val o = ByteArrayOutputStream()
        fun small(n: Int) { for (s in intArrayOf(0, 8, 16, 24)) o.write(n ushr s) }
        fun text(t: String) = t.toByteArray().let { small(it.size); o.write(it) }
        o.write("OpusTags".toByteArray()); text("Surge"); small(lines.size); lines.forEach(::text)
        return o.toByteArray()
    }
}
