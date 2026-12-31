package dev.pivocut.android.source

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.pivocut.android.PivocutApplication
import dev.pivocut.android.integration.sourceIdentity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePickerContractTest {
    @Test fun persistedAccessForSyntheticProject() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val id = args.getString("pickerFixture")
        org.junit.Assume.assumeNotNull(id)
        val app = ApplicationProvider.getApplicationContext<PivocutApplication>()
        val project = checkNotNull(app.repository.getProject(checkNotNull(id)))
        check(project.name == "Hooky-SAF-101" && project.sourceSizeBytes == 11234L)
        val resolver = app.contentResolver
        val uri = android.net.Uri.parse(project.sourceUri)
        val expected = InstrumentationRegistry.getInstrumentation().context.assets.open("source.mp4").use { it.readBytes() }
        check(resolver.openInputStream(uri)!!.use { it.readBytes() }.contentEquals(expected))
        fun retained() = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        check(retained())
        val identity = sourceIdentity(app, SourceImporter.importLocal(app, uri))
        if (args.getString("dropGrant") == "yes") {
            check(project.topic.isEmpty() && project.hooksJson == "[]")
            app.repository.updateProject(project.id) { it.copy(topic = "Keep this edit", cropX = 0.23f) }
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            check(!retained())
        } else {
            assertEquals(identity, project.sourceKey)
            assertEquals("Keep this edit", project.topic)
            assertEquals(0.23f, project.cropX)
        }
    }

    @Test
    fun pickerRequestsVideoMimeTypes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = ActivityResultContracts.OpenDocument().createIntent(context, arrayOf("video/*"))

        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertTrue(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.contains("video/*") == true)
        assertEquals("*/*", intent.type)
    }
}
