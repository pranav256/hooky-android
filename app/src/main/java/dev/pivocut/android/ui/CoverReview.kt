package dev.pivocut.android.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.pivocut.android.source.ImportedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Keep the picker registered above the lazy grid, even while the project restores after rotation.
@Composable
internal fun rememberCoverExport(): (CoverRequest) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<CoverRequest?>(null) }
    fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val request = pending
        pending = null
        if (uri != null && request != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { request.writePng(context, uri) }
                notice("Cover saved · 1080 × 1920 PNG")
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { notice("Could not save the cover. Check the original video and storage space, then try again.") }
        }
    }
    return { request ->
        pending = request
        try { picker.launch("pivocut-cover-${request.number.toString().padStart(2, '0')}.png") }
        catch (_: android.content.ActivityNotFoundException) {
            pending = null
            notice("Android could not open a file picker.")
        }
    }
}

@Composable
internal fun CoverReview(
    source: ImportedSource, hooks: List<HookSuggestion>, clip: HookSuggestion, busy: Boolean,
    onChoose: (String) -> Unit, onPreview: () -> Unit, onChange: (HookSuggestion) -> Unit, onSave: (CoverRequest) -> Unit,
) {
    val context = LocalContext.current
    val number = hooks.indexOfFirst { it.id == clip.id } + 1
    val request = CoverRequest(source.localUri.toString(), clip.coverTimeMs(), clip.cover ?: clip.defaultCover(), number, hooks.size)
    var editing by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val frame by produceState<Bitmap?>(null, request.source, request.timeMs) {
        value = null
        failed = false
        try {
            require(clip.startMs >= 0 && clip.endMs in (clip.startMs + 1)..source.durationMs)
            value = withContext(Dispatchers.IO) { request.readFrame(context) }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { failed = true }
    }
    val move: (Int) -> Unit = { direction ->
        if (!busy) adjacentClip(hooks, clip.id, direction)?.let { onChoose(it.id) }
    }
    val canMove = hooks.size > 1 && !busy
    val swipe = if (canMove) Modifier.pointerInput(clip.id, hooks) {
        var distance = 0f
        detectVerticalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
            if (kotlin.math.abs(distance) >= 42.dp.toPx()) move(if (distance < 0) 1 else -1)
        }) { _, delta -> distance += delta }
    } else Modifier
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.widthIn(max = 460.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ move(-1) }, enabled = canMove, modifier = Modifier.weight(1f)) { Text("Previous clip") }
            Text("$number / ${hooks.size}", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelMedium)
            TextButton({ move(1) }, enabled = canMove, modifier = Modifier.weight(1f)) { Text("Next clip") }
        }
        Box(Modifier.height(344.dp).aspectRatio(9f / 16f).then(swipe), contentAlignment = Alignment.Center) {
            val image = frame
            when {
                failed -> Text("Could not load this frame. Check access to the original video.", color = AnalogColors.Error)
                image == null -> CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading cover" })
                else -> CoverArt(request, image)
            }
        }
        Text(clip.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (canMove) Text("Swipe up on the cover for the next clip", color = AnalogColors.Muted, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.widthIn(max = 460.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StampButton("Edit cover", { editing = true }, Modifier.weight(1f), enabled = frame != null && !busy, secondary = true)
            StampButton("Save cover", { onSave(request) }, Modifier.weight(1f), enabled = frame != null && !busy)
        }
        TextButton(onPreview, enabled = !busy) { Text("Play clip  ·  ${formatClipTime(clip.endMs - clip.startMs)}") }
    }
    val image = frame
    if (editing && image != null) {
        CoverEditor(request, image, clip.defaultCover(), busy, onClose = { editing = false }) { design ->
            onChange(clip.copy(cover = design))
            editing = false
        }
    }
}

@Composable
private fun CoverArt(request: CoverRequest, frame: Bitmap) {
    Canvas(Modifier.fillMaxSize().semantics {
        contentDescription = "${request.design.style} cover: ${request.design.headline}"
        role = Role.Image
    }) {
        val canvas = drawContext.canvas.nativeCanvas
        canvas.save()
        canvas.scale(size.width / 1080f, size.height / 1920f)
        canvas.clipRect(0, 0, 1080, 1920)
        request.draw(canvas, frame)
        canvas.restore()
    }
}

@Composable
private fun CoverEditor(
    request: CoverRequest, image: Bitmap, defaults: CoverDesign, busy: Boolean, onClose: () -> Unit, onDone: (CoverDesign) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(request.design) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxSize(), color = AnalogColors.Paper) {
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StoryTitle("Edit cover", MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClose) { Text("Cancel") }
                }
                Box(Modifier.height(256.dp).aspectRatio(9f / 16f)) { CoverArt(request.copy(design = draft), image) }
                OutlinedTextField(draft.headline, { draft = draft.copy(headline = it.coverHeadline()) },
                    Modifier.fillMaxWidth(), label = { Text("Cover headline") }, singleLine = true,
                    isError = draft.headline.isBlank(), supportingText = { Text("${draft.headline.codePointCount(0, draft.headline.length)} / 38") })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CoverStyle.entries.forEach { style ->
                        val active = draft.style == style
                        TextButton({ draft = draft.copy(style = style) }, Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = active },
                            colors = ButtonDefaults.textButtonColors(containerColor = if (active) AnalogColors.Accent else AnalogColors.Warm,
                                contentColor = if (active) AnalogColors.OnAccent else AnalogColors.Ink)) {
                            Text(style.name, fontFamily = when (style) {
                                CoverStyle.Script -> FontFamily.Serif
                                CoverStyle.Bold -> FontFamily.SansSerif
                                CoverStyle.Print -> FontFamily.Monospace
                            }, fontStyle = if (style == CoverStyle.Script) FontStyle.Italic else FontStyle.Normal)
                        }
                    }
                }
                Text("Framing", Modifier.align(Alignment.Start), style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Left")
                    Slider(draft.framing, { draft = draft.copy(framing = it) }, Modifier.weight(1f).semantics { contentDescription = "Cover framing, left to right" })
                    Text("Right")
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton({ draft = defaults }, Modifier.weight(1f)) { Text("Reset cover") }
                    StampButton("Done", { onDone(draft.copy(headline = draft.headline.trim())) }, Modifier.weight(1f), enabled = !busy && draft.headline.isNotBlank())
                }
            }
        }
    }
}
