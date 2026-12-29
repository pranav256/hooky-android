package dev.hooky.android

import android.app.Application
import dev.hooky.android.storage.HookyDatabase
import dev.hooky.android.storage.HookyRepository
import dev.hooky.android.storage.JobRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class HookyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                JobRecovery.refresh(this@HookyApplication, repository, checkHistory = false)
            } catch (_: android.database.sqlite.SQLiteException) {
                // Restoration retries when the user opens the project or Exports.
            }
        }
    }

    val repository: HookyRepository by lazy {
        val database = HookyDatabase.getInstance(this)
        HookyRepository(database.projectDao(), database.jobDao())
    }
}
