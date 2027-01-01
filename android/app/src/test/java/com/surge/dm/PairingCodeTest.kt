package com.surge.dm

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.surge.dm.engine.link.Invitation
import com.surge.dm.ui.PairingCode
import com.surge.dm.ui.codeColors
import com.surge.dm.ui.codeIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The scanner reads the code that devices show, in every color. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h412dp-xhdpi")
class PairingCodeTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out = File(System.getProperty("user.dir"), "../build/shots").apply { mkdirs() }
    private val text = Invitation("3f".repeat(32), "Living room PC", listOf("192.168.1.23", "10.0.0.5"), 47821, "q83vEjRWeJASNFZ4mrze8A", "482913", 0).text

    private fun light(p: Long, c: Long, on: Long) = lightColorScheme(primary = Color(p), primaryContainer = Color(c), onPrimaryContainer = Color(on))
    private fun dark(p: Long, c: Long, on: Long) = darkColorScheme(primary = Color(p), primaryContainer = Color(c), onPrimaryContainer = Color(on))
    private val schemes = mapOf(
        "slate" to light(0xFF525C69, 0xFFD3DAE8, 0xFF3A4450), "slate-dark" to dark(0xFFBCC7D9, 0xFF3C4757, 0xFFD8E3F6),
        "blue" to light(0xFF3B5BA9, 0xFFDAE2FF, 0xFF001946), "blue-dark" to dark(0xFFB1C5FF, 0xFF20438F, 0xFFDAE2FF),
        "green" to light(0xFF3A6A1E, 0xFFBAF293, 0xFF082100), "green-dark" to dark(0xFF9FD67A, 0xFF235106, 0xFFBAF293),
        "yellow" to light(0xFF6D5E00, 0xFFFAE366, 0xFF211B00), "yellow-dark" to dark(0xFFDDC74D, 0xFF524600, 0xFFFAE366),
        "red" to light(0xFF9C404D, 0xFFFFDADC, 0xFF400010), "red-dark" to dark(0xFFFFB2B9, 0xFF7E2937, 0xFFFFDADC),
        "violet" to light(0xFF6750A4, 0xFFEADDFF, 0xFF21005D), "violet-dark" to dark(0xFFD0BCFF, 0xFF4F378B, 0xFFEADDFF),
    )

    /** As the camera sees it: [dot] of its dots for each of the code, tilted, a little blurred, grainy, and not fully bright. */
    private fun seen(b: Bitmap, scale: Float, tilt: Double, noise: Int, rnd: Random = Random(5)): Triple<ByteArray, Int, Int> {
        val w = 1280; val h = 960
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        fun lum(x: Int, y: Int): Double = if (x !in 0 until b.width || y !in 0 until b.height) 110.0 else px[y * b.width + x].let { c -> 0.299 * (c shr 16 and 255) + 0.587 * (c shr 8 and 255) + 0.114 * (c and 255) }
        val a = Math.toRadians(tilt); val ca = cos(a) / scale; val sa = sin(a) / scale
        val near = 0.5
        val bytes = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0.0
            for ((ox, oy) in LENS) {
                val cx = x + ox * near - w / 2; val cy = y + oy * near - h / 2
                sum += lum(Math.floor(cx * ca + cy * sa + b.width / 2.0).toInt(), Math.floor(-cx * sa + cy * ca + b.height / 2.0).toInt())
            }
            bytes[y * w + x] = (25 + sum / LENS.size * 0.75 + rnd.nextInt(-noise, noise + 1)).toInt().coerceIn(0, 255).toByte()
        }
        return Triple(bytes, w, h)
    }

    @Test fun `read in every color, tilted and from afar`() {
        var s: ColorScheme by mutableStateOf(schemes.getValue("slate"))
        rule.setContent { MaterialTheme(s) { Box(Modifier.background(s.surface).padding(36.dp)) { PairingCode(text, painterResource(R.drawable.ic_surge), 260.dp) } } }
        val plain = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)
        println("plain: ${plain.width} dots with its edge")
        val failed = ArrayList<String>()
        for ((name, scheme) in schemes) {
            rule.runOnUiThread { s = scheme }; rule.waitForIdle()
            val (ink, card) = codeColors(scheme)
            val contrast = (card.luminance() + 0.05f) / (ink.luminance() + 0.05f)
            assertTrue("$name: $contrast", contrast >= 5)
            val view = (rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().root as ViewRootForTest).view
            val side = (332 * 2)
            val b = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { view.draw(Canvas(b)) }
            File(out, "code-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val read = ArrayList<String>()
            for (scale in listOf(1.2f, 0.8f, 0.5f, 0.4f, 0.35f, 0.3f, 0.27f)) for (tilt in listOf(0.0, 8.0)) {
                val (l, w, h) = seen(b, scale, tilt, 12)
                val ok = codeIn(l, w, w, h) == text
                read += "$scale/${tilt.toInt()}:${if (ok) "yes" else "no"}"
                if (!ok && scale >= 0.4f) failed += "$name at $scale, tilted $tilt"
            }
            println("$name, contrast ${"%.1f".format(contrast)}: ${read.joinToString(" ")}")
        }
        assertEquals(emptyList<String>(), failed)
    }

    private companion object { val LENS = listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1) }
}
