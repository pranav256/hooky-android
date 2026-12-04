package dev.hooky.android

import android.app.Application
import dev.hooky.android.storage.HookyDatabase
import dev.hooky.android.storage.HookyRepository

class HookyApplication : Application() {
    val repository: HookyRepository by lazy {
        val database = HookyDatabase.getInstance(this)
        HookyRepository(database.projectDao(), database.jobDao())
    }
}
