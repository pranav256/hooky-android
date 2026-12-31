package dev.pivocut.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.pivocut.android.media.*
import dev.pivocut.android.source.SourceImporter
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun <T> List<T>.replaceEditorItem(index: Int, value: T): List<T> =
    mapIndexed { i, item -> if (i == index) value else item }

internal fun <T> List<T>.moveEditorItem(index: Int, delta: Int): List<T> {
    val target = index + delta
    if (index !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}

internal fun updatedCaptionDraft(previous: CaptionDraft, updated: CaptionDraft): CaptionDraft =
    if (previous.startMs != updated.startMs || previous.endMs != updated.endMs || previous.text != updated.text)
        updated.copy(words = emptyList(), wordIndices = emptyList()) else updated

private fun CaptionDraft.withWords(words: List<CaptionWord>) =
    copy(words = words, wordIndices = wordIndices.takeIf { it.size == words.size }.orEmpty())

internal fun parseCaptionWordInput(raw: String, cue: CaptionDraft): List<CaptionWord> {
    if (raw.isBlank()) return emptyList()
    val words = raw.lineSequence().filter(String::isNotBlank).mapIndexed { index, line ->
        val fields = line.trim().split(Regex("\\s+"), limit = 3)
        require(fields.size == 3) { "Word ${index + 1} needs a start, end and word." }
        val start = parseClipTime(fields[0])
        val end = parseClipTime(fields[1])
        require(start != null && end != null) { "Word ${index + 1} needs valid source timestamps." }
        CaptionWord(start, end, fields[2])
    }.toList()
    require(cue.withWords(words).cue?.hasValidWords() == true) {
        "Enter every caption word in order, with non-overlapping times inside this caption."
    }
    return words
}

@Composable
private fun CreativeSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun CaptionMotionSection(layout: SubtitleLayout, onChange: (SubtitleLayout) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Caption motion", style = MaterialTheme.typography.titleMedium)
        CreativeChoices("Caption animation", layout.animation, captionAnimations.toList()) { onChange(layout.copy(animation = it)) }
        CreativeSwitch("Highlight the spoken word", layout.highlightWords) {
            onChange(layout.copy(highlightWords = it))
        }
        Text("Word highlighting uses supplied word timestamps. Phrase-only captions keep their phrase timing.", style = MaterialTheme.typography.bodySmall)
        CreativeColor("Word highlight color", layout.highlightColor) { onChange(layout.copy(highlightColor = it)) }
        OutlinedTextField(layout.emphasisWords, { onChange(layout.copy(emphasisWords = it)) },
            label = { Text("Words to emphasize") }, supportingText = { Text("Separate words with spaces or commas.") },
            modifier = Modifier.fillMaxWidth())
        CreativeColor("Emphasis color", layout.emphasisColor) { onChange(layout.copy(emphasisColor = it)) }
    }
}

@Composable
internal fun CaptionWordTimingSection(cue: CaptionDraft, onChange: (CaptionDraft) -> Unit) {
    var expanded by rememberSaveable(cue.id) { mutableStateOf(false) }
    var raw by remember(cue.id, cue.text, cue.start, cue.end, cue.words) { mutableStateOf(
        cue.words.joinToString("\n") { "${formatClipTime(it.startMs)} ${formatClipTime(it.endMs)} ${it.word}" }) }
    var error by remember(cue.id, raw) { mutableStateOf<String?>(null) }
    TextButton({ expanded = !expanded }) { Text(if (expanded) "Hide word timing" else if (cue.words.isEmpty()) "Add word timing" else "Edit ${cue.words.size} word timings") }
    if (expanded) {
        Text(if (cue.wordIndices.isNotEmpty()) "Only words inside the trim have timestamps. Edit the times below or clear them to use phrase timing."
            else if (cue.words.isEmpty()) "This caption has phrase timing. Enter measured source times to highlight individual words."
            else "Supplied word timestamps are preserved until the phrase text or timing changes.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(raw, { raw = it }, label = { Text("Word timestamps") },
            supportingText = { Text("One line per word, such as 1:02.100 1:02.450 hello. Times refer to the source video.") },
            isError = error != null, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ runCatching { parseCaptionWordInput(raw, cue) }.onSuccess { onChange(cue.withWords(it)) }.onFailure { error = it.message } }) { Text("Apply word timing") }
            TextButton({ raw = ""; onChange(cue.withWords(emptyList())) }) { Text("Clear timing") }
        }
    }
}

internal fun ClipEffects.editorDurationMs(baseDurationMs: Long): Long =
    if (segments.any { !it.start.isFinite() || !it.end.isFinite() }) baseDurationMs else outputDurationMs(baseDurationMs)

private fun EditorSnapshot.trimDurationMs(): Long? {
    val from = parseClipTime(start) ?: return null
    val to = parseClipTime(end) ?: return null
    return (to - from).takeIf { it > 0L }
}

// Equal-looking rows may have changed places while the document was being inspected.
internal fun EditorSnapshot.withCutSource(index: Int, cut: EditSegment, uri: String, duration: Float): ClipEffects? {
    if (effects.segments.getOrNull(index) !== cut) return null
    val end = minOf(duration, (trimDurationMs() ?: return null) / 1000f)
    return effects.copy(segments = effects.segments.replaceEditorItem(index, cut.copy(source = uri, start = 0f, end = end)))
}

internal fun EditorSnapshot.withTrackSource(index: Int, track: MediaTrack, uri: String, duration: Float): ClipEffects? {
    if (effects.tracks.getOrNull(index) !== track) return null
    val timeline = effects.editorDurationMs(trimDurationMs() ?: return null) / 1000f
    val updated = track.copy(source = uri, sourceStart = 0f, end = minOf(track.start + duration, timeline))
    return effects.copy(tracks = effects.tracks.replaceEditorItem(index, updated))
}

@Composable
internal fun CreativeEffectsSection(
    effects: ClipEffects, layout: SubtitleLayout, clipStartMs: Long, clipEndMs: Long, sourceDuration: Float,
    playhead: Float, currentSnapshot: () -> EditorSnapshot, onChange: (ClipEffects) -> Unit, onPreview: () -> Unit,
) {
    val clipStart = clipStartMs / 1000f
    val clipEnd = clipEndMs / 1000f
    val baseDurationMs = clipEndMs - clipStartMs
    val error = effects.timelineError(baseDurationMs)
    val safeDuration = effects.editorDurationMs(baseDurationMs).coerceAtLeast(1L) / 1000f
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        AnalogRule()
        Text("Timed layers", style = MaterialTheme.typography.titleMedium)
        Text("Layers use seconds from the start of the edited clip. Lower rows appear above earlier rows.", style = MaterialTheme.typography.bodySmall)
        effects.overlays.forEachIndexed { index, layer ->
            CreativeCard("Layer ${index + 1}") {
                CreativeChoices("Layer type", layer.kind, listOf("text", "emoji", "sticker")) { kind ->
                    onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(kind = kind, text = if (kind == "sticker") "star" else if (kind == "emoji") "🎬" else "Text"))))
                }
                if (layer.kind == "sticker") CreativeChoices("Sticker", layer.text, stickerNames.toList()) { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(text = it)))) }
                else OutlinedTextField(layer.text, { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(text = it)))) }, label = { Text(if (layer.kind == "emoji") "Emoji" else "Layer text") }, modifier = Modifier.fillMaxWidth())
                CreativePair("Layer start (seconds)", layer.start, 0f..safeDuration, "Layer end (seconds)", layer.end, .001f..safeDuration,
                    { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(start = it)))) },
                    { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(end = it)))) })
                CreativePair("Layer horizontal position", layer.x, 0f..1f, "Layer vertical position", layer.y, 0f..1f,
                    { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(x = it)))) },
                    { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(y = it)))) })
                CreativePair("Layer size (pixels)", layer.size, 24f..240f, "Layer opacity", layer.opacity, 0f..1f,
                    { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(size = it)))) },
                    { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(opacity = it)))) })
                CreativeColor("Layer color", layer.color) { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(color = it)))) }
                CreativeChoices("Layer animation", layer.animation, captionAnimations.toList()) { onChange(effects.copy(overlays = effects.overlays.replaceEditorItem(index, layer.copy(animation = it)))) }
                CreativeActions("layer ${index + 1}", index, effects.overlays.size,
                    { onChange(effects.copy(overlays = effects.overlays.moveEditorItem(index, it))) },
                    { onChange(effects.copy(overlays = effects.overlays.filterIndexed { i, _ -> i != index })) })
            }
        }
        OutlinedButton({ val start = playhead.coerceIn(0f, (safeDuration - .001f).coerceAtLeast(0f)); onChange(effects.copy(overlays = effects.overlays + TimedOverlay(text = "Text", start = start, end = (start + 3f).coerceAtMost(safeDuration)))) }, enabled = effects.overlays.size < 24) { Text("Add timed layer at playhead") }

        AnalogRule()
        Text("Motion", style = MaterialTheme.typography.titleMedium)
        CreativeSwitch("Punch in on emphasized words", effects.autoZoom) {
            onChange(effects.copy(autoZoom = it))
        }
        Text("Automatic punch-ins use the emphasis words and supplied word timestamps. Keyframes interpolate zoom and framing between their times.", style = MaterialTheme.typography.bodySmall)
        effects.keyframes.forEachIndexed { index, frame ->
            CreativeCard("Keyframe ${index + 1}") {
                CreativePair("Keyframe time (seconds)", frame.time, 0f..safeDuration, "Keyframe zoom", frame.zoom, 1f..3f,
                    { onChange(effects.copy(keyframes = effects.keyframes.replaceEditorItem(index, frame.copy(time = it)))) },
                    { onChange(effects.copy(keyframes = effects.keyframes.replaceEditorItem(index, frame.copy(zoom = it)))) })
                CreativePair("Keyframe horizontal center", frame.x, 0f..1f, "Keyframe vertical center", frame.y, 0f..1f,
                    { onChange(effects.copy(keyframes = effects.keyframes.replaceEditorItem(index, frame.copy(x = it)))) },
                    { onChange(effects.copy(keyframes = effects.keyframes.replaceEditorItem(index, frame.copy(y = it)))) })
                TextButton({ onChange(effects.copy(keyframes = effects.keyframes.filterIndexed { i, _ -> i != index })) }) { Text("Remove keyframe ${index + 1}") }
            }
        }
        OutlinedButton({
            val time = playhead.coerceIn(0f, safeDuration)
            val motion = effects.motionAt(time, layout = layout)
            onChange(effects.copy(keyframes = (effects.keyframes.filterNot { kotlin.math.abs(it.time - time) < .001f } + MotionKeyframe(time, motion.zoom, motion.x, motion.y)).sortedBy { it.time }))
        }, enabled = effects.keyframes.size < 64) { Text("Set keyframe at playhead") }
        if (effects.keyframes.size > 1) TextButton({ onChange(effects.copy(keyframes = effects.keyframes.sortedBy { it.time })) }) { Text("Sort keyframes by time") }

        AnalogRule()
        Text("Sequence and tracks", style = MaterialTheme.typography.titleMedium)
        Text("Cuts are played in the order below. Their start and end refer to the chosen source video. Empty sequences use the clip trim.", style = MaterialTheme.typography.bodySmall)
        effects.segments.forEachIndexed { index, segment ->
            CreativeCard("Cut ${index + 1}") {
                CreativeSourcePicker(index, segment, segment.source, onChange = onChange) { uri, length ->
                    currentSnapshot().withCutSource(index, segment, uri, length)
                }
                CreativePair("Cut source start (seconds)", segment.start, 0f..86400f, "Cut source end (seconds)", segment.end, .001f..86400f,
                    { onChange(effects.copy(segments = effects.segments.replaceEditorItem(index, segment.copy(start = it)))) },
                    { onChange(effects.copy(segments = effects.segments.replaceEditorItem(index, segment.copy(end = it)))) })
                CreativeActions("cut ${index + 1}", index, effects.segments.size,
                    { onChange(effects.copy(segments = effects.segments.moveEditorItem(index, it))) },
                    { onChange(effects.copy(segments = effects.segments.filterIndexed { i, _ -> i != index })) })
            }
        }
        OutlinedButton({ onChange(effects.copy(segments = effects.segments + EditSegment(clipStart.coerceAtLeast(0f), clipEnd.coerceAtMost(sourceDuration)))) }, enabled = effects.segments.size < 12) { Text("Add cut from current trim") }
        CreativeChoices("Transition between cuts", effects.transition, listOf("cut", "fade", "slide")) { onChange(effects.copy(transition = it)) }
        if (effects.transition != "cut") {
            CreativeNumber("Transition duration (seconds)", effects.transitionDuration, .05f..2f, Modifier.fillMaxWidth()) { onChange(effects.copy(transitionDuration = it)) }
            Text("Transitions pass through the background at each cut. Cut durations stay unchanged.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Media tracks", style = MaterialTheme.typography.titleSmall)
        Text("Video tracks sit over the base footage. Audio tracks mix with the original audio. Track timing starts at zero in the edited clip.", style = MaterialTheme.typography.bodySmall)
        effects.tracks.forEachIndexed { index, track ->
            CreativeCard("Track ${index + 1}") {
                CreativeChoices("Track type", track.kind, listOf("video", "audio")) { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(kind = it)))) }
                CreativeSourcePicker(index, track, track.source, track.kind, onChange) { uri, length ->
                    currentSnapshot().withTrackSource(index, track, uri, length)
                }
                CreativeNumber("Track source start (seconds)", track.sourceStart, 0f..86400f, Modifier.fillMaxWidth()) { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(sourceStart = it)))) }
                CreativePair("Track start (seconds)", track.start, 0f..safeDuration, "Track end (seconds)", track.end, .001f..safeDuration,
                    { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(start = it)))) },
                    { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(end = it)))) })
                if (track.kind == "video") {
                    CreativePair("Track horizontal center", track.x, 0f..1f, "Track vertical center", track.y, 0f..1f,
                        { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(x = it)))) },
                        { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(y = it)))) })
                    CreativePair("Track width fraction", track.width, .1f..1f, "Track opacity", track.opacity, 0f..1f,
                        { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(width = it)))) },
                        { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(opacity = it)))) })
                }
                CreativeNumber("Track volume", track.volume, 0f..2f, Modifier.fillMaxWidth()) { onChange(effects.copy(tracks = effects.tracks.replaceEditorItem(index, track.copy(volume = it)))) }
                CreativeActions("track ${index + 1}", index, effects.tracks.size,
                    { onChange(effects.copy(tracks = effects.tracks.moveEditorItem(index, it))) },
                    { onChange(effects.copy(tracks = effects.tracks.filterIndexed { i, _ -> i != index })) })
            }
        }
        OutlinedButton({ onChange(effects.copy(tracks = effects.tracks + MediaTrack(end = minOf(3f, safeDuration), sourceStart = clipStart))) }, enabled = effects.tracks.size < 12) { Text("Add media track") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (effects.segments.isNotEmpty() || effects.tracks.isNotEmpty()) {
            Text("The live preview shows the base clip with captions, layers and motion. Render a composition preview to check the cuts, extra footage and audio together in Exports.", style = MaterialTheme.typography.bodySmall)
            Button(onPreview, enabled = error == null, modifier = Modifier.fillMaxWidth()) { Text("Render composition preview") }
        }
    }
}

@Composable
private fun CreativeSourcePicker(
    index: Int, row: Any, source: String, kind: String = "video",
    onChange: (ClipEffects) -> Unit, resolve: (String, Float) -> ClipEffects?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var pendingRow by remember { mutableStateOf<Any?>(null) }
    var pendingTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val changed = "This edit changed while the picker was open. Check the timing and choose the file again."
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val matches = pendingTarget == "$index:$row" && (pendingRow == null || pendingRow === row)
        pendingTarget = null
        pendingRow = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (!matches) {
            error = changed
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            loading = true
            try {
                val imported = withContext(Dispatchers.IO) { inspectMediaTrackSource(context, uri.toString(), kind) }
                val updated = resolve(uri.toString(), imported.durationMs / 1000f) ?: throw IllegalStateException(changed)
                SourceImporter.retainReadPermission(context.contentResolver, uri)
                onChange(updated)
                error = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "Could not open this media. Choose it again." }
            finally { loading = false }
        }
    }
    Text(if (source.isEmpty()) "Using original video" else "Using selected media", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({
            pendingRow = row
            pendingTarget = "$index:$row"
            error = null
            try {
                picker.launch(if (kind == "audio") arrayOf("audio/*", "video/*") else arrayOf("video/*"))
            } catch (failure: RuntimeException) {
                pendingTarget = null
                pendingRow = null
                error = "Could not open the file picker. Try again."
            }
        }, enabled = !loading && pendingTarget == null) { Text(if (loading) "Opening media" else if (kind == "audio") "Choose audio or video" else "Choose source video") }
        if (source.isNotEmpty()) TextButton({
            val updated = resolve("", 86400f)
            if (updated == null) error = changed else {
                onChange(updated)
                error = null
            }
        }) { Text("Use original") }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun CreativeCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    PaperPanel(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun CreativeActions(name: String, index: Int, count: Int, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton({ onMove(-1) }, enabled = index > 0, modifier = Modifier.weight(1f)) { Text("Move $name up") }
        TextButton({ onMove(1) }, enabled = index < count - 1, modifier = Modifier.weight(1f)) { Text("Move $name down") }
        TextButton(onRemove, modifier = Modifier.weight(1f)) { Text("Remove $name") }
    }
}

@Composable
private fun CreativeChoices(label: String, selected: String, choices: List<String>, onChange: (String) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    choices.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { choice ->
                FilterChip(selected == choice, { onChange(choice) }, label = { Text(choice.replaceFirstChar { it.uppercaseChar() }) }, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CreativeColor(label: String, color: String, onChange: (String) -> Unit) {
    OutlinedTextField(color, onChange, label = { Text(label) }, singleLine = true,
        isError = !isValidHexColor(color), supportingText = { Text("Use a hex color such as #FFD93D.") }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun CreativePair(
    firstLabel: String, first: Float, firstRange: ClosedFloatingPointRange<Float>,
    secondLabel: String, second: Float, secondRange: ClosedFloatingPointRange<Float>,
    onFirst: (Float) -> Unit, onSecond: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CreativeNumber(firstLabel, first, firstRange, Modifier.weight(1f), onFirst)
        CreativeNumber(secondLabel, second, secondRange, Modifier.weight(1f), onSecond)
    }
}

@Composable
private fun CreativeNumber(label: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier, onChange: (Float) -> Unit) {
    var raw by remember { mutableStateOf(if (value.isFinite()) value.toString() else "") }
    LaunchedEffect(value) { if (value.isFinite() && raw.toFloatOrNull() != value) raw = value.toString() }
    OutlinedTextField(raw, { raw = it; onChange(it.toFloatOrNull() ?: Float.NaN) }, label = { Text(label) },
        singleLine = true, isError = !value.isFinite() || value !in range, modifier = modifier)
}
