package dev.pivocut.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipTimingTest {
    @Test
    fun timestampsKeepMillisecondPrecisionForLongVideos() {
        assertEquals("1:54:13.857", formatClipTime(6_853_857L))
        assertEquals(6_853_857L, parseClipTime("1:54:13.857"))
        assertEquals(6_853_857L, parseClipTime("114:13.857"))
    }

    @Test
    fun fractionalSecondsArePaddedWithoutRounding() {
        assertEquals(1_200L, parseClipTime("1.2"))
        assertEquals(1_230L, parseClipTime("0:01.23"))
        assertEquals(1_234L, parseClipTime("0:01.234"))
        assertEquals("0:01.234", formatClipTime(1_234L))
        assertEquals(60_000L, parseClipTime(" 1:00 "))
    }

    @Test
    fun invalidAndAmbiguousTimesStayInvalid() {
        listOf("", "-1", "+1", "1:", ":01", "1.", "1:60", "1:60:00", "1:02:60", "1:2:3:4",
            "1.2345", "1e3", "1,5", "1: 02", "NaN").forEach { assertNull(it, parseClipTime(it)) }
    }

    @Test
    fun overflowCannotTurnIntoAValidTimestamp() {
        assertNull(parseClipTime("9223372036854775807"))
        assertNull(parseClipTime("9223372036854775807:59:59.999"))
        assertEquals(Long.MAX_VALUE, parseClipTime(formatClipTime(Long.MAX_VALUE)))
    }

    @Test
    fun nudgesStopAtTheOtherBoundaryAndTheSourceEdge() {
        assertEquals(9_999L, shiftClipTime(9_950L, 100L, 0L, 9_999L))
        assertEquals(0L, shiftClipTime(50L, -100L, 0L, 9_999L))
        assertEquals(10_001L, shiftClipTime(10_050L, -100L, 10_001L, 20_000L))
        assertEquals(20_000L, shiftClipTime(19_950L, 1_000L, 10_001L, 20_000L))
    }

    @Test
    fun veryLargeNudgesClampWithoutOverflow() {
        assertEquals(Long.MAX_VALUE, shiftClipTime(Long.MAX_VALUE - 10L, 100L, 0L, Long.MAX_VALUE))
        assertEquals(0L, shiftClipTime(10L, Long.MIN_VALUE, 0L, Long.MAX_VALUE))
    }

    @Test fun playbackTrimmingUsesTheSourceOffsetAndKeepsOtherEdits() {
        val clip = HookSuggestion("clip", "Title", "Reason", 60000, 70000,
            listOf(CaptionCueUi(61000, 69000, "Words")), cropX = .2f)
        assertEquals(clip.copy(startMs = 62500), trimClipAtPosition(clip, 2500, trimStart = true))
        assertEquals(clip.copy(endMs = 62500), trimClipAtPosition(clip, 2500, trimStart = false))
        assertEquals(clip, trimClipAtPosition(clip, 0, trimStart = true))
        assertEquals(clip, trimClipAtPosition(clip, 10000, trimStart = false))
    }

    @Test fun playbackTrimmingCannotCreateAnEmptyOrOutOfBoundsClip() {
        val clip = HookSuggestion("clip", "Title", "", 60000, 70000)
        assertNull(trimClipAtPosition(clip, 10000, trimStart = true))
        assertNull(trimClipAtPosition(clip, 0, trimStart = false))
        assertNull(trimClipAtPosition(clip, -1, trimStart = true))
        assertNull(trimClipAtPosition(clip, 10001, trimStart = false))
        assertNull(trimClipAtPosition(clip.copy(endMs = 60000), 0, trimStart = true))
    }
}
