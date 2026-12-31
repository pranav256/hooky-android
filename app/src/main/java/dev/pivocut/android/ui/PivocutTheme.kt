package dev.pivocut.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.graphics.toArgb
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val LocalAnalogPalette = staticCompositionLocalOf { LightAnalogPalette }
internal val AnalogColors: AnalogPalette @Composable get() = LocalAnalogPalette.current

private fun analogScheme(palette: AnalogPalette, dark: Boolean) =
    (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = palette.Accent, onPrimary = palette.OnAccent,
        primaryContainer = palette.Warm, onPrimaryContainer = palette.Ink,
        secondary = palette.Muted, onSecondary = palette.Paper,
        secondaryContainer = palette.Warm, onSecondaryContainer = palette.Ink,
        tertiary = palette.Green, onTertiary = palette.Paper,
        tertiaryContainer = palette.Warm, onTertiaryContainer = palette.Green,
        background = palette.Paper, onBackground = palette.Ink,
        surface = palette.Card, onSurface = palette.Ink, surfaceTint = palette.Accent,
        surfaceVariant = palette.Warm, onSurfaceVariant = palette.Muted,
        surfaceBright = palette.Card, surfaceDim = palette.Paper,
        surfaceContainerLowest = palette.Paper, surfaceContainerLow = palette.Card,
        surfaceContainer = palette.Card, surfaceContainerHigh = palette.Warm,
        surfaceContainerHighest = palette.Warm, outline = palette.Rule, outlineVariant = palette.Rule.copy(alpha = 0.5f),
        error = palette.Error, onError = palette.Paper,
        errorContainer = palette.Warm, onErrorContainer = palette.Error,
        inverseSurface = palette.Ink, inverseOnSurface = palette.Paper, inversePrimary = palette.Warm,
    )

private val AnalogType = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 72.sp, lineHeight = 64.sp, letterSpacing = (-4).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 56.sp, lineHeight = 51.sp, letterSpacing = (-3).sp),
    displaySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 42.sp, lineHeight = 40.sp, letterSpacing = (-2).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 36.sp, lineHeight = 35.sp, letterSpacing = (-1.5).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 30.sp, lineHeight = 31.sp, letterSpacing = (-1).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 26.sp, lineHeight = 29.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 27.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 22.sp, letterSpacing = (-0.4).sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 11.sp, lineHeight = 16.sp),
)

@Composable
fun PivocutTheme(appearance: String = "system", content: @Composable () -> Unit) {
    val dark = when (appearance) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val palette = if (dark) DarkAnalogPalette else LightAnalogPalette
    val activity = LocalActivity.current as? ComponentActivity
    SideEffect {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, palette.Ink.toArgb()),
            navigationBarStyle = if (dark) SystemBarStyle.dark(palette.Paper.toArgb())
                else SystemBarStyle.light(palette.Paper.toArgb(), palette.Ink.toArgb()),
        )
    }
    CompositionLocalProvider(LocalAnalogPalette provides palette) {
    MaterialTheme(colorScheme = analogScheme(palette, dark), typography = AnalogType,
        shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp)),
        content = content)
    }
}
