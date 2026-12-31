package dev.pivocut.android.source

import dev.pivocut.android.storage.isStorageFull
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class DownloadProgress(val bytes: Long, val totalBytes: Long?, val bytesPerSecond: Double, val waitReason: String? = null)

/** Small range requests avoid media hosts throttling long responses. Completed chunks survive retry. */
internal class HttpRangeDownloader(private val identity: String? = null) {
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    suspend fun download(
        url: String,
        file: File,
        availableBytes: () -> Long,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val metadata = File(file.parentFile, "${file.name}.metadata")
        val urlKey = MessageDigest.getInstance("SHA-256").digest((identity ?: url).toByteArray())
        val checkpoint = readCheckpoint(metadata, file, urlKey)
        var completed = checkpoint?.bytes ?: 0L
        val repairs = checkpoint?.repairs ?: ArrayDeque()
        RandomAccessFile(file, "rw").use { it.setLength(completed) }
        var validator = checkpoint?.validator
        var expectedTotal: Long? = checkpoint?.total
        val started = System.nanoTime()
        var received = 0L
        var retries = 0
        var lastProgress = 0L
        suspend fun report(force: Boolean = false, bytes: Long = completed, total: Long? = expectedTotal, waitReason: String? = null) {
            val now = System.nanoTime()
            if (force || now - lastProgress >= 500_000_000L) {
                lastProgress = now
                onProgress(DownloadProgress(bytes, total, received * 1_000_000_000.0 / maxOf(1L, now - started), waitReason))
            }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val repair = repairs.firstOrNull()
            val start = repair?.start ?: completed
            val end = repair?.end ?: (completed + CHUNK_BYTES - 1)
            connection.setRequestProperty("Range", "bytes=$start-$end")
            if (completed > 0 && validator != null) connection.setRequestProperty("If-Range", validator.substringAfter(':'))
            val handle = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) connection.disconnect()
            }
            try {
                val status = connection.responseCode
                val responseValidator = connection.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }?.let { "ETag:$it" }
                    ?: connection.getHeaderField("Last-Modified")?.let { "Last-Modified:$it" }
                if (status == 416) {
                    val remoteLength = connection.getHeaderField("Content-Range")?.substringAfter("*/", "")?.toLongOrNull()
                    if (repair == null && (responseValidator == null || validator == responseValidator) &&
                        remoteLength == completed && completed == expectedTotal && completed > 0) {
                        expectedTotal = remoteLength; report(true); return@withContext file
                    }
                    throw DownloadResponseException("The saved download no longer matches this video. Import the link as a new project.")
                }
                if (status !in 200..299) throw DownloadHttpException(status)
                if (connection.getHeaderField("Content-Encoding")?.let { it != "identity" } == true) {
                    throw DownloadResponseException("The server changed the video byte encoding.")
                }
                if (status == 206) {
                    val range = parseContentRange(connection.getHeaderField("Content-Range"))
                        ?: throw DownloadResponseException("The server returned an invalid video byte range.")
                    if (range.start != start || range.end > end || (repair != null && range.end != end)) {
                        throw DownloadResponseException("The server returned the wrong video byte range.")
                    }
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
                    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                    if (repair != null && !repair.digest.contentEquals(digest)) {
                        throw DownloadResponseException("The source changed during repair. Import the link as a new project.")
                    }
                    RandomAccessFile(file, "rw").use { output ->
                        output.seek(start)
                        output.write(bytes)
                        output.fd.sync()
                    }
                    if (repair != null) {
                        repairs.removeFirst()
                    } else {
                        validator = responseValidator
                        saveCheckpoint(metadata, urlKey, range.total, validator, completed, completed + count, digest)
                        completed += count
                    }
                    if (completed == range.total && repairs.isEmpty()) { report(true); return@withContext file }
                    report()
                } else if (status == 200) {
                    val length = connection.getHeaderField("Content-Length")?.toLongOrNull()
                    if (length != null && length !in 1..MAX_BYTES) throw DownloadResponseException("This video is empty or exceeds the 8 GB download limit.")
                    length?.let { requireCapacity(it, availableBytes()) }
                    // A failed full response must never become a resumable prefix.
                    var copied = 0L
                    val fresh = File(file.parentFile, "${file.name}.full")
                    val digest = MessageDigest.getInstance("SHA-256")
                    try {
                        fresh.outputStream().use { sink ->
                            connection.inputStream.use { input ->
                                val buffer = ByteArray(128 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    received += n
                                    if (copied + n > MAX_BYTES) throw DownloadResponseException("This video exceeds the 8 GB download limit.")
                                    if (length == null) requireCapacity(n.toLong(), availableBytes())
                                    sink.write(buffer, 0, n)
                                    digest.update(buffer, 0, n)
                                    copied += n
                                    report(bytes = copied, total = length)
                                }
                            }
                            sink.fd.sync()
                        }
                        if (copied == 0L || (length != null && copied != length)) throw IOException("The download stopped early. Retry the saved source.")
                        currentCoroutineContext().ensureActive()
                        java.nio.file.Files.move(fresh.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        saveCheckpoint(metadata, urlKey, copied, responseValidator, 0L, copied, digest.digest())
                        completed = copied
                        expectedTotal = copied
                        report(true)
                        return@withContext file
                    } finally { fresh.delete() }
                } else throw DownloadResponseException("The server returned an unsupported download response ($status).")
                retries = 0
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (error is DownloadResponseException || error.isStorageFull()) throw error
                if (error is DownloadHttpException && error.status !in listOf(408, 429) && error.status !in 500..599) throw error
                if (++retries > 2) throw IOException("Could not finish the download. Check your connection and retry the saved link.", error)
                connection.disconnect()
                val reason = when ((error as? DownloadHttpException)?.status ?: 0) {
                    429 -> "Download rate limited"
                    in 500..599 -> "Video server unavailable"
                    else -> "Waiting for network"
                }
                report(true, waitReason = "$reason · retry $retries of 2")
                delay(retries * 300L)
            } finally { handle?.dispose(); connection.disconnect() }
        }
        @Suppress("UNREACHABLE_CODE") file
    }

    private fun requireCapacity(remaining: Long, available: Long) {
        if (remaining < 0 || remaining > MAX_BYTES) throw DownloadResponseException("This video exceeds the 8 GB download limit.")
        if (remaining > available - 256 * 1024 * 1024L) throw DownloadResponseException("Free up storage and retry this download.")
    }

    companion object {
        const val CHUNK_BYTES = 1024 * 1024
        internal const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    }
}

private data class DamagedRange(val start: Long, val end: Long, val digest: ByteArray)
private data class DownloadCheckpoint(val bytes: Long, val total: Long, val validator: String?, val repairs: ArrayDeque<DamagedRange>)

private suspend fun readCheckpoint(metadata: File, file: File, urlKey: ByteArray): DownloadCheckpoint? {
    if (!metadata.isFile || !file.isFile) return null
    return try {
        RandomAccessFile(metadata, "rw").use { records ->
            if (records.readInt() != 2 || !ByteArray(32).also(records::readFully).contentEquals(urlKey)) return null
            val total = records.readLong()
            if (total !in 1..HttpRangeDownloader.MAX_BYTES) return null
            val validator = records.readUTF().ifBlank { null }
            val repairs = ArrayDeque<DamagedRange>()
            var committed = 0L
            val buffer = ByteArray(HttpRangeDownloader.CHUNK_BYTES)
            val digest = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(file, "r").use { source ->
                while (records.length() - records.filePointer >= 40L) {
                    val end = records.readLong()
                    if (end <= committed || end > total || end > source.length()) {
                        records.seek(records.filePointer - 8)
                        break
                    }
                    val expected = ByteArray(32).also(records::readFully)
                    while (source.filePointer < end) {
                        currentCoroutineContext().ensureActive()
                        val count = minOf(end - source.filePointer, buffer.size.toLong()).toInt()
                        source.readFully(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                    if (!digest.digest().contentEquals(expected)) {
                        if (end - committed > buffer.size) return null
                        repairs += DamagedRange(committed, end - 1, expected)
                    }
                    committed = end
                }
            }
            // A crash may leave an incomplete final journal record.
            records.setLength(records.filePointer)
            if (committed == 0L || (committed < total && validator == null)) return null
            DownloadCheckpoint(committed, total, validator, repairs)
        }
    } catch (_: java.io.EOFException) { null }
}

private fun saveCheckpoint(metadata: File, urlKey: ByteArray, total: Long, validator: String?, start: Long, end: Long, digest: ByteArray) {
    try {
        RandomAccessFile(metadata, "rw").use { records ->
            if (start == 0L) {
                records.setLength(0)
                records.writeInt(2)
                records.write(urlKey)
                records.writeLong(total)
                records.writeUTF(validator.orEmpty())
            } else records.seek(records.length())
            records.writeLong(end)
            records.write(digest)
            records.fd.sync()
        }
    } catch (error: IOException) {
        throw DownloadResponseException("Could not save download progress. Free up storage and retry.", error)
    }
}

private class DownloadResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)
private class DownloadHttpException(val status: Int) : IOException("Video download returned HTTP $status. Retry the saved link.")
internal data class ContentRange(val start: Long, val end: Long, val total: Long)
internal fun parseContentRange(value: String?): ContentRange? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(value.orEmpty()) ?: return null
    val values = match.groupValues.drop(1).map { it.toLongOrNull() ?: return null }
    return ContentRange(values[0], values[1], values[2]).takeIf { it.start <= it.end && it.end < it.total }
}
