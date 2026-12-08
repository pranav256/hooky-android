package dev.hooky.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.storage.ProjectRecord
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
    onEdit: () -> Unit,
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
    val selectedHook = hooks.firstOrNull { it.id == selectedId }
    val batchHooks = hooks.filter { it.id in batchSelection }
    val allSelected = hooks.isNotEmpty() && batchHooks.size == hooks.size
    val sourceCaptionCount = remember(project.sourceCaptionsJson) {
        runCatching { JSONArray(project.sourceCaptionsJson).length() }.getOrDefault(0)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Review clips", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Choose a clip to preview and edit. Check clips to include them in a batch export.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(source.title, fontWeight = FontWeight.SemiBold)
                Text(
                    "Source duration: ${formatClipTime(source.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (busy) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Updating your project…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (error != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        Text(
                            "Your clips remain available. You can keep editing or try analysis again.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = onReanalyze, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("Retry analysis")
                        }
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Subtitles", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (sourceCaptionCount > 0) "$sourceCaptionCount source captions imported" else "Import subtitles to caption clips from the original video.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onImportCaptions, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Import subtitles")
                    }
                }
            }
        }
        if (selectedHook != null) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Previewing: ${selectedHook.title}", fontWeight = FontWeight.SemiBold)
                    ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.fillMaxWidth().height(360.dp))
                    Text(
                        "${formatClipTime(selectedHook.startMs)} – ${formatClipTime(selectedHook.endMs)} in the source video",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onEdit, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Edit this clip")
                    }
                    OutlinedButton(onClick = { onDraftExport(selectedHook) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Render 10-second draft")
                    }
                }
            }
        }
        item {
            OutlinedButton(onClick = { creatingClip = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Create a clip")
            }
        }
        if (hooks.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No clips yet", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Find hooks with Gemini, or create a clip and set its timing yourself.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (error == null) {
                item {
                    Button(onClick = onReanalyze, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Find hooks") }
                }
            }
        } else {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${batchHooks.size} of ${hooks.size} selected for export",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { batchSelection = if (allSelected) emptyList() else hooks.map { it.id } },
                            enabled = !busy,
                        ) { Text(if (allSelected) "Select none" else "Select all") }
                    }
                    Button(
                        onClick = { onBatchExport(batchHooks) },
                        enabled = !busy && batchHooks.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(when (batchHooks.size) {
                            0 -> "Export selected clips"
                            1 -> "Export 1 selected clip"
                            else -> "Export ${batchHooks.size} selected clips"
                        })
                    }
                }
            }
            items(hooks, key = { it.id }) { hook ->
                ReviewClipCard(
                    hook = hook,
                    active = selectedHook?.id == hook.id,
                    inBatch = hook.id in batchSelection,
                    busy = busy,
                    onChoose = { onChoose(hook.id) },
                    onBatchChange = { checked ->
                        batchSelection = if (checked) (batchSelection + hook.id).distinct() else batchSelection - hook.id
                    },
                    onDelete = { deletingId = hook.id },
                )
            }
            if (error == null) {
                item {
                    TextButton(onClick = onReanalyze, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Analyze again")
                    }
                }
            }
        }
    }

    if (creatingClip) {
        AlertDialog(
            onDismissRequest = { creatingClip = false },
            title = { Text("Create a clip?") },
            text = { Text("Add a clip from this video, then adjust its timing, framing, and captions in the editor.") },
            confirmButton = {
                TextButton(onClick = { creatingClip = false; onCreateClip() }, enabled = !busy) { Text("Create clip") }
            },
            dismissButton = { TextButton(onClick = { creatingClip = false }) { Text("Cancel") } },
        )
    }
    hooks.firstOrNull { it.id == deletingId }?.let { hook ->
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("Delete clip?") },
            text = { Text("Remove “${hook.title}” from this project? The source video and exported files are kept.") },
            confirmButton = {
                TextButton(onClick = { deletingId = null; onDeleteClip(hook.id) }, enabled = !busy) { Text("Delete clip") }
            },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReviewClipCard(
    hook: HookSuggestion,
    active: Boolean,
    inBatch: Boolean,
    busy: Boolean,
    onChoose: () -> Unit,
    onBatchChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = if (active) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(hook.title, fontWeight = FontWeight.SemiBold)
            if (active) Text("Previewing", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            Text(
                "${formatClipTime(hook.startMs)} – ${formatClipTime(hook.endMs)}",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hook.reason.isNotBlank()) {
                Text(hook.reason, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "${hook.captions.size} captions · ${formatClipTime(hook.endMs - hook.startMs)} clip",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = inBatch,
                    onCheckedChange = onBatchChange,
                    enabled = !busy,
                    modifier = Modifier.semantics { contentDescription = "Include ${hook.title} in batch export" },
                )
                Text("Include in batch export", style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onChoose, enabled = !busy && !active, modifier = Modifier.weight(1f)) {
                    Text(if (active) "Previewing" else "Preview clip")
                }
                TextButton(onClick = onDelete, enabled = !busy) { Text("Delete") }
            }
        }
    }
}
