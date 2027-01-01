package dev.pivocut.android.ui

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.hooky.android.MainActivity
import dev.pivocut.android.source.ImportedSource
import dev.pivocut.android.storage.ProjectRecord
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class CompactPreviewDeviceTest {
    @Test fun compactEditorKeepsTheVideoVisibleAboveItsControls() {
        EditorPanel.entries.forEach { assertVideoVisible(it) }
    }

    private fun assertVideoVisible(panel: EditorPanel) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("compact-preview-", ".mp4", context.cacheDir)
        try {
            instrumentation.context.assets.open("source.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val source = ImportedSource("compact", "Preview fixture", Uri.fromFile(file), 8000, 640, 360, file.length())
            val project = ProjectRecord(name = source.title, sourceUri = source.localUri.toString(), durationMs = 8000)
            val clip = HookSuggestion("compact", "Clip", "", 500, 3500)
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    activity.setContent {
                        PivocutTheme("dark") {
                            Box(Modifier.size(320.dp, 360.dp)) {
                                ClipEditor(project, source, clip, panel, null, {}, { _, _ -> },
                                    { _, _ -> }, { _, _ -> }, {})
                            }
                        }
                    }
                }
                var videoHeight: Int? = null
                withTimeout(10_000) {
                    while (videoHeight == null) {
                        screen.onActivity { activity ->
                            videoHeight = activity.window.decorView.playerView()?.takeIf { it.isLaidOut }?.height
                        }
                        if (videoHeight == null) delay(50)
                    }
                }
                assertTrue("$panel video height was $videoHeight px on a compact editor",
                    videoHeight!! >= 48 * context.resources.displayMetrics.density)
            }
        } finally {
            file.delete()
        }
    }

    private fun View.playerView(): PlayerView? {
        if (this is PlayerView) return this
        if (this !is ViewGroup) return null
        return (0 until childCount).firstNotNullOfOrNull { getChildAt(it).playerView() }
    }
}
