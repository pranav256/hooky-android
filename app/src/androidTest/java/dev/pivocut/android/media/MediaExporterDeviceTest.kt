package dev.pivocut.android.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.isStorageFull
import dev.pivocut.android.storage.ProjectRecord
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaExporterDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test fun wrappedStorageFailuresKeepTheCorrectRecoveryAction() {
        assertTrue(java.io.IOException(android.database.sqlite.SQLiteFullException()).isStorageFull())
        assertTrue(java.io.IOException("ENOSPC").isStorageFull())
        assertTrue(java.io.IOException("no space left on device").isStorageFull())
        assertFalse(java.io.IOException("Network unreachable").isStorageFull())
    }

    @Test fun retriesEncoderAllocationOnlyOnce() {
        val info = ExportException.CodecInfo("video/avc", true, false, "c2.android.avc.encoder")
        fun failure(code: Int) = ExportException.createForCodec(IllegalStateException("Released"), code, info)
        val startup = failure(ExportException.ERROR_CODE_ENCODER_INIT_FAILED)
        assertTrue(shouldRetryExport(startup, 0))
        assertFalse(shouldRetryExport(startup, 1))
        val released = failure(ExportException.ERROR_CODE_ENCODING_FAILED)
        assertTrue(shouldRetryExport(released, 0))
        assertFalse(shouldRetryExport(released, 1))
        val frame = ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED
        val allocation = ExportException.createForCodec(IllegalStateException("EGL error code: 0x3003"), frame, info)
        assertTrue(shouldRetryExport(allocation, 0))
        assertFalse(shouldRetryExport(allocation, 1))
        assertFalse(shouldRetryExport(failure(frame), 0))
        assertFalse(shouldRetryExport(failure(ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED), 0))
        assertFalse(shouldRetryExport(java.io.FileNotFoundException(), 0))
    }

    @Test
    fun trimKeepsAllReorderedFramesInsideTheRequestedRange() = withFiles { source, output ->
        val spec = MediaExportSpec(
            Uri.fromFile(source).toString(), 500L, 3_500L, framing = "center", captionStyle = "clean",
            captions = listOf(ExportCaptionCue(0L, 2_000L, "CAPTION-CHECK")),
            effects = ClipEffects(textOverlay = "EDIT-CHECK", textPosition = "top"),
        )
        assertTrue(MediaExporter(app).export(spec, output))
        output.copyTo(File(app.getExternalFilesDir(null), "clipped-reordered-frames.mp4"), overwrite = true)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(output.absolutePath)
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val video = tracks.indices.single { tracks[it].getString(MediaFormat.KEY_MIME) == "video/avc" }
            val audio = tracks.indices.single { tracks[it].getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" }
            extractor.selectTrack(video)
            val timestamps = mutableListOf<Long>()
            while (extractor.sampleTime >= 0L) {
                timestamps += extractor.sampleTime
                extractor.advance()
            }
            assertEquals("Every in-range source frame must survive the trim", 36, timestamps.size)
            timestamps.sorted().forEachIndexed { index, timeUs ->
                assertEquals("Video timestamp $index", index * 1_000_000.0 / 12, timeUs.toDouble(), 2.0)
                assertTrue("No frame may reach the exclusive trim end", timeUs < 3_000_000L)
            }
            assertEquals(1080, tracks[video].getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(1920, tracks[video].getInteger(MediaFormat.KEY_HEIGHT))
            for (track in listOf(video, audio)) {
                assertEquals(
                    "${tracks[track].getString(MediaFormat.KEY_MIME)} duration",
                    3_000_000.0, tracks[track].getLong(MediaFormat.KEY_DURATION).toDouble(), 70_000.0,
                )
            }
        } finally {
            extractor.release()
        }
    }

    @Test
    fun checksThePublishedFileAndDecodedEditsAfterSourceRemoval() = withFiles { source, output ->
        val spec = MediaExportSpec(
            Uri.fromFile(source).toString(), 1_000L, 4_000L, cropX = 1f, captionStyle = "yellow",
            captions = listOf(ExportCaptionCue(0L, 800L, "RIGHT")),
        )
        val progress = mutableListOf<Int>()
        val requiresAudio = MediaExporter(app).export(spec, output) { progress += it.percent }
        assertTrue(requiresAudio)
        assertEquals(99, progress.last())
        assertEquals(progress.sorted(), progress)
        val published = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", output)
        val length = output.length()
        assertTrue(source.delete())
        assertEquals(ExportCheck.VALID, verifyExport(app, published, spec, requiresAudio, length))
        assertEquals(ExportCheck.VALID, verifyExport(app, published, null))
        assertEquals(ExportCheck.INVALID, verifyExport(app, published, spec.copy(endMs = 6_000L)))
        assertEquals(ExportCheck.INVALID, verifyExport(app, published, spec, requiresAudio, length + 1L))

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(app, published)
            val first = checkNotNull(retriever.getFrameAtTime(400_000L, MediaMetadataRetriever.OPTION_CLOSEST))
            try {
                assertTrue(Color.red(first.getPixel(100, 100)) > 180)
                assertTrue(first.hasYellowCaption())
            } finally {
                first.recycle()
            }
            val later = checkNotNull(retriever.getFrameAtTime(1_500_000L, MediaMetadataRetriever.OPTION_CLOSEST))
            try {
                assertTrue(Color.green(later.getPixel(100, 100)) > 90)
                assertFalse(later.hasYellowCaption())
            } finally {
                later.recycle()
            }
        } finally {
            retriever.release()
        }
        assertTrue(output.delete())
        assertEquals(ExportCheck.MISSING, verifyExport(app, published, spec))
    }

    @Test
    fun zoomAcrossCutsMovesTheBackgroundAndKeepsTheVideoInsetFixed() = withFiles { source, output ->
        // The fixture is blue on the left. The right half switches from red to green at two seconds.
        val effects = ClipEffects(
            segments = listOf(EditSegment(0f, 1f), EditSegment(0f, 1f)),
            tracks = listOf(MediaTrack(sourceStart = 2f, end = 2f, x = .25f, y = .25f, width = .3f)),
            keyframes = listOf(MotionKeyframe(.5f, 1f, 1f), MotionKeyframe(1.5f, 2f, 1f)),
        )
        val spec = MediaExportSpec(Uri.fromFile(source).toString(), 0, 2000, framing = "center", effects = effects)
        val requiresAudio = MediaExporter(app).export(spec, output)
        val published = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", output)
        assertTrue(requiresAudio)
        assertEquals(ExportCheck.VALID, verifyExport(app, published, spec, requiresAudio, output.length()))
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(app, published)
            for (timeUs in listOf(250_000L, 1_750_000L)) {
                val frame = checkNotNull(retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST))
                try {
                    assertTrue("Inset left at $timeUs", Color.blue(frame.getPixel(185, 480)) > 180)
                    assertTrue("Inset right at $timeUs", Color.green(frame.getPixel(355, 480)) > 90)
                    for ((x, y) in listOf(270 to 960, 470 to 480)) {
                        val pixel = frame.getPixel(x, y)
                        val value = if (timeUs < 1_000_000L) Color.blue(pixel) else Color.red(pixel)
                        assertTrue("Background at ($x, $y), $timeUs", value > 180)
                    }
                } finally {
                    frame.recycle()
                }
            }
        } finally {
            retriever.release()
        }
    }

    @Test
    fun completesOnePendingVideoAndAdoptsTheSameUriAfterAPublicationCrash() = withFiles { source, output ->
        if (Build.VERSION.SDK_INT < 29) return@withFiles
        val spec = MediaExportSpec(Uri.fromFile(source).toString(), 0L, 1_500L)
        val audio = MediaExporter(app).export(spec, output)
        val job = JobRecord(projectId = UUID.randomUUID().toString(), kind = "export", status = "running")
        val request = JSONObject().put("jobId", job.id).put("projectId", job.projectId)
            .put("sourceUri", spec.sourceUri).put("startMs", spec.startMs).put("endMs", spec.endMs)
            .put("requiresAudio", audio).put("encodedBytes", output.length())
        val resolver = app.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val name = "Recovery-${job.id}.mp4"
        val pending = MediaStore.Video.Media.IS_PENDING
        val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Hooky")
            put(pending, 1)
        }))
        var deleted = false
        try {
            val receipt = job.copy(requestJson = request.toString(), outputFilesJson = JSONArray().put(uri.toString()).toString())
            assertFalse(reconcilePublished(app, receipt).verified)
            checkNotNull(resolver.openOutputStream(uri)).use { sink -> output.inputStream().use { it.copyTo(sink) } }
            assertTrue(source.delete())
            val saved = reconcilePublished(app, receipt)
            assertEquals(saved.message, "completed", saved.status)
            assertTrue(saved.verified)
            assertEquals(receipt.outputFilesJson, saved.outputFilesJson)
            assertEquals(saved, reconcilePublished(app, receipt))
            assertEquals(saved, reconcilePublished(app, receipt.copy(outputFilesJson = "[]")))
            checkNotNull(resolver.query(collection, arrayOf(pending), "_display_name = ?", arrayOf(name), null)).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            val changed = JSONObject(saved.requestJson!!).put("cropX", 0.1)
            assertEquals(ExportCheck.INVALID, verifySavedExport(app, saved.copy(requestJson = changed.toString())))
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { sink ->
                sink.write(output.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
            }
            assertEquals(ExportCheck.INVALID, verifySavedExport(app, saved))
            assertEquals(1, resolver.delete(uri, null, null))
            deleted = true
            assertEquals(ExportCheck.MISSING, verifySavedExport(app, saved))
            assertFalse(reconcilePublished(app, receipt).verified)
        } finally {
            if (!deleted) resolver.delete(uri, null, null)
        }
    }

    @Test
    fun cancelledWorkerStillResumesAndExplicitStopDoesNotBlockTheQueue() = withFiles { source, _ ->
        val wm = WorkManager.getInstance(app)
        assumeTrue(wm.getWorkInfosByTag("hooky-video-exports").get().none { !it.state.isFinished })
        val repo = (app as PivocutApplication).repository
        val uri = Uri.fromFile(source).toString()
        val project = ProjectRecord(name = "Interrupted worker", sourceUri = uri, durationMs = 8_000)
        val specs = listOf(MediaExportSpec(uri, 0, 8_000), MediaExportSpec(uri, 0, 2_000), MediaExportSpec(uri, 2_000, 3_000))
        repo.saveProject(project)
        val ids = mutableListOf<String>()
        try {
            val id = MediaExportWorker.enqueue(app, repo, project, specs.first())
            ids.add(id)
            while (repo.getJob(id)?.status == "queued") delay(20)
            val running = checkNotNull(repo.getJob(id))
            assertEquals("running", running.status)
            wm.cancelWorkById(UUID.fromString(running.workId)).result.get()
            assertTrue(repo.getJob(id)?.status != "cancelled")
            val resumed = MediaExportWorker.enqueueBatch(app, repo, project, specs)
            ids.addAll(resumed.drop(1))
            assertEquals(id, resumed.first())
            val nextAttempt = checkNotNull(repo.getJob(id)?.workId)
            assertTrue(nextAttempt != running.workId)
            MediaExportWorker.cancel(app, id, running.workId)
            MediaExportWorker.cancel(app, ids[1])
            while (repo.getJob(id)?.status == "queued") delay(20)
            assertEquals("running", repo.getJob(id)?.status)
            MediaExportWorker.cancel(app, id, nextAttempt)
            while (repo.getJob(ids.last())?.status in setOf("running", "queued", "retrying")) delay(50)
            for (cancelled in ids.take(2)) {
                assertEquals("cancelled", repo.getJob(cancelled)?.status)
                assertEquals("[]", repo.getJob(cancelled)?.outputFilesJson)
            }
            val last = checkNotNull(repo.getJob(ids.last()))
            assertEquals(last.message, "completed", last.status)
            assertEquals(ExportCheck.VALID, verifySavedExport(app, last))
        } finally {
            ids.forEach { id ->
                val row = repo.getJob(id) ?: return@forEach
                MediaExportWorker.cancel(app, id)
                if (row.verified) app.contentResolver.delete(Uri.parse(JSONArray(row.outputFilesJson).getString(0)), null, null)
            }
            repo.deleteProject(project.id)
        }
    }

    @Test
    fun aFinishedEncodeSurvivesSourceLossAndStaleCallbacks() = withFiles { source, output ->
        if (Build.VERSION.SDK_INT < 29) return@withFiles
        val spec = MediaExportSpec(Uri.fromFile(source).toString(), 0L, 1_500L)
        val audio = MediaExporter(app).export(spec, output)
        val repo = (app as PivocutApplication).repository
        val project = ProjectRecord(name = "Resume encoded", sourceUri = spec.sourceUri, durationMs = 8_000)
        val job = JobRecord(projectId = project.id, kind = "export")
        val staging = File(app.cacheDir, "exports/${job.id}-${UUID.randomUUID()}.mp4")
        val partial = File(staging.parentFile, "${job.id}-partial.mp4")
        val unrelated = File(staging.parentFile, "${UUID.randomUUID()}-partial.mp4")
        val wm = WorkManager.getInstance(app)
        fun work() = OneTimeWorkRequestBuilder<MediaExportWorker>().addTag(job.id)
            .setInputData(workDataOf("requestJobId" to job.id)).build()
        val stale = work()
        val active = work()
        try {
            staging.parentFile!!.mkdirs()
            output.copyTo(staging)
            partial.writeText("unfinished")
            unrelated.writeText("another job")
            assertTrue(source.delete())
            val request = JSONObject().put("jobId", job.id).put("projectId", project.id)
                .put("sourceUri", spec.sourceUri).put("startMs", spec.startMs).put("endMs", spec.endMs)
                .put("staging", partial.name).put("encodedFile", staging.name).put("requiresAudio", audio).put("encodedBytes", staging.length())
            repo.saveProject(project)
            repo.saveJob(job.copy(workId = active.id.toString(), requestJson = request.toString()))
            wm.beginWith(stale).then(active).enqueue().result.get()
            while (wm.getWorkInfoById(active.id).get()?.state?.isFinished != true) delay(50)
            val saved = checkNotNull(repo.getJob(job.id))
            assertEquals(saved.message, "completed", saved.status)
            assertEquals(active.id.toString(), saved.workId)
            assertEquals(ExportCheck.VALID, verifySavedExport(app, saved))
            val failed = saved.copy(status = "failed", verified = false)
            repo.saveJob(failed)
            assertEquals(job.id, MediaExportWorker.retry(app, repo, project, failed))
            val restored = checkNotNull(repo.getJob(job.id))
            assertEquals(saved.outputFilesJson, restored.outputFilesJson)
            assertEquals("completed", restored.status)
            assertEquals(saved.workId, restored.workId)
            assertFalse(staging.exists())
            assertFalse(partial.exists())
            assertEquals("another job", unrelated.readText())
        } finally {
            val row = repo.getJob(job.id)
            if (row?.verified == true) app.contentResolver.delete(Uri.parse(JSONArray(row.outputFilesJson).getString(0)), null, null)
            staging.delete()
            partial.delete()
            unrelated.delete()
            repo.deleteProject(project.id)
        }
    }

    @Test
    fun rejectsCorruptOutputsAndLeavesExistingFilesIntact() = withFiles { source, output ->
        val spec = MediaExportSpec(Uri.fromFile(source).toString(), 0L, 2_000L)
        val uri = Uri.fromFile(output)
        assertEquals(ExportCheck.MISSING, verifyExport(app, uri, spec))
        assertEquals(ExportCheck.INACCESSIBLE, verifyExport(app, Uri.parse("content://dev.hooky.unavailable/video/1"), spec))
        assertTrue(output.createNewFile())
        assertEquals(ExportCheck.INVALID, verifyExport(app, uri, spec))
        val bytes = byteArrayOf(0, 12, 16, 1, 3)
        output.writeBytes(bytes)
        assertEquals(ExportCheck.INVALID, verifyExport(app, uri, spec))
        try {
            MediaExporter(app).export(spec, output)
            error("Existing file was overwritten")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("already exists"))
        }
        assertTrue(output.readBytes().contentEquals(bytes))
    }

    @Test
    fun cancellingRunningEncodeStopsCallbacksBeforeTheNextAttempt() = withFiles { source, output ->
        val spec = MediaExportSpec(Uri.fromFile(source).toString(), 0L, 8_000L)
        val started = CompletableDeferred<Unit>()
        val progress = mutableListOf<MediaExportProgress>()
        kotlinx.coroutines.coroutineScope {
            val first = launch {
                MediaExporter(app).export(spec, output) {
                    progress += it
                    if (it.state == MediaExportProgress.State.STARTING) started.complete(Unit)
                }
            }
            started.await()
            first.cancelAndJoin()
            assertTrue(first.isCancelled)
        }
        val stopped = progress.toList()
        assertTrue(stopped.none { it.state == MediaExportProgress.State.COMPLETE })
        output.delete()
        val next = spec.copy(endMs = 1_500L)
        val required = MediaExporter(app).export(next, output)
        assertEquals(ExportCheck.VALID, verifyExport(app, Uri.fromFile(output), next, required))
        assertEquals(stopped, progress)
    }

    private fun Bitmap.hasYellowCaption(): Boolean {
        for (y in 1_250..1_800 step 3) {
            for (x in 180..900 step 3) {
                val pixel = getPixel(x, y)
                if (Color.red(pixel) > 170 && Color.green(pixel) > 150 && Color.blue(pixel) < 130) return true
            }
        }
        return false
    }

    private fun withFiles(block: suspend (File, File) -> Unit) = runBlocking {
        val source = File.createTempFile("pivocut-input-", ".mp4", app.cacheDir)
        val output = File(app.filesDir, "exports/Hooky/${UUID.randomUUID()}.mp4")
        try {
            output.parentFile!!.mkdirs()
            InstrumentationRegistry.getInstrumentation().context.assets.open("source.mp4").use { input ->
                source.outputStream().use { input.copyTo(it) }
            }
            withTimeout(120_000L) { block(source, output) }
        } finally {
            source.delete()
            output.delete()
        }
    }
}
