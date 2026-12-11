package dev.hooky.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val EmberScheme = darkColorScheme(
    primary = Color(0xFFF05024),
    primaryContainer = Color(0xFF3D241D),
    onPrimaryContainer = Color(0xFFFFC1A9),
    onPrimary = Color(0xFF2B0A02),
    background = Color(0xFF1C1C1C),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF191919),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF262626),
    onSurfaceVariant = Color(0xFFCECECE),
    outline = Color(0xFF383838),
    error = Color(0xFFFF8080),
)

@Composable
fun HookyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = EmberScheme, content = content)
}
