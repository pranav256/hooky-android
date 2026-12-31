package dev.pivocut.android.media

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

    @Test fun suppliedPhrasesKeepTheirTextLineBreaksAndTiming() {
        val cue = ExportCaptionCue(1000, 7000, "One two three four five six seven\neight nine ten eleven twelve thirteen fourteen fifteen")
        assertEquals(listOf(cue), captionPhrases(listOf(cue)))
    }

    @Test fun overlappingPhrasesKeepWordsAndTheLatestActiveCueWins() {
        val first = ExportCaptionCue(0, 6000, "Hello everyone")
        val second = ExportCaptionCue(2000, 4000, "Hello everyone welcome back")
        val phrases = captionPhrases(listOf(second, first))
        assertEquals(listOf(first, second), phrases)
        assertEquals(second, phrases.phraseAt(2000))
        assertEquals(first, phrases.phraseAt(4000))
        assertNull(phrases.phraseAt(6000))
    }

    @Test fun unusableCuesAreSkippedWithoutChangingValidCues() {
        val cue = ExportCaptionCue(0, 1000, "Still here")
        assertEquals(listOf(cue), captionPhrases(listOf(
            ExportCaptionCue(0, 0, "Empty interval"), ExportCaptionCue(3, 1, "Reversed"),
            ExportCaptionCue(0, 1000, " \n "), cue,
        )))
    }
}
