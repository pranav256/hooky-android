package dev.hooky.android.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UploadCheckpointStoreTest {
    @Test
    fun checkpointIsEncryptedAndInvalidatedWhenItsSourceChanges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = UploadCheckpointStore(context)
        val projectId = "checkpoint-project"
        val sourceUri = "content://media/video/long-source"
        val checkpoint = """{"uploadUrl":"https://upload.example/session/token","acknowledgedBytes":4096,"contentLength":8192,"mimeType":"video/mp4"}"""
        val preferences = context.getSharedPreferences("hooky_secrets", Context.MODE_PRIVATE)
        store.clear(projectId)

        store.write(projectId, sourceUri, 8192L, "video/mp4", checkpoint)

        assertEquals(checkpoint, store.read(projectId, sourceUri, 8192L, "video/mp4"))
        assertFalse(preferences.all.values.joinToString().contains("upload.example"))
        assertFalse(preferences.all.values.joinToString().contains(checkpoint))
        assertNull(store.read(projectId, sourceUri, 4096L, "video/mp4"))
        assertNull(store.read(projectId, sourceUri, 8192L, "video/mp4"))
        store.clear(projectId)
    }

    @Test
    fun checkpointCanBeClearedAfterUploadFinishes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = UploadCheckpointStore(context)
        val projectId = "checkpoint-clear"
        val sourceUri = "content://media/video/84"
        store.write(projectId, sourceUri, 1234L, "video/mp4", "{\"offset\":100}")

        store.clear(projectId)

        assertNull(store.read(projectId, sourceUri, 1234L, "video/mp4"))
    }
}
