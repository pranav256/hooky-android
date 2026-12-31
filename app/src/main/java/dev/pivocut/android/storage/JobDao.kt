package dev.pivocut.android.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface JobDao {
    @Query("SELECT * FROM jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<JobRecord>>

    @Query("SELECT * FROM jobs WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeForProject(projectId: String): Flow<List<JobRecord>>

    @Query("SELECT * FROM jobs WHERE id = :id LIMIT 1")
    suspend fun get(id: String): JobRecord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: JobRecord)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<JobRecord>)
}
