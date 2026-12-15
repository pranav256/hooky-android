package dev.hooky.android.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings

internal const val OUTPUT_WIDTH = 1080
internal const val OUTPUT_HEIGHT = 1920

/** Shared by playback and export; cue times follow the caller's media timeline. */
@UnstableApi
internal fun clipVideoEffects(
    width: Int,
    height: Int,
    framing: String,
    cropX: Float,
    cropY: Float,
    captionStyle: String,
    captions: List<ExportCaptionCue>,
): List<Effect> = buildList {
    if (framing == "center" || framing == "auto") {
        val crop = normalizedCrop(width, height, cropX, cropY)
        add(Crop(crop.left, crop.right, crop.bottom, crop.top))
    }
    add(Presentation.createForWidthAndHeight(OUTPUT_WIDTH, OUTPUT_HEIGHT, Presentation.LAYOUT_SCALE_TO_FIT))
    if (captionStyle != "none" && captions.isNotEmpty()) {
        add(OverlayEffect(listOf(CaptionOverlay(captionPhrases(captions), captionStyle))))
    }
}

@UnstableApi
private class CaptionOverlay(
    private val captions: List<ExportCaptionCue>,
    preset: String,
) : BitmapOverlay() {
    private var lastCue: ExportCaptionCue? = null
    private val bitmap = Bitmap.createBitmap(OUTPUT_WIDTH, 360, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = captionColor(preset)
        textSize = captionSize(preset)
        typeface = if (preset == "clean" || preset == "minimal") Typeface.DEFAULT else Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        strokeWidth = 5f
        setShadowLayer(6f, 0f, 3f, Color.BLACK)
    }
    private val metrics = paint.fontMetrics
    private val settings = StaticOverlaySettings.Builder()
        .setOverlayFrameAnchor(0f, 0f)
        .setBackgroundFrameAnchor(0f, -0.58f)
        .build()

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val timeMs = presentationTimeUs / 1_000L
        val cue = captions.phraseAt(timeMs)
        if (cue == lastCue) return bitmap
        lastCue = cue
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        if (cue != null) drawCaption(cue)
        return bitmap
    }

    override fun getOverlaySettings(presentationTimeUs: Long) = settings

    private fun drawCaption(cue: ExportCaptionCue) {
        val lines = wrap(cue.text)
        val lineHeight = metrics.bottom - metrics.top
        val baseline = bitmap.height / 2f - (metrics.ascent + metrics.descent) / 2f - (lines.size - 1) * lineHeight / 2f
        lines.forEachIndexed { index, line ->
            val fill = paint.color
            paint.style = Paint.Style.STROKE
            paint.color = Color.BLACK
            canvas.drawText(line, OUTPUT_WIDTH / 2f, baseline + index * lineHeight, paint)
            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawText(line, OUTPUT_WIDTH / 2f, baseline + index * lineHeight, paint)
        }
    }

    private fun wrap(text: String): List<String> {
        val result = mutableListOf<String>()
        var line = ""
        text.split(' ').forEach { word ->
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (line.isEmpty() || paint.measureText(candidate) <= OUTPUT_WIDTH * 0.84f) line = candidate
            else {
                result += line
                line = word
            }
        }
        result += line
        return result
    }

    private fun captionColor(style: String): Int = when (style) {
        "emerald" -> Color.rgb(52, 211, 153)
        "crimson" -> Color.rgb(244, 63, 94)
        "gold", "titanium" -> Color.rgb(229, 192, 123)
        "yellow", "hormozi" -> Color.rgb(255, 217, 61)
        else -> Color.WHITE
    }

    private fun captionSize(style: String): Float = when (style) {
        "clean" -> 46f
        "minimal" -> 50f
        "yellow" -> 54f
        "emerald" -> 58f
        "gold", "titanium" -> 62f
        "crimson" -> 64f
        else -> 60f
    }
}
