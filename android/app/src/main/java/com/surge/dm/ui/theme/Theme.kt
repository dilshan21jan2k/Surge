package com.surge.dm.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.surge.dm.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.surge.dm.data.Prefs

// Fallback palette for phones without wallpaper colors (Android 10–11), seeded from a calm blue.
private val LightScheme = lightColorScheme(
    primary = Color(0xFF395BA9), onPrimary = Color.White,
    primaryContainer = Color(0xFFDAE2FF), onPrimaryContainer = Color(0xFF001847),
    secondary = Color(0xFF575E71), secondaryContainer = Color(0xFFDCE2F9), onSecondaryContainer = Color(0xFF141B2C),
    tertiary = Color(0xFF715573), tertiaryContainer = Color(0xFFFBD7FC), onTertiaryContainer = Color(0xFF29132D),
    background = Color(0xFFFAF8FC), surface = Color(0xFFFAF8FC),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F3F7),
    surfaceContainer = Color(0xFFEEEDF1), surfaceContainerHigh = Color(0xFFE8E7EC), surfaceContainerHighest = Color(0xFFE3E2E6),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFB1C5FF), onPrimary = Color(0xFF002C71),
    primaryContainer = Color(0xFF1C438F), onPrimaryContainer = Color(0xFFDAE2FF),
    secondary = Color(0xFFC0C6DD), secondaryContainer = Color(0xFF404659), onSecondaryContainer = Color(0xFFDCE2F9),
    tertiary = Color(0xFFDEBCDF), tertiaryContainer = Color(0xFF583E5B), onTertiaryContainer = Color(0xFFFBD7FC),
    background = Color(0xFF131316), surface = Color(0xFF131316),
    surfaceContainerLowest = Color(0xFF0E0E11), surfaceContainerLow = Color(0xFF1B1B1F),
    surfaceContainer = Color(0xFF1F1F23), surfaceContainerHigh = Color(0xFF2A2A2D), surfaceContainerHighest = Color(0xFF353438),
)

private fun ColorScheme.pureBlack() = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF1A1A1A),
    surfaceContainerHighest = Color(0xFF222222),
)

/** Google Sans Flex (SIL Open Font License), bundled so it looks the same on every phone. */
val GoogleSansFlex = FontFamily(
    Font(R.font.google_sans_flex_400, FontWeight.Normal),
    Font(R.font.google_sans_flex_500, FontWeight.Medium),
    Font(R.font.google_sans_flex_600, FontWeight.SemiBold),
    Font(R.font.google_sans_flex_700, FontWeight.Bold),
    Font(R.font.google_sans_flex_800, FontWeight.ExtraBold),
    Font(R.font.google_sans_flex_900, FontWeight.Black),
)

private fun surgeTypography(family: FontFamily): Typography {
    val b = Typography()
    fun TextStyle.f() = copy(fontFamily = family)
    return Typography(
        displayLarge = b.displayLarge.f(),
        displayMedium = b.displayMedium.f().copy(fontWeight = FontWeight.Bold),
        displaySmall = b.displaySmall.f().copy(fontWeight = FontWeight.Bold, fontSize = 38.sp, letterSpacing = (-0.5).sp),
        headlineLarge = b.headlineLarge.f(),
        headlineMedium = b.headlineMedium.f().copy(fontWeight = FontWeight.Bold),
        headlineSmall = b.headlineSmall.f().copy(fontWeight = FontWeight.SemiBold),
        titleLarge = b.titleLarge.f().copy(fontWeight = FontWeight.SemiBold),
        titleMedium = b.titleMedium.f(),
        titleSmall = b.titleSmall.f(),
        bodyLarge = b.bodyLarge.f(),
        bodyMedium = b.bodyMedium.f(),
        bodySmall = b.bodySmall.f(),
        labelLarge = b.labelLarge.f(),
        labelMedium = b.labelMedium.f(),
        labelSmall = b.labelSmall.f(),
    )
}

private val BrandTypography = surgeTypography(GoogleSansFlex)
private val SystemTypography = surgeTypography(FontFamily.Default)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SurgeTheme(content: @Composable () -> Unit) {
    val theme by Prefs.theme.flow.collectAsState()
    val pureBlack by Prefs.pureBlack.flow.collectAsState()
    val dynamic by Prefs.dynamicColor.flow.collectAsState()
    val systemFont by Prefs.systemFont.flow.collectAsState()
    val dark = when (theme) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val ctx = LocalContext.current
    var scheme = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> DarkScheme
        else -> LightScheme
    }
    if (dark && pureBlack) scheme = scheme.pureBlack()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = if (systemFont) SystemTypography else BrandTypography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(32.dp),
        ),
        content = content,
    )
}
