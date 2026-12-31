package dev.pivocut.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CaptionSrtTest {
    @Test fun matchesStudioClipRelativeFixture() {
        val cues = listOf(
            CaptionCueUi(10_000, 13_000, "Corrected café 😊"),
            CaptionCueUi(15_125, 22_000, "Keep the gap.\n你好"),
            CaptionCueUi(22_000, 23_000, "Outside the clip"),
        )
        assertEquals(
            "1\r\n00:00:00,000 --> 00:00:00,500\r\nCorrected café 😊\r\n\r\n" +
                "2\r\n00:00:02,625 --> 00:00:07,625\r\nKeep the gap.\r\n你好\r\n\r\n",
            captionSrt(cues, 12_500, 20_125),
        )
        assertEquals(10_000L, cues.first().startMs)
        assertEquals(22_000L, cues[1].endMs)
    }

    @Test fun supportsHourRolloverAndRemovesBlankLinesInsideCues() {
        assertEquals("1\r\n01:00:00,000 --> 01:00:01,000\r\nFirst\r\nSecond\r\n\r\n",
            captionSrt(listOf(CaptionCueUi(3_600_000, 3_601_000, " First\r\n\r\nSecond ")), 0, 3_601_000))
    }

    @Test fun sortsCaptionsWithoutChangingSource() {
        val cues = listOf(CaptionCueUi(2_000, 3_000, "Second"), CaptionCueUi(0, 1_000, "First"))
        assertEquals(true, captionSrt(cues, 0, 3_000).startsWith("1\r\n00:00:00,000 --> 00:00:01,000\r\nFirst"))
        assertEquals("Second", cues.first().text)
    }

    @Test fun rejectsEmptyInvalidAndOutOfRangeCaptions() {
        listOf(emptyList(), listOf(CaptionCueUi(2_000, 3_000, "Outside")),
            listOf(CaptionCueUi(0, 1_000, " ")), listOf(CaptionCueUi(0, 1_000, "x\u0000")),
            listOf(CaptionCueUi(-1, 1_000, "Invalid")), listOf(CaptionCueUi(0, 1_000, "x".repeat(1001))),
            List(201) { CaptionCueUi(it.toLong(), it + 1L, "Too many") },
            List(2) { CaptionCueUi(0, 1_000, "Duplicate interval") },
        ).forEach { cues -> assertThrows(IllegalArgumentException::class.java) { captionSrt(cues, 0, 1_000) } }
        assertThrows(IllegalArgumentException::class.java) { captionSrt(listOf(CaptionCueUi(0, 1_000, "Caption")), 1_000, 1_000) }
    }
}
