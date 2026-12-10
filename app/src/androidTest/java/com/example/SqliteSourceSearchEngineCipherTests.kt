package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.importer.SqliteSourceSearchEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Instrumentation coverage for the external SQLite contract:
 * source files remain immutable and searchable only through their original native indexes.
 * No auxiliary/sidecar database is created or populated.
 */
@RunWith(AndroidJUnit4::class)
class SqliteSourceSearchEngineCipherTests {
    private lateinit var context: Context
    private lateinit var room: DaleelDatabase

    @Before
    fun openDatabases() {
        System.loadLibrary("sqlcipher")
        context = InstrumentationRegistry.getInstrumentation().targetContext
        room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
    }

    @After
    fun closeDatabase() {
        if (::room.isInitialized) room.close()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun insertSource(file: File, name: String): Long =
        runBlocking {
            room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = name,
                    filePath = file.absolutePath,
                    contentHash = "$name-${System.nanoTime()}",
                    fileSizeBytes = file.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone"
                )
            )
        }

    @Test
    fun unindexedExternalSourceIsNotScannedOrCopiedIntoSidecars() = runBlocking {
        val root = File(context.cacheDir, "external-unindexed-native-only-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "source.sqlite")
        var sourceId = -1L
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT, phone TEXT)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES('جهة أولى', '777123456')")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES('جهة ثانية', '777654321')")
            }
            val originalSize = source.length()
            val originalHash = sha256(source)
            val originalIndexes = SqliteSourceSearchEngine.inspectIndexes(source, "contacts")
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            sourceId = insertSource(source, "مصدر بلا فهرس")

            var phoneRowsVisited = false
            var nameRowsVisited = false
            repository.phoneIndexRowObserver = { phoneRowsVisited = true }
            repository.nameIndexRowObserver = { nameRowsVisited = true }

            repository.prepareSource(sourceId)

            val prepared = room.externalSqliteSourceDao().getById(sourceId)!!
            assertEquals("INDEX_REQUIRED", prepared.indexingState)
            assertEquals("NO_NATIVE_INDEX", prepared.nameIndexState)
            assertEquals(0L, prepared.sourceRowCount)
            assertFalse(phoneRowsVisited)
            assertFalse(nameRowsVisited)
            assertFalse(File(root, "sqlite-source-index").exists())
            assertFalse(File(root, "sqlite-source-index-keys").exists())
            assertEquals(originalSize, source.length())
            assertEquals(originalHash, sha256(source))
            assertEquals(originalIndexes, SqliteSourceSearchEngine.inspectIndexes(source, "contacts"))
        } finally {
            if (sourceId > 0L) room.externalSqliteSourceDao().deleteById(sourceId)
            root.deleteRecursively()
        }
    }

    @Test
    fun callerLookupUsesOriginalPhoneIndexAndReturnsAllDistinctNames() = runBlocking {
        val root = File(context.cacheDir, "external-native-phone-lookup-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "source.sqlite")
        var sourceId = -1L
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.execSQL("CREATE INDEX idx_contacts_name ON contacts(name)")
                db.beginTransaction()
                try {
                    for (i in 1..620) {
                        db.execSQL(
                            "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                            arrayOf<Any>("اسم جهة متعارضة $i", "777123456")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val originalSize = source.length()
            val originalHash = sha256(source)
            val originalIndexes = SqliteSourceSearchEngine.inspectIndexes(source, "contacts")
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            sourceId = insertSource(source, "مصدر الأسماء المتعارضة")

            repository.prepareSource(sourceId)
            val prepared = room.externalSqliteSourceDao().getById(sourceId)!!
            assertEquals("READY", prepared.indexingState)
            assertEquals("NATIVE_READY", prepared.nameIndexState)

            val matches = repository.lookupEnabledExactPhone(listOf("777123456"))
            assertEquals(620, matches.size)
            assertEquals(620, matches.map { it.name }.distinct().size)
            assertTrue(matches.all { it.occurrences == 1L })
            assertFalse(File(root, "sqlite-source-index").exists())
            assertFalse(File(root, "sqlite-source-index-keys").exists())
            assertEquals(originalSize, source.length())
            assertEquals(originalHash, sha256(source))
            assertEquals(originalIndexes, SqliteSourceSearchEngine.inspectIndexes(source, "contacts"))
        } finally {
            if (sourceId > 0L) room.externalSqliteSourceDao().deleteById(sourceId)
            root.deleteRecursively()
        }
    }
}
