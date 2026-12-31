package dev.pivocut.android.integration

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.ui.CaptionCueUi
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProviderCheckpointsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val id = UUID.randomUUID().toString()

    @Test fun emulatorNetworkLossResumesThePendingRequest() = runBlocking {
        val port = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("fixturePort")
        org.junit.Assume.assumeNotNull(port)
        check(android.os.Build.MODEL.contains("Android SDK"))
        val waits = mutableListOf<String>()
        var calls = 0
        val response = retryGemini({
            waits += it
            android.util.Log.i("PivocutOfflineTest", it)
        }) {
            calls++
            java.net.Socket().use { socket ->
                socket.soTimeout = 2000
                socket.connect(java.net.InetSocketAddress("10.0.2.2", checkNotNull(port).toInt()), 1500)
                val code = socket.getInputStream().bufferedReader().readLine()?.toInt() ?: throw IOException("Disconnected")
                GeminiResponse(code, byteArrayOf(42))
            }
        }
        assertEquals(42, response.single().toInt())
        assertTrue(waits.any { "network" in it })
        assertTrue(waits.any { "rate limit" in it })
        assertTrue(waits.any { "temporarily unavailable" in it })
        assertTrue(calls in 4..6)
    }

    @Test fun damagedAutomaticCaptionsCanBeRestoredWithoutCredentials() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val source = ImportedSource(id, "Test", Uri.EMPTY, 8000L, 640, 360, null, "video/mp4")
        val dir = File(app.filesDir, "transcripts/$id").apply { mkdirs() }
        try {
            val key = captionKey("source", "model")
            val expected = captionSegments(dir, 8000L, key, { _, _ -> }) { _, _, _ ->
                """{"cues":[{"startMs":1,"endMs":500,"text":"OK"}]}"""
            }
            assertFalse(validCaptions(listOf(CaptionCueUi(0, 9000, "bad")), 8000))
            assertTrue(validCaptions(expected, 8000))
            assertEquals(expected, AutomaticCaptions(app, "model").prepare(source,
                { error("A saved segment needs no credential") }, "source") { _, _ -> })
        } finally { dir.deleteRecursively() }
    }

    @Test fun malformedProviderDataDoesNotLeakCaptionTextOrPoisonTheRetry() = runBlocking {
        val dir = File(context.cacheDir, id).apply { mkdirs() }
        try {
            var calls = 0
            suspend fun run() = captionSegments(dir, 30_000, "key", { _, _ -> }) { _, _, _ ->
                if (++calls <= 2) """{"cues":[{"text":"private""" else
                    """{"cues":[{"startMs":0,"endMs":1000,"text":"spoken"}]}"""
            }
            try { run(); fail("Missing malformed response error") } catch (error: IOException) {
                assertEquals(2, calls)
                assertTrue(dir.listFiles()!!.isEmpty())
                assertFalse(error.message!!.contains("private"))
            }
            assertEquals("spoken", run().single().text)
            assertEquals("spoken", run().single().text)
            assertEquals(3, calls)
        } finally { dir.deleteRecursively() }
    }

    @Test fun invalidSegmentsNeverCreateReusableReceipts() = runBlocking {
        val dir = File(context.cacheDir, id).apply { mkdirs() }
        try {
            for (times in listOf("-1" to "2000", "-0.1" to "2000", "0" to "0", "1" to "0", "0" to "2000.1", "0" to "30001", "null" to "2000")) {
                try {
                    captionSegments(dir, 30_000, "key", { _, _ -> }) { _, _, _ ->
                        """{"cues":[{"startMs":${times.first},"endMs":${times.second},"text":"spoken"}]}"""
                    }
                    fail("Invalid times $times were accepted")
                } catch (_: IOException) { }
                assertTrue(dir.listFiles()!!.isEmpty())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun resumesAtThirdSegmentAndRetainsSilenceAndAbsoluteTiming() = runBlocking {
        val dir = File(context.cacheDir, id).apply { mkdirs() }
        try {
            val calls = mutableListOf<Long>()
            val stages = mutableListOf<Pair<String, Float?>>()
            var stop = true
            suspend fun run() = captionSegments(dir, 920_000, captionKey("source", "model"),
                { text, fraction -> stages += text to fraction }) { start, _, _ ->
                calls += start
                if (stop && start == 600_000L) throw CancellationException()
                if (start == 300_000L) """{"cues":[]}"""
                else """{"cues":[{"startMs":0,"endMs":2000,"text":"spoken"}]}"""
            }
            try { run(); fail("Missing cancellation") } catch (_: CancellationException) { }
            assertTrue(stages.last().first.contains("segment 3 of 4"))
            assertEquals(0.5f, stages.last().second)
            stop = false
            val cues = run()
            assertEquals(listOf(0L, 600_000L, 900_000L), cues.map { it.startMs })
            assertEquals(cues, run())
            assertEquals(listOf(0L, 300_000L, 600_000L, 600_000L, 900_000L), calls)
            val damaged = dir.listFiles()!!.single { it.name.startsWith("segment-3-") }
            val invalid = """{"cues":[{"startMs":0,"endMs":30000,"text":"past end"}]}"""
            damaged.writeText(stageKey(damaged.name, invalid) + invalid)
            calls.clear()
            assertEquals(cues, run())
            assertEquals(listOf(900_000L), calls)
        } finally { dir.deleteRecursively() }
    }

    @Test fun resumesTextOnlySelectionAndReusesExistingCrops() = runBlocking {
        val dir = File(context.filesDir, "analysis/$id")
        val source = ImportedSource(id, "Test", Uri.EMPTY, 1_200_000, 640, 360, null)
        val captions = List(3) { CaptionCueUi(it * 500_000L, it * 500_000L + 18_000L, "Line $it") }
        val calls = mutableListOf<String>()
        val stages = mutableListOf<Pair<String, Float?>>()
        var stop = "scan1000000"
        fun call(name: String) {
            calls += name
            if (name == stop) throw CancellationException()
        }
        suspend fun run(topic: String = "", cues: List<CaptionCueUi> = captions, model: String = "a", key: String = "source") =
            GeminiPivocutAnalyzer(context, model).select(source, topic, cues, key,
                { text, fraction -> stages += text to fraction }, { body, _ ->
                    val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
                    val data = parts.getJSONObject(1).getString("text")
                    if (data.startsWith("[")) {
                        call("rank")
                        """{"ids":["section-0-0","section-1-0"]}"""
                    } else {
                        val start = JSONObject(data).getJSONArray("sourceCaptions").getJSONObject(0).getLong("startMs")
                        call("scan$start")
                        """{"hooks":[{"title":"Title","reason":"Explanation","startMs":$start,"endMs":${start + 18000}}]}"""
                    }
                })
        try {
            try { run(); fail("Missing scan interruption") } catch (_: CancellationException) { }
            assertTrue(stages.last().first.contains("section 3 of 3"))
            assertEquals(2f / 3, stages.last().second)
            calls.clear()
            stop = "rank"
            try { run(); fail("Missing ranking interruption") } catch (_: CancellationException) { }
            assertEquals(listOf("scan1000000", "rank"), calls)
            assertTrue(stages.last().first.startsWith("Ranking") && stages.last().second == null)
            calls.clear()
            stop = ""
            val result = run()
            assertEquals(listOf(0.5f, 0.5f), result.map { it.cropX })
            assertEquals(result, run())
            assertEquals(listOf("rank"), calls)
            for (stage in listOf("scan", "rank")) {
                dir.listFiles()!!.first { it.name.startsWith("$stage-") }.writeText("broken")
                calls.clear()
                assertEquals(result, run())
                assertTrue(calls.single().startsWith(stage))
            }
            val crop = File(dir, "visual-" + stageKey("framing-v1", "source", "a", "0", "18000"))
            val json = """{"cropX":0.2,"cropY":0.7}"""
            saveAnalysisStage(crop, stageKey(crop.name, json) + json)
            assertEquals(0.2f, run().first().cropX)
            crop.writeText("broken")
            assertEquals(result, run())
            calls.clear()
            run(topic = "changed")
            assertEquals(3, calls.count { it.startsWith("scan") })
            calls.clear()
            val changed = run(cues = listOf(captions.first().copy(text = "edit")) + captions.drop(1))
            assertEquals("edit", changed.first().captions.single().text)
            assertEquals(listOf("scan0", "rank"), calls)
            calls.clear()
            run(model = "b")
            run(key = "other video")
            assertEquals(8, calls.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun samePathAndLengthWithDifferentBytesChangesSourceIdentity() = runBlocking {
        val file = File(context.cacheDir, id)
        val source = ImportedSource(id, "Test", Uri.fromFile(file), 15_000, 640, 360, 4)
        try {
            file.writeText("abcd")
            val key = sourceIdentity(context, source)
            file.writeText("abxd")
            assertNotEquals(key, sourceIdentity(context, source))
        } finally { file.delete() }
    }
}
