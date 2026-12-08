package dev.hooky.android.ui

import dev.hooky.android.storage.ProjectRecord

/** Clip validation and editing rules used by the Android studio. */
interface HookyDomain {
    fun validateClip(clip: HookSuggestion, sourceDurationMs: Long): String?
    fun editTitle(clip: HookSuggestion, title: String, sourceDurationMs: Long): HookSuggestion?
    fun editTiming(clip: HookSuggestion, startMs: Long, endMs: Long, sourceDurationMs: Long): HookSuggestion?
    fun editCrop(clip: HookSuggestion, cropX: Float, cropY: Float, sourceDurationMs: Long): HookSuggestion?
    fun editCaption(clip: HookSuggestion, cueIndex: Int, text: String, sourceDurationMs: Long): HookSuggestion?
    fun visibleCaptions(clip: HookSuggestion): List<CaptionCueUi>
    fun validateProject(project: ProjectRecord, clips: List<HookSuggestion>): String?
}

class KotlinHookyDomain : HookyDomain {
    override fun validateClip(clip: HookSuggestion, sourceDurationMs: Long): String? =
        clip.validationError(sourceDurationMs)

    override fun editTitle(
        clip: HookSuggestion,
        title: String,
        sourceDurationMs: Long,
    ): HookSuggestion? = clip.copy(title = title.trim()).takeIfValid(sourceDurationMs)

    override fun editTiming(
        clip: HookSuggestion,
        startMs: Long,
        endMs: Long,
        sourceDurationMs: Long,
    ): HookSuggestion? = clip.copy(startMs = startMs, endMs = endMs).takeIfValid(sourceDurationMs)

    override fun editCrop(
        clip: HookSuggestion,
        cropX: Float,
        cropY: Float,
        sourceDurationMs: Long,
    ): HookSuggestion? = clip.copy(cropX = cropX, cropY = cropY).takeIfValid(sourceDurationMs)

    override fun editCaption(
        clip: HookSuggestion,
        cueIndex: Int,
        text: String,
        sourceDurationMs: Long,
    ): HookSuggestion? {
        if (clip.captions.getOrNull(cueIndex) == null) return null
        val edited = clip.copy(captions = clip.captions.toMutableList().apply {
            this[cueIndex] = this[cueIndex].copy(text = text.trim())
        })
        return edited.takeIfValid(sourceDurationMs)
    }

    override fun visibleCaptions(clip: HookSuggestion): List<CaptionCueUi> =
        clip.captions.mapNotNull { cue ->
            val start = maxOf(clip.startMs, cue.startMs)
            val end = minOf(clip.endMs, cue.endMs)
            if (start < end) cue.copy(startMs = start - clip.startMs, endMs = end - clip.startMs) else null
        }

    override fun validateProject(project: ProjectRecord, clips: List<HookSuggestion>): String? {
        if (!project.id.isValidDomainText() || project.name.trim().isEmpty() || '\u0000' in project.name) {
            return "project id and name are required"
        }
        if (project.durationMs < MIN_SOURCE_DURATION_MS) return "source video must be at least 3 seconds"
        if (!project.cropX.isValidCrop() || !project.cropY.isValidCrop()) {
            return "crop position must be finite and between 0 and 1"
        }
        val ids = HashSet<String>(clips.size)
        for (clip in clips) {
            clip.validationError(project.durationMs)?.let { return it }
            if (!ids.add(clip.id)) return "clip ids must be unique within a project"
        }
        return null
    }

    private fun HookSuggestion.takeIfValid(sourceDurationMs: Long): HookSuggestion? =
        takeIf { it.validationError(sourceDurationMs) == null }

    private fun HookSuggestion.validationError(sourceDurationMs: Long): String? {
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
        val timings = HashSet<Pair<Long, Long>>(captions.size)
        for (cue in captions) {
            if (cue.startMs < 0L || cue.endMs <= cue.startMs || cue.endMs > sourceDurationMs) {
                return "caption timing is invalid"
            }
            if (cue.startMs < startMs || cue.endMs > endMs) return "caption timing must stay within the clip"
            if (cue.text.trim().isEmpty() || cue.text.codePointCount(0, cue.text.length) > MAX_CAPTION_LENGTH || '\u0000' in cue.text) {
                return "caption text must be non-empty and at most 1000 characters"
            }
            if (!timings.add(cue.startMs to cue.endMs)) return "caption timings must be unique"
        }
        return null
    }

    private fun String.isValidDomainText(): Boolean =
        isNotBlank() && codePointCount(0, length) <= MAX_TITLE_LENGTH && '\u0000' !in this

    private fun Float.isValidCrop(): Boolean = isFinite() && this in 0f..1f

    private companion object {
        const val MIN_SOURCE_DURATION_MS = 3_000L
        const val MAX_CAPTIONS = 200
        const val MAX_TITLE_LENGTH = 100
        const val MAX_CAPTION_LENGTH = 1_000
    }
}
