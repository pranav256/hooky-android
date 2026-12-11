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
    Paper = Color(0xFFFFF4CF),
    Card = Color(0xFFFFFAF0),
    Warm = Color(0xFFFFE4AB),
    Ink = Color(0xFF2A1810),
    Muted = Color(0xFF72513C),
    Rule = Color(0xFFA67A50),
    Accent = Color(0xFFA83C19),
    OnAccent = Color(0xFFFFFFFF),
    Green = Color(0xFF365D35),
    Error = Color(0xFF9A3025),
)

internal val DarkAnalogPalette = AnalogPalette(
    Paper = Color(0xFF1A1511),
    Card = Color(0xFF241D18),
    Warm = Color(0xFF3B2C21),
    Ink = Color(0xFFFFF4CF),
    Muted = Color(0xFFD0B598),
    Rule = Color(0xFF8B7058),
    Accent = Color(0xFFF1A76E),
    OnAccent = Color(0xFF2A1810),
    Green = Color(0xFFB5D39C),
    Error = Color(0xFFFFB4AB),
)
