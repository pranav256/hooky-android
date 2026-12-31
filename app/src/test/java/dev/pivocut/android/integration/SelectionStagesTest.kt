package dev.pivocut.android.integration

import dev.pivocut.android.ui.CaptionCueUi
import dev.pivocut.android.ui.HookSuggestion
import org.junit.Assert.*
import org.junit.Test

class SelectionStagesTest {
    @Test fun sectionsCoverTheWholeTimelineAndOverlapAtBoundaries() {
        val cues = List(2000) { i -> CaptionCueUi(i * 4000L, i * 4000L + 3000, "Caption $i") }
        val sections = transcriptSections(cues)
        assertTrue(sections.size > 10)
        assertEquals(cues.toSet(), sections.flatten().toSet())
        sections.zipWithNext().forEach { (a, b) -> assertTrue(a.last().startMs > b.first().startMs) }
        assertEquals(cues.last(), sections.last().last())
    }

    @Test fun denseCaptionsStayWithinTheRequestBudgetWithoutDroppingCues() {
        val cues = List(400) { i -> CaptionCueUi(i * 100L, i * 100L + 90, "x".repeat(900)) }
        val sections = transcriptSections(cues)
        assertEquals(cues.toSet(), sections.flatten().toSet())
        assertTrue(sections.all { section -> section.sumOf { it.text.length } <= 45_000 })
    }

    @Test fun globalSelectionKeepsRankOrderAndDropsOverlappingCandidates() {
        fun hook(id: String, start: Long, end: Long) = HookSuggestion(id, id, "Reason", start, end)
        val strongest = hook("best", 30_000, 60_000)
        val overlap = hook("overlap", 50_000, 80_000)
        val later = hook("later", 80_000, 110_000)
        assertEquals(listOf(strongest, later), nonOverlappingHooks(listOf(strongest, overlap, strongest, later)))
    }
}
