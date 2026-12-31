package dev.pivocut.android.ui

import dev.pivocut.android.media.compositionCaptions
import dev.pivocut.android.storage.ProjectRecord

internal fun captionSrt(project: ProjectRecord, clip: HookSuggestion): String {
    if (clip.effects.segments.isEmpty()) return captionSrt(clip.captions, clip.startMs, clip.endMs)
    val spec = PivocutDomain.exportSpec(project, clip)
    val cues = compositionCaptions(spec).map { CaptionCueUi(it.startMs, it.endMs, it.text) }
    return formatCaptionSrt(cues, 0L, spec.outputDurationMs)
}

internal fun captionSrt(captions: List<CaptionCueUi>, startMs: Long, endMs: Long): String {
    require(startMs >= 0 && endMs > startMs) { "Choose a valid clip start and end before saving captions." }
    require(captions.size <= PivocutDomain.MAX_CAPTIONS && captions.all {
        it.startMs >= 0 && it.endMs > it.startMs && PivocutDomain.isValidCaptionText(it.text)
    } && captions.map { it.startMs to it.endMs }.toSet().size == captions.size) {
        "Correct caption text and timing before saving captions."
    }
    return formatCaptionSrt(captions, startMs, endMs)
}

private fun formatCaptionSrt(captions: List<CaptionCueUi>, startMs: Long, endMs: Long): String {
    fun timestamp(ms: Long): String =
        "${(ms / 3_600_000).toString().padStart(2, '0')}:" +
            "${(ms / 60_000 % 60).toString().padStart(2, '0')}:" +
            "${(ms / 1_000 % 60).toString().padStart(2, '0')},${(ms % 1_000).toString().padStart(3, '0')}"
    val included = captions.filter { it.startMs < endMs && it.endMs > startMs }.sortedWith(compareBy({ it.startMs }, { it.endMs }))
    require(included.isNotEmpty()) { "This clip has no captions to save." }
    return included.mapIndexed { index, cue ->
        val text = cue.text.lineSequence().filter { it.isNotBlank() }.joinToString("\r\n") { it.trim() }
        "${index + 1}\r\n${timestamp(maxOf(startMs, cue.startMs) - startMs)} --> " +
            "${timestamp(minOf(endMs, cue.endMs) - startMs)}\r\n$text\r\n\r\n"
    }.joinToString("")
}
