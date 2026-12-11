package dev.hooky.android.media

/** De-roll subtitle windows and keep the overlay readable without losing source words. */
internal fun captionPhrases(captions: List<ExportCaptionCue>): List<ExportCaptionCue> {
    val ordered = captions.sortedBy { it.startMs }
    val phrases = mutableListOf<ExportCaptionCue>()
    ordered.forEachIndexed { index, cue ->
        val stop = minOf(cue.endMs, ordered.getOrNull(index + 1)?.startMs ?: cue.endMs)
        if (stop <= cue.startMs) return@forEachIndexed
        val words = cue.text.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        val previous = ordered.getOrNull(index - 1)
        val previousWords = previous?.text?.trim()?.split(Regex("\\s+")).orEmpty()
        val shared = if (previous != null && previous.endMs >= cue.startMs) {
            (minOf(previousWords.size, words.size) downTo 1).firstOrNull { size -> previousWords.takeLast(size) == words.take(size) } ?: 0
        } else 0
        val remaining = words.drop(shared).ifEmpty { words }
        if (remaining.isEmpty()) return@forEachIndexed
        val groups = remaining.chunked(7)
        groups.forEachIndexed { part, group ->
            val start = cue.startMs + (stop - cue.startMs) * part / groups.size
            val end = cue.startMs + (stop - cue.startMs) * (part + 1) / groups.size
            if (end > start) phrases += ExportCaptionCue(start, end, group.joinToString(" "))
        }
    }
    return phrases
}
