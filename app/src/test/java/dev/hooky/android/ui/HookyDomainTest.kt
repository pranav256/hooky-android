package dev.hooky.android.ui

import dev.hooky.android.media.ExportCaptionCue
import dev.hooky.android.storage.ProjectRecord
import org.junit.Assert.*
import org.junit.Test

class HookyDomainTest {
    private val project = ProjectRecord(name = "Interview", sourceUri = "content://media/1",
        durationMs = 50_000, framing = "center", captionStyle = "crimson")
    private val clip = HookSuggestion("a", "Opening", "", 20_000, 40_000,
        listOf(CaptionCueUi(29_000, 32_000, "Across the draft boundary")), 0.4f, 0.7f)

    @Test fun exportKeepsTheCropAndRetimesTheDraftOnce() {
        assertNull(HookyDomain.validateProject(project, listOf(clip)))
        val spec = HookyDomain.exportSpec(project, clip)
        assertEquals(clip.cropX, spec.cropX)
        assertEquals(clip.cropY, spec.cropY)
        assertEquals(project.framing, spec.framing)
        assertEquals(project.captionStyle, spec.captionStyle)
        assertEquals(listOf(ExportCaptionCue(9_000, 12_000, "Across the draft boundary")), spec.captions)
        assertEquals(10_000L, spec.copy(draft = true).withDraftDuration().captions.single().endMs)
    }

    @Test fun invalidCaptionsAndDuplicateClipsAreRejectedBeforeExport() {
        assertNotNull(HookyDomain.validateProject(project, listOf(clip.copy(endMs = 31_000))))
        assertNotNull(HookyDomain.validateProject(project, listOf(clip, clip)))
    }
}
