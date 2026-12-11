package dev.hooky.android.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.storage.ProjectRecord

@Composable
internal fun ClipReview(
    source: ImportedSource, project: ProjectRecord, hooks: List<HookSuggestion>, selectedId: String?, error: String?, busy: Boolean,
    onChoose: (String) -> Unit, onEditHook: (String) -> Unit, onReanalyze: () -> Unit, onCreateClip: () -> Unit,
    onDeleteClip: (String) -> Unit, onImportCaptions: () -> Unit, onBatchExport: (List<HookSuggestion>) -> Unit,
    onDraftExport: (HookSuggestion) -> Unit,
) {
    var batchSelection by rememberSaveable(project.id) { mutableStateOf(emptyList<String>()) }
    var creatingClip by rememberSaveable(project.id) { mutableStateOf(false) }
    var deletingId by rememberSaveable(project.id) { mutableStateOf<String?>(null) }
    var showPreview by rememberSaveable(project.id) { mutableStateOf(false) }
    val selectedHook = hooks.firstOrNull { it.id == selectedId }
    val batchHooks = hooks.filter { it.id in batchSelection }
    val allSelected = hooks.isNotEmpty() && batchHooks.size == hooks.size
    val sourceCaptionCount = remember(project.sourceCaptionsJson) { decodeCues(project.sourceCaptionsJson).size }

    LazyVerticalGrid(columns = GridCells.Adaptive(270.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    AnalogPageTitle("TODAY’S GOOD STUFF", "Your contact sheet.",
                        "${hooks.size} ${if (hooks.size == 1) "moment" else "moments"} from this roll.", Modifier.weight(1f))
                    PaperTag("${hooks.size.toString().padStart(2, '0')}\nCUTS")
                }
                AnalogRule()
                Text("${formatClipTime(source.durationMs)} · $sourceCaptionCount source captions · Original kept", style = MaterialTheme.typography.labelSmall,
                    color = AnalogColors.Muted)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onImportCaptions, enabled = !busy) { Text("Subtitles") }
                    TextButton({ creatingClip = true }, enabled = !busy) { Text("＋ Create clip") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onReanalyze, enabled = !busy) { Text("Find again") }
                }
            }
        }
        if (busy) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Updating your roll…", style = MaterialTheme.typography.bodySmall)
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
        if (hooks.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            PaperPanel(Modifier.fillMaxWidth()) {
                Text("A blank sheet. A good beginning.", style = MaterialTheme.typography.headlineSmall)
                Text("Make clips automatically, or set a cut’s timing yourself.", color = AnalogColors.Muted)
                StampButton("Make clips", onReanalyze, enabled = !busy)
            }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val export: @Composable (Modifier) -> Unit = { modifier ->
                        StampButton(if (batchHooks.isEmpty()) "Export all ${hooks.size} clips →" else "Export ${batchHooks.size} checked →",
                            { onBatchExport(batchHooks.ifEmpty { hooks }) }, modifier, enabled = !busy)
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
            itemsIndexed(hooks, key = { _, hook -> hook.id }) { index, hook ->
                Surface(shape = RoundedCornerShape(4.dp), color = AnalogColors.Card,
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
                        Text(hook.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${formatClipTime(hook.startMs)} – ${formatClipTime(hook.endMs)}", style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
                        if (hook.reason.isNotBlank()) Text(hook.reason, style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        AnalogRule()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton({ onChoose(hook.id); showPreview = true }, enabled = !busy, shape = RoundedCornerShape(4.dp)) { Text("Preview") }
                            TextButton({ onEditHook(hook.id) }, enabled = !busy) { Text("Edit") }
                            Spacer(Modifier.weight(1f))
                            TextButton({ deletingId = hook.id }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Delete", color = AnalogColors.Muted) }
                        }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnalogRule()
                    Text("CUT. CAPTION. KEEP.", style = MaterialTheme.typography.labelLarge)
                    Text("Automatic exports are waiting in Exports. Your original stays with you.", style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted)
                }
            }
        }
    }

    if (showPreview && selectedHook != null) Dialog(onDismissRequest = { showPreview = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 920.dp).fillMaxWidth().fillMaxHeight(0.9f), color = AnalogColors.Card,
            shape = RoundedCornerShape(6.dp), border = BorderStroke(1.dp, AnalogColors.Rule)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("THE VIEWING ROOM", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    TextButton({ showPreview = false }) { Text("Close ×") }
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                    if (maxWidth >= 660.dp) Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.weight(1f).fillMaxHeight())
                        LazyColumn(Modifier.weight(1f)) { item { PreviewNotes(selectedHook, busy, { showPreview = false; onEditHook(selectedHook.id) }, { onDraftExport(selectedHook) }) } }
                    } else Column {
                        ClipPreview(source, selectedHook, project.framing, project.captionStyle, Modifier.weight(1f).fillMaxWidth())
                        Text(selectedHook.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton({ showPreview = false; onEditHook(selectedHook.id) }) { Text("Edit clip") }
                            TextButton({ onDraftExport(selectedHook) }) { Text("Render draft") }
                        }
                    }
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
            text = { Text("Remove “${hook.title}” from this roll? Your source and exported files are kept.") },
            confirmButton = { TextButton({ deletingId = null; onDeleteClip(hook.id) }, enabled = !busy) { Text("Delete clip") } },
            dismissButton = { TextButton({ deletingId = null }) { Text("Cancel") } })
    }
}

@Composable
private fun PreviewNotes(hook: HookSuggestion, busy: Boolean, onEdit: () -> Unit, onDraft: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(hook.title, style = MaterialTheme.typography.headlineMedium)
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
