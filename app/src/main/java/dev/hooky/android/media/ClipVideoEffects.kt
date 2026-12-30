package dev.hooky.android.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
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
    if (bounded.zoom > 1f) {
        val zoom = Matrix().apply { setScale(bounded.zoom, bounded.zoom) }
        add(MatrixTransformation { zoom })
    }
    if (bounded.brightness != 0f || bounded.contrast != 1f || bounded.saturation != 1f) {
        add(ClipColorMatrix(bounded))
    }
    if (bounded.videoFadeIn > 0f || bounded.videoFadeOut > 0f) add(ClipFadeMatrix(bounded, durationMs))
    if ((captionStyle != "none" && captions.isNotEmpty()) || bounded.textOverlay.isNotBlank()) {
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
internal class ClipFadeMatrix(private val effects: ClipEffects, private val durationMs: Long) : RgbMatrix {
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val fade = fadeFactor(presentationTimeUs, durationMs, effects.videoFadeIn, effects.videoFadeOut)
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
        val cue = captions.phraseAt(presentationTimeUs / 1_000L)
        if (initialized && cue == lastCue) return bitmap
        initialized = true
        lastCue = cue
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        if (cue != null) drawText(cue.text, layout ?: presetLayout(preset), layout == null)
        if (effects.textOverlay.isNotBlank()) drawText(effects.textOverlay, SubtitleLayout(position = effects.textPosition), false)
        return bitmap
    }

    override fun getOverlaySettings(presentationTimeUs: Long) = settings

    override fun release() {
        super.release()
        bitmap.recycle()
    }

    private fun drawText(text: String, style: SubtitleLayout, legacyPosition: Boolean) {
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
            legacyPosition -> OUTPUT_HEIGHT * 0.79f - textHeight / 2f
            style.position == "top" -> OUTPUT_HEIGHT * style.marginY
            style.position == "bottom" -> OUTPUT_HEIGHT * (1f - style.marginY) - textHeight
            else -> (OUTPUT_HEIGHT - textHeight) / 2f
        }.coerceIn(style.outlineWidth, OUTPUT_HEIGHT - textHeight - style.outlineWidth)
        if (style.backgroundOpacity > 0f) {
            val halfWidth = minOf(maxWidth / 2f, lines.maxOf { paint.measureText(it) } / 2f + 12f)
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor(style.backgroundColor)
            paint.alpha = (style.backgroundOpacity * 255f).toInt()
            canvas.drawRect(OUTPUT_WIDTH / 2f - halfWidth, top - style.outlineWidth,
                OUTPUT_WIDTH / 2f + halfWidth, top + textHeight + style.outlineWidth, paint)
        }
        paint.alpha = 255
        if (legacyPosition) paint.setShadowLayer(6f, 0f, 3f, Color.BLACK)
        val baseline = top - paint.fontMetrics.ascent
        lines.forEachIndexed { index, line ->
            if (style.outlineWidth > 0f) {
                paint.style = Paint.Style.STROKE
                paint.color = Color.parseColor(style.outlineColor)
                canvas.drawText(line, OUTPUT_WIDTH / 2f, baseline + index * lineHeight, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor(style.textColor)
            canvas.drawText(line, OUTPUT_WIDTH / 2f, baseline + index * lineHeight, paint)
        }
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
