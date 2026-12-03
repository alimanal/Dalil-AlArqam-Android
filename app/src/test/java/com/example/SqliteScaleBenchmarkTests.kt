package com.example

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteSourceSearchEngine
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Opt-in scale benchmark for the external SQLite sidecar pipeline.
 *
 * Run with:
 * DALEEL_SQLITE_BENCHMARK_ROWS=20000000 ./gradlew testDebugUnitTest --tests '*SqliteScaleBenchmarkTests'
 *
 * It is intentionally skipped unless the environment variable is set. The benchmark creates
 * synthetic data and never needs a user's private database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteScaleBenchmarkTests {

    @Test
    fun syntheticSourceCanBeScannedAndIndexedInBoundedPages() {
        val rowCount = System.getenv("DALEEL_SQLITE_BENCHMARK_ROWS")?.toLongOrNull() ?: 0L
        assumeTrue("Set DALEEL_SQLITE_BENCHMARK_ROWS to opt in to the scale benchmark.", rowCount > 0L)

        val directory = Files.createTempDirectory("daleel-sqlite-scale").toFile()
        try {
            val sourceFile = File(directory, "synthetic-source.sqlite")
            val sidecarFile = File(directory, "synthetic-sidecar.sqlite")
            val createStarted = System.nanoTime()

            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { source ->
                source.execSQL(
                    "CREATE TABLE contacts (" +
                        "id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
                )
                var inserted = 0L
                while (inserted < rowCount) {
                    source.beginTransaction()
                    try {
                        val end = minOf(inserted + INSERT_BATCH_SIZE, rowCount)
                        while (inserted < end) {
                            val values = ContentValues().apply {
                                put("name", "Name-${inserted % 1000L}")
                                put(
                                    "phone",
                                    if (inserted % 10L == 0L) TARGET_PHONE
                                    else "778" + (inserted % 1_000_000L).toString().padStart(6, '0')
                                )
                            }
                            source.insertOrThrow("contacts", null, values)
                            inserted++
                        }
                        source.setTransactionSuccessful()
                    } finally {
                        source.endTransaction()
                    }
                }
            }
            val createMillis = elapsedMillis(createStarted)

            var indexedRows = 0L
            val indexStarted = System.nanoTime()
            SqliteSourceSearchEngine.openIndexBuildScanner(
                file = sourceFile,
                tableName = "contacts",
                valueColumn = "phone"
            ).use { scanner ->
                SQLiteDatabase.openOrCreateDatabase(sidecarFile, null).use { sidecar ->
                    sidecar.execSQL("PRAGMA journal_mode=DELETE")
                    sidecar.execSQL(
                        "CREATE TABLE phone_row_index (" +
                            "phone TEXT NOT NULL, source_rowid INTEGER NOT NULL, source_key TEXT NOT NULL, " +
                            "PRIMARY KEY(phone, source_rowid)) WITHOUT ROWID"
                    )
                    var after: Long? = null
                    while (true) {
                        val batch = scanner.nextPage(after, SCAN_BATCH_SIZE)
                        if (batch.isEmpty()) break
                        sidecar.beginTransaction()
                        try {
                            batch.forEach { row ->
                                val phone = row.phoneValue?.trim()
                                if (!phone.isNullOrEmpty()) {
                                    val values = ContentValues().apply {
                                        put("phone", phone)
                                        put("source_rowid", row.rowId)
                                        put("source_key", row.sourceKey)
                                    }
                                    sidecar.insertWithOnConflict(
                                        "phone_row_index",
                                        null,
                                        values,
                                        SQLiteDatabase.CONFLICT_REPLACE
                                    )
                                }
                            }
                            sidecar.setTransactionSuccessful()
                        } finally {
                            sidecar.endTransaction()
                        }
                        indexedRows += batch.size
                        after = batch.last().rowId
                        if (batch.size < SCAN_BATCH_SIZE) break
                    }
                    sidecar.rawQuery("SELECT COUNT(*) FROM phone_row_index", null).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals(rowCount, cursor.getLong(0))
                    }
                }
            }
            val indexMillis = elapsedMillis(indexStarted)

            val lookupStarted = System.nanoTime()
            val matches = SqliteSourceSearchEngine.exactNameFrequenciesUsingAuxiliaryIndex(
                file = sourceFile,
                sidecarFile = sidecarFile,
                tableName = "contacts",
                nameColumn = "name",
                queryText = TARGET_PHONE,
                limit = 500
            )
            val lookupMillis = elapsedMillis(lookupStarted)
            assertEquals((rowCount + 9L) / 10L, matches.sumOf { it.occurrences })

            println(
                "DALEEL_SQLITE_SCALE rows=$rowCount indexed=$indexedRows " +
                    "sourceBytes=${sourceFile.length()} sidecarBytes=${sidecarFile.length()} " +
                    "createMs=$createMillis indexMs=$indexMillis lookupMs=$lookupMillis"
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun elapsedMillis(startNanos: Long): Long =
        (System.nanoTime() - startNanos) / 1_000_000L

    private companion object {
        const val TARGET_PHONE = "777000001"
        const val INSERT_BATCH_SIZE = 2_000L
        const val SCAN_BATCH_SIZE = 1_000
    }
}
