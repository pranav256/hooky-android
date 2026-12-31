package dev.pivocut.android.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.R
import dev.hooky.android.media.ExportCancellationReceiver as LegacyExportCancellationReceiver
import dev.pivocut.android.storage.PivocutRepository
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.JobRecovery
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.active
import dev.pivocut.android.storage.isStorageFull
import dev.pivocut.android.ui.batchSummary
import dev.pivocut.android.ui.exportIds
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@UnstableApi
internal fun shouldRetryExport(error: Exception, attempt: Int) = attempt == 0 &&
    when (error) {
        is ExportException -> when (error.errorCode) {
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED, ExportException.ERROR_CODE_ENCODING_FAILED -> true
            ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ->
                generateSequence<Throwable>(error) { it.cause }.any { it.message?.contains("0x3003") == true } // EGL_BAD_ALLOC
            else -> false
        }
        is IOException -> error !is java.io.FileNotFoundException
        else -> false
    }

private class ExportCancelled : CancellationException("Export cancelled")

/** Serial, process-resilient rendering for one validated clip. */
@UnstableApi
open class MediaExportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val repository: PivocutRepository
        get() = (applicationContext as PivocutApplication).repository

    private fun JobRecord.owned() = kind == "export" && active && (workId == null || workId == idForWorker)
    private val idForWorker get() = id.toString()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val requestPath = inputData.getString(KEY_REQUEST_FILE)?.let(::File)
        val jobId = inputData.getString(KEY_REQUEST_JOB_ID) ?: requestPath?.nameWithoutExtension
            ?: return@withContext Result.success()
        val job = repository.getJob(jobId)?.takeIf { it.owned() } ?: return@withContext Result.success()
        val legacy = requestPath?.takeIf {
            it == File(applicationContext.filesDir, "$REQUEST_DIRECTORY/$jobId.json")
        }
        try {
            val request = JSONObject(job.requestJson ?: legacy?.readText() ?: "{}")
            val project = repository.getProject(job.projectId) ?: throw ExportCancelled()
            require(request.getString("jobId") == jobId && request.getString("projectId") == project.id)
            val spec = parseExportSpec(request)
            coroutineScope {
                val export = async {
                    if (job.outputFilesJson != "[]" || job.workId == null) JobRecovery.mutex.withLock {
                        val current = repository.getJob(jobId)?.takeIf { it.owned() } ?: throw ExportCancelled()
                        val recovered = reconcilePublished(applicationContext, current)
                        if (recovered != current) {
                            repository.saveJob(recovered)
                            return@async
                        }
                    }
                    check(spec.sourceUri == project.sourceUri && spec.endMs <= project.durationMs &&
                        (!request.has("sourceKey") || request.optString("sourceKey") == project.sourceKey)) {
                        "The source changed. Open the project and choose the original video."
                    }
                    val rows = repository.observeJobs(project.id).first()
                    val parent = rows.firstOrNull { it.kind == "studio" && jobId in it.exportIds() }
                    val batch = parent?.batchSummary(rows.associateBy { it.id })
                    val title = if (parent == null || batch == null) project.name else
                        "Clip ${parent.exportIds().indexOf(jobId) + 1} of ${batch.total} · ${batch.saved} saved"
                    val stage = render(jobId, request, spec, title)
                    publishVideo(stage, project.name, jobId)
                }
                val cancellation = launch {
                    repository.observeJobs(project.id).collect { rows ->
                        val saved = rows.firstOrNull { it.id == jobId }
                        if (saved == null || saved.status == "cancelled" || saved.workId != null && saved.workId != idForWorker) {
                            export.cancel(ExportCancelled())
                        }
                    }
                }
                try {
                    export.await()
                } finally {
                    cancellation.cancelAndJoin()
                }
            }
            legacy?.delete()
        } catch (_: ExportCancelled) {
            currentCoroutineContext().ensureActive()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            val full = error.isStorageFull()
            val retry = !full && shouldRetryExport(error, runAttemptCount)
            val message = when {
                full -> "Storage is full. Free space and retry this clip."
                retry && error is ExportException -> "Video encoding stopped. Pivocut will retry this clip once."
                retry -> "Temporary storage error. Pivocut will retry this clip automatically."
                error is SecurityException || error is java.io.FileNotFoundException ->
                    "Pivocut can’t open the video. Choose it again and check storage access."
                error is org.json.JSONException || error is IllegalArgumentException ->
                    "These export settings are incomplete. Open the project and export the clip again."
                error is IllegalStateException && error.message?.startsWith("The source changed") == true -> error.message!!
                error is IOException -> "Couldn’t save the video. Check storage and retry this clip."
                else -> "Couldn’t encode this clip. Check the source and try again on a device with a 1080p H.264 encoder."
            }
            try {
                JobRecovery.mutex.withLock {
                    repository.getJob(jobId)?.takeIf { it.owned() }?.let {
                        val state = when {
                            retry -> "retrying"
                            it.outputFilesJson != "[]" -> "unavailable"
                            else -> "failed"
                        }
                        repository.saveJob(it.copy(status = state, message = message))
                        if (retry) return@withContext Result.retry()
                    }
                }
            } catch (_: android.database.sqlite.SQLiteFullException) {
                if (runAttemptCount == 0) return@withContext Result.retry()
            }
            return@withContext Result.success(workDataOf(KEY_JOB_ID to jobId, KEY_ERROR to message))
        }
        val result = repository.getJob(jobId)
        val output = result?.takeIf { it.verified && it.status == "completed" }?.let { JSONArray(it.outputFilesJson).getString(0) }
        Result.success(workDataOf(KEY_JOB_ID to jobId, KEY_OUTPUT_URI to output))
    }

    private suspend fun updateJob(jobId: String, transform: JobRecord.() -> JobRecord) = JobRecovery.mutex.withLock {
        val job = repository.getJob(jobId)?.takeIf { it.owned() } ?: throw ExportCancelled()
        repository.saveJob(job.transform())
    }

    private suspend fun render(jobId: String, request: JSONObject, spec: MediaExportSpec, title: String): File {
        val directories = if (Build.VERSION.SDK_INT >= 29) listOf(File(applicationContext.cacheDir, "exports"))
        else exportDirectories(applicationContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES), applicationContext.filesDir)
        val directory = directories.first()
        val stage = File(directory, "$jobId-$id-${java.util.UUID.randomUUID()}.mp4")
        val abandoned = request.optString("staging")
        val previous = request.optString("encodedFile")
        request.put("staging", stage.name)
        updateJob(jobId) {
            copy(status = "running", workId = idForWorker, message = "Preparing video…", progress = -1f,
                requestJson = request.toString())
        }
        setForeground(createForegroundInfo(title, 0, jobId, "Preparing video…"))
        fun owns(name: String) = name.startsWith("$jobId-") && '/' !in name && name.endsWith(".mp4")
        if (owns(abandoned) && abandoned != previous) directories.forEach { File(it, abandoned).delete() }
        if (owns(previous)) {
            for (root in directories) {
                val ready = File(root, previous)
                if (ready.isFile && verifyExport(applicationContext, Uri.fromFile(ready), spec,
                        request.opt("requiresAudio") as? Boolean, request.optLong("encodedBytes")) == ExportCheck.VALID) return ready
            }
        }
        var retained = false
        try {
            val updates = Channel<MediaExportProgress>(Channel.CONFLATED)
            val audio = coroutineScope {
                val writer = launch {
                    var last = 0
                    for (progress in updates) {
                        val percent = progress.percent
                        if (percent <= last) continue
                        last = percent
                        val message = if (percent == 99) "Checking video…" else "Exporting video · $percent%"
                        updateJob(jobId) { copy(progress = percent / 100f, message = message) }
                        setProgress(workDataOf(KEY_PERCENT to percent, KEY_JOB_ID to jobId))
                        setForeground(createForegroundInfo(title, percent, jobId, message))
                    }
                }
                try {
                    MediaExporter(applicationContext).export(spec, stage) { updates.trySend(it) }
                } finally {
                    updates.close()
                    writer.join()
                }
            }
            request.remove("staging")
            request.put("encodedFile", stage.name).put("encodedBytes", stage.length()).put("requiresAudio", audio)
            withContext(NonCancellable) {
                updateJob(jobId) { copy(requestJson = request.toString()) }
                retained = true
            }
            return stage
        } finally {
            if (!retained) stage.delete()
        }
    }

    private suspend fun publishVideo(source: File, title: String, jobId: String) {
        val resolver = applicationContext.contentResolver
        val destination = if (Build.VERSION.SDK_INT < 29) {
            FileProvider.getUriForFile(applicationContext, "${applicationContext.packageName}.fileprovider", source)
        } else {
            val details = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "${safeFileName(title)}-$jobId.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Pivocut")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), details)
                ?: throw IOException("Storage unavailable")
        }
        var recorded = false
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                resolver.openOutputStream(destination, "w")?.use { sink ->
                    source.inputStream().use { input ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                        }
                    }
                } ?: throw IOException("Storage unavailable")
            }
            currentCoroutineContext().ensureActive()
            // Commit the URI before lifting IS_PENDING. A restart can finish the same publication.
            withContext(NonCancellable) {
                JobRecovery.mutex.withLock {
                    val job = repository.getJob(jobId)?.takeIf { it.owned() } ?: throw ExportCancelled()
                    val receipt = job.copy(outputFilesJson = JSONArray().put(destination.toString()).toString())
                    repository.saveJob(receipt)
                    recorded = true
                    val result = reconcilePublished(applicationContext, receipt)
                    repository.saveJob(result)
                    if (result.verified && Build.VERSION.SDK_INT >= 29) source.delete()
                }
            }
        } finally {
            if (!recorded && Build.VERSION.SDK_INT >= 29) runCatching { resolver.delete(destination, null, null) }
        }
    }

    private fun safeFileName(value: String): String = value
        .replace(Regex("[^A-Za-z0-9._ -]"), "")
        .trim()
        .take(50)
        .ifBlank { "Pivocut clip" }
        .replace(' ', '-')

    private fun createForegroundInfo(projectName: String, percent: Int, jobId: String, message: String): ForegroundInfo {
        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL, "Video exports", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val cancelIntent = PendingIntent.getBroadcast(
            applicationContext,
            0,
            Intent(applicationContext, LegacyExportCancellationReceiver::class.java)
                .setData(Uri.parse("hooky://export/$jobId/$idForWorker/$runAttemptCount"))
                .putExtra("workId", idForWorker)
                .putExtra(KEY_JOB_ID, jobId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_pivocut)
            .setContentTitle(projectName.ifBlank { "Pivocut export" })
            .setContentText(message)
            .setProgress(100, percent, percent == 0 || percent == 99)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val KEY_REQUEST_FILE = "requestFile"
        private const val KEY_REQUEST_JOB_ID = "requestJobId"
        private const val KEY_PERCENT = "percent"
        internal const val KEY_JOB_ID = "jobId"
        private const val KEY_OUTPUT_URI = "outputUri"
        private const val KEY_ERROR = "error"
        private const val NOTIFICATION_CHANNEL = "hooky_exports"
        private const val NOTIFICATION_ID = 4107
        private const val REQUEST_DIRECTORY = "work-requests"
        private const val QUEUE_NAME = "hooky-video-exports"
        suspend fun enqueue(context: Context, repository: PivocutRepository, project: ProjectRecord, spec: MediaExportSpec) =
            enqueueBatch(context, repository, project, listOf(spec)).single()

        suspend fun enqueueBatch(
            context: Context,
            repository: PivocutRepository,
            project: ProjectRecord,
            specs: List<MediaExportSpec>,
            reuseCompleted: Boolean = true,
            parent: JobRecord? = null,
            retryId: String? = null,
        ): List<String> = withContext(Dispatchers.IO) {
            require(specs.size in 1..50) { "Choose between 1 and 50 clips to export." }
            val uri = requireNotNull(project.sourceUri) { "Choose the original video again." }
            require(specs.all { it.sourceUri == uri && it.endMs <= project.durationMs }) {
                "Every clip must belong to this source and fit within its duration."
            }
            val selected = specs.map(MediaExportSpec::withDraftDuration).distinct()
            JobRecovery.mutex.withLock {
                val rows = repository.observeJobs(project.id).first()
                val studio = parent?.let { expected ->
                    rows.firstOrNull { it.id == expected.id && it.active && it.workId == expected.workId }
                        ?: throw CancellationException("Studio stopped")
                }
                val existing = rows.filter { it.kind == "export" }.mapNotNull { job ->
                    val request = runCatching { JSONObject(requireNotNull(job.requestJson)) }.getOrNull() ?: return@mapNotNull null
                    if (request.optString("jobId") != job.id || request.optString("projectId") != project.id) return@mapNotNull null
                    var spec = runCatching { parseExportSpec(request) }.getOrNull() ?: return@mapNotNull null
                    if (request.has("sourceKey")) {
                        if (request.optString("sourceKey") != project.sourceKey) return@mapNotNull null
                        spec = spec.copy(sourceUri = uri)
                    }
                    spec to job
                }.groupBy({ it.first }, { it.second })
                val pending = mutableListOf<JobRecord>()
                val work = mutableListOf<OneTimeWorkRequest>()
                val ids = selected.map { spec ->
                    val matches = existing[spec].orEmpty()
                    if (retryId != null) require(matches.any { it.id == retryId }) { "Check the source before retrying." }
                    val job = matches.firstOrNull { it.active } ?: matches.firstOrNull { it.id == retryId }
                        ?: matches.firstOrNull { it.status == "completed" || it.status == "unavailable" } ?: matches.firstOrNull()
                    var current = job?.let { JobRecovery.inspect(context, repository, it) }
                    if (current?.active == true) return@map current.id
                    if (current != null && reuseCompleted && (current.status == "completed" || current.outputFilesJson != "[]")) {
                        val checked = if (current.status == "completed") JobRecovery.checked(context, current)
                            else reconcilePublished(context, current)
                        if (checked != current) repository.saveJob(checked)
                        if (checked.verified) return@map checked.id
                        current = checked
                    }
                    if (current != null && (current.status == "unavailable" || studio != null &&
                        (current.status == "cancelled" || current.outputFilesJson != "[]"))) return@map current.id
                    val row = current?.takeUnless { it.status == "completed" } ?: JobRecord(projectId = project.id, kind = "export")
                    val request = row.requestJson?.let(::JSONObject) ?: exportRequest(project.id, row.id, spec)
                    request.remove("verifiedDigest")
                    request.put("sourceUri", uri).put("sourceKey", project.sourceKey)
                    val node = OneTimeWorkRequestBuilder<MediaExportWorker>()
                        .setInputData(workDataOf(KEY_REQUEST_JOB_ID to row.id)).addTag(row.id).addTag(QUEUE_NAME).build()
                    work += node
                    pending += row.copy(status = "queued", workId = node.id.toString(), progress = -1f, verified = false,
                        outputFilesJson = "[]", requestJson = request.toString(), updatedAt = System.currentTimeMillis(),
                        message = if (work.size > 1) "Waiting for an earlier clip" else "Waiting to export")
                    row.id
                }
                if (studio != null) {
                    val request = JSONObject(requireNotNull(studio.requestJson)).put("exportJobs", JSONArray(ids))
                    pending += studio.copy(status = "completed", requestJson = request.toString(), progress = 1f,
                        message = "Clips ready for review", updatedAt = System.currentTimeMillis())
                }
                if (pending.isNotEmpty()) repository.saveBatch(pending)
                if (work.isNotEmpty()) {
                    try {
                        var chain = WorkManager.getInstance(context).beginUniqueWork(
                            QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, work.first(),
                        )
                        work.drop(1).forEach { chain = chain.then(it) }
                        chain.enqueue().result.get()
                    } catch (error: Exception) {
                        withContext(NonCancellable) {
                            pending.filter { it.active }.forEach { JobRecovery.inspect(context, repository, it) }
                        }
                        throw error
                    }
                }
                ids
            }
        }

        suspend fun retry(context: Context, repository: PivocutRepository, project: ProjectRecord, failedJob: JobRecord): String {
            require(failedJob.kind == "export" && failedJob.projectId == project.id)
            val request = JSONObject(requireNotNull(failedJob.requestJson) { "Open the project and choose the export settings again." })
            val spec = parseExportSpec(request).copy(sourceUri = requireNotNull(project.sourceUri))
            return enqueueBatch(context, repository, project, listOf(spec), retryId = failedJob.id).single()
        }

        suspend fun cancel(context: Context, jobId: String, workId: String? = null) {
            val repository = (context.applicationContext as PivocutApplication).repository
            JobRecovery.mutex.withLock {
                val job = repository.getJob(jobId) ?: return
                if (job.kind == "export" && job.active && (workId == null || job.workId == workId)) {
                    repository.saveJob(job.copy(status = "cancelled", message = "Export stopped"))
                }
            }
        }

        fun viewIntent(outputUri: Uri) = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(outputUri, "video/mp4")
            clipData = android.content.ClipData.newRawUri("Pivocut export", outputUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        fun shareIntent(context: Context, outputUri: Uri) = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(android.content.Intent.EXTRA_STREAM, outputUri)
            clipData = android.content.ClipData.newRawUri("Pivocut export", outputUri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

internal fun exportRequest(projectId: String, jobId: String, spec: MediaExportSpec) = JSONObject().apply {
    put("jobId", jobId)
    put("projectId", projectId)
    put("sourceUri", spec.sourceUri)
    put("startMs", spec.startMs)
    put("endMs", spec.endMs)
    put("framing", spec.framing)
    put("cropX", spec.cropX.toDouble())
    put("cropY", spec.cropY.toDouble())
    put("captionStyle", spec.captionStyle)
    put("draft", spec.draft)
    putEditorSettings(spec.subtitleLayout, spec.effects)
    put("captions", JSONArray().apply {
        spec.captions.forEach { cue ->
            put(JSONObject().apply {
                put("startMs", cue.startMs)
                put("endMs", cue.endMs)
                put("text", cue.text)
                put("words", cue.words.toWordsJson())
                if (cue.wordIndices.isNotEmpty()) put("word_indices", JSONArray(cue.wordIndices))
            })
        }
    })
}

internal fun parseExportSpec(request: JSONObject): MediaExportSpec {
    val captionsArray = request.optJSONArray("captions") ?: JSONArray()
    val captions = List(captionsArray.length()) { index ->
        val cue = captionsArray.getJSONObject(index)
        ExportCaptionCue(
            startMs = cue.getLong("startMs"),
            endMs = cue.getLong("endMs"),
            text = cue.getString("text"),
            words = cue.readCaptionWords(),
            wordIndices = cue.readCaptionWordIndices(),
        )
    }
    return MediaExportSpec(
        sourceUri = request.getString("sourceUri"),
        startMs = request.getLong("startMs"),
        endMs = request.getLong("endMs"),
        framing = request.optString("framing", "auto"),
        cropX = request.optDouble("cropX", 0.5).toFloat(),
        cropY = request.optDouble("cropY", 0.5).toFloat(),
        captionStyle = request.optString("captionStyle", "gold"),
        captions = captions,
        draft = request.optBoolean("draft", false),
        subtitleLayout = request.readSubtitleLayout(),
        effects = request.readClipEffects(),
    ).withDraftDuration()
}
