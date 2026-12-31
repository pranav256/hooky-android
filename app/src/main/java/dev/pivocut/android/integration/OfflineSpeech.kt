package dev.pivocut.android.integration

import dev.pivocut.android.media.toWordsJson

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

internal object EnglishModel {
    private const val NAME = "vosk-model-small-en-us-0.15"
    private const val DIGEST = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
    private val lock = Mutex()
    fun directory(context: Context) = File(context.noBackupFilesDir, NAME)
    fun ready(context: Context) = File(directory(context), "am/final.mdl").isFile

    suspend fun install(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (ready(context)) return@withLock
            val archive = File(context.cacheDir, "$NAME.zip")
            val staging = File(context.noBackupFilesDir, "$NAME.part")
            try {
                staging.deleteRecursively()
                val connection = URL("https://alphacephei.com/vosk/models/$NAME.zip").openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 15000
                    connection.readTimeout = 30000
                    check(connection.responseCode == 200)
                    connection.inputStream.use { input ->
                        archive.outputStream().use { output ->
                            val buffer = ByteArray(65536)
                            var total = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                check(total <= 41_205_931L)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                } finally { connection.disconnect() }
                check(archive.inputStream().use { it.contentDigest() } == DIGEST)
                ZipInputStream(archive.inputStream().buffered()).use { zip ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        require(entry.name.startsWith("$NAME/"))
                        val out = File(staging, entry.name.removePrefix("$NAME/"))
                        require(out.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                        out.parentFile!!.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
                check(File(staging, "am/final.mdl").isFile && staging.renameTo(directory(context)))
            } finally {
                archive.delete()
                staging.deleteRecursively()
            }
        }
    }
}

@UnstableApi
internal class MonoPcmSink(private val output: OutputStream) : TeeAudioProcessor.AudioBufferSink {
    private var channels = 0
    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        check(sampleRateHz == 16000 && channelCount in 1..8 && encoding == C.ENCODING_PCM_16BIT) {
            "Offline captions need 16 kHz PCM audio. Import subtitles for this source."
        }
        channels = channelCount
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val input = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val mono = ByteBuffer.allocate(input.remaining() / channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        while (input.remaining() >= channels) {
            var sum = 0
            repeat(channels) { sum += input.get() }
            mono.putShort((sum / channels).toShort())
        }
        output.write(mono.array())
    }
}

internal suspend fun offlineTranscript(context: Context, pcm: File, durationMs: Long): String {
    val cues = JSONArray()
    var previous = 0L
    fun append(json: String) {
        val words = JSONObject(json).optJSONArray("result") ?: return
        var index = 0
        while (index < words.length()) {
            val start = maxOf(previous, (words.getJSONObject(index).getDouble("start") * 1000).toLong())
            var end = start
            val phrase = mutableListOf<String>()
            val timing = mutableListOf<dev.pivocut.android.media.CaptionWord>()
            while (index < words.length() && phrase.size < 10) {
                val word = words.getJSONObject(index)
                val next = (word.getDouble("start") * 1000).toLong()
                if (phrase.isNotEmpty() && (next - end >= 500 || next - start >= 3500)) break
                end = minOf(durationMs, (word.getDouble("end") * 1000).toLong())
                phrase += word.getString("word")
                timing += dev.pivocut.android.media.CaptionWord(maxOf(start, next), end, word.getString("word"))
                index++
            }
            if (end > start) {
                val text = phrase.joinToString(" ")
                val cue = JSONObject().put("startMs", start).put("endMs", end).put("text", text)
                if (dev.pivocut.android.media.validCaptionWords(timing, text, start, end)) cue.put("words", timing.toWordsJson())
                cues.put(cue)
                previous = end
            }
        }
    }
    try {
        Model(EnglishModel.directory(context).absolutePath).use { model ->
            Recognizer(model, 16000f).use { recognizer ->
                recognizer.setWords(true)
                pcm.inputStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (recognizer.acceptWaveForm(buffer, count)) append(recognizer.result)
                    }
                }
                append(recognizer.finalResult)
            }
        }
    } catch (error: LinkageError) {
        throw IOException("Offline speech is unavailable on this device. Import subtitles instead.", error)
    }
    return JSONObject().put("cues", cues).toString()
}
