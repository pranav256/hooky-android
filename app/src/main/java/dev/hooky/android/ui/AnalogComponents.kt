package dev.hooky.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import dev.hooky.android.R

@Composable
internal fun Modifier.analogPaper(): Modifier {
    val palette = AnalogColors
    return drawWithCache {
    val step = 7.dp.toPx()
    val paperSize = size
    val dots = buildList {
        var y = step / 2
        while (y < paperSize.height) {
            var x = step / 2
            while (x < paperSize.width) { add(Offset(x, y)); x += step }
            y += step
        }
    }
    onDrawBehind {
        drawRect(palette.Paper)
        drawPoints(dots, PointMode.Points, palette.Ink.copy(alpha = 0.07f), strokeWidth = 0.65.dp.toPx())
    }
}
}

@Composable
internal fun AnalogWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Icon(painterResource(R.drawable.ic_hooky), contentDescription = null, modifier = Modifier.size(30.dp), tint = AnalogColors.Accent)
    Text("hooky.", fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Black,
        fontSize = 34.sp, lineHeight = 42.sp, letterSpacing = (-2).sp, color = AnalogColors.Ink)
    }
}

@Composable
internal fun AnalogRule(modifier: Modifier = Modifier) {
    val rule = AnalogColors.Rule
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(rule, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())))
    }
}

@Composable
internal fun PaperPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(4.dp), color = AnalogColors.Card,
        border = BorderStroke(1.dp, AnalogColors.Rule)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable
internal fun StampButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, secondary: Boolean = false,
) {
    val palette = AnalogColors
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).drawBehind {
            if (enabled) drawRoundRect(palette.Ink.copy(alpha = 0.22f), topLeft = Offset(3.dp.toPx(), 4.dp.toPx()),
                cornerRadius = CornerRadius(4.dp.toPx()), size = size)
        },
        shape = RoundedCornerShape(4.dp), border = BorderStroke(1.dp, if (secondary) AnalogColors.Rule else AnalogColors.Accent),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (secondary) AnalogColors.Card else AnalogColors.Accent,
            contentColor = if (secondary) AnalogColors.Ink else AnalogColors.OnAccent,
            disabledContainerColor = AnalogColors.Warm, disabledContentColor = AnalogColors.Muted),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun PaperTag(text: String, modifier: Modifier = Modifier, color: Color = AnalogColors.Accent) {
    Surface(modifier, color = AnalogColors.Warm, border = BorderStroke(1.dp, color), shape = RoundedCornerShape(2.dp)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = color, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun AnalogPageTitle(eyebrow: String, title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(eyebrow, style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
        Text(title, style = MaterialTheme.typography.displaySmall)
        if (subtitle.isNotBlank()) Text(subtitle, color = AnalogColors.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun StudioProgress(message: String, onCancel: () -> Unit) {
    PaperPanel(Modifier.fillMaxWidth()) {
        PaperTag("IN THE CUTTING ROOM")
        Text("Finding the good parts.", style = MaterialTheme.typography.headlineMedium)
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(message, style = MaterialTheme.typography.bodyMedium)
        Text("Completed stages are saved for this project.", color = AnalogColors.Muted, style = MaterialTheme.typography.bodySmall)
        TextButton(onCancel) { Text("Stop processing") }
    }
}
