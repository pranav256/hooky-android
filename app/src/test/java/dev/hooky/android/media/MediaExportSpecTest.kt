package dev.hooky.android.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MediaExportSpecTest {
    private val source = "content://media/video/42"

    @Test
    fun draftShortensClipAndClipsCaptionTiming() {
        val draft = MediaExportSpec(
            sourceUri = source,
            startMs = 60_000,
            endMs = 90_000,
            draft = true,
            captions = listOf(
                ExportCaptionCue(8_000, 12_000, "Ends outside the draft"),
                ExportCaptionCue(12_000, 14_000, "Outside the draft"),
            ),
        ).withDraftDuration()

        assertEquals(70_000L, draft.endMs)
        assertEquals(listOf(ExportCaptionCue(8_000, 10_000, "Ends outside the draft")), draft.captions)
    }

    @Test
    fun captionsMustUseClipRelativeTiming() {
        assertThrows(IllegalArgumentException::class.java) {
            MediaExportSpec(
                sourceUri = source,
                startMs = 60_000,
                endMs = 70_000,
                captions = listOf(ExportCaptionCue(60_000, 61_000, "Source-relative")),
            )
        }
    }

    @Test
    fun normalizedCropTracksTheRequestedHorizontalCenter() {
        val centered = normalizedCrop(1920, 1080, 0.5f, 0.5f)
        val left = normalizedCrop(1920, 1080, 0f, 0.5f)
        val right = normalizedCrop(1920, 1080, 1f, 0.5f)

        assertEquals(-centered.right, centered.left, 0.0001f)
        assertEquals(-1f, left.left, 0.0001f)
        assertEquals(1f, right.right, 0.0001f)
        assertEquals(2f, centered.top - centered.bottom, 0.0001f)
    }
}
