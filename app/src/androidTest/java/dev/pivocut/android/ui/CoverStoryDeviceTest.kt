package dev.pivocut.android.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CoverStoryDeviceTest {
    @Test fun legacyAndEditedClipsRoundTripTogether() {
        val previous = decodeSuggestions("""[{"id":"first","title":"First","startMs":0,"endMs":1000}]""").single()
        assertNull(previous.cover)
        val clips = listOf(previous, previous.copy(id = "second", cover = CoverDesign("Second", CoverStyle.Script, .3f)))
        assertEquals(clips, decodeSuggestions(encodeSuggestions(clips)))
    }

    @Test fun eachStyleWritesADistinctPortraitPngFromTheFixture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val video = File.createTempFile("cover-source", ".mp4", context.cacheDir)
        val png = File.createTempFile("cover-result", ".png", context.cacheDir)
        try {
            instrumentation.context.assets.open("source.mp4").use { input -> video.outputStream().use { input.copyTo(it) } }
            val results = CoverStyle.entries.map { style ->
                val request = CoverRequest(Uri.fromFile(video).toString(), 500L, CoverDesign("A different angle", style, .4f), 1, 2)
                request.writePng(context, Uri.fromFile(png))
                val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(png.path, info)
                assertEquals("image/png", info.outMimeType)
                assertEquals(1080, info.outWidth)
                assertEquals(1920, info.outHeight)
                png.readBytes().contentHashCode()
            }
            assertEquals(3, results.distinct().size)
        } finally {
            video.delete()
            png.delete()
        }
    }
}
