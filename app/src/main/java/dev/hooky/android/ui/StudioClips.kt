package dev.hooky.android.ui

import java.text.BreakIterator
import java.util.Locale

internal fun captionsInRange(cues: List<CaptionCueUi>, startMs: Long, endMs: Long): List<CaptionCueUi> {
    val clipped = cues.mapNotNull { cue ->
        val start = maxOf(startMs, cue.startMs)
        val end = minOf(endMs, cue.endMs)
        when {
            start >= end -> null
            start == cue.startMs && end == cue.endMs -> cue
            else -> cue.copy(startMs = start, endMs = end)
        }
    }
    // Strictly increasing starts rule out duplicate timings and already give playback order.
    if ((1 until clipped.size).all { clipped[it - 1].startMs < clipped[it].startMs }) return clipped
    return clipped.groupBy { it.startMs to it.endMs }.map { (_, matches) ->
        if (matches.size == 1) matches.first()
        else matches.first().copy(text = matches.map { it.text }.distinct().joinToString("\n"))
    }.sortedBy { it.startMs }
}

internal fun nextCaptionStartMs(cues: List<CaptionCueUi>, startMs: Long, endMs: Long): Long? {
    val next = captionsInRange(cues, startMs, endMs).maxOfOrNull { it.endMs } ?: startMs
    return next.takeIf { it < endMs }
}

internal fun splitCaption(cue: CaptionCueUi, offset: Int): Pair<CaptionCueUi, CaptionCueUi>? {
    if (cue.startMs < 0L || cue.endMs <= cue.startMs || cue.endMs - cue.startMs < 2L ||
        offset <= 0 || offset >= cue.text.length || !HookyDomain.isValidCaptionText(cue.text)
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
    val splitMs = cue.startMs + elapsed
    return cue.copy(endMs = splitMs, text = first) to cue.copy(startMs = splitMs, text = second)
}

internal fun mergeCaptions(first: CaptionCueUi, second: CaptionCueUi): CaptionCueUi? {
    if (first.startMs < 0L || first.endMs <= first.startMs || second.startMs < 0L || second.endMs <= second.startMs ||
        !HookyDomain.isValidCaptionText(first.text) || !HookyDomain.isValidCaptionText(second.text)
    ) return null
    val text = first.text + "\n" + second.text
    if (!HookyDomain.isValidCaptionText(text)) return null
    return CaptionCueUi(minOf(first.startMs, second.startMs), maxOf(first.endMs, second.endMs), text)
}

internal fun shiftCaptions(cues: List<CaptionCueUi>, deltaMs: Long, sourceDurationMs: Long): List<CaptionCueUi>? {
    if (cues.isEmpty() || cues.any { cue ->
        cue.startMs < 0L || cue.endMs <= cue.startMs || cue.endMs > sourceDurationMs ||
            deltaMs < -cue.startMs || deltaMs > sourceDurationMs - cue.endMs
    }) return null
    return cues.map { it.copy(startMs = it.startMs + deltaMs, endMs = it.endMs + deltaMs) }
}
