package dev.pivocut.android.integration

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.media.ExportCheck
import dev.pivocut.android.media.MediaExportWorker
import dev.pivocut.android.media.verifySavedExport
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.storage.AnalysisSettings
import dev.pivocut.android.storage.ApiKeyStore
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.active
import dev.pivocut.android.ui.CaptionCueUi
import dev.pivocut.android.ui.decodeCues
import dev.pivocut.android.ui.encodeCues
import dev.pivocut.android.ui.exportIds
import dev.pivocut.android.ui.outputUri
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test

@UnstableApi
class LongSourceReplayTest {
    @Test fun suppliedTranscript() = replay(true)
    @Test fun restoredTranscript() = replay(false)

    // Loop the 8-second test asset with ffmpeg -stream_loop 114 -i source.mp4 -c copy -t 920 long-replay.mp4.
    private fun replay(supplied: Boolean) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val file = File(app.filesDir, "exports/Hooky/long-replay.mp4")
        assumeTrue(file.isFile && ApiKeyStore(app).get().isNullOrEmpty())
        val id = UUID.randomUUID().toString()
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        val source = ImportedSource(id, "Replay", uri, 920000, 640, 360, file.length())
        val key = sourceIdentity(app, source)
        val model = AnalysisSettings(app).getModel()
        val speech = File(app.filesDir, "transcripts/$id")
        val analysis = File(app.filesDir, "analysis/$id")
        val expected = listOf(CaptionCueUi(900000, 918000, "Late clip"))
        var segments = 0
        var requests = 0
        val repo = app.repository
        var output: Uri? = null
        try {
            if (!supplied) {
                speech.mkdirs()
                val restored = captionSegments(speech, source.durationMs, captionKey(key, model), { _, _ -> }) { start, _, _ ->
                    segments++
                    if (start == 900000L) """{"cues":[{"startMs":0,"endMs":18000,"text":"Late clip"}]}"""
                    else """{"cues":[]}"""
                }
                check(segments == 4 && restored == expected)
            }
            GeminiPivocutAnalyzer(app, model).select(source, "", expected, key, { _, _ -> }, { _, _ ->
                if (++requests == 1) """{"hooks":[{"title":"Late clip","reason":"Replay","startMs":900000,"endMs":918000}]}"""
                else """{"ids":["section-0-0"]}"""
            })
            check(requests == 2)
            val project = ProjectRecord(id = id, name = source.title, sourceUri = uri.toString(), durationMs = source.durationMs,
                framing = "auto", sourceWidth = 640, sourceHeight = 360,
                sourceCaptionsJson = if (supplied) encodeCues(expected) else "[]")
            repo.saveProject(project)
            val start = SystemClock.elapsedRealtime()
            val parent = MakeClipsWorker.enqueue(app, repo, project)
            val clip = withTimeout(150000) {
                while (repo.getJob(parent)!!.active) delay(50)
                val row = repo.getJob(parent)!!
                check(row.status == "completed") { row.message.orEmpty() }
                val child = row.exportIds().single()
                while (repo.getJob(child)!!.active) delay(50)
                repo.getJob(child)!!
            }
            output = Uri.parse(requireNotNull(clip.outputUri()) { clip.message.orEmpty() })
            check(verifySavedExport(app, clip) == ExportCheck.VALID)
            check(decodeCues(repo.getProject(id)!!.sourceCaptionsJson) == expected)
            check(MediaExportWorker.shareIntent(app, output).clipData!!.getItemAt(0).uri == output)
            val bytes = app.contentResolver.openFileDescriptor(output, "r")!!.use { it.statSize }
            Log.i("Replay101", "supplied=$supplied segments=$segments analysis=$requests bytes=$bytes elapsedMs=" +
                (SystemClock.elapsedRealtime() - start))
        } finally {
            output?.let { app.contentResolver.delete(it, null, null) }
            repo.deleteProject(id)
            speech.deleteRecursively()
            analysis.deleteRecursively()
        }
        Unit
    }
}
