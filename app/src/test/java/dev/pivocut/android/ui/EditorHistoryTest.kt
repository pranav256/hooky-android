package dev.pivocut.android.ui

import dev.pivocut.android.media.ClipEffects
import dev.pivocut.android.media.SubtitleLayout
import dev.pivocut.android.media.subtitlePresetLayout
import dev.pivocut.android.storage.ProjectRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorHistoryTest {
    @Test
    fun presetSelectionSynchronizesColorInputsBeforeCustomization() {
        val project = ProjectRecord(name = "Demo", sourceUri = "content://video/1", durationMs = 60_000L)
        val initial = EditorSnapshot.fromHook(project, HookSuggestion("h1", "Clip", "", 1_000L, 5_000L))
        val gold = initial.withCaptionStyle("gold")
        assertEquals("#E5C07B", gold.textColorInput)
        assertEquals("#000000", gold.outlineColorInput)
        assertNull(gold.subtitleLayout)
        val custom = gold.copy(subtitleLayout = SubtitleLayout(textColor = "#123456"))
        assertEquals("#123456", custom.withCaptionStyle("yellow").textColorInput)
    }

    @Test
    fun timelineRetainsDraftIdentityAfterSortingAndInvalidTiming() {
        val project = ProjectRecord(name = "Demo", sourceUri = "content://video/1", durationMs = 60_000L)
        val initial = EditorSnapshot.fromHook(project, HookSuggestion("h1", "Clip", "", 0L, 10_000L))
        val draft = initial.copy(captions = listOf(
            CaptionDraft(10L, "4.000", "5.000", "Later"),
            CaptionDraft(11L, "1.000", "2.000", "Earlier"),
            CaptionDraft(12L, "invalid", "3.000", "Incomplete"),
        ))
        val timeline = draft.timelineCaptions(project.durationMs)
        assertEquals(listOf(11L, 10L), timeline.map { it.id })
        val selectedId = timeline.first().id
        assertEquals("Earlier", draft.captions.single { it.id == selectedId }.text)
        val moved = draft.copy(captions = draft.captions.map { if (it.id == selectedId) it.copy(start = "6.000", end = "7.000") else it })
        assertEquals(listOf(10L, 11L), moved.timelineCaptions(project.durationMs).map { it.id })
        assertEquals("Earlier", moved.captions.single { it.id == selectedId }.text)
    }

    @Test
    fun multiStepUndoAndRedoMaintainStacksAndClearRedoOnNewEdit() {
        var history = EditorHistoryState(current = "v0")
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history = history.commit("v1").commit("v2").commit("v3")
        assertEquals("v3", history.current)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        history = history.undo()
        assertEquals("v2", history.current)
        assertTrue(history.canRedo)

        history = history.undo()
        assertEquals("v1", history.current)

        history = history.redo()
        assertEquals("v2", history.current)

        history = history.commit("v2-branch")
        assertEquals("v2-branch", history.current)
        assertFalse(history.canRedo)
        assertEquals(listOf("v0", "v1", "v2"), history.past)
    }

    @Test
    fun coalescedEditsGroupTypingAndRevertWhenReturningToBaseline() {
        var history = EditorHistoryState(current = "Hello")
        history = history
            .commit("Hello w", coalesceKey = "title")
            .commit("Hello wo", coalesceKey = "title")
            .commit("Hello world", coalesceKey = "title")

        assertEquals(1, history.past.size)
        assertEquals("Hello", history.past.single())

        history = history.commit("Hello", coalesceKey = "title")
        assertFalse(history.canUndo)

        history = history
            .commit("New", coalesceKey = "title")
            .commit("New!", coalesceKey = "other")
        assertEquals(2, history.past.size)
    }

    @Test
    fun transientDragsRecordSingleStepAndPreserveRedoOnNoOp() {
        var history = EditorHistoryState(current = 1f)
            .commit(2f)
            .undo()
        assertTrue(history.canRedo)

        // No-op drag should not wipe redo history.
        history = history
            .updateTransient(1.5f)
            .updateTransient(1f)
            .finishTransient()
        assertTrue(history.canRedo)
        assertEquals(1f, history.current, 0.0001f)

        // Real drag records a single undoable step from baseline.
        history = history
            .updateTransient(1.4f)
            .updateTransient(2.2f)
            .finishTransient()
        assertFalse(history.canRedo)
        assertEquals(listOf(1f), history.past)
        assertEquals(2.2f, history.current, 0.0001f)

        // Undo mid-drag restores baseline.
        history = history
            .updateTransient(2.8f)
            .undo()
        assertEquals(2.2f, history.current, 0.0001f)
        assertTrue(history.canRedo)
    }

    @Test
    fun historyBoundedByMaxEntriesAndIsolatedPerHook() {
        var historyA = EditorHistoryState(current = 0, maxEntries = 3)
        for (i in 1..5) historyA = historyA.commit(i)
        assertEquals(listOf(2, 3, 4), historyA.past)
        assertEquals(5, historyA.current)

        val project = ProjectRecord(name = "Demo", sourceUri = "content://video/1", durationMs = 60_000L)
        val hookA = HookSuggestion("h1", "First", "", 1_000L, 5_000L, listOf(CaptionCueUi(1_500L, 3_000L, "One")))
        val hookB = HookSuggestion("h2", "Second", "", 10_000L, 20_000L)

        var stateA = EditorHistoryState(current = EditorSnapshot.fromHook(project, hookA))
        stateA = stateA.commit(stateA.current.copy(title = "Edited First"))
        val stateB = EditorHistoryState(current = EditorSnapshot.fromHook(project, hookB))

        assertTrue(stateA.canUndo)
        assertFalse(stateB.canUndo)
        assertEquals("Second", stateB.current.title)
        assertEquals(1, stateA.current.captions.size)
        assertEquals(0L, stateA.current.captions.single().id)
    }

    @Test
    fun layoutAndEffectClampingAndValidationEnforceContractBounds() {
        val clampedLayout = clampSubtitleLayout(
            SubtitleLayout(
                fontSize = 140f,
                bold = false,
                textColor = "#abcdef",
                outlineColor = "bad",
                outlineWidth = -2f,
                backgroundColor = "#123456",
                backgroundOpacity = 2f,
                position = "SIDEWAYS",
                marginX = 0.01f,
                marginY = 0.5f,
            ),
        )
        assertEquals(100f, clampedLayout.fontSize, 0.001f)
        assertEquals("#ABCDEF", clampedLayout.textColor)
        assertEquals("#000000", clampedLayout.outlineColor)
        assertEquals(0f, clampedLayout.outlineWidth, 0.001f)
        assertEquals(1f, clampedLayout.backgroundOpacity, 0.001f)
        assertEquals("bottom", clampedLayout.position)
        assertEquals(0.04f, clampedLayout.marginX, 0.001f)
        assertEquals(0.35f, clampedLayout.marginY, 0.001f)

        val overMarginLayout = clampSubtitleLayout(SubtitleLayout(marginX = 0.30f, marginY = 0.40f))
        assertEquals(0.25f, overMarginLayout.marginX, 0.001f)
        assertEquals(0.35f, overMarginLayout.marginY, 0.001f)

        val clampedEffects = clampClipEffects(
            ClipEffects(
                zoom = 5f,
                brightness = -3f,
                contrast = 4f,
                saturation = -1f,
                videoFadeIn = 9f,
                videoFadeOut = -1f,
                audioVolume = 8f,
                audioFadeIn = 6f,
                audioFadeOut = -2f,
                textOverlay = "a".repeat(150),
                textPosition = "invalid",
            ),
        )
        assertEquals(3f, clampedEffects.zoom, 0.001f)
        assertEquals(-1f, clampedEffects.brightness, 0.001f)
        assertEquals(2f, clampedEffects.contrast, 0.001f)
        assertEquals(0f, clampedEffects.saturation, 0.001f)
        assertEquals(5f, clampedEffects.videoFadeIn, 0.001f)
        assertEquals(0f, clampedEffects.videoFadeOut, 0.001f)
        assertEquals(2f, clampedEffects.audioVolume, 0.001f)
        assertEquals(5f, clampedEffects.audioFadeIn, 0.001f)
        assertEquals(0f, clampedEffects.audioFadeOut, 0.001f)
        assertEquals(120, clampedEffects.textOverlay.length)
        assertEquals("top", clampedEffects.textPosition)

        val project = ProjectRecord(name = "Demo", sourceUri = "content://video/1", durationMs = 60_000L)
        val base = EditorSnapshot.fromHook(project, HookSuggestion("h1", "Clip", "", 1_000L, 5_000L))
        assertNull(validateEditorSettings(base))
        assertNotNull(
            validateEditorSettings(
                base.copy(subtitleLayout = SubtitleLayout(), textColorInput = "#ZZZZZZ"),
            ),
        )
        assertNotNull(validateEditorSettings(base.copy(overlayTextInput = "x".repeat(121))))
        assertNull(validateEditorSettings(base.copy(subtitleLayout = SubtitleLayout(marginY = 0.35f))))
        assertNotNull(validateEditorSettings(base.copy(subtitleLayout = SubtitleLayout(marginY = 0.36f))))
        assertNotNull(validateEditorSettings(base.copy(subtitleLayout = SubtitleLayout(marginX = 0.26f))))
    }

    @Test
    fun liveTrimFreezesPreviewRangeUntilDragFinishesAndHormoziSeedsFromSharedDefaults() {
        assertEquals(1_000L to 8_000L, resolvePreviewRange(2_500L, 7_500L, 1_000L to 8_000L))
        assertEquals(2_500L to 7_500L, resolvePreviewRange(2_500L, 7_500L, null))

        val hormoziPreset = subtitlePresetLayout("hormozi")
        assertEquals(68f, hormoziPreset.fontSize, 0.001f)
        val project = ProjectRecord(
            name = "Demo",
            sourceUri = "content://video/1",
            durationMs = 60_000L,
            captionStyle = "hormozi",
        )
        val snapshot = EditorSnapshot.fromHook(project, HookSuggestion("h1", "Clip", "", 1_000L, 5_000L))
        assertEquals(hormoziPreset.textColor, snapshot.textColorInput)
        assertEquals(hormoziPreset.outlineColor, snapshot.outlineColorInput)
        assertEquals(hormoziPreset.backgroundColor, snapshot.backgroundColorInput)
    }

    @Test
    fun saveStyleRejectsInvalidVisibleHexAndPreservesSurrogatePairsWhenTruncating() {
        val project = ProjectRecord(name = "Demo", sourceUri = "content://video/1", durationMs = 60_000L)
        val base = EditorSnapshot.fromHook(project, HookSuggestion("h1", "Clip", "", 1_000L, 5_000L))
        val invalidHexDraft = base.copy(
            subtitleLayout = SubtitleLayout(textColor = "#FFFFFF"),
            textColorInput = "#ZZZZZZ",
        )
        assertNotNull(validateStyleForSave("My Style", invalidHexDraft))
        assertNotNull(validateStyleForSave("   ", base))
        assertNull(validateStyleForSave("My Style", base.copy(subtitleLayout = SubtitleLayout(textColor = "#FFFFFF"), textColorInput = "#FFFFFF")))

        val emoji = "\uD83C\uDFAC"
        val atBoundary = "a".repeat(39) + emoji + emoji
        val truncated = truncateStyleName(atBoundary)
        assertEquals("a".repeat(39) + emoji, truncated)
        assertFalse(Character.isHighSurrogate(truncated.last()))
        assertEquals(40, truncated.codePointCount(0, truncated.length))

        val saved = upsertSavedSubtitleStyle(emptyList(), SavedSubtitleStyle(atBoundary, "gold", null))
        assertEquals(truncated, saved.single().name)
        assertEquals(saved, decodeSavedSubtitleStyles(encodeSavedSubtitleStyles(saved)))
    }

    @Test
    fun overlayLimitCountsWholeUnicodeCodePoints() {
        val emoji = "\uD83C\uDFAC"
        val boundary = "a".repeat(119) + emoji
        assertTrue(isValidOverlayText(boundary))
        assertFalse(isValidOverlayText(boundary + "b"))
        assertEquals(boundary, sanitizeOverlayText(boundary + "b"))
        assertEquals(emoji.repeat(120), sanitizeOverlayText(emoji.repeat(121)))
    }

    @Test
    fun overlayControlCharactersFollowExportValidation() {
        val project = ProjectRecord(name = "Demo", sourceUri = "content://video/1", durationMs = 60_000L)
        val base = EditorSnapshot.fromHook(project, HookSuggestion("h1", "Clip", "", 1_000L, 5_000L))
        listOf('\u0000', '\u0001', '\u001F', '\u007F', '\u0085').forEach { control ->
            val text = "Before${control}after"
            assertFalse(isValidOverlayText(text))
            assertNotNull(validateEditorSettings(base.copy(overlayTextInput = text)))
            assertEquals("Beforeafter", sanitizeOverlayText(text))
        }
        val multiline = "First\nSecond\tcolumn\r\uD83C\uDFAC"
        assertTrue(isValidOverlayText(multiline))
        assertEquals(multiline, sanitizeOverlayText(multiline))
        assertNull(validateEditorSettings(base.copy(overlayTextInput = multiline)))
    }

    @Test
    fun savedSubtitleStylesRoundTripDeduplicateAndIgnoreMalformedLines() {
        val custom = SavedSubtitleStyle(
            name = "Warm|Top 🎬",
            captionStyle = "gold",
            subtitleLayout = SubtitleLayout(
                fontSize = 72f,
                bold = true,
                textColor = "#FFD93D",
                outlineColor = "#150D14",
                outlineWidth = 4.5f,
                backgroundColor = "#000000",
                backgroundOpacity = 0.45f,
                position = "top",
                marginX = 0.1f,
                marginY = 0.15f,
            ),
        )
        val presetOnly = SavedSubtitleStyle("Clean Preset", "clean", null)

        var list = upsertSavedSubtitleStyle(emptyList(), presetOnly)
        list = upsertSavedSubtitleStyle(list, custom)
        list = upsertSavedSubtitleStyle(list, presetOnly.copy(name = "clean preset", captionStyle = "minimal"))

        assertEquals(2, list.size)
        val encoded = encodeSavedSubtitleStyles(list) + "\nmalformed|line\nv1|ok|gold|1|bad"
        val decoded = decodeSavedSubtitleStyles(encoded)
        assertEquals(list, decoded)
    }
}
