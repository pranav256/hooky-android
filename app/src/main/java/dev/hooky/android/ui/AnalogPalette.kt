package dev.hooky.android.ui

import androidx.compose.ui.graphics.Color

// Generated from hooky-website/public/brand.json.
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
    Paper = Color(0xFFEFF1E5),
    Card = Color(0xFFFFFEF3),
    Warm = Color(0xFFDFE3D3),
    Ink = Color(0xFF222699),
    Muted = Color(0xFF454A7D),
    Rule = Color(0xFF6A70AC),
    Accent = Color(0xFF232BC8),
    OnAccent = Color(0xFFFFFEF1),
    Green = Color(0xFF23532F),
    Error = Color(0xFFA52227),
)

internal val DarkAnalogPalette = AnalogPalette(
    Paper = Color(0xFF232BC8),
    Card = Color(0xFF171D94),
    Warm = Color(0xFF121667),
    Ink = Color(0xFFFFFEF1),
    Muted = Color(0xFFD1D6FF),
    Rule = Color(0xFF9298FF),
    Accent = Color(0xFFDFFF26),
    OnAccent = Color(0xFF171D0C),
    Green = Color(0xFFC4F6A5),
    Error = Color(0xFFFFD0D0),
)
