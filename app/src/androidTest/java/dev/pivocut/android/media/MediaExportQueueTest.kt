package dev.pivocut.android.media

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.JobRecord
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaExportQueueTest {
    @Test
    fun cancellingOneClipKeepsItsDependentClipQueued() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val repository = app.repository
        val project = ProjectRecord(id = UUID.randomUUID().toString(), name = "Cancellation regression")
        val firstJob = JobRecord(projectId = project.id, kind = "export")
        val secondJob = JobRecord(projectId = project.id, kind = "export")
        val first = OneTimeWorkRequestBuilder<MediaExportWorker>()
            .setInitialDelay(1, TimeUnit.HOURS)
            .addTag(firstJob.id)
            .build()
        val second = OneTimeWorkRequestBuilder<MediaExportWorker>().addTag(secondJob.id).build()
        val manager = WorkManager.getInstance(app)
        repository.saveProject(project)
        repository.saveJob(firstJob)
        repository.saveJob(secondJob)
        try {
            manager.beginWith(first).then(second).enqueue().result.get()
            MediaExportWorker.cancel(app, firstJob.id)
            assertEquals("cancelled", repository.getJob(firstJob.id)?.status)
            assertEquals("queued", repository.getJob(secondJob.id)?.status)
            assertEquals(WorkInfo.State.BLOCKED, manager.getWorkInfoById(second.id).get()?.state)
        } finally {
            manager.cancelWorkById(first.id).result.get()
            repository.deleteProject(project.id)
        }
    }

    @Test
    fun failedClipDoesNotBlockLaterClipsAndBatchDropsDuplicates() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val manager = WorkManager.getInstance(app)
        assumeTrue("Leave existing user exports running", manager.getWorkInfosByTag("hooky-video-exports").get().none { !it.state.isFinished })
        val repository = app.repository
        val project = ProjectRecord(
            id = UUID.randomUUID().toString(),
            name = "Queue regression",
            sourceUri = "content://dev.hooky.missing.test/video/${UUID.randomUUID()}",
            durationMs = 10_000L,
        )
        repository.saveProject(project)
        try {
            val first = MediaExportSpec(project.sourceUri!!, 0L, 1_000L)
            val second = first.copy(startMs = 1_000L, endMs = 2_000L)
            val ids = MediaExportWorker.enqueueBatch(app, repository, project, listOf(first, second, first))
            assertEquals(2, ids.size)
            assertEquals(2, ids.distinct().size)
            withTimeout(90_000L) {
                while (ids.any { repository.getJob(it)?.status != "failed" }) delay(100L)
            }
            ids.forEach { id ->
                val job = repository.getJob(id)!!
                assertEquals("failed", job.status)
                assertTrue(job.requestJson != null)
                assertEquals("[]", job.outputFilesJson)
            }
        } finally {
            repository.deleteProject(project.id)
        }
    }
}
