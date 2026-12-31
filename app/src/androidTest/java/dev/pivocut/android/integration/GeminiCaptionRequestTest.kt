package dev.pivocut.android.integration

import dev.pivocut.android.ui.CaptionCueUi
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class GeminiCaptionRequestTest {
    private val cues = listOf(
        CaptionCueUi(1_000, 9_000, "A complete setup."),
        CaptionCueUi(9_000, 18_000, "Its payoff."),
    )

    @Test
    fun buildsTextOnlyRequestWithOriginalTimecodes() {
        val body = GeminiCaptionRequest.buildBody("Local video", 30_000, "Useful explanations", cues)
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(2, parts.length())
        for (index in 0 until parts.length()) {
            val part = parts.getJSONObject(index)
            assertEquals(1, part.length())
            assertFalse(part.getString("text").isBlank())
        }
        val evidence = JSONObject(parts.getJSONObject(1).getString("text"))
        val sent = evidence.getJSONArray("sourceCaptions")
        assertEquals(1_000L, sent.getJSONObject(0).getLong("startMs"))
        assertEquals("Its payoff.", sent.getJSONObject(1).getString("text"))
    }

    @Test
    fun rejectsMissingCaptionsAndInventedTimestamp() {
        assertThrows(IOException::class.java) {
            GeminiCaptionRequest.buildBody("Local video", 30_000, "", emptyList())
        }
        assertThrows(IOException::class.java) {
            GeminiCaptionRequest.parseHooks(hookResponse(1_500), 30_000, cues)
        }
    }

    @Test
    fun derivesCaptionWordsAndTimingFromSource() {
        val hook = GeminiCaptionRequest.parseHooks(hookResponse(1_000), 30_000, cues).single()
        assertEquals(cues, hook.captions)
        assertEquals(0.5f, hook.cropX)
        assertEquals(0.5f, hook.cropY)
    }

    private fun hookResponse(startMs: Long) = """
        {"hooks":[{"id":"one","title":"A setup and payoff","reason":"A complete explanation.",
        "startMs":$startMs,"endMs":18000,"cropX":0.9,
        "captions":[{"startMs":1000,"endMs":18000,"text":"Invented words"}]}]}
    """.trimIndent()
}
