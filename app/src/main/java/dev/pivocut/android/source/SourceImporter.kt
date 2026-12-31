package dev.pivocut.android.source

import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.coroutineContext

class SourceImportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Validates a SAF video reference without copying or buffering the source media. */
object SourceImporter {
    const val MAX_DURATION_MS = 24L * 60L * 60L * 1000L

    internal suspend fun importDownloaded(context: Context, file: java.io.File, id: String, title: String): ImportedSource = withContext(Dispatchers.IO) {
        require(file.canonicalFile.toPath().startsWith(context.filesDir.canonicalFile.toPath()))
        val uri = Uri.fromFile(file)
        val metadata = probeVideo(context, uri)
        SourceImportRules.validateMetadata("mp4", metadata.durationMs, metadata.width, metadata.height, metadata.hasVideoTrack)
        ImportedSource(id, title, uri, metadata.durationMs, metadata.width, metadata.height, file.length(), "video/mp4")
    }

    suspend fun importLocal(
        context: Context,
        uri: Uri,
        displayName: String? = null,
        mimeType: String? = null,
    ): ImportedSource = withContext(Dispatchers.IO) {
        inspectLocal(context, uri, displayName, mimeType).also { retainReadPermission(context.contentResolver, uri) }
    }

    internal suspend fun inspectLocal(context: Context, uri: Uri, displayName: String? = null, mimeType: String? = null) = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") {
            throw SourceImportException("Choose the video with Android's file picker so Pivocut can keep access to it.")
        }

        val details = readDetails(context, uri, displayName, mimeType)
        val extension = SourceImportRules.extension(details.name, details.mimeType)
        SourceImportRules.validateExtension(extension)

        val resolvedMimeType = SourceImportRules.mimeType(extension, details.mimeType)
        val metadata = probeVideo(context, uri)
        SourceImportRules.validateMetadata(extension, metadata.durationMs, metadata.width, metadata.height, metadata.hasVideoTrack)
        coroutineContext.ensureActive()

        ImportedSource(
            id = UUID.randomUUID().toString(),
            title = SourceImportRules.title(details.name, extension),
            localUri = uri,
            durationMs = metadata.durationMs,
            width = metadata.width,
            height = metadata.height,
            sizeBytes = details.reportedSize,
            mimeType = resolvedMimeType,
        )
    }

    private fun readDetails(context: Context, uri: Uri, displayName: String?, mimeType: String?): SourceDetails {
        var name = displayName?.takeIf(String::isNotBlank)
        var reportedSize: Long? = null
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (name.isNullOrBlank() && nameColumn >= 0) name = cursor.getString(nameColumn)
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) reportedSize = cursor.getLong(sizeColumn)
                    }
                }
        } catch (error: SecurityException) {
            throw SourceImportException("Android can no longer read this video. Choose it again from the file picker.", error)
        } catch (error: IllegalArgumentException) {
            throw SourceImportException("Android can no longer read this video. Choose it again from the file picker.", error)
        }
        val resolvedName = name?.takeIf(String::isNotBlank)
            ?: uri.lastPathSegment?.takeIf(String::isNotBlank)
            ?: throw SourceImportException("The selected video has no usable name.")
        return SourceDetails(resolvedName, mimeType ?: context.contentResolver.getType(uri), reportedSize)
    }

    private fun probeVideo(context: Context, uri: Uri): VideoMetadata {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val width = if (rotation == 90 || rotation == 270) rawHeight else rawWidth
            val height = if (rotation == 90 || rotation == 270) rawWidth else rawHeight
            val hasVideoTrack = context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(descriptor.fileDescriptor)
                    (0 until extractor.trackCount).any { index ->
                        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    }
                } finally {
                    extractor.release()
                }
            } ?: false
            return VideoMetadata(duration, width, height, hasVideoTrack)
        } catch (error: RuntimeException) {
            throw SourceImportException(
                "Could not read this video. Choose a playable video with a duration of at most 24 hours.",
                error,
            )
        } catch (error: IOException) {
            throw SourceImportException(
                "Could not read this video. Choose a playable video with a duration of at most 24 hours.",
                error,
            )
        } finally {
            retriever.release()
        }
    }

    internal fun retainReadPermission(resolver: android.content.ContentResolver, uri: Uri) {
        val alreadyPersisted = resolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        retainReadPermission(alreadyPersisted) {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private data class SourceDetails(val name: String, val mimeType: String?, val reportedSize: Long?)
    private data class VideoMetadata(val durationMs: Long, val width: Int, val height: Int, val hasVideoTrack: Boolean)
}

internal fun retainReadPermission(alreadyPersisted: Boolean, takePermission: () -> Unit) {
    if (alreadyPersisted) return
    try {
        takePermission()
    } catch (error: SecurityException) {
        throw SourceImportException("Android did not grant persistent access to this video. Choose it again from the file picker.", error)
    } catch (error: IllegalArgumentException) {
        throw SourceImportException("Android did not grant persistent access to this video. Choose it again from the file picker.", error)
    }
}

internal object SourceImportRules {
    private val allowedExtensions = setOf("mp4", "mov", "mkv", "webm", "m4v")
    private val mimeExtensions = mapOf(
        "video/mp4" to "mp4",
        "video/quicktime" to "mov",
        "video/x-matroska" to "mkv",
        "video/webm" to "webm",
        "video/x-m4v" to "m4v",
    )
    private val extensionMimes = mimeExtensions.entries.associate { (mime, extension) -> extension to mime }

    fun mimeType(extension: String, reportedMimeType: String?): String =
        reportedMimeType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.startsWith("video/") }
            ?: extensionMimes[extension]
            ?: throw SourceImportException("Could not determine the selected video's MIME type.")

    fun extension(name: String, mimeType: String?): String {
        val fromName = name.substringAfterLast('.', "").lowercase()
        return fromName.ifBlank { mimeExtensions[mimeType?.substringBefore(';')?.trim()?.lowercase()] ?: "" }
    }

    fun validateExtension(extension: String) {
        if (extension !in allowedExtensions) {
            throw SourceImportException("Choose an MP4, MOV, MKV, WebM, or M4V video.")
        }
    }

    fun validateMetadata(extension: String, durationMs: Long, width: Int, height: Int, hasVideoTrack: Boolean) {
        validateExtension(extension)
        if (durationMs !in 1..SourceImporter.MAX_DURATION_MS) {
            throw SourceImportException("Choose a video with a valid duration of at most 24 hours.")
        }
        if (!hasVideoTrack || width <= 0 || height <= 0) {
            throw SourceImportException("The selected file does not contain a readable video stream.")
        }
    }

    fun title(name: String, extension: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.substring(dot + 1).equals(extension, ignoreCase = true)) {
            name.substring(0, dot).ifBlank { name }
        } else name
    }
}
