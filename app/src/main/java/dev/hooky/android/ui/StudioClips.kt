package dev.hooky.android.ui

internal fun captionsInRange(cues: List<CaptionCueUi>, startMs: Long, endMs: Long): List<CaptionCueUi> =
    cues.mapNotNull { cue ->
        val start = maxOf(startMs, cue.startMs)
        val end = minOf(endMs, cue.endMs)
        if (start < end) cue.copy(startMs = start, endMs = end) else null
    }.groupBy { it.startMs to it.endMs }.map { (_, matches) ->
        matches.first().copy(text = matches.map { it.text }.distinct().joinToString("\n"))
    }.sortedBy { it.startMs }
