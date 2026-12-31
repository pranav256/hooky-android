package dev.pivocut.android.media

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

@UnstableApi
@RunWith(AndroidJUnit4::class)
class EditorRenderingTest {
    @Test fun pcmGainSupportsTwoTimesAndClipsInsteadOfWrapping() {
        val processor = audio(ClipEffects(audioVolume = 2f))
        assertArrayEquals(shortArrayOf(-32768, -20000, 20000, 32767),
            process(processor, -20000, -10000, 10000, 20000))
        processor.reset()
    }

    @Test fun audioClockContinuesAcrossBuffersAndResetsOnSeekAndFlush() {
        val processor = audio(ClipEffects(audioFadeIn = 1f))
        assertArrayEquals(shortArrayOf(0, 2500), process(processor, 10000, 10000))
        assertArrayEquals(shortArrayOf(5000, 7500), process(processor, 10000, 10000))
        assertArrayEquals(shortArrayOf(10000), process(processor, 10000))
        processor.seekTo(500)
        assertArrayEquals(shortArrayOf(5000), process(processor, 10000))
        processor.flush()
        assertArrayEquals(shortArrayOf(5000), process(processor, 10000))
        processor.update(ClipEffects(), 4000)
        assertArrayEquals(shortArrayOf(10000), process(processor, 10000))
        processor.reset()
    }

    @Test fun fadeClockCountsFramesAndLongFadesClampToTheTrim() {
        val stereo = ClipAudioProcessor(ClipEffects(audioFadeIn = 1f), 4000)
        stereo.configure(AudioFormat(2, 2, C.ENCODING_PCM_16BIT)); stereo.flush()
        assertArrayEquals(shortArrayOf(0, 0, 5000, 5000), process(stereo, 10000, 10000, 10000, 10000))
        stereo.reset()
        val shortClip = audio(ClipEffects(audioFadeOut = 5f), 1000)
        assertArrayEquals(shortArrayOf(10000, 7500, 5000, 2500), process(shortClip, 10000, 10000, 10000, 10000))
        shortClip.reset()
    }

    @Test fun floatPcmGainIsBoundedAndIncompleteFramesAreRejected() {
        val processor = ClipAudioProcessor(ClipEffects(audioVolume = 2f), 4000)
        processor.configure(AudioFormat(4, 1, C.ENCODING_PCM_FLOAT)); processor.flush()
        val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        listOf(-.75f, -.25f, .25f, .75f).forEach { input.putFloat(it) }
        input.flip()
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertArrayEquals(floatArrayOf(-1f, -.5f, .5f, 1f), FloatArray(4) { output.float }, 0f)
        assertThrows(IllegalArgumentException::class.java) { processor.queueInput(ByteBuffer.allocateDirect(3)) }
        processor.reset()
    }

    @Test fun zoomRemovedSettingsAndFadeBeforeTextReachTheActualEffectChain() {
        val defaults = clipVideoEffects(1920, 1080, "fit", .5f, .5f, "none", emptyList(), durationMs = 4000)
        assertEquals(1, defaults.size)
        val edited = clipVideoEffects(1920, 1080, "fit", .5f, .5f, "clean", listOf(ExportCaptionCue(0, 4000, "Spoken phrase")),
            subtitleLayout = SubtitleLayout(marginY = .35f),
            effects = ClipEffects(zoom = 2f, brightness = .2f, videoFadeIn = 1f, textOverlay = "Title"), durationMs = 4000)
        assertFalse(edited.any { it is Crop })
        assertTrue(edited[0] is Presentation)
        val zoom = edited[1] as MatrixTransformation
        val output = zoom.configure(OUTPUT_WIDTH, OUTPUT_HEIGHT)
        assertEquals(OUTPUT_WIDTH, output.width)
        assertEquals(OUTPUT_HEIGHT, output.height)
        val points = floatArrayOf(-.5f, -.5f, .5f, .5f)
        zoom.getMatrix(0).mapPoints(points)
        assertArrayEquals(floatArrayOf(-1f, -1f, 1f, 1f), points, .0001f)
        assertTrue(edited.any { it is ClipColorMatrix })
        assertTrue(edited.any { it is OverlayEffect })
        assertTrue(edited.any { it is ClipFadeMatrix })
        assertTrue(edited.indexOfFirst { it is ClipFadeMatrix } < edited.indexOfFirst { it is OverlayEffect })
    }

    @Test fun fitZoomKeepsLandscapeSourceRowsAndScalesThePortraitCanvas() {
        listOf(1f, 1.5f, 2f, 3f).forEach { zoom ->
            val chain = clipVideoEffects(1920, 1080, "fit", .5f, .5f, "none", emptyList(),
                effects = ClipEffects(zoom = zoom), durationMs = 4000)
            var width = 1920
            var height = 1080
            val rows = floatArrayOf(0f, -1f, 0f, 1f)
            chain.forEach { effect ->
                val transform = effect as MatrixTransformation
                val output = transform.configure(width, height)
                transform.getMatrix(0).mapPoints(rows)
                assertTrue("Zoom $zoom clipped source rows before fitting", rows.all { it in -1f..1f })
                width = output.width
                height = output.height
            }
            assertEquals(OUTPUT_WIDTH, width)
            assertEquals(OUTPUT_HEIGHT, height)
            val fittedHalfHeight = (1080f / 1920f) / (1920f / 1080f) * zoom
            assertArrayEquals(floatArrayOf(0f, -fittedHalfHeight, 0f, fittedHalfHeight), rows, .0001f)
        }
    }

    @Test fun centerAndAutoCropStillPrecedeCanvasZoom() {
        listOf("center", "auto").forEach { framing ->
            val chain = clipVideoEffects(1920, 1080, framing, .25f, .75f, "none", emptyList(),
                effects = ClipEffects(zoom = 2f), durationMs = 4000)
            assertTrue(chain[0] is Crop)
            assertTrue(chain[1] is Presentation)
            assertTrue(chain[2] is MatrixTransformation)
        }
    }

    @Test fun colorAndFadeMatricesAffectRenderedRgb() {
        val gray = ClipColorMatrix(ClipEffects(saturation = 0f)).getMatrix(0, false)
        assertArrayEquals(floatArrayOf(.2126f, .2126f, .2126f), rgb(gray, 1f, 0f, 0f), .0001f)
        val bright = ClipColorMatrix(ClipEffects(brightness = .2f, contrast = 0f)).getMatrix(0, false)
        assertArrayEquals(floatArrayOf(.7f, .7f, .7f), rgb(bright, 1f, 0f, 0f), .0001f)
        val fade = ClipFadeMatrix(ClipEffects(videoFadeIn = 1f, videoFadeOut = 1f), 4000)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), rgb(fade.getMatrix(0, false), .8f, .6f, .4f), 0f)
        assertArrayEquals(floatArrayOf(.4f, .3f, .2f), rgb(fade.getMatrix(500_000, false), .8f, .6f, .4f), .0001f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), rgb(fade.getMatrix(4_000_000, false), .8f, .6f, .4f), 0f)
        val nextCut = ClipFadeMatrix(ClipEffects(videoFadeIn = .2f), 1000, offsetUs = 4_000_000L)
        assertArrayEquals(floatArrayOf(.4f, .3f, .2f), rgb(nextCut.getMatrix(4_100_000, false), .8f, .6f, .4f), .0001f)
    }

    @Test fun subtitleBitmapRespectsTimingExplicitLinesColorAndPosition() {
        val style = SubtitleLayout(fontSize = 60f, textColor = "#FF0000", outlineWidth = 0f, position = "top", marginY = .1f)
        val overlay = ClipTextOverlay(listOf(ExportCaptionCue(1000, 2000, "First\nsecond")), "clean", style, ClipEffects())
        try {
            assertNull(bounds(overlay.getBitmap(999_000)))
            val bitmap = overlay.getBitmap(1_000_000)
            val text = requireNotNull(bounds(bitmap))
            assertTrue(text.top >= OUTPUT_HEIGHT * .1f)
            assertTrue(text.bottom < OUTPUT_HEIGHT / 2)
            assertTrue(text.height() > 60)
            assertTrue(pixels(bitmap).any { Color.alpha(it) > 0 && Color.red(it) > 0 && Color.green(it) == 0 && Color.blue(it) == 0 })
            assertNull(bounds(overlay.getBitmap(2_000_000)))
        } finally { overlay.release() }
    }

    @Test fun textLayoutMarginsSizeAndBackgroundReachTheBitmap() {
        val cue = listOf(ExportCaptionCue(0, 4000, "Line"))
        fun render(style: SubtitleLayout): Pair<Rect, IntArray> {
            val overlay = ClipTextOverlay(cue, "gold", style, ClipEffects())
            return try {
                val bitmap = overlay.getBitmap(0)
                requireNotNull(bounds(bitmap)) to pixels(bitmap)
            } finally { overlay.release() }
        }
        val small = render(SubtitleLayout(fontSize = 24f, outlineWidth = 0f, position = "bottom"))
        val large = render(SubtitleLayout(fontSize = 100f, outlineWidth = 0f, position = "bottom"))
        assertTrue(large.first.height() > small.first.height())
        val low = render(SubtitleLayout(position = "bottom", marginY = .04f))
        val inset = render(SubtitleLayout(position = "bottom", marginY = .35f))
        assertTrue(inset.first.bottom < low.first.bottom)
        assertTrue(inset.first.bottom < OUTPUT_HEIGHT * .7f)
        val background = render(SubtitleLayout(backgroundColor = "#00FF00", backgroundOpacity = 1f))
        assertTrue(background.second.any { it == Color.GREEN })
    }

    @Test fun manualTextPaintsOverCaptionsAtTheSamePosition() {
        val cue = listOf(ExportCaptionCue(0, 1000, "Layer"))
        val layout = SubtitleLayout(position = "top", textColor = "#FF0000")
        val captions = ClipTextOverlay(cue, "hormozi", layout, ClipEffects())
        val combined = ClipTextOverlay(cue, "hormozi", layout, ClipEffects(textOverlay = "Layer"))
        try {
            val overlap = pixels(captions.getBitmap(0)).indexOfFirst { it == Color.RED }
            assertTrue(overlap >= 0)
            assertEquals(Color.WHITE, pixels(combined.getBitmap(0))[overlap])
        } finally { captions.release(); combined.release() }
    }

    @Test fun nullLayoutKeepsLegacyHormoziRenderingAfterEditorPresetSeeding() {
        val cue = listOf(ExportCaptionCue(0, 1000, "MMMMMMMM"))
        val legacy = ClipTextOverlay(cue, "hormozi", null, ClipEffects())
        val seeded = ClipTextOverlay(cue, "hormozi", subtitlePresetLayout("hormozi"), ClipEffects())
        try {
            val legacyBounds = requireNotNull(bounds(legacy.getBitmap(0)))
            val seededBounds = requireNotNull(bounds(seeded.getBitmap(0)))
            assertTrue(legacyBounds.centerY() in 1480..1540)
            assertTrue(seededBounds.centerY() < legacyBounds.centerY())
            assertTrue(seededBounds.width() > legacyBounds.width())
            assertTrue(pixels(legacy.getBitmap(0)).any { it == Color.parseColor("#FFD93D") })
        } finally { legacy.release(); seeded.release() }
    }

    @Test fun persistentTextSurvivesCaptionGapsAndNullLayoutKeepsPresetColor() {
        val text = ClipTextOverlay(emptyList(), "none", null, ClipEffects(textOverlay = "Always visible", textPosition = "middle"))
        try {
            val initial = requireNotNull(bounds(text.getBitmap(0)))
            assertTrue(initial.centerY() in 900..1020)
            assertEquals(initial, bounds(text.getBitmap(3_000_000)))
        } finally { text.release() }
        val preset = ClipTextOverlay(listOf(ExportCaptionCue(0, 1000, "Preset")), "yellow", null, ClipEffects())
        try { assertTrue(pixels(preset.getBitmap(0)).any { it == Color.parseColor("#FFD93D") }) }
        finally { preset.release() }
    }

    private fun audio(effects: ClipEffects, durationMs: Long = 4000) = ClipAudioProcessor(effects, durationMs).apply {
        configure(AudioFormat(4, 1, C.ENCODING_PCM_16BIT))
        flush()
    }

    private fun process(processor: ClipAudioProcessor, vararg samples: Int): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { input.putShort(it.toShort()) }; input.flip()
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        return ShortArray(output.remaining() / 2) { output.short }
    }

    private fun rgb(matrix: FloatArray, r: Float, g: Float, b: Float) = FloatArray(3) { row ->
        matrix[row] * r + matrix[4 + row] * g + matrix[8 + row] * b + matrix[12 + row]
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun bounds(bitmap: Bitmap): Rect? {
        val pixels = pixels(bitmap)
        var left = bitmap.width; var top = bitmap.height; var right = -1; var bottom = -1
        for (index in pixels.indices) if (Color.alpha(pixels[index]) > 0) {
            val x = index % bitmap.width; val y = index / bitmap.width
            left = minOf(left, x); top = minOf(top, y); right = maxOf(right, x); bottom = maxOf(bottom, y)
        }
        return if (right < 0) null else Rect(left, top, right + 1, bottom + 1)
    }
}
