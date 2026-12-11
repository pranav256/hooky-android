package dev.hooky.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object AnalogColors {
    val Paper = Color(0xFFFFF4CF)
    val Card = Color(0xFFFFFAF0)
    val Warm = Color(0xFFFFE4AB)
    val Ink = Color(0xFF2A1810)
    val Muted = Color(0xFF72513C)
    val Rule = Color(0xFFA67A50)
    val Accent = Color(0xFFA83C19)
    val Green = Color(0xFF365D35)
}

private val AnalogScheme = lightColorScheme(
    primary = AnalogColors.Accent,
    onPrimary = Color.White,
    primaryContainer = AnalogColors.Warm,
    onPrimaryContainer = AnalogColors.Ink,
    secondary = AnalogColors.Muted,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF4E4C8),
    onSecondaryContainer = AnalogColors.Ink,
    tertiary = AnalogColors.Green,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE3EACD),
    onTertiaryContainer = Color(0xFF243F24),
    background = AnalogColors.Paper,
    onBackground = AnalogColors.Ink,
    surface = AnalogColors.Card,
    onSurface = AnalogColors.Ink,
    surfaceVariant = Color(0xFFF1E5C9),
    onSurfaceVariant = AnalogColors.Muted,
    surfaceTint = AnalogColors.Accent,
    surfaceBright = AnalogColors.Card,
    surfaceDim = Color(0xFFE8DBBC),
    surfaceContainerLowest = AnalogColors.Card,
    surfaceContainerLow = AnalogColors.Card,
    surfaceContainer = Color(0xFFF8EDCF),
    surfaceContainerHigh = Color(0xFFF1E5C9),
    surfaceContainerHighest = Color(0xFFE8DBBC),
    outline = AnalogColors.Rule,
    outlineVariant = Color(0xFFD9BE94),
    error = Color(0xFF9A3025),
    onError = Color.White,
    errorContainer = Color(0xFFFFE1D5),
    onErrorContainer = Color(0xFF6D221A),
    inverseSurface = AnalogColors.Ink,
    inverseOnSurface = AnalogColors.Card,
    inversePrimary = AnalogColors.Warm,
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
fun HookyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AnalogScheme, typography = AnalogType,
        shapes = Shapes(extraSmall = RoundedCornerShape(2.dp), small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(6.dp), large = RoundedCornerShape(8.dp), extraLarge = RoundedCornerShape(12.dp)),
        content = content)
}
