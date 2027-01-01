package dev.pivocut.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.res.painterResource
import dev.pivocut.android.R
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.pivocut.android.media.ExportCaptionCue
import dev.pivocut.android.media.ClipAudioProcessor
import dev.pivocut.android.media.ClipEffects
import dev.pivocut.android.media.SubtitleLayout
import dev.pivocut.android.media.clipVideoEffects
import dev.pivocut.android.source.ImportedSource
import java.util.Locale
import kotlinx.coroutines.delay

internal class ReviewActions(
    val hooks: List<HookSuggestion>, val busy: Boolean, val choose: (String) -> Unit,
    val close: () -> Unit, val edit: (EditorPanel) -> Unit, val draft: () -> Unit, val export: () -> Unit,
)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun ClipPreview(
    source: ImportedSource,
    hook: HookSuggestion,
    framing: String,
    captionStyle: String,
    modifier: Modifier = Modifier,
    review: ReviewActions? = null,
    onTrim: ((HookSuggestion) -> Unit)? = null,
    seekPositionMs: Long? = null,
    seekToken: Int = 0,
    onPositionChanged: ((Long) -> Unit)? = null,
) {
    if (hook.startMs < 0 || hook.endMs <= hook.startMs || hook.endMs > source.durationMs ||
        source.width <= 0 || source.height <= 0 || hook.cropX !in 0f..1f || hook.cropY !in 0f..1f ||
        hook.subtitleLayout?.validationError() != null || hook.effects.validationError() != null
    ) {
        Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Enter valid clip settings to preview.")
            if (review != null) TextButton(review.close) { Text("All clips") }
        }
        return
    }

    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val durationMs = hook.endMs - hook.startMs
    val selectedRange = remember(hook.startMs, hook.endMs) { hook.startMs to hook.endMs }
    val captions = remember(selectedRange, hook.captions) { previewCaptionCues(hook) }
    val effects = remember(source.width, source.height, hook.cropX, hook.cropY, framing, captionStyle, captions, hook.subtitleLayout, hook.effects, durationMs) {
        PreviewEffects(source.width, source.height, framing, hook.cropX, hook.cropY, captionStyle, captions,
            hook.subtitleLayout, hook.effects, durationMs)
    }
    val audioProcessor = remember(source.localUri, hook.id) { ClipAudioProcessor(hook.effects, durationMs) }
    val currentOnPositionChanged by rememberUpdatedState(onPositionChanged)
    val currentSeekPositionMs by rememberUpdatedState(seekPositionMs)
    val player = remember(source.localUri, hook.id) {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(audioProcessor))
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
        }
        ExoPlayer.Builder(context, renderers).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            setVideoEffects(effects.create())
        }
    }
    var activeEffects by remember(player) { mutableStateOf(effects) }
    var activeRange by remember(player) { mutableStateOf<Pair<Long, Long>?>(null) }
    var playing by remember(player) { mutableStateOf(false) }
    var buffering by remember(player) { mutableStateOf(true) }
    var failed by remember(player) { mutableStateOf(false) }
    var positionMs by remember(player) { mutableLongStateOf(0L) }
    var scrubPositionMs by remember(player) { mutableStateOf<Long?>(null) }
    var seeking by remember(player) { mutableStateOf(true) }
    fun seekPreview(position: Long) {
        val bounded = position.coerceIn(0L, durationMs)
        audioProcessor.seekTo(bounded)
        player.seekTo(bounded)
        positionMs = bounded
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { playing = playWhenReady }
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_IDLE
                // Seek the same item when looping so effect timestamps restart with the captions.
                if (playbackState == Player.STATE_ENDED && player.playWhenReady) seekPreview(0L)
            }
            override fun onPlayerError(error: PlaybackException) { failed = true; buffering = false }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                audioProcessor.seekTo(newPosition.positionMs)
                if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.positionMs != newPosition.positionMs) seeking = true
            }
            override fun onRenderedFirstFrame() {
                seeking = false
                positionMs = player.currentPosition.coerceAtLeast(0L)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(player, effects) {
        if (effects != activeEffects) {
            delay(120)
            player.setVideoEffects(effects.create())
            audioProcessor.update(effects.clipEffects, effects.durationMs)
            activeEffects = effects
            if (!player.isPlaying) {
                val position = player.currentPosition
                // Reprepare paused effects because same-position seeks can stall clipped media.
                player.stop()
                audioProcessor.seekTo(position)
                player.prepare()
            }
        }
    }
    LaunchedEffect(player, selectedRange) {
        delay(120)
        val mediaItem = MediaItem.Builder()
            .setUri(source.localUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(hook.startMs)
                    .setEndPositionMs(hook.endMs)
                    .setStartsAtKeyFrame(false)
                    .build(),
            )
            .build()
        failed = false
        scrubPositionMs = null
        positionMs = 0L
        seeking = true
        // Reset the caption clock when a trim changes the source start time.
        player.stop()
        audioProcessor.seekTo(0L)
        player.setMediaItem(mediaItem)
        player.prepare()
        activeRange = selectedRange
    }
    LaunchedEffect(player, seekToken, activeRange) {
        // Only explicit seek tokens drive the player; progress callbacks can update the displayed position.
        if (activeRange == selectedRange) currentSeekPositionMs?.let { seekPreview(it) }
    }
    LaunchedEffect(player, selectedRange) {
        while (true) {
            positionMs = player.currentPosition.coerceIn(0L, durationMs)
            if (activeRange == selectedRange) currentOnPositionChanged?.invoke(positionMs)
            delay(100)
        }
    }

    val displayedPosition = (scrubPositionMs ?: positionMs).coerceIn(0L, durationMs)
    val updating = effects != activeEffects || selectedRange != activeRange
    val immersive = review != null
    val controls: @Composable () -> Unit = {
        Slider(
            value = displayedPosition.toFloat(), onValueChange = { scrubPositionMs = it.toLong() },
            onValueChangeFinished = {
                scrubPositionMs?.let { seekPreview(it) }
                scrubPositionMs = null
            },
            valueRange = 0f..durationMs.toFloat(), enabled = !failed && activeRange == selectedRange,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "Clip preview position"
                stateDescription = "${previewTime(displayedPosition)} of ${previewTime(durationMs)}"
            },
        )
    }
    val toggle = { if (player.playWhenReady) player.pause() else player.play() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val showRail = maxHeight >= 590.dp
            val frameWidth = minOf(maxWidth, maxHeight * 9f / 16f)
            // Leave the lower caption band clear of the scrubber on short phones.
            val transport = if (showRail) 214.dp else 128.dp
            AndroidView(
                modifier = if (immersive) Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .height(minOf(maxWidth * 16f / 9f, (maxHeight - transport) / .9f))
                else Modifier.width(frameWidth).aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(14.dp)).background(Color.Black),
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        contentDescription = "Portrait preview of the selected cut"
                        this.player = player
                    }
                },
                update = { it.player = player; it.keepScreenOn = playing },
            )
            if (failed) {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)).padding(16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Preview could not play. Try again, or render a draft.")
                    TextButton(onClick = {
                        failed = false
                        buffering = true
                        seekPreview(0L)
                        player.prepare()
                    }) { Text("Retry preview") }
                }
            } else if (buffering) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading clip preview" })
            }
            if (review != null) {
                val index = review.hooks.indexOfFirst { it.id == hook.id }.coerceAtLeast(0)
                val canMove = review.hooks.size > 1 && !review.busy
                fun move(delta: Int) {
                    if (canMove) adjacentClip(review.hooks, hook.id, delta)?.let { review.choose(it.id) }
                }
                val rail = rememberLazyListState()
                LaunchedEffect(index) { rail.scrollToItem((index - 1).coerceAtLeast(0)) }
                val shade = AnalogColors.Paper.copy(alpha = 0.94f)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to shade, 0.18f to Color.Transparent, 0.72f to Color.Transparent, 0.9f to shade, 1f to AnalogColors.Paper,
                )).pointerInput(hook.id, canMove) {
                    if (canMove) {
                        var drag = 0f
                        detectVerticalDragGestures(onDragStart = { drag = 0f }, onDragEnd = {
                            if (kotlin.math.abs(drag) > 44.dp.toPx()) move(if (drag < 0) 1 else -1)
                        }) { _, delta -> drag += delta }
                    }
                })
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(review.close) { Icon(painterResource(R.drawable.ic_collapse), "All clips") }
                    Text("${index + 1} / ${review.hooks.size}", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    StampButton("Export", review.export, enabled = !review.busy)
                }
                if (!failed) Box(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp, bottom = transport / 2)) {
                    ClipTools(null, !review.busy, review.edit)
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    controls()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(previewTime(displayedPosition), style = MaterialTheme.typography.labelMedium)
                        IconButton({ move(-1) }, enabled = canMove) {
                            Icon(painterResource(android.R.drawable.ic_media_previous), "Previous clip")
                        }
                        Button(toggle, Modifier.size(58.dp), enabled = !failed, shape = CircleShape, contentPadding = PaddingValues(0.dp)) {
                            Icon(painterResource(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                                if (playing) "Pause preview" else "Play preview", modifier = Modifier.size(32.dp))
                        }
                        IconButton({ move(1) }, enabled = canMove) {
                            Icon(painterResource(android.R.drawable.ic_media_next), "Next clip")
                        }
                        Text(previewTime(durationMs), style = MaterialTheme.typography.labelMedium)
                    }
                    if (showRail) LazyRow(state = rail, modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(review.hooks, key = { _, clip -> clip.id }) { i, clip ->
                            Box(Modifier.size(55.dp, 74.dp).clip(RoundedCornerShape(16.dp))
                                .border(2.dp, if (i == index) AnalogColors.Accent else Color.Transparent, RoundedCornerShape(16.dp))
                                .clickable(enabled = !review.busy) { review.choose(clip.id) }
                                .semantics { selected = i == index; contentDescription = "Clip ${i + 1}: ${clip.title}" }.padding(4.dp)) {
                                SourceThumbnail(source.localUri.toString(), clip.startMs, Modifier.fillMaxSize().clearAndSetSemantics { })
                            }
                        }
                    }
                    if (failed) TextButton(review.draft, enabled = !review.busy) { Text("Render draft") }
                }
            }
        }
        if (!immersive) {
            controls()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = toggle, enabled = !failed) {
                    Text(if (playing) "Pause preview" else "Play preview")
                }
                TextButton(onClick = { seekPreview(0L); player.play() }, enabled = !failed) { Text("Restart") }
                Spacer(Modifier.weight(1f))
                Text(
                    "${previewTime(displayedPosition)} / ${previewTime(durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (onTrim != null) {
                val readyToTrim = !failed && !buffering && !updating && !seeking && scrubPositionMs == null
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(true to "Start here", false to "End here").forEach { (trimStart, label) ->
                        val trimmed = trimClipAtPosition(hook, displayedPosition, trimStart)
                        TextButton(onClick = {
                            if (readyToTrim && player.playbackState == Player.STATE_READY) {
                                player.pause()
                                trimClipAtPosition(hook, player.currentPosition, trimStart)?.let(onTrim)
                            }
                        }, enabled = readyToTrim && trimmed != null && trimmed != hook,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                                contentDescription = if (trimStart) "Set clip start to current playback position"
                                    else "Set clip end to current playback position"
                            }) { Text(label) }
                    }
                }
            }
            Text(
                if (updating) "Updating preview…" else "9:16 · Loops selected cut",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

// Media3 effects start their timeline at the beginning of the clipped item.
internal fun previewCaptionCues(hook: HookSuggestion): List<ExportCaptionCue> {
    val cues = hook.captions.filterNot { it.text.isBlank() }
    return captionsInRange(cues, hook.startMs, hook.endMs).map { it.toExportCue(hook.startMs) }
}

private data class PreviewEffects(
    val width: Int,
    val height: Int,
    val framing: String,
    val cropX: Float,
    val cropY: Float,
    val captionStyle: String,
    val captions: List<ExportCaptionCue>,
    val subtitleLayout: SubtitleLayout?,
    val clipEffects: ClipEffects,
    val durationMs: Long,
) {
    @androidx.annotation.OptIn(UnstableApi::class)
    fun create() = clipVideoEffects(width, height, framing, cropX, cropY, captionStyle, captions, subtitleLayout, clipEffects, durationMs)
}

private fun previewTime(timeMs: Long): String = String.format(
    Locale.ROOT, "%d:%02d.%d", timeMs / 60_000L, timeMs / 1_000L % 60L, timeMs / 100L % 10L,
)
