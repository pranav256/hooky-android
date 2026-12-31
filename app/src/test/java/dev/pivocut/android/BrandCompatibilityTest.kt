package dev.pivocut.android

import android.content.Context
import androidx.work.WorkerParameters
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.media3.common.util.UnstableApi
class BrandCompatibilityTest {
    @Test fun persistedWorkersStillHavePublicWorkManagerConstructors() {
        for ((name, implementation) in listOf(
            "dev.hooky.android.integration.MakeClipsWorker" to dev.pivocut.android.integration.MakeClipsWorker::class.java,
            "dev.hooky.android.media.MediaExportWorker" to dev.pivocut.android.media.MediaExportWorker::class.java,
        )) {
            val legacy = Class.forName(name, false, javaClass.classLoader)
            assertEquals(implementation, legacy.superclass)
            assertEquals(legacy, legacy.getConstructor(Context::class.java, WorkerParameters::class.java).declaringClass)
        }
    }

    @Test fun installedComponentsDelegateToCurrentImplementation() {
        for ((name, implementation) in listOf(
            "dev.hooky.android.HookyApplication" to PivocutApplication::class.java,
            "dev.hooky.android.MainActivity" to MainActivity::class.java,
            "dev.hooky.android.media.ExportCancellationReceiver" to dev.pivocut.android.media.ExportCancellationReceiver::class.java,
        )) {
            val legacy = Class.forName(name, false, javaClass.classLoader)
            assertEquals(implementation, legacy.superclass)
            assertEquals(legacy, legacy.getConstructor().declaringClass)
        }
    }
}
