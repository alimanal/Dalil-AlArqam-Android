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
 * Scale benchmark for direct queries through the synthetic source database's own native SQLite index.
 *
 * Run with:
 * DALEEL_SQLITE_BENCHMARK_ROWS=20000000 ./gradlew testDebugUnitTest --tests '*SqliteScaleBenchmarkTests'
 *
 * It is intentionally skipped unless the CI environment variable is set. The benchmark creates
 * synthetic data, queries the original database's native index directly, and never creates a sidecar.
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

            // Build a native index inside the synthetic source fixture only. Production imports
            // never create or modify indexes in user-supplied external databases.
            sourceFile.let { file ->
                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { source ->
                    source.execSQL("CREATE INDEX idx_contacts_phone_native ON contacts(phone)")
                    val plan = source.rawQuery(
                        "EXPLAIN QUERY PLAN SELECT id, name, phone FROM contacts WHERE phone = ?",
                        arrayOf(TARGET_PHONE)
                    ).use { cursor ->
                        buildString {
                            while (cursor.moveToNext()) append(cursor.getString(3)).append('\\n')
                        }
                    }
                    assertTrue(
                        "Exact-phone lookup must use the source DB's native index, not a sidecar or table scan: $plan",
                        plan.contains("idx_contacts_phone_native", ignoreCase = true)
                    )
                    val lookupStarted = System.nanoTime()
                    val matchingRows = source.rawQuery(
                        "SELECT COUNT(*) FROM contacts WHERE phone = ?",
                        arrayOf(TARGET_PHONE)
                    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
                    val lookupMillis = elapsedMillis(lookupStarted)
                    assertEquals((rowCount + 9L) / 10L, matchingRows)
                    println(
                        "DALEEL_SQLITE_SCALE rows=$rowCount sourceBytes=${file.length()} " +
                            "nativeIndex=idx_contacts_phone_native lookupMs=$lookupMillis"
                    )
                }
            }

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
