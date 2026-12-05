package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteMappingConfig
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteImportJoinEdgeCaseTests {

    private class StopAfterBatch : RuntimeException()

    @Test
    fun withoutRowIdCompositePrimaryKeyResumesUsingTypedKeyValues() = runBlocking {
        val directory = Files.createTempDirectory("daleel-without-rowid-keyset").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (" +
                        "region TEXT NOT NULL, local_id INTEGER NOT NULL, " +
                        "name TEXT NOT NULL, phone TEXT NOT NULL, " +
                        "PRIMARY KEY(region, local_id)) WITHOUT ROWID"
                )
                db.execSQL(
                    "INSERT INTO contacts VALUES " +
                        "('A''North', 1, 'A1', '77001'), " +
                        "('A''North', 2, 'A2', '77002'), " +
                        "('A''North', 3, 'A3', '77003'), " +
                        "('B', 1, 'B1', '77101'), " +
                        "('B', 2, 'B2', '77102')"
                )
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val table = tables.single { it.name == "contacts" }
            assertEquals(false, table.supportsRowId)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.SINGLE_TABLE,
                namesTable = "contacts",
                nameColumn = "name",
                phoneColumns = listOf("phone")
            )
            val first = mutableListOf<Pair<String, String>>()
            var checkpointRows = 0L
            var checkpointToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpointRows = it },
                    onBatchSourceCursorToken = { checkpointToken = it }
                ) { batch ->
                    first += batch.map { it.rawName to it.rawPhone }
                    throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Stop after the first two source rows.
            }
            assertEquals(2L, checkpointRows)
            assertEquals(
                listOf("CAST(X'41274e6f727468' AS TEXT)", "2"),
                com.example.domain.importer.SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                    checkpointToken, 2
                )
            )
            assertEquals(listOf("A1" to "77001", "A2" to "77002"), first)

            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceCursorToken = checkpointToken
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf(
                "A1" to "77001", "A2" to "77002", "A3" to "77003",
                "B1" to "77101", "B2" to "77102"
            )
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun withoutRowIdOneToManyResumesWithCompositeParentAndChildKeys() = runBlocking {
        val directory = Files.createTempDirectory("daleel-without-rowid-one-to-many").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE people (" +
                        "region TEXT NOT NULL, person_id INTEGER NOT NULL, name TEXT NOT NULL, " +
                        "PRIMARY KEY(region, person_id)) WITHOUT ROWID"
                )
                db.execSQL(
                    "CREATE TABLE phones (" +
                        "person_id INTEGER NOT NULL, phone_code TEXT NOT NULL, phone TEXT NOT NULL, " +
                        "PRIMARY KEY(person_id, phone_code)) WITHOUT ROWID"
                )
                db.execSQL(
                    "INSERT INTO people VALUES " +
                        "('A', 1, 'A'), ('B', 1, 'B'), ('C', 2, 'C'), ('D', 3, 'D')"
                )
                db.execSQL(
                    "INSERT INTO phones VALUES " +
                        "(1, '01', '77201'), (1, '02', '77202'), (2, '01', '77203')"
                )
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.ONE_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "person_id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "person_id"
            )
            val first = mutableListOf<Pair<String, String>>()
            var checkpointRows = 0L
            var checkpointToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpointRows = it },
                    onBatchSourceCursorToken = { checkpointToken = it }
                ) { batch ->
                    first += batch.map { it.rawName to it.rawPhone }
                    throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Stop after both phone rows for the first parent.
            }
            assertEquals(2L, checkpointRows)
            assertEquals(
                listOf(
                    "CAST(X'41' AS TEXT)", "1", "1", "1", "CAST(X'3032' AS TEXT)"
                ),
                com.example.domain.importer.SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                    checkpointToken, 5
                )
            )
            assertEquals(listOf("A" to "77201", "A" to "77202"), first)

            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceCursorToken = checkpointToken
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf(
                "A" to "77201", "A" to "77202",
                "B" to "77201", "B" to "77202",
                "C" to "77203", "D" to ""
            )
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun oneToManyKeepsNameWhenParentHasNoPhoneRows() = runBlocking {
        val directory = Files.createTempDirectory("daleel-one-to-many-orphan").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE phones (id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("INSERT INTO people VALUES (1, 'A'), (2, 'B'), (3, 'C')")
                db.execSQL("INSERT INTO phones VALUES (1, 1, '77001'), (2, 1, '77002'), (3, 3, '77003')")
            }

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.ONE_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "person_id"
            )
            val actual = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2
            ) { batch -> actual += batch.map { it.rawName to it.rawPhone } }

            assertEquals(
                listOf("A" to "77001", "A" to "77002", "B" to "", "C" to "77003"),
                actual
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun oneToManyRowIdKeysetResumeDoesNotSkipDuplicateParentPhonesOrNullChild() = runBlocking {
        val directory = Files.createTempDirectory("daleel-one-to-many-keyset").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE phones (id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("INSERT INTO people VALUES (10, 'A'), (20, 'B'), (30, 'C')")
                db.execSQL("INSERT INTO phones VALUES (100, 10, '77001'), (110, 10, '77002'), (120, 30, '77003')")
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.ONE_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "person_id"
            )
            val first = mutableListOf<Pair<String, String>>()
            var checkpointRows = 0L
            var checkpointToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpointRows = it },
                    onBatchSourceCursorToken = { checkpointToken = it }
                ) { batch ->
                    first += batch.map { it.rawName to it.rawPhone }
                    throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Stop after a fully emitted source batch.
            }
            assertEquals(2L, checkpointRows)
            assertEquals(listOf(10L, 110L), com.example.domain.importer.SqliteRowIdCursorToken.decode(checkpointToken))
            assertEquals(listOf("A" to "77001", "A" to "77002"), first)

            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceCursorToken = checkpointToken
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf("A" to "77001", "A" to "77002", "B" to "", "C" to "77003")
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun manyToManyRowIdKeysetResumeKeepsDuplicateParentsAndNullExtendedRows() = runBlocking {
        val directory = Files.createTempDirectory("daleel-many-to-many-keyset").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE phones (id INTEGER PRIMARY KEY, phone TEXT NOT NULL)")
                db.execSQL("CREATE TABLE links (person_id INTEGER NOT NULL, phone_id INTEGER NOT NULL)")
                db.execSQL("INSERT INTO people VALUES (1, 'A'), (2, 'B'), (3, 'C'), (4, 'D'), (5, 'E')")
                db.execSQL("INSERT INTO phones VALUES (1, '77201'), (2, '77202'), (3, '77203')")
                db.execSQL("INSERT INTO links VALUES (1, 1), (1, 2), (2, 999), (3, 3)")
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.MANY_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "id",
                bridgeTable = "links",
                bridgeToNamesColumn = "person_id",
                bridgeToPhonesColumn = "phone_id"
            )
            val first = mutableListOf<Pair<String, String>>()
            var checkpointRows = 0L
            var checkpointToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpointRows = it },
                    onBatchSourceCursorToken = { checkpointToken = it }
                ) { batch ->
                    first += batch.map { it.rawName to it.rawPhone }
                    throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Stop after the first committed-sized batch.
            }
            assertEquals(2L, checkpointRows)
            assertEquals(
                listOf(1L, 2L, 2L),
                com.example.domain.importer.SqliteRowIdCursorToken.decode(checkpointToken)
            )
            assertEquals(listOf("A" to "77201", "A" to "77202"), first)

            val resumedThroughNullPhone = mutableListOf<Pair<String, String>>()
            var nullPhoneCheckpointRows = 0L
            var nullPhoneCheckpointToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 1,
                    startAfterSourceRows = checkpointRows,
                    startAfterSourceCursorToken = checkpointToken,
                    onBatchScannedRows = { nullPhoneCheckpointRows = it },
                    onBatchSourceCursorToken = { nullPhoneCheckpointToken = it }
                ) { batch ->
                    resumedThroughNullPhone += batch.map { it.rawName to it.rawPhone }
                    if (batch.any { it.rawName == "B" }) throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Capture the row whose bridge exists but whose phone join is NULL.
            }
            assertEquals(listOf("B" to ""), resumedThroughNullPhone)
            assertEquals(3L, nullPhoneCheckpointRows)
            assertEquals(
                listOf(2L, 3L, null),
                com.example.domain.importer.SqliteRowIdCursorToken.decode(nullPhoneCheckpointToken)
            )

            val resumedAfterNullPhone = mutableListOf<Pair<String, String>>()
            var nullBridgeCheckpointRows = 0L
            var nullBridgeCheckpointToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    startAfterSourceRows = nullPhoneCheckpointRows,
                    startAfterSourceCursorToken = nullPhoneCheckpointToken,
                    onBatchScannedRows = { nullBridgeCheckpointRows = it },
                    onBatchSourceCursorToken = { nullBridgeCheckpointToken = it }
                ) { batch ->
                    resumedAfterNullPhone += batch.map { it.rawName to it.rawPhone }
                    if (batch.any { it.rawName == "D" }) throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Capture the NULL-extended bridge row before resuming to the next parent.
            }
            assertEquals(listOf("C" to "77203", "D" to ""), resumedAfterNullPhone)
            assertEquals(5L, nullBridgeCheckpointRows)
            assertEquals(
                listOf(4L, null, null),
                com.example.domain.importer.SqliteRowIdCursorToken.decode(nullBridgeCheckpointToken)
            )

            val resumedAfterNullBridge = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = nullBridgeCheckpointRows,
                startAfterSourceCursorToken = nullBridgeCheckpointToken
            ) { batch -> resumedAfterNullBridge += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf(
                "A" to "77201", "A" to "77202", "B" to "", "C" to "77203", "D" to "", "E" to ""
            )
            assertEquals(expected.drop(5), resumedAfterNullBridge)
            assertEquals(
                expected,
                first + resumedThroughNullPhone + resumedAfterNullPhone + resumedAfterNullBridge
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun manyToManyResumeKeepsBridgeRowsAndUnmatchedNames() = runBlocking {
        val directory = Files.createTempDirectory("daleel-many-to-many-resume").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE phones (id INTEGER PRIMARY KEY, phone TEXT NOT NULL)")
                db.execSQL("CREATE TABLE links (person_id INTEGER NOT NULL, phone_id INTEGER NOT NULL, PRIMARY KEY(person_id, phone_id)) WITHOUT ROWID")
                db.execSQL("INSERT INTO people VALUES (1, 'A'), (2, 'B'), (3, 'C')")
                db.execSQL("INSERT INTO phones VALUES (1, '77101'), (2, '77102'), (3, '77103')")
                db.execSQL("INSERT INTO links VALUES (1, 1), (1, 2), (3, 3)")
            }

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.MANY_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "id",
                bridgeTable = "links",
                bridgeToNamesColumn = "person_id",
                bridgeToPhonesColumn = "phone_id"
            )
            val first = mutableListOf<Pair<String, String>>()
            var checkpoint = 0L
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpoint = it }
                ) { batch ->
                    first += batch.map { it.rawName to it.rawPhone }
                    throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Simulate interruption after the first committed-sized batch.
            }

            assertEquals(2L, checkpoint)
            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpoint
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf("A" to "77101", "A" to "77102", "B" to "", "C" to "77103")
            assertEquals(expected.take(2), first)
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }
}
