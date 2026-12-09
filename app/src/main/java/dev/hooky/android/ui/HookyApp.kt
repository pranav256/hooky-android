package dev.hooky.android.ui

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dev.hooky.android.media.ExportCaptionCue
import dev.hooky.android.media.MediaExportSpec
import dev.hooky.android.media.MediaExportWorker
import dev.hooky.android.source.ImportedSource
import dev.hooky.android.source.SubtitleImporter
import dev.hooky.android.source.SourceImporter
import dev.hooky.android.storage.AnalysisSettings
import dev.hooky.android.storage.ApiKeyStore
import dev.hooky.android.storage.HookyRepository
import dev.hooky.android.storage.JobRecord
import dev.hooky.android.storage.ProjectRecord
import dev.hooky.android.storage.UploadCheckpointStore
import dev.hooky.android.source.SubtitleParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

data class HookSuggestion(
    val id: String,
    val title: String,
    val reason: String,
    val startMs: Long,
    val endMs: Long,
    val captions: List<CaptionCueUi> = emptyList(),
    val cropX: Float = 0.5f,
    val cropY: Float = 0.5f,
)

data class CaptionCueUi(val startMs: Long, val endMs: Long, val text: String)
enum class AnalyzeStage { UPLOADING, PROCESSING, ANALYZING, COMPLETE }
data class AnalyzeProgress(val stage: AnalyzeStage, val completedBytes: Long = 0, val totalBytes: Long = 0)

data class GeminiUploadCheckpoint(
    val uploadUrl: String,
    val acknowledgedBytes: Long,
    val contentLength: Long,
    val mimeType: String,
)

fun interface HookyAnalyzer {
    suspend fun analyze(
        source: ImportedSource,
        apiKey: String,
        topic: String,
        sourceCaptions: List<CaptionCueUi>,
        resumeCheckpoint: GeminiUploadCheckpoint?,
        cancellation: AtomicBoolean,
        onCheckpoint: (GeminiUploadCheckpoint?) -> Unit,
        onProgress: (AnalyzeProgress) -> Unit,
    ): List<HookSuggestion>
}

private enum class Destination(val title: String) { WORK("Work"), PROJECTS("Projects"), EXPORTS("Exports"), SETTINGS("Settings") }
private enum class WorkStage { ANALYZE, REVIEW, EDIT }

@Composable
fun HookyApp(
    repository: HookyRepository,
    analyzer: HookyAnalyzer? = null,
    domain: HookyDomain? = null,
) {
    HookyTheme {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val checkpointStore = remember { UploadCheckpointStore(context) }
        val projects by repository.observeProjects().collectAsState(initial = emptyList())
        var destination by rememberSaveable { mutableStateOf(Destination.WORK) }
        var workStage by rememberSaveable { mutableStateOf(WorkStage.ANALYZE) }
        var selectedProject by remember { mutableStateOf<ProjectRecord?>(null) }
        var source by remember { mutableStateOf<ImportedSource?>(null) }
        var hooks by remember { mutableStateOf<List<HookSuggestion>>(emptyList()) }
        var selectedId by remember { mutableStateOf<String?>(null) }
        var importError by remember { mutableStateOf<String?>(null) }
        var analysisError by remember { mutableStateOf<String?>(null) }
        var analysisWarning by remember { mutableStateOf<String?>(null) }
        var importing by remember { mutableStateOf(false) }
        var analyzing by remember { mutableStateOf(false) }
        var progress by remember { mutableStateOf<AnalyzeProgress?>(null) }
        var analysisJob by remember { mutableStateOf<Job?>(null) }
        var analysisCancellation by remember { mutableStateOf<AtomicBoolean?>(null) }
        var exportError by remember { mutableStateOf<String?>(null) }
        var notificationPermissionDenied by rememberSaveable { mutableStateOf(false) }
        var pendingExport by remember { mutableStateOf<Pair<ProjectRecord, List<MediaExportSpec>>?>(null) }
        var exportQueueing by remember { mutableStateOf(false) }
        var captionNotice by remember { mutableStateOf<String?>(null) }
        var captionImportProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var reanalysisTopic by remember { mutableStateOf<String?>(null) }
        var topicSaveJob by remember { mutableStateOf<Job?>(null) }

        fun persist(project: ProjectRecord, values: List<HookSuggestion> = hooks, preferredId: String? = selectedId) {
            val ordered = values.let { list ->
                val selected = list.firstOrNull { it.id == preferredId }
                if (selected == null) list else listOf(selected) + list.filterNot { it.id == preferredId }
            }
            val updated = project.copy(hooksJson = encodeSuggestions(ordered))
            selectedProject = updated
            scope.launch {
                try { repository.saveProject(updated) }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (_: Exception) { importError = "The draft could not be saved. Keep this project open and try saving again." }
            }
        }

        fun openProject(project: ProjectRecord) {
            topicSaveJob?.cancel()
            selectedProject?.let { previous -> scope.launch { repository.saveProject(previous) } }
            analysisCancellation?.set(true)
            analysisJob?.cancel()
            analyzing = false
            selectedProject = project
            source = project.sourceUri?.let { uri ->
                ImportedSource(
                    id = project.id,
                    title = project.sourceTitle ?: project.name,
                    localUri = Uri.parse(uri),
                    durationMs = project.durationMs,
                    width = project.sourceWidth,
                    height = project.sourceHeight,
                    sizeBytes = project.sourceSizeBytes,
                    mimeType = project.sourceMimeType,
                )
            }
            hooks = decodeSuggestions(project.hooksJson)
            selectedId = hooks.firstOrNull()?.id
            workStage = if (hooks.isEmpty()) WorkStage.ANALYZE else WorkStage.REVIEW
            destination = Destination.WORK
            importError = null
            analysisError = null
            captionNotice = null
        }

        fun persistTopic(topic: String) {
            val current = selectedProject ?: return
            val updated = current.copy(topic = topic)
            selectedProject = updated
            topicSaveJob?.cancel()
            topicSaveJob = scope.launch {
                delay(250)
                repository.saveProject(updated)
            }
        }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            topicSaveJob?.cancel()
            selectedProject?.let { previous -> scope.launch { repository.saveProject(previous) } }
            analysisCancellation?.set(true)
            analysisJob?.cancel()
            scope.launch {
                importing = true
                importError = null
                analysisError = null
                analysisCancellation?.set(true)
                analysisJob?.cancel()
                runCatching { SourceImporter.importLocal(context, uri) }
                    .onSuccess { imported ->
                        source = imported
                        hooks = emptyList()
                        selectedId = null
                        workStage = WorkStage.ANALYZE
                        val project = ProjectRecord(
                            id = imported.id,
                            name = imported.title,
                            sourceUri = imported.localUri.toString(),
                            sourceTitle = imported.title,
                            durationMs = imported.durationMs,
                            sourceMimeType = imported.mimeType,
                            sourceWidth = imported.width,
                            sourceHeight = imported.height,
                            sourceSizeBytes = imported.sizeBytes,
                            framing = "auto",
                        )
                        selectedProject = project
                        repository.saveProject(project)
                        checkpointStore.clear(imported.id)
                    }
                    .onFailure { importError = it.message ?: "Could not import that video." }
                importing = false
            }
        }

        val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val projectId = captionImportProjectId
            captionImportProjectId = null
            if (uri == null || projectId == null) return@rememberLauncherForActivityResult
            scope.launch {
                importing = true
                importError = null
                captionNotice = null
                try {
                    val project = selectedProject?.takeIf { it.id == projectId }
                        ?: repository.getProject(projectId)
                        ?: throw IllegalStateException("The project for these subtitles is no longer available.")
                    if (selectedProject == null) openProject(project)
                    val cues = withContext(Dispatchers.IO) {
                        SubtitleParser.parse(SubtitleImporter.read(context, uri), project.durationMs)
                            .map { CaptionCueUi(it.startMs, it.endMs, it.text) }
                    }
                    val latest = selectedProject?.takeIf { it.id == projectId } ?: return@launch
                    val bridge = domain ?: throw IllegalStateException("Caption validation is unavailable in this build.")
                    val updated = hooks.map { hook ->
                        hook.copy(captions = captionsInRange(cues, hook.startMs, hook.endMs)).also { clip ->
                            bridge.validateClip(clip, latest.durationMs)?.let { throw IllegalArgumentException(it) }
                        }
                    }
                    hooks = updated
                    persist(latest.copy(sourceCaptionsJson = encodeCues(cues)), updated)
                    captionNotice = "Imported ${cues.size} subtitles. Clip captions are ready to edit."
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    importError = error.message ?: "Subtitles could not be imported. Your saved captions are kept."
                } finally {
                    importing = false
                }
            }
        }

        fun importSubtitles() {
            captionImportProjectId = selectedProject?.id
            subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream"))
        }

        fun createExportSpec(project: ProjectRecord, hook: HookSuggestion): MediaExportSpec? {
            val bridge = domain
            when {
                bridge == null -> {
                    exportError = "Clip validation is unavailable in this build."
                    return null
                }
                else -> {
                    val validation = bridge.validateClip(hook, project.durationMs)
                    if (validation != null) {
                        exportError = validation
                        return null
                    }
                    val projectError = bridge.validateProject(project, listOf(hook))
                    if (projectError != null) {
                        exportError = projectError
                        return null
                    }
                    val uri = project.sourceUri?.let(Uri::parse)
                    if (uri == null) {
                        exportError = "This project no longer has its local source video."
                        return null
                    }
                    val captions = bridge.visibleCaptions(hook).map { ExportCaptionCue(it.startMs, it.endMs, it.text) }
                    return runCatching {
                        MediaExportSpec.fromClip(
                            sourceUri = uri,
                            startMs = hook.startMs,
                            endMs = hook.endMs,
                            framing = project.framing,
                            cropX = hook.cropX,
                            cropY = hook.cropY,
                            captionStyle = project.captionStyle,
                            captions = captions,
                        )
                    }.getOrElse {
                        exportError = it.message ?: "This clip cannot be exported yet."
                        null
                    }
                }
            }
        }

        fun enqueueExports(project: ProjectRecord, specs: List<MediaExportSpec>) {
            if (exportQueueing) return
            exportError = null
            exportQueueing = true
            scope.launch {
                try {
                    MediaExportWorker.enqueueBatch(context, repository, project, specs)
                    destination = Destination.EXPORTS
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    exportError = error.message ?: "Export could not be queued. Your project is still saved."
                } finally {
                    exportQueueing = false
                }
            }
        }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) notificationPermissionDenied = true
            val pending = pendingExport
            pendingExport = null
            pending?.let { (project, specs) -> enqueueExports(project, specs) }
        }

        fun startExports(project: ProjectRecord, clips: List<HookSuggestion>, draft: Boolean = false) {
            if (exportQueueing || pendingExport != null || clips.isEmpty()) return
            val specs = clips.map { hook -> (createExportSpec(project, hook) ?: return).copy(draft = draft) }
            exportError = null
            val permissionMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (permissionMissing && !notificationPermissionDenied) {
                pendingExport = project to specs
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                if (permissionMissing) notificationPermissionDenied = true
                enqueueExports(project, specs)
            }
        }

        fun startAnalysis(topic: String) {
            if (analyzing || importing || exportQueueing) return
            val current = source
            val bridge = analyzer
            val key = runCatching { ApiKeyStore(context).get().orEmpty() }
                .getOrElse {
                    analysisError = "The saved provider key could not be read. Save it again in Settings."
                    ""
                }
            when {
                current == null -> analysisError = "Import a video first."
                key.isBlank() -> analysisError = "Add your provider API key in Settings before analyzing."
                bridge == null -> analysisError = "Video analysis is unavailable in this build."
                else -> {
                    val updatedProject = (selectedProject ?: return).copy(topic = topic.trim())
                    selectedProject = updatedProject
                    scope.launch { repository.saveProject(updatedProject) }
                    topicSaveJob?.cancel()
                    analysisCancellation?.set(true)
                    analysisJob?.cancel()
                    val cancellation = AtomicBoolean(false)
                    analysisCancellation = cancellation
                    analysisJob = scope.launch {
                        analyzing = true
                        analysisError = null
                        analysisWarning = null
                        progress = AnalyzeProgress(AnalyzeStage.UPLOADING)
                        try {
                            val saved = checkpointStore.read(
                                current.id,
                                current.localUri.toString(),
                                current.sizeBytes,
                                current.mimeType,
                            )
                            val resumeCheckpoint = decodeCheckpoint(saved, current)
                            if (saved != null && resumeCheckpoint == null) checkpointStore.clear(current.id)
                            val sourceCues = decodeCues(updatedProject.sourceCaptionsJson)
                            val values = bridge.analyze(
                                current,
                                key,
                                topic.trim(),
                                sourceCues,
                                resumeCheckpoint,
                                cancellation,
                                { checkpoint ->
                                    runCatching {
                                        if (checkpoint == null) {
                                            checkpointStore.clear(current.id)
                                        } else {
                                            val encoded = encodeCheckpoint(checkpoint)
                                            if (decodeCheckpoint(encoded, current) == null) {
                                                checkpointStore.clear(current.id)
                                            } else {
                                                checkpointStore.write(
                                                    current.id,
                                                    current.localUri.toString(),
                                                    current.sizeBytes,
                                                    current.mimeType,
                                                    encoded,
                                                )
                                            }
                                        }
                                    }.onFailure {
                                        scope.launch(Dispatchers.Main.immediate) {
                                            analysisWarning = "Hooky could not save the upload resume point. A retry may need to upload the video again."
                                        }
                                    }
                                },
                            ) { update ->
                                scope.launch(Dispatchers.Main.immediate) { progress = update }
                            }
                            currentCoroutineContext().ensureActive()
                            checkpointStore.clear(current.id)
                            val analyzed = if (sourceCues.isEmpty()) values else values.map { hook ->
                                hook.copy(captions = captionsInRange(sourceCues, hook.startMs, hook.endMs))
                            }
                            analyzed.forEach { hook ->
                                domain?.validateClip(hook, updatedProject.durationMs)?.let { throw IllegalArgumentException(it) }
                            }
                            hooks = analyzed
                            selectedId = analyzed.firstOrNull()?.id
                            workStage = if (values.isEmpty()) WorkStage.ANALYZE else WorkStage.REVIEW
                            progress = AnalyzeProgress(AnalyzeStage.COMPLETE, 1, 1)
                            persist(updatedProject, hooks, selectedId)
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            if (!cancellation.get()) {
                                analysisError = error.message ?: "Analysis failed. Your video and topic are saved; you can retry."
                            }
                        } finally {
                            analyzing = false
                            if (analysisCancellation === cancellation) analysisCancellation = null
                        }
                    }
                }
            }
        }

        fun addManualClip() {
            val project = selectedProject ?: return
            val clip = HookSuggestion(
                id = UUID.randomUUID().toString(), title = "Clip ${hooks.size + 1}",
                reason = "Manual clip", startMs = 0L, endMs = minOf(30_000L, project.durationMs),
                captions = captionsInRange(decodeCues(project.sourceCaptionsJson), 0L, minOf(30_000L, project.durationMs)),
            )
            val validation = domain?.validateClip(clip, project.durationMs)
            if (domain == null || validation != null) {
                importError = validation ?: "Clip editing is unavailable in this build."
                return
            }
            hooks = hooks + clip
            selectedId = clip.id
            persist(project)
            workStage = WorkStage.EDIT
        }

        if (reanalysisTopic != null) {
            AlertDialog(
                onDismissRequest = { reanalysisTopic = null },
                title = { Text("Replace the current hooks?") },
                text = { Text("A successful analysis will replace this project's clips and their edits. Existing exported videos are kept.") },
                confirmButton = { TextButton({
                    val topic = reanalysisTopic ?: return@TextButton
                    reanalysisTopic = null
                    startAnalysis(topic)
                }) { Text("Analyze again") } },
                dismissButton = { TextButton({ reanalysisTopic = null }) { Text("Keep edits") } },
            )
        }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (destination) {
                        Destination.WORK -> WorkScreen(
                            projects = projects,
                            source = source,
                            project = selectedProject,
                            importError = importError,
                            analysisError = analysisError,
                            analysisWarning = analysisWarning,
                            exportError = exportError,
                            importing = importing,
                            analyzing = analyzing,
                            busy = analyzing || importing || exportQueueing,
                            captionNotice = captionNotice,
                            progress = progress,
                            hooks = hooks,
                            selectedId = selectedId,
                            stage = workStage,
                            analyzerAvailable = analyzer != null,
                            domainAvailable = domain != null,
                            onImport = { picker.launch(arrayOf("video/*")) },
                            onImportCaptions = ::importSubtitles,
                            onCreateClip = ::addManualClip,
                            onDeleteClip = { id ->
                                hooks = hooks.filterNot { it.id == id }
                                if (selectedId == id) selectedId = hooks.firstOrNull()?.id
                                selectedProject?.let { persist(it) }
                            },
                            onBatchExport = { clips -> selectedProject?.let { startExports(it, clips) } },
                            onDraftExport = { project, clip ->
                                persist(project, hooks.map { if (it.id == clip.id) clip else it }, clip.id)
                                startExports(project, listOf(clip), draft = true)
                            },
                            onOpenProject = ::openProject,
                            onAnalyze = { topic ->
                                if (hooks.isEmpty()) startAnalysis(topic) else reanalysisTopic = topic
                            },
                            onTopicChanged = ::persistTopic,
                            onCancelAnalysis = {
                                analysisCancellation?.set(true)
                                analysisJob?.cancel()
                                analyzing = false
                            },
                            onSelectHook = { id -> selectedId = id; selectedProject?.let { persist(it, hooks, id) } },
                            onShowAnalyze = { workStage = WorkStage.ANALYZE },
                            onEditSelected = { workStage = WorkStage.EDIT },
                            onBackToReview = { workStage = WorkStage.REVIEW },
                            domain = domain,
                            onUpdateHook = { updated ->
                                hooks = hooks.map { if (it.id == updated.id) updated else it }
                                selectedProject?.let { persist(it, hooks, selectedId) }
                            },
                            onSaveProject = { project, updatedHooks -> persist(project, updatedHooks, selectedId) },
                            onExport = { project, hook ->
                                val updatedHooks = hooks.map { if (it.id == hook.id) hook else it }
                                persist(project, updatedHooks, hook.id)
                                startExports(project, listOf(hook))
                            },
                        )
                        Destination.PROJECTS -> ProjectsScreen(projects, ::openProject, { project -> scope.launch { repository.deleteProject(project.id) } })
                        Destination.EXPORTS -> ExportsScreen(
                            projects = projects,
                            repository = repository,
                            error = exportError,
                            notificationMessage = if (notificationPermissionDenied) "Notifications are off. Export progress is still available here; change notification access in Android Settings if you want background alerts." else null,
                            onClearError = { exportError = null },
                            onCancel = { jobId -> scope.launch { MediaExportWorker.cancel(context, jobId) } },
                            onRetry = { project, job ->
                                scope.launch {
                                    runCatching { MediaExportWorker.retry(context, repository, project, job) }
                                        .onFailure { exportError = it.message ?: "This export could not be retried. Its original settings are still saved." }
                                }
                            },
                            onPlay = { uri ->
                                runCatching { context.startActivity(MediaExportWorker.viewIntent(uri)) }
                                    .onFailure { exportError = "No video player could open this cut. You can still share the saved MP4." }
                            },
                            onShare = { uri ->
                                runCatching {
                                    context.startActivity(Intent.createChooser(MediaExportWorker.shareIntent(context, uri), "Share Hooky clip"))
                                }.onFailure { exportError = "Android could not open the share sheet. The saved video is still available in Movies/Hooky." }
                            },
                        )
                        Destination.SETTINGS -> SettingsScreen()
                    }
                }
                NavigationBar(Modifier.navigationBarsPadding(), containerColor = MaterialTheme.colorScheme.surface) {
                    Destination.values().forEach { item ->
                        NavigationBarItem(
                            selected = destination == item,
                            onClick = { destination = item },
                            icon = { Text(item.title.take(1), fontWeight = FontWeight.Bold) },
                            label = { Text(item.title) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkScreen(
    projects: List<ProjectRecord>, source: ImportedSource?, project: ProjectRecord?, importError: String?, analysisError: String?,
    analysisWarning: String?,
    exportError: String?, importing: Boolean, analyzing: Boolean, progress: AnalyzeProgress?, hooks: List<HookSuggestion>,
    selectedId: String?, stage: WorkStage, analyzerAvailable: Boolean, domainAvailable: Boolean,
    busy: Boolean, captionNotice: String?, onImportCaptions: () -> Unit, onCreateClip: () -> Unit,
    onDeleteClip: (String) -> Unit, onBatchExport: (List<HookSuggestion>) -> Unit,
    onDraftExport: (ProjectRecord, HookSuggestion) -> Unit,
    onImport: () -> Unit, onOpenProject: (ProjectRecord) -> Unit, onAnalyze: (String) -> Unit,
    onTopicChanged: (String) -> Unit,
    onCancelAnalysis: () -> Unit, onSelectHook: (String) -> Unit, onShowAnalyze: () -> Unit,
    onEditSelected: () -> Unit, onBackToReview: () -> Unit,
    domain: HookyDomain?, onUpdateHook: (HookSuggestion) -> Unit, onSaveProject: (ProjectRecord, List<HookSuggestion>) -> Unit,
    onExport: (ProjectRecord, HookSuggestion) -> Unit,
) {
    if (source == null || project == null) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 34.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item {
                Text("Make the moment stick.", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Find a hook, shape a vertical clip, and export it from your phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("New project", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("Choose a local video. Hooky keeps its Android file permission and reads it in small chunks.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onImport, enabled = !importing, modifier = Modifier.fillMaxWidth()) { Text(if (importing) "Checking video…" else "Import a video") }
                        if (importError != null) Text(importError, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (projects.isNotEmpty()) {
                item { Text("Continue a project", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                items(projects.take(6), key = { it.id }) { ProjectRow(it, onOpenProject) }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onImport, enabled = !busy) { Text("New video") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            WorkStage.values().forEachIndexed { index, item ->
                val active = stage == item
                TextButton(onClick = {
                    if (item == WorkStage.ANALYZE || hooks.isNotEmpty()) {
                        when {
                            item == WorkStage.ANALYZE -> onShowAnalyze()
                            item == WorkStage.EDIT && selectedId != null -> onEditSelected()
                            item != WorkStage.EDIT -> onBackToReview()
                        }
                    }
                }, enabled = item == WorkStage.ANALYZE || hooks.isNotEmpty()) {
                    Text("${index + 1}  ${item.label()}", fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (importError != null) Text(importError, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp))
        if (captionNotice != null) Text(captionNotice, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 20.dp))
        when (stage) {
            WorkStage.ANALYZE -> AnalyzeFlow(source, project, analysisError, analyzing, progress, analyzerAvailable,
                analysisWarning, onAnalyze, onTopicChanged, onCancelAnalysis, busy, onCreateClip, onImportCaptions)
            WorkStage.REVIEW -> ClipReview(source, project, hooks, selectedId, analysisError ?: exportError, busy,
                onSelectHook, onEditSelected, { onAnalyze(project.topic) }, onCreateClip, onDeleteClip,
                onImportCaptions, onBatchExport, { clip -> onDraftExport(project, clip) })
            WorkStage.EDIT -> {
                val selected = hooks.firstOrNull { it.id == selectedId }
                if (selected == null) EmptyState("Choose a hook first", "Return to Review and select one of the suggested clips.")
                else ClipEditor(project, source, selected, domain, domainAvailable, exportError, onBackToReview,
                    onUpdateHook, onExport,
                    onSave = { updatedProject, updatedHook ->
                        onSaveProject(updatedProject, hooks.map { if (it.id == updatedHook.id) updatedHook else it })
                    }, onDraftExport = onDraftExport)
            }
        }
    }
}

private fun WorkStage.label() = when (this) { WorkStage.ANALYZE -> "Analyze"; WorkStage.REVIEW -> "Review"; WorkStage.EDIT -> "Edit" }

@Composable
private fun AnalyzeFlow(
    source: ImportedSource, project: ProjectRecord, analysisError: String?, analyzing: Boolean,
    progress: AnalyzeProgress?, analyzerAvailable: Boolean, analysisWarning: String?,
    onAnalyze: (String) -> Unit, onTopicChanged: (String) -> Unit, onCancel: () -> Unit,
    busy: Boolean, onCreateClip: () -> Unit, onImportCaptions: () -> Unit,
) {
    var topic by remember(project.id) { mutableStateOf(project.topic) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("Analyze this video", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(source.title, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        item { VideoPreview(source.localUri, Modifier.fillMaxWidth().height(270.dp), endMs = source.durationMs) }
        item {
            Text("${source.width}×${source.height} · ${source.mimeType} · ${formatDuration(source.durationMs)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            OutlinedTextField(topic, { topic = it; onTopicChanged(it) }, label = { Text("What should Hooky look for?") },
                supportingText = { Text("Optional. Add a topic, audience, or moment to guide the analysis.") }, modifier = Modifier.fillMaxWidth())
        }
        item {
            Button({ onAnalyze(topic) }, enabled = !analyzing && analyzerAvailable, modifier = Modifier.fillMaxWidth()) {
                Text(if (analyzing) "Analyzing…" else if (analysisError != null) "Retry analysis" else "Find hooks")
            }
            if (!analyzerAvailable) Text("Video analysis is unavailable in this build.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            if (analysisError != null) Text(analysisError, color = MaterialTheme.colorScheme.error)
            if (analysisWarning != null) Text(analysisWarning, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            if (analyzing) TextButton(onCancel) { Text("Cancel analysis") }
        }
        if (analyzing && progress != null) item { ProgressCard(progress) }
        item {
            OutlinedButton(onImportCaptions, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Import subtitles (.srt / .vtt)") }
            TextButton(onCreateClip, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Create a clip manually") }
            Text("Start editing with or without AI. Imported subtitle times follow the original video.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ProgressCard(progress: AnalyzeProgress) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (progress.stage == AnalyzeStage.PROCESSING || progress.stage == AnalyzeStage.ANALYZING) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                }
                Text(progress.stage.label(), fontWeight = FontWeight.SemiBold)
            }
            if (progress.totalBytes > 0) {
                val fraction = (progress.completedBytes.toFloat() / progress.totalBytes).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Text("${formatBytes(progress.completedBytes)} of ${formatBytes(progress.totalBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            } else if (progress.stage == AnalyzeStage.UPLOADING) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

private fun AnalyzeStage.label() = when (this) {
    AnalyzeStage.UPLOADING -> "Uploading the source"
    AnalyzeStage.PROCESSING -> "Preparing the video"
    AnalyzeStage.ANALYZING -> "Finding strong moments"
    AnalyzeStage.COMPLETE -> "Analysis complete"
}

@Composable
private fun ProjectsScreen(projects: List<ProjectRecord>, onOpen: (ProjectRecord) -> Unit, onDelete: (ProjectRecord) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 28.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Projects", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Text("Your drafts stay on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (projects.isEmpty()) item { EmptyState("No projects yet", "Import a video from Work to create your first draft.") }
        items(projects, key = { it.id }) { project -> ProjectRow(project, onOpen, onDelete) }
    }
}

@Composable
private fun ProjectRow(project: ProjectRecord, onOpen: (ProjectRecord) -> Unit, onDelete: ((ProjectRecord) -> Unit)? = null) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(project.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (project.topic.isBlank()) "No topic yet" else project.topic, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            TextButton({ onOpen(project) }) { Text("Open") }
            if (onDelete != null) TextButton({ onDelete(project) }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun ExportsScreen(
    projects: List<ProjectRecord>, repository: HookyRepository, error: String?, notificationMessage: String?, onClearError: () -> Unit,
    onCancel: (String) -> Unit, onRetry: (ProjectRecord, JobRecord) -> Unit, onShare: (Uri) -> Unit, onPlay: (Uri) -> Unit,
) {
    val allJobs by repository.observeAllJobs().collectAsState(initial = emptyList())
    val projectsById = projects.associateBy(ProjectRecord::id)
    val jobs = allJobs.mapNotNull { job -> projectsById[job.projectId]?.let { it to job } }
        .sortedByDescending { it.second.createdAt }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 28.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Exports", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Completed videos are saved to Movies/Hooky and can be shared from here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (notificationMessage != null) Text(notificationMessage, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            if (error != null) { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClearError) { Text("Dismiss") } }
        }
        if (jobs.isEmpty()) item { EmptyState("Nothing exported yet", "Open a project in Work, choose a hook, and export a clip.") }
        items(jobs, key = { it.second.id }) { (project, job) ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(project.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(job.message ?: job.status.replaceFirstChar(Char::uppercase), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                        Text("${(job.progress * 100).toInt()}%", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    if (job.status == "running" || job.status == "queued" || job.status == "retrying") {
                        LinearProgressIndicator(progress = { job.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (job.status) {
                            "queued", "running", "retrying" -> OutlinedButton({ onCancel(job.id) }) { Text("Cancel") }
                            "failed", "cancelled" -> {
                                Button({ onRetry(project, job) }, enabled = job.requestJson != null) { Text("Retry") }
                                if (job.requestJson == null) Text("Original export settings are unavailable for this job.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            }
                            "completed" -> {
                                val output = runCatching { JSONArray(job.outputFilesJson).optString(0).takeIf(String::isNotBlank)?.let(Uri::parse) }.getOrNull()
                                if (output != null) {
                                    Button({ onPlay(output) }) { Text("Play") }
                                    OutlinedButton({ onShare(output) }) { Text("Share") }
                                }
                                Text("Saved to device", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterVertically))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen() {
    val context = LocalContext.current
    val keyStore = remember { ApiKeyStore(context) }
    var apiKey by remember { mutableStateOf(runCatching { keyStore.get().orEmpty() }.getOrDefault("")) }
    var saved by remember { mutableStateOf(false) }
    var keyError by remember { mutableStateOf<String?>(null) }
    val analysisSettings = remember { AnalysisSettings(context) }
    var model by remember { mutableStateOf(analysisSettings.getModel()) }
    var modelSaved by remember { mutableStateOf(false) }
    var modelError by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 28.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Your provider key stays encrypted with Android Keystore.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            OutlinedTextField(apiKey, { apiKey = it; saved = false; keyError = null }, label = { Text("Gemini API key") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Button({ runCatching { keyStore.set(apiKey.trim()) }.onSuccess { saved = true }.onFailure { keyError = "The key could not be saved. Try again." } }, Modifier.fillMaxWidth()) {
                Text(if (saved) "Saved securely" else "Save Gemini key")
            }
            if (keyError != null) Text(keyError!!, color = MaterialTheme.colorScheme.error)
            Text("Hooky sends the selected video to Gemini for analysis. The key is never included in the app.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        item {
            OutlinedTextField(model, { model = it; modelSaved = false; modelError = null },
                label = { Text("Gemini model") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Choose a video-capable model available to your API key. You can change it if a model is busy.") })
            Row {
                TextButton({ model = "gemini-3.8-flash"; modelSaved = false }) { Text("3.8 Flash") }
                TextButton({ model = "gemini-3.7-flash"; modelSaved = false }) { Text("3.7 Flash") }
            }
            Button({ runCatching { analysisSettings.setModel(model) }
                .onSuccess { model = analysisSettings.getModel(); modelSaved = true; modelError = null }
                .onFailure { modelError = it.message ?: "The model could not be saved." } }, modifier = Modifier.fillMaxWidth()) {
                Text(if (modelSaved) "Model saved" else "Save model")
            }
            if (modelError != null) Text(modelError!!, color = MaterialTheme.colorScheme.error)
        }
        item { FeatureUnavailableCard("YouTube downloads", "Not available yet on Android.", "Import a video stored on your device instead.") }
        item { FeatureUnavailableCard("Instagram publishing", "Not available yet on Android.", "Export the MP4 and share it from your device.") }
    }
}

@Composable
private fun FeatureUnavailableCard(title: String, state: String, action: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(state, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(action, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@Composable
private fun VideoPreview(uri: Uri, modifier: Modifier = Modifier, startMs: Long = 0L, endMs: Long = 0L, loopRange: Boolean = false) {
    val context = LocalContext.current
    val player = remember(uri) { ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(uri)); prepare(); playWhenReady = false } }
    var playing by remember(player) { mutableStateOf(false) }
    LaunchedEffect(player, startMs, endMs, loopRange) {
        if (startMs > 0) player.seekTo(startMs)
        while (true) {
            if (loopRange && player.isPlaying && endMs > startMs && player.currentPosition >= endMs) player.seekTo(startMs)
            playing = player.isPlaying
            delay(150)
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    Column(modifier) {
        AndroidView(modifier = Modifier.weight(1f).fillMaxWidth().background(Color.Black, RoundedCornerShape(20.dp)),
            factory = { viewContext -> PlayerView(viewContext).also { it.player = player } }, update = { it.player = player })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                if (loopRange && (player.currentPosition < startMs || player.currentPosition >= endMs)) player.seekTo(startMs)
                if (player.isPlaying) player.pause() else player.play()
                playing = player.isPlaying
            }) { Text(if (playing) "Pause preview" else "Play preview") }
            Spacer(Modifier.weight(1f))
            Text(if (loopRange) "Selected range" else "Source preview", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@Composable
private fun EmptyState(title: String, message: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun encodeSuggestions(hooks: List<HookSuggestion>): String = JSONArray().apply {
    hooks.forEach { hook ->
        put(JSONObject().apply {
            put("id", hook.id); put("title", hook.title); put("reason", hook.reason)
            put("startMs", hook.startMs); put("endMs", hook.endMs); put("cropX", hook.cropX); put("cropY", hook.cropY)
            put("captions", JSONArray().apply { hook.captions.forEach { cue -> put(JSONObject().apply { put("startMs", cue.startMs); put("endMs", cue.endMs); put("text", cue.text) }) } })
        })
    }
}.toString()

private fun decodeSuggestions(json: String): List<HookSuggestion> = runCatching {
    val values = JSONArray(json)
    (0 until values.length()).map { index ->
        val value = values.getJSONObject(index)
        val captions = value.optJSONArray("captions") ?: JSONArray()
        HookSuggestion(
            id = value.optString("id").takeIf(String::isNotBlank) ?: "hook-${index + 1}",
            title = value.optString("title"), reason = value.optString("reason"),
            startMs = value.optLong("startMs"), endMs = value.optLong("endMs"),
            captions = (0 until captions.length()).map { i -> captions.getJSONObject(i).let { CaptionCueUi(it.optLong("startMs"), it.optLong("endMs"), it.optString("text")) } },
            cropX = value.optDouble("cropX", 0.5).toFloat(), cropY = value.optDouble("cropY", 0.5).toFloat(),
        )
    }
}.getOrDefault(emptyList())

private fun encodeCheckpoint(checkpoint: GeminiUploadCheckpoint): String = JSONObject().apply {
    put("uploadUrl", checkpoint.uploadUrl)
    put("acknowledgedBytes", checkpoint.acknowledgedBytes)
    put("contentLength", checkpoint.contentLength)
    put("mimeType", checkpoint.mimeType)
}.toString()

private fun decodeCheckpoint(json: String?, source: ImportedSource): GeminiUploadCheckpoint? {
    if (json.isNullOrBlank()) return null
    val value = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val uploadUrl = value.optString("uploadUrl")
    val acknowledgedBytes = value.optLong("acknowledgedBytes", -1L)
    val contentLength = value.optLong("contentLength", -1L)
    val mimeType = value.optString("mimeType")
    if (Uri.parse(uploadUrl).scheme != "https" || acknowledgedBytes !in 0..contentLength || contentLength <= 0) return null
    if (mimeType.isBlank() || !mimeType.equals(source.mimeType, ignoreCase = true)) return null
    if (source.sizeBytes != null && source.sizeBytes != contentLength) return null
    return GeminiUploadCheckpoint(uploadUrl, acknowledgedBytes, contentLength, mimeType)
}

private fun formatDuration(durationMs: Long): String {
    val seconds = (durationMs.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun formatDuration(durationMs: Float): String = formatDuration(durationMs.toLong())
private fun formatBytes(bytes: Long): String = if (bytes < 1_000_000) "${bytes / 1_000} KB" else "${bytes / 1_000_000} MB"

private fun encodeCues(cues: List<CaptionCueUi>): String = JSONArray().apply {
    cues.forEach { cue -> put(JSONObject().apply {
        put("startMs", cue.startMs); put("endMs", cue.endMs); put("text", cue.text)
    }) }
}.toString()

private fun decodeCues(json: String): List<CaptionCueUi> = runCatching {
    val values = JSONArray(json)
    (0 until values.length()).map { index -> values.getJSONObject(index).let {
        CaptionCueUi(it.getLong("startMs"), it.getLong("endMs"), it.getString("text"))
    } }
}.getOrDefault(emptyList())
