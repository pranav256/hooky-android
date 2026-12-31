package dev.pivocut.android.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Typeface
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.StaticOverlaySettings

internal const val OUTPUT_WIDTH = 1080
internal const val OUTPUT_HEIGHT = 1920

@UnstableApi
internal fun clipVideoEffects(
    width: Int,
    height: Int,
    framing: String,
    cropX: Float,
    cropY: Float,
    captionStyle: String,
    captions: List<ExportCaptionCue>,
    subtitleLayout: SubtitleLayout? = null,
    effects: ClipEffects = ClipEffects(),
    durationMs: Long = captions.maxOfOrNull { it.endMs }?.coerceAtLeast(1L) ?: 1L,
): List<Effect> = buildList {
    require(subtitleLayout?.validationError() == null) { subtitleLayout?.validationError().orEmpty() }
    require(effects.validationError() == null) { effects.validationError().orEmpty() }
    val bounded = effects.forDuration(durationMs)
    if (framing == "center" || framing == "auto") {
        val crop = normalizedCrop(width, height, cropX, cropY)
        add(Crop(crop.left, crop.right, crop.bottom, crop.top))
    }
    add(Presentation.createForWidthAndHeight(OUTPUT_WIDTH, OUTPUT_HEIGHT, Presentation.LAYOUT_SCALE_TO_FIT))
    if (bounded.zoom > 1f || bounded.keyframes.isNotEmpty() || bounded.autoZoom) {
        add(MatrixTransformation { timeUs ->
            val motion = bounded.motionAt(timeUs / 1_000_000f, captions, subtitleLayout)
            Matrix().apply {
                setScale(motion.zoom, motion.zoom)
                postTranslate((1f - motion.zoom) * (2f * motion.x - 1f), (motion.zoom - 1f) * (2f * motion.y - 1f))
            }
        })
    }
    if (bounded.brightness != 0f || bounded.contrast != 1f || bounded.saturation != 1f) {
        add(ClipColorMatrix(bounded))
    }
    if (bounded.videoFadeIn > 0f || bounded.videoFadeOut > 0f) add(ClipFadeMatrix(bounded, durationMs))
    if ((captionStyle != "none" && captions.isNotEmpty()) || bounded.textOverlay.isNotBlank() || bounded.overlays.isNotEmpty()) {
        add(OverlayEffect(listOf(ClipTextOverlay(
            if (captionStyle == "none") emptyList() else captionPhrases(captions), captionStyle, subtitleLayout, bounded,
        ))))
    }
}

@UnstableApi
internal class ClipColorMatrix(private val effects: ClipEffects) : RgbMatrix {
    private fun matrix(red: Float, green: Float, blue: Float): FloatArray {
        val saturation = effects.saturation
        val contrast = effects.contrast
        val r = (1f - saturation) * red
        val g = (1f - saturation) * green
        val b = (1f - saturation) * blue
        val offset = (1f - contrast) * 0.5f + effects.brightness
        return floatArrayOf(
            (r + saturation) * contrast, r * contrast, r * contrast, 0f,
            g * contrast, (g + saturation) * contrast, g * contrast, 0f,
            b * contrast, b * contrast, (b + saturation) * contrast, 0f,
            offset, offset, offset, 1f,
        )
    }
    private val sdr = matrix(0.2126f, 0.7152f, 0.0722f)
    private val hdr = matrix(0.2627f, 0.678f, 0.0593f)
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean) = if (useHdr) hdr else sdr
}

@UnstableApi
internal class ClipFadeMatrix(
    private val effects: ClipEffects,
    private val durationMs: Long,
    private val offsetUs: Long = 0L,
) : RgbMatrix {
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val fade = fadeFactor(presentationTimeUs - offsetUs, durationMs, effects.videoFadeIn, effects.videoFadeOut)
        return floatArrayOf(fade, 0f, 0f, 0f, 0f, fade, 0f, 0f, 0f, 0f, fade, 0f, 0f, 0f, 0f, 1f)
    }
}

@UnstableApi
internal class ClipTextOverlay(
    private val captions: List<ExportCaptionCue>,
    private val preset: String,
    private val layout: SubtitleLayout?,
    private val effects: ClipEffects,
) : BitmapOverlay() {
    private var lastCue: ExportCaptionCue? = null
    private var initialized = false
    private val bitmap = Bitmap.createBitmap(OUTPUT_WIDTH, OUTPUT_HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val settings = StaticOverlaySettings.Builder().build()

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val timeMs = presentationTimeUs / 1_000L
        val cue = captions.phraseAt(timeMs)
        val animated = layout?.let { it.animation != "none" || it.highlightWords } == true || effects.overlays.isNotEmpty()
        if (initialized && cue == lastCue && !animated) return bitmap
        initialized = true
        lastCue = cue
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        if (cue != null) drawText(cue.text, layout ?: presetLayout(preset), layout == null, cue.words, timeMs, cue.startMs, cue.wordIndices)
        if (effects.textOverlay.isNotBlank()) drawText(effects.textOverlay, SubtitleLayout(position = effects.textPosition), false)
        effects.overlays.filter { it.start * 1000 <= timeMs && timeMs < it.end * 1000 }.forEach { layer ->
            canvas.save()
            val motion = captionMotion(layer.animation, timeMs / 1000f - layer.start)
            canvas.translate(0f, motion.y * OUTPUT_HEIGHT)
            canvas.scale(motion.scaleX, motion.scaleY, layer.x * OUTPUT_WIDTH, layer.y * OUTPUT_HEIGHT)
            if (layer.kind == "sticker") drawSticker(layer)
            else drawText(layer.text, SubtitleLayout(fontSize = layer.size, textColor = layer.color, position = "middle",
                marginX = .04f, marginY = .04f), false, centerX = layer.x * OUTPUT_WIDTH, centerY = layer.y * OUTPUT_HEIGHT, opacity = layer.opacity)
            canvas.restore()
        }
        return bitmap
    }

    override fun getOverlaySettings(presentationTimeUs: Long) = settings

    override fun release() {
        super.release()
        bitmap.recycle()
    }

    private fun drawText(text: String, style: SubtitleLayout, legacyPosition: Boolean,
        words: List<CaptionWord> = emptyList(), timeMs: Long = 0L, startMs: Long = 0L,
        wordIndices: List<Int> = emptyList(),
        centerX: Float = OUTPUT_WIDTH / 2f, centerY: Float? = null, opacity: Float = 1f) {
        paint.clearShadowLayer()
        paint.textSize = style.fontSize
        paint.typeface = if (style.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.strokeWidth = style.outlineWidth
        val maxWidth = OUTPUT_WIDTH * (1f - 2f * style.marginX) - 2f * style.outlineWidth
        var lines = wrap(text, maxWidth)
        val availableHeight = OUTPUT_HEIGHT * (1f - 2f * style.marginY) - 2f * style.outlineWidth
        var lineHeight = paint.fontMetrics.descent - paint.fontMetrics.ascent
        if (lines.size * lineHeight > availableHeight) {
            paint.textSize = (paint.textSize * availableHeight / (lines.size * lineHeight)).coerceAtLeast(1f)
            lines = wrap(text, maxWidth)
            lineHeight = paint.fontMetrics.descent - paint.fontMetrics.ascent
        }
        val textHeight = lineHeight * lines.size
        val top = when {
            centerY != null -> centerY - textHeight / 2f
            legacyPosition -> OUTPUT_HEIGHT * 0.79f - textHeight / 2f
            style.position == "top" -> OUTPUT_HEIGHT * style.marginY
            style.position == "bottom" -> OUTPUT_HEIGHT * (1f - style.marginY) - textHeight
            else -> (OUTPUT_HEIGHT - textHeight) / 2f
        }.coerceIn(style.outlineWidth, OUTPUT_HEIGHT - textHeight - style.outlineWidth)
        canvas.save()
        val motion = captionMotion(style.animation, (timeMs - startMs) / 1000f)
        canvas.translate(0f, motion.y * OUTPUT_HEIGHT)
        canvas.scale(motion.scaleX, motion.scaleY, centerX, top + textHeight / 2f)
        if (style.backgroundOpacity > 0f) {
            val halfWidth = minOf(maxWidth / 2f, lines.maxOf { paint.measureText(it) } / 2f + 12f)
            paint.style = Paint.Style.FILL
            paint.color = editorArgb(Color.parseColor(style.backgroundColor), style.backgroundOpacity * opacity)
            canvas.drawRect(centerX - halfWidth, top - style.outlineWidth,
                centerX + halfWidth, top + textHeight + style.outlineWidth, paint)
        }
        if (legacyPosition) paint.setShadowLayer(6f, 0f, 3f, Color.BLACK)
        val baseline = top - paint.fontMetrics.ascent
        val emphasis = style.emphasisTokens()
        val fragments = captionWordFragments(text, lines)
        val tokens = text.trim().split(Regex("\\s+"))
        lines.forEachIndexed { index, line ->
            if (style.outlineWidth > 0f) {
                paint.style = Paint.Style.STROKE
                paint.color = editorArgb(Color.parseColor(style.outlineColor), opacity)
                canvas.drawText(line, centerX, baseline + index * lineHeight, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = editorArgb(Color.parseColor(style.textColor), opacity)
            canvas.drawText(line, centerX, baseline + index * lineHeight, paint)
            val left = centerX - paint.measureText(line) / 2f
            fragments[index].forEach { token ->
                val word = words.getOrNull(if (wordIndices.isEmpty()) token.wordIndex else wordIndices.indexOf(token.wordIndex))
                val active = style.highlightWords && word != null && word.startMs <= timeMs && timeMs < word.endMs
                val emphasized = tokens[token.wordIndex].emphasisToken() in emphasis
                if (active || emphasized) {
                    paint.textAlign = Paint.Align.LEFT
                    paint.color = editorArgb(Color.parseColor(if (active) style.highlightColor else style.emphasisColor), opacity)
                    canvas.drawText(line.substring(token.start, token.end), left + paint.measureText(line.substring(0, token.start)), baseline + index * lineHeight, paint)
                    paint.textAlign = Paint.Align.CENTER
                }
            }
        }
        canvas.restore()
    }

    private fun drawSticker(layer: TimedOverlay) {
        canvas.save()
        canvas.translate(layer.x * OUTPUT_WIDTH - layer.size / 2f, layer.y * OUTPUT_HEIGHT - layer.size / 2f)
        canvas.scale(layer.size / 100f, layer.size / 100f)
        paint.style = Paint.Style.FILL
        paint.clearShadowLayer()
        paint.color = editorArgb(Color.parseColor(layer.color), layer.opacity)
        val path = Path()
        when (layer.text) {
            "heart" -> {
                path.moveTo(50f, 90f); path.cubicTo(40f, 82f, 0f, 55f, 0f, 25f)
                path.cubicTo(0f, -5f, 40f, -5f, 50f, 20f); path.cubicTo(60f, -5f, 100f, -5f, 100f, 25f)
                path.cubicTo(100f, 55f, 60f, 82f, 50f, 90f)
            }
            "arrow" -> {
                path.moveTo(0f, 38f); path.lineTo(62f, 38f); path.lineTo(62f, 12f)
                path.lineTo(100f, 50f); path.lineTo(62f, 88f); path.lineTo(62f, 62f); path.lineTo(0f, 62f)
            }
            "spark" -> {
                path.moveTo(50f, 0f); path.lineTo(60f, 40f); path.lineTo(100f, 50f); path.lineTo(60f, 60f)
                path.lineTo(50f, 100f); path.lineTo(40f, 60f); path.lineTo(0f, 50f); path.lineTo(40f, 40f)
            }
            else -> {
                path.moveTo(50f, 0f); path.lineTo(61f, 35f); path.lineTo(98f, 35f); path.lineTo(68f, 57f)
                path.lineTo(79f, 94f); path.lineTo(50f, 72f); path.lineTo(21f, 94f); path.lineTo(32f, 57f)
                path.lineTo(2f, 35f); path.lineTo(39f, 35f)
            }
        }
        path.close()
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    private fun wrap(text: String, maxWidth: Float): List<String> = buildList {
        text.replace("\r\n", "\n").replace('\r', '\n').split('\n').forEach { paragraph ->
            var remaining = paragraph.replace("\t", "    ")
            while (remaining.isNotEmpty()) {
                var end = paint.breakText(remaining, true, maxWidth, null)
                if (end in 1 until remaining.length && remaining[end - 1].isHighSurrogate() && remaining[end].isLowSurrogate()) end--
                if (end == 0) end = Character.charCount(remaining.codePointAt(0))
                if (end < remaining.length) {
                    val space = remaining.lastIndexOf(' ', end)
                    if (space > 0) end = space
                }
                add(remaining.substring(0, end).trimEnd())
                remaining = remaining.substring(end).trimStart()
            }
            if (paragraph.isEmpty()) add("")
        }
    }

}

// Saved null layouts retain their original rendering instead of the editor's preset seeds.
private fun presetLayout(style: String) = SubtitleLayout(
    fontSize = when (style) {
        "clean" -> 46f
        "minimal" -> 50f
        "yellow" -> 54f
        "emerald" -> 58f
        "gold", "titanium" -> 62f
        "crimson" -> 64f
        else -> 60f
    },
    bold = style != "clean" && style != "minimal",
    textColor = when (style) {
        "emerald" -> "#34D399"
        "crimson" -> "#F43F5E"
        "gold", "titanium" -> "#E5C07B"
        "yellow", "hormozi" -> "#FFD93D"
        else -> "#FFFFFF"
    },
)
