package dev.pivocut.android.storage

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.pivocut.android.media.ExportCheck
import dev.pivocut.android.media.reconcilePublished
import dev.pivocut.android.media.verifySavedExport
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

@androidx.annotation.OptIn(UnstableApi::class)
internal object JobRecovery {
    // Room and WorkManager use separate databases. Serialize observation with both writes.
    val mutex = Mutex()

    suspend fun refresh(context: Context, repository: PivocutRepository, projectId: String? = null, checkHistory: Boolean = true) = withContext(Dispatchers.IO) {
        val rows = (projectId?.let(repository::observeJobs) ?: repository.observeAllJobs()).first()
        for (row in rows) {
            if (row.active) mutex.withLock {
                repository.getJob(row.id)?.let { inspect(context, repository, it) }
            } else if (checkHistory && row.kind == "export" && row.status in setOf("completed", "unavailable")) {
                verify(context, repository, row)
            }
        }
    }

    suspend fun verify(context: Context, repository: PivocutRepository, job: JobRecord): Boolean = withContext(Dispatchers.IO) {
        if (job.kind != "export" || job.status !in setOf("completed", "unavailable")) return@withContext false
        val result = if (job.status == "unavailable") reconcilePublished(context, job) else checked(context, job)
        mutex.withLock {
            if (repository.getJob(job.id) != job) return@withLock false
            if (result != job) repository.saveJob(result)
            result.verified && result.status == "completed"
        }
    }

    suspend fun checked(context: Context, job: JobRecord): JobRecord = when (val result = verifySavedExport(context, job)) {
        ExportCheck.VALID -> job.copy(verified = true)
        else -> job.copy(verified = false, status = if (result == ExportCheck.INACCESSIBLE) "unavailable" else "failed",
            message = result.message)
    }

    // Called under mutex. A failed or ambiguous observation never authorizes replacement.
    suspend fun inspect(context: Context, repository: PivocutRepository, job: JobRecord): JobRecord {
        if (!job.active) return job
        val records = try {
            WorkManager.getInstance(context).getWorkInfosByTag(job.id).get(5, TimeUnit.SECONDS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return job
        }
        val work = records.filterNot { it.state.isFinished }
        val next = when {
            work.size > 1 -> return job
            work.isNotEmpty() -> {
                val info = work.single()
                if (job.workId != null && info.id.toString() != job.workId) return job
                when (info.state) {
                    WorkInfo.State.BLOCKED -> job.copy(message = "Waiting for an earlier clip", progress = -1f)
                    WorkInfo.State.ENQUEUED -> if (job.status == "running") job.copy(status = "retrying",
                        message = "Android paused this job. Waiting to resume from saved work.", progress = -1f) else job
                    else -> job
                }
            }
            job.kind == "studio" && runCatching { JSONObject(job.requestJson ?: "{}").optJSONArray("exportJobs") }.getOrNull() != null ->
                job.copy(status = "completed", message = "Review clips in Exports", progress = 1f)
            else -> {
                val saved = if (job.kind == "export") reconcilePublished(context, job) else job
                val reason = records.singleOrNull { it.id.toString() == job.workId }?.outputData?.getString("error")
                if (!saved.active) saved else job.copy(status = "failed", message = reason ?: if (job.requestJson == null)
                    "Interrupted. Open the project to choose the settings again." else "Interrupted. Retry to continue from saved work.")
            }
        }
        if (next != job) repository.saveJob(next)
        return next
    }
}
