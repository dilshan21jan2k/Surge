package com.surge.dm.ui.theme

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.dp
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.hct.Hct
import com.materialkolor.palettes.TonalPalette
import com.surge.dm.data.Prefs
import com.surge.dm.platform.Win
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The colours chosen in Windows: light or dark, and the accent (0xRRGGBB, or -1). */
object SystemLook {
    private val _dark = MutableStateFlow(false)
    private val _accent = MutableStateFlow(-1)
    val dark: StateFlow<Boolean> = _dark
    val accent: StateFlow<Int> = _accent
    /** The colour of the picture on the desktop, 0xRRGGBB, or -1. Only looked for where it is needed. */
    private val _wallpaper = MutableStateFlow(-1)
    val wallpaper: StateFlow<Int> = _wallpaper
    fun read() { _dark.value = Win.dark(); _accent.value = Win.accent(); if (Prefs.colors.value == Colors.WALLPAPER.id || _wallpaper.value >= 0) readWallpaper() }
    @Synchronized fun readWallpaper() { Wallpaper.color().let { if (it >= 0) _wallpaper.value = it } }
    internal fun setForTests(dark: Boolean, accent: Int, wallpaper: Int = -1) { _dark.value = dark; _accent.value = accent; _wallpaper.value = wallpaper }
}

// Surge's own colours, seeded from a calm blue.
private const val LIGHT = "395ba9 ffffff dae2ff 001847 575e71 dce2f9 141b2c 715573 fbd7fc 29132d ba1a1a ffffff ffdad6 93000a faf8fc 1a1b21 44464f 757780 c5c6d0 ffffff f4f3f7 eeedf1 e8e7ec e3e2e6"
private const val DARK = "b1c5ff 002c71 1c438f dae2ff c0c6dd 404659 dce2f9 debcdf 583e5b fbd7fc ffb4ab 690005 93000a ffdad6 131316 e4e2e6 c5c6d0 8f9099 44464f 0e0e11 1b1b1f 1f1f23 2a2a2d 353438"

private fun scheme(list: String, dark: Boolean): ColorScheme {
    val c = list.split(' ').map { Color(0xFF000000 or it.toLong(16)) }
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c[0], onPrimary = c[1], primaryContainer = c[2], onPrimaryContainer = c[3], secondary = c[4], secondaryContainer = c[5], onSecondaryContainer = c[6],
        tertiary = c[7], tertiaryContainer = c[8], onTertiaryContainer = c[9], error = c[10], onError = c[11], errorContainer = c[12], onErrorContainer = c[13],
        background = c[14], surface = c[14], onBackground = c[15], onSurface = c[15], onSurfaceVariant = c[16], outline = c[17], outlineVariant = c[18],
        surfaceContainerLowest = c[19], surfaceContainerLow = c[20], surfaceContainer = c[21], surfaceContainerHigh = c[22], surfaceContainerHighest = c[23],
        inverseSurface = if (dark) Color(0xFFE4E2E6) else Color(0xFF2F3036), inverseOnSurface = if (dark) Color(0xFF2F3036) else Color(0xFFF1F0F7),
    )
}
private val LightScheme by lazy { scheme(LIGHT, false) }
private val DarkScheme by lazy { scheme(DARK, true) }

/**
 * The colours to choose from. The greys are made of one hue each and very little of it: [hue] and [chroma] for buttons and what is
 * selected, half as much for the surfaces. [light] and [dark] are the tones (0 black, 100 white) of the strongest colour.
 */
enum class Colors(val id: String, val label: String, val hue: Double = 0.0, val chroma: Double = 0.0, val light: Int = 40, val dark: Int = 80) {
    BLUE("blue", "Surge blue"),
    WALLPAPER("wallpaper", "Wallpaper"),
    WINDOWS("windows", "Windows"),
    BLACK("black", "Black", light = 8, dark = 96),
    GRAPHITE("graphite", "Graphite", light = 28, dark = 86),
    SILVER("silver", "Silver", light = 46, dark = 74),
    SLATE("slate", "Slate", 255.0, 11.0, 38, 80),
    STONE("stone", "Stone", 70.0, 9.0, 36, 80),
    SAGE("sage", "Sage", 145.0, 11.0, 38, 80);

    val grey get() = this >= BLACK

    companion object {
        /** Until something is chosen here, what an earlier version of Surge was told counts. */
        fun of(id: String, accent: Boolean) = entries.firstOrNull { it.id == id } ?: if (accent) WINDOWS else SLATE
    }
}

private fun grey(c: Colors, dark: Boolean): ColorScheme {
    val main = TonalPalette.fromHueAndChroma(c.hue, c.chroma)
    val calm = TonalPalette.fromHueAndChroma(c.hue, c.chroma * 0.75)
    val base = TonalPalette.fromHueAndChroma(c.hue, c.chroma * 0.3)
    fun TonalPalette.at(tone: Int) = Color(tone(tone))
    return if (dark) darkColorScheme(
        primary = main.at(c.dark), onPrimary = main.at(12), primaryContainer = main.at(32), onPrimaryContainer = main.at(94), inversePrimary = main.at(c.light),
        secondary = calm.at(78), onSecondary = calm.at(20), secondaryContainer = calm.at(29), onSecondaryContainer = calm.at(92),
        tertiary = calm.at(62), onTertiary = calm.at(10), tertiaryContainer = calm.at(36), onTertiaryContainer = calm.at(94),
        background = base.at(7), surface = base.at(7), onBackground = base.at(91), onSurface = base.at(91), surfaceVariant = base.at(30), onSurfaceVariant = base.at(78), outline = base.at(58), outlineVariant = base.at(29),
        surfaceContainerLowest = base.at(4), surfaceContainerLow = base.at(10), surfaceContainer = base.at(13), surfaceContainerHigh = base.at(17), surfaceContainerHighest = base.at(23),
        inverseSurface = base.at(90), inverseOnSurface = base.at(20), surfaceTint = main.at(c.dark),
    ) else lightColorScheme(
        primary = main.at(c.light), onPrimary = main.at(100), primaryContainer = main.at(86), onPrimaryContainer = main.at(12), inversePrimary = main.at(c.dark),
        secondary = calm.at(38), onSecondary = calm.at(100), secondaryContainer = calm.at(85), onSecondaryContainer = calm.at(14),
        tertiary = calm.at(58), onTertiary = calm.at(100), tertiaryContainer = calm.at(81), onTertiaryContainer = calm.at(14),
        background = base.at(98), surface = base.at(98), onBackground = base.at(10), onSurface = base.at(10), surfaceVariant = base.at(90), onSurfaceVariant = base.at(32), outline = base.at(50), outlineVariant = base.at(80),
        surfaceContainerLowest = base.at(100), surfaceContainerLow = base.at(96), surfaceContainer = base.at(94), surfaceContainerHigh = base.at(92), surfaceContainerHighest = base.at(89),
        inverseSurface = base.at(20), inverseOnSurface = base.at(95), surfaceTint = main.at(c.light),
    )
}

/** All colours of one choice. */
fun colorsOf(c: Colors, dark: Boolean, pureBlack: Boolean, accent: Int, wallpaper: Int): ColorScheme {
    val seed = when (c) { Colors.WINDOWS -> accent; Colors.WALLPAPER -> if (wallpaper >= 0) wallpaper else accent; else -> -1 }
    val s = when {
        c.grey -> grey(c, dark)
        // A picture in black and white, or a grey accent: nothing colourful is made up for it.
        seed >= 0 && Hct.fromInt(seed or 0xFF000000.toInt()).chroma < 6 -> grey(Colors.GRAPHITE, dark)
        seed >= 0 -> dynamicColorScheme(Color(0xFF000000 or seed.toLong()), isDark = dark, isAmoled = false, style = PaletteStyle.TonalSpot)
        else -> if (dark) DarkScheme else LightScheme
    }
    return if (dark && pureBlack) s.pureBlack() else s
}

/** The title bar and the side bar: the same colour as everything else, another shade of it. The lists lie on it as a lighter (or darker) sheet. */
val ColorScheme.bar: Color get() = if (background == Color.Black) Color(0xFF161616) else lerp(surfaceContainerHigh, secondaryContainer, if (background.red + background.green + background.blue > 1.5f) 0.42f else 0.3f)

/** Something is connected: green in every color. */
val ColorScheme.online: Color get() = if (background.red + background.green + background.blue > 1.5f) Color(0xFF1E9E4A) else Color(0xFF5FD584)

private fun ColorScheme.pureBlack() = copy(
    background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212), surfaceContainerHigh = Color(0xFF1A1A1A), surfaceContainerHighest = Color(0xFF222222),
)

/** Google Sans Flex (SIL Open Font License), bundled so it looks the same on every computer. */
val GoogleSansFlex = FontFamily(listOf(400, 500, 600, 700, 800, 900).map { Font("font/google_sans_flex_$it.ttf", FontWeight(it)) })

private fun typography(family: FontFamily): Typography {
    val b = Typography()
    fun TextStyle.f() = copy(fontFamily = family)
    return Typography(
        displayLarge = b.displayLarge.f(), displayMedium = b.displayMedium.f(), displaySmall = b.displaySmall.f(),
        headlineLarge = b.headlineLarge.f(), headlineMedium = b.headlineMedium.f(), headlineSmall = b.headlineSmall.f(),
        titleLarge = b.titleLarge.f(), titleMedium = b.titleMedium.f(), titleSmall = b.titleSmall.f(),
        bodyLarge = b.bodyLarge.f(), bodyMedium = b.bodyMedium.f(), bodySmall = b.bodySmall.f(),
        labelLarge = b.labelLarge.f(), labelMedium = b.labelMedium.f(), labelSmall = b.labelSmall.f(),
    )
}
private val BrandTypography = typography(GoogleSansFlex)
private val SystemTypography = typography(FontFamily.Default)

val LocalDark = staticCompositionLocalOf { false }

@Composable
fun isDark(): Boolean {
    val theme by Prefs.theme.flow.collectAsState()
    val system by SystemLook.dark.collectAsState()
    return when (theme) { 1 -> false; 2 -> true; else -> system }
}

@Composable
fun SurgeTheme(content: @Composable () -> Unit) {
    val pureBlack by Prefs.pureBlack.flow.collectAsState()
    val chosen by Prefs.colors.flow.collectAsState()
    val systemFont by Prefs.systemFont.flow.collectAsState()
    val accent by SystemLook.accent.collectAsState()
    val dark = isDark()
    val wallpaper by SystemLook.wallpaper.collectAsState()
    val scheme = remember(dark, pureBlack, chosen, accent, wallpaper) { colorsOf(Colors.of(chosen, Prefs.dynamicColor.value), dark, pureBlack, accent, wallpaper) }
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = if (systemFont) SystemTypography else BrandTypography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(32.dp),
        ),
    ) {
        CompositionLocalProvider(
            LocalDark provides dark,
            LocalContentColor provides scheme.onSurface,
            LocalMinimumInteractiveComponentSize provides 0.dp,
            LocalScrollbarStyle provides ScrollbarStyle(48.dp, 8.dp, RoundedCornerShape(4.dp), 300, scheme.outlineVariant.copy(alpha = 0.8f), scheme.outline),
            content = content,
        )
    }
}
