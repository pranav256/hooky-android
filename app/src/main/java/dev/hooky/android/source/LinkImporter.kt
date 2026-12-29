package dev.hooky.android.source

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import dev.hooky.android.integration.validCaptions
import dev.hooky.android.integration.StageProgress
import dev.hooky.android.integration.readReceipt
import dev.hooky.android.integration.saveAnalysisStage
import dev.hooky.android.integration.sourceIdentity
import dev.hooky.android.integration.stageKey
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.MediaFormat as StreamFormat
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import dev.hooky.android.ui.CaptionCueUi
import dev.hooky.android.ui.decodeCues
import dev.hooky.android.ui.encodeCues

internal object LinkImporter {
    private val downloader = object : Downloader() {
        override fun execute(request: Request): Response {
            val connection = connection(request.url())
            try {
                connection.requestMethod = request.httpMethod()
                request.headers().forEach { (name, values) -> connection.setRequestProperty(name, values.joinToString(", ")) }
                request.dataToSend()?.let { bytes -> connection.doOutput = true; connection.outputStream.use { it.write(bytes) } }
                val status = connection.responseCode
                val input = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = input?.use { stream ->
                    val bytes = stream.readBytesBounded(12 * 1024 * 1024)
                    String(bytes, Charsets.UTF_8)
                }.orEmpty()
                return Response(status, connection.responseMessage.orEmpty(), connection.headerFields.filterKeys { it != null }, body, connection.url.toString())
            } finally { connection.disconnect() }
        }
    }

    init { NewPipe.init(downloader) }

    suspend fun downloadedCaptions(context: Context, source: ImportedSource, sourceKey: String): List<CaptionCueUi> = withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "sources/${source.id}")
        if (source.localUri != Uri.fromFile(File(directory, "source.mp4"))) return@withContext emptyList()
        val saved = readReceipt(File(directory, "captions.receipt"), sourceKey) ?: return@withContext emptyList()
        val cues = decodeCues(saved)
        return@withContext if (validCaptions(cues, source.durationMs)) cues else emptyList()
    }

    suspend fun importLink(context: Context, link: String, projectId: String, onProgress: StageProgress): ImportedSource = withContext(Dispatchers.IO) {
        val url = URL(link.trim())
        require(url.protocol == "https" && url.host.isNotBlank()) { "Paste an HTTPS YouTube or direct video link." }
        val directory = File(context.filesDir, "sources/$projectId").apply { mkdirs() }
        val output = File(directory, "source.mp4")
        val titleFile = File(directory, "title.txt")
        if (output.exists()) return@withContext SourceImporter.importDownloaded(context, output, projectId, titleFile.takeIf { it.exists() }?.readText() ?: "Imported video")
        val host = url.host.lowercase()
        val youtube = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
        var title = url.path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Imported video" }
        val temporary = File(directory, "source.partial.mp4")
        val downloaded = File(directory, "download.part")
        var candidate = downloaded
        var captions: String? = null
        val parts = mutableListOf<File>()
        try {
            if (youtube) {
                onProgress("Resolving YouTube video", null)
                val info = try { StreamInfo.getInfo(url.toString()) }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) { throw IOException("YouTube could not provide a downloadable video. Try a public link or choose the local video.", error) }
                title = info.name
                check(info.duration > 0 && info.duration * 1000L <= SourceImporter.MAX_DURATION_MS) { "Choose a completed video of at most 24 hours." }
                val adaptive = info.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == StreamFormat.MPEG_4 }
                    .filter { it.height in 1..144 }
                    .maxByOrNull { it.height }
                val audio = info.audioStreams.firstOrNull { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == StreamFormat.M4A }
                if (adaptive != null && audio != null) {
                    val videoFile = File(directory, "video-${adaptive.id.filter(Char::isLetterOrDigit)}.part")
                    val audioFile = File(directory, "audio-${audio.id.filter(Char::isLetterOrDigit)}.part")
                    parts += listOf(videoFile, audioFile)
                    download(adaptive.content, videoFile, context, "Video", onProgress, "${info.id}/video/${adaptive.id}")
                    download(audio.content, audioFile, context, "Audio", onProgress, "${info.id}/audio/${audio.id}")
                    onProgress("Combining original video and audio", null)
                    temporary.delete()
                    mux(videoFile, audioFile, temporary)
                    candidate = temporary
                } else {
                    val stream = info.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == StreamFormat.MPEG_4 && it.height in 1..144 }
                        .maxByOrNull { it.height }
                        ?: throw IOException("This YouTube video has no supported download. Choose its local video instead.")
                    download(stream.content, downloaded, context, "Video", onProgress, "${info.id}/video/${stream.id}")
                }
                val subtitles = info.subtitles.filter { it.isUrl && it.extension.lowercase() in setOf("vtt", "srt") }
                    .sortedWith(compareBy({ it.languageTag != java.util.Locale.getDefault().language }, { it.isAutoGenerated })).firstOrNull()
                if (subtitles != null) {
                    onProgress("Reading available subtitles", null)
                    try {
                        val response = downloader.execute(Request.newBuilder().get(subtitles.content).build())
                        if (response.responseCode() in 200..299) {
                            val cues = SubtitleParser.parse(response.responseBody(), info.duration * 1000L)
                                .map { CaptionCueUi(it.startMs, it.endMs, it.text) }
                            if (cues.isNotEmpty()) captions = encodeCues(cues)
                        }
                    } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                    catch (_: Exception) { /* Missing provider captions fall through to automatic audio captions. */ }
                }
            } else {
                download(url.toString(), downloaded, context, "Video", onProgress)
            }
            val source = SourceImporter.importDownloaded(context, candidate, projectId, title)
            captions?.let {
                val sourceKey = sourceIdentity(context, source)
                saveAnalysisStage(File(directory, "captions.receipt"), stageKey(sourceKey, it) + it)
            }
            saveAnalysisStage(titleFile, title)
            currentCoroutineContext().ensureActive()
            check(candidate.renameTo(output)) { "Could not save the downloaded source. Free up storage and retry." }
            parts.forEach { it.delete() }
            (parts + candidate).forEach { File(directory, "${it.name}.metadata").delete() }
            source.copy(localUri = Uri.fromFile(output))
        } finally { temporary.delete() }
    }

    private suspend fun download(
        url: String, output: File, context: Context, label: String, onProgress: StageProgress, identity: String = url,
    ) {
        require(URL(url).protocol == "https") { "Only HTTPS video links are supported." }
        HttpRangeDownloader(identity).download(url, output, { context.filesDir.usableSpace }) { progress ->
            if (progress.waitReason != null) {
                onProgress("$label · ${progress.waitReason}", null)
                return@download
            }
            val mb = progress.bytes / 1_000_000L
            val size = progress.totalBytes?.let { " / ${it / 1_000_000L} MB" } ?: " MB"
            val speed = String.format(java.util.Locale.ROOT, "%.2f", progress.bytesPerSecond / 1_000_000.0)
            onProgress("$label · $mb$size · $speed MB/s", progress.totalBytes?.takeIf { it > 0 }?.let { progress.bytes.toFloat() / it })
        }
    }

    private suspend fun mux(video: File, audio: File, output: File) {
        val extractors = listOf(MediaExtractor(), MediaExtractor())
        var muxer: MediaMuxer? = null
        try {
            extractors[0].setDataSource(video.absolutePath)
            extractors[1].setDataSource(audio.absolutePath)
            val destination = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = destination
            val tracks = extractors.mapIndexed { index, extractor ->
                val prefix = if (index == 0) "video/" else "audio/"
                val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true }
                    ?: throw IOException("Downloaded source is missing its $prefix track.")
                extractor.selectTrack(track)
                destination.addTrack(extractor.getTrackFormat(track))
            }
            destination.start()
            val buffer = ByteBuffer.allocate(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                currentCoroutineContext().ensureActive()
                val index = extractors.indices.filter { extractors[it].sampleTime >= 0 }.minByOrNull { extractors[it].sampleTime } ?: break
                val extractor = extractors[index]
                buffer.clear()
                val count = extractor.readSampleData(buffer, 0)
                if (count < 0) break
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) throw IOException("Encrypted streams require a local playable video.")
                val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, count, extractor.sampleTime, flags)
                destination.writeSampleData(tracks[index], buffer, info)
                extractor.advance()
            }
            destination.stop()
        } finally { extractors.forEach { it.release() }; muxer?.release() }
    }

    private fun connection(url: String): HttpURLConnection {
        val parsed = URL(url)
        require(parsed.protocol == "https") { "Only HTTPS video links are supported." }
        return (parsed.openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000; readTimeout = 60_000
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) return output.toByteArray()
            if (output.size() + count > limit) throw IOException("The link returned too much metadata.")
            output.write(buffer, 0, count)
        }
    }
}
