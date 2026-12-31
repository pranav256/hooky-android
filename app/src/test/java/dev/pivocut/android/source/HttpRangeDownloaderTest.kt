package dev.pivocut.android.source

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HttpRangeDownloaderTest {
    private val bytes = ByteArray(3 * HttpRangeDownloader.CHUNK_BYTES + 713) { (it * 31).toByte() }

    @Test fun cancelledDownloadsResumeAtTheCommittedChunkAndDiscardAnIncompleteTail() = runBlocking {
        TestServer { range, _ -> ranged(range) }.use { server -> withFile { file ->
            try {
                download(server, file) { throw CancellationException("interrupt after first chunk") }
                fail("Expected cancellation")
            } catch (_: CancellationException) { }
            assertEquals(HttpRangeDownloader.CHUNK_BYTES.toLong(), file.length())
            file.appendBytes(byteArrayOf(9, 9, 9))
            val firstRetry = server.requests.size
            val progress = mutableListOf<DownloadProgress>()
            download(server, file) { progress += it }
            assertArrayEquals(bytes, file.readBytes())
            assertEquals("bytes=1048576-2097151", server.requests[firstRetry]["range"])
            assertEquals(4, server.requests.size)
            assertEquals(bytes.size.toLong(), progress.last().bytes)
            assertTrue(progress.last().bytesPerSecond > 0)
        } }
    }

    @Test fun aServerIgnoringRangesReplacesThePartialInsteadOfAppending() = runBlocking {
        TestServer { _, _ -> Reply(200, emptyMap(), bytes) }.use { server -> withFile { file ->
            file.writeText("old prefix")
            download(server, file)
            assertArrayEquals(bytes, file.readBytes())
        } }
    }

    @Test fun aDifferentUrlCannotReuseAnUnrelatedPrefixEvenWithTheSameValidator() = runBlocking {
        TestServer { range, _ -> ranged(range) }.use { server -> withFile { file ->
            try {
                download(server, file) { throw CancellationException() }
            } catch (_: CancellationException) { }
            val other = bytes.copyOf().also { it[0] = 47 }
            TestServer { range, _ -> ranged(range, other) }.use { changed ->
                download(changed, file)
                assertArrayEquals(other, file.readBytes())
                assertEquals("bytes=0-1048575", changed.requests.first()["range"])
            }
        } }
    }

    @Test fun corruptionInOneSavedRangeRepairsOnlyThatRange() = runBlocking {
        TestServer { range, _ -> ranged(range) }.use { server -> withFile { file ->
            download(server, file)
            java.io.RandomAccessFile(file, "rw").use {
                it.seek(1_048_580)
                it.write(53)
            }
            val beforeRepair = server.requests.size
            download(server, file)
            assertArrayEquals(bytes, file.readBytes())
            assertEquals("bytes=1048576-2097151", server.requests[beforeRepair]["range"])
            assertEquals(beforeRepair + 1, server.requests.size)
        } }
    }

    @Test fun failedFullResponseDoesNotResumeUncommittedBytes() = runBlocking {
        TestServer { range, count ->
            if (count == 1) Reply(200, emptyMap(), ByteArray(513) { 61 }, bytes.size) else ranged(range)
        }.use { server -> withFile { file ->
            download(server, file)
            assertArrayEquals(bytes, file.readBytes())
            assertEquals("bytes=0-1048575", server.requests[1]["range"])
        } }
    }

    @Test fun incorrectRangesNeverAppendCorruptBytes() = runBlocking {
        TestServer { _, _ -> Reply(206, mapOf("Content-Range" to "bytes 5-8/9"), byteArrayOf(9, 9, 9, 9)) }.use { server -> withFile { file ->
            expectFailure { download(server, file) }
            assertEquals(0, file.length())
            assertEquals(1, server.requests.size)
        } }
    }

    @Test fun truncatedResponsesRetryTheSameChunkWithoutDuplicateBytes() = runBlocking {
        TestServer { range, count -> ranged(range).let { if (count == 1) it.copy(body = it.body.copyOf(57), declaredLength = it.body.size) else it } }.use { server -> withFile { file ->
            download(server, file)
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(server.requests[0]["range"], server.requests[1]["range"])
            assertEquals(5, server.requests.size)
        } }
    }

    @Test fun changedValidatorsNeverMixTwoSources() = runBlocking {
        TestServer { range, count -> ranged(range).let { if (count > 1) it.copy(headers = it.headers + ("ETag" to "\"changed\"")) else it } }.use { server -> withFile { file ->
            expectFailure { download(server, file) }
            assertArrayEquals(bytes.copyOf(HttpRangeDownloader.CHUNK_BYTES), file.readBytes())
            assertEquals("\"stable-media\"", server.requests[1]["if-range"])
            assertEquals(2, server.requests.size)
        } }
    }

    @Test fun changingTotalLengthIsRejectedEvenWithoutAValidator() = runBlocking {
        TestServer { range, count -> ranged(range).let { reply ->
            reply.copy(headers = reply.headers - "ETag" + ("Content-Range" to reply.headers.getValue("Content-Range").substringBefore('/') + "/${bytes.size + if (count > 1) 1 else 0}"))
        } }.use { server -> withFile { file ->
            expectFailure { download(server, file) }
            assertEquals(HttpRangeDownloader.CHUNK_BYTES.toLong(), file.length())
        } }
    }

    @Test fun fullDiskDuringTransferDoesNotRequestTheSameBytesAgain() = runBlocking {
        TestServer { range, _ -> ranged(range) }.use { server -> withFile { file ->
            expectFailure {
                HttpRangeDownloader().download(server.url, file, { throw java.io.IOException("ENOSPC") }) {
                    assertNull(it.waitReason)
                }
            }
            assertEquals(1, server.requests.size)
        } }
    }

    @Test fun lowStorageFailsBeforeSavingMedia() = runBlocking {
        TestServer { range, _ -> ranged(range) }.use { server -> withFile { file ->
            expectFailure { HttpRangeDownloader().download(server.url, file, { 1024L }) { } }
            assertEquals(0, file.length())
            assertEquals(1, server.requests.size)
        } }
    }

    @Test fun completedSavedDownloadsAcceptOnlyAMatchingUnsatisfiedRange() = runBlocking {
        TestServer { range, _ -> if (range.startsWith("bytes=${bytes.size}-")) Reply(416, mapOf("Content-Range" to "bytes */${bytes.size}")) else ranged(range) }.use { server -> withFile { file ->
            download(server, file)
            download(server, file)
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(5, server.requests.size)
        } }
    }

    private fun ranged(header: String, bytes: ByteArray = this.bytes): Reply {
        val range = header.removePrefix("bytes=").split('-').map(String::toInt)
        if (range[0] == bytes.size) return Reply(416, mapOf("Content-Range" to "bytes */${bytes.size}"))
        val end = minOf(range[1], bytes.lastIndex)
        return Reply(206, mapOf("Content-Range" to "bytes ${range[0]}-$end/${bytes.size}", "ETag" to "\"stable-media\""), bytes.copyOfRange(range[0], end + 1))
    }

    private suspend fun download(server: TestServer, file: File, progress: suspend (DownloadProgress) -> Unit = {}) =
        HttpRangeDownloader().download(server.url, file, { Long.MAX_VALUE }, progress)

    private suspend fun expectFailure(block: suspend () -> Unit) {
        try { block(); fail("Expected invalid download to fail") } catch (_: java.io.IOException) { }
    }

    private suspend fun withFile(block: suspend (File) -> Unit) {
        val file = Files.createTempFile("pivocut-ranges", ".part").toFile()
        try { block(file) } finally {
            file.delete()
            File(file.parentFile, "${file.name}.metadata").delete()
            File(file.parentFile, "${file.name}.metadata.tmp").delete()
        }
    }

    private data class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray = ByteArray(0), val declaredLength: Int = body.size)
    private class TestServer(val response: (String, Int) -> Reply) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/video"
        val requests = Collections.synchronizedList(mutableListOf<Map<String, String>>())
        private val worker = thread(isDaemon = true, name = "pivocut-range-fixture") {
            try {
                while (!socket.isClosed) socket.accept().use { client ->
                    client.soTimeout = 5_000
                    val reader = client.getInputStream().bufferedReader()
                    reader.readLine()
                    val headers = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }
                        .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                    requests += headers
                    val reply = response(headers.getValue("range"), requests.size)
                    try { client.getOutputStream().use { output ->
                        output.write(("HTTP/1.1 ${reply.status} Response\r\nConnection: close\r\nContent-Length: ${reply.declaredLength}\r\n" +
                            reply.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n").toByteArray())
                        output.write(reply.body)
                    } } catch (_: SocketException) { /* Invalid-response tests intentionally close before consuming the body. */ }
                }
            } catch (_: SocketException) { if (!socket.isClosed) throw AssertionError("Fixture disconnected") }
        }
        override fun close() { socket.close(); worker.join(1000) }
    }
}
