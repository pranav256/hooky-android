package dev.pivocut.android.media

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.roundToInt

data class CaptionWord(val startMs: Long, val endMs: Long, val word: String)

data class TimedOverlay(
    val kind: String = "text", val text: String = "",
    val start: Float = 0f, val end: Float = 3f,
    val x: Float = .5f, val y: Float = .2f, val size: Float = 60f,
    val color: String = "#FFFFFF", val opacity: Float = 1f, val animation: String = "none",
)

data class MotionKeyframe(val time: Float, val zoom: Float = 1f, val x: Float = .5f, val y: Float = .5f)
data class EditSegment(val start: Float, val end: Float, val source: String = "")
data class MediaTrack(
    val kind: String = "video", val source: String = "", val sourceStart: Float = 0f,
    val start: Float = 0f, val end: Float = 3f,
    val x: Float = .5f, val y: Float = .5f, val width: Float = .4f,
    val volume: Float = 1f, val opacity: Float = 1f,
)

internal val captionAnimations = setOf("none", "pop", "bounce", "slide", "scale")
internal val stickerNames = setOf("star", "heart", "arrow", "spark")
internal fun Float.creativeRange(low: Float, high: Float) = isFinite() && this in low..high
internal fun Float.mediaTimeMs() = (toDouble() * 1000.0).roundToLong()
internal fun editorArgb(color: Int, opacity: Float): Int =
    ((opacity * 255f).roundToInt().coerceIn(0, 255) shl 24) or (color and 0x00ffffff)
internal fun String.creativeText(limit: Int) = codePointCount(0, length) <= limit &&
    none { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }
internal fun String.creativeColor() = Regex("#[0-9a-fA-F]{6}").matches(this)
private fun String.localMediaSource() = isEmpty() ||
    ((startsWith("content://") || startsWith("file://") || !contains("://")) && creativeText(2048))

internal fun validCaptionWords(words: List<CaptionWord>, text: String, startMs: Long, endMs: Long): Boolean {
    if (words.isEmpty()) return true
    val tokens = text.trim().split(Regex("\\s+"))
    return words.size <= 200 && words.map { it.word } == tokens && words.all {
        it.startMs >= startMs && it.endMs > it.startMs && it.endMs <= endMs && it.word.creativeText(1000)
    } && words.zipWithNext().all { (a, b) -> a.endMs <= b.startMs }
}

internal fun validExportCaptionWords(cue: ExportCaptionCue): Boolean {
    if (cue.wordIndices.isEmpty()) return validCaptionWords(cue.words, cue.text, cue.startMs, cue.endMs)
    val tokens = cue.text.trim().split(Regex("\\s+"))
    return cue.wordIndices.size == cue.words.size && cue.wordIndices.zipWithNext().all { (a, b) -> a < b } &&
        cue.words.zip(cue.wordIndices).all { (word, index) -> index in tokens.indices && word.word == tokens[index] &&
            word.startMs >= cue.startMs && word.endMs > word.startMs && word.endMs <= cue.endMs } &&
        cue.words.zipWithNext().all { (a, b) -> a.endMs <= b.startMs }
}

internal fun clipExportCaption(cue: ExportCaptionCue, startMs: Long, endMs: Long, offsetMs: Long = 0L): ExportCaptionCue? {
    val start = maxOf(cue.startMs, startMs)
    val end = minOf(cue.endMs, endMs)
    if (end <= start) return null
    val retained = cue.words.withIndex().filter { it.value.endMs > start && it.value.startMs < end }
    val words = retained.map { (_, word) -> word.copy(startMs = maxOf(start, word.startMs) + offsetMs,
        endMs = minOf(end, word.endMs) + offsetMs) }
    val indices = retained.map { cue.wordIndices.getOrNull(it.index) ?: it.index }
    val complete = indices == cue.text.trim().split(Regex("\\s+")).indices.toList()
    return cue.copy(startMs = start + offsetMs, endMs = end + offsetMs, words = words,
        wordIndices = if (complete || indices.isEmpty()) emptyList() else indices)
}

internal data class CaptionWordFragment(val start: Int, val end: Int, val wordIndex: Int)
internal fun captionWordFragments(text: String, lines: List<String>): List<List<CaptionWordFragment>> {
    val tokens = text.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    if (tokens.joinToString("") != lines.joinToString("").filterNot(Char::isWhitespace)) return lines.map { emptyList() }
    var word = 0
    var used = 0
    return lines.map { line -> buildList {
        Regex("\\S+").findAll(line).forEach { token ->
            var cursor = token.range.first
            while (cursor <= token.range.last && word < tokens.size) {
                val count = minOf(tokens[word].length - used, token.range.last + 1 - cursor)
                add(CaptionWordFragment(cursor, cursor + count, word))
                cursor += count; used += count
                if (used == tokens[word].length) { word++; used = 0 }
            }
        }
    } }
}

internal fun List<CaptionWord>.toWordsJson() = JSONArray().apply {
    forEach { put(JSONObject().put("start", it.startMs / 1000.0).put("end", it.endMs / 1000.0).put("word", it.word)) }
}

internal fun JSONObject.readCaptionWords(): List<CaptionWord> = objects("words", 200).map {
    fun time(key: String): Long {
        val seconds = (it.get(key) as? Number)?.toDouble() ?: throw IllegalArgumentException("Word timing must be numeric.")
        require(seconds.isFinite() && seconds in 0.0..86400.0) { "Word timing is invalid." }
        return (seconds * 1000.0).roundToLong()
    }
    CaptionWord(time("start"), time("end"), it.creativeString("word", ""))
}

internal fun JSONObject.readCaptionWordIndices(): List<Int> {
    if (!has("word_indices")) return emptyList()
    val values = getJSONArray("word_indices")
    require(values.length() <= 200) { "Too many caption word indices." }
    return List(values.length()) { index ->
        val value = values.get(index)
        require(value is Number && value.toDouble() == value.toInt().toDouble()) { "Word indices must be integers." }
        value.toInt()
    }
}

internal fun creativeValidation(effects: ClipEffects): String? = with(effects) {
    when {
        overlays.size > 24 || keyframes.size > 64 || segments.size > 12 || tracks.size > 12 -> "This edit has too many layers, keyframes or segments."
        transition !in setOf("cut", "fade", "slide") || !transitionDuration.creativeRange(.05f, 2f) -> "Choose a cut, fade or slide transition between 0.05 and 2 seconds."
        overlays.any { layer ->
            layer.kind !in setOf("text", "emoji", "sticker") || !layer.text.creativeText(120) || layer.text.isBlank() ||
                (layer.kind == "sticker" && layer.text !in stickerNames) || !layer.start.creativeRange(0f, 86400f) ||
                !layer.end.creativeRange(0f, 86400f) || layer.end <= layer.start || !layer.x.creativeRange(0f, 1f) ||
                !layer.y.creativeRange(0f, 1f) || !layer.size.creativeRange(24f, 240f) || !layer.color.creativeColor() ||
                !layer.opacity.creativeRange(0f, 1f) || layer.animation !in captionAnimations
        } -> "A timed overlay has invalid text, timing, position or appearance."
        keyframes.any { !it.time.creativeRange(0f, 86400f) || !it.zoom.creativeRange(1f, 3f) ||
            !it.x.creativeRange(0f, 1f) || !it.y.creativeRange(0f, 1f) } ||
            keyframes.zipWithNext().any { (a, b) -> a.time >= b.time } -> "Motion keyframes need increasing times and valid framing."
        segments.any { !it.start.creativeRange(0f, 86400f) || !it.end.creativeRange(0f, 86400f) ||
            it.end <= it.start || !it.source.localMediaSource() } -> "A sequence segment has invalid timing or source."
        tracks.any { !it.start.creativeRange(0f, 86400f) || !it.end.creativeRange(0f, 86400f) || it.end <= it.start ||
            !it.sourceStart.creativeRange(0f, 86400f) || it.kind !in setOf("video", "audio") || !it.source.localMediaSource() ||
            !it.x.creativeRange(0f, 1f) || !it.y.creativeRange(0f, 1f) || !it.width.creativeRange(.1f, 1f) ||
            !it.volume.creativeRange(0f, 2f) || !it.opacity.creativeRange(0f, 1f) } -> "A media track has invalid timing, source or appearance."
        else -> null
    }
}

internal fun ClipEffects.outputDurationMs(baseDurationMs: Long): Long =
    if (segments.isEmpty()) baseDurationMs else segments.sumOf { it.end.mediaTimeMs() - it.start.mediaTimeMs() }

// Keep each source cue once, even if multiple cuts replay it. End times are exclusive.
internal fun ClipEffects.captionRanges(startMs: Long, endMs: Long, sourceUri: String?): List<LongRange> {
    val ranges = mutableListOf(startMs..endMs)
    for (cut in segments) {
        if (cut.source.isEmpty() || cut.source == sourceUri) ranges += cut.start.mediaTimeMs()..cut.end.mediaTimeMs()
    }
    if (ranges.size == 1) return ranges
    val merged = mutableListOf<LongRange>()
    for (range in ranges.sortedBy { it.first }) {
        val previous = merged.lastOrNull()
        if (previous == null || range.first > previous.last) merged += range
        else merged[merged.lastIndex] = previous.first..maxOf(previous.last, range.last)
    }
    return merged
}

internal fun ClipEffects.timelineError(baseDurationMs: Long): String? {
    validationError()?.let { return it }
    val duration = outputDurationMs(baseDurationMs)
    fun outside(start: Float, end: Float) = end.mediaTimeMs() !in (start.mediaTimeMs() + 1)..duration
    return when {
        duration <= 0L || segments.any { it.end.mediaTimeMs() <= it.start.mediaTimeMs() } ->
            "Sequence segments must contain at least one millisecond."
        overlays.any { outside(it.start, it.end) } || tracks.any { outside(it.start, it.end) } ->
            "Layers must last at least one millisecond and stay inside the output timeline."
        keyframes.any { it.time.mediaTimeMs() > duration } -> "Motion keyframes must stay inside the output timeline."
        else -> null
    }
}

internal fun compositionSourceTimeMs(clipStartMs: Long, timeMs: Long, effects: ClipEffects): Long {
    var position = max(0L, timeMs)
    effects.segments.forEach {
        val duration = it.end.mediaTimeMs() - it.start.mediaTimeMs()
        if (position < duration) return it.start.mediaTimeMs() + position
        position -= duration
    }
    return if (effects.segments.isEmpty()) clipStartMs + position
        else effects.segments.last().end.mediaTimeMs()
}

internal data class MotionState(val zoom: Float, val x: Float, val y: Float)
internal fun String.emphasisToken() = lowercase().trim { !it.isLetterOrDigit() }
internal fun SubtitleLayout.emphasisTokens() = emphasisWords.split(Regex("[\\s,]+")).map { it.emphasisToken() }
    .filter(String::isNotEmpty).toSet()

internal data class MediaTrackFrame(val width: Int, val height: Int, val x: Float, val y: Float)
internal fun mediaTrackFrame(track: MediaTrack, sourceWidth: Int, sourceHeight: Int): MediaTrackFrame {
    require(sourceWidth > 0 && sourceHeight > 0)
    val ratio = sourceWidth.toFloat() / sourceHeight
    val width = minOf(OUTPUT_WIDTH * track.width, OUTPUT_HEIGHT * ratio).coerceAtLeast(2f).toInt().let { it - it % 2 }
    val height = (width / ratio).toInt().coerceIn(2, OUTPUT_HEIGHT).let { it - it % 2 }
    val halfWidth = width / (2f * OUTPUT_WIDTH); val halfHeight = height / (2f * OUTPUT_HEIGHT)
    return MediaTrackFrame(width, height, track.x.coerceIn(halfWidth, 1f - halfWidth), track.y.coerceIn(halfHeight, 1f - halfHeight))
}
internal fun ClipEffects.motionAt(time: Float, captions: List<ExportCaptionCue> = emptyList(), layout: SubtitleLayout? = null): MotionState {
    val right = keyframes.indexOfFirst { it.time >= time }
    val frame = when {
        keyframes.isEmpty() -> MotionState(zoom, .5f, .5f)
        right == 0 -> keyframes.first().let { MotionState(it.zoom, it.x, it.y) }
        right < 0 -> keyframes.last().let { MotionState(it.zoom, it.x, it.y) }
        else -> {
            val a = keyframes[right - 1]; val b = keyframes[right]
            val fraction = ((time - a.time) / (b.time - a.time)).coerceIn(0f, 1f)
            MotionState(a.zoom + (b.zoom - a.zoom) * fraction, a.x + (b.x - a.x) * fraction, a.y + (b.y - a.y) * fraction)
        }
    }
    if (!autoZoom || layout == null) return frame
    val emphasis = layout.emphasisTokens()
    val pulse = captions.flatMap { it.words }.maxOfOrNull { word ->
        if (word.word.emphasisToken() !in emphasis) 0f
        else {
            val start = word.startMs / 1000f - .1f
            val end = word.endMs / 1000f + .18f
            if (time < start || time >= end) 0f else minOf((time - start) / .1f, (end - time) / .18f, 1f).coerceAtLeast(0f)
        }
    } ?: 0f
    return frame.copy(zoom = (frame.zoom + .25f * pulse).coerceAtMost(3f))
}

internal data class CaptionMotion(val scaleX: Float = 1f, val scaleY: Float = 1f, val y: Float = 0f)
internal fun captionMotion(animation: String, elapsed: Float): CaptionMotion {
    if (elapsed >= .28f) return CaptionMotion()
    val t = elapsed.coerceAtLeast(0f) / .28f
    return when (animation) {
        "pop" -> {
            val scale = if (t < .5f) .8f + .6f * t else 1.2f - .2f * t
            CaptionMotion(scale, scale)
        }
        "bounce" -> CaptionMotion(scaleY = if (t < .11f / .28f) .7f + .45f * t / (.11f / .28f) else
            1.15f - .15f * (t - .11f / .28f) / (1f - .11f / .28f))
        "slide" -> CaptionMotion(y = -.04f * (1f - t))
        "scale" -> CaptionMotion(.65f + .35f * t, .65f + .35f * t)
        else -> CaptionMotion()
    }
}

internal fun JSONObject.putCreativeEffects(effects: ClipEffects) {
    put("auto_zoom", effects.autoZoom); put("transition", effects.transition); put("transition_duration", effects.transitionDuration)
    put("overlays", JSONArray().apply { effects.overlays.forEach { layer -> put(JSONObject().apply {
        put("kind", layer.kind); put("text", layer.text); put("start", layer.start); put("end", layer.end)
        put("x", layer.x); put("y", layer.y); put("size", layer.size); put("color", layer.color)
        put("opacity", layer.opacity); put("animation", layer.animation)
    }) } })
    put("keyframes", JSONArray().apply { effects.keyframes.forEach { put(JSONObject().put("time", it.time).put("zoom", it.zoom).put("x", it.x).put("y", it.y)) } })
    put("segments", JSONArray().apply { effects.segments.forEach { put(JSONObject().put("start", it.start).put("end", it.end).put("source", it.source)) } })
    put("tracks", JSONArray().apply { effects.tracks.forEach { track -> put(JSONObject().apply {
        put("kind", track.kind); put("source", track.source); put("source_start", track.sourceStart); put("start", track.start); put("end", track.end)
        put("x", track.x); put("y", track.y); put("width", track.width); put("volume", track.volume); put("opacity", track.opacity)
    }) } })
}

internal fun JSONObject.creativeNumber(key: String, fallback: Float): Float =
    if (!has(key)) fallback else (get(key) as? Number)?.toFloat()?.also { require(it.isFinite()) { "$key must be finite." } }
        ?: throw IllegalArgumentException("$key must be a number.")
internal fun JSONObject.creativeString(key: String, fallback: String): String =
    if (!has(key)) fallback else get(key) as? String ?: throw IllegalArgumentException("$key must be text.")
internal fun JSONObject.creativeBoolean(key: String, fallback: Boolean): Boolean =
    if (!has(key)) fallback else get(key) as? Boolean ?: throw IllegalArgumentException("$key must be true or false.")
internal fun JSONObject.objects(key: String, limit: Int): List<JSONObject> {
    if (!has(key)) return emptyList()
    val values = getJSONArray(key)
    require(values.length() <= limit) { "$key has too many entries." }
    return List(values.length()) { values.getJSONObject(it) }
}

internal fun JSONObject.readOverlays() = objects("overlays", 24).map {
    TimedOverlay(it.creativeString("kind", "text"), it.creativeString("text", ""),
        it.creativeNumber("start", 0f), it.creativeNumber("end", 3f), it.creativeNumber("x", .5f), it.creativeNumber("y", .2f),
        it.creativeNumber("size", 60f), it.creativeString("color", "#FFFFFF"), it.creativeNumber("opacity", 1f), it.creativeString("animation", "none"))
}
internal fun JSONObject.readKeyframes() = objects("keyframes", 64).map {
    MotionKeyframe(it.creativeNumber("time", 0f), it.creativeNumber("zoom", 1f), it.creativeNumber("x", .5f), it.creativeNumber("y", .5f))
}
internal fun JSONObject.readSegments() = objects("segments", 12).map {
    EditSegment(it.creativeNumber("start", 0f), it.creativeNumber("end", 0f), it.creativeString("source", ""))
}
internal fun JSONObject.readTracks() = objects("tracks", 12).map {
    MediaTrack(it.creativeString("kind", "video"), it.creativeString("source", ""), it.creativeNumber("source_start", 0f),
        it.creativeNumber("start", 0f), it.creativeNumber("end", 3f), it.creativeNumber("x", .5f), it.creativeNumber("y", .5f),
        it.creativeNumber("width", .4f), it.creativeNumber("volume", 1f), it.creativeNumber("opacity", 1f))
}
