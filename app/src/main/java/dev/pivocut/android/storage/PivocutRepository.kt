package dev.pivocut.android.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PivocutRepository(
    private val projects: ProjectDao,
    private val jobs: JobDao,
) {
    fun observeProjects(): Flow<List<ProjectRecord>> = projects.observeAll()

    suspend fun getProject(id: String): ProjectRecord? = projects.get(id)

    private val projectLock = Mutex()

    suspend fun saveProject(project: ProjectRecord) = projectLock.withLock {
        projects.upsert(project.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun updateProject(id: String, transform: (ProjectRecord) -> ProjectRecord): ProjectRecord? = projectLock.withLock {
        val current = projects.get(id) ?: return@withLock null
        val next = transform(current)
        if (next == current) current
        else next.copy(updatedAt = System.currentTimeMillis()).also { projects.upsert(it) }
    }

    suspend fun deleteProject(id: String) = projectLock.withLock { projects.delete(id) }

    fun observeAllJobs(): Flow<List<JobRecord>> = jobs.observeAll()

    fun observeJobs(projectId: String): Flow<List<JobRecord>> = jobs.observeForProject(projectId)

    suspend fun getJob(id: String): JobRecord? = jobs.get(id)

    internal suspend fun saveBatch(rows: List<JobRecord>) = jobs.upsertAll(rows)

    suspend fun saveJob(job: JobRecord) {
        jobs.upsert(job.copy(updatedAt = System.currentTimeMillis()))
    }
}
