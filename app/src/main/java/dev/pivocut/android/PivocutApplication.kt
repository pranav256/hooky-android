package dev.pivocut.android

import android.app.Application
import dev.pivocut.android.storage.PivocutDatabase
import dev.pivocut.android.storage.PivocutRepository
import dev.pivocut.android.storage.JobRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

open class PivocutApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                JobRecovery.refresh(this@PivocutApplication, repository, checkHistory = false)
            } catch (_: android.database.sqlite.SQLiteException) {
                // Restoration retries when the user opens the project or Exports.
            }
        }
    }

    val repository: PivocutRepository by lazy {
        val database = PivocutDatabase.getInstance(this)
        PivocutRepository(database.projectDao(), database.jobDao())
    }
}
