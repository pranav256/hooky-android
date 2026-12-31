package dev.pivocut.android.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pivocut.android.storage.PivocutDatabase
import dev.pivocut.android.storage.PivocutRepository
import dev.pivocut.android.storage.JobRecord
import dev.pivocut.android.storage.ProjectRecord
import dev.pivocut.android.ui.CaptionCueUi
import dev.pivocut.android.ui.HookSuggestion
import dev.pivocut.android.ui.decodeSuggestions
import dev.pivocut.android.ui.encodeSuggestions
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EditorSettingsPersistenceTest {
    private val layout = SubtitleLayout(fontSize = 72f, bold = false, textColor = "#ABCDEF",
        outlineColor = "#123456", outlineWidth = 3f, backgroundColor = "#654321",
        backgroundOpacity = .4f, position = "middle", marginX = .1f, marginY = .2f)
    private val effects = ClipEffects(zoom = 1.5f, brightness = -.2f, contrast = 1.2f, saturation = .5f,
        videoFadeIn = 1f, videoFadeOut = 2f, audioFadeIn = .5f, audioFadeOut = 1.5f,
        audioVolume = 1.8f, textOverlay = "First\nsecond 😀", textPosition = "bottom")
    private val hook = HookSuggestion("manual", "Saved edit", "Keep the draft", 1_000, 9_000,
        listOf(CaptionCueUi(1_500, 5_000, "Phrase one\nphrase two")), .2f, .8f,
        subtitleLayout = layout, effects = effects)
    private val spec = MediaExportSpec("content://fixture/video", 1_000, 9_000, "center", .2f, .8f, "clean",
        listOf(ExportCaptionCue(500, 4_000, "Phrase one\nphrase two")), subtitleLayout = layout, effects = effects)

    @Test fun suggestionsAndQueuedRequestsRoundTripEverySetting() {
        assertEquals(hook, decodeSuggestions(encodeSuggestions(listOf(hook))).single())
        val request = JSONObject(exportRequest("project", "job", spec).toString())
        assertEquals(spec, parseExportSpec(request))
        assertEquals(72.0, request.getJSONObject("subtitle_layout").getDouble("font_size"), .0001)
        assertEquals(false, request.getJSONObject("subtitle_layout").get("bold"))
        assertEquals(effects.textOverlay, request.getJSONObject("effects").getString("text_overlay"))
    }

    @Test fun absentAndNullSettingsRestoreLegacyDefaults() {
        val oldHook = hook.copy(subtitleLayout = null, effects = ClipEffects())
        val json = JSONArray(encodeSuggestions(listOf(hook))).getJSONObject(0)
        val request = exportRequest("project", "job", spec)
        json.remove("subtitle_layout"); json.remove("effects")
        request.remove("subtitle_layout"); request.remove("effects")
        assertEquals(oldHook, decodeSuggestions(JSONArray().put(json).toString()).single())
        assertEquals(spec.copy(subtitleLayout = null, effects = ClipEffects()), parseExportSpec(request))
        json.put("subtitle_layout", JSONObject.NULL).put("effects", JSONObject.NULL)
        request.put("subtitle_layout", JSONObject.NULL).put("effects", JSONObject.NULL)
        assertEquals(oldHook, decodeSuggestions(JSONArray().put(json).toString()).single())
        assertEquals(spec.copy(subtitleLayout = null, effects = ClipEffects()), parseExportSpec(request))
        assertEquals(SubtitleLayout(), SubtitleLayout.fromJson(JSONObject()))
        assertEquals(ClipEffects(), ClipEffects.fromJson(JSONObject()))
    }

    @Test fun removingSettingsPersistsAndRestoresThePreset() {
        val resetHook = hook.copy(subtitleLayout = null, effects = ClipEffects())
        assertEquals(resetHook, decodeSuggestions(encodeSuggestions(listOf(resetHook))).single())
        val resetSpec = spec.copy(subtitleLayout = null, effects = ClipEffects())
        assertEquals(resetSpec, parseExportSpec(exportRequest("project", "job", resetSpec)))
        assertNotEquals(spec, resetSpec)
    }

    @Test fun malformedSavedSettingsFallBackIndependentlyWithoutDiscardingTheDraft() {
        val json = JSONArray(encodeSuggestions(listOf(hook))).getJSONObject(0)
        json.put("subtitle_layout", JSONObject().put("bold", "false"))
        assertEquals(hook.copy(subtitleLayout = null), decodeSuggestions(JSONArray().put(json).toString()).single())
        json.put("subtitle_layout", layout.toJson())
        json.put("effects", JSONObject().put("zoom", true))
        assertEquals(hook.copy(effects = ClipEffects()), decodeSuggestions(JSONArray().put(json).toString()).single())
    }

    @Test fun queuedSettingsRejectCoercedTypesInvalidValuesAndControlText() {
        listOf("false", 0, JSONObject.NULL).forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { SubtitleLayout.fromJson(JSONObject().put("bold", value)) }
        }
        listOf("1.5", true, JSONObject.NULL, .5, 4).forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { ClipEffects.fromJson(JSONObject().put("zoom", value)) }
        }
        assertThrows(IllegalArgumentException::class.java) { SubtitleLayout.fromJson(JSONObject().put("text_color", "white")) }
        assertThrows(IllegalArgumentException::class.java) { SubtitleLayout.fromJson(JSONObject().put("margin_x", .5)) }
        assertThrows(IllegalArgumentException::class.java) { ClipEffects.fromJson(JSONObject().put("text_overlay", 123)) }
        assertThrows(IllegalArgumentException::class.java) { ClipEffects.fromJson(JSONObject().put("text_overlay", "bad\u0000text")) }
        assertThrows(IllegalArgumentException::class.java) { ClipEffects.fromJson(JSONObject().put("text_position", "left")) }
        val request = exportRequest("project", "job", spec).put("effects", JSONObject().put("audio_volume", "2"))
        assertThrows(IllegalArgumentException::class.java) { parseExportSpec(request) }
    }

    @Test fun shortQueuedExportNormalizesFadesToItsTrim() {
        val short = spec.copy(endMs = 1_500, captions = emptyList())
        val reopened = parseExportSpec(exportRequest("project", "job", short))
        assertEquals(short.withDraftDuration(), reopened)
        assertEquals(.5f, reopened.effects.videoFadeOut, 0f)
        assertEquals(.5f, reopened.effects.audioFadeOut, 0f)
    }

    @Test fun projectDraftAndQueuedRequestSurviveDatabaseReopening() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "pivocut-editor-" + UUID.randomUUID() + ".db"
        var database = PivocutDatabase.databaseBuilder(context, name).build()
        val project = ProjectRecord(name = "Editor settings fixture", sourceUri = spec.sourceUri, durationMs = 10_000,
            hooksJson = encodeSuggestions(listOf(hook)), hooksKey = "manual")
        val job = JobRecord(projectId = project.id, kind = "export")
            .let { it.copy(requestJson = exportRequest(project.id, it.id, spec).toString()) }
        try {
            val initialRepository = PivocutRepository(database.projectDao(), database.jobDao()).apply {
                saveProject(project)
                saveJob(job)
            }
            val savedProject = requireNotNull(initialRepository.getProject(project.id))
            val savedJob = requireNotNull(initialRepository.getJob(job.id))
            database.close()
            database = PivocutDatabase.databaseBuilder(context, name).build()
            val repository = PivocutRepository(database.projectDao(), database.jobDao())
            assertEquals(savedProject, repository.getProject(project.id))
            assertEquals(hook, decodeSuggestions(requireNotNull(repository.getProject(project.id)).hooksJson).single())
            assertEquals(savedJob, repository.getJob(job.id))
            assertEquals(spec, parseExportSpec(JSONObject(requireNotNull(repository.getJob(job.id)?.requestJson))))
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }
}
