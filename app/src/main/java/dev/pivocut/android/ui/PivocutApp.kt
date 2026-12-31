package dev.pivocut.android.ui

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pivocut.android.media.MediaExportSpec
import dev.pivocut.android.media.MediaExportWorker
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.source.SubtitleImporter
import dev.pivocut.android.source.SourceImporter
import dev.pivocut.android.storage.AnalysisSettings
import dev.pivocut.android.storage.ApiKeyStore
import dev.pivocut.android.integration.EnglishModel
import dev.pivocut.android.storage.PivocutRepository
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.source.SubtitleParser
import dev.pivocut.android.integration.MakeClipsWorker
import dev.pivocut.android.integration.sourceIdentity
import dev.pivocut.android.storage.JobRecovery
import dev.pivocut.android.storage.active
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import dev.pivocut.android.media.SubtitleLayout
import dev.pivocut.android.media.CaptionWord
import dev.pivocut.android.media.readCaptionWordIndices
import dev.pivocut.android.media.readCaptionWords
import dev.pivocut.android.media.toWordsJson
import dev.pivocut.android.media.ClipEffects
import dev.pivocut.android.media.putEditorSettings
import dev.pivocut.android.media.readSubtitleLayout
import dev.pivocut.android.media.readClipEffects

data class HookSuggestion(
    val id: String,
    val title: String,
    val reason: String,
    val startMs: Long,
    val endMs: Long,
    val captions: List<CaptionCueUi> = emptyList(),
    val cropX: Float = 0.5f,
    val cropY: Float = 0.5f,
    val cover: CoverDesign? = null,
    val subtitleLayout: SubtitleLayout? = null,
    val effects: ClipEffects = ClipEffects(),
)

data class CaptionCueUi(
    val startMs: Long, val endMs: Long, val text: String,
    val words: List<CaptionWord> = emptyList(), val wordIndices: List<Int> = emptyList(),
)

private enum class Destination(val title: String) { WORK("Studio"), PROJECTS("Projects"), EXPORTS("Exports"), SETTINGS("Settings") }
private enum class WorkStage { ANALYZE, REVIEW, EDIT }

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun PivocutApp(repository: PivocutRepository) {
    val context = LocalContext.current
    val appearancePreferences = remember { context.getSharedPreferences("hooky_appearance", android.content.Context.MODE_PRIVATE) }
    var appearance by rememberSaveable { mutableStateOf(appearancePreferences.getString("mode", "dark") ?: "dark") }
    var destination by rememberSaveable { mutableStateOf(Destination.WORK) }
    var workStage by rememberSaveable { mutableStateOf(WorkStage.ANALYZE) }
    val editing = destination == Destination.WORK && workStage != WorkStage.ANALYZE
    PivocutTheme(if (editing) "dark" else appearance) {
        val scope = rememberCoroutineScope()
        val saveCover = rememberCoverExport()
        val saveCaptions = rememberCaptionExport()
        val projects by remember(repository) { repository.observeProjects() }.collectAsState(initial = emptyList())
        val allJobs by remember(repository) { repository.observeAllJobs() }.collectAsState(initial = emptyList())
        var selectedProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var selectedProject by remember { mutableStateOf<ProjectRecord?>(null) }
        var source by remember { mutableStateOf<ImportedSource?>(null) }
        var hooks by remember { mutableStateOf<List<HookSuggestion>>(emptyList()) }
        var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
        var importError by remember { mutableStateOf<String?>(null) }
        var analysisError by remember { mutableStateOf<String?>(null) }
        var importing by remember { mutableStateOf(false) }
        var submitting by remember { mutableStateOf(false) }
        var analysisJob by remember { mutableStateOf<Job?>(null) }
        var exportError by remember { mutableStateOf<String?>(null) }
        var notificationPermissionDenied by rememberSaveable { mutableStateOf(false) }

        var exportQueueing by remember { mutableStateOf(false) }
        var captionNotice by remember { mutableStateOf<String?>(null) }
        var captionImportProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var reanalysisTopic by remember { mutableStateOf<String?>(null) }
        var topicSaveJob by remember { mutableStateOf<Job?>(null) }
        val studioJob = allJobs.firstOrNull { it.kind == "studio" && it.projectId == selectedProjectId }
        val studioBusy = studioJob?.active == true
        val analyzing = submitting || studioBusy
        var completedStudioId by rememberSaveable { mutableStateOf<String?>(null) }

        var restoreQueue by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(allJobs) {
            if (restoreQueue && allJobs.isNotEmpty()) {
                restoreQueue = false
                if (selectedProjectId == null && destination == Destination.WORK) {
                    val running = allJobs.firstOrNull { it.status == "running" } ?: allJobs.firstOrNull { it.active }
                    selectedProjectId = running?.projectId
                    if (running?.kind == "export" && allJobs.none { running.id in it.exportIds() }) {
                        destination = Destination.EXPORTS
                    }
                }
            }
        }

        val saved = projects.firstOrNull { it.id == selectedProjectId }
        LaunchedEffect(studioJob?.status, studioJob?.id, saved) {
            if (saved != null && studioJob != null) {
                selectedProject = saved
                source = saved.sourceUri?.let { ImportedSource(saved.id, saved.sourceTitle ?: saved.name, Uri.parse(it), saved.durationMs,
                    saved.sourceWidth, saved.sourceHeight, saved.sourceSizeBytes, saved.sourceMimeType) }
                val values = decodeSuggestions(saved.hooksJson)
                if (values != hooks) {
                    // A saved draft puts the selection first. Keep the review sequence stable while browsing.
                    val positions = hooks.mapIndexed { i, clip -> clip.id to i }.toMap()
                    hooks = values.sortedBy { positions[it.id] ?: Int.MAX_VALUE }
                    if (values.none { it.id == selectedId }) selectedId = values.firstOrNull()?.id
                }
                if (studioJob.status == "failed") analysisError = studioJob.message
                else if (studioJob.active) analysisError = null
                if (studioJob.status == "completed" && values.isNotEmpty() && completedStudioId != studioJob.id) {
                    completedStudioId = studioJob.id
                    workStage = WorkStage.REVIEW
                }
            }
        }

        fun persist(project: ProjectRecord, values: List<HookSuggestion> = hooks, preferredId: String? = selectedId, replaceCaptions: Boolean = false) {
            val ordered = values.let { list ->
                val selected = list.firstOrNull { it.id == preferredId }
                if (selected == null) list else listOf(selected) + list.filterNot { it.id == preferredId }
            }
            val updated = project.copy(hooksJson = encodeSuggestions(ordered))
            hooks = values
            selectedProjectId = updated.id
            selectedProject = updated
            scope.launch {
                try {
                    repository.updateProject(updated.id) { latest ->
                        latest.mergeDraft(updated, replaceCaptions)
                    } ?: error("This project is no longer available.")
                }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (_: Exception) { importError = "The draft could not be saved. Keep this project open and try saving again." }
            }
        }

        fun openProject(project: ProjectRecord) {
            topicSaveJob?.cancel()
            analysisJob?.cancel()
            submitting = false
            selectedProjectId = project.id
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

        var relinkProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var needsRelink by remember(selectedProjectId) { mutableStateOf(false) }
        var resumed by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }
        LaunchedEffect(selectedProjectId, selectedProject?.sourceUri, resumed) {
            val id = selectedProjectId
            if (id != null && selectedProject == null) {
                val restored = repository.getProject(id)
                if (restored != null && selectedProject == null && selectedProjectId == id) {
                    val page = destination
                    val stage = workStage
                    val clipId = selectedId
                    openProject(restored)
                    if (hooks.any { it.id == clipId }) selectedId = clipId
                    destination = page
                    if (hooks.isNotEmpty()) workStage = stage
                }
            }
            val uri = selectedProject?.sourceUri?.takeIf { it.startsWith("content://") }
            needsRelink = uri != null && withContext(Dispatchers.IO) {
                try { context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { false } ?: true }
                catch (_: Exception) { true }
            }
        }
        val inExports = destination == Destination.EXPORTS
        LaunchedEffect(selectedProjectId, inExports, resumed) {
            if (resumed > 0 && (selectedProjectId != null || inExports)) {
                try { JobRecovery.refresh(context, repository, if (inExports) null else selectedProjectId) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { exportError = "Could not check the queue. Reopen Exports to try again." }
            }
        }

        fun persistTopic(topic: String) {
            val current = selectedProject ?: return
            val updated = current.copy(topic = topic)
            selectedProject = updated
            topicSaveJob?.cancel()
            topicSaveJob = scope.launch {
                delay(250)
                try { repository.updateProject(updated.id) { it.copy(topic = topic) } }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { importError = "Could not save the focus. Check storage and try again." }
            }
        }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val relinkId = relinkProjectId
            relinkProjectId = null
            if (uri == null) return@rememberLauncherForActivityResult
            topicSaveJob?.cancel()
            analysisJob?.cancel()
            scope.launch {
                importing = true
                importError = null
                analysisError = null
                try {
                    if (relinkId != null) {
                        val imported = SourceImporter.inspectLocal(context, uri)
                        val identity = sourceIdentity(context, imported)
                        val restored = withContext(Dispatchers.IO) {
                            repository.updateProject(relinkId) { saved ->
                                saved.relink(uri.toString(), identity, imported.durationMs, imported.sizeBytes) {
                                    SourceImporter.retainReadPermission(context.contentResolver, uri)
                                }
                            }
                        } ?: error("This project is no longer available.")
                        openProject(restored)
                        needsRelink = false
                        captionNotice = "Access restored. Retry any unfinished clips in Exports."
                        return@launch
                    }
                    val imported = SourceImporter.importLocal(context, uri)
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
                        captionStyle = "clean",
                    )
                    selectedProject = project
                    selectedProjectId = project.id
                    repository.saveProject(project)
                    MakeClipsWorker.enqueue(context, repository, project)
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { importError = error.message ?: "Could not import that video." }
                finally { importing = false }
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
                    val updated = hooks.map { hook ->
                        hook.withSourceCaptions(cues, latest.sourceUri).also { clip ->
                            PivocutDomain.validateClip(clip, latest.durationMs, latest.sourceUri)?.let { throw IllegalArgumentException(it) }
                        }
                    }
                    hooks = updated
                    persist(latest.copy(sourceCaptionsJson = encodeCues(cues), captionKey = null), updated, replaceCaptions = true)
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
            val validation = PivocutDomain.validateProject(project, listOf(hook))
            if (validation != null) {
                exportError = validation
                return null
            }
            return runCatching { PivocutDomain.exportSpec(project, hook) }.getOrElse {
                exportError = it.message ?: "This clip cannot be exported yet."
                null
            }
        }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationPermissionDenied = !granted
        }

        fun startExports(project: ProjectRecord, clips: List<HookSuggestion>, draft: Boolean = false) {
            if (exportQueueing || clips.isEmpty()) return
            val specs = clips.map { hook -> (createExportSpec(project, hook) ?: return).copy(draft = draft) }
            exportError = null
            exportQueueing = true
            scope.launch {
                try {
                    MediaExportWorker.enqueueBatch(context, repository, project, specs)
                    destination = Destination.EXPORTS
                    if (!notificationPermissionDenied && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    exportError = error.message ?: "Export could not be queued. Your project is still saved."
                } finally {
                    exportQueueing = false
                }
            }
        }

        fun startAnalysis(topic: String) {
            if (analyzing || importing || exportQueueing) return
            val current = source
            when {
                current == null -> analysisError = "Import a video first."
                else -> {
                    val updatedProject = (selectedProject ?: return).copy(topic = topic.trim())
                    selectedProject = updatedProject
                    topicSaveJob?.cancel()
                    analysisJob?.cancel()
                    analysisJob = scope.launch {
                        submitting = true
                        analysisError = null
                        try {
                            val latest = repository.updateProject(updatedProject.id) { it.copy(topic = updatedProject.topic) }
                                ?: error("This project is no longer available.")
                            MakeClipsWorker.enqueue(context, repository, latest, replaceHooks = hooks.isNotEmpty())
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            analysisError = error.message ?: "Could not start. Your video is saved; retry Make clips."
                        } finally {
                            submitting = false
                        }
                    }
                }
            }
        }

        fun importLink(url: String) {
            if (url.isBlank() || importing || studioBusy) return
            scope.launch {
                importing = true
                importError = null
                try {
                    val parsed = java.net.URL(url.trim())
                    require(parsed.protocol == "https" && parsed.host.isNotBlank()) { "Paste an HTTPS YouTube or direct video link." }
                    val project = selectedProject?.takeIf { it.sourcePath == url.trim() && it.sourceUri == null }
                        ?.let { repository.getProject(it.id) }
                        ?: ProjectRecord(name = "Video from ${parsed.host}", sourcePath = url.trim(), framing = "auto", captionStyle = "clean")
                            .also { repository.saveProject(it) }
                    openProject(project)
                    MakeClipsWorker.enqueue(context, repository, project, url.trim())
                } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) { importError = error.message ?: "Could not open that video link." }
                finally { importing = false }
            }
        }

        fun addManualClip() {
            val project = selectedProject ?: return
            val clip = HookSuggestion(
                id = UUID.randomUUID().toString(), title = "Clip ${hooks.size + 1}",
                reason = "Manual clip", startMs = 0L, endMs = minOf(30_000L, project.durationMs),
                captions = captionsInRange(decodeCues(project.sourceCaptionsJson), 0L, minOf(30_000L, project.durationMs)),
            )
            val validation = PivocutDomain.validateClip(clip, project.durationMs)
            if (validation != null) {
                importError = validation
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
            BoxWithConstraints(Modifier.fillMaxSize().analogPaper().statusBarsPadding()) {
            val wide = maxWidth >= 840.dp
            val showMasthead = maxWidth >= 1040.dp
            val primaryDestinations = Destination.entries
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = if (wide) 32.dp else 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    AnalogWordmark()
                    if (showMasthead) Text("VIDEO STUDIO", Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
                    else Spacer(Modifier.weight(1f))
                    if (wide) primaryDestinations.forEach { item ->
                        TextButton(onClick = { destination = item }, shape = RoundedCornerShape(50),
                            modifier = Modifier.heightIn(min = 48.dp).semantics { selected = destination == item },
                            colors = ButtonDefaults.textButtonColors(
                                containerColor = if (destination == item) AnalogColors.Accent else Color.Transparent,
                                contentColor = if (destination == item) AnalogColors.OnAccent else AnalogColors.Muted)) { Text(item.title) }
                    } else Text(destination.title, style = MaterialTheme.typography.titleMedium)
                }
                AnalogRule(Modifier.padding(horizontal = if (wide) 32.dp else 20.dp))
            Column(Modifier.weight(1f).fillMaxHeight().then(if (wide) Modifier.navigationBarsPadding() else Modifier)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 1200.dp).fillMaxSize()) {
                    when (destination) {
                        Destination.WORK -> WorkScreen(
                            projects = projects,
                            source = source,
                            project = selectedProject,
                            importError = importError,
                            analysisError = analysisError,
                            exportError = exportError,
                            importing = importing,
                            analyzing = analyzing,
                            busy = analyzing || importing || exportQueueing,
                            captionNotice = captionNotice,
                            batch = remember(studioJob, allJobs) { studioJob?.batchSummary(allJobs.associateBy(JobRecord::id)) },
                            needsRelink = needsRelink,
                            onRelink = {
                                relinkProjectId = selectedProjectId
                                picker.launch(arrayOf("video/*"))
                            },
                            studioJob = studioJob,
                            onImportLink = ::importLink,
                            onOpenExports = { destination = Destination.EXPORTS },
                            onNewVideo = {
                                selectedProject = null
                                selectedProjectId = null
                                source = null
                                hooks = emptyList()
                                selectedId = null
                                workStage = WorkStage.ANALYZE
                                analysisError = null
                            },
                            hooks = hooks,
                            selectedId = selectedId,
                            stage = workStage,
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
                                studioJob?.let { scope.launch { MakeClipsWorker.cancel(context, it.id, it.workId) } }
                                analysisJob?.cancel()
                                submitting = false
                            },
                            onSelectHook = { id -> selectedId = id },
                            onSaveCover = saveCover,
                            onExportCaptions = saveCaptions,
                            onShowAnalyze = { workStage = WorkStage.ANALYZE },
                            onEditSelected = { workStage = WorkStage.EDIT },
                            onBackToReview = { workStage = WorkStage.REVIEW },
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
                            allJobs = allJobs,
                            error = exportError,
                            notificationMessage = if (notificationPermissionDenied) "Notifications are off. Follow progress here or turn on alerts in Android Settings." else null,
                            onClearError = { exportError = null },
                            onCancel = { job -> scope.launch {
                                if (job.kind == "studio") MakeClipsWorker.cancel(context, job.id, job.workId)
                                else MediaExportWorker.cancel(context, job.id, job.workId)
                            } },
                            onRetry = { project, job ->
                                scope.launch {
                                    exportError = null
                                    try {
                                        if (job.kind == "studio") MakeClipsWorker.enqueue(context, repository, project, project.sourcePath, reuseHooks = true)
                                        else MediaExportWorker.retry(context, repository, project, job)
                                    } catch (error: CancellationException) { throw error }
                                    catch (error: Exception) { exportError = error.message ?: "Could not retry. Open the project to check your video." }
                                }
                            },
                            onOpenProject = ::openProject,
                            onCheck = { job -> scope.launch {
                                try {
                                    exportError = if (JobRecovery.verify(context, repository, job)) null else "Video unavailable. Check storage access and try again."
                                } catch (error: CancellationException) { throw error }
                                catch (_: Exception) { exportError = "Could not check this video. Check storage and try again." }
                            } },
                            onOpen = { job, share -> scope.launch {
                                val output = job.outputUri() ?: return@launch
                                try {
                                    if (!JobRecovery.verify(context, repository, job)) {
                                        exportError = "The video could not be verified. Check the clip for details."
                                        return@launch
                                    }
                                    val uri = Uri.parse(output)
                                    val intent = if (share) Intent.createChooser(MediaExportWorker.shareIntent(context, uri), "Share Pivocut clip")
                                        else MediaExportWorker.viewIntent(uri)
                                    context.startActivity(intent)
                                    exportError = null
                                } catch (error: CancellationException) { throw error }
                                catch (_: Exception) {
                                    exportError = if (share) "Android could not open the share sheet." else "No video player could open this cut."
                                }
                            } },
                        )
                        Destination.SETTINGS -> SettingsScreen(appearance, onAppearance = { mode ->
                            appearance = mode
                            appearancePreferences.edit().putString("mode", mode).apply()
                        })
                    }
                    }
                }
                if (!wide) {
                 Surface(Modifier.padding(horizontal = 8.dp, vertical = 6.dp).navigationBarsPadding(), color = AnalogColors.Card, shape = RoundedCornerShape(32.dp)) {
                     Row(Modifier.fillMaxWidth().padding(4.dp)) {
                         primaryDestinations.forEach { item ->
                             TextButton(
                                 onClick = { destination = item },
                                 modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = destination == item },
                                 shape = RoundedCornerShape(50), contentPadding = PaddingValues(horizontal = 2.dp),
                                 colors = ButtonDefaults.textButtonColors(
                                     contentColor = if (destination == item) AnalogColors.OnAccent else AnalogColors.Muted,
                                     containerColor = if (destination == item) AnalogColors.Accent else Color.Transparent,
                                ),
                             ) { Text(item.title, fontSize = 13.sp, fontWeight = if (destination == item) FontWeight.Bold else FontWeight.Normal) }
                        }
                    }
                }
                }
            }
            }
            }
        }
    }
}

@Composable
private fun WorkScreen(
    projects: List<ProjectRecord>, source: ImportedSource?, project: ProjectRecord?, importError: String?, analysisError: String?,
    exportError: String?, importing: Boolean, analyzing: Boolean, batch: BatchSummary?, hooks: List<HookSuggestion>,
    needsRelink: Boolean, onRelink: () -> Unit,
    selectedId: String?, stage: WorkStage,
    busy: Boolean, captionNotice: String?, onImportCaptions: () -> Unit, onCreateClip: () -> Unit,
    onDeleteClip: (String) -> Unit, onBatchExport: (List<HookSuggestion>) -> Unit,
    onDraftExport: (ProjectRecord, HookSuggestion) -> Unit,
    onImport: () -> Unit, onOpenProject: (ProjectRecord) -> Unit, onAnalyze: (String) -> Unit,
    onTopicChanged: (String) -> Unit,
    onCancelAnalysis: () -> Unit, onSelectHook: (String) -> Unit, onShowAnalyze: () -> Unit,
    onEditSelected: () -> Unit, onBackToReview: () -> Unit,
    onSaveProject: (ProjectRecord, List<HookSuggestion>) -> Unit,
    onSaveCover: (CoverRequest) -> Unit,
    onExportCaptions: (String) -> Unit,
    onExport: (ProjectRecord, HookSuggestion) -> Unit,
    studioJob: JobRecord?, onImportLink: (String) -> Unit, onOpenExports: () -> Unit, onNewVideo: () -> Unit,
) {
    var editorPanel by rememberSaveable(project?.id) { mutableStateOf(EditorPanel.CLIP) }
    if (source == null || project == null) {
        StudioWelcome(projects, importing || analyzing, importError ?: analysisError, studioJob, onImport, onImportLink, onOpenProject, onCancelAnalysis, onOpenExports)
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(project.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onNewVideo, enabled = !busy) { Text("＋ New video") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            WorkStage.values().forEach { item ->
                val active = stage == item
                TextButton(modifier = Modifier.semantics { selected = active }, onClick = {
                    if (item == WorkStage.ANALYZE || hooks.isNotEmpty()) {
                        when {
                            item == WorkStage.ANALYZE -> onShowAnalyze()
                            item == WorkStage.EDIT && selectedId != null -> { editorPanel = EditorPanel.CLIP; onEditSelected() }
                            item != WorkStage.EDIT -> onBackToReview()
                        }
                    }
                }, enabled = item == WorkStage.ANALYZE || hooks.isNotEmpty()) {
                    Text(item.label(), fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider()
        if (batch != null) TextButton(onOpenExports, Modifier.fillMaxWidth()) {
            Column {
                Text(batch.detail)
                LastUpdate(batch.updatedAt)
            }
        } else if (studioJob?.status == "cancelled") {
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text("Processing stopped. Saved stages are available when you retry.")
                LastUpdate(studioJob.updatedAt)
            }
        }
        if (needsRelink) TextButton(onRelink, enabled = !busy) { Text("Choose the original video to restore access") }
        if (importError != null) Text(importError, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        if (captionNotice != null) Text(captionNotice, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 20.dp))
        when (stage) {
            WorkStage.ANALYZE -> AnalyzeFlow(source, project, analysisError, analyzing, studioJob,
                onAnalyze, onTopicChanged, onCancelAnalysis, busy, onCreateClip, onImportCaptions)
            WorkStage.REVIEW -> ClipReview(source, project, hooks, selectedId, analysisError ?: exportError, busy,
                onSelectHook, { id, panel -> editorPanel = panel; onSelectHook(id); onEditSelected() }, { onAnalyze(project.topic) }, onCreateClip, onDeleteClip,
                onImportCaptions, onBatchExport, { clip -> onDraftExport(project, clip) }, studioJob?.takeIf { it.active }, onCancelAnalysis,
                onCoverChange = { updated -> onSaveProject(project, hooks.map { if (it.id == updated.id) updated else it }) },
                onSaveCover = onSaveCover)
            WorkStage.EDIT -> {
                val selected = hooks.firstOrNull { it.id == selectedId }
                if (selected == null) EmptyState("Choose a hook first", "Return to Review and select one of the suggested clips.")
                else ClipEditor(project, source, selected, editorPanel, exportError, onBackToReview, onExport,
                    onSave = { updatedProject, updatedHook ->
                        onSaveProject(updatedProject, hooks.map { if (it.id == updatedHook.id) updatedHook else it })
                    }, onDraftExport = onDraftExport, onExportCaptions = onExportCaptions)
            }
        }
    }
}

private fun WorkStage.label() = when (this) { WorkStage.ANALYZE -> "Analyze"; WorkStage.REVIEW -> "Review"; WorkStage.EDIT -> "Edit" }

@Composable
private fun AnalyzeFlow(
    source: ImportedSource, project: ProjectRecord, analysisError: String?, analyzing: Boolean,
    studioJob: JobRecord?,
    onAnalyze: (String) -> Unit, onTopicChanged: (String) -> Unit, onCancel: () -> Unit,
    busy: Boolean, onCreateClip: () -> Unit, onImportCaptions: () -> Unit,
) {
    val cues = remember(project.sourceCaptionsJson) { decodeCues(project.sourceCaptionsJson) }
    val captionsReady = cues.isNotEmpty()
    var advanced by rememberSaveable(project.id) { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        contentPadding = PaddingValues(top = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item {
            AnalogPageTitle("STUDIO", if (analyzing) "Finding clips…" else "Make clips",
                "Pivocut chooses the moments, frames them, adds captions and exports automatically.")
        }
        item {
            PaperPanel(Modifier.fillMaxWidth()) {
            SourceThumbnail(source.localUri.toString(), source.durationMs / 3L, Modifier.fillMaxWidth().heightIn(max = 280.dp).aspectRatio(16f / 9f))
            Text(source.title, style = MaterialTheme.typography.titleMedium)
            Text("${formatClipTime(source.durationMs)} · ${source.width} × ${source.height} · Original kept",
                style = MaterialTheme.typography.labelSmall, color = AnalogColors.Muted)
            if (source.durationMs < 15_000L) Text(
                "Subtitle analysis needs at least a 15-second source. You can still set a clip’s timing yourself.",
                style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                StampButton(if (analyzing) "Making your clips…" else if (analysisError != null) "Retry Make clips" else "Make clips →",
                    { onAnalyze(project.topic) }, Modifier.fillMaxWidth(),
                    enabled = !busy && project.durationMs >= 15_000L)
                Text(if (captionsReady) "Pivocut checks saved captions before reuse." else "Captions are prepared automatically from audio.",
                    style = MaterialTheme.typography.bodySmall, color = AnalogColors.Muted)
                Text("AI uses captions, images and audio. Video stays local.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                if (analysisError != null) PaperPanel(Modifier.fillMaxWidth()) {
                    Text("Your work is safe.", style = MaterialTheme.typography.titleLarge)
                    Text(analysisError, color = MaterialTheme.colorScheme.error)
                    studioJob?.takeIf { it.status == "failed" }?.let { LastUpdate(it.updatedAt) }
                }
                if (analyzing) {
                    studioJob?.takeIf { it.active }?.let { StudioProgress(it, onCancel) }
                }
                TextButton({ advanced = !advanced }, enabled = !busy) { Text(if (advanced) "Hide advanced options" else "Advanced options") }
            }
        }
        if (advanced) item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (captionsReady) "Subtitles ready" else "Use your own subtitles", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (captionsReady) "${cues.size} timed captions · ${formatClipTime(cues.first().startMs)}–${formatClipTime(cues.maxOf { it.endMs })}"
                        else "Choose an SRT or VTT file for this video. Its timecodes locate the moments in your source.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                    if (captionsReady) TextButton(onImportCaptions, enabled = !busy) { Text("Replace subtitles") }
                    else Button(onImportCaptions, enabled = !busy) { Text("Import subtitles") }
                }
            }
        }
        if (advanced) item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Selection preference", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = project.topic, onValueChange = onTopicChanged, enabled = !busy,
                    label = { Text("Focus (optional)") },
                    placeholder = { Text("Funny moments, a strong opinion, a useful explanation…") },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                Text("Leave this empty and Pivocut will decide what is worth clipping.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (advanced) item {
            HorizontalDivider()
            TextButton(onCreateClip, enabled = !busy, modifier = Modifier.padding(top = 12.dp)) { Text("Set a clip's timing yourself") }
        }
    }
}

@Composable
private fun ProjectsScreen(projects: List<ProjectRecord>, onOpen: (ProjectRecord) -> Unit, onDelete: (ProjectRecord) -> Unit) {
    var deleting by remember { mutableStateOf<ProjectRecord?>(null) }
    LazyVerticalGrid(columns = GridCells.Adaptive(280.dp), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                AnalogPageTitle("ON THIS DEVICE  /  ${projects.size}", "Your projects", "")
                AnalogRule()
            }
        }
        if (projects.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState("No projects yet", "Choose a video in Studio to start your first project.") }
        items(projects, key = { it.id }) { project ->
            PaperPanel(Modifier.fillMaxWidth()) {
                val clips = remember(project.hooksJson) { decodeSuggestions(project.hooksJson) }
                SourceThumbnail(project.sourceUri, clips.firstOrNull()?.coverTimeMs() ?: 0L, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                Text(project.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(remember(project.sourceUri, project.durationMs, project.hooksJson) {
                    if (project.sourceUri == null) "Waiting for source" else "${formatClipTime(project.durationMs)} · ${clips.size} clips"
                },
                    color = AnalogColors.Muted, style = MaterialTheme.typography.labelSmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StampButton("Open project", { onOpen(project) }, Modifier.weight(1f), secondary = true)
                    TextButton({ deleting = project }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    deleting?.let { project -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete this project?") },
        text = { Text("Remove “${project.name}” and its saved edits from Pivocut? Exported videos remain on your device.") },
        confirmButton = { TextButton({ deleting = null; onDelete(project) }) { Text("Delete project") } },
        dismissButton = { TextButton({ deleting = null }) { Text("Keep project") } }) }
}

@Composable
private fun ExportsScreen(
    projects: List<ProjectRecord>, allJobs: List<JobRecord>, error: String?, notificationMessage: String?, onClearError: () -> Unit,
    onCancel: (JobRecord) -> Unit, onRetry: (ProjectRecord, JobRecord) -> Unit, onOpen: (JobRecord, Boolean) -> Unit,
    onCheck: (JobRecord) -> Unit, onOpenProject: (ProjectRecord) -> Unit,
) {
    val projectsById = remember(projects) { projects.associateBy(ProjectRecord::id) }
    val byId = remember(allJobs) { allJobs.associateBy(JobRecord::id) }
    val jobs = remember(allJobs, projectsById) {
        allJobs.mapNotNull { job -> projectsById[job.projectId]?.let { it to job } }
    }
    LazyVerticalGrid(columns = GridCells.Adaptive(310.dp), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            AnalogPageTitle("STUDIO  /  MP4", "Video exports", "New videos save to Movies/Pivocut. Earlier exports stay in Movies/Hooky. Save covers separately from Review.")
            AnalogRule()
            if (notificationMessage != null) Text(notificationMessage, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            if (error != null) { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClearError) { Text("Dismiss") } }
            }
        }
        if (jobs.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState("No exports yet", "Make clips in Studio, then find your finished videos here.") }
        items(jobs, key = { it.second.id }) { (project, job) ->
            Surface(color = AnalogColors.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, AnalogColors.Rule.copy(alpha = 0.5f))) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val batch = job.batchSummary(byId)
                    val label = batch?.label ?: job.outcomeLabel()
                    val request = remember(job.requestJson) { runCatching { JSONObject(job.requestJson ?: "{}") }.getOrNull() }
                    Box {
                        SourceThumbnail(project.sourceUri, request?.optLong("startMs") ?: 0L, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                        PaperTag(label, Modifier.padding(10.dp), color = if (label == "SAVED" || label == "ALL SAVED") AnalogColors.Green else AnalogColors.Accent)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val hook = remember(project.hooksJson, job.requestJson) { decodeSuggestions(project.hooksJson).firstOrNull {
                                it.startMs == request?.optLong("startMs", -1) && it.endMs == request.optLong("endMs", -1)
                            } }
                            Text(hook?.title ?: project.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (job.kind == "export") Text("1080 × 1920 · MP4 · ${formatClipTime((request?.optLong("endMs") ?: 0) - (request?.optLong("startMs") ?: 0))}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                            val detail = when {
                                batch != null -> batch.detail
                                job.kind == "studio" && job.status == "completed" -> "Open the project to review your clips."
                                job.kind == "export" && job.status == "completed" && job.outputUri() == null -> "Checking the saved video."
                                else -> job.message ?: job.status.replaceFirstChar(Char::uppercase)
                            }
                            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                    }
                    LastUpdate(batch?.updatedAt ?: job.updatedAt)
                    if (job.active && batch == null) JobProgress(job)
                    batch?.current?.let { JobProgress(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        when {
                            batch != null -> TextButton({ onOpenProject(project) }) { Text("Review clips") }
                            job.active -> OutlinedButton({ onCancel(job) }) { Text("Cancel") }
                            job.status == "failed" || job.status == "cancelled" -> {
                                if (request != null && job.requestJson != null) StampButton("Retry", { onRetry(project, job) })
                                TextButton({ onOpenProject(project) }) { Text("Open project") }
                            }
                            job.status == "unavailable" -> TextButton({ onCheck(job) }) { Text("Check access") }
                            job.outputUri() != null -> {
                                StampButton("Play", { onOpen(job, false) }, Modifier.weight(1f))
                                StampButton("Share ↗", { onOpen(job, true) }, Modifier.weight(1f), secondary = true)
                            }
                        }
                    }
                    if (job.kind == "export" && !job.active && job.status != "completed" && (job.requestJson == null || request == null)) {
                        Text("Original export settings are unavailable. Open the project to choose the clip again.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(appearance: String, onAppearance: (String) -> Unit) {
    val context = LocalContext.current
    val keyStore = remember { ApiKeyStore(context) }
    var apiKey by remember { mutableStateOf(runCatching { keyStore.get().orEmpty() }.getOrDefault("")) }
    var saved by remember { mutableStateOf(false) }
    var keyError by remember { mutableStateOf<String?>(null) }
    val analysisSettings = remember { AnalysisSettings(context) }
    var model by remember { mutableStateOf(analysisSettings.getModel()) }
    var modelSaved by remember { mutableStateOf(false) }
    var modelError by remember { mutableStateOf<String?>(null) }
    var backup by remember { mutableStateOf(analysisSettings.alternateModel().orEmpty()) }
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(EnglishModel.ready(context)) }
    var downloading by remember { mutableStateOf(false) }
    var downloadError by remember { mutableStateOf(false) }
    var license by remember { mutableStateOf<String?>(null) }
    if (license != null) AlertDialog(onDismissRequest = { license = null }, title = { Text("NewPipeExtractor · GPL-3.0") },
        text = { LazyColumn(Modifier.heightIn(max = 420.dp)) { item { Text(license!!, style = MaterialTheme.typography.bodySmall) } } },
        confirmButton = { TextButton({ license = null }) { Text("Close") } })
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentPadding = PaddingValues(top = 28.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item {
            AnalogPageTitle("PIVOCUT", "Studio settings", "Your provider key stays encrypted on this device.")
        }
        item {
            PaperPanel(Modifier.fillMaxWidth()) {
            Text("Appearance", style = MaterialTheme.typography.headlineSmall)
            Text("Review and editing always use a dark background.", color = AnalogColors.Muted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system", "light", "dark").forEach { mode ->
                    TextButton({ onAppearance(mode) }, Modifier.weight(1f).semantics { selected = appearance == mode },
                        colors = ButtonDefaults.textButtonColors(containerColor = if (appearance == mode) AnalogColors.Warm else Color.Transparent)) {
                        Text(mode.replaceFirstChar(Char::uppercase))
                    }
                }
            }
            }
        }
        item {
            PaperPanel(Modifier.fillMaxWidth()) {
            Text("Offline English captions", style = MaterialTheme.typography.titleLarge)
            Text("With the model installed, English audio stays on this device. For other languages, import subtitles.")
            if (installed) Text("English model installed") else {
                Text("Keep Settings open. Allow 120 megabytes of free space.", style = MaterialTheme.typography.bodySmall)
                StampButton(if (downloading) "Downloading…" else "Download English model (41 megabytes)", {
                    downloading = true
                    downloadError = false
                    scope.launch {
                        try {
                            EnglishModel.install(context)
                            installed = true
                        } catch (error: CancellationException) { throw error }
                        catch (_: Exception) { downloadError = true }
                        finally { downloading = false }
                    }
                }, Modifier.fillMaxWidth(), enabled = !downloading)
                if (downloadError) Text("Download failed. Check your connection and storage, then try again.", color = MaterialTheme.colorScheme.error)
            }
            }
        }
        item {
            PaperPanel(Modifier.fillMaxWidth()) {
            Text("Your connection", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(apiKey, { apiKey = it; saved = false; keyError = null }, label = { Text("Gemini API key") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            StampButton(if (saved) "Saved securely" else "Save Gemini key", { runCatching { keyStore.set(apiKey.trim()) }.onSuccess { saved = true }.onFailure { keyError = "The key could not be saved. Try again." } }, Modifier.fillMaxWidth())
            if (keyError != null) Text(keyError!!, color = MaterialTheme.colorScheme.error)
            Text("With a key, Gemini uses timed captions, the title and your focus to pick clips. Without subtitles or the English model, it also receives audio. If selection hits a limit, Pivocut picks clips on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        }
        item {
            PaperPanel(Modifier.fillMaxWidth()) {
            Text("The cutting-room assistant", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(model, { model = it; modelSaved = false; modelError = null },
                label = { Text("Gemini model") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Choose a model available to your API key. You can change it if a model is busy.") })
            Row {
                TextButton({ model = "gemini-3.8-flash"; modelSaved = false }) { Text("3.8 Flash") }
                TextButton({ model = "gemini-3.7-flash"; modelSaved = false }) { Text("3.7 Flash") }
            }
            OutlinedTextField(backup, { backup = it; modelSaved = false; modelError = null },
                label = { Text("Backup Gemini model (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Used if the first model is missing or unavailable. Requests count toward your quota and may cost more.") })
            StampButton(if (modelSaved) "Model saved" else "Save model", { runCatching {
                analysisSettings.setModel(model, backup)
            }
                .onSuccess { model = analysisSettings.getModel(); modelSaved = true; modelError = null }
                .onFailure { modelError = it.message ?: "The model could not be saved." } }, modifier = Modifier.fillMaxWidth())
            if (modelError != null) Text(modelError!!, color = MaterialTheme.colorScheme.error)
            }
        }
        item { Text("Video links: public YouTube and direct HTTPS videos. Some videos may be unavailable or require a local import.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        item { FeatureUnavailableCard("Instagram publishing", "Not available yet on Android.", "Export the MP4 and share it from your device.") }
        item {
            Text("Offline speech uses Vosk and JNA (Apache 2.0). The optional English model is from Alpha Cephei.", style = MaterialTheme.typography.bodySmall)
            Text("Open-source software", style = MaterialTheme.typography.titleMedium)
            Text("YouTube extraction uses NewPipeExtractor v0.27.1, copyright NewPipe contributors, GPL-3.0. Supplied without warranty. You may redistribute it under its license terms. Source: github.com/TeamNewPipe/NewPipeExtractor", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ license = context.assets.open("third-party/NewPipe-LICENSE.txt").bufferedReader().use { it.readText() } }) { Text("Read license") }
        }
    }
}

@Composable
private fun FeatureUnavailableCard(title: String, state: String, action: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(state, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(action, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@Composable
private fun EmptyState(title: String, message: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, AnalogColors.Rule)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun encodeSuggestions(hooks: List<HookSuggestion>): String = JSONArray().apply {
    hooks.forEach { hook ->
        put(JSONObject().apply {
            put("id", hook.id); put("title", hook.title); put("reason", hook.reason)
            put("startMs", hook.startMs); put("endMs", hook.endMs); put("cropX", hook.cropX); put("cropY", hook.cropY)
            put("captions", cueArray(hook.captions))
            putEditorSettings(hook.subtitleLayout, hook.effects)
            hook.cover?.let { cover ->
                put("cover", JSONObject().put("headline", cover.headline).put("style", cover.style.name).put("framing", cover.framing))
            }
        })
    }
}.toString()

internal fun decodeSuggestions(json: String): List<HookSuggestion> = runCatching {
    val values = JSONArray(json)
    (0 until values.length()).map { index ->
        val value = values.getJSONObject(index)
        val captions = value.optJSONArray("captions") ?: JSONArray()
        HookSuggestion(
            id = value.optString("id").takeIf(String::isNotBlank) ?: "hook-${index + 1}",
            title = value.optString("title"), reason = value.optString("reason"),
            startMs = value.optLong("startMs"), endMs = value.optLong("endMs"),
            captions = (0 until captions.length()).map { i -> captions.getJSONObject(i).let {
                CaptionCueUi(it.optLong("startMs"), it.optLong("endMs"), it.optString("text"), it.readCaptionWords(), it.readCaptionWordIndices())
            } },
            cropX = value.optDouble("cropX", 0.5).toFloat(), cropY = value.optDouble("cropY", 0.5).toFloat(),
            subtitleLayout = runCatching { value.readSubtitleLayout() }.getOrNull(),
            effects = runCatching { value.readClipEffects() }.getOrDefault(ClipEffects()),
            cover = value.optJSONObject("cover")?.let { data ->
                val headline = data.optString("headline").trim().takeIf { it.isNotBlank() } ?: return@let null
                CoverDesign(headline.coverHeadline(), CoverStyle.entries.find { it.name == data.optString("style") } ?: CoverStyle.Bold,
                    data.optDouble("framing", 0.5).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)?.toFloat() ?: 0.5f)
            },
        )
    }
}.getOrDefault(emptyList())

internal fun encodeCues(cues: List<CaptionCueUi>): String = cueArray(cues).toString()

private fun cueArray(cues: List<CaptionCueUi>) = JSONArray().apply {
    cues.forEach { cue -> put(JSONObject().apply {
        put("startMs", cue.startMs); put("endMs", cue.endMs); put("text", cue.text)
        if (cue.words.isNotEmpty()) put("words", cue.words.toWordsJson())
        if (cue.wordIndices.isNotEmpty()) put("word_indices", JSONArray(cue.wordIndices))
    }) }
}

internal fun decodeCues(json: String): List<CaptionCueUi> = runCatching {
    val values = JSONArray(json)
    (0 until values.length()).map { index -> values.getJSONObject(index).let {
        CaptionCueUi(it.getLong("startMs"), it.getLong("endMs"), it.getString("text"), it.readCaptionWords(), it.readCaptionWordIndices())
    } }
}.getOrDefault(emptyList())
