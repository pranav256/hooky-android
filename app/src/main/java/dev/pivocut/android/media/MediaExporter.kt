package dev.pivocut.android.media

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.EncoderSelector
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PROGRESS_INTERVAL_MS = 250L

/** Caption times are relative to the selected source window. */
data class ExportCaptionCue(val startMs: Long, val endMs: Long, val text: String, val words: List<CaptionWord> = emptyList(),
    val wordIndices: List<Int> = emptyList())

/** The caption origin includes any original-source cuts that precede the clip trim. */
data class MediaExportSpec(
    val sourceUri: String,
    val startMs: Long,
    val endMs: Long,
    val framing: String = "auto",
    val cropX: Float = 0.5f,
    val cropY: Float = 0.5f,
    val captionStyle: String = "gold",
    val captions: List<ExportCaptionCue> = emptyList(),
    val draft: Boolean = false,
    val subtitleLayout: SubtitleLayout? = null,
    val effects: ClipEffects = ClipEffects(),
) {
    internal val captionOriginMs: Long

    init {
        require(startMs >= 0L) { "Clip start must be non-negative." }
        require(endMs > startMs) { "Clip end must be after the start." }
        require(cropX in 0f..1f && cropY in 0f..1f) { "Crop positions must be between 0 and 1." }
        require(captions.size <= 200) { "A clip can contain at most 200 captions." }
        val clipDurationMs = endMs - startMs
        effects.timelineError(clipDurationMs)?.let { throw IllegalArgumentException(it) }
        val ranges = effects.captionRanges(startMs, endMs, sourceUri)
        captionOriginMs = ranges.first().first
        captions.forEach { cue ->
            require(cue.endMs > cue.startMs && cue.text.isNotBlank() &&
                ranges.any { cue.startMs >= it.first - captionOriginMs && cue.endMs <= it.last - captionOriginMs } &&
                validExportCaptionWords(cue)) {
                "Caption timing is invalid."
            }
        }
        require(framing in setOf("auto", "center", "fit")) { "Framing must be auto, center, or fit." }
        require(captionStyle.length <= 40 && '\u0000' !in captionStyle) { "Caption style is invalid." }
        require(subtitleLayout?.validationError() == null) { subtitleLayout?.validationError().orEmpty() }
    }

    fun withDraftDuration(): MediaExportSpec {
        if (effects.segments.isNotEmpty()) {
            var remaining = outputDurationMs
            val segments = effects.segments.mapNotNull { segment ->
                if (remaining == 0L) return@mapNotNull null
                val start = segment.start.mediaTimeMs()
                val length = segment.end.mediaTimeMs() - start
                val keep = minOf(remaining, length)
                remaining -= keep
                if (keep == length) segment else segment.copy(end = (start + keep) / 1000f)
            }
            val bounded = effects.copy(segments = segments).forDuration(outputDurationMs)
            if (segments == effects.segments) return if (bounded == effects) this else copy(effects = bounded)
            val ranges = bounded.captionRanges(startMs, endMs, sourceUri)
            val shift = captionOriginMs - ranges.first().first
            val draftCaptions = ranges.flatMap { range -> captions.mapNotNull {
                clipExportCaption(it, range.first - captionOriginMs, range.last - captionOriginMs, shift)
            } }
            return copy(effects = bounded, captions = draftCaptions)
        }
        val boundedEffects = effects.forDuration(effectiveEndMs - startMs)
        if (effectiveEndMs == endMs && effects == boundedEffects) return this
        val draftCaptions = captions.mapNotNull { clipExportCaption(it, 0L, effectiveEndMs - startMs) }
        return copy(endMs = effectiveEndMs, captions = draftCaptions, effects = boundedEffects)
    }

    companion object {
        const val DRAFT_DURATION_MS = 10_000L
    }

    val effectiveEndMs: Long
        get() = if (draft && effects.segments.isEmpty() && endMs - startMs > DRAFT_DURATION_MS) startMs + DRAFT_DURATION_MS else endMs
    val outputDurationMs: Long
        get() = effects.outputDurationMs(endMs - startMs).let { if (draft) minOf(it, DRAFT_DURATION_MS) else it }
}

data class MediaExportProgress(val percent: Int, val state: State) {
    enum class State { STARTING, RUNNING, COMPLETE }
}

internal data class CropBounds(val left: Float, val right: Float, val bottom: Float, val top: Float)

internal fun normalizedCrop(width: Int, height: Int, cropX: Float, cropY: Float): CropBounds {
    require(width > 0 && height > 0)
    require(cropX in 0f..1f && cropY in 0f..1f)
    val inputAspect = width.toFloat() / height
    val outputAspect = OUTPUT_WIDTH.toFloat() / OUTPUT_HEIGHT
    val cropWidth = if (inputAspect > outputAspect) outputAspect / inputAspect else 1f
    val cropHeight = if (inputAspect < outputAspect) inputAspect / outputAspect else 1f
    val left = -1f + 2f * (1f - cropWidth) * cropX
    val bottom = -1f + 2f * (1f - cropHeight) * cropY
    return CropBounds(left, left + 2f * cropWidth, bottom, bottom + 2f * cropHeight)
}

/** Native Android renderer for a selected Pivocut clip. */
@UnstableApi
internal class MediaExporter(context: Context) {
    private val appContext = context.applicationContext

    /** Returns whether the source requires an audio track in the published clip. */
    suspend fun export(
        spec: MediaExportSpec,
        output: File,
        onProgress: (MediaExportProgress) -> Unit = {},
    ): Boolean {
        require(output.extension.equals("mp4", ignoreCase = true)) { "Pivocut exports must be MP4 files." }
        val clip = spec.withDraftDuration()
        val source = withContext(Dispatchers.IO) {
            output.parentFile?.let { check(it.isDirectory || it.mkdirs()) { "Unable to create the export folder." } }
            check(!output.exists()) { "The export staging file already exists." }
            readSourceVideo(appContext, clip).also { checkEncoderSupport(it.hasAudio) }
        }
        val prepared = if (clip.effects.segments.isNotEmpty() || clip.effects.tracks.isNotEmpty())
            withContext(Dispatchers.IO) { buildEditComposition(appContext, clip) } else null
        val requiresAudio = prepared?.requiresAudio ?: source.hasAudio
        val edited = if (prepared == null) {
            val item = MediaItem.Builder()
            .setUri(clip.sourceUri.asMediaUri())
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.startMs)
                    .setEndPositionMs(clip.endMs)
                    .setStartsAtKeyFrame(false)
                    .build(),
            )
            .build()
            val effects = clipVideoEffects(
            source.width, source.height, clip.framing, clip.cropX, clip.cropY, clip.captionStyle, clip.captions,
            clip.subtitleLayout, clip.effects, clip.endMs - clip.startMs,
        )
            val audioEffects = if (clip.effects.audioVolume != 1f || clip.effects.audioFadeIn > 0f || clip.effects.audioFadeOut > 0f) {
            listOf(ClipAudioProcessor(clip.effects, clip.endMs - clip.startMs))
        } else emptyList()
            EditedMediaItem.Builder(item).setEffects(Effects(audioEffects, effects)).build()
        } else null
        try {
        checkEncoderSupport(requiresAudio)
        withContext(Dispatchers.Main.immediate) {
            val transformer = createTransformer()
            val encoded = CompletableDeferred<ExportResult>()
            transformer.addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    encoded.complete(exportResult)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    encoded.completeExceptionally(exportException)
                }
            })
            try {
                ensureActive()
                if (prepared == null) transformer.start(requireNotNull(edited), output.absolutePath)
                else transformer.start(prepared.composition, output.absolutePath)
                onProgress(MediaExportProgress(0, MediaExportProgress.State.STARTING))
                val reporter = launch {
                    val holder = ProgressHolder()
                    var last = -1
                    while (!encoded.isCompleted) {
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val percent = holder.progress.coerceIn(0, 98)
                            if (percent > last) {
                                last = percent
                                onProgress(MediaExportProgress(percent, MediaExportProgress.State.RUNNING))
                            }
                        }
                        delay(PROGRESS_INTERVAL_MS)
                    }
                }
                val result = try {
                    encoded.await()
                } finally {
                    reporter.cancel()
                }
                if (result.width != OUTPUT_WIDTH || result.height != OUTPUT_HEIGHT ||
                    result.videoMimeType != MimeTypes.VIDEO_H264 ||
                    (requiresAudio || result.audioMimeType != null) && result.audioMimeType != MimeTypes.AUDIO_AAC) {
                    error("The device could not produce the requested 1080×1920 H.264/AAC MP4.")
                }
                onProgress(MediaExportProgress(99, MediaExportProgress.State.COMPLETE))
            } finally {
                transformer.removeAllListeners()
                // Keep cancellation on the transformer's looper and finish before the worker can retry.
                if (!encoded.isCompleted) transformer.cancel()
            }
        }
        } finally {
            prepared?.temporaryFiles?.forEach { it.delete() }
        }
        return requiresAudio
    }

    private fun createTransformer(): Transformer {
        val hardwarePreferred = EncoderSelector { mimeType ->
            ImmutableList.copyOf(
                EncoderSelector.DEFAULT.selectEncoderInfos(mimeType)
                    .sortedByDescending { EncoderUtil.isHardwareAccelerated(it, mimeType) },
            )
        }
        val encoderFactory = DefaultEncoderFactory.Builder(appContext)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(12_000_000).build())
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(192_000).build())
            .setVideoEncoderSelector(hardwarePreferred)
            .setEnableFallback(false)
            .build()
        return Transformer.Builder(appContext)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setPortraitEncodingEnabled(true)
            .setEncoderFactory(encoderFactory)
            .build()
    }

    private fun checkEncoderSupport(hasAudio: Boolean) {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        // Some encoders accept 1080p despite advertising stricter size alignment.
        // Let codec initialization decide; completed exports still require the exact output format.
        val supportsH264 = codecs.any { info ->
            if (!info.isEncoder) return@any false
            try {
                info.getCapabilitiesForType(MimeTypes.VIDEO_H264).videoCapabilities != null
            } catch (_: RuntimeException) {
                false
            }
        }
        check(supportsH264) {
            "This device does not expose an H.264 video encoder."
        }
        if (hasAudio) {
            check(codecs.any { info ->
                if (!info.isEncoder) return@any false
                try {
                    info.getCapabilitiesForType(MimeTypes.AUDIO_AAC).audioCapabilities != null
                } catch (_: RuntimeException) {
                    false
                }
            }) {
                "This device does not expose an AAC audio encoder. Choose another device to export this clip."
            }
        }
    }

}

fun String.asMediaUri(): Uri = if (startsWith("content://") || startsWith("file://")) Uri.parse(this) else Uri.fromFile(File(this))

