package dev.pivocut.android.ui

import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.storage.active
import org.json.JSONArray
import org.json.JSONObject

internal fun ProjectRecord.relink(uri: String, key: String, duration: Long, size: Long?, retainAccess: () -> Unit): ProjectRecord {
    val sameSource = if (sourceKey == null) sourceUri == uri else sourceKey == key
    require(sameSource && durationMs == duration && (sourceSizeBytes == null || size == null || sourceSizeBytes == size)) {
        "Choose the original video. To use a different video, start a new project."
    }
    retainAccess()
    return copy(sourceUri = uri, sourceKey = key)
}

internal fun ProjectRecord.mergeDraft(draft: ProjectRecord, replaceCaptions: Boolean) = copy(
    hooksJson = draft.hooksJson, hooksKey = if (hooksJson == draft.hooksJson) hooksKey else "manual",
    framing = draft.framing, cropX = draft.cropX, cropY = draft.cropY, captionStyle = draft.captionStyle,
    sourceCaptionsJson = if (replaceCaptions) draft.sourceCaptionsJson else sourceCaptionsJson,
    captionKey = if (replaceCaptions) null else captionKey,
)

internal fun JobRecord.fraction() = progress.takeIf { status == "running" && it in 0f..1f }

internal fun JobRecord.exportIds(): List<String> {
    if (kind != "studio") return emptyList()
    val request = requestJson ?: return emptyList()
    return runCatching {
        val ids = JSONObject(request).getJSONArray("exportJobs")
        List(ids.length()) { ids.getString(it) }.distinct()
    }.getOrDefault(emptyList())
}

internal fun JobRecord.outputUri(): String? {
    if (kind != "export" || status != "completed" || !verified) return null
    return runCatching { JSONArray(outputFilesJson).getString(0) }.getOrNull()?.takeIf { it.startsWith("content://") }
}

internal fun JobRecord.outcomeLabel() = when (status) {
    "queued" -> "QUEUED"
    "running" -> "IN PROGRESS"
    "retrying" -> "WAITING TO RETRY"
    "cancelled" -> "STOPPED"
    "unavailable" -> "CHECK ACCESS"
    "completed" -> when {
        kind == "studio" -> "REVIEW READY"
        outputUri() != null -> "SAVED"
        else -> "UNVERIFIED"
    }
    else -> "NEEDS ATTENTION"
}

internal data class BatchSummary(
    val total: Int, val saved: Int, val waiting: Int, val stopped: Int, val updatedAt: Long,
    val current: JobRecord?, val position: Int,
) {
    val failed = total - saved - waiting - stopped
    val label = when {
        saved == total -> "ALL SAVED"
        saved > 0 -> "PARTIAL"
        failed > 0 -> "NEEDS ATTENTION"
        current?.status == "running" -> "EXPORTING"
        current?.status == "retrying" -> "WAITING TO RETRY"
        waiting > 0 -> "QUEUED"
        else -> "STOPPED"
    }
    val detail get() = if (current == null) message else "$message · Clip $position of $total · ${current.message ?: "Exporting"}"
    val message = buildString {
        append("$saved of $total saved")
        val queued = if (current?.status == "running") waiting - 1 else waiting
        if (queued > 0) append(" · $queued waiting")
        if (stopped > 0) append(" · $stopped stopped")
        if (failed > 0) append(if (failed == 1) " · 1 needs attention" else " · $failed need attention")
    }
}

internal fun JobRecord.batchSummary(jobs: Map<String, JobRecord>): BatchSummary? {
    val ids = exportIds().ifEmpty { return null }
    val children = ids.mapNotNull { jobs[it]?.takeIf { job -> job.projectId == projectId && job.kind == "export" } }
    val current = children.firstOrNull { it.status == "running" }
        ?: children.firstOrNull { it.status == "retrying" }
    return BatchSummary(ids.size, children.mapNotNull { it.outputUri() }.distinct().size,
        children.count { it.active }, children.count { it.status == "cancelled" },
        maxOf(updatedAt, children.maxOfOrNull { it.updatedAt } ?: updatedAt), current, ids.indexOf(current?.id) + 1)
}
