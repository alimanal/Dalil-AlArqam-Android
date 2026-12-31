package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ExternalSqliteExplorerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalSqliteExplorerRepositoryTests {
    @Test
    fun discoversTablesIndexesAndForeignKeysAndLoadsRelatedRecordsReadOnly() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "external-explorer-test").apply { mkdirs() }
        val sourceFile = File(directory, "relational.db")
        sourceFile.delete()
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("CREATE TABLE people(person_id INTEGER PRIMARY KEY, display_name TEXT NOT NULL)")
            db.execSQL("CREATE INDEX idx_people_display_name ON people(display_name)")
            db.execSQL(
                "CREATE TABLE phone_records(phone_id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL, phone TEXT NOT NULL, " +
                    "FOREIGN KEY(person_id) REFERENCES people(person_id))"
            )
            db.execSQL("CREATE INDEX idx_phone_records_person ON phone_records(person_id)")
            db.execSQL("INSERT INTO people(person_id, display_name) VALUES(1, 'Ali')")
            db.execSQL("INSERT INTO people(person_id, display_name) VALUES(2, 'Ahmed')")
            db.execSQL("INSERT INTO phone_records(phone_id, person_id, phone) VALUES(10, 1, '777111111')")
            db.execSQL("INSERT INTO phone_records(phone_id, person_id, phone) VALUES(11, 1, '777222222')")
            db.execSQL("INSERT INTO phone_records(phone_id, person_id, phone) VALUES(12, 2, '777333333')")
            db.execSQL("CREATE TABLE events(event_id INTEGER PRIMARY KEY, event_value TEXT NOT NULL)")
            db.beginTransaction()
            try {
                val insert = db.compileStatement("INSERT INTO events(event_value) VALUES(?)")
                try {
                    for (index in 1..250) {
                        insert.clearBindings()
                        insert.bindString(1, "event-$index")
                        insert.executeInsert()
                    }
                } finally {
                    insert.close()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        val sourceHashBefore = sha256(sourceFile)
        val source = ExternalSqliteSourceEntity(
            displayName = sourceFile.name,
            filePath = sourceFile.absolutePath,
            contentHash = sourceHashBefore,
            fileSizeBytes = sourceFile.length(),
            tableName = "people",
            nameColumn = "display_name",
            phoneColumn = "phone"
        )

        val schema = ExternalSqliteExplorerRepository.inspect(source)
        assertTrue(schema.tables.map { it.name }.containsAll(listOf("people", "phone_records", "events")))
        val people = schema.tables.single { it.name == "people" }
        assertTrue(people.indexedColumns.contains("display_name"))
        assertNotNull(people.estimatedRows)
        assertTrue(schema.relationships.any {
            it.childTable == "phone_records" && it.childColumn == "person_id" &&
                it.parentTable == "people" && it.parentColumn == "person_id" && !it.inferred
        })

        val hits = ExternalSqliteExplorerRepository.searchIndexed(source, schema, "Ali")
        assertEquals(1, hits.size)
        assertEquals("people", hits.single().table)
        assertEquals("display_name", hits.single().column)

        val details = ExternalSqliteExplorerRepository.details(source, schema, "people", 1L)
        assertEquals("Ali", details.record.fields.toMap()["display_name"])
        val phones = details.related.single { it.table == "phone_records" }
        assertEquals(2, phones.records.size)
        assertTrue(phones.records.all { it.fields.toMap()["person_id"] == "1" })

        val first = ExternalSqliteExplorerRepository.firstPage(source, "events")
        assertEquals(100, first.rows.size)
        assertEquals(100L, first.nextRowId)
        assertTrue(first.hasMore)
        val second = ExternalSqliteExplorerRepository.nextPage(source, "events", first.nextRowId!!)
        assertEquals(100, second.rows.size)
        assertEquals(101L, second.rows.first().rowId)
        assertEquals(200L, second.nextRowId)
        val third = ExternalSqliteExplorerRepository.nextPage(source, "events", second.nextRowId!!)
        assertEquals(50, third.rows.size)
        assertFalse(third.hasMore)

        assertEquals(sourceHashBefore, sha256(sourceFile))
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
