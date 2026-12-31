package dev.pivocut.android.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.media3.common.util.UnstableApi
import dev.pivocut.android.integration.analysisKey
import dev.pivocut.android.integration.stageKey
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.ui.CaptionCueUi
import dev.pivocut.android.ui.HookSuggestion
import dev.pivocut.android.ui.PivocutDomain
import dev.pivocut.android.ui.decodeCues
import dev.pivocut.android.ui.decodeSuggestions
import dev.pivocut.android.ui.encodeCues
import dev.pivocut.android.ui.encodeSuggestions
import dev.pivocut.android.ui.withSourceCaptions
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CreativePersistenceTest {
    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun zeroOpacityTextAndEmojiLeaveTheCanvasTransparent() {
        val hidden = ClipTextOverlay(emptyList(), "none", null, ClipEffects(overlays = listOf(
            TimedOverlay(text = "Hidden", opacity = 0f), TimedOverlay(kind = "emoji", text = "😀", opacity = 0f))))
        val visible = ClipTextOverlay(emptyList(), "none", null, ClipEffects(overlays = listOf(TimedOverlay(text = "Visible"))))
        try {
            val emptyPixels = IntArray(OUTPUT_WIDTH * OUTPUT_HEIGHT)
            hidden.getBitmap(0).getPixels(emptyPixels, 0, OUTPUT_WIDTH, 0, 0, OUTPUT_WIDTH, OUTPUT_HEIGHT)
            assertTrue(emptyPixels.all { it ushr 24 == 0 })
            val visiblePixels = IntArray(OUTPUT_WIDTH * OUTPUT_HEIGHT)
            visible.getBitmap(0).getPixels(visiblePixels, 0, OUTPUT_WIDTH, 0, 0, OUTPUT_WIDTH, OUTPUT_HEIGHT)
            assertTrue(visiblePixels.any { it ushr 24 > 0 })
        } finally {
            hidden.release(); visible.release()
        }
    }

    @Test fun creativeSettingsAndWordTimingSurviveQueuedRequest() {
        val effects = ClipEffects(
            overlays = listOf(TimedOverlay(text = "Hello", animation = "pop")),
            keyframes = listOf(MotionKeyframe(0f), MotionKeyframe(2f, 1.4f)), autoZoom = true,
            segments = listOf(EditSegment(0f, 3f)), transition = "fade",
            tracks = listOf(MediaTrack(kind = "audio", source = "content://media/audio/1")),
        )
        val spec = MediaExportSpec("content://media/video/1", 0, 3000,
            captions = listOf(ExportCaptionCue(0, 1000, "real timing", listOf(CaptionWord(0, 400, "real"), CaptionWord(500, 1000, "timing")))),
            effects = effects, subtitleLayout = SubtitleLayout(animation = "bounce", highlightWords = true, emphasisWords = "real"))
        val request = exportRequest("project", "job", spec)
        assertEquals(spec, parseExportSpec(JSONObject(request.toString())))
        val cues = listOf(CaptionCueUi(0, 1000, "real timing", spec.captions.single().words))
        assertEquals(cues, decodeCues(encodeCues(cues)))
    }

    @Test fun oldDraftKeepsUnanimatedPhraseDefaults() {
        assertEquals(SubtitleLayout(), SubtitleLayout.fromJson(JSONObject()))
        assertEquals(ClipEffects(), ClipEffects.fromJson(JSONObject()))
        assertTrue(JSONObject().readCaptionWords().isEmpty())
        assertTrue(JSONObject().readCaptionWordIndices().isEmpty())
    }

    @Test fun phraseOnlyAnalysisKeyMatchesTheOriginalSerializedCues() {
        val oldCues = """[{"startMs":1000,"endMs":2000,"text":"Hello"}]"""
        val expected = stageKey("selection-v3", "source", "model", "title", "topic", oldCues)
        val cue = decodeCues(oldCues).single()
        assertEquals(expected, analysisKey("source", "model", "title", "topic", listOf(cue)))
        val timed = cue.copy(words = listOf(CaptionWord(1_100, 1_900, "Hello")))
        assertNotEquals(expected, analysisKey("source", "model", "title", "topic", listOf(timed)))
    }

    @Test fun captionsOutsideTheTrimRoundTripThroughTheProjectAndQueue() {
        val project = ProjectRecord(name = "Cuts", sourceUri = "content://video/1", durationMs = 10_000)
        val cue = CaptionCueUi(1_000, 2_000, "Hello", listOf(CaptionWord(1_100, 1_900, "Hello")))
        val hook = HookSuggestion("hook", "Clip", "", 5_000, 10_000,
            effects = ClipEffects(segments = listOf(EditSegment(1f, 3f))))
            .withSourceCaptions(listOf(cue), project.sourceUri)
        val reopened = decodeSuggestions(encodeSuggestions(listOf(hook))).single()
        assertEquals(listOf(cue), reopened.captions)
        val request = exportRequest(project.id, "job", PivocutDomain.exportSpec(project, reopened))
        val rendered = compositionCaptions(parseExportSpec(JSONObject(request.toString())))
        assertEquals(listOf(CaptionWord(100, 900, "Hello")), rendered.single().words)
    }

    @Test fun partialWordIndicesSurviveTheQueueAndRejectFractions() {
        val cue = ExportCaptionCue(0, 1000, "first second", listOf(CaptionWord(0, 500, "second")), listOf(1))
        val spec = MediaExportSpec("content://media/video/1", 0, 3000, captions = listOf(cue))
        val request = exportRequest("project", "job", spec)
        assertEquals(spec, parseExportSpec(JSONObject(request.toString())))
        request.getJSONArray("captions").getJSONObject(0).getJSONArray("word_indices").put(0, 1.5)
        assertThrows(IllegalArgumentException::class.java) { parseExportSpec(request) }
    }
}
