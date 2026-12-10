package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteMappingConfig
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
    fun withoutRowIdManyToManyResumesAcrossMissingPhoneAndMissingBridge() = runBlocking {
        val directory = Files.createTempDirectory("daleel-without-rowid-many-to-many").toFile()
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
                        "provider TEXT NOT NULL, phone_id INTEGER NOT NULL, phone TEXT NOT NULL, " +
                        "PRIMARY KEY(provider, phone_id)) WITHOUT ROWID"
                )
                db.execSQL(
                    "CREATE TABLE links (" +
                        "link_region TEXT NOT NULL, person_id INTEGER NOT NULL, " +
                        "provider TEXT NOT NULL, phone_id INTEGER NOT NULL, " +
                        "PRIMARY KEY(link_region, person_id, provider, phone_id)) WITHOUT ROWID"
                )
                db.execSQL(
                    "INSERT INTO people VALUES " +
                        "('A', 1, 'A'), ('B', 2, 'B'), ('C', 3, 'C'), " +
                        "('D', 4, 'D'), ('E', 5, 'E')"
                )
                db.execSQL(
                    "INSERT INTO phones VALUES " +
                        "('P', 1, '77301'), ('P', 2, '77302'), ('P', 3, '77303')"
                )
                db.execSQL(
                    "INSERT INTO links VALUES " +
                        "('L', 1, 'P', 1), ('L', 1, 'P', 2), " +
                        "('L', 2, 'P', 999), ('L', 3, 'P', 3)"
                )
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.MANY_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "person_id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "phone_id",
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
                // Stop after the two phone rows belonging to the first parent.
            }
            assertEquals(2L, checkpointRows)
            assertEquals(listOf("A" to "77301", "A" to "77302"), first)
            assertEquals(
                listOf(
                    "CAST(X'41' AS TEXT)", "1", "1",
                    "CAST(X'4c' AS TEXT)", "1", "CAST(X'50' AS TEXT)", "2",
                    "1", "CAST(X'50' AS TEXT)", "2"
                ),
                com.example.domain.importer.SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                    checkpointToken, 10
                )
            )

            val resumedThroughMissingPhone = mutableListOf<Pair<String, String>>()
            var missingPhoneRows = 0L
            var missingPhoneToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 1,
                    startAfterSourceRows = checkpointRows,
                    startAfterSourceCursorToken = checkpointToken,
                    onBatchScannedRows = { missingPhoneRows = it },
                    onBatchSourceCursorToken = { missingPhoneToken = it }
                ) { batch ->
                    resumedThroughMissingPhone += batch.map { it.rawName to it.rawPhone }
                    if (batch.any { it.rawName == "B" }) throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Capture a bridge row whose phone target is absent.
            }
            assertEquals(listOf("B" to ""), resumedThroughMissingPhone)
            assertEquals(3L, missingPhoneRows)
            assertEquals(
                listOf(
                    "CAST(X'42' AS TEXT)", "2", "1",
                    "CAST(X'4c' AS TEXT)", "2", "CAST(X'50' AS TEXT)", "999",
                    "0", null, null
                ),
                com.example.domain.importer.SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                    missingPhoneToken, 10
                )
            )

            val resumedThroughMissingBridge = mutableListOf<Pair<String, String>>()
            var missingBridgeRows = 0L
            var missingBridgeToken: String? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    startAfterSourceRows = missingPhoneRows,
                    startAfterSourceCursorToken = missingPhoneToken,
                    onBatchScannedRows = { missingBridgeRows = it },
                    onBatchSourceCursorToken = { missingBridgeToken = it }
                ) { batch ->
                    resumedThroughMissingBridge += batch.map { it.rawName to it.rawPhone }
                    if (batch.any { it.rawName == "D" }) throw StopAfterBatch()
                }
            } catch (_: StopAfterBatch) {
                // Capture a parent with no bridge association.
            }
            assertEquals(listOf("C" to "77303", "D" to ""), resumedThroughMissingBridge)
            assertEquals(5L, missingBridgeRows)
            val nullBridgeValues =
                com.example.domain.importer.SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                    missingBridgeToken, 10
                )
            assertEquals("CAST(X'44' AS TEXT)", nullBridgeValues?.get(0))
            assertEquals("4", nullBridgeValues?.get(1))
            assertEquals("0", nullBridgeValues?.get(2))
            assertEquals(null, nullBridgeValues?.get(3))
            assertEquals("0", nullBridgeValues?.get(7))
            assertEquals(null, nullBridgeValues?.get(8))
            assertEquals(null, nullBridgeValues?.get(9))

            val resumedAfterMissingBridge = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = missingBridgeRows,
                startAfterSourceCursorToken = missingBridgeToken
            ) { batch -> resumedAfterMissingBridge += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf(
                "A" to "77301", "A" to "77302", "B" to "",
                "C" to "77303", "D" to "", "E" to ""
            )
            assertEquals(expected.drop(5), resumedAfterMissingBridge)
            assertEquals(
                expected,
                first + resumedThroughMissingPhone + resumedThroughMissingBridge +
                    resumedAfterMissingBridge
            )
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
    fun mixedWithoutRowIdParentAndRowIdChildOneToManyResumesWithKeyset() = runBlocking {
        val directory = Files.createTempDirectory("daleel-mixed-one-to-many-reverse").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE people (region TEXT NOT NULL, person_id INTEGER NOT NULL, " +
                        "name TEXT NOT NULL, PRIMARY KEY(region, person_id)) WITHOUT ROWID"
                )
                db.execSQL(
                    "CREATE TABLE phones (id INTEGER PRIMARY KEY, owner_id INTEGER NOT NULL, phone TEXT NOT NULL)"
                )
                db.execSQL(
                    "INSERT INTO people VALUES ('A', 1, 'A'), ('B', 2, 'B'), ('C', 3, 'C')"
                )
                db.execSQL(
                    "INSERT INTO phones VALUES (10, 1, '77601'), (20, 1, '77602'), (30, 3, '77603')"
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
                phonesJoinKeyColumn = "owner_id"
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
                // The WITHOUT ROWID parent / rowid child shape must resume from its typed keyset.
            }
            assertEquals(2L, checkpointRows)
            assertTrue(!checkpointToken.isNullOrBlank())
            assertEquals(listOf("A" to "77601", "A" to "77602"), first)

            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceCursorToken = checkpointToken
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf("A" to "77601", "A" to "77602", "B" to "", "C" to "77603")
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun mixedRowIdParentAndWithoutRowIdChildOneToManyResumesWithKeyset() = runBlocking {
        val directory = Files.createTempDirectory("daleel-mixed-one-to-many").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL(
                    "CREATE TABLE phones (owner_id INTEGER NOT NULL, sequence INTEGER NOT NULL, " +
                        "phone TEXT NOT NULL, PRIMARY KEY(owner_id, sequence)) WITHOUT ROWID"
                )
                db.execSQL("INSERT INTO people VALUES (1, 'A'), (2, 'B'), (3, 'C')")
                db.execSQL(
                    "INSERT INTO phones VALUES (1, 1, '77501'), (1, 2, '77502'), (3, 1, '77503')"
                )
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = SqliteMappingConfig(
                joinMode = SqliteJoinMode.ONE_TO_MANY,
                namesTable = "people",
                nameColumn = "name",
                namesJoinKeyColumn = "id",
                phonesTable = "phones",
                phoneColumns = listOf("phone"),
                phonesJoinKeyColumn = "owner_id"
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
                // The mixed rowid / WITHOUT ROWID shape resumes from its typed keyset token.
            }
            assertEquals(2L, checkpointRows)
            assertTrue(!checkpointToken.isNullOrBlank())
            assertEquals(listOf("A" to "77501", "A" to "77502"), first)

            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceCursorToken = checkpointToken
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf("A" to "77501", "A" to "77502", "B" to "", "C" to "77503")
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun mixedRowIdAndWithoutRowIdManyToManyResumesWithKeyset() = runBlocking {
        val directory = Files.createTempDirectory("daleel-mixed-many-to-many").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL(
                    "CREATE TABLE phones (id INTEGER PRIMARY KEY, phone TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE links (region TEXT NOT NULL, person_id INTEGER NOT NULL, " +
                        "phone_id INTEGER NOT NULL, PRIMARY KEY(region, person_id, phone_id)) WITHOUT ROWID"
                )
                db.execSQL("INSERT INTO people VALUES (1, 'A'), (2, 'B'), (3, 'C'), (4, 'D')")
                db.execSQL("INSERT INTO phones VALUES (1, '77401'), (2, '77402')")
                db.execSQL(
                    "INSERT INTO links VALUES ('L', 1, 1), ('L', 1, 2), ('L', 2, 999)"
                )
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
                // Mixed storage modes resume from the typed composite keyset token.
            }
            assertEquals(2L, checkpointRows)
            assertTrue(!checkpointToken.isNullOrBlank())
            assertEquals(listOf("A" to "77401", "A" to "77402"), first)

            val resumed = mutableListOf<Pair<String, String>>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpointRows,
                startAfterSourceCursorToken = checkpointToken
            ) { batch -> resumed += batch.map { it.rawName to it.rawPhone } }

            val expected = listOf(
                "A" to "77401", "A" to "77402", "B" to "", "C" to "", "D" to ""
            )
            assertEquals(expected.drop(2), resumed)
            assertEquals(expected, first + resumed)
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
