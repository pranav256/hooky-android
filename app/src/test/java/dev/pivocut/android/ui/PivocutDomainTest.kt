package dev.pivocut.android.ui

import dev.pivocut.android.media.ExportCaptionCue
import dev.pivocut.android.media.ClipEffects
import dev.pivocut.android.media.SubtitleLayout
import dev.pivocut.android.storage.ProjectRecord
import org.junit.Assert.*
import org.junit.Test

class PivocutDomainTest {
    private val project = ProjectRecord(name = "Interview", sourceUri = "content://media/1",
        durationMs = 50_000, framing = "center", captionStyle = "crimson")
    private val clip = HookSuggestion("a", "Opening", "", 20_000, 40_000,
        listOf(CaptionCueUi(29_000, 32_000, "Across the draft boundary")), 0.4f, 0.7f)

    @Test fun exportKeepsTheCropAndRetimesTheDraftOnce() {
        assertNull(PivocutDomain.validateProject(project, listOf(clip)))
        val spec = PivocutDomain.exportSpec(project, clip)
        assertEquals(clip.cropX, spec.cropX)
        assertEquals(clip.cropY, spec.cropY)
        assertEquals(project.framing, spec.framing)
        assertEquals(project.captionStyle, spec.captionStyle)
        assertEquals(listOf(ExportCaptionCue(9_000, 12_000, "Across the draft boundary")), spec.captions)
        assertEquals(10_000L, spec.copy(draft = true).withDraftDuration().captions.single().endMs)
    }

    @Test fun invalidCaptionsAndDuplicateClipsAreRejectedBeforeExport() {
        assertNotNull(PivocutDomain.validateProject(project, listOf(clip.copy(endMs = 31_000))))
        assertNotNull(PivocutDomain.validateProject(project, listOf(clip, clip)))
    }

    @Test fun editedSettingsReachExportsAndKeepDistinctVersions() {
        val edited = clip.copy(id = "edited", subtitleLayout = SubtitleLayout(position = "top"),
            effects = ClipEffects(zoom = 1.5f, textOverlay = "Title\nline two"))
        val spec = PivocutDomain.exportSpec(project, edited)
        assertEquals(edited.subtitleLayout, spec.subtitleLayout)
        assertEquals(edited.effects, spec.effects)
        assertEquals(listOf(clip, edited), PivocutDomain.uniqueExports(project, listOf(clip, edited, edited.copy(id = "duplicate"))))
        val reset = edited.copy(subtitleLayout = null, effects = ClipEffects())
        assertEquals(PivocutDomain.exportSpec(project, clip), PivocutDomain.exportSpec(project, reset))
    }

    @Test fun invalidEditorSettingsCannotBeExported() {
        assertNotNull(PivocutDomain.validateClip(clip.copy(effects = ClipEffects(audioVolume = Float.NaN)), project.durationMs))
        assertNotNull(PivocutDomain.validateClip(clip.copy(subtitleLayout = SubtitleLayout(position = "left")), project.durationMs))
    }
}
