package dev.hooky.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.storage.ProjectRecord

private data class CaptionDraft(val id: Long, val start: String, val end: String, val text: String)
private enum class EditorPanel(val label: String) { CLIP("Clip"), CAPTIONS("Captions"), FRAMING("Framing") }

private val captionPresets = listOf(
    "gold" to "Gold",
    "default" to "White",
    "clean" to "Clean",
    "minimal" to "Minimal",
    "yellow" to "Yellow",
    "emerald" to "Emerald",
    "crimson" to "Crimson",
    "none" to "Off",
)

@Composable
internal fun ClipEditor(
    project: ProjectRecord,
    source: ImportedSource,
    hook: HookSuggestion,
    domain: HookyDomain?,
    domainAvailable: Boolean,
    exportError: String?,
    onBack: () -> Unit,
    onUpdate: (HookSuggestion) -> Unit,
    onExport: (ProjectRecord, HookSuggestion) -> Unit,
    onSave: ((ProjectRecord, HookSuggestion) -> Unit)? = null,
    onDraftExport: ((ProjectRecord, HookSuggestion) -> Unit)? = null,
) {
    var title by remember(project.id, hook.id) { mutableStateOf(hook.title) }
    var start by remember(project.id, hook.id) { mutableStateOf(formatClipTime(hook.startMs)) }
    var end by remember(project.id, hook.id) { mutableStateOf(formatClipTime(hook.endMs)) }
    var cropX by remember(project.id, hook.id) { mutableFloatStateOf(hook.cropX) }
    var cropY by remember(project.id, hook.id) { mutableFloatStateOf(hook.cropY) }
    var framing by remember(project.id, hook.id) { mutableStateOf(if (project.framing == "fit") "fit" else "center") }
    var captionStyle by remember(project.id, hook.id) { mutableStateOf(project.captionStyle) }
    val selectedCaptionStyle = when (captionStyle) {
        "titanium" -> "gold"
        "hormozi" -> "yellow"
        else -> captionStyle
    }
    var captions by remember(project.id, hook.id) {
        mutableStateOf(hook.captions.mapIndexed { index, cue ->
            CaptionDraft(index.toLong(), formatClipTime(cue.startMs), formatClipTime(cue.endMs), cue.text)
        })
    }
    var nextCaptionId by remember(project.id, hook.id) { mutableStateOf(hook.captions.size.toLong()) }
    var editError by remember(project.id, hook.id) { mutableStateOf<String?>(null) }
    var saveMessage by remember(project.id, hook.id) { mutableStateOf<String?>(null) }
    var panel by rememberSaveable(project.id, hook.id) { mutableStateOf(EditorPanel.CLIP) }
    val canEdit = domainAvailable && domain != null
    val sourceEnd = project.durationMs.coerceAtLeast(1L)
    val parsedStart = parseClipTime(start)
    val parsedEnd = parseClipTime(end)
    val clipTimingError = timingError(parsedStart, parsedEnd, project.durationMs)
    val previewHook = hook.copy(
        title = title,
        startMs = if (clipTimingError == null) parsedStart!! else hook.startMs,
        endMs = if (clipTimingError == null) parsedEnd!! else hook.endMs,
        cropX = cropX,
        cropY = cropY,
        captions = captions.mapNotNull { cue ->
            val cueStart = parseClipTime(cue.start)
            val cueEnd = parseClipTime(cue.end)
            if (timingError(cueStart, cueEnd, project.durationMs) == null) {
                CaptionCueUi(cueStart!!, cueEnd!!, cue.text)
            } else null
        }.sortedBy { it.startMs },
    )

    fun clearFeedback() {
        editError = null
        saveMessage = null
    }

    fun updateCaption(index: Int, updated: CaptionDraft) {
        captions = captions.toMutableList().also { it[index] = updated }
        clearFeedback()
    }

    fun commitFields(): Pair<ProjectRecord, HookSuggestion>? {
        val bridge = domain
        if (bridge == null || !domainAvailable) {
            editError = "Clip editing is unavailable in this build."
            return null
        }
        if (title.isBlank() || title.length > 100) {
            editError = "Keep the hook title non-empty and at most 100 characters."
            return null
        }
        if (clipTimingError != null) {
            editError = clipTimingError
            return null
        }
        val cues = captions.mapIndexed { index, cue ->
            val cueStart = parseClipTime(cue.start)
            val cueEnd = parseClipTime(cue.end)
            val cueError = timingError(cueStart, cueEnd, project.durationMs)
            if (cueError != null) {
                editError = "Caption ${index + 1}: $cueError"
                return null
            }
            if (cue.text.isBlank() || cue.text.length > 1_000) {
                editError = "Caption ${index + 1}: keep the text non-empty and under 1,000 characters."
                return null
            }
            CaptionCueUi(cueStart!!, cueEnd!!, cue.text)
        }.sortedBy { it.startMs }
        val updatedHook = hook.copy(
            title = title,
            startMs = parsedStart!!,
            endMs = parsedEnd!!,
            cropX = cropX,
            cropY = cropY,
            captions = captionsInRange(cues, parsedStart, parsedEnd),
        )
        val updatedProject = project.copy(framing = framing, cropX = cropX, cropY = cropY, captionStyle = captionStyle)
        val validation = bridge.validateClip(updatedHook, project.durationMs)
            ?: bridge.validateProject(updatedProject, listOf(updatedHook))
        if (validation != null) {
            editError = validation
            return null
        }
        editError = null
        return updatedProject to updatedHook
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 840.dp
    val phonePreviewHeight = maxHeight.times(0.46f).coerceAtMost(440.dp)
    val preview: @Composable (Modifier) -> Unit = { modifier ->
        PaperPanel(modifier) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("THIS IS THE BIT.", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
                PaperTag("${formatClipTime(previewHook.endMs - previewHook.startMs)} CUT")
            }
            ClipPreview(source, previewHook, framing, captionStyle,
                Modifier.fillMaxWidth().weight(1f))
        }
    }
    val fields: @Composable (Modifier) -> Unit = { modifier ->
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            TextButton(onBack) { Text("← Back to moments") }
            AnalogPageTitle("YOUR VIDEO. YOUR FINAL CALL.", "MAKE\nTHE CUT.", source.title)
            if (wide) EditorPanelDock(panel, { panel = it }, vertical = false)
        }
        if (panel == EditorPanel.CLIP) {
        item {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it; clearFeedback() },
                label = { Text("Hook title") },
                singleLine = true,
                enabled = canEdit,
                isError = title.isBlank() || title.length > 100,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            AnalogRule()
            Text("Clip timing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Times refer to the original video. Use m:ss.SSS or h:mm:ss.SSS.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Source duration: ${formatClipTime(project.durationMs)}", fontFamily = FontFamily.Monospace)
        }
        item {
            ClipTimeField("Clip start", start, { start = it; clearFeedback() }, canEdit,
                0L, ((parsedEnd ?: hook.endMs) - 1L).coerceIn(0L, sourceEnd - 1L))
        }
        item {
            ClipTimeField("Clip end", end, { end = it; clearFeedback() }, canEdit,
                (parsedStart ?: hook.startMs).coerceIn(0L, sourceEnd - 1L) + 1L, sourceEnd)
            if (clipTimingError != null) Text(clipTimingError, color = MaterialTheme.colorScheme.error)
        }
        }
        if (panel == EditorPanel.FRAMING) {
        item {
            AnalogRule()
            Text("Framing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EditorChoice("Crop to fill", framing == "center", canEdit, Modifier.weight(1f)) { framing = "center"; clearFeedback() }
                EditorChoice("Fit whole video", framing == "fit", canEdit, Modifier.weight(1f)) { framing = "fit"; clearFeedback() }
            }
            if (framing == "fit") Text("Keeps the whole frame inside the portrait output.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (framing == "center") {
            item {
                Text("Horizontal crop position", style = MaterialTheme.typography.labelLarge)
                Slider(cropX, { cropX = it; clearFeedback() }, valueRange = 0f..1f, enabled = canEdit)
                Text("Vertical crop position", style = MaterialTheme.typography.labelLarge)
                Slider(cropY, { cropY = it; clearFeedback() }, valueRange = 0f..1f, enabled = canEdit)
                TextButton({ cropX = 0.5f; cropY = 0.5f; clearFeedback() }, enabled = canEdit) { Text("Center crop") }
            }
        }
        }
        if (panel == EditorPanel.CAPTIONS) {
        item {
            AnalogRule()
            Text("Captions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Caption style", style = MaterialTheme.typography.labelLarge)
            PaperPanel(Modifier.fillMaxWidth()) {
                captionPresets.chunked(2).forEach { presets ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        presets.forEach { (style, label) ->
                            EditorChoice(label, selectedCaptionStyle == style, canEdit, Modifier.weight(1f)) {
                                captionStyle = style
                                clearFeedback()
                            }
                        }
                    }
                }
            }
            val selectedLabel = captionPresets.firstOrNull { it.first == selectedCaptionStyle }?.second ?: captionStyle
            Text("Selected: $selectedLabel", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${captions.size} captions. Edit text and source timestamps below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Saving keeps captions inside this clip. Captions outside it are excluded, and overlapping captions are trimmed.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        itemsIndexed(captions, key = { _, cue -> cue.id }) { index, cue ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Caption ${index + 1}", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = cue.text,
                    onValueChange = { updateCaption(index, cue.copy(text = it)) },
                    label = { Text("Caption text") },
                    enabled = canEdit,
                    isError = cue.text.isBlank() || cue.text.length > 1_000,
                    minLines = 1,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                ClipTimeField("Caption start", cue.start, { updateCaption(index, cue.copy(start = it)) }, canEdit,
                    0L, ((parseClipTime(cue.end) ?: sourceEnd) - 1L).coerceIn(0L, sourceEnd - 1L), fineOnly = true)
                ClipTimeField("Caption end", cue.end, { updateCaption(index, cue.copy(end = it)) }, canEdit,
                    (parseClipTime(cue.start) ?: 0L).coerceIn(0L, sourceEnd - 1L) + 1L, sourceEnd, fineOnly = true)
                val cueError = timingError(parseClipTime(cue.start), parseClipTime(cue.end), project.durationMs)
                if (cueError != null) Text(cueError, color = MaterialTheme.colorScheme.error)
                TextButton({ captions = captions.filterNot { it.id == cue.id }; clearFeedback() }, enabled = canEdit) { Text("Remove caption ${index + 1}") }
            }
        }
        item {
            OutlinedButton(onClick = {
                val clipStart = parsedStart
                val clipEnd = parsedEnd
                if (clipTimingError != null || clipStart == null || clipEnd == null) {
                    editError = "Set valid clip timing before adding a caption."
                } else {
                    val lastEnd = captions.mapNotNull { parseClipTime(it.end) }.maxOrNull() ?: clipStart
                    val cueStart = lastEnd.coerceAtLeast(clipStart)
                    if (cueStart >= clipEnd) {
                        editError = "Shorten or remove the last caption to make space for another."
                    } else {
                        val cueEnd = shiftClipTime(cueStart, 2_000L, cueStart, clipEnd)
                        captions = captions + CaptionDraft(nextCaptionId++, formatClipTime(cueStart), formatClipTime(cueEnd), "New caption")
                        clearFeedback()
                    }
                }
            }, enabled = canEdit, modifier = Modifier.fillMaxWidth()) { Text("Add caption") }
        }
        }
        item {
            if (!canEdit) Text("Editing and export are unavailable in this build.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (editError != null) Text(editError!!, color = MaterialTheme.colorScheme.error)
            if (exportError != null) Text(exportError, color = MaterialTheme.colorScheme.error)
            if (saveMessage != null) Text(saveMessage!!, color = MaterialTheme.colorScheme.primary)
            if (onDraftExport != null) {
                OutlinedButton(onClick = {
                    commitFields()?.let { (updatedProject, updatedHook) -> onDraftExport(updatedProject, updatedHook) }
                }, enabled = canEdit, modifier = Modifier.fillMaxWidth()) { Text("10-second preview") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = {
                    commitFields()?.let { (updatedProject, updatedHook) ->
                        if (onSave != null) onSave(updatedProject, updatedHook) else onUpdate(updatedHook)
                        saveMessage = "Draft updated."
                    }
                }, enabled = canEdit, modifier = Modifier.weight(1f)) { Text("Save draft") }
                StampButton("Export clip →", { commitFields()?.let { (updatedProject, updatedHook) -> onExport(updatedProject, updatedHook) } },
                    enabled = canEdit, modifier = Modifier.weight(1f))
            }
        }
    }
    }
    if (wide) Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        fields(Modifier.weight(1f).fillMaxHeight())
        preview(Modifier.weight(1.1f).fillMaxHeight().padding(vertical = 16.dp))
    } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Box(Modifier.fillMaxWidth().height(phonePreviewHeight)) {
            preview(Modifier.fillMaxSize().padding(top = 12.dp, end = 12.dp, bottom = 8.dp))
            Surface(Modifier.align(Alignment.CenterEnd), color = AnalogColors.Paper, border = androidx.compose.foundation.BorderStroke(2.dp, AnalogColors.Ink)) {
                EditorPanelDock(panel, { panel = it }, vertical = true)
            }
        }
        fields(Modifier.fillMaxWidth().weight(1f))
    }
    }
}

@Composable
private fun EditorPanelDock(panel: EditorPanel, onPanel: (EditorPanel) -> Unit, vertical: Boolean) {
    val choice: @Composable (EditorPanel, Modifier) -> Unit = { item, modifier ->
        TextButton({ onPanel(item) }, modifier.heightIn(min = 48.dp).semantics { selected = panel == item }, shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                containerColor = if (panel == item) AnalogColors.Accent else AnalogColors.Paper,
                contentColor = if (panel == item) AnalogColors.OnAccent else AnalogColors.Ink,
            )) { Text(item.label, style = MaterialTheme.typography.labelMedium) }
    }
    if (vertical) Column(Modifier.padding(3.dp)) { EditorPanel.values().forEach { choice(it, Modifier.widthIn(min = 76.dp)) } }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { EditorPanel.values().forEach { choice(it, Modifier.weight(1f)) } }
}

private fun timingError(startMs: Long?, endMs: Long?, sourceDurationMs: Long): String? = when {
    startMs == null || endMs == null -> "Enter a valid time, such as 1:23.450."
    startMs >= endMs -> "End must be after start."
    endMs > sourceDurationMs -> "Keep the time range within the source video."
    else -> null
}

@Composable
private fun ClipTimeField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    minimumMs: Long,
    maximumMs: Long,
    fineOnly: Boolean = false,
) {
    Column {
        OutlinedTextField(value, onValueChange, label = { Text(label) }, enabled = enabled,
            singleLine = true, isError = parseClipTime(value) == null, modifier = Modifier.fillMaxWidth())
        val steps = if (fineOnly) listOf(-100L to "−0.1 s", 100L to "+0.1 s") else listOf(
            -1_000L to "−1 s", -100L to "−0.1 s", 100L to "+0.1 s", 1_000L to "+1 s",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            steps.forEach { (delta, text) ->
                TextButton(onClick = {
                    onValueChange(formatClipTime(shiftClipTime(parseClipTime(value) ?: minimumMs, delta, minimumMs, maximumMs)))
                }, enabled = enabled, modifier = Modifier.weight(1f)) { Text(text) }
            }
        }
    }
}

@Composable
private fun EditorChoice(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick, enabled = enabled, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick, enabled = enabled, modifier = modifier) { Text(label) }
}
