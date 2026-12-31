package dev.pivocut.android

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandUpgradeContractTest {
    @Test fun installedIdentityAndLegacyComponentsRemainAvailable() {
        val context = ApplicationProvider.getApplicationContext<PivocutApplication>()
        assertTrue(context.packageName in setOf("dev.hooky.android", "dev.hooky.android.studio"))
        val manager = context.packageManager
        assertEquals("Pivocut", manager.getApplicationLabel(context.applicationInfo).toString())
        manager.getActivityInfo(ComponentName(context, "dev.hooky.android.MainActivity"), 0)
        manager.getReceiverInfo(ComponentName(context, "dev.hooky.android.media.ExportCancellationReceiver"), 0)
    }

    @Test fun oldAndNewFileProviderRootsKeepTheirUriNamesAndReadAccess() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roots = listOf(
            Triple(context.filesDir, "exports/Hooky", "hooky_exports_fallback"),
            Triple(context.filesDir, "exports/Pivocut", "pivocut_exports_fallback"),
        ) + listOfNotNull(context.getExternalFilesDir(null)).flatMap { external -> listOf(
            Triple(external, "Movies/Hooky", "hooky_exports"),
            Triple(external, "Movies/Pivocut", "pivocut_exports"),
        ) }
        for ((directory, path, name) in roots) {
            val file = File(directory, "$path/brand-${UUID.randomUUID()}.mp4")
            file.parentFile!!.mkdirs()
            try {
                file.writeBytes(byteArrayOf(1, 2, 3))
                val oldOrNewUri = Uri.parse("content://${context.packageName}.fileprovider/$name/${file.name}")
                assertEquals(oldOrNewUri, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
                assertTrue(context.contentResolver.openInputStream(oldOrNewUri)!!.use { it.readBytes() }.contentEquals(byteArrayOf(1, 2, 3)))
            } finally {
                file.delete()
            }
        }
    }
}
