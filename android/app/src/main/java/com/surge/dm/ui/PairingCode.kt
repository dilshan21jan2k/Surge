package com.surge.dm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The same in Surge for Windows. PairingCodeTest checks that the scanner reads it in every color: what changes here has to get through there.

/** The dots and the card under them. Scanners want dark on light, so a dark theme gets a light card too. */
internal fun codeColors(s: ColorScheme): Pair<Color, Color> =
    if (s.primary.luminance() < 0.4f) s.primary to Color.White else s.primaryContainer to s.onPrimaryContainer

/** [text] as a QR code in the accent color: dots that flow into each other, round eyes, and Surge's sign in the middle. */
@Composable
internal fun PairingCode(text: String, sign: Painter, side: Dp, modifier: Modifier = Modifier) {
    val (ink, card) = codeColors(MaterialTheme.colorScheme)
    // "M": an eighth of it may be missing. The sign covers a thirtieth.
    val code = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)) }
    // The card is part of the code: a scanner needs four dots of nothing around it.
    Box(modifier.size(side).background(card, RoundedCornerShape(side * 0.1f)).padding(side * 0.085f), Alignment.Center) {
        Canvas(Modifier.fillMaxSize().aspectRatio(1f)) {
            val dot = size.minDimension / code.width
            drawPath(dots(code, dot), ink)
            for ((x, y) in eyes(code)) {
                val at = Offset(x * dot, y * dot)
                drawRoundRect(ink, at + Offset(dot / 2, dot / 2), Size(dot * 6, dot * 6), CornerRadius(dot * 2.1f), Stroke(dot))
                drawPath(cookie(at + Offset(dot * 3.5f, dot * 3.5f), dot * 1.62f), ink)
            }
            drawPath(cookie(center, dot * (SIGN / 2f - 0.35f), 9, 0.05f), ink)
        }
        Icon(sign, null, Modifier.size(side * 0.83f * (SIGN - 4f) / code.width), card)
    }
}

/** So many dots in the middle make room for the sign. */
private const val SIGN = 9

private fun eyes(code: BitMatrix) = listOf(0 to 0, code.width - 7 to 0, 0 to code.height - 7)

/** All dots except the eyes and the middle. Those next to each other are one shape, with round ends. */
private fun dots(code: BitMatrix, dot: Float): Path {
    val n = code.width
    val from = (n - SIGN) / 2
    fun dark(x: Int, y: Int) = x in 0 until n && y in 0 until n && code[x, y] && eyes(code).none { (a, b) -> x in a until a + 7 && y in b until b + 7 } &&
        !(x in from until from + SIGN && y in from until from + SIGN)
    val path = Path()
    for (y in 0 until n) for (x in 0 until n) if (dark(x, y)) {
        val l = dark(x - 1, y); val r = dark(x + 1, y); val t = dark(x, y - 1); val b = dark(x, y + 1)
        fun corner(a: Boolean, c: Boolean) = if (a || c) CornerRadius.Zero else CornerRadius(dot * 0.5f)
        // A hair over the edge where the next one begins, so that no line shows between them.
        val over = dot * 0.03f
        path.addRoundRect(RoundRect(
            Rect(x * dot - if (l) over else 0f, y * dot - if (t) over else 0f, (x + 1) * dot + if (r) over else 0f, (y + 1) * dot + if (b) over else 0f),
            corner(l, t), corner(r, t), corner(r, b), corner(l, b),
        ))
    }
    return path
}

/** The round shape with soft waves of Material You. */
private fun cookie(center: Offset, radius: Float, waves: Int = 8, depth: Float = 0.06f) = Path().apply {
    for (i in 0..180) {
        val a = 2 * PI * i / 180
        val r = radius * (1 + depth * cos(waves * a))
        val x = center.x + (r * sin(a)).toFloat(); val y = center.y - (r * cos(a)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}
