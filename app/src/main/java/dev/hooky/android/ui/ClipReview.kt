package dev.hooky.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.storage.ProjectRecord
import kotlinx.coroutines.launch
import org.json.JSONArray

@Composable
internal fun ClipReview(
    source: ImportedSource,
    project: ProjectRecord,
    hooks: List<HookSuggestion>,
    selectedId: String?,
    error: String?,
    busy: Boolean,
    onChoose: (String) -> Unit,
    onEditHook: (String) -> Unit,
    onReanalyze: () -> Unit,
    onCreateClip: () -> Unit,
    onDeleteClip: (String) -> Unit,
    onImportCaptions: () -> Unit,
    onBatchExport: (List<HookSuggestion>) -> Unit,
    onDraftExport: (HookSuggestion) -> Unit,
) {
    var batchSelection by rememberSaveable(project.id) { mutableStateOf(emptyList<String>()) }
    var creatingClip by rememberSaveable(project.id) { mutableStateOf(false) }
    var deletingId by rememberSaveable(project.id) { mutableStateOf<String?>(null) }
    var showPreview by remember(project.id) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val selectedHook = hooks.firstOrNull { it.id == selectedId }
    val batchHooks = hooks.filter { it.id in batchSelection }
    val allSelected = hooks.isNotEmpty() && batchHooks.size == hooks.size
    val sourceCaptionCount = remember(project.sourceCaptionsJson) {
        runCatching { JSONArray(project.sourceCaptionsJson).length() }.getOrDefault(0)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 760.dp
    LaunchedEffect(showPreview, selectedHook?.id) {
        if (showPreview && selectedHook != null) {
            if (!wide) listState.animateScrollToItem(3 + hooks.size + (if (busy) 1 else 0) + (if (error != null) 1 else 0))
            showPreview = false
        }
    }

        Row(Modifier.fillMaxSize()) {
        if (wide && selectedHook != null) {
            LazyColumn(Modifier.width(300.dp).padding(start = 20.dp, end = 4.dp),
                contentPadding = PaddingValues(top = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item { Text("PREVIEW", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                item { ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.fillMaxWidth().height(400.dp)) }
                item { ReviewPreviewDetails(selectedHook, busy, { onEditHook(selectedHook.id) }, { onDraftExport(selectedHook) }) }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).padding(horizontal = if (wide) 24.dp else 16.dp),
            contentPadding = PaddingValues(top = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "source") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("LOCAL VIDEO", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(source.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("${formatClipTime(source.durationMs)} · ${source.width} × ${source.height}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (sourceCaptionCount > 0) "$sourceCaptionCount source captions" else "No source subtitles imported",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = onImportCaptions, enabled = !busy) { Text("Import subtitles") }
                    }
                    HorizontalDivider()
                }
            }
            if (busy) {
                item(key = "progress") {
                    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text("Updating your project…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (error != null) {
                item(key = "error") {
                    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Text("Your clips are saved. Keep editing or retry analysis.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = onReanalyze, enabled = !busy) { Text("Retry analysis") }
                    }
                }
            }
            item(key = "clips-heading") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Clips · ${hooks.size}", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { creatingClip = true }, enabled = !busy) { Text("Create clip") }
                    }
                    Text("Preview or refine any cut. Follow automatic exports in Exports.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (hooks.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Make your first cut", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("Find hooks with Gemini, or create a clip and set its timing yourself.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (error == null) Button(onClick = onReanalyze, enabled = !busy) { Text("Find hooks") }
                    }
                }
            } else {
                item(key = "batch-export") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${batchHooks.size} of ${hooks.size} checked", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { batchSelection = if (allSelected) emptyList() else hooks.map { it.id } }, enabled = !busy) {
                                Text(if (allSelected) "Uncheck all" else "Check all")
                            }
                            if (wide) ReviewExportButton(batchHooks, busy, onBatchExport)
                        }
                        if (!wide) ReviewExportButton(batchHooks, busy, onBatchExport, Modifier.fillMaxWidth())
                    }
                }
                itemsIndexed(hooks, key = { _, hook -> hook.id }) { index, hook ->
                    ReviewClipRow(
                        sourceUri = source.localUri.toString(),
                        hook = hook,
                        number = index + 1,
                         wide = false,
                        active = selectedHook?.id == hook.id,
                        inBatch = hook.id in batchSelection,
                        busy = busy,
                        onPreview = { onChoose(hook.id); showPreview = true },
                        onEdit = { onEditHook(hook.id) },
                        onBatchChange = { checked ->
                            batchSelection = if (checked) (batchSelection + hook.id).distinct() else batchSelection - hook.id
                        },
                        onDelete = { deletingId = hook.id },
                    )
                }
                if (!wide && selectedHook != null) {
                    item(key = "preview") {
                        Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            HorizontalDivider()
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Selected preview", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                TextButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }) { Text("Back to clips") }
                            }
                            if (wide) {
                                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
                                    ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.width(360.dp).height(340.dp))
                                    ReviewPreviewDetails(selectedHook, busy, { onEditHook(selectedHook.id) }, { onDraftExport(selectedHook) }, Modifier.weight(1f))
                                }
                            } else {
                                ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.fillMaxWidth().height(300.dp))
                                ReviewPreviewDetails(selectedHook, busy, { onEditHook(selectedHook.id) }, { onDraftExport(selectedHook) })
                            }
                        }
                    }
                }
                if (error == null) item(key = "reanalyze") { TextButton(onClick = onReanalyze, enabled = !busy) { Text("Analyze again") } }
            }
        }
        }
    }

    if (creatingClip) {
        AlertDialog(onDismissRequest = { creatingClip = false }, title = { Text("Create a clip?") },
            text = { Text("Add a clip from this video, then adjust its timing, framing, and captions in the editor.") },
            confirmButton = { TextButton(onClick = { creatingClip = false; onCreateClip() }, enabled = !busy) { Text("Create clip") } },
            dismissButton = { TextButton(onClick = { creatingClip = false }) { Text("Cancel") } })
    }
    hooks.firstOrNull { it.id == deletingId }?.let { hook ->
        AlertDialog(onDismissRequest = { deletingId = null }, title = { Text("Delete clip?") },
            text = { Text("Remove “${hook.title}” from this project? The source video and exported files are kept.") },
            confirmButton = { TextButton(onClick = { deletingId = null; onDeleteClip(hook.id) }, enabled = !busy) { Text("Delete clip") } },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("Cancel") } })
    }
}

@Composable
private fun ReviewExportButton(hooks: List<HookSuggestion>, busy: Boolean, onExport: (List<HookSuggestion>) -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = { onExport(hooks) }, enabled = !busy && hooks.isNotEmpty(), modifier = modifier) {
        Text(when (hooks.size) { 0 -> "Export checked clips"; 1 -> "Export 1 clip"; else -> "Export ${hooks.size} clips" })
    }
}

@Composable
private fun ReviewClipRow(
    sourceUri: String,
    hook: HookSuggestion,
    number: Int,
    wide: Boolean,
    active: Boolean,
    inBatch: Boolean,
    busy: Boolean,
    onPreview: () -> Unit,
    onEdit: () -> Unit,
    onBatchChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("CUT ${number.toString().padStart(2, '0')}", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (active) Text("Preview selected", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = inBatch, onCheckedChange = onBatchChange, enabled = !busy,
                        modifier = Modifier.semantics { contentDescription = "Export ${hook.title}" })
                    Text("Export", style = MaterialTheme.typography.labelMedium)
                }
            }
            if (wide) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                SourceThumbnail(sourceUri, hook.startMs, Modifier.width(160.dp).height(90.dp))
                ReviewClipTiming(hook, Modifier.width(172.dp))
                ReviewClipCopy(hook, Modifier.weight(1f))
            } else {
                SourceThumbnail(sourceUri, hook.startMs, Modifier.fillMaxWidth().height(148.dp))
                ReviewClipTiming(hook)
                ReviewClipCopy(hook)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onPreview, enabled = !busy, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Preview") }
                TextButton(onClick = onEdit, enabled = !busy) { Text("Edit") }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { TextButton(onClick = onDelete, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            }
        }
    }
}

@Composable
private fun ReviewClipTiming(hook: HookSuggestion, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("${formatClipTime(hook.startMs)} → ${formatClipTime(hook.endMs)}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        Text("${formatClipTime(hook.endMs - hook.startMs)} long · ${hook.captions.size} captions", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ReviewClipCopy(hook: HookSuggestion, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(hook.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (hook.reason.isNotBlank()) Text(hook.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ReviewPreviewDetails(hook: HookSuggestion, busy: Boolean, onEdit: () -> Unit, onDraftExport: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(hook.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        ReviewClipTiming(hook)
        if (hook.captions.isNotEmpty()) {
            HorizontalDivider()
            Text("Source caption evidence", style = MaterialTheme.typography.labelMedium)
            hook.captions.distinctBy { it.text }.take(4).forEach { cue ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(formatClipTime(cue.startMs), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(cue.text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                }
            }
        }
        Text("Preview uses your local video and saved clip settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onEdit, enabled = !busy) { Text("Edit this clip") }
        TextButton(onClick = onDraftExport, enabled = !busy) { Text("Render 10-second draft") }
    }
}
