package dev.pivocut.android.storage

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo
import java.util.UUID

@Entity(tableName = "projects")
data class ProjectRecord(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val sourceUri: String? = null,
    val sourcePath: String? = null,
    val sourceTitle: String? = null,
    val durationMs: Long = 0L,
    @ColumnInfo(defaultValue = "'video/mp4'") val sourceMimeType: String = "video/mp4",
    @ColumnInfo(defaultValue = "0") val sourceWidth: Int = 0,
    @ColumnInfo(defaultValue = "0") val sourceHeight: Int = 0,
    val sourceSizeBytes: Long? = null,
    val topic: String = "",
    val framing: String = "portrait",
    val cropX: Float = 0.5f,
    val cropY: Float = 0.5f,
    val captionStyle: String = "default",
    val hooksJson: String = "[]",
    val captionEditsJson: String = "[]",
    @ColumnInfo(defaultValue = "'[]'") val sourceCaptionsJson: String = "[]",
    val updatedAt: Long = System.currentTimeMillis(),
    val sourceKey: String? = null,
    val captionKey: String? = null,
    val hooksKey: String? = null,
)
