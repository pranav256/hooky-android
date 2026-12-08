package dev.hooky.android.media

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import dev.hooky.android.HookyApplication
import dev.hooky.android.storage.ProjectRecord
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaExportQueueTest {
    @Test
    fun failedClipDoesNotBlockLaterClipsAndBatchDropsDuplicates() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<HookyApplication>()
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
