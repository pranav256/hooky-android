package dev.hooky.android.integration

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.hooky.android.HookyApplication
import dev.hooky.android.R
import dev.hooky.android.media.ExportCaptionCue
import dev.hooky.android.media.MediaExportSpec
import dev.hooky.android.media.MediaExportWorker
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.source.LinkImporter
import dev.hooky.android.storage.ApiKeyStore
import dev.hooky.android.storage.HookyRepository
import dev.hooky.android.storage.JobRecord
import dev.hooky.android.storage.ProjectRecord
import dev.hooky.android.ui.decodeCues
import dev.hooky.android.ui.decodeSuggestions
import dev.hooky.android.ui.encodeCues
import dev.hooky.android.ui.encodeSuggestions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@UnstableApi
class MakeClipsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val repository get() = (applicationContext as HookyApplication).repository

    override suspend fun doWork(): Result {
        val id = inputData.getString("jobId") ?: return Result.failure()
        val job = repository.getJob(id) ?: return Result.failure()
        var project = repository.getProject(job.projectId) ?: return Result.failure()
        val request = JSONObject(job.requestJson ?: "{}")
        val cancellation = AtomicBoolean(false)
        suspend fun stage(message: String, fraction: Float) {
            repository.getJob(id)?.let { repository.saveJob(it.copy(status = "running", message = message, progress = fraction)) }
            setForeground(notification(project.name, message))
        }
        return try {
            val key = ApiKeyStore(applicationContext).get().orEmpty()
            check(key.isNotBlank()) { "Add your Gemini key in Settings, then retry Make clips." }
            stage("Opening video", 0.02f)
            if (project.sourceUri == null) {
                val imported = LinkImporter.importLink(applicationContext, request.getString("url"), project.id) { message -> stage(message, 0.06f) }
                project = project.copy(name = imported.title, sourceTitle = imported.title, sourceUri = imported.localUri.toString(),
                    durationMs = imported.durationMs, sourceWidth = imported.width, sourceHeight = imported.height,
                    sourceSizeBytes = imported.sizeBytes, sourceMimeType = imported.mimeType)
                repository.saveProject(project)
            }
            val source = ImportedSource(project.id, project.sourceTitle ?: project.name, Uri.parse(requireNotNull(project.sourceUri)),
                project.durationMs, project.sourceWidth, project.sourceHeight, project.sourceSizeBytes, project.sourceMimeType)
            var cues = decodeCues(project.sourceCaptionsJson)
            if (cues.isEmpty()) {
                val downloadedCaptions = java.io.File(applicationContext.filesDir, "sources/${project.id}/captions.json")
                if (downloadedCaptions.exists()) cues = decodeCues(withContext(Dispatchers.IO) { downloadedCaptions.readText() })
                if (cues.isNotEmpty()) {
                    project = project.copy(sourceCaptionsJson = encodeCues(cues))
                    repository.saveProject(project)
                }
            }
            if (cues.isEmpty()) {
                cues = AutomaticCaptions(applicationContext).prepare(source, key, cancellation) { stage(it, 0.15f) }
                project = project.copy(sourceCaptionsJson = encodeCues(cues))
                repository.saveProject(project)
            }
            var hooks = if (request.optBoolean("reuseHooks")) decodeSuggestions(project.hooksJson) else emptyList()
            if (hooks.isEmpty()) {
                hooks = coroutineScope {
                    val updates = Channel<String>(Channel.CONFLATED)
                    val writer = launch { for (message in updates) stage(message, 0.45f) }
                    try {
                        GeminiHookyAnalyzer(applicationContext).analyze(source, key, project.topic, cues, cancellation) {
                            updates.trySend(it.message ?: "Finding the strongest moments")
                        }
                    } finally { updates.close(); writer.join() }
                }
                check(hooks.isNotEmpty()) { "No complete spoken moments were found. Your transcript is saved; try Advanced options." }
                project = project.copy(hooksJson = encodeSuggestions(hooks))
                repository.saveProject(project)
            }
            val domain = dev.hooky.android.ui.KotlinHookyDomain()
            domain.validateProject(project, hooks)?.let { throw IllegalArgumentException(it) }
            stage("Preparing ${hooks.size} exports", 0.9f)
            val existingIds = request.optJSONArray("exportJobs")
            val ids = if (existingIds != null) List(existingIds.length()) { existingIds.getString(it) } else {
                MediaExportWorker.enqueueBatch(applicationContext, repository, project, hooks.map { hook ->
                    MediaExportSpec(sourceUri = requireNotNull(project.sourceUri), startMs = hook.startMs, endMs = hook.endMs,
                        framing = project.framing, cropX = hook.cropX, cropY = hook.cropY, captionStyle = project.captionStyle,
                        captions = domain.visibleCaptions(hook).map { ExportCaptionCue(it.startMs, it.endMs, it.text) })
                }, reuseCompleted = true).also { created ->
                    request.put("exportJobs", JSONArray(created))
                    repository.getJob(id)?.let { repository.saveJob(it.copy(requestJson = request.toString())) }
                }
            }
            repository.getJob(id)?.let { repository.saveJob(it.copy(status = "completed", progress = 1f,
                message = "${ids.size} clips queued for export · open Exports")) }
            Result.success()
        } catch (error: CancellationException) {
            cancellation.set(true)
            withContext(NonCancellable) {
                repository.getJob(id)?.let { repository.saveJob(it.copy(status = "cancelled", message = "Stopped · completed stages are saved")) }
            }
            throw error
        } catch (error: Exception) {
            repository.getJob(id)?.let { repository.saveJob(it.copy(status = "failed", message = error.message?.take(300) ?: "Could not make clips. Retry to reuse saved stages.")) }
            Result.failure()
        }
    }

    private fun notification(title: String, message: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel("hooky_studio", "Making clips", NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, "hooky_studio").setSmallIcon(R.drawable.ic_hooky)
            .setContentTitle(title).setContentText(message).setOngoing(true).setProgress(0, 0, true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(4108, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(4108, notification)
    }

    companion object {
        private val enqueueMutex = Mutex()
        suspend fun enqueue(context: Context, repository: HookyRepository, project: ProjectRecord, url: String? = null, reuseHooks: Boolean = false): String =
            withContext(Dispatchers.IO) { enqueueMutex.withLock {
                repository.observeJobs(project.id).first().firstOrNull { it.kind == "studio" && it.status in setOf("running", "queued") }?.let { return@withLock it.id }
                val id = UUID.randomUUID().toString()
                val request = JSONObject().put("reuseHooks", reuseHooks).apply { if (url != null) put("url", url) }
                repository.saveJob(JobRecord(id = id, projectId = project.id, kind = "studio", message = "Waiting to make clips", requestJson = request.toString()))
                try {
                    WorkManager.getInstance(context).enqueueUniqueWork("studio-${project.id}", ExistingWorkPolicy.KEEP,
                        OneTimeWorkRequestBuilder<MakeClipsWorker>().setInputData(workDataOf("jobId" to id)).addTag(id).build()).result.get()
                } catch (error: Exception) {
                    repository.getJob(id)?.let { repository.saveJob(it.copy(status = "failed", message = "Could not start. Retry Make clips.")) }
                    throw error
                }
                id
            } }

        suspend fun cancel(context: Context, id: String) = withContext(Dispatchers.IO) {
            WorkManager.getInstance(context).cancelAllWorkByTag(id).result.get()
            val repository = (context.applicationContext as HookyApplication).repository
            repository.getJob(id)?.takeIf { it.status in setOf("queued", "running") }?.let {
                repository.saveJob(it.copy(status = "cancelled", message = "Stopped · completed stages are saved"))
            }
        }
    }
}
