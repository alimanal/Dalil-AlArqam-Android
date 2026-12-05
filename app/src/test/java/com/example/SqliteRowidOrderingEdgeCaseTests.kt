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
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteRowidOrderingEdgeCaseTests {

    private fun singleTableMapping(table: String) = SqliteMappingConfig(
        joinMode = SqliteJoinMode.SINGLE_TABLE,
        namesTable = table,
        nameColumn = "name",
        phonesTable = table,
        phoneColumns = listOf("phone")
    )

    @Test
    fun nullableDuplicateCompositePrimaryKeyUsesHiddenRowidAsFinalTieBreaker() = runBlocking {
        val directory = Files.createTempDirectory("daleel-rowid-tiebreak").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts(region TEXT, code TEXT, name TEXT NOT NULL, phone TEXT NOT NULL, PRIMARY KEY(region, code))"
                )
                // A rowid table permits NULL values in a composite PRIMARY KEY; duplicate
                // (region, code) pairs are therefore legal and need a unique final ordering key.
                db.execSQL("INSERT INTO contacts(rowid, region, code, name, phone) VALUES (20, NULL, 'x', 'null-20', '77020')")
                db.execSQL("INSERT INTO contacts(rowid, region, code, name, phone) VALUES (10, NULL, 'x', 'null-10', '77010')")
                db.execSQL("INSERT INTO contacts(rowid, region, code, name, phone) VALUES (15, 'A', NULL, 'a-15', '77015')")
                db.execSQL("INSERT INTO contacts(rowid, region, code, name, phone) VALUES (5, 'A', NULL, 'a-05', '77005')")
                db.execSQL("INSERT INTO contacts(rowid, region, code, name, phone) VALUES (3, 'B', '1', 'b-03', '77003')")
            }

            val tables = SqliteDbImporter.inspectDatabase(source)
            val mapping = singleTableMapping("contacts")
            val all = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2
            ) { batch -> all += batch.map { it.rawName } }

            // A rowid-only order is both unique and directly traversable through SQLite's table B-tree.
            assertEquals(listOf("b-03", "a-05", "null-10", "a-15", "null-20"), all)

            val first = mutableListOf<String>()
            var checkpoint = 0L
            var checkpointKey: Long? = null
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = mapping, batchSize = 2,
                    onBatchScannedRows = { checkpoint = it },
                    onBatchSourceKey = { checkpointKey = it }
                ) { batch ->
                    first += batch.map { it.rawName }
                    if (first.size >= 2) throw IllegalStateException("simulated interruption")
                }
            } catch (_: IllegalStateException) {
                // Resume from both the completed source-row count and the last stable rowid.
            }
            assertEquals(2L, checkpoint)
            assertEquals(5L, checkpointKey)
            val resumed = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = mapping, batchSize = 2,
                startAfterSourceRows = checkpoint,
                startAfterSourceKey = checkpointKey
            ) { batch -> resumed += batch.map { it.rawName } }

            assertEquals(all, first + resumed)
            assertTrue(first.intersect(resumed.toSet()).isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun withoutRowIdUsesDeclaredCompositePrimaryKeyOrderNotPhysicalColumnOrder() = runBlocking {
        val directory = Files.createTempDirectory("daleel-without-rowid-pk-order").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                // PK order is (region, id), deliberately different from physical column order (id, region).
                db.execSQL(
                    "CREATE TABLE contacts(id INTEGER NOT NULL, region TEXT NOT NULL, name TEXT, phone TEXT, PRIMARY KEY(region, id)) WITHOUT ROWID"
                )
                db.execSQL("INSERT INTO contacts VALUES (1, 'B', 'B-1', '77001')")
                db.execSQL("INSERT INTO contacts VALUES (9, 'A', 'A-9', '77009')")
                db.execSQL("INSERT INTO contacts VALUES (2, 'A', 'A-2', '77002')")
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val contacts = tables.single { it.name == "contacts" }
            assertEquals(
                listOf("region", "id"),
                contacts.columns.filter { it.isPrimaryKey }.sortedBy { it.primaryKeyPosition }.map { it.name }
            )
            val names = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = singleTableMapping("contacts"), batchSize = 1
            ) { batch -> names += batch.map { it.rawName } }
            assertEquals(listOf("A-2", "A-9", "B-1"), names)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun integerPrimaryKeyRemainsAValidStableOrderingKey() = runBlocking {
        val directory = Files.createTempDirectory("daleel-integer-pk-order").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts(id INTEGER PRIMARY KEY, name TEXT, phone TEXT)")
                db.execSQL("INSERT INTO contacts VALUES (9, 'nine', '77009'), (2, 'two', '77002'), (5, 'five', '77005')")
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            val names = mutableListOf<String>()
            SqliteDbImporter.forEachCandidateBatch(
                file = source, tables = tables, config = singleTableMapping("contacts"), batchSize = 1
            ) { batch -> names += batch.map { it.rawName } }
            assertEquals(listOf("two", "five", "nine"), names)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun tableShadowingAllRowidAliasesWithoutUniquePrimaryKeyIsRejected() = runBlocking {
        val directory = Files.createTempDirectory("daleel-shadowed-rowid").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts(rowid TEXT, _rowid_ TEXT, oid TEXT, name TEXT, phone TEXT)"
                )
                db.execSQL(
                    "INSERT INTO contacts VALUES ('r1', 'u1', 'o1', 'first', '77101'), ('r2', 'u2', 'o2', 'second', '77102')"
                )
            }
            val tables = SqliteDbImporter.inspectDatabase(source)
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = source, tables = tables, config = singleTableMapping("contacts")
                ) { fail("Import must not claim deterministic ordering when every rowid alias is shadowed") }
                fail("Expected unsafe row ordering to be rejected")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("ترتيب"))
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
