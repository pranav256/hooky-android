package dev.pivocut.android.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SubtitleParserTest {
    @Test
    fun importsBomSrtWithMultilineUnicodeText() {
        val cues = SubtitleParser.parse(
            "\uFEFF1\r\n00:00:01,250 --> 00:00:03,000\r\n<b>Hello</b> &amp; नमस्ते\r\nSecond line\r\n",
            5_000,
        )

        assertEquals(
            listOf(SubtitleCue(1_250, 3_000, "Hello & नमस्ते\nSecond line")),
            cues,
        )
    }

    @Test
    fun importsWebVttBlankCuesEntitiesAndKaraokeTimestamps() {
        val cues = SubtitleParser.parse(
            """
            WEBVTT
            Kind: captions
            Language: en

            00:00:01.000 --> 00:00:03.000 align:start position:0%
            ${" "}
            &gt;&gt; Our<00:00:01.100><c> audience</c>

            00:00:03.000 --> 00:00:03.010
            ${" "}
            ${" "}

            00:00:03.010 --> 00:00:04.000
            Our audience
            Next &quot;line&quot; &#x1f600;
            """.trimIndent(),
            5_000,
        )

        assertEquals(
            listOf(
                SubtitleCue(1_000, 3_000, ">> Our audience"),
                SubtitleCue(3_010, 4_000, "Our audience\nNext \"line\" 😀"),
            ),
            cues,
        )
    }

    @Test
    fun rejectsMalformedTimingOutOfSourceDuplicateAndEmptySubtitles() {
        val invalid = listOf(
            "1\n00:00:01,00 --> 00:00:02,000\nBad fraction",
            "1\n00:00:01,000 --> 00:00:06,000\nOutside source",
            "1\n00:00:01,000 --> 00:00:02,000\nOne\n\n2\n00:00:01,000 --> 00:00:02,000\nTwo",
            "",
        )

        invalid.forEach { input ->
            assertThrows(SubtitleParseException::class.java) { SubtitleParser.parse(input, 5_000) }
        }
    }
}
