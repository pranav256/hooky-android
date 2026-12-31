package dev.hooky.android.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.MimeTypes
import androidx.core.content.FileProvider
import dev.hooky.android.storage.JobRecord
import dev.hooky.android.integration.contentDigest
import dev.hooky.android.integration.stageKey
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal enum class ExportCheck(val message: String) {
    VALID("Video checked"),
    MISSING("The saved video is missing. Export the clip again to replace it."),
    INACCESSIBLE("Hooky can’t open this video. Check storage and video access, then try again."),
    INVALID("This video is incomplete or doesn’t match the edit. Export the clip again."),
}

internal data class ExportTrack(
    val mime: String,
    val durationUs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val rotation: Int = 0,
)

internal fun matchesExport(spec: MediaExportSpec?, video: ExportTrack?, audio: ExportTrack?, requiresAudio: Boolean): Boolean {
    if (video == null || video.mime != MimeTypes.VIDEO_H264 || video.width != OUTPUT_WIDTH ||
        video.height != OUTPUT_HEIGHT || video.rotation != 0) return false
    val expectedUs = if (spec == null) video.durationUs else spec.outputDurationMs * 1_000L
    fun matches(durationUs: Long) = durationUs > 0 && expectedUs > 0 && abs(durationUs - expectedUs) < 500_000L
    if (!matches(video.durationUs)) return false
    return if (audio == null) !requiresAudio else audio.mime == MimeTypes.AUDIO_AAC && matches(audio.durationUs)
}

private fun MediaFormat.track(): ExportTrack {
    fun int(key: String) = if (containsKey(key)) getInteger(key) else 0
    return ExportTrack(
        getString(MediaFormat.KEY_MIME).orEmpty(),
        if (containsKey(MediaFormat.KEY_DURATION)) getLong(MediaFormat.KEY_DURATION) else 0,
        int(MediaFormat.KEY_WIDTH), int(MediaFormat.KEY_HEIGHT), int(MediaFormat.KEY_ROTATION),
    )
}

private inline fun <T> FileDescriptor.inspectTracks(block: MediaExtractor.(List<ExportTrack>) -> T): T {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(this)
        return extractor.block(List(extractor.trackCount) { extractor.getTrackFormat(it).track() })
    } finally {
        extractor.release()
    }
}

internal data class SourceVideo(val width: Int, val height: Int, val hasAudio: Boolean)
internal data class MediaTrackSource(val durationMs: Long, val width: Int, val height: Int, val hasAudio: Boolean)

internal fun inspectMediaTrackSource(context: Context, uri: String, kind: String): MediaTrackSource {
    require(kind == "video" || kind == "audio")
    require(uri.startsWith("content://") || uri.startsWith("file://") || !uri.contains("://"))
    return requireNotNull(context.contentResolver.openFileDescriptor(uri.asMediaUri(), "r")) { "The selected source is unavailable." }.use { descriptor ->
        descriptor.fileDescriptor.inspectTracks { tracks ->
            val video = tracks.firstOrNull { it.mime.startsWith("video/") && it.width > 0 && it.height > 0 }
            val audio = tracks.firstOrNull { it.mime.startsWith("audio/") }
            val required = if (kind == "video") video else audio
            require(required != null && required.durationUs > 0) { "The selected source has no readable $kind stream." }
            val rotate = video?.rotation == 90 || video?.rotation == 270
            MediaTrackSource(required.durationUs / 1000L,
                if (rotate) video?.height ?: 0 else video?.width ?: 0,
                if (rotate) video?.width ?: 0 else video?.height ?: 0, audio != null)
        }
    }
}

internal fun readSourceVideo(context: Context, spec: MediaExportSpec): SourceVideo {
    try {
        val source = context.contentResolver.openFileDescriptor(spec.sourceUri.asMediaUri(), "r")
            ?: throw IOException("Source storage is unavailable. Check storage and try again.")
        return source.use { descriptor ->
            descriptor.fileDescriptor.inspectTracks { tracks ->
                val video = tracks.firstOrNull { it.mime.startsWith("video/") && it.width > 0 && it.height > 0 }
                    ?: error("No readable video track. Choose a playable source video.")
                val audio = tracks.any { it.mime.startsWith("audio/") }
                if (video.rotation == 90 || video.rotation == 270) SourceVideo(video.height, video.width, audio)
                else SourceVideo(video.width, video.height, audio)
            }
        }
    } catch (_: FileNotFoundException) {
        throw FileNotFoundException("The source video is unavailable. Choose it again in the file picker.")
    } catch (_: SecurityException) {
        throw SecurityException("Hooky lost access to the source. Choose the video again in the file picker.")
    }
}

internal suspend fun sourceHasAudio(context: Context, spec: MediaExportSpec): Boolean? = withContext(Dispatchers.IO) {
    try {
        if (spec.effects.segments.isEmpty() && spec.effects.tracks.isEmpty()) readSourceVideo(context, spec).hasAudio
        else {
            val segments = spec.effects.segments.ifEmpty { listOf(EditSegment(spec.startMs / 1000f, spec.endMs / 1000f)) }
            segments.any { inspectMediaTrackSource(context, it.source.ifBlank { spec.sourceUri }, "video").hasAudio } ||
                spec.effects.tracks.any { inspectMediaTrackSource(context, it.source.ifBlank { spec.sourceUri }, it.kind).hasAudio }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal suspend fun verifyExport(
    context: Context,
    uri: Uri,
    spec: MediaExportSpec?,
    requiresAudio: Boolean? = null,
    expectedBytes: Long? = null,
): ExportCheck = withContext(Dispatchers.IO) {
    val output = try {
        context.contentResolver.openFileDescriptor(uri, "r")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (missing: FileNotFoundException) {
        return@withContext missingStatus(context, uri, missing)
    } catch (_: Exception) {
        return@withContext ExportCheck.INACCESSIBLE
    } ?: return@withContext ExportCheck.INACCESSIBLE
    try {
        output.use { descriptor ->
            val size = descriptor.statSize
            if (size == 0L || (expectedBytes != null && size != expectedBytes)) return@withContext ExportCheck.INVALID
            val fd = descriptor.fileDescriptor
            val durationUs = fd.inspectTracks { tracks ->
                val video = tracks.singleOrNull { it.mime.startsWith("video/") }
                    ?: return@withContext ExportCheck.INVALID
                val audio = tracks.singleOrNull { it.mime.startsWith("audio/") }
                val required = requiresAudio ?: (audio == null && spec != null && sourceHasAudio(context, spec) == true)
                if (tracks.size != (if (audio == null) 1 else 2) || !matchesExport(spec, video, audio, required)) {
                    return@withContext ExportCheck.INVALID
                }
                if (audio != null) {
                    selectTrack(tracks.indexOf(audio))
                    seekTo((audio.durationUs - 250_000L).coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    if (sampleTime < 0 || sampleTime <= audio.durationUs - 500_000L ||
                        readSampleData(ByteBuffer.allocate(65_536), 0) <= 0) return@withContext ExportCheck.INVALID
                }
                video.durationUs
            }
            ensureActive()
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(fd)
                for (timeUs in longArrayOf(0L, (durationUs - 100_000L).coerceAtLeast(0))) {
                    ensureActive()
                    val frame = if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 90, 160)
                    } else {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    }
                    if (frame == null) return@withContext ExportCheck.INVALID
                    frame.recycle()
                }
            } finally {
                retriever.release()
            }
            ExportCheck.VALID
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SecurityException) {
        ExportCheck.INACCESSIBLE
    } catch (_: IOException) {
        ExportCheck.INVALID
    } catch (_: RuntimeException) {
        ExportCheck.INVALID
    }
}

private fun JobRecord.videoUri(): Uri? = JSONArray(outputFilesJson).let {
    if (it.length() == 0) null else Uri.parse(it.getString(0))
}

internal suspend fun verifySavedExport(context: Context, job: JobRecord, receipt: ((String) -> Unit)? = null): ExportCheck = try {
    val request = job.requestJson?.let(::JSONObject)
    val uri = job.videoUri()
    when {
        uri == null -> ExportCheck.MISSING
        request != null && (request.optString("jobId", job.id) != job.id ||
            request.optString("projectId", job.projectId) != job.projectId) -> ExportCheck.INVALID
        request == null -> verifyExport(context, uri, null)
        else -> withContext(Dispatchers.IO) {
            val spec = parseExportSpec(request)
            val previous = request.remove("verifiedDigest")
            if (previous == null) {
                val result = verifyExport(context, uri, spec, request.opt("requiresAudio") as? Boolean,
                    request.optLong("encodedBytes").takeIf { it > 0 })
                if (result != ExportCheck.VALID || receipt == null) return@withContext result
            }
            // Reuse a successful decode only for identical bytes, URI and edit settings.
            val hash = context.contentResolver.openInputStream(uri)?.use { it.contentDigest() }
                ?: return@withContext ExportCheck.INACCESSIBLE
            val key = stageKey("export-v1", uri.toString(), request.toString(), hash)
            if (previous != null && previous != key) return@withContext ExportCheck.INVALID
            receipt?.invoke(request.put("verifiedDigest", key).toString())
            ExportCheck.VALID
        }
    }
} catch (e: FileNotFoundException) {
    missingStatus(context, requireNotNull(job.videoUri()), e)
} catch (_: IOException) {
    ExportCheck.INACCESSIBLE
} catch (_: SecurityException) {
    ExportCheck.INACCESSIBLE
} catch (_: JSONException) {
    ExportCheck.INVALID
} catch (_: IllegalArgumentException) {
    ExportCheck.INVALID
}

// Version 4 made the video visible before saving its URI. Only adopt an exact, app-owned match.
private fun legacyOutput(context: Context, job: JobRecord): Uri? {
    if (job.workId != null || job.status == "queued" || !job.id.matches(Regex("[0-9a-f-]{36}"))) return null
    val suffix = "-${job.id}.mp4"
    if (Build.VERSION.SDK_INT < 29) {
        val paths = listOfNotNull(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), File(context.filesDir, "exports"))
        val matches = paths.flatMap { File(it, "Hooky").listFiles().orEmpty().filter { file -> file.name.endsWith(suffix) } }
        check(matches.size <= 1)
        return matches.firstOrNull()?.let { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
    }
    val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    return checkNotNull(context.contentResolver.query(collection, arrayOf(MediaStore.Video.Media._ID),
        "_display_name LIKE ? AND relative_path = ? AND owner_package_name = ? AND is_pending = 0",
        arrayOf("%$suffix", "Movies/Hooky/", context.packageName), null)).use { cursor ->
        check(cursor.count <= 1)
        if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
    }
}

internal suspend fun reconcilePublished(context: Context, job: JobRecord): JobRecord = withContext(Dispatchers.IO) {
    fun failure(reason: ExportCheck) = job.copy(
        status = if (reason == ExportCheck.INACCESSIBLE) "unavailable" else "failed",
        message = reason.message, verified = false,
    )
    try {
        val uri = job.videoUri() ?: legacyOutput(context, job) ?: return@withContext job
        val saved = job.copy(outputFilesJson = JSONArray().put(uri.toString()).toString())
        var request = saved.requestJson
        val result = verifySavedExport(context, saved) { request = it }
        if (result != ExportCheck.VALID) return@withContext failure(result)
        if (Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY) {
            val resolver = context.contentResolver
            val pending = MediaStore.Video.Media.IS_PENDING
            val needsPublish = checkNotNull(resolver.query(uri, arrayOf(pending, MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                null, null, null)).use {
                check(it.moveToFirst() && it.getString(1) == context.packageName)
                it.getInt(0) == 1
            }
            if (needsPublish) {
                check(resolver.update(uri, ContentValues().apply { put(pending, 0) }, null, null) == 1)
                checkNotNull(resolver.openFileDescriptor(uri, "r")).use { check(it.statSize > 0) }
            }
        }
        saved.copy(requestJson = request, status = "completed", verified = true, progress = 1f,
            message = if (uri.authority == MediaStore.AUTHORITY) "Saved to Movies/Hooky" else "Ready to share")
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        failure(ExportCheck.INACCESSIBLE)
    }
}

private fun missingStatus(context: Context, uri: Uri, error: FileNotFoundException): ExportCheck {
    if (Environment.getExternalStorageState() !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)) {
        return ExportCheck.INACCESSIBLE
    }
    val missing = when {
        uri.authority == MediaStore.AUTHORITY -> try {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.Video.Media._ID), null, null, null,
            )?.use { !it.moveToFirst() } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            false
        }
        // ParcelFileDescriptor drops the ErrnoException cause, retaining only its message.
        uri.scheme == "file" || uri.authority == "${context.packageName}.fileprovider" ->
            error.message?.contains("ENOENT") == true
        else -> false
    }
    return if (missing) ExportCheck.MISSING else ExportCheck.INACCESSIBLE
}
