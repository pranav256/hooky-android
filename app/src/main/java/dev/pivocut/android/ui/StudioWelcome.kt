package dev.pivocut.android.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.active
import dev.pivocut.android.storage.ProjectRecord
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
        LazyVerticalGrid(columns = GridCells.Adaptive(260.dp), modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = if (wide) 32.dp else 20.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                val introduction: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        StoryTitle("Find your\nnext clip.", if (wide) MaterialTheme.typography.displayLarge else MaterialTheme.typography.displayMedium)
                        Text("Turn a long video into short, captioned clips. Choose a cover for each one.", color = AnalogColors.Muted)
                        projects.firstOrNull { it.sourceUri != null }?.let { project ->
                            SourceThumbnail(project.sourceUri, project.durationMs / 3, Modifier.fillMaxWidth().height(if (wide) 220.dp else 128.dp))
                        }
                    }
                }
                val form: @Composable (Modifier) -> Unit = { modifier ->
                    PaperPanel(modifier) {
                        Text("Start a project", style = MaterialTheme.typography.headlineSmall)
                        OutlinedTextField(link, { link = it }, label = { Text("YouTube or video link") },
                            placeholder = { Text("https://…") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                        StampButton(if (busy) "Making clips…" else "Make clips", { onLink(link) }, Modifier.fillMaxWidth(), enabled = link.isNotBlank() && !busy)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            HorizontalDivider(Modifier.weight(1f)); Text("or", color = AnalogColors.Muted); HorizontalDivider(Modifier.weight(1f))
                        }
                        StampButton("Choose a video", onImport, Modifier.fillMaxWidth(), enabled = !busy, secondary = true)
                        Text("Portrait MP4  /  PNG covers", color = AnalogColors.Muted, style = MaterialTheme.typography.labelSmall)
                        Text("Your video stays on this device.", color = AnalogColors.Muted, style = MaterialTheme.typography.bodySmall)
                        TextButton({ showDataDetails = !showDataDetails }) { Text(if (showDataDetails) "Hide data details" else "Data details") }
                        if (showDataDetails) Text("With a key, Gemini uses timed captions, the title and your focus to pick clips. Without subtitles or the English model, it also receives audio. If selection hits a limit, Pivocut picks clips on this device.",
                            color = AnalogColors.Muted, style = MaterialTheme.typography.bodySmall)
                        if (error != null) {
                            AnalogRule()
                            Text("Your work is safe.", style = MaterialTheme.typography.titleLarge)
                            Text(error, color = MaterialTheme.colorScheme.error)
                        }
                        if (job?.status == "cancelled" || job?.status == "failed") {
                            if (job.status == "cancelled") Text("Processing stopped.")
                            LastUpdate(job.updatedAt)
                            projects.firstOrNull { it.id == job.projectId }?.sourcePath?.let { url ->
                                TextButton({ onLink(url) }, enabled = !busy) { Text("Retry saved stages") }
                            }
                        }
                    }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                    introduction(Modifier.weight(1f)); form(Modifier.weight(1f))
                } else Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
                    introduction(Modifier.fillMaxWidth()); form(Modifier.fillMaxWidth())
                }
            }
            if (job?.active == true) item(span = { GridItemSpan(maxLineSpan) }) {
                StudioProgress(job, onCancel)
            }
            if (projects.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        AnalogRule()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                StoryTitle("Recent projects", MaterialTheme.typography.headlineMedium)
                            }
                            TextButton(onExports) { Text("View exports ↗") }
                        }
                    }
                }
                items(projects, key = { it.id }) { project ->
                    OutlinedCard(onClick = { onProject(project) }, shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.outlinedCardColors(containerColor = AnalogColors.Card), border = BorderStroke(1.dp, AnalogColors.Rule), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            SourceThumbnail(project.sourceUri, 0L, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(project.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                val clips = remember(project.hooksJson) { decodeSuggestions(project.hooksJson).size }
                                Text(if (project.sourceUri == null) "Waiting for source" else "${formatClipTime(project.durationMs)} · $clips clips", color = AnalogColors.Muted, style = MaterialTheme.typography.labelSmall)
                            }
                            Text("Open project", color = AnalogColors.Accent, style = MaterialTheme.typography.labelLarge)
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
    Surface(modifier.clip(RoundedCornerShape(14.dp)), color = MaterialTheme.colorScheme.surfaceVariant) {
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(), contentDescription = "Video preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Box(contentAlignment = Alignment.Center) { Text("VIDEO", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall) }
    }
}
