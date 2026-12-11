package dev.hooky.android.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaCodecList
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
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
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val PROGRESS_INTERVAL_MS = 250L

/** Clip-relative captions passed to the media renderer. */
data class ExportCaptionCue(val startMs: Long, val endMs: Long, val text: String)

/** Export settings for one selected clip. Caption times are relative to the clip. */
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
) {
    init {
        require(startMs >= 0L) { "Clip start must be non-negative." }
        require(endMs > startMs) { "Clip end must be after the start." }
        require(cropX in 0f..1f && cropY in 0f..1f) { "Crop positions must be between 0 and 1." }
        require(captions.size <= 200) { "A clip can contain at most 200 captions." }
        val clipDurationMs = endMs - startMs
        captions.forEach { cue ->
            require(cue.startMs >= 0L && cue.endMs > cue.startMs && cue.endMs <= clipDurationMs && cue.text.isNotBlank()) {
                "Caption timing is invalid."
            }
        }
        require(framing in setOf("auto", "center", "fit")) { "Framing must be auto, center, or fit." }
        require(captionStyle.length <= 40 && '\u0000' !in captionStyle) { "Caption style is invalid." }
    }

    fun withDraftDuration(): MediaExportSpec {
        if (draft) {
            val draftEnd = if (endMs - startMs <= DRAFT_DURATION_MS) endMs else startMs + DRAFT_DURATION_MS
            val draftDuration = draftEnd - startMs
            val draftCaptions = captions.mapNotNull { cue ->
                val clippedEnd = minOf(cue.endMs, draftDuration)
                if (cue.startMs >= clippedEnd) null else cue.copy(endMs = clippedEnd)
            }
            return copy(endMs = draftEnd, captions = draftCaptions)
        }
        return this
    }

    companion object {
        const val DRAFT_DURATION_MS = 10_000L

        fun fromClip(
            sourceUri: Uri,
            startMs: Long,
            endMs: Long,
            framing: String = "auto",
            cropX: Float = 0.5f,
            cropY: Float = 0.5f,
            captionStyle: String = "gold",
            captions: List<ExportCaptionCue> = emptyList(),
            draft: Boolean = false,
        ) = MediaExportSpec(sourceUri.toString(), startMs, endMs, framing, cropX, cropY, captionStyle, captions, draft)
    }

    val effectiveEndMs: Long
        get() = if (draft && endMs - startMs > DRAFT_DURATION_MS) startMs + DRAFT_DURATION_MS else endMs
}

data class MediaExportProgress(val percent: Int, val state: State) {
    enum class State { STARTING, RUNNING, COMPLETE }
}

private data class VideoDimensions(val width: Int, val height: Int, val hasAudio: Boolean)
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

/** Native Android renderer for a selected Hooky clip. */
@UnstableApi
internal class MediaExporter(private val context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    suspend fun export(
        spec: MediaExportSpec,
        output: File,
        onProgress: (MediaExportProgress) -> Unit = {},
    ): File {
        require(output.extension.equals("mp4", ignoreCase = true)) { "Hooky exports must be MP4 files." }
        val effectiveSpec = spec.withDraftDuration()
        val sourceUri = effectiveSpec.sourceUri.asMediaUri()
        val dimensions = withContext(Dispatchers.IO) { readVideoDimensions(sourceUri) }
        return withContext(Dispatchers.Main.immediate) {
            output.parentFile?.let { check(it.isDirectory || it.mkdirs()) { "Unable to create the export folder." } }
            checkEncoderSupport(dimensions.hasAudio)
            if (output.exists() && !output.delete()) {
                throw IOException("Unable to replace existing export: ${output.name}")
            }

        val cancellationCleanup = CompletableDeferred<Unit>()
        try {
            suspendCancellableCoroutine { continuation ->
            val transformer = createTransformer()
            val mediaItem = MediaItem.Builder()
                .setUri(sourceUri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(effectiveSpec.startMs)
                        .setEndPositionMs(effectiveSpec.effectiveEndMs)
                        .setStartsAtKeyFrame(false)
                        .build(),
                )
                .build()
            val effects = Effects(
                emptyList(),
                clipVideoEffects(
                    width = dimensions.width,
                    height = dimensions.height,
                    framing = effectiveSpec.framing,
                    cropX = effectiveSpec.cropX,
                    cropY = effectiveSpec.cropY,
                    captionStyle = effectiveSpec.captionStyle,
                    captions = effectiveSpec.captions,
                ),
            )
            val edited = EditedMediaItem.Builder(mediaItem).setEffects(effects).build()
            val progressHolder = ProgressHolder()
            var progressRunnable: Runnable? = null
            var finished = false

            fun cleanup() {
                progressRunnable?.let(mainHandler::removeCallbacks)
                transformer.removeAllListeners()
            }

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                    if (finished) return
                    finished = true
                    cleanup()
                    val expectedOutput =
                        exportResult.width == OUTPUT_WIDTH &&
                            exportResult.height == OUTPUT_HEIGHT &&
                            exportResult.videoMimeType == MimeTypes.VIDEO_H264 &&
                            if (dimensions.hasAudio) {
                                exportResult.audioMimeType == MimeTypes.AUDIO_AAC
                            } else {
                                exportResult.audioMimeType == null || exportResult.audioMimeType == MimeTypes.AUDIO_AAC
                            }
                    if (!expectedOutput) {
                        output.delete()
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IOException("The device could not produce the requested 1080×1920 H.264/AAC MP4."),
                            )
                        }
                        return
                    }
                    onProgress(MediaExportProgress(100, MediaExportProgress.State.COMPLETE))
                    if (continuation.isActive) continuation.resume(output)
                }

                override fun onError(
                    composition: androidx.media3.transformer.Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    if (finished) return
                    finished = true
                    cleanup()
                    output.delete()
                    if (continuation.isActive) continuation.resumeWithException(exportException)
                }
            }

            transformer.addListener(listener)
            continuation.invokeOnCancellation {
                mainHandler.post {
                    try {
                        if (!finished) {
                            finished = true
                            cleanup()
                            transformer.cancel()
                            output.delete()
                        }
                    } finally {
                        cancellationCleanup.complete(Unit)
                    }
                }
            }

            onProgress(MediaExportProgress(0, MediaExportProgress.State.STARTING))
            progressRunnable = object : Runnable {
                override fun run() {
                    if (finished || !continuation.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(MediaExportProgress(progressHolder.progress.coerceIn(0, 99), MediaExportProgress.State.RUNNING))
                    } else {
                        onProgress(MediaExportProgress(0, MediaExportProgress.State.RUNNING))
                    }
                    mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
                }
            }.also { mainHandler.post(it) }

            try {
                transformer.start(edited, output.absolutePath)
            } catch (error: Exception) {
                finished = true
                cleanup()
                output.delete()
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { cancellationCleanup.await() }
            output.delete()
            throw cancelled
        }
    }
    }

    private fun readVideoDimensions(uri: Uri): VideoDimensions {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?: throw IOException("Unable to read the source video width.")
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?: throw IOException("Unable to read the source video height.")
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (rotation == 90 || rotation == 270) VideoDimensions(height, width, hasAudio)
            else VideoDimensions(width, height, hasAudio)
        } finally {
            retriever.release()
        }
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

