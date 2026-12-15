package dev.hooky.android.media

import org.junit.Assert.*
import org.junit.Test

class CaptionPhrasesTest {
    @Test fun seeksRespectGapsAndExclusiveEnds() {
        val cues = captionPhrases(listOf(ExportCaptionCue(200, 500, "later"), ExportCaptionCue(10, 100, "first")))
        assertEquals("later", cues.phraseAt(200)?.text)
        assertNull(cues.phraseAt(100))
        assertEquals("first", cues.phraseAt(99)?.text)
        assertNull(cues.phraseAt(500))
        assertNull(emptyList<ExportCaptionCue>().phraseAt(0))
    }

    @Test fun phrasesPreserveWordsAndStayWithinCueTiming() {
        val text = "One two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen"
        val phrases = captionPhrases(listOf(ExportCaptionCue(1000, 7000, text)))
        assertEquals(text, phrases.joinToString(" ") { it.text })
        assertEquals(1000L, phrases.first().startMs)
        assertEquals(7000L, phrases.last().endMs)
        assertTrue(phrases.all { it.text.split(' ').size <= 7 })
    }

    @Test fun rollingWindowsShowNewWordsAndStopAtTheNextCue() {
        val phrases = captionPhrases(listOf(ExportCaptionCue(0, 4000, "Hello everyone"), ExportCaptionCue(2000, 6000, "Hello everyone welcome back")))
        assertEquals(listOf("Hello everyone", "welcome back"), phrases.map { it.text })
        assertEquals(2000L, phrases.first().endMs)
        assertTrue(phrases.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
    }
}
