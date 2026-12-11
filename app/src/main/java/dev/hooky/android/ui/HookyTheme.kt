package dev.hooky.android.ui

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.toArgb
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.Color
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
    displayLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 54.sp, lineHeight = 56.sp, letterSpacing = (-2).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 44.sp, lineHeight = 47.sp, letterSpacing = (-1.5).sp),
    displaySmall = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-1).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 35.sp, letterSpacing = (-0.7).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 29.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 21.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp),
)

@Composable
fun HookyTheme(appearance: String = "system", content: @Composable () -> Unit) {
    val dark = when (appearance) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val palette = if (dark) DarkAnalogPalette else LightAnalogPalette
    val activity = LocalContext.current as? ComponentActivity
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
        shapes = Shapes(extraSmall = RoundedCornerShape(2.dp), small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(6.dp), large = RoundedCornerShape(8.dp), extraLarge = RoundedCornerShape(12.dp)),
        content = content)
    }
}
