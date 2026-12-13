package dev.hooky.android.ui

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
