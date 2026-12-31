package dev.pivocut.android.media

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportPathsTest {
    @Test fun newExportsUsePivocutAndRecoveryRetainsBothLegacyRoots() {
        val movies = File("movies")
        val files = File("files")
        assertEquals(
            listOf(File(movies, "Pivocut"), File(movies, "Hooky"), File(files, "exports/Pivocut"), File(files, "exports/Hooky")),
            exportDirectories(movies, files),
        )
    }

    @Test fun unavailableExternalStorageUsesPrivateExportDirectory() {
        val files = File("files")
        assertEquals(listOf(File(files, "exports/Pivocut"), File(files, "exports/Hooky")), exportDirectories(null, files))
    }
}
