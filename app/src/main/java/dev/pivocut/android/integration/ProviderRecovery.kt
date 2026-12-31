package dev.pivocut.android.integration

import java.io.File
import java.io.IOException
import java.net.ProtocolException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONException

internal typealias StageProgress = suspend (message: String, fraction: Float?) -> Unit

internal fun ByteArray.hexString() = joinToString("") { "%02x".format(it) }

internal fun stageKey(vararg inputs: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (input in inputs) {
        val bytes = input.toByteArray()
        digest.update("${bytes.size}:".toByteArray())
        digest.update(bytes)
    }
    return digest.digest().hexString()
}

internal fun captionKey(sourceKey: String, model: String) = stageKey("speech-v1", sourceKey, model)

internal fun saveAnalysisStage(file: File, value: String) {
    val temporary = File.createTempFile("stage-", ".tmp", file.parentFile)
    try {
        temporary.outputStream().use {
            it.write(value.toByteArray())
            it.fd.sync()
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally { temporary.delete() }
}

internal fun readReceipt(file: File, key: String): String? {
    if (!file.isFile || file.length() !in 65L..(16L * 1024 * 1024)) return null
    val receipt = file.readText()
    val response = receipt.drop(64)
    return response.takeIf { receipt.take(64) == stageKey(key, response) }
}

internal suspend fun <T> savedResponse(
    directory: File,
    stage: String,
    inputKey: String,
    parse: (String) -> T,
    request: suspend () -> String,
): T {
    currentCoroutineContext().ensureActive()
    val file = File(directory, "$stage-$inputKey")
    val key = file.name
    readReceipt(file, key)?.let { saved ->
        try { return parse(saved) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { /* A syntactically valid receipt may fail newer validation. */ }
    }
    var response = request()
    val result = try { parse(response) } catch (error: JSONException) {
        currentCoroutineContext().ensureActive()
        response = request()
        try { parse(response) } catch (retryError: JSONException) {
            throw IOException("Gemini returned incomplete data twice. Retry to reuse completed steps.", retryError)
        }
    }
    saveAnalysisStage(file, stageKey(key, response) + response)
    return result
}

internal data class GeminiResponse(val status: Int, val body: ByteArray, val retryAfterMs: Long? = null)

private const val MAX_RETRIES = 5

internal class ProviderFailure(val status: Int?, message: String, cause: Throwable? = null,
    val cooldown: Boolean = false) : IOException(message, cause)

internal fun retryDelay(value: String?, dateMs: Long, now: Long): Long? {
    val seconds = value?.trim()?.toLongOrNull()
    if (seconds != null && seconds >= 0) return seconds.coerceIn(1, Long.MAX_VALUE / 1000) * 1000
    return if (dateMs > now) dateMs - now else null
}

internal suspend fun <T> withAlternateModel(
    primary: String, alternate: String?, onStatus: suspend (String) -> Unit, request: suspend (String) -> T,
): T = try {
    request(primary)
} catch (failure: ProviderFailure) {
    if (failure.cooldown || alternate.isNullOrBlank() || primary == alternate ||
        failure.status !in listOf(404, 500, 502, 503, 504)) throw failure
    currentCoroutineContext().ensureActive()
    onStatus("Gemini HTTP ${failure.status}. Trying $alternate.")
    request(alternate)
}

internal suspend fun retryGemini(
    onStatus: suspend (String) -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
    maxRetries: Int = MAX_RETRIES,
    localFallback: Boolean = false,
    request: suspend () -> GeminiResponse,
): ByteArray {
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val response = try { request() } catch (error: ProtocolException) {
            throw error
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (retries == maxRetries) {
                val cause = error.cause?.javaClass?.simpleName ?: error.javaClass.simpleName
                throw ProviderFailure(null, "Gemini connection failed ($cause). Check your connection and retry. Completed steps are saved.", error)
            }
            null
        }
        val status = response?.status
        val reason = when (status) {
            in 200..299 -> return requireNotNull(response).body
            null, 408 -> "Waiting for network"
            429 -> "Gemini rate limit reached"
            in 500..599 -> "Gemini is temporarily unavailable"
            400 -> throw IOException("Gemini rejected the request (HTTP 400). Check the model and key in Settings.")
            401, 403 -> throw IOException("Gemini denied access (HTTP $status). Check it in Settings.")
            413 -> throw ProviderFailure(status, "Gemini rejected the audio size (HTTP 413).")
            404 -> throw ProviderFailure(status, "Gemini HTTP 404: could not find the selected model. Check it in Settings.")
            else -> throw IOException("Gemini request failed with HTTP $status. Check Settings and retry.")
        }
        val delayMs = response?.retryAfterMs ?: (1_000L shl retries)
        if (status == 429 && localFallback) throw ProviderFailure(429, reason)
        if (retries == maxRetries || delayMs > 60_000) {
            throw ProviderFailure(status, "$reason (HTTP $status). Wait and retry. Completed steps are saved.",
                cooldown = response?.retryAfterMs != null)
        }
        retries++
        onStatus("$reason · retry $retries of $maxRetries in ${delayMs / 1000}s")
        wait(delayMs)
        onStatus("Retrying request $retries of $maxRetries")
    }
}
