package dev.pivocut.android.media

import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.storage.AnalysisSettings
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Test

@UnstableApi
class UpgradeFixtureTest {
    @Test fun retainVideoAndSettings() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val repo = app.repository
        val file = File(app.filesDir, "exports/Hooky/upgrade-101.mp4")
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file).toString()
        val project = ProjectRecord(id = "upgrade-101", name = "Before upgrade", sourceUri = uri, durationMs = 8000,
            framing = "auto", cropX = 0.23f, topic = "Retained", captionEditsJson = "[1]",
            hooksJson = """[{"id":"manual","title":"My edit","startMs":0,"endMs":1000}]""",
            sourceCaptionsJson = """[{"startMs":0,"endMs":900,"text":"First"}]""")
        val settings = AnalysisSettings(app)
        val spec = MediaExportSpec(uri, 0, 1000)
        val args = InstrumentationRegistry.getArguments()
        if (!args.containsKey("upgrade")) return@runBlocking
        if (args.getString("upgrade") == "seed") {
            check(repo.getProject(project.id) == null && !file.exists())
            file.parentFile!!.mkdirs()
            InstrumentationRegistry.getInstrumentation().context.assets.open("source.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            repo.saveProject(project)
            settings.setModel("fixture-model")
            val id = MediaExportWorker.enqueue(app, repo, project, spec)
            withTimeout(120000) { while (repo.getJob(id)?.status != "completed") delay(100) }
            val orphan = JobRecord(id = "pending-101", projectId = project.id, kind = "export")
            repo.saveJob(orphan.copy(requestJson = org.json.JSONObject().put("jobId", orphan.id).put("projectId", project.id)
                .put("startMs", 1000).put("endMs",2000).put("sourceUri",uri).toString()))
        }
        val saved = requireNotNull(repo.getProject(project.id))
        check(saved.copy(updatedAt = project.updatedAt) == project)
        check(settings.getModel() == "fixture-model")
        check(app.contentResolver.openInputStream(android.net.Uri.parse(uri))!!.use { it.readBytes().size } == 11234)
        val jobs = repo.observeJobs(project.id).first()
        check(jobs.size == 2)
        val completed = jobs.single { it.status == "completed" }
        val output = android.net.Uri.parse(JSONArray(completed.outputFilesJson).getString(0))
        val decoder = android.media.MediaMetadataRetriever()
        try {
            decoder.setDataSource(app, output)
            checkNotNull(decoder.getFrameAtTime(0L)).recycle()
        } finally { decoder.release() }
        android.util.Log.i("Upgrade101", "output=$output id=" + completed.id + " pending=" + repo.getJob("pending-101")?.status)
        if (args.getString("upgrade") == "verify") {
            val pending = requireNotNull(repo.getJob("pending-101"))
            check(pending.status == "failed" && pending.requestJson != null)
            fun workers() = WorkManager.getInstance(app).getWorkInfosByTag(completed.id).get().map { it.id }
            val before = workers()
            check(MediaExportWorker.enqueueBatch(app, repo, project, listOf(spec), reuseCompleted = true).single() == completed.id)
            check(workers() == before)
            check(repo.getJob(completed.id)?.outputFilesJson == completed.outputFilesJson)
        }
    }
}
