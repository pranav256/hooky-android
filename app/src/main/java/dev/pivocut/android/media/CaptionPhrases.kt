package dev.pivocut.android.media

// Later overlapping phrases take precedence without rewriting the supplied timings.
internal fun List<ExportCaptionCue>.phraseAt(timeMs: Long): ExportCaptionCue? =
    lastOrNull { it.startMs <= timeMs && timeMs < it.endMs }

internal fun captionPhrases(captions: List<ExportCaptionCue>): List<ExportCaptionCue> =
    captions.filter { it.endMs > it.startMs && it.text.isNotBlank() }.sortedBy { it.startMs }
