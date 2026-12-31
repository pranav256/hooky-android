package dev.pivocut.android.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ProjectRecord::class, JobRecord::class],
    version = 5,
    exportSchema = false,
)
abstract class PivocutDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun jobDao(): JobDao

    companion object {
        @Volatile
        private var instance: PivocutDatabase? = null

        internal fun databaseBuilder(context: Context, name: String) =
            Room.databaseBuilder(context.applicationContext, PivocutDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

        fun getInstance(context: Context): PivocutDatabase =
            instance ?: synchronized(this) {
                instance ?: databaseBuilder(context, "hooky.db").build().also { instance = it }
            }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE projects ADD COLUMN sourceMimeType TEXT NOT NULL DEFAULT 'video/mp4'")
                database.execSQL("ALTER TABLE projects ADD COLUMN sourceWidth INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE projects ADD COLUMN sourceHeight INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE projects ADD COLUMN sourceSizeBytes INTEGER")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE projects ADD COLUMN sourceKey TEXT")
                database.execSQL("ALTER TABLE projects ADD COLUMN captionKey TEXT")
                database.execSQL("ALTER TABLE projects ADD COLUMN hooksKey TEXT")
                database.execSQL("ALTER TABLE jobs ADD COLUMN workId TEXT")
                database.execSQL("ALTER TABLE jobs ADD COLUMN verified INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE projects ADD COLUMN sourceCaptionsJson TEXT NOT NULL DEFAULT '[]'")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE jobs ADD COLUMN requestJson TEXT")
            }
        }
    }
}
