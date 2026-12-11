package dev.hooky.android.source

import java.io.File
import java.io.IOException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class DownloadProgress(val bytes: Long, val totalBytes: Long?, val bytesPerSecond: Double)

/** Small range requests avoid media hosts throttling long responses. Completed chunks survive retry. */
internal class HttpRangeDownloader {
    suspend fun download(
        url: String,
        file: File,
        availableBytes: () -> Long,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val metadata = File(file.parentFile, "${file.name}.metadata")
        val urlKey = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val checkpoint = readCheckpoint(metadata)?.takeIf {
            it.bytes <= file.length() && it.bytes <= it.total && (it.validator != null || it.urlKey == urlKey)
        }
        var completed = checkpoint?.bytes ?: 0L
        java.io.RandomAccessFile(file, "rw").use { it.setLength(completed) }
        var validator = checkpoint?.validator
        var expectedTotal: Long? = checkpoint?.total
        val started = System.nanoTime()
        var received = 0L
        var retries = 0
        var lastProgress = 0L
        suspend fun report(force: Boolean = false) {
            val now = System.nanoTime()
            if (force || now - lastProgress >= 500_000_000L) {
                lastProgress = now
                onProgress(DownloadProgress(completed, expectedTotal, received * 1_000_000_000.0 / maxOf(1L, now - started)))
            }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val end = completed + CHUNK_BYTES - 1
            connection.setRequestProperty("Range", "bytes=$completed-$end")
            if (completed > 0 && validator != null) connection.setRequestProperty("If-Range", validator.substringAfter(':'))
            try {
                val status = connection.responseCode
                if (status == 416) {
                    val remoteLength = connection.getHeaderField("Content-Range")?.substringAfter("*/", "")?.toLongOrNull()
                    if (remoteLength != null && remoteLength == completed && completed == expectedTotal && completed > 0) {
                        expectedTotal = remoteLength; report(true); return@withContext file
                    }
                    throw DownloadResponseException("The saved download no longer matches this video. Import the link as a new project.")
                }
                if (status !in 200..299) throw DownloadHttpException(status)
                val responseValidator = connection.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }?.let { "ETag:$it" }
                    ?: connection.getHeaderField("Last-Modified")?.let { "Last-Modified:$it" }
                if (connection.getHeaderField("Content-Encoding")?.let { it != "identity" } == true) {
                    throw DownloadResponseException("The server changed the video byte encoding.")
                }
                if (status == 206) {
                    val range = parseContentRange(connection.getHeaderField("Content-Range"))
                        ?: throw DownloadResponseException("The server returned an invalid video byte range.")
                    if (range.start != completed || range.end > end) throw DownloadResponseException("The server returned the wrong video byte range.")
                    if (completed > 0 && ((validator != null && validator != responseValidator) || (expectedTotal != null && expectedTotal != range.total))) {
                        throw DownloadResponseException("The source changed during download. Import the link as a new project.")
                    }
                    if (range.total > MAX_BYTES) throw DownloadResponseException("This video exceeds the 8 GB download limit.")
                    expectedTotal = range.total
                    requireCapacity(range.total - completed, availableBytes())
                    val count = (range.end - range.start + 1).toInt()
                    val responseLength = connection.getHeaderField("Content-Length")?.toLongOrNull()
                    if (responseLength != null && responseLength != count.toLong()) throw DownloadResponseException("The server returned a mismatched video length.")
                    val bytes = ByteArray(count)
                    connection.inputStream.use { input ->
                        var read = 0
                        while (read < count) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(bytes, read, count - read)
                            if (n < 0) throw IOException("The download stopped early. Retry to keep completed chunks.")
                            read += n
                            received += n
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    java.io.RandomAccessFile(file, "rw").use { output ->
                        output.seek(completed)
                        output.write(bytes)
                        output.setLength(completed + count)
                        output.fd.sync()
                    }
                    completed += count
                    validator = responseValidator
                    saveCheckpoint(metadata, DownloadCheckpoint(urlKey, completed, range.total, validator))
                    report()
                    if (completed == range.total) { report(true); return@withContext file }
                } else if (status == 200) {
                    // Servers without ranges get one safe full response; never append a 200 to a partial file.
                    expectedTotal = connection.getHeaderField("Content-Length")?.toLongOrNull()
                    if (expectedTotal != null && (expectedTotal!! <= 0 || expectedTotal!! > MAX_BYTES)) throw DownloadResponseException("This video is empty or exceeds the 8 GB download limit.")
                    expectedTotal?.let { requireCapacity(it, availableBytes()) }
                    completed = 0
                    validator = null
                    metadata.delete()
                    file.outputStream().buffered().use { sink ->
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(128 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                completed += n; received += n
                                if (completed > MAX_BYTES) throw DownloadResponseException("This video exceeds the 8 GB download limit.")
                                if (expectedTotal == null) requireCapacity(n.toLong(), availableBytes())
                                sink.write(buffer, 0, n)
                                report()
                            }
                        }
                    }
                    if (expectedTotal != null && completed != expectedTotal) throw IOException("The download stopped early. Retry the saved source.")
                    if (completed == 0L) throw IOException("The video download was empty.")
                    expectedTotal = completed
                    saveCheckpoint(metadata, DownloadCheckpoint(urlKey, completed, completed, responseValidator))
                    report(true)
                    return@withContext file
                } else throw DownloadResponseException("The server returned an unsupported download response ($status).")
                retries = 0
            } catch (error: IOException) {
                if (error is DownloadResponseException) throw error
                if (error is DownloadHttpException && error.status !in setOf(408, 429, 500, 502, 503, 504)) throw error
                if (++retries > 2) throw error
                connection.disconnect()
                delay(retries * 300L)
            } finally { connection.disconnect() }
        }
        @Suppress("UNREACHABLE_CODE") file
    }

    private fun requireCapacity(remaining: Long, available: Long) {
        if (remaining < 0 || remaining > MAX_BYTES) throw DownloadResponseException("This video exceeds the 8 GB download limit.")
        if (remaining > available - 256 * 1024 * 1024L) throw DownloadResponseException("There is not enough free space for this source video.")
    }

    companion object {
        const val CHUNK_BYTES = 1024 * 1024
        private const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    }
}

private data class DownloadCheckpoint(val urlKey: String, val bytes: Long, val total: Long, val validator: String?)
private fun readCheckpoint(file: File): DownloadCheckpoint? = try {
    DataInputStream(file.inputStream()).use { input ->
        if (input.readInt() != 1) null else DownloadCheckpoint(input.readUTF(), input.readLong(), input.readLong(), input.readUTF().ifBlank { null })
            .takeIf { it.bytes >= 0 && it.total > 0 }
    }
} catch (_: IOException) { null }

private fun saveCheckpoint(file: File, checkpoint: DownloadCheckpoint) {
    val temporary = File(file.parentFile, "${file.name}.tmp")
    temporary.outputStream().use { stream ->
        DataOutputStream(stream).apply {
            writeInt(1); writeUTF(checkpoint.urlKey); writeLong(checkpoint.bytes); writeLong(checkpoint.total); writeUTF(checkpoint.validator.orEmpty()); flush()
        }
        stream.fd.sync()
    }
    if (!temporary.renameTo(file)) {
        file.delete()
        if (!temporary.renameTo(file)) throw IOException("Could not save download progress.")
    }
}

private class DownloadResponseException(message: String) : IOException(message)
private class DownloadHttpException(val status: Int) : IOException("Video download returned HTTP $status. Retry the saved link.")
internal data class ContentRange(val start: Long, val end: Long, val total: Long)
internal fun parseContentRange(value: String?): ContentRange? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(value.orEmpty()) ?: return null
    val values = match.groupValues.drop(1).map { it.toLongOrNull() ?: return null }
    return ContentRange(values[0], values[1], values[2]).takeIf { it.start <= it.end && it.end < it.total }
}
