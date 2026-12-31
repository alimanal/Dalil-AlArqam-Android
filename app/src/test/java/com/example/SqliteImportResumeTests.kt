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
                            insert.bindLong(1, id.toLong() * 10L)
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
            var checkpointKey: Long? = null
            var batches = 0

            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source,
                    tables = tables,
                    config = mapping,
                    batchSize = 10,
                    onBatchScannedRows = { checkpointRows = it },
                    onBatchSourceKey = { checkpointKey = it }
                ) { batch ->
                    firstPass += batch.map { it.rowNumber }
                    batches++
                    if (batches == 2) throw StopAfterCheckpoint()
                }
            } catch (_: StopAfterCheckpoint) {
                // Simulate interruption immediately after a committed batch checkpoint.
            }

            assertEquals(20L, checkpointRows)
            assertEquals(200L, checkpointKey)
            assertEquals((1..20).toList(), firstPass)

            val resumedRows = mutableListOf<Int>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source,
                tables = tables,
                config = mapping,
                batchSize = 10,
                startAfterSourceRows = checkpointRows,
                startAfterSourceKey = checkpointKey
            ) { batch ->
                resumedRows += batch.map { it.rowNumber }
            }

            assertEquals((21..25).toList(), resumedRows)
            assertEquals((1..25).toList(), firstPass + resumedRows)
            assertTrue(firstPass.intersect(resumedRows.toSet()).isEmpty())

            // A checkpoint created by an older app version has a row offset but no source cursor.
            // It must continue through the OFFSET compatibility path rather than restarting at row 1.
            val legacyResumedRows = mutableListOf<Int>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source,
                tables = tables,
                config = mapping,
                batchSize = 10,
                startAfterSourceRows = 20,
                startAfterSourceKey = null
            ) { batch ->
                legacyResumedRows += batch.map { it.rowNumber }
            }
            assertEquals((21..25).toList(), legacyResumedRows)
        } finally {
            directory.deleteRecursively()
        }
    }


    @Test
    fun keysetCheckpointAdvancesAcrossRowsWithoutUsableCandidates() = runBlocking {
        val directory = Files.createTempDirectory("daleel-keyset-empty-rows").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
                )
                db.execSQL(
                    "INSERT INTO contacts(id, name, phone) VALUES " +
                        "(10, 'A', '77010'), (20, '', ''), (30, 'B', '77030'), " +
                        "(40, 'C', ''), (50, 'D', '77050'), (60, 'E', '77060')"
                )
            }

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
            val first = mutableListOf<String>()
            var checkpointRows = 0L
            var checkpointKey: Long? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source,
                    tables = tables,
                    config = mapping,
                    batchSize = 2,
                    onBatchScannedRows = { checkpointRows = it },
                    onBatchSourceKey = { checkpointKey = it }
                ) { batch ->
                    first += batch.map { it.rawName }
                    throw StopAfterCheckpoint()
                }
            } catch (_: StopAfterCheckpoint) {
                // Stop after the first complete candidate batch.
            }

            // The empty source row between A and B must still advance the source cursor.
            assertEquals(3L, checkpointRows)
            assertEquals(30L, checkpointKey)
            assertEquals(listOf("A", "B"), first)

            val resumed = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source,
                tables = tables,
                config = mapping,
                batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceKey = checkpointKey
            ) { batch ->
                resumed += batch.map { it.rawName }
            }

            assertEquals(listOf("C", "D", "E"), resumed)
            assertEquals(listOf("A", "B", "C", "D", "E"), first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun withoutRowIdCompositePrimaryKeyResumeIsContinuous() = runBlocking {
        val directory = Files.createTempDirectory("daleel-without-rowid").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (id INTEGER NOT NULL, region TEXT NOT NULL, name TEXT NOT NULL, phone TEXT NOT NULL, PRIMARY KEY(region, id)) WITHOUT ROWID"
                )
                db.beginTransaction()
                try {
                    val insert = db.compileStatement(
                        "INSERT INTO contacts(id, region, name, phone) VALUES (?, ?, ?, ?)"
                    )
                    try {
                        for (id in 1..23) {
                            insert.clearBindings()
                            insert.bindLong(1, id.toLong())
                            insert.bindString(2, "YE")
                            insert.bindString(3, "Composite-" + id)
                            insert.bindString(4, "778" + id.toString().padStart(6, '0'))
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
            val table = tables.single { it.name == "contacts" }
            assertTrue(!table.supportsRowId)
            val mapping = com.example.domain.importer.SqliteMappingConfig(
                joinMode = com.example.domain.importer.SqliteJoinMode.SINGLE_TABLE,
                namesTable = "contacts",
                nameColumn = "name",
                phonesTable = "contacts",
                phoneColumns = listOf("phone")
            )
            val first = mutableListOf<String>()
            var checkpoint = 0L
            var batchCount = 0
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 10,
                    onBatchScannedRows = { checkpoint = it }
                ) { batch ->
                    first += batch.map { it.rawName }
                    batchCount++
                    if (batchCount == 2) throw StopAfterCheckpoint()
                }
            } catch (_: StopAfterCheckpoint) {
                // Simulated process interruption after the second persisted-sized batch.
            }
            assertEquals(20L, checkpoint)
            val resumed = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 10,
                startAfterSourceRows = checkpoint
            ) { batch -> resumed += batch.map { it.rawName } }

            assertEquals((1..20).map { "Composite-" + it }, first)
            assertEquals((21..23).map { "Composite-" + it }, resumed)
            assertEquals((1..23).map { "Composite-" + it }, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun oneToManyJoinResumeDoesNotSkipOrDuplicateJoinedRows() = runBlocking {
        val directory = Files.createTempDirectory("daleel-one-to-many").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("PRAGMA foreign_keys = ON")
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE phones (id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL, phone TEXT NOT NULL, FOREIGN KEY(person_id) REFERENCES people(id))")
                db.beginTransaction()
                try {
                    val person = db.compileStatement("INSERT INTO people(id, name) VALUES (?, ?)")
                    val phone = db.compileStatement("INSERT INTO phones(id, person_id, phone) VALUES (?, ?, ?)")
                    try {
                        for (id in 1..5) {
                            person.clearBindings()
                            person.bindLong(1, id.toLong())
                            person.bindString(2, "Person-" + id)
                            person.executeInsert()
                        }
                        var phoneId = 1
                        for (personId in 1..5) {
                            for (n in 1..5) {
                                phone.clearBindings()
                                phone.bindLong(1, phoneId.toLong())
                                phone.bindLong(2, personId.toLong())
                                phone.bindString(3, "779" + phoneId.toString().padStart(6, '0'))
                                phone.executeInsert()
                                phoneId++
                            }
                        }
                    } finally {
                        person.close()
                        phone.close()
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = com.example.domain.importer.SqliteMappingConfig(
                joinMode = com.example.domain.importer.SqliteJoinMode.ONE_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "person_id"
            )
            val first = mutableListOf<String>()
            var checkpoint = 0L
            var batchCount = 0
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 10,
                    onBatchScannedRows = { checkpoint = it }
                ) { batch ->
                    first += batch.map { it.rawPhone }
                    batchCount++
                    if (batchCount == 2) throw StopAfterCheckpoint()
                }
            } catch (_: StopAfterCheckpoint) {
                // Simulated interruption.
            }
            assertEquals(20L, checkpoint)
            val resumed = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 10,
                startAfterSourceRows = checkpoint
            ) { batch -> resumed += batch.map { it.rawPhone } }

            val expected = (1..25).map { "779" + it.toString().padStart(6, '0') }
            assertEquals(expected.take(20), first)
            assertEquals(expected.drop(20), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun manyToManyJoinResumePreservesBridgeAssociationsAndNameOnlyRows() = runBlocking {
        val directory = Files.createTempDirectory("daleel-many-to-many").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE phones (id INTEGER PRIMARY KEY, phone TEXT NOT NULL)")
                db.execSQL("CREATE TABLE person_phones (id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL, phone_id INTEGER NOT NULL)")
                db.beginTransaction()
                try {
                    val person = db.compileStatement("INSERT INTO people(id, name) VALUES (?, ?)")
                    val phone = db.compileStatement("INSERT INTO phones(id, phone) VALUES (?, ?)")
                    val bridge = db.compileStatement("INSERT INTO person_phones(id, person_id, phone_id) VALUES (?, ?, ?)")
                    try {
                        for (id in 1..3) {
                            person.clearBindings()
                            person.bindLong(1, id.toLong())
                            person.bindString(2, "Person-" + id)
                            person.executeInsert()
                        }
                        for (id in 1..3) {
                            phone.clearBindings()
                            phone.bindLong(1, id.toLong())
                            phone.bindString(2, "770" + id.toString().padStart(6, '0'))
                            phone.executeInsert()
                        }
                        val links = listOf(1 to 1, 1 to 2, 2 to 2, 2 to 3)
                        links.forEachIndexed { index, pair ->
                            bridge.clearBindings()
                            bridge.bindLong(1, (index + 1).toLong())
                            bridge.bindLong(2, pair.first.toLong())
                            bridge.bindLong(3, pair.second.toLong())
                            bridge.executeInsert()
                        }
                    } finally {
                        person.close()
                        phone.close()
                        bridge.close()
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = com.example.domain.importer.SqliteMappingConfig(
                joinMode = com.example.domain.importer.SqliteJoinMode.MANY_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "id",
                bridgeTable = "person_phones",
                bridgeToNamesColumn = "person_id",
                bridgeToPhonesColumn = "phone_id"
            )
            val first = mutableListOf<String>()
            var checkpoint = 0L
            var batches = 0
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpoint = it }
                ) { batch ->
                    first += batch.map { it.rawPhone }
                    batches++
                    if (batches == 2) throw StopAfterCheckpoint()
                }
            } catch (_: StopAfterCheckpoint) {
                // Simulated interruption after two committed-sized batches.
            }
            assertEquals(4L, checkpoint)
            assertEquals(listOf("770000001", "770000002", "770000002", "770000003"), first)

            val resumed = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpoint
            ) { batch -> resumed += batch.map { it.rawPhone } }

            assertEquals(listOf(""), resumed)
            assertEquals(
                listOf("770000001", "770000002", "770000002", "770000003", ""),
                first + resumed
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun boundedExternalPreviewStopsAtTwoHundredRowsAndUsesFastRowIdEstimate() = runBlocking {
        val directory = Files.createTempDirectory("daleel-sqlite-fast-preview").toFile()
        try {
            val source = File(directory, "large-source.db")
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
                        for (id in 1..10_000) {
                            insert.clearBindings()
                            insert.bindLong(1, id.toLong())
                            insert.bindString(2, "Name-$id")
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
            val mapping = com.example.domain.importer.SqliteMappingConfig(
                joinMode = com.example.domain.importer.SqliteJoinMode.SINGLE_TABLE,
                namesTable = "contacts",
                nameColumn = "name",
                phoneColumns = listOf("phone")
            )
            assertEquals(10_000L, SqliteDbImporter.estimateSourceRows(source, tables, mapping))

            var scannedRows = 0L
            val previewCandidates = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source,
                tables = tables,
                config = mapping,
                batchSize = 100,
                maxSourceRows = 200,
                onRowsScanned = { scannedRows = it }
            ) { batch ->
                previewCandidates += batch.map { it.rawPhone }
            }

            assertEquals("Preview must not walk all ten thousand source rows.", 200L, scannedRows)
            assertEquals(200, previewCandidates.size)
            assertEquals("777000001", previewCandidates.first())
            assertEquals("777000200", previewCandidates.last())
        } finally {
            directory.deleteRecursively()
        }
    }

}
