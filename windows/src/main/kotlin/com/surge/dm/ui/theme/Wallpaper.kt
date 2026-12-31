package com.surge.dm.ui.theme

import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import com.surge.dm.data.Prefs
import com.surge.dm.platform.Win
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.MipmapMode
import java.io.File
import kotlin.math.roundToInt

/** The one colour that stands for the picture on the desktop, found the way Android finds it. */
object Wallpaper {
    /** 0xRRGGBB, or -1 if there is no telling. */
    fun color(): Int {
        val said = Win.wallpaper() ?: return -1
        if (said.startsWith("#")) return said.drop(1).toIntOrNull(16) ?: -1
        // Windows keeps a copy of its own of what it shows. The original may be gone, or be of a kind only Windows can read.
        val files = listOfNotNull(File(said), System.getenv("APPDATA")?.let { File(it, "Microsoft\\Windows\\Themes\\TranscodedWallpaper") }).filter { it.isFile }
        for (f in files) {
            val which = "${f.path}|${f.lastModified()}|${f.length()}"
            val old = Prefs.wallpaper.value
            if (old.substringBeforeLast('|') == which) old.substringAfterLast('|').toIntOrNull()?.let { return it }
            val c = runCatching { of(f) }.getOrNull() ?: continue
            Prefs.wallpaper.set("$which|$c")
            return c
        }
        return -1
    }

    internal fun of(f: File): Int? {
        if (f.length() > 100L * 1024 * 1024) return null
        val pixels = small(f) ?: Win.icon(f.path, SIDE, true)?.let { it.copyOfRange(2, it.size) } ?: return null
        val solid = pixels.filter { it ushr 24 == 255 }.toIntArray()
        if (solid.isEmpty()) return null
        val found = QuantizerCelebi.quantize(solid, 128)
        // Without any real colour in it, what there is most of.
        val most = found.maxBy { it.value }.key
        return Score.score(found, 1, most, true).first() and 0xFFFFFF
    }

    /** The picture, small enough to count its colours at once. */
    private fun small(f: File): IntArray? = runCatching {
        Image.makeFromEncoded(f.readBytes()).use { i ->
            val by = minOf(1f, SIDE.toFloat() / maxOf(i.width, i.height))
            val w = (i.width * by).roundToInt().coerceAtLeast(1); val h = (i.height * by).roundToInt().coerceAtLeast(1)
            Bitmap().use { b ->
                b.allocPixels(ImageInfo.makeN32Premul(w, h))
                check(i.scalePixels(b.peekPixels()!!, FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), false))
                IntArray(w * h) { n -> b.getColor(n % w, n / w) }
            }
        }
    }.getOrNull()

    private const val SIDE = 128
}
