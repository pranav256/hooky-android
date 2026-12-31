package dev.pivocut.android.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportCheckTest {
    private val spec = MediaExportSpec("file:///source.mp4", 2_000L, 6_000L)
    private val video = ExportTrack("video/avc", 4_000_000L, 1080, 1920)
    private val audio = ExportTrack("audio/mp4a-latm", 4_023_220L)

    @Test
    fun fullLengthAudioCannotHideTruncatedVideo() {
        assertTrue(matchesExport(spec, video, audio, true))
        assertFalse(matchesExport(spec, video.copy(durationUs = 2_023_242L), audio, true))
        assertFalse(matchesExport(spec, video, audio.copy(durationUs = 2_000_000L), true))
        assertFalse(matchesExport(spec, video.copy(durationUs = 0), audio, true))
        assertFalse(matchesExport(spec, null, audio, true))
    }

    @Test
    fun eachRequiredStreamMustBeWithinHalfASecond() {
        assertTrue(matchesExport(spec, video.copy(durationUs = 3_500_001L), audio, true))
        assertFalse(matchesExport(spec, video.copy(durationUs = 3_500_000L), audio, true))
        assertFalse(matchesExport(spec, video, audio.copy(durationUs = 4_500_000L), true))
    }

    @Test
    fun preservesSilentClipsAndChecksDraftLength() {
        val draft = spec.copy(endMs = 60_000L, draft = true)
        val tenSeconds = video.copy(durationUs = 10_000_000L)
        assertTrue(matchesExport(draft, tenSeconds, null, false))
        assertFalse(matchesExport(draft, tenSeconds, null, true))
        assertFalse(matchesExport(draft.copy(draft = false), tenSeconds, null, false))
    }

    @Test
    fun legacyOutputStillNeedsPlayablePortraitVideoAndConsistentTracks() {
        assertTrue(matchesExport(null, video, audio, false))
        assertFalse(matchesExport(null, video.copy(width = 720), audio, false))
        assertFalse(matchesExport(null, video.copy(height = 1080), audio, false))
        assertFalse(matchesExport(null, video.copy(rotation = 90), audio, false))
        assertFalse(matchesExport(null, video.copy(mime = "video/hevc"), audio, false))
        assertFalse(matchesExport(null, video, audio.copy(mime = "audio/opus"), false))
        assertFalse(matchesExport(null, video, audio.copy(durationUs = 2_000_000L), false))
    }

    @Test fun sequenceUsesCombinedOutputDurationForEveryStream() {
        val sequence = spec.copy(effects = ClipEffects(segments = listOf(EditSegment(0f, 1f), EditSegment(10f, 12f))))
        assertTrue(matchesExport(sequence, video.copy(durationUs = 3_000_000L), audio.copy(durationUs = 3_000_000L), true))
        assertFalse(matchesExport(sequence, video, audio, true))
    }
}
