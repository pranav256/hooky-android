package dev.hooky.android.storage

import kotlinx.coroutines.flow.Flow

class HookyRepository(
    private val projects: ProjectDao,
    private val jobs: JobDao,
) {
    fun observeProjects(): Flow<List<ProjectRecord>> = projects.observeAll()

    suspend fun getProject(id: String): ProjectRecord? = projects.get(id)

    suspend fun saveProject(project: ProjectRecord) {
        projects.upsert(project.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteProject(id: String) = projects.delete(id)

    fun observeAllJobs(): Flow<List<JobRecord>> = jobs.observeAll()

    fun observeJobs(projectId: String): Flow<List<JobRecord>> = jobs.observeForProject(projectId)

    suspend fun getJob(id: String): JobRecord? = jobs.get(id)

    suspend fun saveJob(job: JobRecord) {
        jobs.upsert(job.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteJob(id: String) = jobs.delete(id)
}
