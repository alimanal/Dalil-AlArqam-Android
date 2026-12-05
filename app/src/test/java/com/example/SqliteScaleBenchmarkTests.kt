package com.example

import android.database.sqlite.SQLiteDatabase
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.SqliteDbImporter
import kotlinx.coroutines.runBlocking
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
            val matchingRows = SQLiteDatabase.openDatabase(
                sidecarFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY
            ).use { sidecar ->
                sidecar.rawQuery(
                    "SELECT COUNT(*) FROM phone_row_index WHERE phone = ?",
                    arrayOf(TARGET_PHONE)
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            }
            val lookupMillis = elapsedMillis(lookupStarted)
            assertEquals((rowCount + 9L) / 10L, matchingRows)

            println(
                "DALEEL_SQLITE_SCALE rows=$rowCount indexed=$indexedRows " +
                    "sourceBytes=${sourceFile.length()} sidecarBytes=${sidecarFile.length()} " +
                    "createMs=$createMillis indexMs=$indexMillis rowsPerSecond=$rowsPerSecond " +
                    "lookupMs=$lookupMillis"
            )

            // Exercise the actual internal Room staging -> atomic publish -> FTS rebuild path.
            // CI runs a bounded 5M internal import while the external sidecar fixture uses 20M.
            val importRows = System.getenv("DALEEL_SQLITE_IMPORT_BENCHMARK_ROWS")?.toLongOrNull() ?: 0L
            if (importRows > 0L) {
                require(importRows <= rowCount) {
                    "Internal import benchmark rows cannot exceed the generated source rows."
                }
                val importSourceFile = File(directory, "synthetic-import-source.sqlite")
                SQLiteDatabase.openOrCreateDatabase(importSourceFile, null).use { target ->
                    target.execSQL(
                        "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
                    )
                    target.execSQL(
                        "ATTACH DATABASE ? AS scale_source",
                        arrayOf(sourceFile.absolutePath)
                    )
                    target.execSQL(
                        "INSERT INTO contacts(id, name, phone) " +
                            "SELECT id, name, phone FROM scale_source.contacts WHERE id <= ? ORDER BY id",
                        arrayOf(importRows)
                    )
                    target.execSQL("DETACH DATABASE scale_source")
                }

                val context = ApplicationProvider.getApplicationContext<Context>()
                val databaseName = "daleel-sqlite-import-scale-${System.nanoTime()}.db"
                val roomDatabase = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
                    .addCallback(DaleelDatabase.SEED_CALLBACK)
                    .build()
                try {
                    val tables = SqliteDbImporter.inspectDatabase(importSourceFile)
                    val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables)) {
                        "Could not auto-map the synthetic internal import source."
                    }
                    val engine = ImportEngine(roomDatabase)
                    val taskId = "scale-import-${System.nanoTime()}"
                    val importStarted = System.nanoTime()
                    val result = runBlocking {
                        engine.commitStreamingSqliteImport(
                            fileName = "synthetic-import-source.sqlite",
                            fileUriHash = "synthetic-internal-import",
                            contentHash = ImportEngine.sha256(importSourceFile),
                            sourceFile = importSourceFile,
                            tables = tables,
                            config = mapping,
                            expectedTotal = importRows.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                            expectedTotalRows = importRows,
                            importTaskId = taskId
                        )
                    }
                    val importMillis = elapsedMillis(importStarted)
                    val storedRows = roomDatabase.openHelper.writableDatabase.query(
                        "SELECT COUNT(*) FROM directory_entries WHERE sourceId = ?",
                        arrayOf<Any>(result.sourceId)
                    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
                    assertEquals(importRows, storedRows)
                    assertEquals(importRows.toInt(), result.insertedCount)

                    // Count equality alone cannot detect duplicate fingerprints replacing
                    // omitted source rows. Verify the generated one-to-one fixture is lossless.
                    val distinctFingerprints = roomDatabase.openHelper.writableDatabase.query(
                        "SELECT COUNT(DISTINCT recordFingerprint) FROM directory_entries WHERE sourceId = ?",
                        arrayOf<Any>(result.sourceId)
                    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
                    assertEquals(importRows, distinctFingerprints)

                    // The atomic publish must rebuild FTS after bulk insertion.
                    val ftsMatches = roomDatabase.openHelper.writableDatabase.query(
                        "SELECT COUNT(*) FROM directory_entries_fts WHERE directory_entries_fts MATCH 'Name'"
                    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
                    assertEquals(importRows, ftsMatches)

                    val importRowsPerSecond = if (importMillis > 0L) {
                        importRows * 1000L / importMillis
                    } else 0L
                    println(
                        "DALEEL_SQLITE_INTERNAL_IMPORT_SCALE rows=$importRows " +
                            "sourceBytes=${importSourceFile.length()} " +
                            "databaseBytes=${context.getDatabasePath(databaseName).length()} " +
                            "elapsedMs=$importMillis recordsPerSecond=$importRowsPerSecond"
                    )
                } finally {
                    roomDatabase.close()
                    context.deleteDatabase(databaseName)
                }
            }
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
