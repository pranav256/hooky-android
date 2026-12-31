package dev.pivocut.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.Serializable

enum class CoverStyle { Bold, Script, Print }

data class CoverDesign(val headline: String, val style: CoverStyle, val framing: Float) : Serializable

internal data class CoverRequest(
    val source: String, val timeMs: Long, val design: CoverDesign, val number: Int, val total: Int,
) : Serializable

internal fun adjacentClip(clips: List<HookSuggestion>, id: String, direction: Int): HookSuggestion? {
    val index = clips.indexOfFirst { it.id == id }
    if (clips.size < 2 || index < 0) return null
    return clips[(index + direction).mod(clips.size)]
}

internal fun String.coverHeadline(): String = substring(0, offsetByCodePoints(0, minOf(38, codePointCount(0, length))))

internal fun HookSuggestion.defaultCover() = CoverDesign(
    title.trim().ifBlank { "Untitled clip" }.coverHeadline(), CoverStyle.Bold, cropX.takeIf { it in 0f..1f } ?: 0.5f,
)

internal fun HookSuggestion.coverTimeMs() = startMs + (endMs - startMs) / 2

internal fun CoverRequest.readFrame(context: Context): Bitmap {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, Uri.parse(source))
        val mode = MediaMetadataRetriever.OPTION_CLOSEST
        checkNotNull(if (Build.VERSION.SDK_INT >= 27) {
            retriever.getScaledFrameAtTime(timeMs * 1000L, mode, 3840, 1920)
        } else retriever.getFrameAtTime(timeMs * 1000L, mode))
    } finally {
        retriever.release()
    }
}

// Preview and PNG share a single 1080 × 1920 drawing coordinate system.
internal fun CoverRequest.draw(canvas: Canvas, frame: Bitmap) {
    val print = design.style == CoverStyle.Print
    val script = design.style == CoverStyle.Script
    val top = if (print) 655f else 0f
    val height = if (print) 875f else 1920f
    val scale = maxOf(1080f / frame.width, height / frame.height) * if (design.style == CoverStyle.Bold) 1.08f else 1.01f
    val width = frame.width * scale
    val left = (1080 - width) * design.framing
    val y = top + (height - frame.height * scale) / 2
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    if (print) canvas.drawColor(0xffb61331.toInt())
    canvas.save()
    canvas.clipRect(0f, top, 1080f, top + height)
    canvas.drawBitmap(frame, null, RectF(left, y, left + width, y + frame.height * scale), paint)
    canvas.restore()
    if (!print) {
        paint.shader = LinearGradient(0f, if (script) 840f else 620f, 0f, 1810f, Color.TRANSPARENT,
            if (script) 0xdb34001e.toInt() else 0xda010101.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 1080f, 1920f, paint)
        paint.shader = null
    }

    val issue = number.toString().padStart(2, '0')
    paint.color = if (script) 0xffffddeb.toInt() else Color.WHITE
    paint.typeface = if (script) Typeface.create(Typeface.SERIF, Typeface.ITALIC) else Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    paint.textSize = if (script) 76f else 36f
    when (design.style) {
        CoverStyle.Bold -> canvas.drawText("IN CONVERSATION   /   $issue", 58f, 263f, paint)
        CoverStyle.Script -> canvas.drawText("Off the record", 62f, 275f, paint)
        CoverStyle.Print -> {
            canvas.drawText("FIELD NOTES", 52f, 1590f, paint)
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText("$issue / ${total.toString().padStart(2, '0')}", 1025f, 1590f, paint)
        }
    }
    val words = design.headline.trim().split(Regex("\\s+"))
    val lines = if (!print && words.size <= 3) words else words.chunked((words.size + 1) / 2).map { it.joinToString(" ") }
    paint.color = when (design.style) {
        CoverStyle.Bold -> 0xffffb48b.toInt()
        CoverStyle.Script -> 0xffffbadf.toInt()
        CoverStyle.Print -> 0xffffebce.toInt()
    }
    paint.textAlign = if (script) Paint.Align.CENTER else Paint.Align.LEFT
    if (!script) paint.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
    canvas.save()
    if (script) canvas.rotate(-5.4f, 540f, 1420f)
    val baseline = when (design.style) {
        CoverStyle.Print -> 580f
        CoverStyle.Bold -> 1540f
        CoverStyle.Script -> 1550f
    }
    lines.forEachIndexed { i, word ->
        val text = if (print) word.uppercase() else word
        paint.textSize = if (script) 198f else 210f
        paint.textScaleX = 1f
        paint.textScaleX = minOf(1f, (if (script) 908f else 964f) / paint.measureText(text).coerceAtLeast(1f))
        canvas.drawText(text, if (script) 540f else 52f, baseline - (lines.lastIndex - i) * 200f, paint)
    }
    canvas.restore()
}

internal fun CoverRequest.writePng(context: Context, destination: Uri) {
    val frame = readFrame(context)
    val output = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
    try {
        draw(Canvas(output), frame)
        checkNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { stream ->
            check(output.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    } finally {
        frame.recycle()
        output.recycle()
    }
}
