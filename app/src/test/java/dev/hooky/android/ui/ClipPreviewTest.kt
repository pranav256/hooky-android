package dev.hooky.android.ui

import dev.hooky.android.media.ExportCaptionCue
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipPreviewTest {
    @Test
    fun trimmingOverlappingCaptionsShowsTheSameTextBeforeAndAfterSave() {
        val draft = HookSuggestion(
            "clip", "Title", "", 1500, 2000,
            listOf(CaptionCueUi(0, 3000, "One"), CaptionCueUi(1000, 4000, "Two")),
        )
        val saved = draft.copy(captions = captionsInRange(draft.captions, draft.startMs, draft.endMs))
        assertEquals(listOf(ExportCaptionCue(0, 500, "One\nTwo")), previewCaptionCues(saved))
        assertEquals(previewCaptionCues(saved), previewCaptionCues(draft))
    }

    @Test
    fun previewIgnoresBlankDraftsAndRepeatedTextWhenTrimCollapsesTimings() {
        val draft = HookSuggestion(
            "clip", "Title", "", 1500, 2000,
            listOf(
                CaptionCueUi(0, 3000, "One"),
                CaptionCueUi(500, 2500, " "),
                CaptionCueUi(1000, 4000, "Two"),
                CaptionCueUi(1250, 2500, "One"),
            ),
        )
        assertEquals(listOf(ExportCaptionCue(0, 500, "One\nTwo")), previewCaptionCues(draft))
    }

    @Test
    fun previewConvertsSourceTimesAndClipsCaptionsAtBothTrimBoundaries() {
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
                ExportCaptionCue(0, 1_000, "Crosses start"),
                ExportCaptionCue(2_000, 4_000, "Within the cut"),
                ExportCaptionCue(9_000, 10_000, "Crosses end"),
            ),
            previewCaptionCues(hook),
        )
    }
}
