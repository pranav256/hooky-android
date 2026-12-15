package dev.hooky.android.media

private val whitespace = Regex("\\s+")

// Phrases are sorted and clipped at the next onset, including after a seek.
internal fun List<ExportCaptionCue>.phraseAt(timeMs: Long): ExportCaptionCue? {
    val index = binarySearch { cue -> when {
        cue.endMs <= timeMs -> -1
        cue.startMs > timeMs -> 1
        else -> 0
    } }
    return getOrNull(index)
}

/** De-roll subtitle windows and keep the overlay readable without losing source words. */
internal fun captionPhrases(captions: List<ExportCaptionCue>): List<ExportCaptionCue> {
    val ordered = captions.sortedBy { it.startMs }
    val phrases = mutableListOf<ExportCaptionCue>()
    var previousWords = emptyList<String>()
    ordered.forEachIndexed { index, cue ->
        val stop = minOf(cue.endMs, ordered.getOrNull(index + 1)?.startMs ?: cue.endMs)
        val previous = previousWords
        val words = cue.text.trim().split(whitespace).filter(String::isNotBlank)
        previousWords = words
        if (stop <= cue.startMs) return@forEachIndexed
        val shared = if (index > 0 && ordered[index - 1].endMs > cue.startMs) {
            (minOf(previous.size, words.size) downTo 1).firstOrNull { size ->
                (0 until size).all { previous[previous.size - size + it] == words[it] }
            } ?: 0
        } else 0
        val remaining = if (shared in 1 until words.size) words.subList(shared, words.size) else words
        val groups = remaining.chunked(7)
        groups.forEachIndexed { part, group ->
            val start = cue.startMs + (stop - cue.startMs) * part / groups.size
            val end = cue.startMs + (stop - cue.startMs) * (part + 1) / groups.size
            if (end > start) phrases += ExportCaptionCue(start, end, group.joinToString(" "))
        }
    }
    return phrases
}
