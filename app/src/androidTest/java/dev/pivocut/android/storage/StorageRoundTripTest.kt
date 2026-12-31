package dev.pivocut.android.storage

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.security.KeyStore
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class StorageRoundTripTest {
    private lateinit var database: PivocutDatabase
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var secretContext: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "pivocut-test-${UUID.randomUUID()}.db"
        secretContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences("$databaseName.$name", mode)
        }
        database = PivocutDatabase.databaseBuilder(context, databaseName).build()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(databaseName)
        ApiKeyStore(secretContext).clear()
    }

    @Test fun fullDatabaseRollsBackBatchAndAllowsRetryAfterSpaceReturns() = runBlocking {
        // SQLite's page limit applies to one connection. Keep the fixture on a single writer.
        database.close()
        database = PivocutDatabase.databaseBuilder(context, databaseName)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE).build()
        val repo = PivocutRepository(database.projectDao(), database.jobDao())
        val project = ProjectRecord(name = "Limited storage", topic = "Keep this edit")
        repo.saveProject(project)
        val saved = JobRecord(projectId = project.id, kind = "export", status = "completed", verified = true,
            outputFilesJson = "[\"content://media/42\"]")
        val pending = JobRecord(projectId = project.id, kind = "export", requestJson = "{}")
        repo.saveBatch(listOf(saved, pending))
        val batch = listOf(pending.copy(status = "running"), pending.copy(id = "large", requestJson = "x".repeat(262144)))
        val db = database.openHelper.writableDatabase
        val limit = db.maximumSize
        check(db.setMaximumSize(db.pageSize) < 262144)
        try {
            repo.saveBatch(batch)
            error("Expected a full database")
        } catch (error: android.database.sqlite.SQLiteFullException) {
            assertTrue(error.isStorageFull())
        } finally { db.setMaximumSize(limit) }
        assertEquals(pending, repo.getJob(pending.id))
        assertNull(repo.getJob("large"))
        repo.saveBatch(batch)
        assertEquals(batch.last(), repo.getJob("large"))
        assertEquals(saved, repo.getJob(saved.id))
        assertEquals(project.topic, repo.getProject(project.id)?.topic)
    }

    @Test
    fun projectAndJobFieldsRoundTripAndUpsert() = runBlocking {
        val project = ProjectRecord(
            id = "project-1",
            name = "Morning clip",
            sourceUri = "content://media/video/42",
            sourcePath = "clips/input.mp4",
            sourceTitle = "input.mp4",
            durationMs = 12_345L,
            sourceMimeType = "video/mp4",
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceSizeBytes = 98_765L,
            topic = "coffee",
            framing = "portrait",
            cropX = 0.2f,
            cropY = 0.8f,
            captionStyle = "ember",
            hooksJson = "[{\"text\":\"A better morning\"}]",
            captionEditsJson = "[{\"startMs\":0,\"text\":\"Good morning\"}]",
            sourceCaptionsJson = "[{\"startMs\":100,\"endMs\":1200,\"text\":\"Saved subtitle\"}]",
        )
        val job = JobRecord(
            id = "job-1",
            projectId = project.id,
            kind = "export",
            status = "complete",
            progress = 1f,
            outputFilesJson = "[\"content://media/video/84\"]",
            requestJson = "{\"sourceUri\":\"content://media/video/42\",\"startMs\":1200,\"endMs\":4200}",
        )

        database.projectDao().upsert(project)
        database.jobDao().upsert(job)

        assertEquals(project, database.projectDao().get(project.id))
        assertEquals(job, database.jobDao().get(job.id))

        val updated = project.copy(name = "Edited clip", hooksJson = "[]")
        database.projectDao().upsert(updated)
        assertEquals(updated, database.projectDao().get(project.id))
        assertEquals("Editing a project must preserve its export jobs", job, database.jobDao().get(job.id))
    }

    @Test
    fun projectSourceMetadataSurvivesDatabaseReopen() = runBlocking {
        val project = ProjectRecord(
            id = "project-reopen",
            name = "Long source",
            sourceUri = "content://media/video/long",
            sourceTitle = "interview.mp4",
            durationMs = 2 * 60 * 60 * 1000L,
            sourceMimeType = "video/mp4",
            sourceWidth = 3840,
            sourceHeight = 2160,
            sourceSizeBytes = 7_000_000_000L,
            topic = "customer interviews",
            sourceCaptionsJson = "[{\"startMs\":0,\"endMs\":3000,\"text\":\"Original subtitle\"}]",
        )
        database.projectDao().upsert(project)
        database.close()

        database = PivocutDatabase.databaseBuilder(context, databaseName).build()
        assertEquals(project, database.projectDao().get(project.id))
        assertEquals("customer interviews", database.projectDao().get(project.id)?.topic)
    }

    @Test
    fun versionOneProjectsMigrateWithoutLosingExistingRows() = runBlocking {
        database.close()
        context.deleteDatabase(databaseName)
        val legacy = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(databaseName), null)
        try {
            legacy.execSQL("""CREATE TABLE projects (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sourceUri TEXT, sourcePath TEXT,
                sourceTitle TEXT, durationMs INTEGER NOT NULL, topic TEXT NOT NULL,
                framing TEXT NOT NULL, cropX REAL NOT NULL, cropY REAL NOT NULL,
                captionStyle TEXT NOT NULL, hooksJson TEXT NOT NULL, captionEditsJson TEXT NOT NULL,
                updatedAt INTEGER NOT NULL)""")
            legacy.execSQL("""CREATE TABLE jobs (
                id TEXT NOT NULL PRIMARY KEY, projectId TEXT NOT NULL, kind TEXT NOT NULL,
                status TEXT NOT NULL, progress REAL NOT NULL, message TEXT, outputFilesJson TEXT NOT NULL,
                createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                FOREIGN KEY(projectId) REFERENCES projects(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            legacy.execSQL("CREATE INDEX index_jobs_projectId ON jobs(projectId)")
            legacy.execSQL("INSERT INTO projects VALUES ('legacy','Legacy project','content://video/1',NULL,'old.mp4',7200000,'legacy topic','portrait',0.5,0.5,'default','[]','[]',1000)")
            legacy.version = 1
        } finally {
            legacy.close()
        }

        database = PivocutDatabase.databaseBuilder(context, databaseName).build()
        val migrated = database.projectDao().get("legacy")
        assertEquals("Legacy project", migrated?.name)
        assertEquals("content://video/1", migrated?.sourceUri)
        assertEquals("legacy topic", migrated?.topic)
        assertEquals("video/mp4", migrated?.sourceMimeType)
        assertEquals(0, migrated?.sourceWidth)
        assertEquals(0, migrated?.sourceHeight)
        assertNull(migrated?.sourceSizeBytes)
        assertEquals("[]", migrated?.sourceCaptionsJson)
    }

    @Test
    fun exportJobStateAndProgressSurviveUpdates() = runBlocking {
        val project = ProjectRecord(id = "project-job", name = "State test")
        database.projectDao().upsert(project)
        val repository = PivocutRepository(database.projectDao(), database.jobDao())
        val queued = JobRecord(id = "export-state", projectId = project.id, kind = "export")
        repository.saveJob(queued)
        repository.saveJob(queued.copy(status = "running", progress = 0.45f, message = "Exporting"))
        repository.saveJob(queued.copy(status = "failed", progress = 0.45f, message = "Encoder failed"))
        repository.saveJob(queued.copy(status = "queued", progress = 0f, message = "Retry queued"))
        repository.saveJob(queued.copy(status = "completed", progress = 1f, outputFilesJson = "[\"content://exports/1\"]"))

        val saved = repository.getJob(queued.id)
        assertEquals("completed", saved?.status)
        assertEquals(1f, saved?.progress)
        assertEquals("[\"content://exports/1\"]", saved?.outputFilesJson)
    }

    @Test
    fun exportRetryRequestSurvivesDatabaseReopen() = runBlocking {
        val project = ProjectRecord(
            id = "project-retry",
            name = "Retry source",
            sourceUri = "content://media/video/retry",
            durationMs = 90_000,
        )
        val request = """{"sourceUri":"content://media/video/retry","startMs":12500,"endMs":27500,"framing":"center","cropX":0.3,"cropY":0.7,"captionStyle":"gold","captions":[{"startMs":0,"endMs":2500,"text":"Try again"}],"draft":false}"""
        val failed = JobRecord(
            id = "export-retry",
            projectId = project.id,
            kind = "export",
            status = "failed",
            message = "Encoder failed",
            requestJson = request,
        )
        database.projectDao().upsert(project)
        database.jobDao().upsert(failed)
        database.close()

        database = PivocutDatabase.databaseBuilder(context, databaseName).build()
        assertEquals(request, database.jobDao().get(failed.id)?.requestJson)
    }

    @Test
    fun versionTwoJobsMigrateWithEmptyRetryRequest() = migrateJob(2)

    @Test
    fun versionFourRetainsRetrySettingsAndManualEdits() = migrateJob(4)

    private fun migrateJob(version: Int) = runBlocking {
        database.close()
        context.deleteDatabase(databaseName)
        val legacy = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(databaseName), null)
        try {
            legacy.execSQL("""CREATE TABLE projects (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sourceUri TEXT, sourcePath TEXT,
                sourceTitle TEXT, durationMs INTEGER NOT NULL, sourceMimeType TEXT NOT NULL DEFAULT 'video/mp4',
                sourceWidth INTEGER NOT NULL DEFAULT 0, sourceHeight INTEGER NOT NULL DEFAULT 0, sourceSizeBytes INTEGER,
                topic TEXT NOT NULL, framing TEXT NOT NULL, cropX REAL NOT NULL, cropY REAL NOT NULL,
                captionStyle TEXT NOT NULL, hooksJson TEXT NOT NULL, captionEditsJson TEXT NOT NULL,
                updatedAt INTEGER NOT NULL)""")
            legacy.execSQL("""CREATE TABLE jobs (
                id TEXT NOT NULL PRIMARY KEY, projectId TEXT NOT NULL, kind TEXT NOT NULL,
                status TEXT NOT NULL, progress REAL NOT NULL, message TEXT, outputFilesJson TEXT NOT NULL,
                createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                FOREIGN KEY(projectId) REFERENCES projects(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            legacy.execSQL("CREATE INDEX index_jobs_projectId ON jobs(projectId)")
            legacy.execSQL("INSERT INTO projects VALUES ('v2-project','Existing export','content://video/2',NULL,'v2.mp4',90000,'video/mp4',1920,1080,1024,'','portrait',0.5,0.5,'default','[]','[]',1000)")
            legacy.execSQL("INSERT INTO jobs VALUES ('v2-job','v2-project','export','failed',0.4,'Encoder failed','[]',1000,1001)")
            if (version == 4) {
                legacy.execSQL("ALTER TABLE jobs ADD COLUMN requestJson TEXT")
                legacy.execSQL("ALTER TABLE projects ADD COLUMN sourceCaptionsJson TEXT NOT NULL DEFAULT '[]'")
                legacy.execSQL("UPDATE projects SET sourceCaptionsJson = '[1]', captionEditsJson = '[2]', cropX = 0.25")
                legacy.execSQL("UPDATE jobs SET requestJson = '{}'")
            }
            legacy.version = version
        } finally {
            legacy.close()
        }

        database = PivocutDatabase.databaseBuilder(context, databaseName).build()
        val migrated = database.jobDao().get("v2-job")
        assertEquals("failed", migrated?.status)
        assertEquals(if (version == 4) "{}" else null, migrated?.requestJson)
        assertNull(migrated?.workId)
        assertFalse(requireNotNull(migrated).verified)
        if (version == 4) {
            val project = requireNotNull(database.projectDao().get("v2-project"))
            assertEquals("[1]", project.sourceCaptionsJson)
            assertEquals("[2]", project.captionEditsJson)
            assertEquals(0.25f, project.cropX)
            assertNull(project.sourceKey)
        }
    }

    @Test
    fun deletingProjectCascadesToItsJobs() = runBlocking {
        val project = ProjectRecord(id = "project-delete", name = "Temporary")
        database.projectDao().upsert(project)
        database.jobDao().upsert(
            JobRecord(id = "job-delete", projectId = project.id, kind = "analysis"),
        )

        database.projectDao().delete(project.id)

        assertNull(database.jobDao().get("job-delete"))
    }

    @Test
    fun apiKeyIsEncryptedAndCanBeReplacedAndCleared() {
        val store = ApiKeyStore(secretContext)
        store.clear()
        store.set("secret-key-1")
        assertEquals("secret-key-1", store.get())
        val storedValues = secretContext.getSharedPreferences("hooky_secrets", Context.MODE_PRIVATE)
            .all.values.joinToString()
        assertFalse(storedValues.contains("secret-key-1"))
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(keyStore.getKey("hooky.api-key.v1", null) is SecretKey)

        store.set("secret-key-2")
        assertEquals("secret-key-2", store.get())

        store.clear()
        assertNull(store.get())
    }
}
