package dev.pivocut.android.ui

import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import org.junit.Assert.*
import org.junit.Test

class JobOutcomeTest {
    private val studio = JobRecord(projectId = "p", kind = "studio", status = "completed", progress = 1f)
    private val project = ProjectRecord(name = "Film", sourceUri = "content://old", durationMs = 1000)

    @Test fun schedulingDoesNotMeanSavedAndWaitsHaveNoFakePercentage() {
        assertEquals("REVIEW READY", studio.outcomeLabel())
        assertEquals("STOPPED", studio.copy(status = "cancelled").outcomeLabel())
        assertNull(studio.copy(status = "retrying").fraction())
        assertNull(studio.copy(status = "queued", progress = 0f).fraction())
        assertNull(studio.copy(status = "running", progress = -1f).fraction())
        assertEquals(.25f, studio.copy(status = "running", progress = .25f).fraction())
    }

    @Test fun onlyTheOriginalSourceGetsPersistentAccess() {
        val saved = project.copy(sourceKey = "key", sourceSizeBytes = 42, hooksJson = "manual edit")
        var grants = 0
        fun ProjectRecord.pick(uri: String, key: String = "key", duration: Long = 1000, size: Long = 42) =
            relink(uri, key, duration, size) { grants++ }
        assertThrows(IllegalArgumentException::class.java) { project.pick("content://new") }
        assertThrows(IllegalArgumentException::class.java) { saved.pick("content://old", "other") }
        assertThrows(IllegalArgumentException::class.java) { saved.pick("content://new", duration = 999) }
        assertThrows(IllegalArgumentException::class.java) { saved.pick("content://new", size = 41) }
        assertEquals(0, grants)
        assertEquals(project.copy(sourceKey = "key"), project.pick("content://old"))
        assertEquals(saved.copy(sourceUri = "content://new"), saved.pick("content://new"))
        assertEquals(2, grants)
    }

    @Test fun savingAnEditPreservesNewerSourceAndAnalysisAndExplicitCaptionReplacement() {
        val latest = project.copy(topic = "new focus", sourceKey = "hash", captionKey = "automatic",
            sourceCaptionsJson = "saved", hooksKey = "selection")
        val draft = project.copy(hooksJson = "edited", sourceCaptionsJson = "supplied", cropX = .2f)
        val merged = latest.mergeDraft(draft, false)
        assertEquals(latest.copy(hooksJson = "edited", hooksKey = "manual", cropX = .2f), merged)
        assertEquals("selection", latest.mergeDraft(latest, false).hooksKey)
        assertEquals(merged.copy(sourceCaptionsJson = "supplied", captionKey = null), latest.mergeDraft(draft, true))
        assertEquals("manual", project.mergeDraft(draft, false).hooksKey)
    }
}
