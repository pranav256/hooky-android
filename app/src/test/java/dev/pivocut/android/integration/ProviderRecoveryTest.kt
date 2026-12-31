package dev.pivocut.android.integration

import java.io.IOException
import java.net.ProtocolException
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test

class ProviderRecoveryTest {
    @Test fun invalidResponsesAndLongRateLimitsNeverResubmit() = runBlocking {
        for (permanent in listOf(true, false)) {
            var calls = 0
            try {
                retryGemini({}, {}) {
                    calls++
                    if (permanent) throw ProtocolException("Oversized response")
                    GeminiResponse(429, byteArrayOf(), 120_000)
                }
                fail("Expected an actionable failure")
            } catch (_: IOException) { }
            assertEquals(1, calls)
        }
    }

    @Test fun cancellingBackoffStopsRequestsAndRetryProgress() = runBlocking {
        val waits = mutableListOf<Long>()
        val messages = mutableListOf<String>()
        var calls = 0
        try {
            retryGemini({ messages += it }, { waits += it; throw CancellationException() }) {
                calls++
                GeminiResponse(429, byteArrayOf(), 4_000)
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(listOf(4_000L), waits)
        assertEquals(1, calls)
        assertTrue(messages.single().contains("retry 1 of 5 in 4s"))
    }

    @Test fun interruptedSegmentsReuseVerifiedReceiptsAndRepairOnlyDamagedOnes() = runBlocking {
        val directory = Files.createTempDirectory("pivocut-captions").toFile()
        try {
            val calls = mutableListOf<Int>()
            var interrupted = true
            suspend fun resume(source: String = "video", model: String = "model") = List(4) { i ->
                val key = captionKey(source, model)
                savedResponse(directory, "segment-$i", key, { it.toInt() }) {
                    if (i == 2 && interrupted) throw CancellationException()
                    calls += i
                    (i + 1).toString()
                }
            }
            try {
                resume()
                fail("Expected interruption")
            } catch (_: CancellationException) { }
            assertEquals(listOf(0, 1), calls)
            interrupted = false
            assertEquals(listOf(1, 2, 3, 4), resume())
            assertEquals(listOf(0, 1, 2, 3), calls)
            calls.clear()
            repeat(10) { assertEquals(listOf(1, 2, 3, 4), resume()) }
            assertTrue(calls.isEmpty())
            val receipts = directory.listFiles()!!.toList()
            receipts.single { it.name.startsWith("segment-0-") }.writeText("99")
            receipts.single { it.name.startsWith("segment-3-") }.delete()
            assertEquals(listOf(1, 2, 3, 4), resume())
            assertEquals(listOf(0, 3), calls)
            calls.clear()
            resume(source = "other")
            resume(model = "other")
            resume()
            assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 3), calls)
        } finally { directory.deleteRecursively() }
    }

    @Test fun incompleteStageResponseRetriesOnceAndSavesTheValidResponse() = runBlocking {
        val directory = Files.createTempDirectory("pivocut-stage").toFile()
        try {
            var calls = 0
            suspend fun load() = savedResponse(directory, "rank", "input", {
                if (it == "incomplete") throw JSONException("Missing value")
                it.toInt()
            }) {
                calls++
                if (calls == 1) "incomplete" else "7"
            }
            assertEquals(7, load())
            assertEquals(2, calls)
            assertEquals(7, load())
            assertEquals(2, calls)
        } finally { directory.deleteRecursively() }
    }

    @Test fun repeatedIncompleteStageResponseStopsAfterOneRetry() = runBlocking {
        val directory = Files.createTempDirectory("pivocut-stage").toFile()
        try {
            var calls = 0
            try {
                savedResponse(directory, "rank", "input", { throw JSONException("Missing value") }) {
                    calls++
                    "incomplete"
                }
                fail("Expected incomplete data failure")
            } catch (error: IOException) {
                assertTrue(error.message!!.contains("incomplete data twice"))
            }
            assertEquals(2, calls)
        } finally { directory.deleteRecursively() }
    }

    @Test fun retryableFailuresAreVisibleAndPermanentErrorsStopAtOnce() = runBlocking {
        val waits = mutableListOf<String>()
        val replies = ArrayDeque(listOf(0, 429, 503, 200))
        val body = retryGemini({ waits += it }, {}) {
            val status = replies.removeFirst()
            if (status == 0) throw IOException("offline")
            GeminiResponse(status, byteArrayOf(23))
        }
        assertEquals(23, body.single().toInt())
        assertTrue(waits.any { "network" in it })
        assertTrue(waits.any { "rate" in it })
        assertTrue(waits.any { "unavailable" in it })
        for ((status, expected) in listOf(400 to 1, 401 to 1, 403 to 1, 404 to 1, 429 to 6, 500 to 6)) {
            var calls = 0
            try {
                retryGemini({}, {}) { calls++; GeminiResponse(status, byteArrayOf()) }
                fail("Expected HTTP $status to fail")
            } catch (error: IOException) {
                if (status < 429) assertTrue(error.message!!.contains("Settings"))
            }
            assertEquals(expected, calls)
        }
    }

    @Test fun exhaustedNetworkRetriesExposeOnlyTheSafeCauseType() = runBlocking {
        var calls = 0
        try {
            retryGemini({}, {}) {
                calls++
                throw IOException("private transport detail", java.net.UnknownHostException("private host"))
            }
            fail("Expected network failure")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("UnknownHostException"))
            assertFalse(error.message!!.contains("private"))
        }
        assertEquals(6, calls)
    }
}
