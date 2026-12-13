package dev.hooky.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.hooky.android.media.ExportCaptionCue
import dev.hooky.android.media.clipVideoEffects
import dev.hooky.android.source.ImportedSource
import java.util.Locale
import kotlinx.coroutines.delay

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun ClipPreview(
    source: ImportedSource,
    hook: HookSuggestion,
    framing: String,
    captionStyle: String,
    modifier: Modifier = Modifier,
) {
    if (hook.startMs < 0 || hook.endMs <= hook.startMs || hook.endMs > source.durationMs ||
        source.width <= 0 || source.height <= 0 || hook.cropX !in 0f..1f || hook.cropY !in 0f..1f
    ) {
        Box(modifier, contentAlignment = Alignment.Center) { Text("Enter valid clip settings to preview.") }
        return
    }

    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val durationMs = hook.endMs - hook.startMs
    val selectedRange = remember(hook.startMs, hook.endMs) { hook.startMs to hook.endMs }
    val captions = remember(selectedRange, hook.captions) { previewCaptionCues(hook) }
    val effects = remember(source.width, source.height, hook.cropX, hook.cropY, framing, captionStyle, captions) {
        PreviewEffects(source.width, source.height, framing, hook.cropX, hook.cropY, captionStyle, captions)
    }
    val player = remember(source.localUri, hook.id) {
        ExoPlayer.Builder(context).build().apply {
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

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { playing = playWhenReady }
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_IDLE
                // Seek the same item when looping so effect timestamps restart with the captions.
                if (playbackState == Player.STATE_ENDED && player.playWhenReady) player.seekTo(0L)
            }
            override fun onPlayerError(error: PlaybackException) { failed = true; buffering = false }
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
            activeEffects = effects
            // Re-render a paused frame after a crop, style, or caption edit.
            if (!player.isPlaying) player.seekTo(player.currentPosition)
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
        // Reset the caption clock when a trim changes the source start time.
        player.stop()
        player.setMediaItem(mediaItem)
        player.prepare()
        activeRange = selectedRange
    }
    LaunchedEffect(player, durationMs) {
        while (true) {
            positionMs = player.currentPosition.coerceIn(0L, durationMs)
            delay(100)
        }
    }

    val displayedPosition = (scrubPositionMs ?: positionMs).coerceIn(0L, durationMs)
    val updating = effects != activeEffects || selectedRange != activeRange
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val frameWidth = minOf(maxWidth, maxHeight * 9f / 16f)
            AndroidView(
                modifier = Modifier.width(frameWidth).aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(4.dp)).background(Color.Black),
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
                        player.seekTo(0L)
                        player.prepare()
                    }) { Text("Retry preview") }
                }
            } else if (buffering) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading clip preview" })
            }
        }
        Slider(
            value = displayedPosition.toFloat(),
            onValueChange = { scrubPositionMs = it.toLong() },
            onValueChangeFinished = {
                scrubPositionMs?.let { player.seekTo(it); positionMs = it }
                scrubPositionMs = null
            },
            valueRange = 0f..durationMs.toFloat(),
            enabled = !failed && activeRange == selectedRange,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "Clip preview position"
                stateDescription = "${previewTime(displayedPosition)} of ${previewTime(durationMs)}"
            },
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (player.playWhenReady) player.pause() else player.play() }, enabled = !failed) {
                Text(if (playing) "Pause preview" else "Play preview")
            }
            TextButton(onClick = { player.seekTo(0L); player.play() }, enabled = !failed) { Text("Restart") }
            Spacer(Modifier.weight(1f))
            Text(
                "${previewTime(displayedPosition)} / ${previewTime(durationMs)}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        Text(
            if (updating) "Updating preview…" else "9:16 · Loops selected cut",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

// Media3 effects start their timeline at the beginning of the clipped item.
internal fun previewCaptionCues(hook: HookSuggestion): List<ExportCaptionCue> {
    val cues = hook.captions.filterNot { it.text.isBlank() }
    return captionsInRange(cues, hook.startMs, hook.endMs).map { cue ->
        ExportCaptionCue(cue.startMs - hook.startMs, cue.endMs - hook.startMs, cue.text)
    }
}

private data class PreviewEffects(
    val width: Int,
    val height: Int,
    val framing: String,
    val cropX: Float,
    val cropY: Float,
    val captionStyle: String,
    val captions: List<ExportCaptionCue>,
) {
    @androidx.annotation.OptIn(UnstableApi::class)
    fun create() = clipVideoEffects(width, height, framing, cropX, cropY, captionStyle, captions)
}

private fun previewTime(timeMs: Long): String = String.format(
    Locale.ROOT, "%d:%02d.%d", timeMs / 60_000L, timeMs / 1_000L % 60L, timeMs / 100L % 10L,
)
