package com.surge.dm.platform

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

typealias Picture = Bitmap

/** Pictures are kept as plain pixels: BGRA, the way screens want them. */
object Pictures {
    /** Reads JPEG, PNG, WebP, GIF, BMP and icons, no side longer than [side]. Null if it isn't one, or too small to look at. */
    fun decode(bytes: ByteArray, side: Int): Picture? {
        if (bytes.size < 16) return null
        val image = runCatching {
            Data.makeFromBytes(bytes).use { d -> Codec.makeFromData(d).use { c -> require(c.width.toLong() * c.height < 120_000_000) } }
            Image.makeFromEncoded(bytes)
        }.getOrNull() ?: return null
        return image.use { if (it.width < 16 || it.height < 16) null else scaled(it, side) }
    }

    private fun scaled(image: Image, side: Int): Picture {
        val k = (side.toFloat() / maxOf(image.width, image.height)).coerceAtMost(1f)
        val b = empty((image.width * k).toInt().coerceAtLeast(1), (image.height * k).toInt().coerceAtLeast(1))
        Canvas(b).use { it.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(b.width.toFloat(), b.height.toFloat()), org.jetbrains.skia.FilterMipmap(org.jetbrains.skia.FilterMode.LINEAR, org.jetbrains.skia.MipmapMode.LINEAR), null, true) }
        b.setImmutable()
        return b
    }

    fun small(b: Picture, side: Int): Picture = if (maxOf(b.width, b.height) <= side) b else Image.makeFromBitmap(b).use { scaled(it, side) }

    private fun empty(w: Int, h: Int) = Bitmap().apply { allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)); erase(0) }

    /** Width, height, then the pixels as ARGB. */
    fun of(px: IntArray): Picture? {
        val (w, h) = px[0] to px[1]
        if (w < 1 || h < 1 || px.size < 2 + w * h) return null
        val b = ByteBuffer.allocate(w * h * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asIntBuffer().put(px, 2, w * h) }.array()
        return Bitmap().apply { allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)); installPixels(b); setImmutable() }
    }

    /** Without the black bars above and below that turn a film into 4:3. */
    fun unbarred(b: Picture): Picture {
        val bar = (b.height - b.width * 9 / 16) / 2
        if (bar < b.height / 10 || bar > b.height / 5) return b
        fun dark(y: Int) = (0 until 24).all { x -> b.getColor((x * 2 + 1) * b.width / 48, y).let { c -> maxOf(c ushr 16 and 255, c ushr 8 and 255, c and 255) < 28 } }
        val edge = maxOf(2, bar / 12)
        if (!(0 until 5).all { i -> val y = i * (bar - edge) / 4; dark(y) && dark(b.height - 1 - y) }) return b
        val out = empty(b.width, b.height - 2 * bar)
        Image.makeFromBitmap(b).use { i -> Canvas(out).use { it.drawImage(i, 0f, -bar.toFloat()) } }
        out.setImmutable()
        return out
    }

    fun encode(b: Picture, quality: Int = 86): ByteArray? = Image.makeFromBitmap(b).use { i ->
        val solid = (0 until b.width step 7).all { x -> (0 until b.height step 7).all { y -> b.getColor(x, y) ushr 24 == 255 } }
        i.encodeToData(if (solid) EncodedImageFormat.JPEG else EncodedImageFormat.PNG, quality)?.use { it.bytes }
    }

    /** What the name of a file with this picture in it ends with. */
    fun ending(bytes: ByteArray): String {
        fun at(i: Int, text: String) = bytes.size > i + text.length && text.indices.all { bytes[i + it].toInt() and 255 == text[it].code }
        return if (at(1, "PNG")) "png" else if (at(0, "RIFF") && at(8, "WEBP")) "webp" else if (at(0, "GIF8")) "gif" else if (at(0, "BM")) "bmp" else "jpg"
    }

    fun bytes(b: Picture): Int = b.width * b.height * 4
}
