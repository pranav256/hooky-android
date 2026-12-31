package dev.pivocut.android.source

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class SubtitleImportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Reads the selected subtitle text once from Android's document provider. */
object SubtitleImporter {
    const val MAX_BYTES = SubtitleParser.MAX_BYTES

    suspend fun read(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") {
            throw SubtitleImportException("Choose an SRT or WebVTT file with Android's file picker.")
        }
        try {
            val importContext = coroutineContext
            context.contentResolver.openInputStream(uri)?.use { input ->
                readSubtitleText(input) { importContext.ensureActive() }
            } ?: throw SubtitleImportException("Could not open that subtitle file. Choose it again.")
        } catch (error: SecurityException) {
            throw SubtitleImportException("Android can no longer read these subtitles. Choose the file again.", error)
        }
    }
}

internal fun readSubtitleText(input: InputStream, ensureActive: () -> Unit = {}): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        if (count > SubtitleImporter.MAX_BYTES - output.size()) {
            throw SubtitleImportException("Choose a subtitle file no larger than 8 MiB.")
        }
        output.write(buffer, 0, count)
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(output.toByteArray()))
            .toString()
    } catch (error: CharacterCodingException) {
        throw SubtitleImportException("Save these subtitles as UTF-8 SRT or WebVTT and import them again.", error)
    }
}
