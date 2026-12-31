package dev.pivocut.android.ui

import android.content.Context
import dev.pivocut.android.media.ClipEffects
import dev.pivocut.android.media.CaptionWord
import dev.pivocut.android.media.captionAnimations
import dev.pivocut.android.media.SubtitleLayout
import dev.pivocut.android.media.subtitlePresetLayout
import dev.pivocut.android.storage.ProjectRecord
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.roundToInt

internal const val MIN_SUBTITLE_FONT_SIZE = 24f
internal const val MAX_SUBTITLE_FONT_SIZE = 100f
internal const val MIN_OUTLINE_WIDTH = 0f
internal const val MAX_OUTLINE_WIDTH = 10f
internal const val MIN_BACKGROUND_OPACITY = 0f
internal const val MAX_BACKGROUND_OPACITY = 1f
internal const val MIN_SUBTITLE_MARGIN = 0.04f
internal const val MAX_SUBTITLE_MARGIN_X = 0.25f
internal const val MAX_SUBTITLE_MARGIN_Y = 0.35f

internal const val MIN_EFFECT_ZOOM = 1f
internal const val MAX_EFFECT_ZOOM = 3f
internal const val MIN_EFFECT_BRIGHTNESS = -1f
internal const val MAX_EFFECT_BRIGHTNESS = 1f
internal const val MIN_EFFECT_COLOR_FACTOR = 0f
internal const val MAX_EFFECT_COLOR_FACTOR = 2f
internal const val MIN_EFFECT_FADE_SECONDS = 0f
internal const val MAX_EFFECT_FADE_SECONDS = 5f
internal const val MIN_EFFECT_AUDIO_VOLUME = 0f
internal const val MAX_EFFECT_AUDIO_VOLUME = 2f
internal const val MAX_OVERLAY_TEXT_LENGTH = 120

internal val VALID_TEXT_POSITIONS = listOf("top", "middle", "bottom")

internal data class CaptionDraft(
    val id: Long,
    val start: String,
    val end: String,
    val text: String,
    val words: List<CaptionWord> = emptyList(),
    val wordIndices: List<Int> = emptyList(),
) {
    val startMs: Long? = parseClipTime(start)
    val endMs: Long? = parseClipTime(end)
    val cue: CaptionCueUi? = if (startMs != null && endMs != null) CaptionCueUi(startMs, endMs, text, words, wordIndices) else null

    fun withCue(cue: CaptionCueUi): CaptionDraft =
        copy(start = formatClipTime(cue.startMs), end = formatClipTime(cue.endMs), text = cue.text, words = cue.words, wordIndices = cue.wordIndices)
}

internal data class EditorSnapshot(
    val title: String,
    val start: String,
    val end: String,
    val framing: String,
    val cropX: Float,
    val cropY: Float,
    val captionStyle: String,
    val captions: List<CaptionDraft>,
    val subtitleLayout: SubtitleLayout?,
    val textColorInput: String,
    val outlineColorInput: String,
    val backgroundColorInput: String,
    val effects: ClipEffects,
    val overlayTextInput: String,
) {
    fun withCaptionStyle(style: String): EditorSnapshot {
        val layout = subtitleLayout ?: subtitlePresetLayout(style)
        return copy(
            captionStyle = style,
            textColorInput = layout.textColor,
            outlineColorInput = layout.outlineColor,
            backgroundColorInput = layout.backgroundColor,
        )
    }

    fun timelineCaptions(sourceDurationMs: Long): List<CaptionDraft> =
        captions.filter { timingError(it.startMs, it.endMs, sourceDurationMs) == null }.sortedBy { it.startMs }

    companion object {
        fun fromHook(project: ProjectRecord, hook: HookSuggestion): EditorSnapshot {
            val layout = hook.subtitleLayout?.let(::clampSubtitleLayout)
            val fallbackLayout = layout ?: subtitlePresetLayout(project.captionStyle)
            val safeEffects = clampClipEffects(hook.effects)
            return EditorSnapshot(
                title = hook.title,
                start = formatClipTime(hook.startMs),
                end = formatClipTime(hook.endMs),
                framing = if (project.framing == "fit") "fit" else "center",
                cropX = hook.cropX.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f,
                cropY = hook.cropY.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f,
                captionStyle = project.captionStyle,
                captions = hook.captions.mapIndexed { index, cue ->
                    CaptionDraft(index.toLong(), formatClipTime(cue.startMs), formatClipTime(cue.endMs), cue.text, cue.words, cue.wordIndices)
                },
                subtitleLayout = layout,
                textColorInput = fallbackLayout.textColor,
                outlineColorInput = fallbackLayout.outlineColor,
                backgroundColorInput = fallbackLayout.backgroundColor,
                effects = safeEffects,
                overlayTextInput = safeEffects.textOverlay,
            )
        }
    }
}

internal fun timingError(startMs: Long?, endMs: Long?, sourceDurationMs: Long): String? = when {
    startMs == null || endMs == null -> "Enter a valid time, such as 1:23.450."
    startMs >= endMs -> "End must be after start."
    endMs > sourceDurationMs -> "Keep the time range within the source video."
    else -> null
}

internal data class EditorHistoryState<T>(
    val current: T,
    val past: List<T> = emptyList(),
    val future: List<T> = emptyList(),
    val activeCoalesceKey: String? = null,
    val dragBaseline: T? = null,
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    val canUndo: Boolean get() = (dragBaseline != null && dragBaseline != current) || past.isNotEmpty()
    val canRedo: Boolean get() = dragBaseline == null && future.isNotEmpty()

    fun commit(next: T, coalesceKey: String? = null): EditorHistoryState<T> {
        if (dragBaseline != null) {
            return finishTransient().commit(next, coalesceKey)
        }
        if (next == current) return this
        if (coalesceKey != null && coalesceKey == activeCoalesceKey && past.isNotEmpty()) {
            if (next == past.last()) {
                return copy(
                    past = past.dropLast(1),
                    current = next,
                    future = emptyList(),
                    activeCoalesceKey = null,
                )
            }
            return copy(current = next, future = emptyList())
        }
        val trimmedPast = (past + current).takeLast(maxEntries.coerceAtLeast(1))
        return copy(
            past = trimmedPast,
            current = next,
            future = emptyList(),
            activeCoalesceKey = coalesceKey,
        )
    }

    fun updateTransient(next: T): EditorHistoryState<T> {
        val baseline = dragBaseline ?: current
        return copy(current = next, dragBaseline = baseline, activeCoalesceKey = null)
    }

    fun finishTransient(): EditorHistoryState<T> {
        val baseline = dragBaseline ?: return this
        if (current == baseline) return copy(dragBaseline = null)
        val trimmedPast = (past + baseline).takeLast(maxEntries.coerceAtLeast(1))
        return copy(
            past = trimmedPast,
            future = emptyList(),
            dragBaseline = null,
            activeCoalesceKey = null,
        )
    }

    fun undo(): EditorHistoryState<T> {
        if (dragBaseline != null) {
            val baseline = dragBaseline
            return if (baseline != current) {
                copy(
                    current = baseline,
                    future = listOf(current) + future,
                    dragBaseline = null,
                    activeCoalesceKey = null,
                )
            } else {
                copy(dragBaseline = null).undo()
            }
        }
        if (past.isEmpty()) return this
        val previous = past.last()
        return copy(
            past = past.dropLast(1),
            current = previous,
            future = listOf(current) + future,
            activeCoalesceKey = null,
        )
    }

    fun redo(): EditorHistoryState<T> {
        if (dragBaseline != null || future.isEmpty()) return this
        val next = future.first()
        val trimmedPast = (past + current).takeLast(maxEntries.coerceAtLeast(1))
        return copy(
            past = trimmedPast,
            current = next,
            future = future.drop(1),
            activeCoalesceKey = null,
        )
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 60
    }
}

internal fun normalizeHexColor(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.length != 7 || trimmed[0] != '#') return null
    for (i in 1 until 7) {
        val ch = trimmed[i]
        val isHex = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
        if (!isHex) return null
    }
    return trimmed.uppercase(Locale.ROOT)
}

internal fun isValidHexColor(input: String): Boolean = normalizeHexColor(input) != null

internal fun isValidOverlayText(text: String): Boolean =
    ClipEffects(textOverlay = text).validationError() == null

internal fun normalizePosition(position: String, fallback: String): String =
    position.trim().lowercase(Locale.ROOT).takeIf { it in VALID_TEXT_POSITIONS } ?: fallback

internal fun clampSubtitleLayout(layout: SubtitleLayout): SubtitleLayout = layout.copy(
    fontSize = roundToStep(layout.fontSize, 1f, MIN_SUBTITLE_FONT_SIZE, MAX_SUBTITLE_FONT_SIZE),
    bold = layout.bold,
    textColor = normalizeHexColor(layout.textColor) ?: "#FFFFFF",
    outlineColor = normalizeHexColor(layout.outlineColor) ?: "#000000",
    outlineWidth = roundToStep(layout.outlineWidth, 0.5f, MIN_OUTLINE_WIDTH, MAX_OUTLINE_WIDTH),
    backgroundColor = normalizeHexColor(layout.backgroundColor) ?: "#000000",
    backgroundOpacity = roundToStep(layout.backgroundOpacity, 0.05f, MIN_BACKGROUND_OPACITY, MAX_BACKGROUND_OPACITY),
    position = normalizePosition(layout.position, "bottom"),
    marginX = roundToStep(layout.marginX, 0.01f, MIN_SUBTITLE_MARGIN, MAX_SUBTITLE_MARGIN_X),
    marginY = roundToStep(layout.marginY, 0.01f, MIN_SUBTITLE_MARGIN, MAX_SUBTITLE_MARGIN_Y),
)

internal fun clampClipEffects(effects: ClipEffects): ClipEffects = effects.copy(
    zoom = roundToStep(effects.zoom, 0.05f, MIN_EFFECT_ZOOM, MAX_EFFECT_ZOOM),
    brightness = roundToStep(effects.brightness, 0.05f, MIN_EFFECT_BRIGHTNESS, MAX_EFFECT_BRIGHTNESS),
    contrast = roundToStep(effects.contrast, 0.05f, MIN_EFFECT_COLOR_FACTOR, MAX_EFFECT_COLOR_FACTOR),
    saturation = roundToStep(effects.saturation, 0.05f, MIN_EFFECT_COLOR_FACTOR, MAX_EFFECT_COLOR_FACTOR),
    videoFadeIn = roundToStep(effects.videoFadeIn, 0.1f, MIN_EFFECT_FADE_SECONDS, MAX_EFFECT_FADE_SECONDS),
    videoFadeOut = roundToStep(effects.videoFadeOut, 0.1f, MIN_EFFECT_FADE_SECONDS, MAX_EFFECT_FADE_SECONDS),
    audioVolume = roundToStep(effects.audioVolume, 0.05f, MIN_EFFECT_AUDIO_VOLUME, MAX_EFFECT_AUDIO_VOLUME),
    audioFadeIn = roundToStep(effects.audioFadeIn, 0.1f, MIN_EFFECT_FADE_SECONDS, MAX_EFFECT_FADE_SECONDS),
    audioFadeOut = roundToStep(effects.audioFadeOut, 0.1f, MIN_EFFECT_FADE_SECONDS, MAX_EFFECT_FADE_SECONDS),
    textOverlay = sanitizeOverlayText(effects.textOverlay),
    textPosition = normalizePosition(effects.textPosition, "top"),
)

internal fun sanitizeOverlayText(text: String): String {
    val clean = text.filterNot { it.isISOControl() && it !in "\n\t\r" }
    return if (clean.codePointCount(0, clean.length) > MAX_OVERLAY_TEXT_LENGTH) {
        clean.substring(0, clean.offsetByCodePoints(0, MAX_OVERLAY_TEXT_LENGTH))
    } else clean
}

internal fun validateSubtitleLayoutInputs(snapshot: EditorSnapshot): String? {
    if (snapshot.subtitleLayout == null) return null
    if (!isValidHexColor(snapshot.textColorInput)) {
        return "Subtitle text color must be a hex color like #FFFFFF."
    }
    if (!isValidHexColor(snapshot.outlineColorInput)) {
        return "Subtitle outline color must be a hex color like #000000."
    }
    if (!isValidHexColor(snapshot.backgroundColorInput)) {
        return "Subtitle background color must be a hex color like #000000."
    }
    val layout = snapshot.subtitleLayout
    if (layout.position !in VALID_TEXT_POSITIONS) {
        return "Subtitle position must be top, middle, or bottom."
    }
    if (!layout.fontSize.isFinite() || layout.fontSize !in MIN_SUBTITLE_FONT_SIZE..MAX_SUBTITLE_FONT_SIZE) {
        return "Subtitle font size must be between 24 and 100."
    }
    if (!layout.outlineWidth.isFinite() || layout.outlineWidth !in MIN_OUTLINE_WIDTH..MAX_OUTLINE_WIDTH) {
        return "Subtitle outline width must be between 0 and 10."
    }
    if (!layout.backgroundOpacity.isFinite() || layout.backgroundOpacity !in MIN_BACKGROUND_OPACITY..MAX_BACKGROUND_OPACITY) {
        return "Subtitle background opacity must be between 0% and 100%."
    }
    if (!layout.marginX.isFinite() || layout.marginX !in MIN_SUBTITLE_MARGIN..MAX_SUBTITLE_MARGIN_X) {
        return "Subtitle horizontal margin must be between 4% and 25%."
    }
    if (!layout.marginY.isFinite() || layout.marginY !in MIN_SUBTITLE_MARGIN..MAX_SUBTITLE_MARGIN_Y) {
        return "Subtitle vertical margin must be between 4% and 35%."
    }
    return layout.validationError()
}

internal fun validateEditorSettings(snapshot: EditorSnapshot): String? {
    validateSubtitleLayoutInputs(snapshot)?.let { return it }
    ClipEffects(textOverlay = snapshot.overlayTextInput).validationError()?.let { return it }
    val effects = snapshot.effects
    if (effects.textPosition !in VALID_TEXT_POSITIONS) {
        return "Overlay position must be top, middle, or bottom."
    }
    return effects.validationError()
}

internal fun resolvePreviewRange(
    effectiveStartMs: Long,
    effectiveEndMs: Long,
    frozenPreviewRange: Pair<Long, Long>?,
): Pair<Long, Long> = frozenPreviewRange ?: (effectiveStartMs to effectiveEndMs)

private fun roundToStep(value: Float, step: Float, min: Float, max: Float): Float {
    if (!value.isFinite()) return min
    val clamped = value.coerceIn(min, max)
    val steps = (clamped / step).roundToInt()
    val snapped = (steps * step).coerceIn(min, max)
    return (snapped * 1000f).roundToInt() / 1000f
}

internal data class SavedSubtitleStyle(
    val name: String,
    val captionStyle: String,
    val subtitleLayout: SubtitleLayout?,
)

internal const val MAX_SAVED_STYLES = 20
internal const val MAX_STYLE_NAME_LENGTH = 40

internal fun truncateCodePoints(text: String, maxCodePoints: Int): String {
    if (maxCodePoints <= 0 || text.isEmpty()) return ""
    return if (text.codePointCount(0, text.length) <= maxCodePoints) text
    else text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
}

internal fun truncateStyleName(name: String): String =
    truncateCodePoints(name.trim(), MAX_STYLE_NAME_LENGTH)

internal fun validateStyleForSave(name: String, snapshot: EditorSnapshot): String? {
    val cleanName = truncateStyleName(name)
    if (cleanName.isEmpty() || '\u0000' in cleanName) {
        return "Enter a name for this style."
    }
    return validateSubtitleLayoutInputs(snapshot)
}

internal fun encodeSavedSubtitleStyles(styles: List<SavedSubtitleStyle>): String =
    styles.take(MAX_SAVED_STYLES).joinToString("\n") { style ->
        val safeName = truncateStyleName(style.name)
        val encodedName = URLEncoder.encode(safeName, StandardCharsets.UTF_8.name())
        val encodedPreset = URLEncoder.encode(style.captionStyle, StandardCharsets.UTF_8.name())
        val layout = style.subtitleLayout?.let(::clampSubtitleLayout)
        if (layout == null) {
            "v2|$encodedName|$encodedPreset|0"
        } else {
            listOf(
                "v2",
                encodedName,
                encodedPreset,
                "1",
                layout.fontSize.toString(),
                layout.bold.toString(),
                layout.textColor,
                layout.outlineColor,
                layout.outlineWidth.toString(),
                layout.backgroundColor,
                layout.backgroundOpacity.toString(),
                layout.position,
                layout.marginX.toString(),
                layout.marginY.toString(),
                layout.animation,
                layout.highlightWords.toString(),
                layout.highlightColor,
                URLEncoder.encode(layout.emphasisWords, StandardCharsets.UTF_8.name()),
                layout.emphasisColor,
            ).joinToString("|")
        }
    }

internal fun decodeSavedSubtitleStyles(raw: String): List<SavedSubtitleStyle> {
    if (raw.isBlank()) return emptyList()
    return raw.lineSequence().mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size < 4 || parts[0] !in setOf("v1", "v2")) return@mapNotNull null
        val name = runCatching { URLDecoder.decode(parts[1], StandardCharsets.UTF_8.name()) }.getOrNull()?.trim()
            ?.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= MAX_STYLE_NAME_LENGTH && '\u0000' !in it }
            ?: return@mapNotNull null
        val preset = runCatching { URLDecoder.decode(parts[2], StandardCharsets.UTF_8.name()) }.getOrNull()?.trim()
            ?.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= 40 && '\u0000' !in it }
            ?: return@mapNotNull null
        when (parts[3]) {
            "0" -> SavedSubtitleStyle(name, preset, null)
            "1" -> {
                if (parts.size != if (parts[0] == "v2") 19 else 14) return@mapNotNull null
                val fontSize = parts[4].toFloatOrNull() ?: return@mapNotNull null
                val bold = parts[5].toBooleanStrictOrNull() ?: return@mapNotNull null
                val textColor = normalizeHexColor(parts[6]) ?: return@mapNotNull null
                val outlineColor = normalizeHexColor(parts[7]) ?: return@mapNotNull null
                val outlineWidth = parts[8].toFloatOrNull() ?: return@mapNotNull null
                val backgroundColor = normalizeHexColor(parts[9]) ?: return@mapNotNull null
                val backgroundOpacity = parts[10].toFloatOrNull() ?: return@mapNotNull null
                val position = parts[11].takeIf { it in VALID_TEXT_POSITIONS } ?: return@mapNotNull null
                val marginX = parts[12].toFloatOrNull() ?: return@mapNotNull null
                val marginY = parts[13].toFloatOrNull() ?: return@mapNotNull null
                if (parts[0] == "v2" && (parts[14] !in captionAnimations || parts[15].toBooleanStrictOrNull() == null ||
                        normalizeHexColor(parts[16]) == null || normalizeHexColor(parts[18]) == null)) return@mapNotNull null
                val emphasis = if (parts[0] == "v2") runCatching { URLDecoder.decode(parts[17], StandardCharsets.UTF_8.name()) }.getOrNull()
                    ?: return@mapNotNull null else ""
                SavedSubtitleStyle(
                    name = name,
                    captionStyle = preset,
                    subtitleLayout = clampSubtitleLayout(
                        SubtitleLayout(
                            fontSize = fontSize,
                            bold = bold,
                            textColor = textColor,
                            outlineColor = outlineColor,
                            outlineWidth = outlineWidth,
                            backgroundColor = backgroundColor,
                            backgroundOpacity = backgroundOpacity,
                            position = position,
                            marginX = marginX,
                            marginY = marginY,
                            animation = parts.getOrNull(14) ?: "none",
                            highlightWords = parts.getOrNull(15)?.toBooleanStrictOrNull() ?: false,
                            highlightColor = parts.getOrNull(16)?.let(::normalizeHexColor) ?: "#FFD93D",
                            emphasisWords = emphasis,
                            emphasisColor = parts.getOrNull(18)?.let(::normalizeHexColor) ?: "#FFD93D",
                        ),
                    ),
                )
            }
            else -> null
        }?.takeIf { it.subtitleLayout?.validationError() == null }
    }.take(MAX_SAVED_STYLES).toList()
}

internal fun upsertSavedSubtitleStyle(
    existing: List<SavedSubtitleStyle>,
    candidate: SavedSubtitleStyle,
): List<SavedSubtitleStyle> {
    val cleanName = truncateStyleName(candidate.name)
    require(cleanName.isNotEmpty() && '\u0000' !in cleanName) { "Enter a name for this style." }
    val normalized = candidate.copy(
        name = cleanName,
        subtitleLayout = candidate.subtitleLayout?.let(::clampSubtitleLayout),
    )
    return (listOf(normalized) + existing.filterNot { it.name.equals(cleanName, ignoreCase = true) })
        .take(MAX_SAVED_STYLES)
}

internal class EditorStylePreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "hooky_editor_styles",
        Context.MODE_PRIVATE,
    )

    fun loadStyles(): List<SavedSubtitleStyle> =
        decodeSavedSubtitleStyles(preferences.getString(KEY_SAVED_STYLES, "").orEmpty())

    fun saveStyle(style: SavedSubtitleStyle): List<SavedSubtitleStyle> {
        val updated = upsertSavedSubtitleStyle(loadStyles(), style)
        preferences.edit().putString(KEY_SAVED_STYLES, encodeSavedSubtitleStyles(updated)).apply()
        return updated
    }

    fun deleteStyle(name: String): List<SavedSubtitleStyle> {
        val updated = loadStyles().filterNot { it.name.equals(name, ignoreCase = true) }
        preferences.edit().putString(KEY_SAVED_STYLES, encodeSavedSubtitleStyles(updated)).apply()
        return updated
    }

    private companion object {
        const val KEY_SAVED_STYLES = "saved_subtitle_styles_v1"
    }
}
