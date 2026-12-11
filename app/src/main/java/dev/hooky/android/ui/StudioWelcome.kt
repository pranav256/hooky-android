package dev.hooky.android.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.hooky.android.storage.JobRecord
import dev.hooky.android.storage.ProjectRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StudioWelcome(
    projects: List<ProjectRecord>, busy: Boolean, error: String?, job: JobRecord?,
    onImport: () -> Unit, onLink: (String) -> Unit, onProject: (ProjectRecord) -> Unit,
    onCancel: () -> Unit, onExports: () -> Unit,
) {
    var link by rememberSaveable { mutableStateOf("") }
    var showDataDetails by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 760.dp
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = if (wide) 36.dp else 20.dp),
            contentPadding = PaddingValues(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
            item {
                Text("HOOKY  /  STUDIO", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(24.dp))
                Text("Long video.\nGreat short clips.", style = if (wide) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold)
                Text("Add a video. Hooky finds, captions and exports the best moments.",
                    Modifier.widthIn(max = 540.dp).padding(top = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge)
            }
            item {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                    Column(Modifier.fillMaxWidth().padding(if (wide) 28.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Start with a video", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(link, { link = it }, label = { Text("YouTube or direct video link") },
                            placeholder = { Text("https://…") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                        Button({ onLink(link) }, enabled = link.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                            Text(if (busy) "Making clips…" else "Make clips")
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            HorizontalDivider(Modifier.weight(1f)); Text("or", color = MaterialTheme.colorScheme.onSurfaceVariant); HorizontalDivider(Modifier.weight(1f))
                        }
                        OutlinedButton(onImport, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Choose a video from this device") }
                        Text("1080 × 1920 MP4 · automatic selection · ready to share", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Text("AI uses captions, preview images and audio when needed. Original video stays local.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        TextButton({ showDataDetails = !showDataDetails }) { Text(if (showDataDetails) "Hide data details" else "What gets sent?") }
                        if (showDataDetails) Text("Gemini receives timed captions and two preview images per chosen clip. If captions are missing, audio segments are sent to prepare them. Requests use your saved Gemini key and its usage limits.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                        if (job != null && job.status in setOf("queued", "running")) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(job.message ?: "Preparing your video", style = MaterialTheme.typography.bodyMedium)
                            TextButton(onCancel) { Text("Stop processing") }
                        }
                        if (job?.status == "failed") TextButton({ onLink(projects.firstOrNull { it.id == job.projectId }?.sourcePath.orEmpty()) }) { Text("Retry saved stages") }
                    }
                }
            }
            if (projects.isNotEmpty()) {
                item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Your studio", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    TextButton(onExports) { Text("View exports") }
                } }
                items(projects, key = { it.id }) { project ->
                    OutlinedCard(onClick = { onProject(project) }, colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            SourceThumbnail(project.sourceUri, 0L, Modifier.width(if (wide) 152.dp else 96.dp).aspectRatio(16f / 9f))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(project.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                val clips = remember(project.hooksJson) { decodeSuggestions(project.hooksJson).size }
                                Text("${formatClipTime(project.durationMs)} · $clips clips", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Open", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SourceThumbnail(uri: String?, timeMs: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, uri, timeMs) {
        value = if (uri == null) null else withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(uri))
                if (android.os.Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                else retriever.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Exception) { null } finally { retriever.release() }
        }
    }
    Surface(modifier.clip(RoundedCornerShape(10.dp)), color = MaterialTheme.colorScheme.surfaceVariant) {
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(), contentDescription = "Video preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Box(contentAlignment = Alignment.Center) { Text("VIDEO", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall) }
    }
}
