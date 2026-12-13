package dev.hooky.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StudioClipsTest {
    @Test
    fun captionsRemainInSourceTimeAndAreClippedAtBothEdges() {
        val cues = listOf(
            CaptionCueUi(0, 1000, "before"),
            CaptionCueUi(1000, 2500, "first"),
            CaptionCueUi(3000, 4500, "last"),
            CaptionCueUi(5000, 6000, "after"),
        )
        assertEquals(
            listOf(CaptionCueUi(2000, 2500, "first"), CaptionCueUi(3000, 4000, "last")),
            captionsInRange(cues, 2000, 4000),
        )
    }

    @Test
    fun clippingOverlappingCuesPreservesBothTextsWithoutDuplicateTimings() {
        val cues = listOf(CaptionCueUi(0, 3000, "One"), CaptionCueUi(1000, 4000, "Two"))
        assertEquals(listOf(CaptionCueUi(1500, 2000, "One\nTwo")), captionsInRange(cues, 1500, 2000))
    }

    @Test
    fun addingAfterTrimUsesOnlyTheLastVisibleEndAndRespectsAnOccupiedTail() {
        val cues = listOf(CaptionCueUi(0, 2000, "First"), CaptionCueUi(6000, 7000, "Later"))
        assertEquals(2000L, nextCaptionStartMs(cues, 0, 5000))
        assertEquals(3000L, nextCaptionStartMs(cues, 3000, 6000))
        assertNull(nextCaptionStartMs(cues, 3000, 6500))
    }
}
