package com.example

import android.database.sqlite.SQLiteDatabase
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.SqliteDbImporter
import kotlinx.coroutines.runBlocking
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
 * Synthetic source-generation and native-index lookup benchmark.
 *
 * Run with:
 * DALEEL_SQLITE_BENCHMARK_ROWS=20000000 ./gradlew testDebugUnitTest --tests '*SqliteScaleBenchmarkTests'
 *
 * This fixture does not call SqliteDbImporter, scan the full source through the production
 * streaming pipeline, build the app's external sidecar index, or import rows into Room.
 * It creates synthetic rows, creates a native index in that test-only fixture, and verifies
 * that an exact phone lookup uses that index. It never touches user data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteScaleBenchmarkTests {

    @Test
    fun twentyMillionSyntheticRowsAreQueriedThroughTheOriginalNativeIndex() {
        val rowCount = System.getenv("DALEEL_SQLITE_BENCHMARK_ROWS")?.toLongOrNull() ?: 0L
        assumeTrue("Set DALEEL_SQLITE_BENCHMARK_ROWS to opt in to the scale benchmark.", rowCount > 0L)

        val directory = Files.createTempDirectory("daleel-sqlite-scale").toFile()
        try {
            val sourceFile = File(directory, "synthetic-source.sqlite")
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
                            while (cursor.moveToNext()) append(cursor.getString(3)).append('\n')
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
