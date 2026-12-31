package dev.pivocut.android.media

import org.junit.Assert.*
import org.junit.Test

class EditorSettingsTest {
    @Test fun defaultsAndInclusiveBoundsAreValid() {
        assertNull(SubtitleLayout().validationError())
        assertNull(ClipEffects().validationError())
        assertNull(SubtitleLayout(24f, false, "#aAbBcC", "#000000", 0f, "#FFFFFF", 0f, "top", .04f, .35f).validationError())
        assertNull(SubtitleLayout(fontSize = 100f, outlineWidth = 10f, backgroundOpacity = 1f, position = "middle", marginX = .25f, marginY = .04f).validationError())
        assertNull(ClipEffects(zoom = 3f, brightness = -1f, contrast = 0f, saturation = 2f, audioVolume = 0f,
            videoFadeIn = 5f, videoFadeOut = 5f, audioFadeIn = 5f, audioFadeOut = 5f, textPosition = "bottom").validationError())
        assertNull(ClipEffects(brightness = 1f, contrast = 2f, saturation = 0f, audioVolume = 2f).validationError())
    }

    @Test fun allNumericSettingsRejectNonFiniteValues() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { value ->
            listOf(SubtitleLayout(fontSize = value), SubtitleLayout(outlineWidth = value),
                SubtitleLayout(backgroundOpacity = value), SubtitleLayout(marginX = value), SubtitleLayout(marginY = value)
            ).forEach { assertNotNull(it.validationError()) }
            listOf(ClipEffects(zoom = value), ClipEffects(brightness = value), ClipEffects(contrast = value),
                ClipEffects(saturation = value), ClipEffects(audioVolume = value), ClipEffects(videoFadeIn = value),
                ClipEffects(videoFadeOut = value), ClipEffects(audioFadeIn = value), ClipEffects(audioFadeOut = value)
            ).forEach { assertNotNull(it.validationError()) }
        }
    }

    @Test fun outOfRangeValuesColorsAndPositionsAreRejected() {
        listOf(SubtitleLayout(fontSize = 23.9f), SubtitleLayout(fontSize = 100.1f),
            SubtitleLayout(outlineWidth = -.1f), SubtitleLayout(outlineWidth = 10.1f),
            SubtitleLayout(backgroundOpacity = -.1f), SubtitleLayout(backgroundOpacity = 1.1f),
            SubtitleLayout(marginX = .039f), SubtitleLayout(marginX = .251f),
            SubtitleLayout(marginY = .039f), SubtitleLayout(marginY = .351f),
            SubtitleLayout(textColor = "white"), SubtitleLayout(outlineColor = "#123"),
            SubtitleLayout(backgroundColor = "#GG0000"), SubtitleLayout(position = "Bottom")
        ).forEach { assertNotNull(it.validationError()) }
        listOf(ClipEffects(zoom = .99f), ClipEffects(zoom = 3.01f), ClipEffects(brightness = -1.01f),
            ClipEffects(brightness = 1.01f), ClipEffects(contrast = -.01f), ClipEffects(contrast = 2.01f),
            ClipEffects(saturation = -.01f), ClipEffects(saturation = 2.01f), ClipEffects(audioVolume = -.01f),
            ClipEffects(audioVolume = 2.01f), ClipEffects(videoFadeIn = -.01f), ClipEffects(videoFadeOut = 5.01f),
            ClipEffects(audioFadeIn = -.01f), ClipEffects(audioFadeOut = 5.01f), ClipEffects(textPosition = "left")
        ).forEach { assertNotNull(it.validationError()) }
    }

    @Test fun editorPresetSeedsMatchSupportedEnginePhraseStyles() {
        val expected = mapOf(
            "hormozi" to SubtitleLayout(fontSize = 68f, textColor = "#FFD93D", outlineWidth = 7f, marginY = 520f / 1920f),
            "clean" to SubtitleLayout(fontSize = 46f, bold = false, outlineColor = "#101010", outlineWidth = 3f, marginY = 560f / 1920f),
            "yellow" to SubtitleLayout(fontSize = 54f, textColor = "#FFE500", outlineWidth = 4f, marginY = 520f / 1920f),
            "gold" to SubtitleLayout(fontSize = 62f, textColor = "#E5C07B", marginY = 520f / 1920f),
            "minimal" to SubtitleLayout(fontSize = 50f, bold = false, textColor = "#F0F0F0", outlineColor = "#151515", outlineWidth = 2f, marginY = 540f / 1920f),
            "emerald" to SubtitleLayout(fontSize = 58f, textColor = "#34D399", marginY = 520f / 1920f),
            "crimson" to SubtitleLayout(fontSize = 64f, textColor = "#F43F5E", outlineWidth = 6f, marginY = 520f / 1920f),
        )
        expected.forEach { (style, layout) ->
            assertEquals(style, layout, subtitlePresetLayout(style))
            assertNull(subtitlePresetLayout(style).validationError())
        }
        assertEquals(expected.getValue("gold"), subtitlePresetLayout("titanium"))
        assertEquals(expected.getValue("hormozi"), subtitlePresetLayout("unknown"))
    }

    @Test fun overlayCountsCodePointsAndAllowsOnlyTextWhitespaceControls() {
        assertNull(ClipEffects(textOverlay = "😀".repeat(120)).validationError())
        assertNotNull(ClipEffects(textOverlay = "😀".repeat(121)).validationError())
        assertNull(ClipEffects(textOverlay = "First\nSecond\r\nThird\tend").validationError())
        listOf('\u0000', '\u0007', '\u007f', '\u0085').forEach {
            assertNotNull(ClipEffects(textOverlay = "Text$it").validationError())
        }
    }

    @Test fun fadesClampToTheTrimWithoutChangingOtherSettings() {
        val effects = ClipEffects(zoom = 1.5f, videoFadeIn = 5f, videoFadeOut = 2f,
            audioFadeIn = 3f, audioFadeOut = 1f, audioVolume = 1.5f, textOverlay = "Keep\nme")
        assertEquals(effects.copy(videoFadeIn = .5f, videoFadeOut = .5f, audioFadeIn = .5f, audioFadeOut = .5f), effects.forDuration(500))
        assertEquals(effects, effects.forDuration(10_000))
        assertThrows(IllegalArgumentException::class.java) { effects.forDuration(0) }
    }

    @Test fun fadeEnvelopeUsesClipRelativeTimeAndOverlappingEnvelopesMultiply() {
        assertEquals(1f, fadeFactor(0, 4000, 0f, 0f), 0f)
        assertEquals(0f, fadeFactor(-100, 4000, 1f, 1f), 0f)
        assertEquals(.5f, fadeFactor(500_000, 4000, 1f, 1f), .0001f)
        assertEquals(1f, fadeFactor(2_000_000, 4000, 1f, 1f), 0f)
        assertEquals(.5f, fadeFactor(3_500_000, 4000, 1f, 1f), .0001f)
        assertEquals(0f, fadeFactor(5_000_000, 4000, 1f, 1f), 0f)
        assertEquals(.25f, fadeFactor(500_000, 1000, 1f, 1f), .0001f)
    }
}
