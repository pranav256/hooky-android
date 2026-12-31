package dev.pivocut.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import dev.pivocut.android.R
import androidx.compose.runtime.remember
import dev.pivocut.android.storage.JobRecord
import java.text.DateFormat
import java.util.Date

@Composable
internal fun Modifier.analogPaper(): Modifier {
    return background(AnalogColors.Paper)
}

@Composable
internal fun AnalogWordmark() {
    Image(
        painterResource(if (AnalogColors == DarkAnalogPalette) R.drawable.ic_pivocut_wordmark else R.drawable.ic_pivocut_wordmark_light), contentDescription = "Pivocut",
        modifier = Modifier.size(118.dp, 40.dp),
    )
}

@Composable
internal fun AnalogRule(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier, color = AnalogColors.Rule.copy(alpha = 0.28f))
}

@Composable
internal fun PaperPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = AnalogColors.Card) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable
internal fun StampButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, secondary: Boolean = false,
) {
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(50), border = if (secondary) BorderStroke(1.dp, AnalogColors.Rule) else null,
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
    Surface(modifier, color = color, shape = RoundedCornerShape(50)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = AnalogColors.OnAccent, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun StoryTitle(title: String, style: TextStyle = MaterialTheme.typography.displaySmall) {
    val accent = AnalogColors.Accent
    Text(buildAnnotatedString {
        val last = title.lastIndexOfAny(charArrayOf(' ', '\n')) + 1
        append(title.substring(0, last))
        withStyle(SpanStyle(color = accent)) { append(title.substring(last)) }
    }, Modifier.semantics { heading() }, style = style)
}

@Composable
internal fun AnalogPageTitle(eyebrow: String, title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(eyebrow, style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
        StoryTitle(title)
        if (subtitle.isNotBlank()) Text(subtitle, color = AnalogColors.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun StudioProgress(job: JobRecord, onCancel: () -> Unit) {
    PaperPanel(Modifier.fillMaxWidth()) {
        PaperTag(job.outcomeLabel())
        Text(job.message ?: "Preparing your video", style = MaterialTheme.typography.bodyMedium)
        JobProgress(job)
        LastUpdate(job.updatedAt)
        Text("Completed stages are saved for this project.", color = AnalogColors.Muted, style = MaterialTheme.typography.bodySmall)
        TextButton(onCancel) { Text("Stop processing") }
    }
}

@Composable
internal fun LastUpdate(timestamp: Long) {
    val formatted = remember(timestamp) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(timestamp)) }
    Text("Last update · $formatted", color = AnalogColors.Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun JobProgress(job: JobRecord) {
    val fraction = job.fraction()
    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else {
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        Text("${(fraction * 100).toInt()}% of this step", style = MaterialTheme.typography.labelSmall)
    }
}
