package dev.pivocut.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTimelineTest {
    @Test
    fun computeTimelineWindowUsesFullVideoForShortSourcesAndPadsLongSources() {
        assertEquals(TimelineWindow(0L, 12_000L), computeTimelineWindow(2_000L, 10_000L, 12_000L, fullSource = false))

        val padded = computeTimelineWindow(40_000L, 50_000L, 120_000L, fullSource = false)
        assertEquals(36_500L, padded.startMs)
        assertEquals(53_500L, padded.endMs)

        val full = computeTimelineWindow(40_000L, 50_000L, 120_000L, fullSource = true)
        assertEquals(TimelineWindow(0L, 120_000L), full)
    }

    @Test
    fun fractionAndTimeConversionsClampAndInvertCleanly() {
        val window = TimelineWindow(10_000L, 30_000L)
        assertEquals(0f, timeToFraction(5_000L, window), 0.0001f)
        assertEquals(0.25f, timeToFraction(15_000L, window), 0.0001f)
        assertEquals(1f, timeToFraction(35_000L, window), 0.0001f)

        assertEquals(10_000L, fractionToTime(-0.5f, window))
        assertEquals(15_000L, fractionToTime(0.25f, window))
        assertEquals(30_000L, fractionToTime(1.5f, window))
        assertEquals(10_000L, fractionToTime(Float.NaN, window))
    }

    @Test
    fun dragTrimBoundariesRespectMinimumDurationAndSourceBounds() {
        assertEquals(0L, dragClipStart(1_000L, 10_000L, -5_000L))
        assertEquals(9_900L, dragClipStart(1_000L, 10_000L, 20_000L, minDurationMs = 100L))
        assertEquals(1_100L, dragClipEnd(1_000L, 10_000L, -20_000L, sourceDurationMs = 20_000L, minDurationMs = 100L))
        assertEquals(20_000L, dragClipEnd(1_000L, 10_000L, 20_000L, sourceDurationMs = 20_000L))
    }

    @Test
    fun dragDeltaAndPlayheadSeekingClampWithoutOverflow() {
        val window = TimelineWindow(0L, 10_000L)
        assertEquals(2_500L, dragDeltaToMs(100f, 400f, window))
        assertEquals(0L, dragDeltaToMs(100f, 0f, window))

        assertEquals(0L, clampPlayheadRelativeMs(-500L, 1_000L, 5_000L))
        assertEquals(4_000L, clampPlayheadRelativeMs(7_000L, 1_000L, 5_000L))
        assertEquals(900L, seekPlayheadInClip(1_000L, -100L, 4_000L))
        assertEquals(4_000L, seekPlayheadInClip(3_500L, 1_000L, 4_000L))
    }

    @Test
    fun activeCaptionFollowsTheRenderedPhraseWhenCuesOverlap() {
        val cues = listOf(
            CaptionCueUi(0L, 6_000L, "Hello everyone"),
            CaptionCueUi(2_000L, 4_000L, "Hello everyone welcome back"),
        )

        assertEquals(0, activeCaptionIndexAt(cues, 1_999L))
        assertEquals(1, activeCaptionIndexAt(cues, 2_000L))
        assertEquals(1, activeCaptionIndexAt(cues, 2_500L))
        assertEquals(0, activeCaptionIndexAt(cues, 4_000L))
        assertNull(activeCaptionIndexAt(cues, 6_000L))
    }

    @Test
    fun activeCaptionSkipsBlankDraftCues() {
        val cues = listOf(
            CaptionCueUi(0L, 6_000L, "Hello everyone"),
            CaptionCueUi(2_000L, 4_000L, " \n\t"),
        )

        assertEquals(0, activeCaptionIndexAt(cues, 2_500L))
        assertNull(activeCaptionIndexAt(cues.takeLast(1), 2_500L))
    }

    @Test
    fun visibleCaptionBlocksAndActiveIndexHandleBoundaries() {
        val cues = listOf(
            CaptionCueUi(1_000L, 2_000L, "Before"),
            CaptionCueUi(4_500L, 6_000L, "Crosses start"),
            CaptionCueUi(7_000L, 9_000L, "Inside"),
            CaptionCueUi(12_000L, 14_000L, "After clip"),
            CaptionCueUi(8_000L, 8_000L, "Zero duration"),
        )
        val window = TimelineWindow(4_000L, 13_000L)
        val blocks = visibleCaptionBlocks(cues, window, clipStartMs = 5_000L, clipEndMs = 10_000L)

        assertEquals(3, blocks.size)
        assertEquals(1, blocks[0].index)
        assertTrue(blocks[0].insideClip)
        assertEquals(2, blocks[1].index)
        assertTrue(blocks[1].insideClip)
        assertEquals(3, blocks[2].index)
        assertFalse(blocks[2].insideClip)
        assertEquals(1f, blocks[2].endFraction, 0.0001f)

        assertEquals(1, activeCaptionIndexAt(cues, 4_500L))
        assertNull(activeCaptionIndexAt(cues, 6_000L))
        assertEquals(2, activeCaptionIndexAt(cues, 7_500L))
    }
}
