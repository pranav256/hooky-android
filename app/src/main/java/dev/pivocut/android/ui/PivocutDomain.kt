package dev.pivocut.android.ui

import dev.pivocut.android.media.MediaExportSpec
import dev.pivocut.android.media.captionRanges
import dev.pivocut.android.media.timelineError
import dev.pivocut.android.storage.ProjectRecord

internal object PivocutDomain {
    private const val MIN_SOURCE_DURATION_MS = 3_000L
    const val MAX_CAPTIONS = 200
    private const val MAX_TITLE_LENGTH = 100
    private const val MAX_CAPTION_LENGTH = 1_000

    fun isValidCaptionText(text: String): Boolean =
        text.isNotBlank() && text.codePointCount(0, text.length) <= MAX_CAPTION_LENGTH && '\u0000' !in text

    fun validateClip(clip: HookSuggestion, sourceDurationMs: Long, sourceUri: String? = null): String? =
        clip.validationError(sourceDurationMs, sourceUri)

    fun exportSpec(project: ProjectRecord, clip: HookSuggestion) = MediaExportSpec(
        sourceUri = requireNotNull(project.sourceUri) { "This project no longer has its local source video." },
        startMs = clip.startMs,
        endMs = clip.endMs,
        framing = if (project.framing == "portrait") "auto" else project.framing,
        cropX = clip.cropX,
        cropY = clip.cropY,
        captionStyle = project.captionStyle,
        captions = clip.effects.captionRanges(clip.startMs, clip.endMs, project.sourceUri).first().first.let { origin ->
            clip.captions.map { it.toExportCue(origin) }
        },
        subtitleLayout = clip.subtitleLayout,
        effects = clip.effects,
    ).withDraftDuration()

    fun uniqueExports(project: ProjectRecord, clips: List<HookSuggestion>) =
        try {
            clips.distinctBy { exportSpec(project, it) }
        } catch (_: IllegalArgumentException) {
            // Keep invalid legacy drafts editable. The export action reports validation errors.
            clips
        }

    fun validateProject(project: ProjectRecord, clips: List<HookSuggestion>): String? {
        if (!project.id.isValidDomainText() || project.name.trim().isEmpty() || '\u0000' in project.name) {
            return "project id and name are required"
        }
        if (project.durationMs < MIN_SOURCE_DURATION_MS) return "source video must be at least 3 seconds"
        if (!project.cropX.isValidCrop() || !project.cropY.isValidCrop()) {
            return "crop position must be finite and between 0 and 1"
        }
        val ids = HashSet<String>(clips.size)
        for (clip in clips) {
            clip.validationError(project.durationMs, project.sourceUri)?.let { return it }
            if (!ids.add(clip.id)) return "clip ids must be unique within a project"
        }
        return null
    }

    private fun HookSuggestion.validationError(sourceDurationMs: Long, sourceUri: String?): String? {
        if (sourceDurationMs < MIN_SOURCE_DURATION_MS) return "source video must be at least 3 seconds"
        if (!id.isValidDomainText()) return "id must be non-empty and at most 100 characters"
        if (startMs < 0L || endMs <= startMs || endMs > sourceDurationMs) {
            return "clip timing must stay within the source"
        }
        if (title.trim().isEmpty() || title.codePointCount(0, title.length) > MAX_TITLE_LENGTH || '\u0000' in title) {
            return "title must be non-empty and at most 100 characters"
        }
        if (!cropX.isValidCrop() || !cropY.isValidCrop()) {
            return "crop position must be finite and between 0 and 1"
        }
        if (captions.size > MAX_CAPTIONS) return "a clip can contain at most 200 captions"
        subtitleLayout?.validationError()?.let { return it }
        effects.timelineError(endMs - startMs)?.let { return it }
        val ranges = effects.captionRanges(startMs, endMs, sourceUri)
        val timings = HashSet<Pair<Long, Long>>(captions.size)
        for (cue in captions) {
            if (cue.startMs < 0L || cue.endMs <= cue.startMs || cue.endMs > sourceDurationMs) {
                return "caption timing is invalid"
            }
            if (ranges.none { cue.startMs >= it.first && cue.endMs <= it.last }) return "caption timing must stay within the clip or its cuts"
            if (!isValidCaptionText(cue.text)) {
                return "caption text must be non-empty and at most 1000 characters"
            }
            if (!cue.hasValidWords()) {
                return "word timing must match the caption text and phrase boundaries"
            }
            if (!timings.add(cue.startMs to cue.endMs)) return "caption timings must be unique"
        }
        return null
    }

    private fun String.isValidDomainText(): Boolean =
        isNotBlank() && codePointCount(0, length) <= MAX_TITLE_LENGTH && '\u0000' !in this

    private fun Float.isValidCrop(): Boolean = isFinite() && this in 0f..1f
}
