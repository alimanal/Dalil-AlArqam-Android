package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteSourceSearchEngine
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
class SqliteScaleKeysetScannerTests {

    @Test
    fun compositePrimaryKeyScannerPagesWithoutOffsetOrDuplicates() {
        val directory = Files.createTempDirectory("daleel-keyset-pages").toFile()
        try {
            val source = File(directory, "source.sqlite")
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts(region TEXT NOT NULL, id INTEGER NOT NULL, name TEXT, phone TEXT, PRIMARY KEY(region, id)) WITHOUT ROWID"
                )
                db.beginTransaction()
                try {
                    val insert = db.compileStatement(
                        "INSERT INTO contacts(region, id, name, phone) VALUES (?, ?, ?, ?)"
                    )
                    try {
                        for (id in 1..11) {
                            insert.clearBindings()
                            insert.bindString(1, if (id <= 6) "A" else "B")
                            insert.bindLong(2, id.toLong())
                            insert.bindString(3, "Name-$id")
                            insert.bindString(4, "77" + id.toString().padStart(6, '0'))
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

            val actual = mutableListOf<String>()
            val sourceKeys = mutableSetOf<String>()
            var afterRowId: Long? = null
            var afterSourceKey: String? = null
            SqliteSourceSearchEngine.openIndexBuildScanner(
                file = source,
                tableName = "contacts",
                valueColumn = "phone",
                nameColumn = "name"
            ).use { scanner ->
                while (true) {
                    val page = scanner.nextPage(afterRowId, pageSize = 3, afterSourceKey = afterSourceKey)
                    if (page.isEmpty()) break
                    page.forEach { row ->
                        actual += row.phoneValue.orEmpty()
                        assertTrue("Duplicate source key: ${row.sourceKey}", sourceKeys.add(row.sourceKey))
                    }
                    afterRowId = page.last().rowId
                    afterSourceKey = page.last().sourceKey
                }
            }

            assertEquals((1..11).map { "77" + it.toString().padStart(6, '0') }, actual)
            assertEquals(11, sourceKeys.size)
        } finally {
            directory.deleteRecursively()
        }
    }
}
