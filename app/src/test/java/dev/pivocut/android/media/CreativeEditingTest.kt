package dev.pivocut.android.media

import org.junit.Assert.*
import org.junit.Test

class CreativeEditingTest {
    @Test fun wordTimingUsesSuppliedTokensAndKeepsPhraseFallback() {
        val words = listOf(CaptionWord(100, 300, "real"), CaptionWord(500, 800, "timing"))
        assertTrue(validCaptionWords(words, "real timing", 0, 1000))
        assertTrue(validCaptionWords(emptyList(), "phrase only", 0, 1000))
        assertFalse(validCaptionWords(words, "changed timing", 0, 1000))
        assertFalse(validCaptionWords(words, "real timing", 200, 1000))
        assertFalse(validCaptionWords(words.map { it.copy(startMs = 100, endMs = 800) }, "real timing", 0, 1000))
    }

    @Test fun motionInterpolatesCentersAndHoldsEndpoints() {
        val effect = ClipEffects(keyframes = listOf(MotionKeyframe(1f, 1f, 0f, .25f), MotionKeyframe(3f, 2f, 1f, .75f)))
        assertEquals(MotionState(1f, 0f, .25f), effect.motionAt(0f))
        assertEquals(MotionState(1.5f, .5f, .5f), effect.motionAt(2f))
        assertEquals(MotionState(2f, 1f, .75f), effect.motionAt(6f))
    }

    @Test fun emphasisZoomRequiresRealWordsAndReturnsToNormal() {
        val effects = ClipEffects(autoZoom = true)
        val layout = SubtitleLayout(emphasisWords = "Important!, (Über) ...")
        assertEquals(setOf("important", "über"), layout.emphasisTokens())
        val cue = ExportCaptionCue(0, 1500, "important point", listOf(CaptionWord(500, 900, "important"), CaptionWord(1000, 1400, "point")))
        assertEquals(1f, effects.motionAt(.7f, listOf(cue.copy(words = emptyList())), layout).zoom, .0001f)
        assertEquals(1.25f, effects.motionAt(.7f, listOf(cue), layout).zoom, .0001f)
        assertEquals(1f, effects.motionAt(1.5f, listOf(cue), layout).zoom, .0001f)
    }

    @Test fun onlyPrimaryFootageMovesAndEmphasisFollowsTheOutputTimeline() {
        val effects = ClipEffects(
            segments = listOf(EditSegment(2f, 4f), EditSegment(0f, 2f)),
            tracks = listOf(MediaTrack(width = .25f)),
            zoom = 1.2f, autoZoom = true,
            keyframes = listOf(MotionKeyframe(0f), MotionKeyframe(4f, 2f, 1f)),
            brightness = .2f, videoFadeOut = .4f, textOverlay = "Title",
            overlays = listOf(TimedOverlay(text = "Layer")),
        )
        val cue = ExportCaptionCue(800, 1200, "here", listOf(CaptionWord(800, 1200, "here")))
        val spec = MediaExportSpec("content://video/one", 0, 4000, captions = listOf(cue), effects = effects,
            subtitleLayout = SubtitleLayout(emphasisWords = "here"))
        val motion = effects.primaryMotion().forDuration(spec.outputDurationMs)
        val captions = compositionCaptions(spec)
        assertEquals(ClipEffects(zoom = 1.2f, keyframes = effects.keyframes, autoZoom = true), motion)
        assertEquals(MotionState(1.25f, .625f, .5f), motion.motionAt(1f, captions, spec.subtitleLayout))
        assertEquals(MotionState(1.5f, .75f, .5f), motion.motionAt(2f, captions, spec.subtitleLayout))
        assertEquals(MotionState(2f, .875f, .5f), motion.motionAt(3f, captions, spec.subtitleLayout))
        val composite = effects.afterCompositing()
        assertEquals(ClipEffects(brightness = .2f, videoFadeOut = .4f, textOverlay = "Title", overlays = effects.overlays), composite)
        assertEquals(MotionState(1f, .5f, .5f), composite.motionAt(3f, captions, spec.subtitleLayout))
    }

    @Test fun animationsStartAtTheirDefinedPoseAndSettle() {
        assertEquals(.8f, captionMotion("pop", 0f).scaleX, .0001f)
        assertEquals(1.1f, captionMotion("pop", .14f).scaleX, .0001f)
        assertEquals(.7f, captionMotion("bounce", 0f).scaleY, .0001f)
        assertEquals(-.04f, captionMotion("slide", 0f).y, .0001f)
        assertEquals(.65f, captionMotion("scale", 0f).scaleX, .0001f)
        captionAnimations.forEach { assertEquals(CaptionMotion(), captionMotion(it, 1f)) }
    }

    @Test fun sequencePreservesOrderAndMapsSourceBoundaries() {
        val effects = ClipEffects(segments = listOf(EditSegment(10f, 12f), EditSegment(2f, 5f)))
        assertEquals(5000L, effects.outputDurationMs(10000))
        assertEquals(11999L, compositionSourceTimeMs(0, 1999, effects))
        assertEquals(2000L, compositionSourceTimeMs(0, 2000, effects))
        assertEquals(5000L, compositionSourceTimeMs(0, 8000, effects))
        assertEquals(2300L, 2.3f.mediaTimeMs())
    }

    @Test fun captionsFollowReorderedSegmentsAndKeepRetainedWordIndices() {
        val cue = ExportCaptionCue(1000, 3000, "keep this", listOf(CaptionWord(1000, 1500, "keep"), CaptionWord(2000, 3000, "this")))
        val spec = MediaExportSpec("content://video/one", 10000, 20000, captions = listOf(cue),
            effects = ClipEffects(segments = listOf(EditSegment(12f, 14f), EditSegment(11f, 13f))))
        val captions = compositionCaptions(spec)
        assertEquals(listOf(0L to 1000L, 2000L to 4000L), captions.map { it.startMs to it.endMs })
        assertEquals(listOf(CaptionWord(0, 1000, "this")), captions.first().words)
        assertEquals(listOf(1), captions.first().wordIndices)
        assertTrue(validExportCaptionWords(captions.first()))
        assertEquals(listOf(2000L, 3000L), captions.last().words.map { it.startMs })
    }

    @Test fun draftClipsSequenceAndLayersWithoutChangingTheSavedEdit() {
        val original = MediaExportSpec("content://video/one", 0, 30000, draft = true, effects = ClipEffects(
            segments = listOf(EditSegment(0f, 8f), EditSegment(20f, 28f)),
            overlays = listOf(TimedOverlay(text = "visible", start = 7f, end = 14f), TimedOverlay(text = "later", start = 12f, end = 15f)),
            tracks = listOf(MediaTrack(start = 5f, end = 15f))))
        val draft = original.withDraftDuration()
        assertEquals(10000L, draft.outputDurationMs)
        assertEquals(listOf(EditSegment(0f, 8f), EditSegment(20f, 22f)), draft.effects.segments)
        assertEquals(10f, draft.effects.overlays.single().end, 0f)
        assertEquals(10f, draft.effects.tracks.single().end, 0f)
        assertEquals(28f, original.effects.segments.last().end, 0f)
    }

    @Test fun creativeValidationRejectsRemoteSourcesAndInvalidLayers() {
        assertNull(ClipEffects(overlays = listOf(TimedOverlay(text = "Hello"))).validationError())
        assertNotNull(ClipEffects(tracks = listOf(MediaTrack(source = "https://example.com/source.mp4"))).validationError())
        assertNotNull(ClipEffects(keyframes = listOf(MotionKeyframe(1f), MotionKeyframe(1f))).validationError())
        assertNotNull(ClipEffects(overlays = listOf(TimedOverlay(kind = "sticker", text = "missing"))).validationError())
        assertNotNull(ClipEffects(tracks = listOf(MediaTrack(width = Float.NaN))).validationError())
        assertNotNull(SubtitleLayout(animation = "unknown").validationError())
    }

    @Test fun pictureInPicturePreservesAspectAndStaysInsideCanvas() {
        val landscape = mediaTrackFrame(MediaTrack(width = .5f, x = 0f, y = 1f), 1920, 1080)
        assertEquals(540, landscape.width)
        assertEquals(302, landscape.height)
        assertEquals(.25f, landscape.x, .0001f)
        val tall = mediaTrackFrame(MediaTrack(width = 1f), 100, 1000)
        assertEquals(192, tall.width)
        assertEquals(1920, tall.height)
        assertEquals(.5f, tall.y, .0001f)
    }

    @Test fun wrappedTokenFragmentsKeepTheirOriginalWordIndex() {
        assertEquals(listOf(
            listOf(CaptionWordFragment(0, 5, 0)),
            listOf(CaptionWordFragment(0, 4, 0), CaptionWordFragment(5, 10, 1)),
        ), captionWordFragments("longtoken after", listOf("longt", "oken after")))
        assertEquals(listOf(emptyList<CaptionWordFragment>()), captionWordFragments("changed", listOf("other")))
    }

    @Test fun draftRetainsMeasuredWordIntersectionsAndOriginalTokenIndex() {
        val cue = ExportCaptionCue(9000, 12000, "first second third", listOf(
            CaptionWord(9000, 9400, "first"), CaptionWord(9700, 10200, "second"), CaptionWord(11000, 12000, "third")))
        val draft = MediaExportSpec("content://video/one", 0, 15000, draft = true, captions = listOf(cue)).withDraftDuration()
        assertEquals(listOf(CaptionWord(9000, 9400, "first"), CaptionWord(9700, 10000, "second")), draft.captions.single().words)
        assertEquals(listOf(0, 1), draft.captions.single().wordIndices)
        assertTrue(validExportCaptionWords(draft.captions.single()))
        val clippedAgain = requireNotNull(clipExportCaption(draft.captions.single(), 9600, 10000, -9600))
        assertEquals(listOf(CaptionWord(100, 400, "second")), clippedAgain.words)
        assertEquals(listOf(1), clippedAgain.wordIndices)
        assertTrue(validExportCaptionWords(clippedAgain))
    }

    @Test fun partialExportMappingCannotChangeWordIdentity() {
        val cue = ExportCaptionCue(0, 1000, "first second", listOf(CaptionWord(0, 500, "second")), listOf(1))
        assertTrue(validExportCaptionWords(cue))
        assertFalse(validExportCaptionWords(cue.copy(wordIndices = listOf(0))))
        assertFalse(validCaptionWords(cue.words, cue.text, cue.startMs, cue.endMs))
    }

    @Test fun overlayArgbKeepsOpacityWhenTheColorIsOpaque() {
        assertEquals(0x00ffffff, editorArgb(0xffffffff.toInt(), 0f))
        assertEquals(0x80ff0000.toInt(), editorArgb(0xffff0000.toInt(), .5f))
        assertEquals(0xff123456.toInt(), editorArgb(0xff123456.toInt(), 1f))
    }

    @Test fun keyframesUseFullCompositionBoundsAndDraftInterpolatesTheCut() {
        assertThrows(IllegalArgumentException::class.java) {
            MediaExportSpec("content://video/one", 0, 3000, effects = ClipEffects(keyframes = listOf(MotionKeyframe(4f))))
        }
        val original = MediaExportSpec("content://video/one", 0, 3000, draft = true, effects = ClipEffects(
            segments = listOf(EditSegment(0f, 8f), EditSegment(20f, 28f)),
            keyframes = listOf(MotionKeyframe(0f), MotionKeyframe(16f, 3f, 1f, 0f))))
        val draft = original.withDraftDuration()
        assertEquals(listOf(MotionKeyframe(0f), MotionKeyframe(10f, 2.25f, .8125f, .1875f)), draft.effects.keyframes)
        assertEquals(16f, original.effects.keyframes.last().time, 0f)
    }

    @Test fun shortenedSequenceBoundsUseItsLastMillisecond() {
        val effects = ClipEffects(segments = listOf(EditSegment(6f, 8f), EditSegment(1f, 2f)),
            keyframes = listOf(MotionKeyframe(3f)))
        val spec = MediaExportSpec("content://video/one", 0, 10000, effects = effects)
        assertEquals(3000L, spec.outputDurationMs)
        assertThrows(IllegalArgumentException::class.java) {
            spec.copy(effects = effects.copy(keyframes = listOf(MotionKeyframe(3.001f))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            spec.copy(effects = effects.copy(tracks = listOf(MediaTrack(start = 2.9999f, end = 3f))))
        }
    }

    @Test fun draftEndsExactlyAtDecimalCutWithoutAnEmptySegment() {
        val segments = listOf(EditSegment(0f, 3.1f), EditSegment(20f, 26.9f), EditSegment(40f, 45f))
        val original = MediaExportSpec("content://video/one", 0, 45000, draft = true,
            effects = ClipEffects(segments = segments, tracks = listOf(MediaTrack(start = 9.9999f, end = 11f))))
        val draft = original.withDraftDuration()
        assertEquals(segments.take(2), draft.effects.segments)
        assertTrue(draft.effects.tracks.isEmpty())
        assertEquals(10000L, draft.outputDurationMs)
        assertEquals(draft, draft.withDraftDuration())
    }
}
