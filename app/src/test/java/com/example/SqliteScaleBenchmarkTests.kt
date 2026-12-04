package com.example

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
                // Reuse one compiled statement: the benchmark should measure SQLite's
                // bulk-write path, not allocate 20 million ContentValues objects.
                val insert = source.compileStatement(
                    "INSERT INTO contacts(name, phone) VALUES (?, ?)"
                )
                try {
                    var inserted = 0L
                    while (inserted < rowCount) {
                        source.beginTransaction()
                        try {
                            val end = minOf(inserted + INSERT_BATCH_SIZE, rowCount)
                            while (inserted < end) {
                                insert.clearBindings()
                                insert.bindString(1, "Name-${inserted % 1000L}")
                                insert.bindString(
                                    2,
                                    if (inserted % 10L == 0L) TARGET_PHONE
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
                } finally {
                    insert.close()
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
                    sidecar.rawQuery("PRAGMA journal_mode=WAL", null).use { while (it.moveToNext()) Unit }
                    sidecar.rawQuery("PRAGMA synchronous=NORMAL", null).use { while (it.moveToNext()) Unit }
                    sidecar.rawQuery("PRAGMA cache_size=-32768", null).use { while (it.moveToNext()) Unit }
                    sidecar.rawQuery("PRAGMA temp_store=MEMORY", null).use { while (it.moveToNext()) Unit }
                    sidecar.execSQL(
                        "CREATE TABLE phone_row_index (" +
                            "source_rowid INTEGER PRIMARY KEY, phone TEXT NOT NULL, source_key TEXT NOT NULL)"
                    )
                    val insert = sidecar.compileStatement(
                        "INSERT OR REPLACE INTO phone_row_index(source_rowid, phone, source_key) VALUES (?, ?, ?)"
                    )
                    try {
                        var after: Long? = null
                        while (true) {
                            val batch = scanner.nextPage(after, SCAN_BATCH_SIZE)
                            if (batch.isEmpty()) break
                            sidecar.beginTransaction()
                            try {
                                batch.forEach { row ->
                                    val phone = row.phoneValue?.trim()
                                    if (!phone.isNullOrEmpty()) {
                                        insert.clearBindings()
                                        insert.bindLong(1, row.rowId)
                                        insert.bindString(2, phone)
                                        insert.bindString(3, row.sourceKey)
                                        insert.executeInsert()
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
                    } finally {
                        insert.close()
                    }
                    sidecar.execSQL(
                        "CREATE INDEX idx_phone_row_index_phone_rowid ON phone_row_index(phone, source_rowid)"
                    )
                    sidecar.rawQuery("SELECT COUNT(*) FROM phone_row_index", null).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals(rowCount, cursor.getLong(0))
                    }
                }
            }
            val indexMillis = elapsedMillis(indexStarted)
            val rowsPerSecond = if (indexMillis > 0L) rowCount * 1000L / indexMillis else 0L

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
                    "createMs=$createMillis indexMs=$indexMillis rowsPerSecond=$rowsPerSecond " +
                    "lookupMs=$lookupMillis"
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
        const val SCAN_BATCH_SIZE = 20_000
    }
}
