package dev.pivocut.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.pivocut.android.R
import dev.pivocut.android.media.ClipEffects
import dev.pivocut.android.media.SubtitleLayout
import dev.pivocut.android.media.subtitlePresetLayout
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.storage.ProjectRecord
import java.util.Locale
import kotlin.math.roundToInt

internal enum class EditorPanel(val label: String, val icon: Int) {
    CLIP("Trim", R.drawable.ic_trim),
    CAPTIONS("Captions", R.drawable.ic_captions),
    FRAMING("Framing", R.drawable.ic_crop),
    EFFECTS("Effects", android.R.drawable.ic_menu_edit),
}

@Composable
internal fun ClipTools(active: EditorPanel?, enabled: Boolean, onPanel: (EditorPanel) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EditorPanel.entries.forEach { tool ->
            val current = active == tool
            IconButton(
                onClick = { onPanel(tool) },
                enabled = enabled,
                modifier = Modifier
                    .size(48.dp)
                    .border(1.dp, Color.White.copy(alpha = .32f), CircleShape)
                    .semantics { selected = current },
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = if (current) AnalogColors.Accent else AnalogColors.Paper.copy(alpha = .74f),
                    contentColor = if (current) AnalogColors.OnAccent else AnalogColors.Ink,
                ),
            ) { Icon(painterResource(tool.icon), tool.label) }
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

private val textColorSwatches = listOf("#FFFFFF", "#FFD93D", "#E5C07B", "#34D399", "#F43F5E", "#000000")
private val outlineColorSwatches = listOf("#000000", "#FFFFFF", "#241719", "#9A3B17")
private val backgroundColorSwatches = listOf("#000000", "#150D14", "#231A21", "#FFFFFF")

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
    val context = LocalContext.current
    val stylePreferences = remember(context) { EditorStylePreferences(context) }

    var history by remember(project.id, hook.id) {
        mutableStateOf(EditorHistoryState(current = EditorSnapshot.fromHook(project, hook)))
    }
    var nextCaptionId by remember(project.id, hook.id) { mutableStateOf(hook.captions.size.toLong()) }
    var playheadMs by remember(project.id, hook.id) { mutableLongStateOf(0L) }
    var seekToken by remember(project.id, hook.id) { mutableStateOf(0) }
    var frozenPreviewRange by remember(project.id, hook.id) { mutableStateOf<Pair<Long, Long>?>(null) }
    var selectedCaptionId by remember(project.id, hook.id) { mutableStateOf<Long?>(null) }
    var editError by remember(project.id, hook.id) { mutableStateOf<String?>(null) }
    var saveMessage by remember(project.id, hook.id) { mutableStateOf<String?>(null) }
    var panel by rememberSaveable(project.id, hook.id) { mutableStateOf(initialPanel) }
    var savedStyles by remember(context) { mutableStateOf(stylePreferences.loadStyles()) }
    var styleNameInput by remember(project.id, hook.id) { mutableStateOf("") }

    val draft = history.current
    val sourceEnd = project.durationMs.coerceAtLeast(1L)
    val selectedCaptionStyle = when (draft.captionStyle) {
        "titanium" -> "gold"
        "hormozi" -> "yellow"
        else -> draft.captionStyle
    }
    val parsedStart = remember(draft.start) { parseClipTime(draft.start) }
    val parsedEnd = remember(draft.end) { parseClipTime(draft.end) }
    val clipTimingError = timingError(parsedStart, parsedEnd, project.durationMs)
    val effectiveStartMs = if (clipTimingError == null) parsedStart!! else hook.startMs
    val effectiveEndMs = if (clipTimingError == null) parsedEnd!! else hook.endMs
    val clampedPlayheadMs = clampPlayheadRelativeMs(playheadMs, effectiveStartMs, effectiveEndMs)

    val timelineCaptions = remember(draft.captions, project.durationMs) { draft.timelineCaptions(project.durationMs) }
    val cues = timelineCaptions.mapNotNull { it.cue }
    val activeLayout = draft.subtitleLayout ?: subtitlePresetLayout(draft.captionStyle)
    val (previewStartMs, previewEndMs) = resolvePreviewRange(effectiveStartMs, effectiveEndMs, frozenPreviewRange)
    val previewHook = hook.copy(
        startMs = previewStartMs,
        endMs = previewEndMs,
        cropX = draft.cropX,
        cropY = draft.cropY,
        captions = cues,
        subtitleLayout = draft.subtitleLayout,
        effects = draft.effects,
    )

    fun clearFeedback() {
        editError = null
        saveMessage = null
    }

    fun commitEdit(coalesceKey: String? = null, message: String? = null, transform: (EditorSnapshot) -> EditorSnapshot) {
        history = history.commit(transform(history.current), coalesceKey)
        editError = null
        saveMessage = message
    }

    fun transientEdit(transform: (EditorSnapshot) -> EditorSnapshot) {
        history = history.updateTransient(transform(history.current))
        clearFeedback()
    }

    fun finishTransientEdit() {
        history = history.finishTransient()
    }

    fun commitTrimRange(newStartMs: Long, newEndMs: Long, newPlayheadRelativeMs: Long? = null) {
        commitEdit { current ->
            current.copy(
                start = formatClipTime(newStartMs),
                end = formatClipTime(newEndMs),
            )
        }
        if (newPlayheadRelativeMs != null) {
            playheadMs = clampPlayheadRelativeMs(newPlayheadRelativeMs, newStartMs, newEndMs)
            seekToken++
        }
    }

    fun updateCaption(index: Int, updated: CaptionDraft, coalesceKey: String? = null) {
        commitEdit(coalesceKey = coalesceKey) { current ->
            if (index !in current.captions.indices) current
            else current.copy(captions = current.captions.toMutableList().also { it[index] = updatedCaptionDraft(it[index], updated) })
        }
    }

    fun updateLayoutField(
        transient: Boolean = false,
        transform: (SubtitleLayout) -> SubtitleLayout,
    ) {
        val updater: (EditorSnapshot) -> EditorSnapshot = { current ->
            val base = current.subtitleLayout ?: subtitlePresetLayout(current.captionStyle)
            val updated = clampSubtitleLayout(transform(base))
            current.copy(
                subtitleLayout = updated,
                textColorInput = updated.textColor,
                outlineColorInput = updated.outlineColor,
                backgroundColorInput = updated.backgroundColor,
            )
        }
        if (transient) transientEdit(updater) else commitEdit(transform = updater)
    }

    fun updateColorInput(
        coalesceKey: String,
        input: String,
        applyValid: (SubtitleLayout, String) -> SubtitleLayout,
        setRaw: (EditorSnapshot, SubtitleLayout, String) -> EditorSnapshot,
    ) {
        commitEdit(coalesceKey = coalesceKey) { current ->
            val base = current.subtitleLayout ?: subtitlePresetLayout(current.captionStyle)
            val valid = normalizeHexColor(input)
            val nextLayout = if (valid != null) clampSubtitleLayout(applyValid(base, valid)) else base
            setRaw(current, nextLayout, input)
        }
    }

    fun updateEffectsField(
        transient: Boolean = false,
        coalesceKey: String? = null,
        transform: (ClipEffects) -> ClipEffects,
    ) {
        val updater: (EditorSnapshot) -> EditorSnapshot = { current ->
            val updated = clampClipEffects(transform(current.effects))
            current.copy(effects = updated, overlayTextInput = updated.textOverlay)
        }
        if (transient) transientEdit(updater) else commitEdit(coalesceKey = coalesceKey, transform = updater)
    }

    fun commitFields(): Pair<ProjectRecord, HookSuggestion>? {
        frozenPreviewRange = null
        val finalized = history.finishTransient()
        if (finalized !== history) history = finalized
        val current = finalized.current
        if (current.title.isBlank() || current.title.length > 100) {
            editError = "Keep the hook title non-empty and at most 100 characters."
            return null
        }
        val currentStart = parseClipTime(current.start)
        val currentEnd = parseClipTime(current.end)
        val rangeError = timingError(currentStart, currentEnd, project.durationMs)
        if (rangeError != null) {
            editError = rangeError
            return null
        }
        current.captions.forEachIndexed { index, cue ->
            val cueError = timingError(cue.startMs, cue.endMs, project.durationMs)
            if (cueError != null) {
                editError = "Caption ${index + 1}: $cueError"
                return null
            }
            if (!PivocutDomain.isValidCaptionText(cue.text)) {
                editError = "Caption ${index + 1} needs 1 to 1,000 characters and cannot contain null characters."
                return null
            }
            if (cue.cue?.hasValidWords() != true) {
                editError = "Caption ${index + 1} has word timestamps that no longer match its text or timing."
                return null
            }
        }
        val settingsError = validateEditorSettings(current)
        if (settingsError != null) {
            editError = settingsError
            return null
        }
        val validatedLayout = current.subtitleLayout?.let { layout ->
            clampSubtitleLayout(
                layout.copy(
                    textColor = normalizeHexColor(current.textColorInput) ?: layout.textColor,
                    outlineColor = normalizeHexColor(current.outlineColorInput) ?: layout.outlineColor,
                    backgroundColor = normalizeHexColor(current.backgroundColorInput) ?: layout.backgroundColor,
                ),
            )
        }
        val validatedEffects = clampClipEffects(
            current.effects.copy(textOverlay = current.overlayTextInput),
        )
        val validCues = current.captions.mapNotNull { it.cue }.sortedBy { it.startMs }
        val updatedHook = hook.copy(
            title = current.title,
            startMs = currentStart!!,
            endMs = currentEnd!!,
            cropX = current.cropX,
            cropY = current.cropY,
            subtitleLayout = validatedLayout,
            effects = validatedEffects,
        ).withSourceCaptions(validCues, project.sourceUri)
        val updatedProject = project.copy(
            framing = current.framing,
            cropX = current.cropX,
            cropY = current.cropY,
            captionStyle = current.captionStyle,
        )
        val validation = PivocutDomain.validateProject(updatedProject, listOf(updatedHook))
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
                ClipPreview(
                    source,
                    previewHook,
                    draft.framing,
                    draft.captionStyle,
                    Modifier.fillMaxWidth().weight(1f),
                    onTrim = if (panel == EditorPanel.CLIP && clipTimingError == null) {
                        { updated -> commitTrimRange(updated.startMs, updated.endMs, 0L) }
                    } else null,
                    seekPositionMs = clampPlayheadRelativeMs(playheadMs, previewStartMs, previewEndMs),
                    seekToken = seekToken,
                    onPositionChanged = { if (frozenPreviewRange == null) playheadMs = it },
                )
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
                    Spacer(Modifier.height(8.dp))
                    UndoRedoRow(
                        canUndo = history.canUndo,
                        canRedo = history.canRedo,
                        onUndo = {
                            frozenPreviewRange = null
                            history = history.undo()
                            editError = null
                            saveMessage = "Undid edit."
                        },
                        onRedo = {
                            frozenPreviewRange = null
                            history = history.redo()
                            editError = null
                            saveMessage = "Redid edit."
                        },
                    )
                }
                item {
                    EditorTimeline(
                        sourceDurationMs = sourceEnd,
                        clipStartMs = effectiveStartMs,
                        clipEndMs = effectiveEndMs,
                        playheadRelativeMs = clampedPlayheadMs,
                        cues = cues,
                        selectedCaptionIndex = timelineCaptions.indexOfFirst { it.id == selectedCaptionId }.takeIf { it >= 0 },
                        trimEnabled = clipTimingError == null,
                        onSeekRelative = { relativeMs ->
                            playheadMs = clampPlayheadRelativeMs(relativeMs, effectiveStartMs, effectiveEndMs)
                            seekToken++
                        },
                        onTrimLive = { newStart, newEnd ->
                            if (frozenPreviewRange == null) {
                                frozenPreviewRange = effectiveStartMs to effectiveEndMs
                            }
                            transientEdit { current ->
                                current.copy(
                                    start = formatClipTime(newStart),
                                    end = formatClipTime(newEnd),
                                )
                            }
                            playheadMs = clampPlayheadRelativeMs(playheadMs, newStart, newEnd)
                        },
                        onTrimFinished = {
                            frozenPreviewRange = null
                            finishTransientEdit()
                        },
                        onTrimCommit = { newStart, newEnd ->
                            val oldPlayheadSource = effectiveStartMs + clampedPlayheadMs
                            val newPlayhead = clampPlayheadRelativeMs(oldPlayheadSource - newStart, newStart, newEnd)
                            commitTrimRange(newStart, newEnd, newPlayhead)
                        },
                        onSelectCaption = { index, relativeTarget ->
                            selectedCaptionId = timelineCaptions.getOrNull(index)?.id
                            playheadMs = clampPlayheadRelativeMs(relativeTarget, effectiveStartMs, effectiveEndMs)
                            seekToken++
                        },
                    )
                }
                if (panel == EditorPanel.CLIP) {
                    item {
                        OutlinedTextField(
                            value = draft.title,
                            onValueChange = { updatedTitle ->
                                commitEdit(coalesceKey = "title") { it.copy(title = updatedTitle) }
                            },
                            label = { Text("Hook title") },
                            singleLine = true,
                            isError = draft.title.isBlank() || draft.title.length > 100,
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
                        ClipTimeField(
                            label = "Clip start",
                            value = draft.start,
                            valueMs = parsedStart,
                            onValueChange = { value -> commitEdit(coalesceKey = "clip-start") { it.copy(start = value) } },
                            onStepCommit = { value -> commitEdit { it.copy(start = value) } },
                            minimumMs = 0L,
                            maximumMs = ((parsedEnd ?: hook.endMs) - 1L).coerceIn(0L, sourceEnd - 1L),
                        )
                    }
                    item {
                        ClipTimeField(
                            label = "Clip end",
                            value = draft.end,
                            valueMs = parsedEnd,
                            onValueChange = { value -> commitEdit(coalesceKey = "clip-end") { it.copy(end = value) } },
                            onStepCommit = { value -> commitEdit { it.copy(end = value) } },
                            minimumMs = (parsedStart ?: hook.startMs).coerceIn(0L, sourceEnd - 1L) + 1L,
                            maximumMs = sourceEnd,
                        )
                        if (clipTimingError != null) Text(clipTimingError, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (panel == EditorPanel.FRAMING) {
                    item {
                        AnalogRule()
                        Text("Framing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            EditorChoice("Crop to fill", draft.framing == "center", Modifier.weight(1f)) {
                                commitEdit { it.copy(framing = "center") }
                            }
                            EditorChoice("Fit whole video", draft.framing == "fit", Modifier.weight(1f)) {
                                commitEdit { it.copy(framing = "fit") }
                            }
                        }
                        if (draft.framing == "fit") {
                            Text("Keeps the whole frame inside the portrait output.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (draft.framing == "center") {
                        item {
                            Text("Horizontal crop position", style = MaterialTheme.typography.labelLarge)
                            Slider(
                                value = draft.cropX,
                                onValueChange = { value -> transientEdit { it.copy(cropX = value) } },
                                onValueChangeFinished = { finishTransientEdit() },
                                valueRange = 0f..1f,
                                modifier = Modifier.semantics { contentDescription = "Horizontal crop position" },
                            )
                            Text("Vertical crop position", style = MaterialTheme.typography.labelLarge)
                            Slider(
                                value = draft.cropY,
                                onValueChange = { value -> transientEdit { it.copy(cropY = value) } },
                                onValueChangeFinished = { finishTransientEdit() },
                                valueRange = 0f..1f,
                                modifier = Modifier.semantics { contentDescription = "Vertical crop position" },
                            )
                            TextButton({ commitEdit { it.copy(cropX = 0.5f, cropY = 0.5f) } }) {
                                Text("Center crop")
                            }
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
                                            commitEdit { it.withCaptionStyle(style) }
                                        }
                                    }
                                }
                            }
                        }
                        val selectedLabel = captionPresets.firstOrNull { it.first == selectedCaptionStyle }?.second ?: draft.captionStyle
                        Text(
                            if (draft.subtitleLayout == null) "Selected: $selectedLabel (using preset defaults)"
                            else "Selected: $selectedLabel with custom layout",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    item {
                        SubtitleLayoutSection(
                            layout = activeLayout,
                            isCustom = draft.subtitleLayout != null,
                            textColorInput = draft.textColorInput,
                            outlineColorInput = draft.outlineColorInput,
                            backgroundColorInput = draft.backgroundColorInput,
                            onFontSizeLive = { value -> updateLayoutField(transient = true) { it.copy(fontSize = value) } },
                            onFontSizeFinished = { finishTransientEdit() },
                            onBoldChange = { bold -> updateLayoutField { it.copy(bold = bold) } },
                            onPositionChange = { pos -> updateLayoutField { it.copy(position = pos) } },
                            onTextColorInput = { input ->
                                updateColorInput(
                                    "sub-text-color",
                                    input,
                                    { layout, valid -> layout.copy(textColor = valid) },
                                    { current, layout, raw -> current.copy(subtitleLayout = layout, textColorInput = raw) },
                                )
                            },
                            onOutlineColorInput = { input ->
                                updateColorInput(
                                    "sub-outline-color",
                                    input,
                                    { layout, valid -> layout.copy(outlineColor = valid) },
                                    { current, layout, raw -> current.copy(subtitleLayout = layout, outlineColorInput = raw) },
                                )
                            },
                            onOutlineWidthLive = { value -> updateLayoutField(transient = true) { it.copy(outlineWidth = value) } },
                            onOutlineWidthFinished = { finishTransientEdit() },
                            onBackgroundColorInput = { input ->
                                updateColorInput(
                                    "sub-bg-color",
                                    input,
                                    { layout, valid -> layout.copy(backgroundColor = valid) },
                                    { current, layout, raw -> current.copy(subtitleLayout = layout, backgroundColorInput = raw) },
                                )
                            },
                            onBackgroundOpacityLive = { value -> updateLayoutField(transient = true) { it.copy(backgroundOpacity = value) } },
                            onBackgroundOpacityFinished = { finishTransientEdit() },
                            onMarginXLive = { value -> updateLayoutField(transient = true) { it.copy(marginX = value) } },
                            onMarginXFinished = { finishTransientEdit() },
                            onMarginYLive = { value -> updateLayoutField(transient = true) { it.copy(marginY = value) } },
                            onMarginYFinished = { finishTransientEdit() },
                            onResetToPreset = {
                                val defaults = subtitlePresetLayout(draft.captionStyle)
                                commitEdit(message = "Subtitle layout reset to preset.") { current ->
                                    current.copy(
                                        subtitleLayout = null,
                                        textColorInput = defaults.textColor,
                                        outlineColorInput = defaults.outlineColor,
                                        backgroundColorInput = defaults.backgroundColor,
                                    )
                                }
                            },
                        )
                    }
                    item {
                        CaptionMotionSection(activeLayout) { updated -> updateLayoutField { updated } }
                    }
                    item {
                        SavedStylesSection(
                            styleNameInput = styleNameInput,
                            savedStyles = savedStyles,
                            onStyleNameChange = { styleNameInput = it; clearFeedback() },
                            onSaveStyle = {
                                val error = validateStyleForSave(styleNameInput, draft)
                                if (error != null) {
                                    editError = error
                                } else {
                                    val cleanName = truncateStyleName(styleNameInput)
                                    savedStyles = stylePreferences.saveStyle(
                                        SavedSubtitleStyle(cleanName, draft.captionStyle, draft.subtitleLayout),
                                    )
                                    styleNameInput = ""
                                    editError = null
                                    saveMessage = "Style \"$cleanName\" saved."
                                }
                            },
                            onApplyStyle = { saved ->
                                val defaults = saved.subtitleLayout ?: subtitlePresetLayout(saved.captionStyle)
                                commitEdit(message = "Applied style \"${saved.name}\".") { current ->
                                    current.copy(
                                        captionStyle = saved.captionStyle,
                                        subtitleLayout = saved.subtitleLayout,
                                        textColorInput = defaults.textColor,
                                        outlineColorInput = defaults.outlineColor,
                                        backgroundColorInput = defaults.backgroundColor,
                                    )
                                }
                            },
                            onDeleteStyle = { saved ->
                                savedStyles = stylePreferences.deleteStyle(saved.name)
                                saveMessage = "Deleted style \"${saved.name}\"."
                            },
                        )
                    }
                    item {
                        Text("${draft.captions.size} captions. Edit text and source timestamps below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (editError != null) Text(
                            editError!!,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        OutlinedButton(
                            onClick = {
                                commitFields()?.let { (updatedProject, clip) ->
                                    try { onExportCaptions(captionSrt(updatedProject, clip)) }
                                    catch (error: IllegalArgumentException) { editError = error.message }
                                }
                            },
                            enabled = draft.captions.isNotEmpty() && clipTimingError == null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("Save SRT") }
                        Text(
                            "Save a subtitle file for this clip. Timestamps start at zero. Styling stays in the video export.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Saving keeps captions inside this clip. Captions outside it are excluded, and overlapping captions are trimmed.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Split at a word boundary to keep word timing. Without a measured boundary, check the estimated split time.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Shift all captions by 0.1 seconds. Every timing must stay within the source video.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val parsed = draft.captions.mapNotNull { it.cue }.takeIf { it.size == draft.captions.size }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(-100L to "0.1s earlier", 100L to "0.1s later").forEach { (delta, label) ->
                                val shifted = parsed?.let { shiftCaptions(it, delta, project.durationMs) }
                                OutlinedButton(
                                    onClick = {
                                        shifted?.let { shiftedCues ->
                                            val msg = if (delta < 0L) "All captions moved 0.1 seconds earlier."
                                            else "All captions moved 0.1 seconds later."
                                            commitEdit(message = msg) { current ->
                                                current.copy(
                                                    captions = current.captions.zip(shiftedCues) { item, cue -> item.withCue(cue) },
                                                )
                                            }
                                        }
                                    },
                                    enabled = shifted != null,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .semantics { contentDescription = "Shift all captions $label" },
                                ) { Text(label) }
                            }
                        }
                    }
                    itemsIndexed(draft.captions, key = { _, cue -> cue.id }) { index, cue ->
                        var textValue by remember(cue.id) { mutableStateOf(TextFieldValue(cue.text)) }
                        LaunchedEffect(cue.text) {
                            if (textValue.text != cue.text) textValue = TextFieldValue(cue.text, TextRange(cue.text.length))
                        }
                        val cueError = timingError(cue.startMs, cue.endMs, project.durationMs)
                        val split = if (cueError == null && draft.captions.size < PivocutDomain.MAX_CAPTIONS &&
                            textValue.selection.collapsed && textValue.composition == null && textValue.text == cue.text
                        ) cue.cue?.let { splitCaption(it, textValue.selection.start) } else null
                        val next = draft.captions.getOrNull(index + 1)
                        val merged = if (cueError == null && next != null &&
                            timingError(next.startMs, next.endMs, project.durationMs) == null
                        ) cue.cue?.let { first -> next.cue?.let { mergeCaptions(first, it) } } else null
                        val isHighlighted = cue.id == selectedCaptionId
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = AnalogColors.Card,
                            border = BorderStroke(
                                width = if (isHighlighted) 1.5.dp else 1.dp,
                                color = if (isHighlighted) AnalogColors.Accent else AnalogColors.Rule.copy(alpha = 0.25f),
                            ),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Caption ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                OutlinedTextField(
                                    value = textValue,
                                    onValueChange = {
                                        textValue = it
                                        if (cue.text != it.text) {
                                            updateCaption(index, cue.copy(text = it.text), coalesceKey = "caption-text-${cue.id}")
                                        }
                                    },
                                    label = { Text("Caption text") },
                                    isError = !PivocutDomain.isValidCaptionText(cue.text),
                                    minLines = 1,
                                    maxLines = 4,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            split?.let { (first, second) ->
                                                val addedId = nextCaptionId++
                                                val message = if (second.words.isEmpty()) "Caption split. Check the estimated timing." else "Caption split at the next word."
                                                commitEdit(message = message) { current ->
                                                    val updated = current.captions.toMutableList().apply {
                                                        this[index] = cue.withCue(first)
                                                        add(index + 1, cue.withCue(second).copy(id = addedId))
                                                    }
                                                    current.copy(captions = updated)
                                                }
                                            }
                                        },
                                        enabled = split != null,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = "Split caption ${index + 1} at cursor" },
                                    ) { Text("Split at cursor") }
                                    OutlinedButton(
                                        onClick = {
                                            merged?.let { mergedCue ->
                                                commitEdit(message = "Captions merged.") { current ->
                                                    val updated = current.captions.toMutableList().apply {
                                                        this[index] = cue.withCue(mergedCue)
                                                        removeAt(index + 1)
                                                    }
                                                    current.copy(captions = updated)
                                                }
                                            }
                                        },
                                        enabled = merged != null,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = "Merge caption ${index + 1} with next caption" },
                                    ) { Text("Merge with next") }
                                }
                                ClipTimeField(
                                    label = "Caption start",
                                    value = cue.start,
                                    valueMs = cue.startMs,
                                    onValueChange = { updateCaption(index, cue.copy(start = it), coalesceKey = "caption-start-${cue.id}") },
                                    onStepCommit = { updateCaption(index, cue.copy(start = it)) },
                                    minimumMs = 0L,
                                    maximumMs = ((cue.endMs ?: sourceEnd) - 1L).coerceIn(0L, sourceEnd - 1L),
                                    fineOnly = true,
                                )
                                ClipTimeField(
                                    label = "Caption end",
                                    value = cue.end,
                                    valueMs = cue.endMs,
                                    onValueChange = { updateCaption(index, cue.copy(end = it), coalesceKey = "caption-end-${cue.id}") },
                                    onStepCommit = { updateCaption(index, cue.copy(end = it)) },
                                    minimumMs = (cue.startMs ?: 0L).coerceIn(0L, sourceEnd - 1L) + 1L,
                                    maximumMs = sourceEnd,
                                    fineOnly = true,
                                )
                                CaptionWordTimingSection(cue) { updateCaption(index, it) }
                                if (cueError != null) Text(cueError, color = MaterialTheme.colorScheme.error)
                                TextButton(
                                    onClick = {
                                        commitEdit(message = "Caption removed.") { current ->
                                            current.copy(captions = current.captions.filterNot { it.id == cue.id })
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Remove caption ${index + 1}") }
                            }
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = {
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
                                        val addedId = nextCaptionId++
                                        commitEdit(message = "Caption added.") { current ->
                                            current.copy(
                                                captions = current.captions + CaptionDraft(
                                                    addedId,
                                                    formatClipTime(cueStart),
                                                    formatClipTime(cueEnd),
                                                    "New caption",
                                                ),
                                            )
                                        }
                                    }
                                }
                            },
                            enabled = draft.captions.size < PivocutDomain.MAX_CAPTIONS,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("Add caption") }
                        if (draft.captions.size >= PivocutDomain.MAX_CAPTIONS) {
                            Text("A clip can contain at most ${PivocutDomain.MAX_CAPTIONS} captions.")
                        }
                    }
                }
                if (panel == EditorPanel.EFFECTS) {
                    item {
                        EffectsSection(
                            effects = draft.effects,
                            overlayTextInput = draft.overlayTextInput,
                            onZoomLive = { value -> updateEffectsField(transient = true) { it.copy(zoom = value) } },
                            onBrightnessLive = { value -> updateEffectsField(transient = true) { it.copy(brightness = value) } },
                            onContrastLive = { value -> updateEffectsField(transient = true) { it.copy(contrast = value) } },
                            onSaturationLive = { value -> updateEffectsField(transient = true) { it.copy(saturation = value) } },
                            onVideoFadeInLive = { value -> updateEffectsField(transient = true) { it.copy(videoFadeIn = value) } },
                            onVideoFadeOutLive = { value -> updateEffectsField(transient = true) { it.copy(videoFadeOut = value) } },
                            onAudioVolumeLive = { value -> updateEffectsField(transient = true) { it.copy(audioVolume = value) } },
                            onAudioFadeInLive = { value -> updateEffectsField(transient = true) { it.copy(audioFadeIn = value) } },
                            onAudioFadeOutLive = { value -> updateEffectsField(transient = true) { it.copy(audioFadeOut = value) } },
                            onSliderFinished = { finishTransientEdit() },
                            onOverlayTextChange = { text ->
                                commitEdit(coalesceKey = "overlay-text") { current ->
                                    val sanitized = clampClipEffects(current.effects.copy(textOverlay = text))
                                    current.copy(effects = sanitized, overlayTextInput = text)
                                }
                            },
                            onClearOverlayText = {
                                updateEffectsField { it.copy(textOverlay = "") }
                            },
                            onTextPositionChange = { pos ->
                                updateEffectsField { it.copy(textPosition = pos) }
                            },
                            onResetEffects = {
                                commitEdit(message = "Effects reset to defaults.") { current ->
                                    val defaults = ClipEffects()
                                    current.copy(effects = defaults, overlayTextInput = defaults.textOverlay)
                                }
                            },
                        )
                    }
                    item {
                        key(project.id, hook.id) {
                            CreativeEffectsSection(
                                effects = draft.effects,
                                layout = activeLayout,
                                clipStartMs = effectiveStartMs,
                                clipEndMs = effectiveEndMs,
                                sourceDuration = project.durationMs / 1000f,
                                playhead = clampedPlayheadMs / 1000f,
                                currentSnapshot = { history.current },
                                onChange = { updated -> commitEdit { it.copy(effects = updated) } },
                                onPreview = { commitFields()?.let { (updatedProject, updatedHook) -> onDraftExport(updatedProject, updatedHook) } },
                            )
                        }
                    }
                }
                item {
                    if (panel != EditorPanel.CAPTIONS && editError != null) {
                        Text(
                            editError!!,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (exportError != null) Text(exportError, color = MaterialTheme.colorScheme.error)
                    if (saveMessage != null) {
                        Text(
                            saveMessage!!,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    OutlinedButton(
                        onClick = { commitFields()?.let { (updatedProject, updatedHook) -> onDraftExport(updatedProject, updatedHook) } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("10-second preview") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                commitFields()?.let { (updatedProject, updatedHook) ->
                                    onSave(updatedProject, updatedHook)
                                    saveMessage = "Draft updated."
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) { Text("Save draft") }
                        StampButton(
                            text = "Export clip →",
                            onClick = { commitFields()?.let { (updatedProject, updatedHook) -> onExport(updatedProject, updatedHook) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        if (wide || (maxWidth >= 530.dp && maxHeight < 420.dp)) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                fields(Modifier.weight(1f).fillMaxHeight())
                preview(Modifier.weight(1.1f).fillMaxHeight().padding(vertical = 16.dp))
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Box(Modifier.fillMaxWidth().height(phonePreviewHeight.coerceAtLeast(280.dp))) {
                    preview(Modifier.fillMaxSize().padding(top = 12.dp, end = 12.dp, bottom = 8.dp))
                    if (phonePreviewHeight >= 280.dp) Box(Modifier.align(Alignment.TopEnd).padding(top = 12.dp)) {
                        ClipTools(panel, true) { panel = it }
                    }
                }
                fields(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun UndoRedoRow(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = onUndo,
            enabled = canUndo,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Undo edit" },
        ) { Text("Undo") }
        OutlinedButton(
            onClick = onRedo,
            enabled = canRedo,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Redo edit" },
        ) { Text("Redo") }
    }
}

@Composable
private fun SubtitleLayoutSection(
    layout: SubtitleLayout,
    isCustom: Boolean,
    textColorInput: String,
    outlineColorInput: String,
    backgroundColorInput: String,
    onFontSizeLive: (Float) -> Unit,
    onFontSizeFinished: () -> Unit,
    onBoldChange: (Boolean) -> Unit,
    onPositionChange: (String) -> Unit,
    onTextColorInput: (String) -> Unit,
    onOutlineColorInput: (String) -> Unit,
    onOutlineWidthLive: (Float) -> Unit,
    onOutlineWidthFinished: () -> Unit,
    onBackgroundColorInput: (String) -> Unit,
    onBackgroundOpacityLive: (Float) -> Unit,
    onBackgroundOpacityFinished: () -> Unit,
    onMarginXLive: (Float) -> Unit,
    onMarginXFinished: () -> Unit,
    onMarginYLive: (Float) -> Unit,
    onMarginYFinished: () -> Unit,
    onResetToPreset: () -> Unit,
) {
    PaperPanel(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Subtitle layout", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            TextButton(
                onClick = onResetToPreset,
                enabled = isCustom,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Reset to preset") }
        }
        LabeledSlider(
            label = "Font size: ${layout.fontSize.roundToInt()} px",
            value = layout.fontSize,
            range = MIN_SUBTITLE_FONT_SIZE..MAX_SUBTITLE_FONT_SIZE,
            onValueChange = onFontSizeLive,
            onValueChangeFinished = onFontSizeFinished,
        )
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Bold text", style = MaterialTheme.typography.labelLarge)
            Switch(
                checked = layout.bold,
                onCheckedChange = onBoldChange,
                modifier = Modifier.semantics { contentDescription = "Bold subtitle text" },
            )
        }
        PositionSelector("Placement", layout.position, onPositionChange)
        HexColorField(
            label = "Text color (#RRGGBB)",
            value = textColorInput,
            swatches = textColorSwatches,
            onValueChange = onTextColorInput,
        )
        HexColorField(
            label = "Outline color (#RRGGBB)",
            value = outlineColorInput,
            swatches = outlineColorSwatches,
            onValueChange = onOutlineColorInput,
        )
        LabeledSlider(
            label = "Outline width: ${formatDecimal(layout.outlineWidth, 1)} px",
            value = layout.outlineWidth,
            range = MIN_OUTLINE_WIDTH..MAX_OUTLINE_WIDTH,
            onValueChange = onOutlineWidthLive,
            onValueChangeFinished = onOutlineWidthFinished,
        )
        HexColorField(
            label = "Background color (#RRGGBB)",
            value = backgroundColorInput,
            swatches = backgroundColorSwatches,
            onValueChange = onBackgroundColorInput,
        )
        LabeledSlider(
            label = "Background opacity: ${(layout.backgroundOpacity * 100f).roundToInt()}%",
            value = layout.backgroundOpacity,
            range = MIN_BACKGROUND_OPACITY..MAX_BACKGROUND_OPACITY,
            onValueChange = onBackgroundOpacityLive,
            onValueChangeFinished = onBackgroundOpacityFinished,
        )
        LabeledSlider(
            label = "Safe horizontal margin: ${(layout.marginX * 100f).roundToInt()}%",
            value = layout.marginX,
            range = MIN_SUBTITLE_MARGIN..MAX_SUBTITLE_MARGIN_X,
            onValueChange = onMarginXLive,
            onValueChangeFinished = onMarginXFinished,
        )
        LabeledSlider(
            label = "Safe vertical margin: ${(layout.marginY * 100f).roundToInt()}%",
            value = layout.marginY,
            range = MIN_SUBTITLE_MARGIN..MAX_SUBTITLE_MARGIN_Y,
            onValueChange = onMarginYLive,
            onValueChangeFinished = onMarginYFinished,
        )
    }
}

@Composable
private fun SavedStylesSection(
    styleNameInput: String,
    savedStyles: List<SavedSubtitleStyle>,
    onStyleNameChange: (String) -> Unit,
    onSaveStyle: () -> Unit,
    onApplyStyle: (SavedSubtitleStyle) -> Unit,
    onDeleteStyle: (SavedSubtitleStyle) -> Unit,
) {
    PaperPanel(Modifier.fillMaxWidth()) {
        Text("Reusable styles", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = styleNameInput,
                onValueChange = { onStyleNameChange(truncateCodePoints(it, MAX_STYLE_NAME_LENGTH)) },
                label = { Text("Style name") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onSaveStyle,
                enabled = styleNameInput.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Save style") }
        }
        if (savedStyles.isEmpty()) {
            Text(
                "Save a layout to reuse it across clips on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = AnalogColors.Muted,
            )
        } else {
            savedStyles.forEach { style ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(style.name, style = MaterialTheme.typography.labelLarge)
                        val detail = if (style.subtitleLayout == null) "Preset: ${style.captionStyle}"
                        else "${style.captionStyle} · ${style.subtitleLayout.fontSize.roundToInt()}px ${style.subtitleLayout.position}"
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted)
                    }
                    OutlinedButton(
                        onClick = { onApplyStyle(style) },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics { contentDescription = "Apply style ${style.name}" },
                    ) { Text("Apply") }
                    TextButton(
                        onClick = { onDeleteStyle(style) },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics { contentDescription = "Delete style ${style.name}" },
                    ) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun EffectsSection(
    effects: ClipEffects,
    overlayTextInput: String,
    onZoomLive: (Float) -> Unit,
    onBrightnessLive: (Float) -> Unit,
    onContrastLive: (Float) -> Unit,
    onSaturationLive: (Float) -> Unit,
    onVideoFadeInLive: (Float) -> Unit,
    onVideoFadeOutLive: (Float) -> Unit,
    onAudioVolumeLive: (Float) -> Unit,
    onAudioFadeInLive: (Float) -> Unit,
    onAudioFadeOutLive: (Float) -> Unit,
    onSliderFinished: () -> Unit,
    onOverlayTextChange: (String) -> Unit,
    onClearOverlayText: () -> Unit,
    onTextPositionChange: (String) -> Unit,
    onResetEffects: () -> Unit,
) {
    val hasChanges = effects != ClipEffects() || overlayTextInput.isNotEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        AnalogRule()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Effects", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            TextButton(
                onClick = onResetEffects,
                enabled = hasChanges,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Reset effects") }
        }
        PaperPanel(Modifier.fillMaxWidth()) {
            Text("Video and color", style = MaterialTheme.typography.titleSmall)
            LabeledSlider(
                label = "Punch-in zoom: ${formatDecimal(effects.zoom, 2)}x",
                value = effects.zoom,
                range = MIN_EFFECT_ZOOM..MAX_EFFECT_ZOOM,
                onValueChange = onZoomLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Brightness: ${formatSignedDecimal(effects.brightness, 2)}",
                value = effects.brightness,
                range = MIN_EFFECT_BRIGHTNESS..MAX_EFFECT_BRIGHTNESS,
                onValueChange = onBrightnessLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Contrast: ${formatDecimal(effects.contrast, 2)}x",
                value = effects.contrast,
                range = MIN_EFFECT_COLOR_FACTOR..MAX_EFFECT_COLOR_FACTOR,
                onValueChange = onContrastLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Saturation: ${formatDecimal(effects.saturation, 2)}x",
                value = effects.saturation,
                range = MIN_EFFECT_COLOR_FACTOR..MAX_EFFECT_COLOR_FACTOR,
                onValueChange = onSaturationLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Video fade in: ${formatDecimal(effects.videoFadeIn, 1)} s",
                value = effects.videoFadeIn,
                range = MIN_EFFECT_FADE_SECONDS..MAX_EFFECT_FADE_SECONDS,
                onValueChange = onVideoFadeInLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Video fade out: ${formatDecimal(effects.videoFadeOut, 1)} s",
                value = effects.videoFadeOut,
                range = MIN_EFFECT_FADE_SECONDS..MAX_EFFECT_FADE_SECONDS,
                onValueChange = onVideoFadeOutLive,
                onValueChangeFinished = onSliderFinished,
            )
        }
        PaperPanel(Modifier.fillMaxWidth()) {
            Text("Text overlay", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = overlayTextInput,
                onValueChange = onOverlayTextChange,
                label = { Text("Overlay text (optional)") },
                isError = !isValidOverlayText(overlayTextInput),
                supportingText = { Text("${overlayTextInput.codePointCount(0, overlayTextInput.length)} / $MAX_OVERLAY_TEXT_LENGTH") },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            if (overlayTextInput.isNotEmpty()) {
                TextButton(
                    onClick = onClearOverlayText,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Clear overlay text") }
            }
            PositionSelector("Overlay position", effects.textPosition, onTextPositionChange)
        }
        PaperPanel(Modifier.fillMaxWidth()) {
            Text("Audio", style = MaterialTheme.typography.titleSmall)
            LabeledSlider(
                label = "Audio volume: ${(effects.audioVolume * 100f).roundToInt()}%",
                value = effects.audioVolume,
                range = MIN_EFFECT_AUDIO_VOLUME..MAX_EFFECT_AUDIO_VOLUME,
                onValueChange = onAudioVolumeLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Audio fade in: ${formatDecimal(effects.audioFadeIn, 1)} s",
                value = effects.audioFadeIn,
                range = MIN_EFFECT_FADE_SECONDS..MAX_EFFECT_FADE_SECONDS,
                onValueChange = onAudioFadeInLive,
                onValueChangeFinished = onSliderFinished,
            )
            LabeledSlider(
                label = "Audio fade out: ${formatDecimal(effects.audioFadeOut, 1)} s",
                value = effects.audioFadeOut,
                range = MIN_EFFECT_FADE_SECONDS..MAX_EFFECT_FADE_SECONDS,
                onValueChange = onAudioFadeOutLive,
                onValueChangeFinished = onSliderFinished,
            )
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun PositionSelector(
    label: String,
    current: String,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VALID_TEXT_POSITIONS.forEach { pos ->
                val title = pos.replaceFirstChar { it.uppercase(Locale.ROOT) }
                EditorChoice(
                    label = title,
                    selected = current == pos,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .semantics { selected = current == pos },
                ) { onSelect(pos) }
            }
        }
    }
}

@Composable
private fun HexColorField(
    label: String,
    value: String,
    swatches: List<String>,
    onValueChange: (String) -> Unit,
) {
    val normalized = normalizeHexColor(value)
    val previewColor = normalized?.let(::parseComposeColor) ?: Color.Transparent
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(previewColor)
                    .border(1.dp, AnalogColors.Rule, CircleShape),
            )
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(label) },
                singleLine = true,
                isError = normalized == null,
                supportingText = if (normalized == null) {
                    { Text("Enter a 6-digit hex color like #FFFFFF.") }
                } else null,
                modifier = Modifier.weight(1f),
            )
        }
        swatches.chunked(4).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { hex ->
                    val selectedSwatch = normalized == hex
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(parseComposeColor(hex))
                            .border(
                                width = if (selectedSwatch) 3.dp else 1.dp,
                                color = if (selectedSwatch) AnalogColors.Accent else AnalogColors.Rule,
                                shape = CircleShape,
                            )
                            .clickable { onValueChange(hex) }
                            .semantics {
                                selected = selectedSwatch
                                contentDescription = "Select $hex for $label"
                            },
                    )
                }
            }
        }
    }
}

private fun parseComposeColor(hex: String): Color {
    val clean = hex.removePrefix("#")
    val rgb = clean.toLongOrNull(16) ?: 0xFFFFFFL
    return Color(0xFF000000L or rgb)
}

private fun formatDecimal(value: Float, decimals: Int): String =
    String.format(Locale.ROOT, "%.${decimals}f", value)

private fun formatSignedDecimal(value: Float, decimals: Int): String =
    String.format(Locale.ROOT, "%+.${decimals}f", value)

@Composable
private fun EditorPanelDock(panel: EditorPanel, onPanel: (EditorPanel) -> Unit) {
    val choice: @Composable (EditorPanel, Modifier) -> Unit = { item, modifier ->
        TextButton(
            onClick = { onPanel(item) },
            modifier = modifier.heightIn(min = 48.dp).semantics { selected = panel == item },
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
            colors = ButtonDefaults.textButtonColors(
                containerColor = if (panel == item) AnalogColors.Accent else AnalogColors.Paper,
                contentColor = if (panel == item) AnalogColors.OnAccent else AnalogColors.Ink,
            ),
        ) { Text(item.label, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EditorPanel.entries.forEach { choice(it, Modifier.weight(1f)) }
    }
}

@Composable
private fun ClipTimeField(
    label: String,
    value: String,
    valueMs: Long?,
    onValueChange: (String) -> Unit,
    onStepCommit: (String) -> Unit,
    minimumMs: Long,
    maximumMs: Long,
    fineOnly: Boolean = false,
) {
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = true,
            isError = valueMs == null,
            modifier = Modifier.fillMaxWidth(),
        )
        val steps = if (fineOnly) listOf(-100L to "−0.1 s", 100L to "+0.1 s") else listOf(
            -1_000L to "−1 s", -100L to "−0.1 s", 100L to "+0.1 s", 1_000L to "+1 s",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            steps.forEach { (delta, text) ->
                TextButton(
                    onClick = {
                        onStepCommit(formatClipTime(shiftClipTime(valueMs ?: minimumMs, delta, minimumMs, maximumMs)))
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(text) }
            }
        }
    }
}

@Composable
private fun EditorChoice(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick, modifier = modifier.heightIn(min = 48.dp)) { Text(label) }
    else OutlinedButton(onClick, modifier = modifier.heightIn(min = 48.dp)) { Text(label) }
}
