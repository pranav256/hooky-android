package dev.pivocut.android.media

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.integration.MakeClipsWorker
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.JobRecovery
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.active
import dev.pivocut.android.ui.HookSuggestion
import dev.pivocut.android.ui.batchSummary
import dev.pivocut.android.ui.encodeSuggestions
import dev.pivocut.android.ui.exportIds
import dev.pivocut.android.ui.outputUri
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

@UnstableApi
class RecoveryJourneyTest {
    @Test fun eightClipsKeepTheirIdentityThroughRecovery() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val repo = app.repository
        val wm = WorkManager.getInstance(app)
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("phase")
        val id = if (phase == null) UUID.randomUUID().toString() else "journey-101"
        val file = File(app.filesDir, "exports/Hooky/$id.mp4")
        val marker = File(app.filesDir, "$id.marker")
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file).toString()
        val start = SystemClock.elapsedRealtime()
        suspend fun rows() = repo.observeJobs(id).first().associateBy { it.id }
        fun digest(row: JobRecord): String {
            val key = MessageDigest.getInstance("SHA-256")
            app.contentResolver.openInputStream(Uri.parse(requireNotNull(row.outputUri())))!!.use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    key.update(buffer, 0, n)
                }
            }
            return key.digest().joinToString("") { "%02x".format(it) }
        }
        if (phase != "resume") {
            check(repo.getProject(id) == null && !file.exists())
            file.parentFile!!.mkdirs()
            InstrumentationRegistry.getInstrumentation().context.assets.open("source.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val hooks = List(8) { HookSuggestion("clip-$it", "Edit $it", "", it * 1000L, (it + 1) * 1000L) }
            val project = ProjectRecord(id = id, name = "Journey", sourceUri = uri, durationMs = 8000,
                framing = "auto", hooksJson = encodeSuggestions(hooks), hooksKey = "manual",
                sourceCaptionsJson = """[{"startMs":0,"endMs":900,"text":"First"}]""")
            repo.saveProject(project)
            val parent = MakeClipsWorker.enqueue(app, repo, project)
            withTimeout(30000) { while (repo.getJob(parent)!!.active) delay(50) }
        }
        val studio = rows().values.single { it.kind == "studio" }
        val ids = studio.exportIds()
        check(ids.size == 8) { studio.message.orEmpty() }
        val project = requireNotNull(repo.getProject(id))
        val prefix = ids.take(2)
        suspend fun receipt() = prefix.map { child ->
            val row = requireNotNull(repo.getJob(child))
            listOf(child, row.outputUri(), row.workId, digest(row)).joinToString(" ")
        }
        if (phase != "resume") {
            withTimeout(90000) { while (repo.getJob(ids[2])!!.status != "running") delay(30) }
            marker.writeText(receipt().joinToString("\n"))
            Log.i("Journey101", "third running " + ids[2] + " prefix " + marker.readText())
            if (phase == "interrupt") delay(90000)
        }
        check(marker.readLines() == receipt())
        JobRecovery.refresh(app, repo, id)
        val third = requireNotNull(repo.getJob(ids[2]))
        check(List(2) { async { MediaExportWorker.retry(app, repo, project, third) } }.awaitAll() == List(2) { third.id })
        withTimeout(180000) { while (rows().values.any { it.active }) delay(100) }
        val final = rows()
        check(final.size == 9 && studio.batchSummary(final)?.saved == 8) { final.values.map { it.message }.toString() }
        check(marker.readLines() == receipt())
        for (child in ids) {
            val row = final.getValue(child)
            check(verifySavedExport(app, row) == ExportCheck.VALID)
            val output = Uri.parse(row.outputUri())
            check(MediaExportWorker.shareIntent(app, output).clipData!!.getItemAt(0).uri == output)
            val work = wm.getWorkInfosByTag(child).get()
            check(work.size == 1)
            Log.i("Journey101", "child=$child uri=$output attempts=" + work.single().runAttemptCount)
        }
        Log.i("Journey101", "saved=8 elapsedMs=" + (SystemClock.elapsedRealtime() - start))
        if (args.getString("retain") != "yes") {
            for (child in ids) app.contentResolver.delete(Uri.parse(final.getValue(child).outputUri()), null, null)
            repo.deleteProject(id)
            file.delete()
            marker.delete()
        }
        Unit
    }
}
