package dev.pivocut.android.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberCaptionExport(): (String) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val directory = File(context.cacheDir, "caption-exports")
    fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        val name = pending
        pending = null
        if (name != null) scope.launch {
            val snapshot = File(directory, name)
            try {
                if (uri == null) notice("Caption export cancelled. Your draft is unchanged.")
                else {
                    withContext(Dispatchers.IO) {
                        snapshot.inputStream().use { input ->
                            val output = context.contentResolver.openOutputStream(uri, "wt")
                                ?: error("The selected file cannot be opened.")
                            output.use { input.copyTo(it) }
                        }
                    }
                    notice("SRT captions saved with clip-relative timestamps.")
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { notice("Could not save captions. The selected file may be incomplete. Your draft is unchanged.") }
            finally { snapshot.delete() }
        } else if (uri != null) notice("The caption export is no longer available. Open the clip and try again.")
    }
    return { content ->
        if (pending == null && !preparing) {
            preparing = true
            scope.launch {
                val name = "${UUID.randomUUID()}.srt"
                val snapshot = File(directory, name)
                try {
                    withContext(Dispatchers.IO) {
                        directory.mkdirs()
                        directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
                        snapshot.writeText(content, Charsets.UTF_8)
                    }
                    pending = name
                    picker.launch("pivocut-captions.srt")
                } catch (error: CancellationException) { snapshot.delete(); throw error }
                catch (_: ActivityNotFoundException) {
                    pending = null
                    snapshot.delete()
                    notice("Android could not open a file picker.")
                } catch (_: Exception) {
                    pending = null
                    snapshot.delete()
                    notice("Could not prepare captions. Check storage space and try again.")
                } finally { preparing = false }
            }
        }
    }
}
