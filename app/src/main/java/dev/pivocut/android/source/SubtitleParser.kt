package dev.pivocut.android.source

data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

class SubtitleParseException(val line: Int, message: String) : IllegalArgumentException(
    if (line == 0) message else "Subtitle line $line: $message",
)

object SubtitleParser {
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_CUES = 20_000
    private const val MAX_CAPTION_LENGTH = 1_000
    private val recognizedTags = setOf("b", "i", "u", "c", "v", "lang", "ruby", "rt", "br", "font")

    fun parse(input: String, sourceDurationMs: Long): List<SubtitleCue> {
        fun fail(line: Int = 0, message: String): Nothing = throw SubtitleParseException(line, message)

        if (input.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            fail(message = "Choose a subtitle file no larger than 8 MiB.")
        }
        if (sourceDurationMs <= 0) {
            fail(message = "Import a source video before adding subtitles.")
        }

        val normalized = input.dropWhile { it == '\uFEFF' }.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n').let { parts ->
            if (parts.lastOrNull() == "") parts.dropLast(1) else parts
        }
        var index = 0
        while (index < lines.size && lines[index].isBlank()) index++
        val webvtt = lines.getOrNull(index)?.let {
            it == "WEBVTT" || it.startsWith("WEBVTT ") || it.startsWith("WEBVTT\t")
        } ?: false
        if (webvtt) {
            index++
            while (index < lines.size && !lines[index].isBlank()) {
                if (lines[index].startsWith("X-TIMESTAMP-MAP")) {
                    fail(index + 1, "Use subtitles timed directly to the source video.")
                }
                index++
            }
        }

        val cues = ArrayList<SubtitleCue>()
        val intervals = HashSet<Pair<Long, Long>>()
        var previousStart = 0L
        var blocks = 0
        while (index < lines.size) {
            if (lines[index].isBlank()) {
                index++
                continue
            }
            if (webvtt && isMetadataBlock(lines[index])) {
                while (index < lines.size && !lines[index].isBlank()) index++
                continue
            }
            if (!lines[index].contains("-->")) index++
            val timingLine = index + 1
            val timing = lines.getOrNull(index)?.let(::parseTiming)
                ?: fail(timingLine, "Expected a valid SRT or WebVTT time range.")
            val (startMs, endMs) = timing
            if (startMs < previousStart || endMs <= startMs || endMs > sourceDurationMs) {
                fail(timingLine, "Keep subtitle times ordered and within the source video.")
            }
            if (!intervals.add(startMs to endMs)) {
                fail(timingLine, "Subtitle time ranges must be unique.")
            }
            previousStart = startMs
            blocks++
            if (blocks > MAX_CUES) fail(message = "Choose a subtitle file with at most 20,000 cues.")

            index++
            val textLines = ArrayList<String>()
            while (index < lines.size && lines[index].isNotEmpty()) {
                if (lines[index].isBlank()) {
                    val next = (index + 1 until lines.size).firstOrNull { !lines[it].isBlank() }
                    if (next != null && (parseTiming(lines[next]) != null || parseTiming(lines.getOrNull(next + 1).orEmpty()) != null)) {
                        break
                    }
                }
                if (parseTiming(lines[index]) != null) {
                    fail(index + 1, "Separate subtitle cues with a blank line.")
                }
                plainText(lines[index]).takeIf { it.isNotEmpty() }?.let(textLines::add)
                index++
            }
            val text = textLines.joinToString("\n")
            // YouTube WebVTT uses blank timed cues between rolling captions.
            if (text.isEmpty()) continue
            if (text.isBlank() || text.codePointCount(0, text.length) > MAX_CAPTION_LENGTH || '\u0000' in text) {
                fail(timingLine, "Caption text must contain at most 1,000 characters and no NUL.")
            }
            cues += SubtitleCue(startMs, endMs, text)
        }
        if (cues.isEmpty()) fail(message = "No captions found. Choose a non-empty SRT or WebVTT file.")
        return cues
    }

    private fun isMetadataBlock(line: String) =
        line == "NOTE" || line.startsWith("NOTE ") || line.startsWith("NOTE\t") ||
            line == "STYLE" || line == "REGION"

    private fun parseTiming(line: String): Pair<Long, Long>? {
        val arrow = line.indexOf("-->")
        if (arrow < 0) return null
        val start = line.substring(0, arrow).trim()
        val endAndSettings = line.substring(arrow + 3).trim().split(Regex("\\s+"))
        if (endAndSettings.isEmpty() || endAndSettings.drop(1).any { ':' !in it }) return null
        val end = endAndSettings[0]
        val startMs = parseTimestamp(start) ?: return null
        val endMs = parseTimestamp(end) ?: return null
        return startMs to endMs
    }

    private fun parseTimestamp(input: String): Long? {
        val split = input.indexOfFirst { it == '.' || it == ',' }
        if (split < 0) return null
        val whole = input.substring(0, split)
        val fraction = input.substring(split + 1)
        if (fraction.length != 3 || !fraction.all { it in '0'..'9' }) return null
        val fields = whole.split(':')
        if (fields.size !in 2..3 || fields.any { it.length < 2 || !it.all { char -> char in '0'..'9' } }) return null
        if (fields[fields.lastIndex - 1].length != 2 || fields.last().length != 2) return null
        val hours = if (fields.size == 3) fields[0].toLongOrNull() ?: return null else 0L
        val minutes = fields[fields.lastIndex - 1].toLongOrNull() ?: return null
        val seconds = fields.last().toLongOrNull() ?: return null
        if (minutes >= 60 || seconds >= 60) return null
        val millis = fraction.toLongOrNull() ?: return null
        return try {
            Math.addExact(
                Math.addExact(
                    Math.addExact(Math.multiplyExact(hours, 3_600_000L), minutes * 60_000L),
                    seconds * 1_000L,
                ),
                millis,
            )
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun plainText(input: String): String {
        val output = StringBuilder()
        var index = 0
        while (index < input.length) {
            if (input[index] == '<') {
                val end = input.indexOf('>', index + 1)
                if (end >= 0) {
                    val tag = input.substring(index + 1, end)
                    val name = tag.trimStart('/').substringBefore(' ').substringBefore('.').substringBefore('\t').removeSuffix("/")
                    if (name in recognizedTags || parseTimestamp(tag) != null) {
                        if (name == "br") output.append('\n')
                        index = end + 1
                        continue
                    }
                }
            }
            if (input[index] == '&') {
                val end = input.indexOf(';', index + 1)
                if (end > index && end - index - 1 <= 12) {
                    val entity = input.substring(index + 1, end)
                    val decoded = decodeEntity(entity)
                    if (decoded != null) {
                        output.appendCodePoint(decoded)
                        index = end + 1
                        continue
                    }
                }
            }
            val codePoint = input.codePointAt(index)
            output.appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
        return output.toString().trim()
    }

    private fun decodeEntity(entity: String): Int? = when (entity) {
        "amp" -> '&'.code
        "lt" -> '<'.code
        "gt" -> '>'.code
        "quot" -> '"'.code
        "apos", "#39" -> '\''.code
        "nbsp" -> ' '.code
        else -> {
            val numeric = entity.removePrefix("#x").removePrefix("#X")
            val codePoint = when {
                entity.startsWith("#x", ignoreCase = true) -> numeric.toIntOrNull(16)
                entity.startsWith('#') -> entity.drop(1).toIntOrNull()
                else -> null
            }
            codePoint?.takeIf {
                Character.isValidCodePoint(it) && it !in 0xD800..0xDFFF
            }
        }
    }
}
