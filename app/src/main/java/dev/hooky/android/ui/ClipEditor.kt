package dev.hooky.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import dev.hooky.android.R
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.storage.ProjectRecord

private data class CaptionDraft(val id: Long, val start: String, val end: String, val text: String) {
    val startMs = parseClipTime(start)
    val endMs = parseClipTime(end)
    val cue = if (startMs != null && endMs != null) CaptionCueUi(startMs, endMs, text) else null

    fun withCue(cue: CaptionCueUi) = copy(start = formatClipTime(cue.startMs), end = formatClipTime(cue.endMs), text = cue.text)
}
internal enum class EditorPanel(val label: String, val icon: Int) {
    CLIP("Trim", R.drawable.ic_trim), CAPTIONS("Captions", R.drawable.ic_captions), FRAMING("Framing", R.drawable.ic_crop),
}

@Composable
internal fun ClipTools(active: EditorPanel?, enabled: Boolean, onPanel: (EditorPanel) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EditorPanel.entries.forEach { tool ->
            val current = active == tool
            IconButton({ onPanel(tool) }, enabled = enabled,
                modifier = Modifier.size(48.dp).border(1.dp, Color.White.copy(alpha = .32f), CircleShape)
                    .semantics { selected = current },
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = if (current) AnalogColors.Accent else AnalogColors.Paper.copy(alpha = .74f),
                    contentColor = if (current) AnalogColors.OnAccent else AnalogColors.Ink,
                )) { Icon(painterResource(tool.icon), tool.label) }
        }
    }
}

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
    initialPanel: EditorPanel,
    exportError: String?,
    onBack: () -> Unit,
    onExport: (ProjectRecord, HookSuggestion) -> Unit,
    onSave: (ProjectRecord, HookSuggestion) -> Unit,
    onDraftExport: (ProjectRecord, HookSuggestion) -> Unit,
    onExportCaptions: (String) -> Unit,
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
    var captionUndo by remember(project.id, hook.id) { mutableStateOf<List<CaptionDraft>?>(null) }
    var editError by remember(project.id, hook.id) { mutableStateOf<String?>(null) }
    var saveMessage by remember(project.id, hook.id) { mutableStateOf<String?>(null) }
    var panel by rememberSaveable(project.id, hook.id) { mutableStateOf(initialPanel) }
    val sourceEnd = project.durationMs.coerceAtLeast(1L)
    val parsedStart = remember(start) { parseClipTime(start) }
    val parsedEnd = remember(end) { parseClipTime(end) }
    val clipTimingError = timingError(parsedStart, parsedEnd, project.durationMs)
    val cues = remember(captions, project.durationMs) {
        captions.mapNotNull { draft ->
            if (timingError(draft.startMs, draft.endMs, project.durationMs) == null) draft.cue else null
        }.sortedBy { it.startMs }
    }
    val previewHook = hook.copy(
        startMs = if (clipTimingError == null) parsedStart!! else hook.startMs,
        endMs = if (clipTimingError == null) parsedEnd!! else hook.endMs,
        cropX = cropX,
        cropY = cropY,
        captions = cues,
    )

    fun clearFeedback() {
        editError = null
        saveMessage = null
    }

    fun updateCaption(index: Int, updated: CaptionDraft) {
        captions = captions.toMutableList().also { it[index] = updated }
        captionUndo = null
        clearFeedback()
    }

    fun applyCaptionTool(updated: List<CaptionDraft>, message: String) {
        captionUndo = captions
        captions = updated
        clearFeedback()
        saveMessage = message
    }

    fun commitFields(): Pair<ProjectRecord, HookSuggestion>? {
        if (title.isBlank() || title.length > 100) {
            editError = "Keep the hook title non-empty and at most 100 characters."
            return null
        }
        if (clipTimingError != null) {
            editError = clipTimingError
            return null
        }
        captions.forEachIndexed { index, cue ->
            val cueError = timingError(cue.startMs, cue.endMs, project.durationMs)
            if (cueError != null) {
                editError = "Caption ${index + 1}: $cueError"
                return null
            }
            if (!HookyDomain.isValidCaptionText(cue.text)) {
                editError = "Caption ${index + 1} needs 1 to 1,000 characters and cannot contain null characters."
                return null
            }
        }
        val updatedHook = previewHook.copy(
            title = title,
            captions = captionsInRange(cues, previewHook.startMs, previewHook.endMs),
        )
        val updatedProject = project.copy(framing = framing, cropX = cropX, cropY = cropY, captionStyle = captionStyle)
        val validation = HookyDomain.validateProject(updatedProject, listOf(updatedHook))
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
        Column(modifier) {
            if (wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Preview", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
                PaperTag("${formatClipTime(previewHook.endMs - previewHook.startMs)} CUT")
            }
            ClipPreview(source, previewHook, framing, captionStyle,
                Modifier.fillMaxWidth().weight(1f),
                onTrim = if (panel == EditorPanel.CLIP && clipTimingError == null) {
                    { updated ->
                        start = formatClipTime(updated.startMs)
                        end = formatClipTime(updated.endMs)
                        clearFeedback()
                    }
                } else null)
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
            AnalogPageTitle("STUDIO", "Edit clip", source.title)
            if (wide || phonePreviewHeight < 280.dp) EditorPanelDock(panel) { panel = it }
        }
        if (panel == EditorPanel.CLIP) {
        item {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it; clearFeedback() },
                label = { Text("Hook title") },
                singleLine = true,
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
            ClipTimeField("Clip start", start, parsedStart, { start = it; clearFeedback() },
                0L, ((parsedEnd ?: hook.endMs) - 1L).coerceIn(0L, sourceEnd - 1L))
        }
        item {
            ClipTimeField("Clip end", end, parsedEnd, { end = it; clearFeedback() },
                (parsedStart ?: hook.startMs).coerceIn(0L, sourceEnd - 1L) + 1L, sourceEnd)
            if (clipTimingError != null) Text(clipTimingError, color = MaterialTheme.colorScheme.error)
        }
        }
        if (panel == EditorPanel.FRAMING) {
        item {
            AnalogRule()
            Text("Framing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EditorChoice("Crop to fill", framing == "center", Modifier.weight(1f)) { framing = "center"; clearFeedback() }
                EditorChoice("Fit whole video", framing == "fit", Modifier.weight(1f)) { framing = "fit"; clearFeedback() }
            }
            if (framing == "fit") Text("Keeps the whole frame inside the portrait output.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (framing == "center") {
            item {
                Text("Horizontal crop position", style = MaterialTheme.typography.labelLarge)
                Slider(cropX, { cropX = it; clearFeedback() }, valueRange = 0f..1f)
                Text("Vertical crop position", style = MaterialTheme.typography.labelLarge)
                Slider(cropY, { cropY = it; clearFeedback() }, valueRange = 0f..1f)
                TextButton({ cropX = 0.5f; cropY = 0.5f; clearFeedback() }) { Text("Center crop") }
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
                            EditorChoice(label, selectedCaptionStyle == style, Modifier.weight(1f)) {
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
            if (editError != null) Text(editError!!, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            OutlinedButton(onClick = {
                commitFields()?.second?.let { clip ->
                    try { onExportCaptions(captionSrt(clip.captions, clip.startMs, clip.endMs)) }
                    catch (error: IllegalArgumentException) { editError = error.message }
                }
            }, enabled = captions.isNotEmpty() && clipTimingError == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Save SRT") }
            Text("Save a subtitle file for this clip. Timestamps start at zero. Styling stays in the video export.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Saving keeps captions inside this clip. Captions outside it are excluded, and overlapping captions are trimmed.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Place the cursor inside a caption to split it. Split timing is estimated. Adjust the timestamps if needed.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Shift all captions by 0.1 seconds. Every timing must stay within the source video.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val parsed = captions.mapNotNull { it.cue }.takeIf { it.size == captions.size }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(-100L to "0.1s earlier", 100L to "0.1s later").forEach { (delta, label) ->
                    val shifted = parsed?.let { shiftCaptions(it, delta, project.durationMs) }
                    OutlinedButton(onClick = {
                        shifted?.let { cues ->
                            applyCaptionTool(captions.zip(cues) { draft, cue -> draft.withCue(cue) },
                                if (delta < 0L) "All captions moved 0.1 seconds earlier." else "All captions moved 0.1 seconds later.")
                        }
                    }, enabled = shifted != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .semantics { contentDescription = "Shift all captions $label" }) { Text(label) }
                }
            }
            TextButton(onClick = {
                captionUndo?.let {
                    captions = it
                    captionUndo = null
                    clearFeedback()
                    saveMessage = "Caption change undone."
                }
            }, enabled = captionUndo != null, modifier = Modifier.heightIn(min = 48.dp)) { Text("Undo caption change") }
        }
        itemsIndexed(captions, key = { _, cue -> cue.id }) { index, cue ->
            var textValue by remember(cue.id) { mutableStateOf(TextFieldValue(cue.text)) }
            LaunchedEffect(cue.text) {
                if (textValue.text != cue.text) textValue = TextFieldValue(cue.text, TextRange(cue.text.length))
            }
            val cueError = timingError(cue.startMs, cue.endMs, project.durationMs)
            val split = if (cueError == null && captions.size < HookyDomain.MAX_CAPTIONS &&
                textValue.selection.collapsed && textValue.composition == null && textValue.text == cue.text
            ) cue.cue?.let { splitCaption(it, textValue.selection.start) } else null
            val next = captions.getOrNull(index + 1)
            val merged = if (cueError == null && next != null &&
                timingError(next.startMs, next.endMs, project.durationMs) == null
            ) cue.cue?.let { first -> next.cue?.let { mergeCaptions(first, it) } } else null
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Caption ${index + 1}", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = textValue,
                    onValueChange = {
                        textValue = it
                        if (cue.text != it.text) updateCaption(index, cue.copy(text = it.text))
                    },
                    label = { Text("Caption text") },
                    isError = !HookyDomain.isValidCaptionText(cue.text),
                    minLines = 1,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        split?.let { (first, second) ->
                            val updated = captions.toMutableList().apply {
                                this[index] = cue.withCue(first)
                                add(index + 1, CaptionDraft(nextCaptionId++, formatClipTime(second.startMs), formatClipTime(second.endMs), second.text))
                            }
                            applyCaptionTool(updated, "Caption split. Check the estimated timing.")
                        }
                    }, enabled = split != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .semantics { contentDescription = "Split caption ${index + 1} at cursor" }) { Text("Split at cursor") }
                    OutlinedButton(onClick = {
                        merged?.let {
                            val updated = captions.toMutableList().apply {
                                this[index] = cue.withCue(it)
                                removeAt(index + 1)
                            }
                            applyCaptionTool(updated, "Captions merged.")
                        }
                    }, enabled = merged != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .semantics { contentDescription = "Merge caption ${index + 1} with next caption" }) { Text("Merge with next") }
                }
                ClipTimeField("Caption start", cue.start, cue.startMs, { updateCaption(index, cue.copy(start = it)) },
                    0L, ((cue.endMs ?: sourceEnd) - 1L).coerceIn(0L, sourceEnd - 1L), fineOnly = true)
                ClipTimeField("Caption end", cue.end, cue.endMs, { updateCaption(index, cue.copy(end = it)) },
                    (cue.startMs ?: 0L).coerceIn(0L, sourceEnd - 1L) + 1L, sourceEnd, fineOnly = true)
                if (cueError != null) Text(cueError, color = MaterialTheme.colorScheme.error)
                TextButton({
                    applyCaptionTool(captions.filterNot { it.id == cue.id }, "Caption removed.")
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove caption ${index + 1}") }
            }
        }
        item {
            OutlinedButton(onClick = {
                val clipStart = parsedStart
                val clipEnd = parsedEnd
                if (clipTimingError != null || clipStart == null || clipEnd == null) {
                    editError = "Set valid clip timing before adding a caption."
                } else {
                    val cueStart = nextCaptionStartMs(cues, clipStart, clipEnd)
                    if (cueStart == null) {
                        editError = "Shorten or remove the last caption to make space for another."
                    } else {
                        val cueEnd = shiftClipTime(cueStart, 2_000L, cueStart, clipEnd)
                        applyCaptionTool(captions + CaptionDraft(nextCaptionId++, formatClipTime(cueStart), formatClipTime(cueEnd), "New caption"), "Caption added.")
                    }
                }
            }, enabled = captions.size < HookyDomain.MAX_CAPTIONS, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add caption") }
            if (captions.size >= HookyDomain.MAX_CAPTIONS) Text("A clip can contain at most ${HookyDomain.MAX_CAPTIONS} captions.")
        }
        }
        item {
            if (panel != EditorPanel.CAPTIONS && editError != null) Text(editError!!, color = MaterialTheme.colorScheme.error)
            if (exportError != null) Text(exportError, color = MaterialTheme.colorScheme.error)
            if (saveMessage != null) Text(saveMessage!!, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            OutlinedButton(onClick = {
                commitFields()?.let { (updatedProject, updatedHook) -> onDraftExport(updatedProject, updatedHook) }
            }, modifier = Modifier.fillMaxWidth()) { Text("10-second preview") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = {
                    commitFields()?.let { (updatedProject, updatedHook) ->
                        onSave(updatedProject, updatedHook)
                        saveMessage = "Draft updated."
                    }
                }, modifier = Modifier.weight(1f)) { Text("Save draft") }
                StampButton("Export clip →", { commitFields()?.let { (updatedProject, updatedHook) -> onExport(updatedProject, updatedHook) } },
                    modifier = Modifier.weight(1f))
            }
        }
    }
    }
    if (wide || (maxWidth >= 530.dp && maxHeight < 420.dp)) Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        fields(Modifier.weight(1f).fillMaxHeight())
        preview(Modifier.weight(1.1f).fillMaxHeight().padding(vertical = 16.dp))
    } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Box(Modifier.fillMaxWidth().height(phonePreviewHeight)) {
            preview(Modifier.fillMaxSize().padding(top = 12.dp, end = 12.dp, bottom = 8.dp))
            if (phonePreviewHeight >= 280.dp) Box(Modifier.align(Alignment.TopEnd).padding(top = 12.dp)) {
                ClipTools(panel, true) { panel = it }
            }
        }
        fields(Modifier.fillMaxWidth().weight(1f))
    }
    }
}

@Composable
private fun EditorPanelDock(panel: EditorPanel, onPanel: (EditorPanel) -> Unit) {
    val choice: @Composable (EditorPanel, Modifier) -> Unit = { item, modifier ->
        TextButton({ onPanel(item) }, modifier.heightIn(min = 48.dp).semantics { selected = panel == item }, shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                containerColor = if (panel == item) AnalogColors.Accent else AnalogColors.Paper,
                contentColor = if (panel == item) AnalogColors.OnAccent else AnalogColors.Ink,
            )) { Text(item.label, style = MaterialTheme.typography.labelMedium) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { EditorPanel.entries.forEach { choice(it, Modifier.weight(1f)) } }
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
    valueMs: Long?,
    onValueChange: (String) -> Unit,
    minimumMs: Long,
    maximumMs: Long,
    fineOnly: Boolean = false,
) {
    Column {
        OutlinedTextField(value, onValueChange, label = { Text(label) },
            singleLine = true, isError = valueMs == null, modifier = Modifier.fillMaxWidth())
        val steps = if (fineOnly) listOf(-100L to "−0.1 s", 100L to "+0.1 s") else listOf(
            -1_000L to "−1 s", -100L to "−0.1 s", 100L to "+0.1 s", 1_000L to "+1 s",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            steps.forEach { (delta, text) ->
                TextButton(onClick = {
                    onValueChange(formatClipTime(shiftClipTime(valueMs ?: minimumMs, delta, minimumMs, maximumMs)))
                }, modifier = Modifier.weight(1f)) { Text(text) }
            }
        }
    }
}

@Composable
private fun EditorChoice(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick, modifier = modifier) { Text(label) }
}
