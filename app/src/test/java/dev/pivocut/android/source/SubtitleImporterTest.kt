package dev.pivocut.android.source

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SubtitleImporterTest {
    @Test
    fun preservesUtf8AndBomForSubtitleParsing() {
        val text = "\uFEFFWEBVTT\n\n00:01.000 --> 00:02.000\nनमस्ते 😀\n"
        assertEquals(text, readSubtitleText(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))))
    }

    @Test
    fun rejectsInvalidUtf8InsteadOfReplacingCharacters() {
        assertThrows(SubtitleImportException::class.java) {
            readSubtitleText(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28)))
        }
    }

    @Test
    fun boundsUnknownLengthStreamsBeforeParsing() {
        var remaining = SubtitleImporter.MAX_BYTES + 1
        val input = object : InputStream() {
            override fun read(): Int = if (remaining-- > 0) 32 else -1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0) return -1
                val count = minOf(remaining, length)
                buffer.fill(32, offset, offset + count)
                remaining -= count
                return count
            }
        }
        assertThrows(SubtitleImportException::class.java) { readSubtitleText(input) }
    }

    @Test
    fun keepsReadFailuresAndCancellationVisibleToTheCaller() {
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("unavailable")
        }
        assertThrows(IOException::class.java) { readSubtitleText(failing) }
        assertThrows(IllegalStateException::class.java) {
            readSubtitleText(ByteArrayInputStream(byteArrayOf(32))) { error("cancelled") }
        }
    }
}
