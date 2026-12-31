package dev.pivocut.android.ui

import dev.pivocut.android.media.*
import dev.pivocut.android.storage.ProjectRecord
import org.junit.Assert.*
import org.junit.Test

class CreativeEditorTest {
    private val words = listOf(CaptionWord(1_000, 1_400, "Hello"), CaptionWord(1_600, 2_000, "world"))
    private val cue = CaptionDraft(1, "1.000", "2.000", "Hello world", words)

    @Test
    fun manualWordTimesStaySourceRelativeAndAreNeverEstimated() {
        assertEquals(words, parseCaptionWordInput("1.000 1.400 Hello\n1.600 2.000 world", cue))
        assertTrue(parseCaptionWordInput("", cue).isEmpty())
        assertEquals(words, cue.cue!!.words)
    }

    @Test
    fun wordTimingRequiresEveryTokenAndValidNonoverlappingBounds() {
        listOf(
            "1.000 1.400 Hello",
            "1.000 1.700 Hello\n1.600 2.000 world",
            "0.900 1.400 Hello\n1.600 2.000 world",
            "1.000 1.400 Other\n1.600 2.000 world",
            "invalid 1.400 Hello\n1.600 2.000 world",
        ).forEach { raw -> assertThrows(IllegalArgumentException::class.java) { parseCaptionWordInput(raw, cue) } }
    }

    @Test
    fun phraseEditsClearStaleWordTimingAndExplicitWordEditsRemain() {
        assertTrue(updatedCaptionDraft(cue, cue.copy(text = "Hello there")).words.isEmpty())
        assertTrue(updatedCaptionDraft(cue, cue.copy(start = "0.900")).words.isEmpty())
        assertTrue(updatedCaptionDraft(cue, cue.copy(end = "2.100")).words.isEmpty())
        val manual = cue.copy(words = words.map { it.copy(startMs = it.startMs + 10) })
        assertEquals(manual, updatedCaptionDraft(cue, manual))
    }

    @Test
    fun oldClampingPreservesCreativeSettingsAndNestedTracks() {
        val layout = SubtitleLayout(animation = "bounce", highlightWords = true, highlightColor = "#123456",
            emphasisWords = "Hello, world", emphasisColor = "#654321")
        assertEquals(layout, clampSubtitleLayout(layout))
        val effects = ClipEffects(
            overlays = listOf(TimedOverlay(text = "🎬", kind = "emoji")),
            keyframes = listOf(MotionKeyframe(0f), MotionKeyframe(2f, 1.2f)),
            autoZoom = true, segments = listOf(EditSegment(1f, 3f)), transition = "fade",
            tracks = listOf(MediaTrack(kind = "audio", sourceStart = 4f)),
        )
        assertEquals(effects, clampClipEffects(effects))
    }

    @Test
    fun savedStylesRetainMotionAndStillReadLegacyStyles() {
        val modern = SavedSubtitleStyle("Motion", "gold", SubtitleLayout(animation = "pop", highlightWords = true,
            emphasisWords = "Hello|world, café", highlightColor = "#123456", emphasisColor = "#654321"))
        assertEquals(listOf(modern), decodeSavedSubtitleStyles(encodeSavedSubtitleStyles(listOf(modern))))
        val legacy = "v1|Old|gold|1|60.0|true|#FFFFFF|#000000|5.0|#000000|0.0|bottom|0.08|0.12"
        val restored = decodeSavedSubtitleStyles(legacy).single().subtitleLayout!!
        assertEquals("none", restored.animation)
        assertFalse(restored.highlightWords)
    }

    @Test
    fun historyRestoresWordTimingAndAllCompositionSettings() {
        val project = ProjectRecord(name = "Creative", sourceUri = "content://video/1", durationMs = 10_000)
        val hook = HookSuggestion("hook", "Clip", "", 0, 5_000, listOf(cue.cue!!))
        val snapshot = EditorSnapshot.fromHook(project, hook)
        assertEquals(words, snapshot.captions.single().words)
        val modified = snapshot.copy(effects = snapshot.effects.copy(overlays = listOf(TimedOverlay(text = "Hello")),
            tracks = listOf(MediaTrack()), segments = listOf(EditSegment(1f, 3f))))
        val history = EditorHistoryState(snapshot).commit(modified)
        assertEquals(snapshot, history.undo().current)
        assertEquals(modified, history.undo().redo().current)
    }

    @Test
    fun previewKeepsSuppliedWordsOnTheClipTimeline() {
        val hook = HookSuggestion("hook", "Clip", "", 500, 3_000, listOf(cue.cue!!))
        assertEquals(listOf(CaptionWord(500, 900, "Hello"), CaptionWord(1_100, 1_500, "world")), previewCaptionCues(hook).single().words)
    }

    @Test
    fun partialTrimKeepsTheCorrectWordThroughHistoryPreviewAndExport() {
        val project = ProjectRecord(name = "Trim", sourceUri = "content://video/1", durationMs = 10_000)
        val source = cue.cue!!
        val hook = HookSuggestion("hook", "Clip", "", 1_500, 3_000, captionsInRange(listOf(source), 1_500, 3_000))
        val trimmed = EditorSnapshot.fromHook(project, hook).captions.single()
        assertEquals("Hello world", trimmed.text)
        assertEquals(words.drop(1), trimmed.words)
        assertEquals(listOf(1), trimmed.wordIndices)
        assertEquals(trimmed.words, parseCaptionWordInput("1.600 2.000 world", trimmed))
        assertTrue(updatedCaptionDraft(trimmed, trimmed.copy(text = "Updated")).wordIndices.isEmpty())
        assertNull(PivocutDomain.validateClip(hook, project.durationMs))
        val expected = ExportCaptionCue(0, 500, "Hello world", listOf(CaptionWord(100, 500, "world")), listOf(1))
        assertEquals(listOf(expected), previewCaptionCues(hook.copy(captions = listOf(source))))
        assertEquals(listOf(expected), PivocutDomain.exportSpec(project, hook).captions)
    }

    @Test
    fun captionedCutsSurviveMovingTheTrimAndReopeningTheEditor() {
        val project = ProjectRecord(name = "Cuts", sourceUri = "content://video/1", durationMs = 16_000)
        val source = listOf(cue.cue!!, CaptionCueUi(3_000, 4_000, "Gap"), CaptionCueUi(6_000, 7_000, "Trim"),
            CaptionCueUi(11_000, 12_000, "External"), CaptionCueUi(13_000, 15_000, "Last"))
        val clip = HookSuggestion("hook", "Clip", "", 5_000, 10_000, effects = ClipEffects(segments = listOf(
            EditSegment(13f, 14f, project.sourceUri!!), EditSegment(11f, 12f, "content://video/2"),
            EditSegment(1f, 3f), EditSegment(1.5f, 2f),
        ))).withSourceCaptions(source, project.sourceUri)
        assertEquals(listOf("Hello world", "Trim", "Last"), clip.captions.map { it.text })
        assertEquals(words, EditorSnapshot.fromHook(project, clip).captions.first().words)
        assertNull(PivocutDomain.validateProject(project, listOf(clip)))
        assertNotNull(PivocutDomain.validateProject(project, listOf(clip.copy(captions = listOf(source[1])))))
        val spec = PivocutDomain.exportSpec(project, clip)
        assertEquals(5_000L, spec.startMs)
        assertEquals(10_000L, spec.endMs)
        val rendered = compositionCaptions(spec)
        assertEquals(listOf(0L, 2_000L, 4_000L), rendered.map { it.startMs })
        assertEquals(listOf(2_000L, 2_600L), rendered[1].words.map { it.startMs })
        assertEquals(listOf(1), rendered.last().wordIndices)
        assertTrue(captionSrt(project, clip).contains("00:00:02,000 --> 00:00:03,000"))
    }

    @Test
    fun draftDroppingAnEarlierSourceCutRebasesItsRemainingWords() {
        val project = ProjectRecord(name = "Cuts", sourceUri = "content://video/1", durationMs = 16_000)
        val later = CaptionCueUi(6_000, 7_000, "Later", listOf(CaptionWord(6_000, 6_400, "Later")))
        val clip = HookSuggestion("hook", "Clip", "", 5_000, 15_000, listOf(cue.cue!!, later),
            effects = ClipEffects(segments = listOf(EditSegment(5f, 15f), EditSegment(1f, 3f))))
        val full = PivocutDomain.exportSpec(project, clip)
        val draft = full.copy(draft = true).withDraftDuration()
        assertEquals(listOf(CaptionWord(1_000, 1_400, "Later")), compositionCaptions(draft).single().words)
        assertEquals(2, compositionCaptions(full).size)
        assertEquals(draft, draft.withDraftDuration())
    }

    @Test
    fun incompleteCutTimesKeepTheEditorOpenAndInvalidTimingCannotBeSaved() {
        val incomplete = ClipEffects(segments = listOf(EditSegment(Float.NaN, 3f)))
        assertEquals(5_000L, incomplete.editorDurationMs(5_000L))
        val clip = HookSuggestion("hook", "Clip", "", 0, 5_000, effects = incomplete)
        assertNotNull(PivocutDomain.validateClip(clip, 10_000))
        val valid = ClipEffects(segments = listOf(EditSegment(1f, 3f)), keyframes = listOf(MotionKeyframe(2f)))
        assertEquals(2_000L, valid.editorDurationMs(5_000L))
        assertNull(PivocutDomain.validateClip(clip.copy(effects = valid), 10_000))
        val invalid = valid.copy(keyframes = listOf(MotionKeyframe(2.001f)))
        assertNotNull(PivocutDomain.validateClip(clip.copy(effects = invalid), 10_000))
    }

    @Test
    fun srtFollowsTheRenderedSequenceAndLeavesExternalCutsSilent() {
        val project = ProjectRecord(name = "Cuts", sourceUri = "content://video/1", durationMs = 10_000)
        val clip = HookSuggestion("hook", "Clip", "", 1_000, 6_000,
            listOf(CaptionCueUi(1_000, 2_000, "First"), CaptionCueUi(4_000, 5_000, "Second")),
            effects = ClipEffects(segments = listOf(EditSegment(4f, 5f), EditSegment(1f, 2f, "content://video/2"), EditSegment(1.5f, 3f))))
        assertEquals("1\r\n00:00:00,000 --> 00:00:01,000\r\nSecond\r\n\r\n" +
            "2\r\n00:00:02,000 --> 00:00:02,500\r\nFirst\r\n\r\n", captionSrt(project, clip))
    }

    @Test
    fun pendingMediaImportUsesCurrentEditsAndRejectsReplacedRows() {
        val project = ProjectRecord(name = "Cuts", sourceUri = "content://video/1", durationMs = 16_000)
        val cut = EditSegment(1f, 4f)
        val track = MediaTrack(start = 1f)
        val effects = ClipEffects(segments = listOf(cut, cut.copy()), tracks = listOf(track, track.copy()))
        val snapshot = EditorSnapshot.fromHook(project, HookSuggestion("hook", "Clip", "", 0, 8_000, effects = effects))
        val newer = snapshot.copy(end = "5.000", effects = effects.copy(zoom = 2f, tracks = listOf(track, track.copy(volume = .3f))))
        val uri = "content://video/new"
        val cutResult = newer.withCutSource(0, cut, uri, 10f)!!
        assertEquals(newer.effects.copy(segments = listOf(EditSegment(0f, 5f, uri), cut.copy())), cutResult)
        val trackResult = newer.withTrackSource(0, track, uri, 10f)!!
        assertEquals(newer.effects.copy(tracks = listOf(track.copy(source = uri, end = 6f), track.copy(volume = .3f))), trackResult)
        val moved = snapshot.copy(effects = effects.copy(segments = effects.segments.reversed(), tracks = effects.tracks.reversed()))
        assertNull(moved.withCutSource(0, cut, uri, 10f))
        assertNull(moved.withTrackSource(0, track, uri, 10f))
        val replaced = snapshot.copy(effects = effects.copy(
            segments = effects.segments.replaceEditorItem(0, cut.copy(start = .5f)),
            tracks = effects.tracks.replaceEditorItem(0, track.copy(width = .7f)),
        ))
        assertNull(replaced.withCutSource(0, cut, uri, 10f))
        assertNull(replaced.withTrackSource(0, track, uri, 10f))
        val removed = snapshot.copy(effects = ClipEffects())
        assertNull(removed.withCutSource(0, cut, uri, 10f))
        assertNull(removed.withTrackSource(0, track, uri, 10f))
    }

    @Test
    fun layerReorderingKeepsOtherEntriesAndIgnoresInvalidMoves() {
        val rows = listOf("first", "second", "third")
        assertEquals(listOf("second", "first", "third"), rows.moveEditorItem(0, 1))
        assertEquals(rows, rows.moveEditorItem(0, -1))
        assertEquals(listOf("first", "updated", "third"), rows.replaceEditorItem(1, "updated"))
    }
}
