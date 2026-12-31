package dev.pivocut.android.integration

import dev.pivocut.android.ui.CaptionCueUi
import dev.pivocut.android.ui.HookSuggestion
import kotlin.math.abs

private val terms = Regex("[\\p{L}\\p{N}]{3,}")
private fun String.words() = terms.findAll(lowercase()).map { it.value }.toSet()
private fun CaptionCueUi.endsSentence() = text.trimEnd().lastOrNull()?.let { it in ".!?。！？" } == true

internal suspend fun selectClips(
    cues: List<CaptionCueUi>, topic: String, onProgress: StageProgress,
    remote: suspend () -> List<HookSuggestion>,
): List<HookSuggestion> {
    val selected = try {
        remote()
    } catch (error: ProviderFailure) {
        onProgress("Selecting clips on device · " + (error.status?.let { "HTTP $it" } ?: "Gemini unavailable"), null)
        emptyList()
    }
    return selected.ifEmpty { localClips(cues, topic) }
}

internal fun localClips(cues: List<CaptionCueUi>, topic: String): List<HookSuggestion> {
    val focus = topic.words()
    val words = cues.map { it.text.words() }
    val candidates = mutableListOf<Pair<Int, IntRange>>()
    var nextStart = 0L
    for ((i, cue) in cues.withIndex()) {
        val previous = cues.getOrNull(i - 1)
        val pause = previous == null || cue.startMs - previous.endMs >= 700
        val boundary = pause || previous?.endsSentence() == true
        if (!boundary && cue.startMs < nextStart) continue
        nextStart = cue.startMs + 5000
        val question = cue.text.any { it in "?？" } || cue.text.substringBefore(' ').lowercase() in
            setOf("why", "what", "how", "when", "where", "who")
        val shift = previous != null && words[i].none { it in words[i - 1] }
        val opening = (if (pause) 6 else if (boundary) 3 else 0) + (if (question) 8 else 0) + (if (shift) 1 else 0)
        var best = Int.MIN_VALUE
        var last = i
        var relevant = false
        var end = cue.startMs
        for (j in i until minOf(i + 200, cues.size)) {
            if (cues[j].startMs - end > 3500) break
            end = maxOf(end, cues[j].endMs)
            val duration = end - cue.startMs
            if (duration > 60000) break
            relevant = relevant || words[j].any { it in focus }
            if (duration < 15000 || end != cues[j].endMs) continue
            val cleanEnd = j == cues.lastIndex || cues[j + 1].startMs - end >= 600
            val score = opening + (if (relevant) 25 else 0) + (if (cleanEnd) 5 else 0) +
                (if (cues[j].endsSentence()) 4 else 0) - abs(duration - 30000).toInt() / 5000
            if (score > best) { best = score; last = j }
        }
        if (best != Int.MIN_VALUE) candidates += best to i..last
    }
    val selected = mutableListOf<HookSuggestion>()
    for ((_, range) in candidates.sortedByDescending { it.first }) {
        val start = cues[range.first].startMs
        val end = cues[range.last].endMs
        if (selected.any { it.startMs < end && start < it.endMs }) continue
        val title = cues[range.first].text.trim().take(90).trimEnd { it.isHighSurrogate() }
        selected += HookSuggestion("local-$start", title, "Selected on device from timed captions", start, end,
            cues.subList(range.first, range.last + 1).toList())
        if (selected.size == 8) break
    }
    return selected
}
