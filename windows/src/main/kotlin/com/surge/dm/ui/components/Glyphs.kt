package com.surge.dm.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object Glyphs {
    private fun vector(name: String, box: Float, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, box, box).apply {
        paths.forEach { addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.Black)) }
    }.build()

    /** Surge's sign: an arrow down onto a line. */
    val Surge: ImageVector by lazy {
        vector(
            "Surge", 512f,
            "M210,63 H302 A18,18 0 0 1 320,81 V190 H352 C376,190 388,210 371,225 L268,328 C261,335 251,335 244,328 L141,225 C124,210 136,190 160,190 H192 V81 A18,18 0 0 1 210,63 Z",
            "M128.5,383 H383.5 A21.5,21.5 0 0 1 383.5,426 H128.5 A21.5,21.5 0 0 1 128.5,383 Z",
        )
    }

    /** From Octicons (MIT). */
    val GitHub: ImageVector by lazy {
        vector(
            "GitHub", 24f,
            "M10.226 17.284c-2.965-.36-5.054-2.493-5.054-5.256 0-1.123.404-2.336 1.078-3.144-.292-.741-.247-2.314.09-2.965.898-.112 2.111.36 2.83 1.01.853-.269 1.752-.404 2.853-.404 1.1 0 1.999.135 2.807.382.696-.629 1.932-1.1 2.83-.988.315.606.36 2.179.067 2.942.72.854 1.101 2 1.101 3.167 0 2.763-2.089 4.852-5.098 5.234.763.494 1.28 1.572 1.28 2.807v2.336c0 .674.561 1.056 1.235.786 4.066-1.55 7.255-5.615 7.255-10.646C23.5 6.188 18.334 1 11.978 1 5.62 1 .5 6.188.5 12.545c0 4.986 3.167 9.12 7.435 10.669.606.225 1.19-.18 1.19-.786V20.63a2.9 2.9 0 0 1-1.078.224c-1.483 0-2.359-.808-2.987-2.313-.247-.607-.517-.966-1.034-1.033-.27-.023-.359-.135-.359-.27 0-.27.45-.471.898-.471.652 0 1.213.404 1.797 1.235.45.651.921.943 1.483.943.561 0 .92-.202 1.437-.719.382-.381.674-.718.944-.943",
        )
    }
}

/** A circle with nine soft waves. */
object CookieShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Generic(Path().apply {
        for (a in 0..360 step 3) {
            val t = a * PI / 180
            val r = 0.455 + 0.036 * cos(9 * t)
            val x = ((0.5 + r * cos(t)) * size.width).toFloat(); val y = ((0.5 + r * sin(t)) * size.height).toFloat()
            if (a == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    })
}
