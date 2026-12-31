package dev.pivocut.android.storage

import androidx.room.Dao
import androidx.room.Upsert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ProjectRecord>>

    @Query("SELECT * FROM projects WHERE id = :id LIMIT 1")
    suspend fun get(id: String): ProjectRecord?

    @Upsert
    suspend fun upsert(project: ProjectRecord)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun delete(id: String)
}
