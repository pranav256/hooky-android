package dev.pivocut.android.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.core.app.ActivityScenario
import dev.pivocut.android.MainActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.pivocut.android.storage.JobRecovery
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.integration.MakeClipsWorker
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class JobRecoveryTest {
    private val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
    private val repo = app.repository
    private val wm = WorkManager.getInstance(app)
    private val file = File(app.filesDir, "exports/Hooky/recovery-fixture.mp4")
    private val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file).toString()
    private val project = ProjectRecord(name = "Recovery", sourceUri = uri, durationMs = 8_000L, framing = "auto",
        sourceCaptionsJson = """[{"startMs":0,"endMs":900,"text":"First"}]""")
    private val specs = List(3) { MediaExportSpec(uri, it * 1000L, (it + 1) * 1000L) }
    private val queue = "hooky-video-exports"

    @Before fun prepare() = runBlocking {
        file.parentFile!!.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open("source.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        repo.saveProject(project)
    }

    @After fun finish() = runBlocking {
        wm.cancelAllWorkByTag(project.id).result.get()
        repo.deleteProject(project.id)
        file.delete()
        Unit
    }

    @Test fun retryDoesNotInheritThePreviousStudiosPendingFailure() = runBlocking {
        val job = JobRecord(projectId = project.id, kind = "studio", status = "failed", requestJson = "{}")
        val old = OneTimeWorkRequestBuilder<SlowControl>().addTag(project.id).addTag(job.id).build()
        wm.enqueueUniqueWork("studio-${project.id}", ExistingWorkPolicy.KEEP, old).result.get()
        withTimeout(15000) { while (wm.getWorkInfoById(old.id).get()?.state != WorkInfo.State.RUNNING) delay(50) }
        repo.saveJob(job.copy(workId = old.id.toString()))
        val missing = project.copy(sourceUri = "file:///missing-retry-fixture")
        repo.saveProject(missing)
        assertEquals(job.id, MakeClipsWorker.enqueue(app, repo, missing, reuseHooks = true))
        val next = java.util.UUID.fromString(repo.getJob(job.id)!!.workId)
        assertTrue(wm.getWorkInfoById(next).get()?.state != WorkInfo.State.BLOCKED)
        withTimeout(15000) { while (repo.getJob(job.id)?.status != "failed") delay(50) }
        assertEquals(1, wm.getWorkInfoById(next).get()?.runAttemptCount)
    }

    @Test fun retryPreservesConfirmedReanalysisOnlyForTheSameDraft() = runBlocking {
        val draft = project.copy(hooksJson = "[{}]", hooksKey = "manual", sourceUri = "file:///missing-retry-fixture")
        repo.saveProject(draft)
        val id = MakeClipsWorker.enqueue(app, repo, draft, replaceHooks = true)
        suspend fun waitForFailure() = withTimeout(15000) {
            while (repo.getJob(id)?.status != "failed") delay(50)
        }
        waitForFailure()
        assertEquals(id, MakeClipsWorker.enqueue(app, repo, draft, reuseHooks = true))
        assertTrue(JSONObject(repo.getJob(id)!!.requestJson!!).has("replaceDraft"))
        waitForFailure()
        val edited = draft.copy(hooksJson = "[{\"title\":\"Later\"}]")
        repo.saveProject(edited)
        assertEquals(id, MakeClipsWorker.enqueue(app, repo, edited, reuseHooks = true))
        assertEquals(false, JSONObject(repo.getJob(id)!!.requestJson!!).has("replaceDraft"))
        waitForFailure()
    }

    @Test fun queuedStudioWithoutScheduledWorkCanStartAgain() = runBlocking {
        val studio = JobRecord(projectId = project.id, kind = "studio", requestJson = "{}")
        repo.saveJob(studio)
        val id = MakeClipsWorker.enqueue(app, repo, project)
        assertEquals("A queued row alone cannot make clips", 1, wm.getWorkInfosByTag(id).get().size)
    }

    @Test fun threeClipsCanBeReopenedAndReusedWithoutMoreWorkers() = runBlocking {
        val start = SystemClock.elapsedRealtime()
        val ids = MediaExportWorker.enqueueBatch(app, repo, project, specs, reuseCompleted = true)
        val published = mutableListOf<Uri>()
        try {
            for (id in ids) {
                withTimeout(120_000L) {
                    while (repo.getJob(id)?.status in setOf("queued", "running", "retrying")) delay(50)
                }
                val job = repo.getJob(id)!!
                assertEquals(job.message, "completed", job.status)
                val output = Uri.parse(JSONArray(job.outputFilesJson).getString(0))
                published.add(output)
                val decoder = MediaMetadataRetriever()
                try {
                    decoder.setDataSource(app, output)
                    checkNotNull(decoder.getFrameAtTime(0L)).recycle()
                } finally { decoder.release() }
                android.util.Log.i("RecoveryTest", "playable=${published.size} elapsedMs=${SystemClock.elapsedRealtime() - start}")
            }
            assertEquals(3, published.distinct().size)
            val warm = SystemClock.elapsedRealtime()
            assertEquals(ids, MediaExportWorker.enqueueBatch(app, repo, project, specs, reuseCompleted = true))
            android.util.Log.i("RecoveryTest", "reuseMs=${SystemClock.elapsedRealtime() - warm}")
            ids.forEach { assertEquals(1, wm.getWorkInfosByTag(it).get().size) }
        } finally {
            published.forEach { app.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun retryingTheSameThreeExportsTwiceSchedulesEachExactlyOnce() = runBlocking {
        val blocker = OneTimeWorkRequestBuilder<SlowControl>().addTag(project.id)
            .setInitialDelay(1, TimeUnit.HOURS).build()
        wm.enqueueUniqueWork(queue, ExistingWorkPolicy.APPEND_OR_REPLACE, blocker).result.get()
        val orphan = JobRecord(projectId = project.id, kind = "export")
        val request = JSONObject().put("jobId", orphan.id).put("projectId", project.id)
            .put("sourceUri", uri).put("startMs", 0).put("endMs", 1000)
        repo.saveJob(orphan.copy(requestJson = request.toString()))
        val (first, second) = List(2) { async { MediaExportWorker.enqueueBatch(app, repo, project, specs) } }.awaitAll()
        assertEquals(first, second)
        assertEquals(3, first.toSet().size)
        for (id in first) {
            assertEquals("Every clip needs a real node", listOf(WorkInfo.State.BLOCKED),
                wm.getWorkInfosByTag(id).get().map { it.state })
        }
    }

    @Test fun reopeningDuringChildExportsShowsTheBatchAfterActivityRecreation() = runBlocking {
        val child = JobRecord(projectId = project.id, kind = "export")
        val node = OneTimeWorkRequestBuilder<SlowControl>().addTag(project.id).addTag(child.id)
            .setInitialDelay(1, TimeUnit.HOURS).build()
        wm.enqueue(node).result.get()
        repo.saveJob(child.copy(workId = node.id.toString()))
        repo.saveJob(JobRecord(projectId = project.id, kind = "studio", status = "completed",
            requestJson = JSONObject().put("exportJobs", JSONArray().put(child.id)).toString()))
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun showsBatch(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            if (node.text?.contains("0 of 1 saved") == true) return true
            return (0 until node.childCount).any { showsBatch(node.getChild(it)) }
        }
        suspend fun awaitBatch() = withTimeout(15000) {
            while (!showsBatch(automation.rootInActiveWindow)) delay(100)
        }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            awaitBatch()
            screen.recreate()
            awaitBatch()
        }
    }

    @Test fun recoveredStudioParentKeepsItsOriginalChildIds() = runBlocking {
        val job = JobRecord(projectId = project.id, kind = "studio", status = "running",
            requestJson = """{"exportJobs":["child"]}""")
        repo.saveJob(job)
        assertTrue(job.id != MakeClipsWorker.enqueue(app, repo, project))
        assertEquals("completed", repo.getJob(job.id)?.status)
        assertEquals(job.requestJson, repo.getJob(job.id)?.requestJson)
    }

    @Test fun slowRunningStudioIsReusedEvenWithAnOldTimestamp() = runBlocking {
        val job = JobRecord(projectId = project.id, kind = "studio", status = "running", updatedAt = 1L)
        val work = OneTimeWorkRequestBuilder<SlowControl>().addTag(project.id).addTag(job.id).build()
        wm.enqueueUniqueWork("studio-${project.id}", ExistingWorkPolicy.KEEP, work).result.get()
        withTimeout(20_000L) {
            while (wm.getWorkInfoById(work.id).get()?.state != WorkInfo.State.RUNNING) delay(50)
        }
        repo.saveJob(job)
        repeat(2) { assertEquals(job.id, MakeClipsWorker.enqueue(app, repo, project)) }
        assertEquals(1, wm.getWorkInfosForUniqueWork("studio-${project.id}").get().size)
        assertTrue(wm.getWorkInfoById(work.id).get()?.state == WorkInfo.State.RUNNING)
    }

    @Test fun delayedStudioRetryStaysSingleAndExplicitStopSurvivesRefresh() = runBlocking {
        val job = JobRecord(projectId = project.id, kind = "studio", status = "running", requestJson = "{}")
        val node = OneTimeWorkRequestBuilder<RetryControl>().addTag(project.id).addTag(job.id).build()
        wm.enqueueUniqueWork("studio-${project.id}", ExistingWorkPolicy.KEEP, node).result.get()
        withTimeout(15_000) {
            while (wm.getWorkInfoById(node.id).get()?.let { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount == 1 } != true) delay(50)
        }
        repo.saveJob(job.copy(workId = node.id.toString()))
        repeat(2) { assertEquals(job.id, MakeClipsWorker.enqueue(app, repo, project)) }
        assertEquals("retrying", repo.getJob(job.id)?.status)
        assertEquals(1, wm.getWorkInfosByTag(job.id).get().size)
        MakeClipsWorker.cancel(app, job.id, "old")
        assertEquals("retrying", repo.getJob(job.id)?.status)
        MakeClipsWorker.cancel(app, job.id, node.id.toString())
        JobRecovery.refresh(app, repo, project.id)
        assertEquals("cancelled", repo.getJob(job.id)?.status)
        assertEquals(WorkInfo.State.CANCELLED, wm.getWorkInfoById(node.id).get()?.state)
    }

    class RetryControl(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork() = Result.retry()
    }

    @Test fun terminalWorkerErrorCanRestoreTheReasonAfterRoomWriteFailure() = runBlocking {
        val job = JobRecord(projectId = project.id, kind = "export", status = "running", requestJson = "{}")
        val node = OneTimeWorkRequestBuilder<ErrorControl>().addTag(job.id).build()
        wm.enqueue(node).result.get()
        withTimeout(15000) { while (wm.getWorkInfoById(node.id).get()?.state?.isFinished != true) delay(50) }
        repo.saveJob(job.copy(workId = node.id.toString()))
        JobRecovery.refresh(app, repo, project.id)
        assertEquals("failed", repo.getJob(job.id)?.status)
        assertEquals("Storage is full. Free space and retry this clip.", repo.getJob(job.id)?.message)
        repo.saveJob(job.copy(workId = "different"))
        JobRecovery.refresh(app, repo, project.id)
        assertTrue(repo.getJob(job.id)?.message.orEmpty().startsWith("Interrupted"))
    }

    class ErrorControl(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork() = Result.success(workDataOf("error" to "Storage is full. Free space and retry this clip."))
    }

    class SlowControl(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            delay(30_000L)
            return Result.success()
        }
    }
}
