package dev.pivocut.android.ui

import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.storage.ProjectRecord
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class CaptionSrtDeviceTest {
    @Test fun prepareIsolatedCaptionExportFixture() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captionExportFixture") == "seed")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("Android SDK"))
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val id = "caption-export-fixture"
        check(app.repository.getProject(id) == null) { "Caption fixture already exists. Inspect it before another seed." }
        val file = File(app.filesDir, "exports/Hooky/$id.mp4")
        check(!file.exists())
        file.parentFile!!.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open("source.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val cues = listOf(CaptionCueUi(1_000, 2_000, "Corrected café 😊"),
            CaptionCueUi(3_500, 6_000, "Keep the gap.\n你好"))
        val hook = HookSuggestion("srt-clip", "Caption export check", "", 1_250, 5_125, cues)
        app.repository.saveProject(ProjectRecord(id = id, name = "SRT export check", durationMs = 8_000,
            sourceUri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file).toString(),
            sourceWidth = 640, sourceHeight = 360, hooksJson = encodeSuggestions(listOf(hook)), hooksKey = "manual",
            sourceCaptionsJson = encodeCues(cues)))
    }
}
