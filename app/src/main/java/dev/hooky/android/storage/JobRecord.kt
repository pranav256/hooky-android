package dev.hooky.android.storage

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "jobs",
    foreignKeys = [
        ForeignKey(
            entity = ProjectRecord::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("projectId")],
)
data class JobRecord(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val kind: String,
    val status: String = "queued",
    val progress: Float = 0f,
    val message: String? = null,
    /** JSON array of app-relative paths or content URIs. Media bytes are not stored in Room. */
    val outputFilesJson: String = "[]",
    /** Canonical non-secret export settings for retry; the video itself remains a content URI. */
    val requestJson: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
)
