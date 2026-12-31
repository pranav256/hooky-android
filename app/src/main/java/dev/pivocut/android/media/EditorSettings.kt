package dev.pivocut.android.media

import org.json.JSONObject

data class SubtitleLayout(
    val fontSize: Float = 60f,
    val bold: Boolean = true,
    val textColor: String = "#FFFFFF",
    val outlineColor: String = "#000000",
    val outlineWidth: Float = 5f,
    val backgroundColor: String = "#000000",
    val backgroundOpacity: Float = 0f,
    val position: String = "bottom",
    val marginX: Float = 0.08f,
    val marginY: Float = 0.12f,
    val animation: String = "none",
    val highlightWords: Boolean = false,
    val highlightColor: String = "#FFD93D",
    val emphasisWords: String = "",
    val emphasisColor: String = "#FFD93D",
) {
    internal fun validationError(): String? = when {
        !fontSize.within(24f, 100f) -> "Subtitle size must be between 24 and 100."
        !outlineWidth.within(0f, 10f) -> "Subtitle outline must be between 0 and 10."
        !backgroundOpacity.within(0f, 1f) -> "Subtitle background opacity must be between 0 and 1."
        !marginX.within(0.04f, 0.25f) -> "Horizontal subtitle margin must be between 4% and 25%."
        !marginY.within(0.04f, 0.35f) -> "Vertical subtitle margin must be between 4% and 35%."
        !textColor.isEditorColor() || !outlineColor.isEditorColor() || !backgroundColor.isEditorColor() -> "Subtitle colors must use #RRGGBB."
        position !in textPositions -> "Subtitle position must be top, middle, or bottom."
        animation !in captionAnimations -> "Choose a supported caption animation."
        !highlightColor.creativeColor() || !emphasisColor.creativeColor() -> "Caption highlight colors must use #RRGGBB."
        !emphasisWords.creativeText(300) -> "Emphasis words must be at most 300 characters without control characters."
        else -> null
    }

    internal fun toJson() = JSONObject().apply {
        require(validationError() == null) { validationError().orEmpty() }
        put("font_size", fontSize); put("bold", bold); put("text_color", textColor)
        put("outline_color", outlineColor); put("outline_width", outlineWidth)
        put("background_color", backgroundColor); put("background_opacity", backgroundOpacity)
        put("position", position); put("margin_x", marginX); put("margin_y", marginY)
        put("animation", animation); put("highlight_words", highlightWords); put("highlight_color", highlightColor)
        put("emphasis_words", emphasisWords); put("emphasis_color", emphasisColor)
    }

    companion object {
        internal fun fromJson(value: JSONObject): SubtitleLayout = SubtitleLayout(
            fontSize = value.number("font_size", 60f),
            bold = if (value.has("bold")) value.get("bold") as? Boolean
                ?: throw IllegalArgumentException("Subtitle bold must be true or false.") else true,
            textColor = value.text("text_color", "#FFFFFF"),
            outlineColor = value.text("outline_color", "#000000"),
            outlineWidth = value.number("outline_width", 5f),
            backgroundColor = value.text("background_color", "#000000"),
            backgroundOpacity = value.number("background_opacity", 0f),
            position = value.text("position", "bottom"),
            marginX = value.number("margin_x", 0.08f),
            marginY = value.number("margin_y", 0.12f),
            animation = value.creativeString("animation", "none"),
            highlightWords = value.creativeBoolean("highlight_words", false),
            highlightColor = value.creativeString("highlight_color", "#FFD93D"),
            emphasisWords = value.creativeString("emphasis_words", ""),
            emphasisColor = value.creativeString("emphasis_color", "#FFD93D"),
        ).also { require(it.validationError() == null) { it.validationError().orEmpty() } }
    }
}

internal fun subtitlePresetLayout(style: String): SubtitleLayout {
    val base = SubtitleLayout(marginY = 520f / 1920f)
    return when (style) {
        "clean" -> base.copy(fontSize = 46f, bold = false, outlineColor = "#101010", outlineWidth = 3f, marginY = 560f / 1920f)
        "minimal" -> base.copy(fontSize = 50f, bold = false, textColor = "#F0F0F0", outlineColor = "#151515", outlineWidth = 2f, marginY = 540f / 1920f)
        "yellow" -> base.copy(fontSize = 54f, textColor = "#FFE500", outlineWidth = 4f)
        "gold", "titanium" -> base.copy(fontSize = 62f, textColor = "#E5C07B")
        "emerald" -> base.copy(fontSize = 58f, textColor = "#34D399")
        "crimson" -> base.copy(fontSize = 64f, textColor = "#F43F5E", outlineWidth = 6f)
        else -> base.copy(fontSize = 68f, textColor = "#FFD93D", outlineWidth = 7f)
    }
}

data class ClipEffects(
    val zoom: Float = 1f,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val videoFadeIn: Float = 0f,
    val videoFadeOut: Float = 0f,
    val audioFadeIn: Float = 0f,
    val audioFadeOut: Float = 0f,
    val audioVolume: Float = 1f,
    val textOverlay: String = "",
    val textPosition: String = "top",
    val overlays: List<TimedOverlay> = emptyList(),
    val keyframes: List<MotionKeyframe> = emptyList(),
    val autoZoom: Boolean = false,
    val segments: List<EditSegment> = emptyList(),
    val transition: String = "cut",
    val transitionDuration: Float = .3f,
    val tracks: List<MediaTrack> = emptyList(),
) {
    internal fun validationError(): String? = when {
        !zoom.within(1f, 3f) -> "Zoom must be between 1 and 3."
        !brightness.within(-1f, 1f) -> "Brightness must be between -1 and 1."
        !contrast.within(0f, 2f) || !saturation.within(0f, 2f) -> "Contrast and saturation must be between 0 and 2."
        !audioVolume.within(0f, 2f) -> "Audio volume must be between 0 and 2."
        listOf(videoFadeIn, videoFadeOut, audioFadeIn, audioFadeOut).any { !it.within(0f, 5f) } -> "Fades must be between 0 and 5 seconds."
        textOverlay.codePointCount(0, textOverlay.length) > 120 ||
            textOverlay.any { it.isISOControl() && it != '\n' && it != '\t' && it != '\r' } -> "Overlay text must be at most 120 characters without control characters."
        textPosition !in textPositions -> "Text position must be top, middle, or bottom."
        else -> creativeValidation(this)
    }

    internal fun forDuration(durationMs: Long): ClipEffects {
        require(durationMs > 0L)
        val seconds = durationMs / 1_000f
        val boundedKeys = if (keyframes.lastOrNull()?.time?.let { it > seconds } == true) {
            val boundary = motionAt(seconds)
            keyframes.filter { it.time < seconds } + MotionKeyframe(seconds, boundary.zoom, boundary.x, boundary.y)
        } else keyframes
        return copy(videoFadeIn = minOf(videoFadeIn, seconds), videoFadeOut = minOf(videoFadeOut, seconds),
            audioFadeIn = minOf(audioFadeIn, seconds), audioFadeOut = minOf(audioFadeOut, seconds),
            keyframes = boundedKeys,
            overlays = overlays.filter { it.start.mediaTimeMs() < durationMs }.map { it.copy(end = minOf(it.end, seconds)) },
            tracks = tracks.filter { it.start.mediaTimeMs() < durationMs }.map { it.copy(end = minOf(it.end, seconds)) })
    }

    internal fun toJson() = JSONObject().apply {
        require(validationError() == null) { validationError().orEmpty() }
        put("zoom", zoom); put("brightness", brightness); put("contrast", contrast); put("saturation", saturation)
        put("video_fade_in", videoFadeIn); put("video_fade_out", videoFadeOut)
        put("audio_fade_in", audioFadeIn); put("audio_fade_out", audioFadeOut); put("audio_volume", audioVolume)
        put("text_overlay", textOverlay); put("text_position", textPosition)
        putCreativeEffects(this@ClipEffects)
    }

    companion object {
        internal fun fromJson(value: JSONObject): ClipEffects = ClipEffects(
            zoom = value.number("zoom", 1f), brightness = value.number("brightness", 0f),
            contrast = value.number("contrast", 1f), saturation = value.number("saturation", 1f),
            videoFadeIn = value.number("video_fade_in", 0f), videoFadeOut = value.number("video_fade_out", 0f),
            audioFadeIn = value.number("audio_fade_in", 0f), audioFadeOut = value.number("audio_fade_out", 0f),
            audioVolume = value.number("audio_volume", 1f), textOverlay = value.text("text_overlay", ""),
            textPosition = value.text("text_position", "top"),
            overlays = value.readOverlays(), keyframes = value.readKeyframes(),
            autoZoom = value.creativeBoolean("auto_zoom", false), segments = value.readSegments(),
            transition = value.creativeString("transition", "cut"),
            transitionDuration = value.creativeNumber("transition_duration", .3f), tracks = value.readTracks(),
        ).also { require(it.validationError() == null) { it.validationError().orEmpty() } }
    }
}

internal fun JSONObject.readSubtitleLayout(): SubtitleLayout? =
    if (!has("subtitle_layout") || isNull("subtitle_layout")) null else SubtitleLayout.fromJson(getJSONObject("subtitle_layout"))

internal fun JSONObject.readClipEffects(): ClipEffects =
    if (!has("effects") || isNull("effects")) ClipEffects() else ClipEffects.fromJson(getJSONObject("effects"))

internal fun JSONObject.putEditorSettings(layout: SubtitleLayout?, effects: ClipEffects): JSONObject = apply {
    put("subtitle_layout", layout?.toJson() ?: JSONObject.NULL)
    put("effects", effects.toJson())
}

internal fun fadeFactor(timeUs: Long, durationMs: Long, fadeIn: Float, fadeOut: Float): Float {
    val durationUs = durationMs * 1_000.0
    val time = timeUs.toDouble().coerceIn(0.0, durationUs)
    val start = if (fadeIn > 0f) (time / (fadeIn * 1_000_000.0)).coerceAtMost(1.0) else 1.0
    val end = if (fadeOut > 0f) ((durationUs - time) / (fadeOut * 1_000_000.0)).coerceAtMost(1.0) else 1.0
    return (start * end).toFloat()
}

private val textPositions = setOf("top", "middle", "bottom")
private val editorColor = Regex("#[0-9a-fA-F]{6}")
private fun String.isEditorColor() = editorColor.matches(this)
private fun Float.within(min: Float, max: Float) = isFinite() && this in min..max
private fun JSONObject.number(key: String, default: Float): Float {
    if (!has(key)) return default
    val value = get(key) as? Number ?: throw IllegalArgumentException("$key must be a number.")
    return value.toFloat().also { require(it.isFinite()) { "$key must be finite." } }
}
private fun JSONObject.text(key: String, default: String): String =
    if (!has(key)) default else get(key) as? String ?: throw IllegalArgumentException("$key must be text.")
