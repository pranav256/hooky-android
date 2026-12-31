package dev.pivocut.android.integration

import android.app.PendingIntent
import android.content.Intent
import dev.pivocut.android.storage.AnalysisSettings
import dev.pivocut.android.storage.JobRecovery
import dev.pivocut.android.storage.active
import dev.pivocut.android.storage.isStorageFull
import dev.hooky.android.media.ExportCancellationReceiver as LegacyExportCancellationReceiver
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.R
import dev.pivocut.android.media.MediaExportWorker
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.source.LinkImporter
import dev.pivocut.android.storage.ApiKeyStore
import dev.pivocut.android.storage.PivocutRepository
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.ui.PivocutDomain
import dev.pivocut.android.ui.decodeCues
import dev.pivocut.android.ui.decodeSuggestions
import dev.pivocut.android.ui.encodeCues
import dev.pivocut.android.ui.encodeSuggestions
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

@UnstableApi
open class MakeClipsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val repository get() = (applicationContext as PivocutApplication).repository

    override suspend fun doWork(): Result {
        val jobId = inputData.getString("jobId") ?: return Result.failure()
        val job = repository.getJob(jobId) ?: return Result.failure()
        if (!job.active || job.workId != null && job.workId != id.toString()) return Result.success()
        var project = repository.getProject(job.projectId) ?: return Result.failure()
        suspend fun owned(): JobRecord = repository.getJob(jobId)?.takeIf {
            it.active && (it.workId == null || it.workId == id.toString())
        } ?: throw CancellationException("Studio stopped")
        suspend fun stage(message: String, fraction: Float?) {
            JobRecovery.mutex.withLock {
                val row = owned()
                val update = row.copy(status = "running", message = message, progress = fraction ?: -1f)
                if (row != update) repository.saveJob(update)
            }
            setForeground(notification(project.name, jobId, message, fraction))
        }
        suspend fun save(change: (ProjectRecord) -> ProjectRecord) = JobRecovery.mutex.withLock {
            owned()
            project = repository.updateProject(project.id) { latest ->
                check(latest.sourceUri == project.sourceUri && latest.topic == project.topic &&
                    latest.sourceCaptionsJson == project.sourceCaptionsJson && latest.hooksJson == project.hooksJson) {
                    "The project changed. Your edits are saved. Retry from the project."
                }
                change(latest)
            } ?: throw CancellationException("Project removed")
        }
        return try {
            val request = JSONObject(job.requestJson ?: "{}")
            if (request.has("exportJobs")) {
                JobRecovery.mutex.withLock { repository.saveJob(owned().copy(status = "completed", message = "Review clips in Exports")) }
                return Result.success()
            }
            val key by lazy { ApiKeyStore(applicationContext).get().orEmpty() }
            val model = AnalysisSettings(applicationContext).getModel()
            stage("Opening video", null)
            if (project.sourceUri == null) {
                val imported = LinkImporter.importLink(applicationContext, request.getString("url"), project.id, ::stage)
                save { it.copy(name = imported.title, sourceTitle = imported.title, sourceUri = imported.localUri.toString(),
                    durationMs = imported.durationMs, sourceWidth = imported.width, sourceHeight = imported.height,
                    sourceSizeBytes = imported.sizeBytes, sourceMimeType = imported.mimeType) }
            }
            val source = ImportedSource(project.id, project.sourceTitle ?: project.name, Uri.parse(requireNotNull(project.sourceUri)),
                project.durationMs, project.sourceWidth, project.sourceHeight, project.sourceSizeBytes, project.sourceMimeType)
            stage("Checking source video", null)
            val identity = sourceIdentity(applicationContext, source)
            check(project.sourceKey == null || project.sourceKey == identity) {
                "The video changed. Choose the original or import the new video as a separate project."
            }
            if (project.sourceKey == null) save { it.copy(sourceKey = identity) }
            val speechKey = captionKey(identity, model)
            var cues = decodeCues(project.sourceCaptionsJson)
            if (cues.isEmpty() || project.captionKey != null && (project.captionKey != speechKey ||
                    !validCaptions(cues, project.durationMs))) {
                cues = LinkImporter.downloadedCaptions(applicationContext, source, identity)
                val automatic = cues.isEmpty()
                if (automatic) {
                    val captions = AutomaticCaptions(applicationContext, model)
                    cues = captions.prepare(source, { key }, identity, ::stage)
                }
                save { it.copy(sourceCaptionsJson = encodeCues(cues), captionKey = if (automatic) speechKey else null) }
            }
            GeminiCaptionRequest.validateSourceCaptions(cues, project.durationMs)
            val selection = analysisKey(identity, model, source.title, project.topic, cues)
            var hooks = decodeSuggestions(project.hooksJson)
            val manual = project.hooksKey == "manual" || project.hooksKey == null
            val replace = request.optString("replaceDraft") == stageKey(project.hooksJson)
            if (hooks.isEmpty() || (if (manual) replace else
                    replace || project.hooksKey != selection || PivocutDomain.validateProject(project, hooks) != null)) {
                hooks = selectClips(cues, project.topic, ::stage) {
                    GeminiPivocutAnalyzer(applicationContext, model).analyze(source, { key }, project.topic, cues, identity, ::stage)
                }
                check(hooks.isNotEmpty()) { "No complete spoken moments were found. Your transcript is saved. Try Advanced options." }
                PivocutDomain.validateProject(project, hooks)?.let { throw IllegalArgumentException(it) }
                save { it.copy(hooksJson = encodeSuggestions(hooks), hooksKey = selection) }
            }
            PivocutDomain.validateProject(project, hooks)?.let { throw IllegalArgumentException(it) }
            stage("Preparing ${PivocutDomain.uniqueExports(project, hooks).size} exports", null)
            MediaExportWorker.enqueueBatch(applicationContext, repository, project,
                hooks.map { PivocutDomain.exportSpec(project, it) }, parent = job)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            val message = when {
                error.isStorageFull() ->
                    "Storage is full. Free space and retry. Finished stages are saved."
                error is SecurityException || error is java.io.FileNotFoundException -> "Choose the original video again to restore access."
                error is java.net.UnknownHostException || error is java.net.SocketException -> "Check your connection and retry. Finished stages are saved."
                error is org.json.JSONException -> "Could not read the request or response. Retry to reuse saved stages."
                else -> error.message?.takeIf { !it.contains("://") }?.take(300) ?: "Could not make clips. Retry to reuse saved stages."
            }
            try {
                JobRecovery.mutex.withLock {
                    val row = repository.getJob(jobId) ?: return Result.failure()
                    if (row.active && row.workId == job.workId) repository.saveJob(row.copy(status = "failed", message = message))
                }
            } catch (_: android.database.sqlite.SQLiteFullException) {
                return Result.failure(workDataOf("error" to "Storage is full. Free space and retry. Finished stages are saved."))
            }
            Result.failure()
        }
    }

    private fun notification(title: String, jobId: String, message: String, fraction: Float?): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel("hooky_studio", "Making clips", NotificationManager.IMPORTANCE_LOW))
        val cancel = PendingIntent.getBroadcast(applicationContext, 0,
            Intent(applicationContext, LegacyExportCancellationReceiver::class.java).setData(Uri.parse("hooky://studio/$jobId/$id"))
                .putExtra("jobId", jobId).putExtra("workId", id.toString()), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(applicationContext, "hooky_studio").setSmallIcon(R.drawable.ic_pivocut)
            .setContentTitle(title).setContentText(message).setOngoing(true).setOnlyAlertOnce(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", cancel)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null).build()
        val notificationId = jobId.hashCode().takeUnless { it == 0 } ?: 4108
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(notificationId, notification)
    }

    companion object {
        suspend fun enqueue(context: Context, repository: PivocutRepository, project: ProjectRecord, url: String? = null, reuseHooks: Boolean = false, replaceHooks: Boolean = false): String =
            withContext(Dispatchers.IO) { JobRecovery.mutex.withLock {
                val jobs = repository.observeJobs(project.id).first().filter { it.kind == "studio" }
                var latest: JobRecord? = null
                for (row in jobs) {
                    val checked = JobRecovery.inspect(context, repository, row)
                    if (checked.active) return@withLock checked.id
                    if (latest == null) latest = checked
                }
                val manager = WorkManager.getInstance(context)
                val name = "studio-" + project.id
                val saved = latest?.takeIf { it.status != "completed" }
                val jobId = saved?.id ?: UUID.randomUUID().toString()
                val request = JSONObject().put("url", url ?: project.sourcePath)
                if (replaceHooks || reuseHooks) {
                    val draft = stageKey(project.hooksJson)
                    val confirmed = saved?.requestJson?.let { runCatching { JSONObject(it).optString("replaceDraft") }.getOrNull() }
                    if (replaceHooks || confirmed == draft) request.put("replaceDraft", draft)
                }
                val work = OneTimeWorkRequestBuilder<MakeClipsWorker>().setInputData(workDataOf("jobId" to jobId)).addTag(jobId).build()
                val job = JobRecord(id = jobId, projectId = project.id, kind = "studio", workId = work.id.toString(),
                    message = "Waiting to make clips", progress = -1f, requestJson = request.toString(), createdAt = saved?.createdAt ?: System.currentTimeMillis())
                repository.saveJob(job)
                try {
                    // Active work was reused above. A just-failed predecessor can still be RUNNING in WorkManager.
                    manager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, work).result.get()
                } catch (error: Exception) {
                    withContext(NonCancellable) { JobRecovery.inspect(context, repository, job) }
                    throw error
                }
                jobId
            } }

        suspend fun cancel(context: Context, id: String, workId: String? = null) = withContext(Dispatchers.IO) {
            JobRecovery.mutex.withLock {
                val repository = (context.applicationContext as PivocutApplication).repository
                val job = repository.getJob(id) ?: return@withLock
                if (job.kind != "studio" || !job.active || workId != null && job.workId != null && job.workId != workId) return@withLock
                repository.saveJob(job.copy(status = "cancelled", message = "Stopped. Completed stages are saved."))
                WorkManager.getInstance(context).cancelAllWorkByTag(id).result.get()
            }
        }
    }
}
