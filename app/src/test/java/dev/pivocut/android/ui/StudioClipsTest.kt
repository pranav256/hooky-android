package dev.pivocut.android.ui

import dev.pivocut.android.media.CaptionWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StudioClipsTest {
    @Test
    fun actualWordTimingsSurviveSplitMergeShiftAndSafeTrim() {
        val words = listOf(CaptionWord(1200, 1500, "one"), CaptionWord(2000, 2500, "two"))
        val cue = CaptionCueUi(1000, 3000, "one two", words)
        val split = requireNotNull(splitCaption(cue, 3))
        assertEquals(CaptionCueUi(1000, 2000, "one", words.take(1)), split.first)
        assertEquals(CaptionCueUi(2000, 3000, "two", words.drop(1)), split.second)
        assertEquals(words, requireNotNull(mergeCaptions(split.first, split.second)).words)
        assertEquals(words.map { it.copy(startMs = it.startMs + 100, endMs = it.endMs + 100) },
            requireNotNull(shiftCaptions(listOf(cue), 100, 5000)).single().words)
        assertEquals(words, captionsInRange(listOf(cue), 1100, 2700).single().words)
        assertEquals(words.first().copy(startMs = 1300), captionsInRange(listOf(cue), 1300, 2700).single().words.first())
    }

    @Test
    fun splitInsideWordAndTrimRemovingWordsDoNotKeepFalseAlignment() {
        val words = listOf(CaptionWord(1000, 1500, "one"), CaptionWord(2000, 2500, "two"))
        val cue = CaptionCueUi(1000, 3000, "one two", words)
        val split = requireNotNull(splitCaption(cue, 1))
        assertEquals(emptyList<CaptionWord>(), split.first.words)
        assertEquals(emptyList<CaptionWord>(), split.second.words)
        val trimmed = captionsInRange(listOf(cue), 1700, 2700).single()
        assertEquals(words.drop(1), trimmed.words)
        assertEquals(listOf(1), trimmed.wordIndices)
        assertEquals(listOf(1), shiftCaptions(listOf(trimmed), 100, 5000)!!.single().wordIndices)
        assertEquals(emptyList<CaptionWord>(), captionsInRange(listOf(cue, cue.copy(text = "other text", words = emptyList())), 1700, 2700).single().words)
    }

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

    @Test fun splittingAtTheCursorKeepsBothTextsAndDividesSourceTime() {
        val cue = CaptionCueUi(1000, 11000, "first 😀 second")
        assertEquals(
            CaptionCueUi(1000, 6000, "first 😀") to CaptionCueUi(6000, 11000, "second"),
            splitCaption(cue, "first 😀".length),
        )
    }

    @Test fun splittingRejectsEmptySidesBrokenCharactersAndZeroDuration() {
        val cue = CaptionCueUi(0, 1000, "one 😀 two")
        listOf(-1, 0, 5, cue.text.length, cue.text.length + 1).forEach {
            assertNull(splitCaption(cue, it))
        }
        assertNull(splitCaption(CaptionCueUi(0, 1000, "e\u0301x"), 1))
        assertNull(splitCaption(CaptionCueUi(0, 1000, "one   "), 3))
        assertNull(splitCaption(CaptionCueUi(0, 1, "one two"), 3))
        assertNull(splitCaption(CaptionCueUi(10, 0, "one two"), 3))
    }

    @Test fun mergingKeepsDisplayOrderAndCoversBothOriginalRanges() {
        assertEquals(
            CaptionCueUi(1000, 8000, "Second\nFirst"),
            mergeCaptions(CaptionCueUi(6000, 8000, "Second"), CaptionCueUi(1000, 4000, "First")),
        )
        assertNull(mergeCaptions(CaptionCueUi(0, 1000, "x".repeat(1000)), CaptionCueUi(1000, 2000, "y")))
        assertNull(mergeCaptions(CaptionCueUi(0, 1000, " "), CaptionCueUi(1000, 2000, "y")))
        assertEquals(
            "😀".repeat(499) + "\nx",
            mergeCaptions(CaptionCueUi(0, 1000, "😀".repeat(499)), CaptionCueUi(1000, 2000, "x"))?.text,
        )
    }

    @Test fun shiftingMovesEveryCaptionWithoutChangingSpacingOrDuration() {
        val cues = listOf(CaptionCueUi(500, 1500, "one"), CaptionCueUi(2000, 2500, "two"))
        assertEquals(listOf(CaptionCueUi(400, 1400, "one"), CaptionCueUi(1900, 2400, "two")),
            shiftCaptions(cues, -100, 3000))
        assertEquals(cues, shiftCaptions(cues, 0, 3000))
        assertNull(shiftCaptions(cues, -501, 3000))
        assertNull(shiftCaptions(cues, 501, 3000))
        assertEquals(listOf(CaptionCueUi(500, 1500, "one"), CaptionCueUi(2000, 2500, "two")), cues)
    }

    @Test fun shiftingRejectsInvalidTimesAndOverflowWithoutDroppingCaptions() {
        assertNull(shiftCaptions(emptyList(), 100, 3000))
        assertNull(shiftCaptions(listOf(CaptionCueUi(-1, 200, "one")), 100, 3000))
        assertNull(shiftCaptions(listOf(CaptionCueUi(200, 200, "one")), 100, 3000))
        assertNull(shiftCaptions(listOf(CaptionCueUi(0, 3001, "one")), -100, 3000))
        val cue = CaptionCueUi(Long.MAX_VALUE - 200, Long.MAX_VALUE - 100, "one")
        assertNull(shiftCaptions(listOf(cue), Long.MAX_VALUE, Long.MAX_VALUE))
        assertNull(shiftCaptions(listOf(cue), Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(listOf(cue.copy(startMs = Long.MAX_VALUE - 100, endMs = Long.MAX_VALUE)),
            shiftCaptions(listOf(cue), 100, Long.MAX_VALUE))
    }

    @Test fun captionToolsRespectUnicodeLimitsAndLongSourceTimes() {
        val text = "😀".repeat(500)
        assertEquals(
            CaptionCueUi(0, Long.MAX_VALUE / 2, text.take(500)) to
                CaptionCueUi(Long.MAX_VALUE / 2, Long.MAX_VALUE, text.drop(500)),
            splitCaption(CaptionCueUi(0, Long.MAX_VALUE, text), 500),
        )
        assertNull(splitCaption(CaptionCueUi(0, 3000, "x".repeat(1001)), 500))
        assertNull(splitCaption(CaptionCueUi(-1, 3000, "one two"), 3))
        assertNull(mergeCaptions(CaptionCueUi(0, 1000, "one\u0000"), CaptionCueUi(1000, 2000, "two")))
        assertNull(mergeCaptions(CaptionCueUi(1000, 0, "one"), CaptionCueUi(1000, 2000, "two")))
        val merged = requireNotNull(mergeCaptions(
            CaptionCueUi(0, 1000, "😀".repeat(499)), CaptionCueUi(1000, 2000, "x".repeat(500)),
        ))
        assertEquals(1000, merged.text.codePointCount(0, merged.text.length))
    }
}
