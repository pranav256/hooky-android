package dev.pivocut.android.ui

import dev.pivocut.android.media.ExportCaptionCue
import dev.pivocut.android.media.captionRanges
import dev.pivocut.android.media.clipExportCaption
import dev.pivocut.android.media.validCaptionWords
import dev.pivocut.android.media.validExportCaptionWords
import java.text.BreakIterator
import java.util.Locale

internal fun CaptionCueUi.toExportCue(originMs: Long = 0L) = ExportCaptionCue(
    startMs - originMs, endMs - originMs, text,
    if (originMs == 0L) words else words.map { it.copy(startMs = it.startMs - originMs, endMs = it.endMs - originMs) },
    wordIndices,
)

internal fun CaptionCueUi.hasValidWords() = validExportCaptionWords(toExportCue())

internal fun HookSuggestion.withSourceCaptions(cues: List<CaptionCueUi>, sourceUri: String?) = copy(
    captions = effects.captionRanges(startMs, endMs, sourceUri).flatMap { captionsInRange(cues, it.first, it.last) },
)

internal fun captionsInRange(cues: List<CaptionCueUi>, startMs: Long, endMs: Long): List<CaptionCueUi> {
    val clipped = cues.mapNotNull { cue ->
        val start = maxOf(startMs, cue.startMs)
        val end = minOf(endMs, cue.endMs)
        when {
            start >= end -> null
            start == cue.startMs && end == cue.endMs -> cue
            else -> clipExportCaption(cue.toExportCue(), start, end)?.let {
                cue.copy(startMs = start, endMs = end, words = it.words, wordIndices = it.wordIndices)
            }
        }
    }
    // Strictly increasing starts rule out duplicate timings and already give playback order.
    if ((1 until clipped.size).all { clipped[it - 1].startMs < clipped[it].startMs }) return clipped
    return clipped.groupBy { it.startMs to it.endMs }.map { (_, matches) ->
        if (matches.size == 1) matches.first()
        else matches.first().copy(text = matches.map { it.text }.distinct().joinToString("\n"), words = emptyList(), wordIndices = emptyList())
    }.sortedBy { it.startMs }
}

internal fun nextCaptionStartMs(cues: List<CaptionCueUi>, startMs: Long, endMs: Long): Long? {
    val next = captionsInRange(cues, startMs, endMs).maxOfOrNull { it.endMs } ?: startMs
    return next.takeIf { it < endMs }
}

internal fun splitCaption(cue: CaptionCueUi, offset: Int): Pair<CaptionCueUi, CaptionCueUi>? {
    if (cue.startMs < 0L || cue.endMs <= cue.startMs || cue.endMs - cue.startMs < 2L ||
        offset <= 0 || offset >= cue.text.length || !PivocutDomain.isValidCaptionText(cue.text)
    ) return null
    val characters = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(cue.text) }
    if (!characters.isBoundary(offset)) return null
    val first = cue.text.substring(0, offset).trim()
    val second = cue.text.substring(offset).trim()
    if (first.isEmpty() || second.isEmpty()) return null
    val total = cue.text.codePointCount(0, cue.text.length).toLong()
    val before = cue.text.codePointCount(0, offset).toLong()
    val duration = cue.endMs - cue.startMs
    val elapsed = (duration / total * before + duration % total * before / total).coerceIn(1L, duration - 1L)
    val firstTokens = first.split(Regex("\\s+"))
    val secondTokens = second.split(Regex("\\s+"))
    val exactSplit = validCaptionWords(cue.words, cue.text, cue.startMs, cue.endMs) && cue.words.isNotEmpty() &&
        cue.words.take(firstTokens.size).map { it.word } == firstTokens &&
        cue.words.drop(firstTokens.size).map { it.word } == secondTokens
    val splitMs = if (exactSplit) cue.words[firstTokens.size].startMs else cue.startMs + elapsed
    return CaptionCueUi(cue.startMs, splitMs, first, if (exactSplit) cue.words.take(firstTokens.size) else emptyList()) to
        CaptionCueUi(splitMs, cue.endMs, second, if (exactSplit) cue.words.drop(firstTokens.size) else emptyList())
}

internal fun mergeCaptions(first: CaptionCueUi, second: CaptionCueUi): CaptionCueUi? {
    if (first.startMs < 0L || first.endMs <= first.startMs || second.startMs < 0L || second.endMs <= second.startMs ||
        !PivocutDomain.isValidCaptionText(first.text) || !PivocutDomain.isValidCaptionText(second.text)
    ) return null
    val text = first.text + "\n" + second.text
    if (!PivocutDomain.isValidCaptionText(text)) return null
    val start = minOf(first.startMs, second.startMs)
    val end = maxOf(first.endMs, second.endMs)
    val words = first.words + second.words
    return CaptionCueUi(start, end, text, words.takeIf { validCaptionWords(it, text, start, end) }.orEmpty())
}

internal fun shiftCaptions(cues: List<CaptionCueUi>, deltaMs: Long, sourceDurationMs: Long): List<CaptionCueUi>? {
    if (cues.isEmpty() || cues.any { cue ->
        cue.startMs < 0L || cue.endMs <= cue.startMs || cue.endMs > sourceDurationMs ||
            deltaMs < -cue.startMs || deltaMs > sourceDurationMs - cue.endMs
    }) return null
    return cues.map { cue ->
        val valid = cue.hasValidWords()
        CaptionCueUi(cue.startMs + deltaMs, cue.endMs + deltaMs, cue.text,
            if (valid) cue.words.map { it.copy(startMs = it.startMs + deltaMs, endMs = it.endMs + deltaMs) } else emptyList(),
            if (valid) cue.wordIndices else emptyList())
    }
}
