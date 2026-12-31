package dev.pivocut.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipEditingDeviceTest {
    @Test fun editedCaptionsAndTrimSurviveSavingAndReopening() {
        val (first, second) = requireNotNull(splitCaption(CaptionCueUi(1000, 5000, "one two"), 3))
        val shifted = requireNotNull(shiftCaptions(listOf(first, second, CaptionCueUi(6000, 7000, "three")), 100, 10_000))
        val clip = HookSuggestion(
            "edited", "Edited clip", "", 0, 8000,
            listOf(shifted[0], requireNotNull(mergeCaptions(shifted[1], shifted[2]))), .2f, .8f,
            CoverDesign("A different angle", CoverStyle.Script, .3f),
        )
        val trimmed = requireNotNull(trimClipAtPosition(clip, 1500, trimStart = true))
        val saved = trimmed.copy(captions = captionsInRange(trimmed.captions, trimmed.startMs, trimmed.endMs))
        val reopened = decodeSuggestions(encodeSuggestions(listOf(saved))).single()
        assertEquals(saved, reopened)
        assertEquals(previewCaptionCues(saved), previewCaptionCues(reopened))
    }
}
