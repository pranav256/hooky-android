package dev.pivocut.android.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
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
import org.junit.Assert.assertEquals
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

    @Test fun pausedCaptionEditsKeepPreviewReady() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("caption-preview-", ".mp4", context.cacheDir)
        try {
            instrumentation.context.assets.open("source.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val source = ImportedSource("captions", "Caption fixture", Uri.fromFile(file), 8000, 640, 360, file.length())
            val clip = mutableStateOf(HookSuggestion("captions", "Clip", "", 301, 1000))
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    activity.setContent {
                        PivocutTheme("dark") {
                            Box(Modifier.size(320.dp, 360.dp)) {
                                ClipPreview(source, clip.value, "auto", "default", Modifier.size(320.dp, 360.dp),
                                    seekPositionMs = 0L)
                            }
                        }
                    }
                }
                suspend fun awaitReady(stage: String) {
                    var ready = false
                    var status = "PlayerView not attached"
                    repeat(100) {
                        screen.onActivity { activity ->
                            activity.window.decorView.playerView()?.player?.let { player ->
                                status = "state=${player.playbackState}, error=${player.playerError?.errorCodeName}, position=${player.currentPosition}"
                                ready = player.playbackState == Player.STATE_READY && player.playerError == null
                                assertTrue("$stage should stay paused", !player.playWhenReady)
                            }
                        }
                        if (ready) return
                        delay(50)
                    }
                    assertTrue("$stage did not finish loading: $status", ready)
                }
                fun previewFrame(): Bitmap {
                    val bounds = Rect()
                    screen.onActivity { activity ->
                        assertTrue(activity.window.decorView.playerView()!!.getGlobalVisibleRect(bounds))
                    }
                    val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    return Bitmap.createBitmap(screenshot, bounds.left, bounds.top, bounds.width(), bounds.height())
                        .also { screenshot.recycle() }
                }
                awaitReady("Initial preview")
                delay(500)
                var previousFrame = previewFrame()
                try {
                    for (text in listOf("New caption", "FIXTURE-CHECK", "New caption", "FIXTURE-CHECK")) {
                        screen.onActivity {
                            clip.value = clip.value.copy(captions = listOf(CaptionCueUi(301, 1000, text)))
                        }
                        delay(500)
                        awaitReady("Paused edit '$text'")
                        val updatedFrame = previewFrame()
                        val changed = !previousFrame.sameAs(updatedFrame)
                        previousFrame.recycle()
                        previousFrame = updatedFrame
                        assertTrue("Caption '$text' did not redraw the paused video", changed)
                        screen.onActivity { activity ->
                            assertEquals("Caption edit moved the playhead", 0L,
                                activity.window.decorView.playerView()!!.player!!.currentPosition)
                        }
                    }
                } finally {
                    previousFrame.recycle()
                }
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
