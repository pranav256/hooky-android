package dev.pivocut.android.integration

import dev.pivocut.android.ui.CaptionCueUi
import dev.pivocut.android.ui.PivocutDomain
import dev.pivocut.android.storage.ProjectRecord
import kotlinx.coroutines.CancellationException
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalRecoveryTest {
    @Test fun rateLimitedSelectionSwitchesToLocalWithoutRetrying() = runBlocking {
        var requests = 0
        val cues = List(12) { CaptionCueUi(it * 2500L, (it + 1) * 2500L, "A sentence about music.") }
        val clips = selectClips(cues, "music", { _, _ -> }) {
            retryGemini({}, { error("Do not wait on a rate-limited selection") }, localFallback = true) {
                requests++
                GeminiResponse(429, byteArrayOf(), 4000)
            }
            error("Unexpected response")
        }
        assertEquals(1, requests)
        assertTrue(clips.isNotEmpty())
        assertEquals(localClips(cues, "music"), clips)
    }

    @Test fun outageIdentifiesTheExactStatusWithoutResponseContent() = runBlocking {
        val failure = runCatching {
            retryGemini({}, {}) { GeminiResponse(503, "private".toByteArray()) }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(failure!!.message.orEmpty().contains("503"))
        assertFalse(failure.message.orEmpty().contains("private"))
    }
    @Test fun backupRequiresOptInAndCannotBypassRateLimitsOrCancellation() = runBlocking {
        for (status in listOf(404, 429, 503, 403)) {
            val calls = mutableListOf<String>()
            val result = runCatching {
                withAlternateModel("one", "two", {}) { model ->
                    calls += model
                    if (model == "one") throw ProviderFailure(status, "failure")
                    model
                }
            }
            if (status in listOf(404, 503)) assertEquals("two", result.getOrThrow())
            else assertEquals(listOf("one"), calls)
        }
        for (problem in listOf(ProviderFailure(503, "later", cooldown = true), CancellationException())) {
            var calls = 0
            val error = runCatching { withAlternateModel("one", "two", {}) { calls++; throw problem } }.exceptionOrNull()
            assertSame(problem, error)
            assertEquals(1, calls)
        }
        assertEquals(3000L, retryDelay("3", 0, 0))
        assertEquals(9000L, retryDelay("date", 10000, 1000))
        assertFalse(canSplit(ProviderFailure(429, "rate"), 90000))
        assertTrue(canSplit(ProviderFailure(503, "busy"), 56000))
        assertFalse(canSplit(ProviderFailure(503, "busy"), 30000))
    }

    @Test fun selectionFavorsFocusAndCompleteSpeechAndBoundedNonOverlappingCuts() {
        val cues = List(180) { i -> CaptionCueUi(i * 3000L, (i + 1) * 3000L,
            if (i == 145) "How do ocean currents work?" else "Sentence $i.") }
        val cuts = localClips(cues, "ocean")
        assertTrue(cuts.first().captions.contains(cues[145]))
        assertEquals(8, cuts.size)
        assertEquals(cuts, localClips(cues, "ocean"))
        assertTrue(cuts.all { it.endMs - it.startMs in 15000..60000 && it.captions.isNotEmpty() })
        assertTrue(cuts.sortedBy { it.startMs }.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
        val project = ProjectRecord(name = "Ocean", sourceUri = "file:///fixture", durationMs = 540000)
        assertNull(PivocutDomain.validateProject(project, cuts))
        val duplicate = cuts.first().copy(id = "copy", title = "Different label")
        assertEquals(cuts, PivocutDomain.uniqueExports(project, cuts + duplicate))
        assertEquals(9, PivocutDomain.uniqueExports(project, cuts + duplicate.copy(cropX = .2f)).size)
        assertTrue(localClips(listOf(cues.first(), cues.last()), "").isEmpty())
    }
}
