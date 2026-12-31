package dev.pivocut.android.integration

import android.net.Uri
import android.os.SystemClock
import android.os.Debug
import android.util.Log
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.storage.ApiKeyStore
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.active
import dev.pivocut.android.ui.decodeSuggestions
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
class OfflineJourneyTest {
    @Test fun downloadAndRecognizeFixture() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        assumeTrue(InstrumentationRegistry.getArguments().getString("downloadFixture") == "true")
        check(android.os.Build.MODEL.contains("Android SDK"))
        EnglishModel.install(app)
        check(EnglishModel.ready(app))
        val file = File(app.filesDir, "exports/Hooky/hooky-speech-2109.mp4")
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        val source = dev.pivocut.android.source.ImportedSource(UUID.randomUUID().toString(), "Speech", uri, 55667, 540, 960, file.length())
        val before = Debug.getPss()
        val start = SystemClock.elapsedRealtime()
        val captions = AutomaticCaptions(app, "fixture")
        val cues = captions.prepare(source, { "" }, sourceIdentity(app, source)) { _, _ -> }
        check(captions.usedOffline && validCaptions(cues, source.durationMs))
        val words = cues.flatMap { it.text.lowercase().split(' ') }.toSet()
        val matches = listOf("ocean", "water", "bottle", "ice", "surface", "salt", "cold", "air", "earth", "years").count { it in words }
        Log.i("PivocutRecovery", "keywords=$matches/10 cues=" + cues.size + " elapsedMs=" + (SystemClock.elapsedRealtime() - start) +
            " pssBeforeKiB=$before pssAfterKiB=" + Debug.getPss())
        check(matches >= 5)
        Unit
    }

    @Test fun installedEnglishModelSkipsCloudEvenWithAKey() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        assumeTrue(InstrumentationRegistry.getArguments().getString("outageFixture") == "true")
        check(android.os.Build.MODEL.contains("Android SDK") && EnglishModel.ready(app))
        val file = File(app.filesDir, "exports/Hooky/hooky-speech-2109.mp4")
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        val source = dev.pivocut.android.source.ImportedSource(UUID.randomUUID().toString(), "Outage", uri, 55667, 540, 960, file.length())
        val key = sourceIdentity(app, source)
        val captions = AutomaticCaptions(app, "fixture") { _, _, _, _ -> error("Unexpected audio upload") }
        val cues = captions.prepare(source, { "test" }, key) { _, _ -> }
        check(captions.usedOffline && validCaptions(cues, source.durationMs))
        check(localClips(cues, "ocean").isNotEmpty())
        check(captions.prepare(source, { error("Unexpected credential access") }, key) { _, _ -> } == cues)
    }

    @Test fun transcribeSelectAndRenderWithoutKey() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineFixture") == "true")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("Android SDK"))
        check(ApiKeyStore(app).get().isNullOrEmpty())
        val file = File(app.filesDir, "exports/Hooky/hooky-long-2109.mp4")
        check(file.isFile && EnglishModel.ready(app))
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        val project = ProjectRecord(id = UUID.randomUUID().toString(), name = "OfflineRecovery", sourceUri = uri.toString(),
            durationMs = 162088, sourceWidth = 540, sourceHeight = 960, framing = "auto", captionStyle = "clean")
        val repo = app.repository
        repo.saveProject(project)
        val started = SystemClock.elapsedRealtime()
        val id = MakeClipsWorker.enqueue(app, repo, project)
        withTimeout(600000L) {
            suspend fun finished(jobId: String): dev.pivocut.android.storage.JobRecord {
                while (true) {
                    val row = requireNotNull(repo.getJob(jobId))
                    if (!row.active) {
                        check(row.status == "completed") { row.message.orEmpty() }
                        return row
                    }
                    delay(500)
                }

            }
            val parent = finished(id)
            val selected = decodeSuggestions(requireNotNull(repo.getProject(project.id)).hooksJson)
            check(selected.size >= 2 && selected.all { it.captions.isNotEmpty() })
            val exports = parent.exportIds()
            check(exports.size == selected.size)
            val uris = exports.map { requireNotNull(finished(it).outputUri()) }
            check(uris.distinct().size == selected.size)
            uris.forEach { value -> app.contentResolver.openFileDescriptor(Uri.parse(value), "r")!!.use { check(it.statSize > 0) } }
            Log.i("PivocutRecovery", "clips=" + selected.size + " elapsedMs=" + (SystemClock.elapsedRealtime() - started))
        }
        Unit
    }

    @Test fun shorterSegmentsReuseTheFinishedPrefix() = runBlocking {
        val dir = File(ApplicationProvider.getApplicationContext<PivocutApplication>().cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            val offsets = mutableListOf<Long>()
            suspend fun run() = captionSegments(dir, 55667, "short-test", { _, _ -> }, 30000, true) { from, _, _ ->
                offsets += from
                if (offsets.size == 2) throw ProviderFailure(503, "unavailable")
                """{"cues":[{"startMs":0,"endMs":15000,"text":"speech"}]}"""
            }
            check(runCatching { run() }.exceptionOrNull() is ProviderFailure)
            check(run().map { it.startMs } == listOf(0L, 30000L))
            check(offsets == listOf(0L, 30000L, 30000L))
        } finally { dir.deleteRecursively() }
        Unit
    }
}
