package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteSourceSearchEngine
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Opt-in 20-million-row benchmark for the production external-SQLite lookup engine.
 *
 * This deliberately benchmarks the supported external-source architecture: original source
 * file + original native B-tree index + bounded indexed lookup. It does not import external
 * contacts into Room, create/alter source indexes after fixture creation, or build a copy/sidecar.
 *
 * Run with:
 * DALEEL_SQLITE_BENCHMARK_ROWS=20000000 ./gradlew testDebugUnitTest --tests '*SqliteScaleBenchmarkTests'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteScaleBenchmarkTests {

    @Test
    fun twentyMillionRowsUseProductionExternalSqliteIndexedLookupWithoutMutatingSource() {
        val rowCount = System.getenv("DALEEL_SQLITE_BENCHMARK_ROWS")?.toLongOrNull() ?: 0L
        assumeTrue("Set DALEEL_SQLITE_BENCHMARK_ROWS to opt in to the scale benchmark.", rowCount > 0L)

        val directory = Files.createTempDirectory("daleel-external-sqlite-scale").toFile()
        try {
            val sourceFile = File(directory, "synthetic-external-source.sqlite")
            val createStarted = System.nanoTime()
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { source ->
                source.execSQL(
                    "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
                )
                val insert = source.compileStatement("INSERT INTO contacts(name, phone) VALUES (?, ?)")
                try {
                    var inserted = 0L
                    while (inserted < rowCount) {
                        source.beginTransaction()
                        try {
                            val end = minOf(inserted + INSERT_BATCH_SIZE, rowCount)
                            while (inserted < end) {
                                insert.clearBindings()
                                insert.bindString(1, "Name-${inserted % NAME_CARDINALITY}")
                                insert.bindString(
                                    2,
                                    if (inserted % TARGET_STRIDE == 0L) TARGET_PHONE
                                    else "778" + (inserted % 1_000_000L).toString().padStart(6, '0')
                                )
                                insert.executeInsert()
                                inserted++
                            }
                            source.setTransactionSuccessful()
                        } finally {
                            source.endTransaction()
                        }
                    }
                    // The benchmark fixture owns its original index; production lookup never
                    // creates or modifies indexes in the caller's source file.
                    source.execSQL("CREATE INDEX idx_contacts_phone_native ON contacts(phone)")
                } finally {
                    insert.close()
                }
            }
            val createAndIndexMillis = elapsedMillis(createStarted)
            val sourceHashBefore = sha256(sourceFile)

            val indexes = SqliteSourceSearchEngine.inspectIndexes(sourceFile, "contacts")
            assertTrue(indexes.any { it.name == "idx_contacts_phone_native" && it.columns.firstOrNull() == "phone" })
            assertTrue(SqliteSourceSearchEngine.hasLeadingIndex(sourceFile, "contacts", "phone"))

            val lookupStarted = System.nanoTime()
            val page = SqliteSourceSearchEngine.searchPage(
                file = sourceFile,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = TARGET_PHONE,
                mode = SqliteSourceSearchEngine.MatchMode.EXACT,
                pageSize = 100,
                requireIndex = true
            )
            val indexedPageMillis = elapsedMillis(lookupStarted)
            assertTrue("Production lookup must report a native index plan: ${page.queryPlan}", page.usesIndex)
            assertEquals(100, page.rows.size)
            assertTrue(page.nextAfterRowId != null)

            val aggregateStarted = System.nanoTime()
            val frequencies = SqliteSourceSearchEngine.exactNameFrequencies(
                file = sourceFile,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = TARGET_PHONE,
                limit = 2_000,
                requireIndex = true
            )
            val aggregateMillis = elapsedMillis(aggregateStarted)
            assertEquals(NAME_CARDINALITY.toInt(), frequencies.size)
            assertEquals(rowCount / TARGET_STRIDE, frequencies.sumOf { it.occurrences })

            val sourceHashAfter = sha256(sourceFile)
            assertEquals("Production lookup must not modify the original external SQLite source.", sourceHashBefore, sourceHashAfter)

            println(
                "DALEEL_EXTERNAL_SQLITE_PRODUCTION_BENCHMARK " +
                    "rows=$rowCount sourceBytes=${sourceFile.length()} " +
                    "createAndIndexMs=$createAndIndexMillis indexedPageMs=$indexedPageMillis " +
                    "aggregateMs=$aggregateMillis matchedRows=${frequencies.sumOf { it.occurrences }} " +
                    "pageRows=${page.rows.size} nativeIndex=idx_contacts_phone_native " +
                    "sourceSha256=$sourceHashAfter"
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun elapsedMillis(startNanos: Long): Long =
        (System.nanoTime() - startNanos) / 1_000_000L

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TARGET_PHONE = "777000001"
        const val TARGET_STRIDE = 10L
        const val NAME_CARDINALITY = 1_000L
        const val INSERT_BATCH_SIZE = 2_000L
    }
}
