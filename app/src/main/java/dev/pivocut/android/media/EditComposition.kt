package dev.pivocut.android.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import java.io.File

internal fun ClipEffects.primaryMotion() = ClipEffects(zoom = zoom, keyframes = keyframes, autoZoom = autoZoom)

internal fun ClipEffects.afterCompositing() = copy(
    zoom = 1f, keyframes = emptyList(), autoZoom = false, segments = emptyList(), tracks = emptyList(),
)

internal fun compositionCaptions(spec: MediaExportSpec): List<ExportCaptionCue> {
    if (spec.effects.segments.isEmpty()) return spec.captions
    var offset = 0L
    return spec.effects.segments.flatMap { segment ->
        val start = segment.start.mediaTimeMs()
        val end = segment.end.mediaTimeMs()
        val destination = offset
        offset += end - start
        if (segment.source.isNotEmpty() && segment.source != spec.sourceUri) emptyList() else spec.captions.mapNotNull { cue ->
            clipExportCaption(cue, start - spec.captionOriginMs, end - spec.captionOriginMs, spec.captionOriginMs - start + destination)
        }
    }
}

@UnstableApi
internal data class PreparedComposition(val composition: Composition, val requiresAudio: Boolean, val temporaryFiles: List<File>)

@UnstableApi
internal fun buildEditComposition(context: Context, spec: MediaExportSpec): PreparedComposition {
    val effects = spec.effects
    val duration = spec.outputDurationMs
    require(duration > 0L)
    require(effects.overlays.all { it.end * 1000 <= duration + 1 } && effects.tracks.all { it.end * 1000 <= duration + 1 }) {
        "Layer timing must stay inside the output timeline."
    }
    val sourceCache = mutableMapOf<Pair<String, String>, MediaTrackSource>()
    fun source(uri: String, kind: String) = sourceCache.getOrPut(uri to kind) { inspectMediaTrackSource(context, uri, kind) }
    val segments = effects.segments.ifEmpty { listOf(EditSegment(spec.startMs / 1000f, spec.endMs / 1000f)) }
    val metadata = segments.map { source(it.source.ifBlank { spec.sourceUri }, "video") }
    val trackMetadata = effects.tracks.map { source(it.source.ifBlank { spec.sourceUri }, it.kind) }
    segments.zip(metadata).forEach { (segment, info) -> require(segment.end * 1000 <= info.durationMs + 50) { "A sequence segment exceeds its source duration." } }
    effects.tracks.zip(trackMetadata).forEach { (track, info) ->
        require((track.sourceStart + track.end - track.start) * 1000 <= info.durationMs + 50) { "A media track exceeds its source duration." }
    }
    val temporary = mutableListOf<File>()
    fun mediaItem(uri: String, startMs: Long, endMs: Long): MediaItem = MediaItem.Builder().setUri(uri.asMediaUri())
        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()).build()
    var black: File? = null
    fun padding(lengthMs: Long, width: Int, height: Int): EditedMediaItem {
        val file = black ?: File.createTempFile("pivocut-track-", ".png", context.cacheDir).also {
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.BLACK)
            try { it.outputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) } } finally { bitmap.recycle() }
            black = it; temporary += it
        }
        return EditedMediaItem.Builder(MediaItem.Builder().setUri(file.toURI().toString()).setImageDurationMs(lengthMs).build())
            .setFrameRate(30).setRemoveAudio(true).setDurationUs(lengthMs * 1000L)
            .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)))).build()
    }
    try {
        val videoTracks = effects.tracks.withIndex().filter { it.value.kind == "video" }.reversed()
        val trackFrames = videoTracks.map { (index, track) -> mediaTrackFrame(track, trackMetadata[index].width, trackMetadata[index].height) }
        val sequences = mutableListOf<EditedMediaItemSequence>()
        for ((index, track) in videoTracks) {
            val info = trackMetadata[index]
            val builder = EditedMediaItemSequence.Builder(
                if (info.hasAudio) setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO) else setOf(C.TRACK_TYPE_VIDEO),
            )
            val start = track.start.mediaTimeMs(); val end = track.end.mediaTimeMs()
            val frame = mediaTrackFrame(track, info.width, info.height)
            if (start > 0L) builder.addItem(padding(start, frame.width, frame.height))
            val audio = if (info.hasAudio) listOf(ClipAudioProcessor(ClipEffects(audioVolume = track.volume), end - start)) else emptyList()
            builder.addItem(EditedMediaItem.Builder(mediaItem(track.source.ifBlank { spec.sourceUri },
                track.sourceStart.mediaTimeMs(), track.sourceStart.mediaTimeMs() + end - start))
                .setDurationUs(info.durationMs * 1000L)
                .setEffects(Effects(audio, listOf(Presentation.createForWidthAndHeight(frame.width, frame.height, Presentation.LAYOUT_SCALE_TO_FIT)))).build())
            if (end < duration) builder.addItem(padding(duration - end, frame.width, frame.height))
            sequences += builder.build()
        }
        val base = EditedMediaItemSequence.Builder(
            if (metadata.any { it.hasAudio }) setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO) else setOf(C.TRACK_TYPE_VIDEO),
        )
        val captions = compositionCaptions(spec)
        val motion = effects.primaryMotion()
        var timelineOffset = 0L
        segments.forEachIndexed { index, segment ->
            val info = metadata[index]
            val start = segment.start.mediaTimeMs(); val end = segment.end.mediaTimeMs()
            val length = end - start
            val halfTransition = minOf(effects.transitionDuration / 2f, length / 2000f)
            val fadeIn = if (index > 0 && effects.transition == "fade") halfTransition else 0f
            val fadeOut = if (index < segments.lastIndex && effects.transition == "fade") halfTransition else 0f
            // Media3 supplies composition timestamps. Motion spans cuts, while transitions restart at each cut.
            val perItem = clipVideoEffects(info.width, info.height, spec.framing, spec.cropX, spec.cropY, "none",
                captions, spec.subtitleLayout, motion, duration).toMutableList()
            val offsetUs = timelineOffset * 1000L
            if (fadeIn > 0f || fadeOut > 0f) {
                perItem += ClipFadeMatrix(ClipEffects(videoFadeIn = fadeIn, videoFadeOut = fadeOut), length, offsetUs)
            }
            if (effects.transition == "slide") perItem += MatrixTransformation { timeUs ->
                val time = (timeUs - offsetUs).coerceIn(0L, length * 1000L) / 1_000_000f
                val shift = when {
                    index > 0 && time < halfTransition -> 2f * (1f - time / halfTransition)
                    index < segments.lastIndex && time > length / 1000f - halfTransition -> -2f * (time - length / 1000f + halfTransition) / halfTransition
                    else -> 0f
                }
                Matrix().apply { setTranslate(shift, 0f) }
            }
            val audio = buildList {
                if (info.hasAudio && (effects.audioVolume != 1f || effects.audioFadeIn > 0 || effects.audioFadeOut > 0))
                    add(ClipAudioProcessor(effects, duration, timelineOffset))
                if (info.hasAudio && (fadeIn > 0 || fadeOut > 0))
                    add(ClipAudioProcessor(ClipEffects(audioFadeIn = fadeIn, audioFadeOut = fadeOut), length))
            }
            base.addItem(EditedMediaItem.Builder(mediaItem(segment.source.ifBlank { spec.sourceUri }, start, end))
                .setDurationUs(info.durationMs * 1000L).setEffects(Effects(audio, perItem)).build())
            timelineOffset += length
        }
        sequences += base.build()
        effects.tracks.withIndex().filter { it.value.kind == "audio" }.forEach { (index, track) ->
            val builder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            val start = track.start.mediaTimeMs(); val length = track.end.mediaTimeMs() - start
            if (start > 0) builder.addGap(start * 1000L)
            builder.addItem(EditedMediaItem.Builder(mediaItem(track.source.ifBlank { spec.sourceUri },
                track.sourceStart.mediaTimeMs(), track.sourceStart.mediaTimeMs() + length))
                .setDurationUs(trackMetadata[index].durationMs * 1000L).setRemoveVideo(true)
                .setEffects(Effects(listOf(ClipAudioProcessor(ClipEffects(audioVolume = track.volume), length)), emptyList())).build())
            val remaining = duration - start - length
            if (remaining > 0L) builder.addGap(remaining * 1000L)
            sequences += builder.build()
        }
        val global = clipVideoEffects(OUTPUT_WIDTH, OUTPUT_HEIGHT, "fit", .5f, .5f, spec.captionStyle, captions,
            spec.subtitleLayout, effects.afterCompositing(), duration)
        val hasAudio = metadata.any { it.hasAudio } || trackMetadata.any { it.hasAudio }
        val composition = Composition.Builder(sequences)
            .setVideoCompositorSettings(object : VideoCompositorSettings {
                override fun getOutputSize(inputSizes: List<Size>) = Size(OUTPUT_WIDTH, OUTPUT_HEIGHT)
                override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): androidx.media3.common.OverlaySettings {
                    val track = videoTracks.getOrNull(inputId)?.value ?: return StaticOverlaySettings.Builder().build()
                    val frame = trackFrames[inputId]
                    val time = presentationTimeUs / 1_000_000f
                    return StaticOverlaySettings.Builder().setAlphaScale(if (time >= track.start && time < track.end) track.opacity else 0f)
                        .setBackgroundFrameAnchor(2f * frame.x - 1f, 1f - 2f * frame.y).build()
                }
            }).setEffects(Effects(emptyList(), global)).build()
        return PreparedComposition(composition, hasAudio, temporary)
    } catch (error: Exception) {
        temporary.forEach { it.delete() }
        throw error
    }
}
