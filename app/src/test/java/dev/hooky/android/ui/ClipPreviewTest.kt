package dev.hooky.android.ui

import dev.hooky.android.media.ExportCaptionCue
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipPreviewTest {
    @Test
    fun previewKeepsSourceTimesAndClipsCaptionsAtBothTrimBoundaries() {
        val hook = HookSuggestion(
            id = "preview",
            title = "Selected cut",
            reason = "",
            startMs = 60_000,
            endMs = 70_000,
            captions = listOf(
                CaptionCueUi(58_000, 60_000, "Before the cut"),
                CaptionCueUi(59_000, 61_000, "Crosses start"),
                CaptionCueUi(62_000, 64_000, "Within the cut"),
                CaptionCueUi(69_000, 72_000, "Crosses end"),
                CaptionCueUi(70_000, 72_000, "After the cut"),
                CaptionCueUi(65_000, 66_000, " "),
            ),
        )

        assertEquals(
            listOf(
                ExportCaptionCue(60_000, 61_000, "Crosses start"),
                ExportCaptionCue(62_000, 64_000, "Within the cut"),
                ExportCaptionCue(69_000, 70_000, "Crosses end"),
            ),
            previewCaptionCues(hook),
        )
    }
}
