package com.surge.dm

import com.materialkolor.hct.Hct
import com.surge.dm.ui.theme.Colors
import com.surge.dm.ui.theme.Wallpaper
import com.surge.dm.ui.theme.colorsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** The colour that is found in the picture on the desktop. */
class WallpaperTest {
    private fun picture(kind: String = "jpg", w: Int = 1600, h: Int = 900, paint: (java.awt.Graphics2D) -> Unit): File {
        val i = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        i.createGraphics().apply { paint(this); dispose() }
        // Windows's own copy of the picture has no ending.
        return File.createTempFile("wall", "").apply { deleteOnExit(); ImageIO.write(i, kind, this) }
    }
    private fun hue(c: Int) = Hct.fromInt(c or 0xFF000000.toInt()).hue

    @Test fun findsTheColorThatStandsOut() {
        val f = picture { g -> g.color = Color(0x20, 0x22, 0x26); g.fillRect(0, 0, 1600, 900); g.color = Color(0x1E, 0x9E, 0x4A); g.fillRect(200, 200, 700, 500) }
        val c = Wallpaper.of(f)!!
        assertEquals(hue(0x1E9E4A), hue(c), 8.0)
    }

    @Test fun inventsNoColorForBlackAndWhite() {
        val c = Wallpaper.of(picture("png") { g -> for (x in 0 until 1600) { val v = x * 255 / 1600; g.color = Color(v, v, v); g.fillRect(x, 0, 1, 900) } })!!
        assertTrue(Hct.fromInt(c or 0xFF000000.toInt()).chroma < 6)
        assertEquals(colorsOf(Colors.GRAPHITE, false, false, -1, -1).primary, colorsOf(Colors.WALLPAPER, false, false, 0x0078D4, c).primary)
    }

    @Test fun whatIsNoPictureIsLeftAlone() { assertNull(Wallpaper.of(File.createTempFile("wall", ".txt").apply { deleteOnExit(); writeText("no picture") })) }

    /** Light and Slate until something else is chosen. What was chosen stays, also by an early version of Surge. */
    @Test fun lightAndSlateAtFirst() {
        assertEquals(1, com.surge.dm.data.Prefs.theme.value); assertEquals("", com.surge.dm.data.Prefs.colors.value)
        assertEquals(Colors.SLATE, Colors.of("", false)); assertEquals(Colors.WINDOWS, Colors.of("", true))
        for (c in Colors.entries) assertEquals(c, Colors.of(c.id, false))
    }

    @Test fun withoutAWallpaperTheAccentCounts() =
        assertEquals(colorsOf(Colors.WINDOWS, true, false, 0xCA5010, -1).primary, colorsOf(Colors.WALLPAPER, true, false, 0xCA5010, -1).primary)
}
