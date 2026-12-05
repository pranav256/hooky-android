package dev.hooky.android.source

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePickerContractTest {
    @Test
    fun pickerRequestsVideoMimeTypes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = ActivityResultContracts.OpenDocument().createIntent(context, arrayOf("video/*"))

        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertTrue(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.contains("video/*") == true)
        assertEquals("*/*", intent.type)
    }
}
