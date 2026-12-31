package dev.pivocut.android.source

import android.net.Uri

/** A validated, permission-retained reference to a user-selected video. */
data class ImportedSource(
    val id: String,
    val title: String,
    val localUri: Uri,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long?,
    val mimeType: String = "video/mp4",
)
