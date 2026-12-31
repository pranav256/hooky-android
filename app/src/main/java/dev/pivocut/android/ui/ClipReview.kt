package dev.pivocut.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.JobRecord

@Composable
internal fun ClipReview(
    source: ImportedSource, project: ProjectRecord, hooks: List<HookSuggestion>, selectedId: String?, error: String?, busy: Boolean,
    onChoose: (String) -> Unit, onEditHook: (String, EditorPanel) -> Unit, onReanalyze: () -> Unit, onCreateClip: () -> Unit,
    onDeleteClip: (String) -> Unit, onImportCaptions: () -> Unit, onBatchExport: (List<HookSuggestion>) -> Unit,
    onDraftExport: (HookSuggestion) -> Unit, studioJob: JobRecord?, onCancel: () -> Unit,
    onCoverChange: (HookSuggestion) -> Unit, onSaveCover: (CoverRequest) -> Unit,
) {
    var batchSelection by rememberSaveable(project.id) { mutableStateOf(emptyList<String>()) }
    var creatingClip by rememberSaveable(project.id) { mutableStateOf(false) }
    var deletingId by rememberSaveable(project.id) { mutableStateOf<String?>(null) }
    var showPreview by rememberSaveable(project.id) { mutableStateOf(error == null && !busy && hooks.isNotEmpty()) }
    val selectedHook = hooks.firstOrNull { it.id == selectedId } ?: hooks.firstOrNull()
    val batchHooks = hooks.filter { it.id in batchSelection }
    val selected = batchHooks.ifEmpty { hooks }
    val outputs = remember(project, selected) { PivocutDomain.uniqueExports(project, selected) }
    val allSelected = hooks.isNotEmpty() && batchHooks.size == hooks.size
    val sourceCaptionCount = remember(project.sourceCaptionsJson) { decodeCues(project.sourceCaptionsJson).size }

    LazyVerticalGrid(columns = GridCells.Adaptive(270.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (studioJob != null) item(span = { GridItemSpan(maxLineSpan) }) {
            StudioProgress(studioJob, onCancel)
        } else if (busy) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Updating clips…", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (error != null) item(span = { GridItemSpan(maxLineSpan) }) {
            PaperPanel(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                Text("Your clips are safe.", style = MaterialTheme.typography.titleLarge)
                Text(error, color = MaterialTheme.colorScheme.error)
                Text("Keep editing, or retry using your saved work.", style = MaterialTheme.typography.bodySmall)
                TextButton(onReanalyze, enabled = !busy) { Text("Retry analysis") }
            }
        }
        if (selectedHook != null) item(key = "cover-review", span = { GridItemSpan(maxLineSpan) }) {
            key(project.id, selectedHook.id) {
                CoverReview(source, hooks, selectedHook, busy, onChoose, { showPreview = true }, onCoverChange, onSaveCover)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AnalogRule()
                StoryTitle("All clips", MaterialTheme.typography.headlineMedium)
                Text("${formatClipTime(source.durationMs)} · $sourceCaptionCount source captions · Original kept", style = MaterialTheme.typography.labelSmall,
                    color = AnalogColors.Muted)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onImportCaptions, Modifier.weight(1f), enabled = !busy) { Text("Subtitles") }
                    TextButton({ creatingClip = true }, Modifier.weight(1f), enabled = !busy) { Text("Create clip") }
                    TextButton(onReanalyze, Modifier.weight(1f), enabled = !busy) { Text("Find again") }
                }
            }
        }
        if (hooks.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            PaperPanel(Modifier.fillMaxWidth()) {
                Text("No clips yet", style = MaterialTheme.typography.headlineSmall)
                Text("Make clips automatically, or set a cut’s timing yourself.", color = AnalogColors.Muted)
                StampButton("Make clips", onReanalyze, enabled = !busy)
            }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    if (outputs.size < selected.size) Text("Identical video edits export once. Save each cover separately.",
                        style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val export: @Composable (Modifier) -> Unit = { modifier ->
                            val label = if (outputs.size == 1) "Export 1 clip" else "Export ${outputs.size} clips"
                            StampButton("$label →", { onBatchExport(selected) }, modifier, enabled = !busy)
                        }
                        if (maxWidth >= 600.dp) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ batchSelection = if (allSelected) emptyList() else hooks.map { it.id } }, enabled = !busy) { Text(if (allSelected) "Uncheck all" else "Check all") }
                            Text("${batchHooks.size} checked", style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
                            Spacer(Modifier.weight(1f))
                            export(Modifier)
                        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ batchSelection = if (allSelected) emptyList() else hooks.map { it.id } }, enabled = !busy) { Text(if (allSelected) "Uncheck all" else "Check all") }
                                Text("${batchHooks.size} checked", style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
                            }
                            export(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            itemsIndexed(hooks, key = { _, hook -> hook.id }) { index, hook ->
                Surface(shape = RoundedCornerShape(16.dp), color = AnalogColors.Card,
                    border = BorderStroke(if (selectedId == hook.id) 2.dp else 1.dp, if (selectedId == hook.id) AnalogColors.Accent else AnalogColors.Rule)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("CUT ${index.plus(1).toString().padStart(2, '0')}", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
                            Checkbox(hook.id in batchSelection, { checked -> batchSelection = if (checked) (batchSelection + hook.id).distinct() else batchSelection - hook.id },
                                enabled = !busy, modifier = Modifier.semantics { contentDescription = "Include ${hook.title} in export" })
                        }
                        Box {
                            SourceThumbnail(source.localUri.toString(), hook.startMs, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
                            PaperTag("${(hook.endMs - hook.startMs) / 1000}s", Modifier.align(Alignment.BottomEnd).padding(8.dp))
                        }
                        Text(hook.cover?.headline ?: hook.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${formatClipTime(hook.startMs)} – ${formatClipTime(hook.endMs)}", style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
                        if (hook.reason.isNotBlank()) Text(hook.reason, style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        AnalogRule()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton({ onChoose(hook.id); showPreview = true }, enabled = !busy, shape = RoundedCornerShape(50)) { Text("Preview") }
                            TextButton({ onEditHook(hook.id, EditorPanel.CLIP) }, enabled = !busy) { Text("Edit") }
                            Spacer(Modifier.weight(1f))
                            TextButton({ deletingId = hook.id }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Delete", color = AnalogColors.Muted) }
                        }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnalogRule()
                    Text("Check Exports for video progress. Save cover creates a separate 1080 × 1920 PNG.", style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted)
                }
            }
        }
    }

    if (showPreview && selectedHook != null && studioJob == null) Dialog(onDismissRequest = { showPreview = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = AnalogColors.Paper) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val close = { showPreview = false }
                val edit: (EditorPanel) -> Unit = { panel -> close(); onEditHook(selectedHook.id, panel) }
                val draft = { close(); onDraftExport(selectedHook) }
                if (maxWidth >= 660.dp || maxHeight < 490.dp) {
                    Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.weight(1f).fillMaxHeight())
                        LazyColumn(Modifier.weight(1f)) { item {
                            TextButton(close) { Text("All clips") }
                            if (hooks.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ adjacentClip(hooks, selectedHook.id, -1)?.let { onChoose(it.id) } }, enabled = !busy) { Text("Previous") }
                                Text("${hooks.indexOf(selectedHook) + 1} / ${hooks.size}")
                                TextButton({ adjacentClip(hooks, selectedHook.id, 1)?.let { onChoose(it.id) } }, enabled = !busy) { Text("Next") }
                            }
                            PreviewNotes(selectedHook, busy, { edit(EditorPanel.CLIP) }, draft)
                            StampButton("Export", { close(); onBatchExport(listOf(selectedHook)) }, enabled = !busy)
                        } }
                    }
                } else {
                    val review = ReviewActions(hooks, busy, onChoose, close, edit, draft) {
                        close(); onBatchExport(listOf(selectedHook))
                    }
                    ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.fillMaxSize(), review)
                }
            }
        }
    }
    if (creatingClip) AlertDialog(onDismissRequest = { creatingClip = false }, title = { Text("Create a clip?") },
        text = { Text("Add a cut from this video, then adjust its timing, framing and captions.") },
        confirmButton = { TextButton({ creatingClip = false; onCreateClip() }, enabled = !busy) { Text("Create clip") } },
        dismissButton = { TextButton({ creatingClip = false }) { Text("Cancel") } })
    hooks.firstOrNull { it.id == deletingId }?.let { hook ->
        AlertDialog(onDismissRequest = { deletingId = null }, title = { Text("Delete clip?") },
            text = { Text("Remove “${hook.title}” from this project? Your source and exported files are kept.") },
            confirmButton = { TextButton({ deletingId = null; onDeleteClip(hook.id) }, enabled = !busy) { Text("Delete clip") } },
            dismissButton = { TextButton({ deletingId = null }) { Text("Cancel") } })
    }
}

@Composable
private fun PreviewNotes(hook: HookSuggestion, busy: Boolean, onEdit: () -> Unit, onDraft: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        StoryTitle(hook.title, MaterialTheme.typography.headlineMedium)
        Text("${formatClipTime(hook.startMs)} – ${formatClipTime(hook.endMs)}", style = MaterialTheme.typography.labelSmall)
        if (hook.reason.isNotBlank()) Text(hook.reason, color = AnalogColors.Muted)
        AnalogRule()
        Text("From the conversation", style = MaterialTheme.typography.titleLarge)
        hook.captions.distinctBy { it.text }.take(4).forEach { cue ->
            Text(cue.text, style = MaterialTheme.typography.bodyMedium, color = AnalogColors.Muted)
        }
        StampButton("Edit this clip", onEdit, enabled = !busy)
        TextButton(onDraft, enabled = !busy) { Text("Render a 10-second draft") }
    }
}
