package dev.pivocut.android.ui

internal fun formatClipTime(timeMs: Long): String {
    val positiveMs = timeMs.coerceAtLeast(0L)
    val totalSeconds = positiveMs / 1_000L
    val seconds = (totalSeconds % 60L).toString().padStart(2, '0')
    val milliseconds = (positiveMs % 1_000L).toString().padStart(3, '0')
    val hours = totalSeconds / 3_600L
    val minutes = totalSeconds / 60L
    return if (hours > 0L) {
        "$hours:${(minutes % 60L).toString().padStart(2, '0')}:$seconds.$milliseconds"
    } else {
        "$minutes:$seconds.$milliseconds"
    }
}

internal fun parseClipTime(text: String): Long? {
    val fields = text.trim().split(':')
    if (fields.size !in 1..3) return null
    val secondsFields = fields.last().split('.')
    if (secondsFields.size !in 1..2) return null
    val wholeFields = fields.dropLast(1) + secondsFields.first()
    if (wholeFields.any { it.isEmpty() || it.any { character -> character !in '0'..'9' } }) return null
    val numbers = wholeFields.map { it.toLongOrNull() ?: return null }
    if (numbers.size > 1 && numbers.last() >= 60L) return null
    if (numbers.size == 3 && numbers[1] >= 60L) return null
    val fraction = secondsFields.getOrNull(1)
    if (fraction != null && (fraction.length !in 1..3 || fraction.any { it !in '0'..'9' })) return null
    val milliseconds = fraction?.padEnd(3, '0')?.toLongOrNull() ?: 0L
    var totalSeconds = 0L
    numbers.forEach { value ->
        if (totalSeconds > (Long.MAX_VALUE - value) / 60L) return null
        totalSeconds = totalSeconds * 60L + value
    }
    if (totalSeconds > (Long.MAX_VALUE - milliseconds) / 1_000L) return null
    return totalSeconds * 1_000L + milliseconds
}

internal fun shiftClipTime(currentMs: Long, deltaMs: Long, minimumMs: Long, maximumMs: Long): Long {
    require(minimumMs >= 0L && maximumMs >= minimumMs)
    val bounded = currentMs.coerceIn(minimumMs, maximumMs)
    return when {
        deltaMs > maximumMs - bounded -> maximumMs
        deltaMs < minimumMs - bounded -> minimumMs
        else -> bounded + deltaMs
    }
}

internal fun trimClipAtPosition(clip: HookSuggestion, positionMs: Long, trimStart: Boolean): HookSuggestion? {
    if (clip.startMs < 0L || clip.endMs <= clip.startMs || positionMs < 0L || positionMs > clip.endMs - clip.startMs) return null
    val boundary = clip.startMs + positionMs
    return if (trimStart) {
        if (boundary >= clip.endMs) null else clip.copy(startMs = boundary)
    } else {
        if (boundary <= clip.startMs) null else clip.copy(endMs = boundary)
    }
}
