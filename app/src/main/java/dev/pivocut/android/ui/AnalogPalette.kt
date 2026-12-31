package dev.pivocut.android.ui

import androidx.compose.ui.graphics.Color

// Generated from pivocut-website/public/brand.json.
internal data class AnalogPalette(
    val Paper: Color,
    val Card: Color,
    val Warm: Color,
    val Ink: Color,
    val Muted: Color,
    val Rule: Color,
    val Accent: Color,
    val OnAccent: Color,
    val Green: Color,
    val Error: Color,
)

internal val LightAnalogPalette = AnalogPalette(
    Paper = Color(0xFFFFF9F6),
    Card = Color(0xFFFFFFFF),
    Warm = Color(0xFFFFE6D7),
    Ink = Color(0xFF241719),
    Muted = Color(0xFF684E50),
    Rule = Color(0xFFB09790),
    Accent = Color(0xFF9A3B17),
    OnAccent = Color(0xFFFFF7ED),
    Green = Color(0xFF225738),
    Error = Color(0xFFA0202B),
)

internal val DarkAnalogPalette = AnalogPalette(
    Paper = Color(0xFF150D14),
    Card = Color(0xFF231A21),
    Warm = Color(0xFF392831),
    Ink = Color(0xFFFFF7ED),
    Muted = Color(0xFFD4C4C8),
    Rule = Color(0xFF846F78),
    Accent = Color(0xFFFFB48B),
    OnAccent = Color(0xFF26100A),
    Green = Color(0xFFBDE7BA),
    Error = Color(0xFFFFB5B7),
)
