package dev.pivocut.android.ui

import dev.pivocut.android.storage.JobRecord
import org.junit.Assert.*
import org.junit.Test

class JobOutcomeDeviceTest {
    private val parent = JobRecord(projectId = "p", kind = "studio", status = "completed",
        requestJson = """{"exportJobs":["a","b","c"]}""")
    private val saved = JobRecord(id = "a", projectId = "p", kind = "export", verified = true,
        status = "completed", outputFilesJson = """["content://media/1"]""")

    @Test fun onlyTheVerifiedChildrenOfThisBatchCount() {
        val pending = saved.copy(id = "c", status = "queued")
        val rows = listOf(saved, saved.copy(id = "b", status = "failed"), pending,
            saved.copy(id = "unrelated")).associateBy { it.id }
        val partial = parent.batchSummary(rows)!!
        assertEquals("1 of 3 saved · 1 waiting · 1 needs attention", partial.message)
        assertEquals("PARTIAL", partial.label)
        assertNull(pending.outputUri())
        assertNull(parent.outputUri())
        val retried = parent.batchSummary(rows + ("b" to saved.copy(id = "b", outputFilesJson = """["content://media/2"]""")))!!
        assertEquals(2, retried.saved)
        assertEquals(0, retried.failed)
    }

    @Test fun missingForeignStoppedAndDuplicateOutputsNeverCountAsSaved() {
        val stopped = saved.copy(id = "b", status = "cancelled")
        val rows = listOf(saved, stopped, saved.copy(id = "c")).associateBy { it.id }
        assertEquals("1 of 3 saved · 1 stopped · 1 needs attention", parent.batchSummary(rows)!!.message)
        assertEquals(2, parent.batchSummary(rows - "c" + ("a" to saved.copy(projectId = "other")))!!.failed)
        assertNull(saved.copy(verified = false).outputUri())
        assertNull(saved.copy(outputFilesJson = "[]").outputUri())
        assertNull(saved.copy(outputFilesJson = "garbage").outputUri())
        assertNull(parent.copy(requestJson = null).batchSummary(rows))
    }

    @Test fun waitingAndActiveClipsKeepTheirOrdinalAndLastUpdate() {
        val waiting = saved.copy(id = "b", status = "retrying", message = "Waiting for network", updatedAt = Long.MAX_VALUE)
        val rows = listOf(saved, waiting, saved.copy(id = "c", status = "queued")).associateBy { it.id }
        val batch = parent.batchSummary(rows)!!
        assertEquals(2, batch.position)
        assertEquals(Long.MAX_VALUE, batch.updatedAt)
        assertTrue(batch.detail.contains("Clip 2 of 3 · Waiting for network"))
        val complete = parent.batchSummary(rows + mapOf(
            "b" to saved.copy(id = "b", outputFilesJson = """["content://media/2"]"""),
            "c" to saved.copy(id = "c", outputFilesJson = """["content://media/3"]""")))!!
        assertEquals("ALL SAVED", complete.label)
        assertEquals("3 of 3 saved", complete.message)
    }
}
