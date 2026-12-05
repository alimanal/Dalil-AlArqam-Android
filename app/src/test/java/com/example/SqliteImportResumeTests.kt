package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteDbImporter
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteImportResumeTests {

    private class StopAfterCheckpoint : RuntimeException()

    @Test
    fun singleTableResumeDoesNotSkipOrDuplicateSourceRows() = runBlocking {
        val directory = Files.createTempDirectory("daleel-resume-test").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
                )
                db.beginTransaction()
                try {
                    val insert = db.compileStatement(
                        "INSERT INTO contacts(id, name, phone) VALUES (?, ?, ?)"
                    )
                    try {
                        for (id in 1..25) {
                            insert.clearBindings()
                            insert.bindLong(1, id.toLong())
                            insert.bindString(2, "Name-" + id)
                            insert.bindString(3, "777" + id.toString().padStart(6, '0'))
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

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
            val firstPass = mutableListOf<Int>()
            var checkpointRows = 0L
            var batches = 0

            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source,
                    tables = tables,
                    config = mapping,
                    batchSize = 10,
                    onBatchScannedRows = { checkpointRows = it }
                ) { batch ->
                    firstPass += batch.map { it.rowNumber }
                    batches++
                    if (batches == 2) throw StopAfterCheckpoint()
                }
            } catch (_: StopAfterCheckpoint) {
                // Simulate interruption immediately after a committed batch checkpoint.
            }

            assertEquals(20L, checkpointRows)
            assertEquals((1..20).toList(), firstPass)

            val resumedRows = mutableListOf<Int>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source,
                tables = tables,
                config = mapping,
                batchSize = 10,
                startAfterSourceRows = checkpointRows
            ) { batch ->
                resumedRows += batch.map { it.rowNumber }
            }

            assertEquals((21..25).toList(), resumedRows)
            assertEquals((1..25).toList(), firstPass + resumedRows)
            assertTrue(firstPass.intersect(resumedRows.toSet()).isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }
}
