package dev.hooky.android.media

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
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.hooky.android.HookyApplication
import dev.hooky.android.R
import dev.hooky.android.storage.HookyRepository
import dev.hooky.android.storage.JobRecord
import dev.hooky.android.storage.ProjectRecord
import java.io.File
import java.io.IOException
import java.util.UUID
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class PublishedExport(val uri: Uri, val privateFile: File? = null)
private class ExportCancelled : CancellationException("Export cancelled")
private data class PendingExport(val requestFile: File, val work: OneTimeWorkRequest, val job: JobRecord)

/** Serial, process-resilient rendering for one validated clip. */
@UnstableApi
class MediaExportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val repository: HookyRepository
        get() = (applicationContext as HookyApplication).repository

    override suspend fun doWork(): Result {
        val requestPath = inputData.getString(KEY_REQUEST_FILE)
            ?: return failRequest("Export request is missing.")
        val requestFile = File(requestPath)
        val savedJobId = inputData.getString(KEY_REQUEST_JOB_ID)
        if (savedJobId != null && repository.getJob(savedJobId)?.status == "cancelled") {
            requestFile.delete()
            return Result.success(workDataOf(KEY_JOB_ID to savedJobId))
        }
        val request = try {
            JSONObject(withContext(Dispatchers.IO) { requestFile.readText(Charsets.UTF_8) })
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            requestFile.delete()
            return failRequest("Export request could not be read.")
        }

        val jobId = request.optString("jobId")
        val projectId = request.optString("projectId")
        val project = repository.getProject(projectId)
        if (jobId.isBlank() || (savedJobId != null && savedJobId != jobId) || project == null) {
            requestFile.delete()
            return failRequest("The source project is no longer available.")
        }

        return coroutineScope {
            val export = async { render(requestFile, request, project, jobId) }
            val cancellation = launch {
                repository.observeJobs(projectId).collect { jobs ->
                    val saved = jobs.firstOrNull { it.id == jobId }
                    if (saved == null || saved.status == "cancelled") {
                        export.cancel(ExportCancelled())
                    }
                }
            }
            try {
                export.await()
            } catch (_: ExportCancelled) {
                // Completing this queue node lets the next selected clip continue.
                Result.success(workDataOf(KEY_JOB_ID to jobId))
            } finally {
                cancellation.cancelAndJoin()
            }
        }
    }

    private suspend fun render(requestFile: File, request: JSONObject, project: ProjectRecord, jobId: String): Result {
        val projectId = project.id

        val stagingFile = File(applicationContext.cacheDir, "exports/$jobId.partial.mp4")
        var keepRequestForRetry = false
        var publishedExport: PublishedExport? = null
        return try {
            val spec = parseExportSpec(request)
            updateJob(jobId, projectId) { copy(status = "running", message = "Preparing video…") }
            setForeground(createForegroundInfo(project.name, 0, jobId))

            val progressUpdates = Channel<MediaExportProgress>(Channel.CONFLATED)
            coroutineScope {
                val progressWriter = launch {
                    var lastPercent = -1
                    for (progress in progressUpdates) {
                        val percent = progress.percent.coerceIn(0, 100)
                        if (percent == lastPercent) continue
                        lastPercent = percent
                        val message = if (progress.state == MediaExportProgress.State.COMPLETE) {
                            "Export complete"
                        } else {
                            "Exporting video · $percent%"
                        }
                        updateJob(jobId, projectId) {
                            copy(status = "running", progress = percent / 100f, message = message)
                        }
                        setProgress(workDataOf(KEY_PERCENT to percent, KEY_JOB_ID to jobId))
                        if (progress.state != MediaExportProgress.State.COMPLETE) {
                            setForeground(createForegroundInfo(project.name, percent, jobId))
                        }
                    }
                }

                try {
                    MediaExporter(applicationContext).export(spec, stagingFile) { progressUpdates.trySend(it) }
                } finally {
                    progressUpdates.close()
                    progressWriter.join()
                }
            }

            val published = publishVideo(stagingFile, project.name, jobId)
            publishedExport = published
            val completed = updateJob(jobId, projectId) {
                copy(
                    status = "completed",
                    progress = 1f,
                    message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Saved to Movies/Hooky" else "Ready to share",
                    outputFilesJson = JSONArray().put(published.uri.toString()).toString(),
                )
            }
            if (!completed) throw ExportCancelled()
            Result.success(workDataOf(KEY_JOB_ID to jobId, KEY_OUTPUT_URI to published.uri.toString()))
        } catch (error: CancellationException) {
            withContext(NonCancellable) {
                stagingFile.delete()
                publishedExport?.let(::deletePublished)
                runCatching {
                    repository.getJob(jobId)?.let { job ->
                        repository.saveJob(job.copy(status = "cancelled", message = "Export cancelled", progress = 0f))
                    }
                }
            }
            throw error
        } catch (error: Exception) {
            stagingFile.delete()
            publishedExport?.let(::deletePublished)
            val retryable = error is IOException && runAttemptCount < MAX_AUTOMATIC_RETRIES
            val message = error.message?.take(MAX_ERROR_LENGTH)?.ifBlank { null } ?: "Export failed. Try again."
            runCatching {
                updateJob(jobId, projectId) {
                    copy(
                        status = if (retryable) "retrying" else "failed",
                        message = if (retryable) "Retrying after a temporary file error…" else message,
                    )
                }
            }
            keepRequestForRetry = retryable
            // The Room record carries per-clip failure; failing the chain would block later clips.
            if (retryable) Result.retry() else Result.success(workDataOf(KEY_JOB_ID to jobId, KEY_ERROR to message))
        } finally {
            stagingFile.delete()
            if (!keepRequestForRetry) requestFile.delete()
        }
    }

    private suspend fun failRequest(message: String): Result {
        val jobId = inputData.getString(KEY_REQUEST_JOB_ID)
        jobId?.let { id ->
            jobStateMutex.withLock {
                repository.getJob(id)?.takeUnless { it.status == "cancelled" }?.let { job ->
                    repository.saveJob(job.copy(status = "failed", message = message))
                }
            }
        }
        return Result.success(workDataOf(KEY_JOB_ID to jobId, KEY_ERROR to message))
    }

    private suspend fun updateJob(
        jobId: String,
        projectId: String,
        transform: JobRecord.() -> JobRecord,
    ): Boolean = jobStateMutex.withLock {
        val job = repository.getJob(jobId) ?: return@withLock false
        if (job.projectId != projectId || job.status == "cancelled") return@withLock false
        repository.saveJob(job.transform())
        true
    }

    private suspend fun publishVideo(source: File, title: String, jobId: String): PublishedExport {
        val resolver = applicationContext.contentResolver
        val fileName = "${safeFileName(title)}-$jobId.mp4"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return withContext(Dispatchers.IO) {
                val outputDirectory = File(
                    applicationContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(applicationContext.filesDir, "exports"),
                    "Hooky",
                )
                check(outputDirectory.isDirectory || outputDirectory.mkdirs()) { "Unable to create the export folder." }
                val output = File(outputDirectory, fileName)
                val temporary = File(outputDirectory, ".$fileName.partial")
                try {
                    if (output.exists()) throw IOException("An export with this name already exists.")
                    source.inputStream().buffered().use { input ->
                        temporary.outputStream().buffered().use { sink ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                sink.write(buffer, 0, count)
                            }
                            sink.flush()
                        }
                    }
                    if (!temporary.renameTo(output)) throw IOException("Unable to finish saving the export.")
                    val uri = try {
                        FileProvider.getUriForFile(applicationContext, "${applicationContext.packageName}.fileprovider", output)
                    } catch (error: Exception) {
                        output.delete()
                        throw error
                    }
                    PublishedExport(uri, output)
                } finally {
                    temporary.delete()
                }
            }
        }

        val details = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Hooky")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val destination = resolver.insert(collection, details) ?: throw IOException("Unable to add the export to device storage.")
        try {
            withContext(Dispatchers.IO) {
                resolver.openOutputStream(destination, "w")?.use { output ->
                    source.inputStream().buffered().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                } ?: throw IOException("Unable to write the export to device storage.")
            }
            val visible = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            if (resolver.update(destination, visible, null, null) != 1) {
                throw IOException("Unable to finish saving the export.")
            }
            return PublishedExport(destination)
        } catch (error: Exception) {
            resolver.delete(destination, null, null)
            throw error
        }
    }

    private fun deletePublished(published: PublishedExport) {
        runCatching {
            if (published.privateFile != null) published.privateFile.delete()
            else applicationContext.contentResolver.delete(published.uri, null, null)
        }
    }

    private fun safeFileName(value: String): String = value
        .replace(Regex("[^A-Za-z0-9._ -]"), "")
        .trim()
        .take(50)
        .ifBlank { "Hooky clip" }
        .replace(' ', '-')

    private fun createForegroundInfo(projectName: String, percent: Int, jobId: String): ForegroundInfo {
        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL, "Video exports", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val cancelIntent = PendingIntent.getBroadcast(
            applicationContext,
            0,
            Intent(applicationContext, ExportCancellationReceiver::class.java)
                .setData(Uri.parse("hooky://export/$jobId"))
                .putExtra(KEY_JOB_ID, jobId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_hooky)
            .setContentTitle(projectName.ifBlank { "Hooky export" })
            .setContentText("Exporting video · ${percent.coerceIn(0, 100)}%")
            .setProgress(100, percent.coerceIn(0, 100), false)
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
        private const val MAX_AUTOMATIC_RETRIES = 1
        private const val MAX_ERROR_LENGTH = 300
        private const val QUEUE_NAME = "hooky-video-exports"
        private val queueMutex = Mutex()
        private val jobStateMutex = Mutex()

        suspend fun enqueue(
            context: Context,
            repository: HookyRepository,
            project: ProjectRecord,
            spec: MediaExportSpec,
        ): String = enqueueBatch(context, repository, project, listOf(spec)).single()

        suspend fun enqueueBatch(
            context: Context,
            repository: HookyRepository,
            project: ProjectRecord,
            specs: List<MediaExportSpec>,
            reuseCompleted: Boolean = false,
        ): List<String> = withContext(Dispatchers.IO) {
            require(specs.isNotEmpty() && specs.size <= 50) { "Choose between 1 and 50 clips to export." }
            requireNotNull(project.sourceUri) { "This project no longer has a local video." }
            require(specs.all { it.sourceUri == project.sourceUri && it.endMs <= project.durationMs }) {
                "Every clip must belong to this source and fit within its duration."
            }
            val selected = specs.map(MediaExportSpec::withDraftDuration).distinct()
            queueMutex.withLock {
                val existing = repository.observeJobs(project.id).first()
                    .filter { it.kind == "export" && (it.status in setOf("queued", "running", "retrying") || (reuseCompleted && it.status == "completed")) }
                    .mapNotNull { job ->
                        runCatching { parseExportSpec(JSONObject(requireNotNull(job.requestJson))) to job.id }.getOrNull()
                    }.toMap()
                val appContext = context.applicationContext
                val requestDirectory = File(appContext.filesDir, REQUEST_DIRECTORY)
                check(requestDirectory.isDirectory || requestDirectory.mkdirs()) { "Unable to prepare the export request." }
                val prepared = mutableListOf<PendingExport>()
                val jobIds = mutableMapOf<MediaExportSpec, String>()
                try {
                    selected.forEach { spec ->
                        val activeJob = existing[spec]
                        if (activeJob != null) {
                            jobIds[spec] = activeJob
                            return@forEach
                        }
                        val jobId = UUID.randomUUID().toString()
                        val requestFile = File(requestDirectory, "$jobId.json")
                        val temporaryRequest = File(requestDirectory, "$jobId.tmp")
                        val request = exportRequest(project.id, jobId, spec)
                        try {
                            temporaryRequest.writeText(request.toString(), Charsets.UTF_8)
                            check(temporaryRequest.renameTo(requestFile)) { "Unable to save the export request." }
                        } finally {
                            temporaryRequest.delete()
                        }
                        val work = OneTimeWorkRequestBuilder<MediaExportWorker>()
                            .setInputData(workDataOf(KEY_REQUEST_FILE to requestFile.absolutePath, KEY_REQUEST_JOB_ID to jobId))
                            .addTag(jobId)
                            .addTag(QUEUE_NAME)
                            .build()
                        val job = JobRecord(
                            id = jobId,
                            projectId = project.id,
                            kind = "export",
                            status = "queued",
                            message = "Waiting to export",
                            requestJson = request.toString(),
                        )
                        prepared += PendingExport(requestFile, work, job)
                        repository.saveJob(job)
                        jobIds[spec] = jobId
                    }
                    if (prepared.isNotEmpty()) {
                        var chain = WorkManager.getInstance(appContext).beginUniqueWork(
                            QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, prepared.first().work,
                        )
                        prepared.drop(1).forEach { chain = chain.then(it.work) }
                        chain.enqueue().result.get()
                    }
                    selected.map { jobIds.getValue(it) }
                } catch (error: Exception) {
                    withContext(NonCancellable) {
                        prepared.forEach { pending ->
                            pending.requestFile.delete()
                            repository.getJob(pending.job.id)?.let { job ->
                                repository.saveJob(job.copy(status = "failed", message = "Export could not be queued. Try again."))
                            }
                        }
                    }
                    throw error
                }
            }
        }

        suspend fun retry(
            context: Context,
            repository: HookyRepository,
            project: ProjectRecord,
            failedJob: JobRecord,
        ): String = withContext(Dispatchers.IO) {
            require(failedJob.kind == "export" && failedJob.projectId == project.id) {
                "Choose the failed export from this project."
            }
            val savedRequest = failedJob.requestJson?.let(::JSONObject)
                ?: throw IllegalStateException("This export has no saved settings. Open the project and export it again.")
            require(savedRequest.optString("projectId") == project.id) {
                "The saved export request no longer matches this project."
            }
            require(savedRequest.optString("sourceUri") == project.sourceUri) {
                "The saved export used a different source video."
            }
            enqueue(context, repository, project, parseExportSpec(savedRequest))
        }

        suspend fun cancel(context: Context, jobId: String) {
            val appContext = context.applicationContext
            val repository = (appContext as HookyApplication).repository
            withContext(Dispatchers.IO) {
                jobStateMutex.withLock {
                    repository.getJob(jobId)?.takeIf { it.status in setOf("queued", "running", "retrying") }?.let { job ->
                        repository.saveJob(job.copy(status = "cancelled", message = "Export cancelled", progress = 0f))
                    }
                }
            }
        }

        fun viewIntent(outputUri: Uri) = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(outputUri, "video/mp4")
            clipData = android.content.ClipData.newRawUri("Hooky export", outputUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        fun shareIntent(context: Context, outputUri: Uri) = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(android.content.Intent.EXTRA_STREAM, outputUri)
            clipData = android.content.ClipData.newRawUri("Hooky export", outputUri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

private fun exportRequest(projectId: String, jobId: String, spec: MediaExportSpec) = JSONObject().apply {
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
    put("captions", JSONArray().apply {
        spec.captions.forEach { cue ->
            put(JSONObject().apply {
                put("startMs", cue.startMs)
                put("endMs", cue.endMs)
                put("text", cue.text)
            })
        }
    })
}

private fun parseExportSpec(request: JSONObject): MediaExportSpec {
    val captionsArray = request.optJSONArray("captions") ?: JSONArray()
    val captions = List(captionsArray.length()) { index ->
        val cue = captionsArray.getJSONObject(index)
        ExportCaptionCue(
            startMs = cue.getLong("startMs"),
            endMs = cue.getLong("endMs"),
            text = cue.getString("text"),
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
    ).withDraftDuration()
}
