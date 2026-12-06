package com.example

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.domain.importer.SqliteSourceSearchEngine
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.ArabicNormalizer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteSourceSearchEngineTests {

    @Test
    fun indexBuildScannerReturnsNameAndPhoneWithoutChangingSourceRows() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-index-name-phone-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT, phone TEXT)")
                db.execSQL("INSERT INTO contacts(id, name, phone) VALUES (1, 'أحمد علي', '777123')")
            }
            SqliteSourceSearchEngine.openIndexBuildScanner(file, "contacts", "phone", nameColumn = "name").use { scanner ->
                assertEquals(1L, scanner.totalRows)
                val row = scanner.nextPage(null, 10).single()
                assertEquals("777123", row.phoneValue)
                assertEquals("أحمد علي", row.nameValue)
            }
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT name, phone FROM contacts WHERE id = 1", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("أحمد علي", cursor.getString(0))
                    assertEquals("777123", cursor.getString(1))
                }
            }
        } finally { file.delete() }
    }

    @Test
    fun exactLookupUsesSourceIndexAndKeysetPagesWithoutOffset() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-lookup-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.beginTransaction()
                try {
                    for (i in 1..5000) {
                        db.execSQL(
                            "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                            arrayOf("اسم $i", if (i % 50 == 0) "777123456" else "700000000")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val indexes = SqliteSourceSearchEngine.inspectIndexes(file, "contacts")
            assertTrue(indexes.any { it.name == "idx_contacts_phone" && it.columns == listOf("phone") })

            val first = SqliteSourceSearchEngine.searchPage(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "777123456",
                mode = SqliteSourceSearchEngine.MatchMode.EXACT,
                pageSize = 40
            )
            assertEquals(40, first.rows.size)
            assertNotNull(first.nextAfterRowId)
            assertTrue(first.usesIndex)

            val second = SqliteSourceSearchEngine.searchPage(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "777123456",
                mode = SqliteSourceSearchEngine.MatchMode.EXACT,
                afterRowId = first.nextAfterRowId,
                pageSize = 40
            )
            assertEquals(40, second.rows.size)
            assertTrue(second.rows.first().rowId > first.rows.last().rowId)
            assertTrue(first.rows.none { it.rowId in second.rows.map { row -> row.rowId } })

            val third = SqliteSourceSearchEngine.searchPage(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "777123456",
                mode = SqliteSourceSearchEngine.MatchMode.EXACT,
                afterRowId = second.nextAfterRowId,
                pageSize = 40
            )
            assertEquals(20, third.rows.size)
            assertEquals(null, third.nextAfterRowId)

            val prefix = SqliteSourceSearchEngine.searchPage(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "77712",
                mode = SqliteSourceSearchEngine.MatchMode.PREFIX,
                pageSize = 100
            )
            assertEquals(100, prefix.rows.size)
            assertTrue(prefix.usesIndex)
        } finally {
            file.delete()
        }
    }

    @Test
    fun indexedNamePrefixSearchUsesNameIndexAndReturnsPhoneColumn() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-name-prefix-index-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_name ON contacts(name)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES ('أحمد علي', '777123')")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES ('محمد علي', '700000')")
            }
            val page = SqliteSourceSearchEngine.searchPage(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "أحمد",
                mode = SqliteSourceSearchEngine.MatchMode.PREFIX,
                matchColumn = "name"
            )
            assertEquals(1, page.rows.size)
            assertEquals("أحمد علي", page.rows.single().name)
            assertEquals("777123", page.rows.single().value)
            assertTrue(page.usesIndex)
        } finally {
            file.delete()
        }
    }

    @Test
    fun indexedNamePrefixSearchSupportsWithoutRowIdTables() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-name-prefix-without-rowid-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (code TEXT PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL) WITHOUT ROWID"
                )
                db.execSQL("CREATE INDEX idx_contacts_name_without_rowid ON contacts(name)")
                db.execSQL("INSERT INTO contacts(code, name, phone) VALUES ('A', 'أحمد علي', '777123')")
                db.execSQL("INSERT INTO contacts(code, name, phone) VALUES ('B', 'محمد علي', '700000')")
            }

            val result = SqliteSourceSearchEngine.searchPrefixValues(
                file = file,
                tableName = "contacts",
                matchColumn = "name",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "أحمد",
                limit = 10,
                expectedIndexNames = setOf("idx_contacts_name_without_rowid")
            )
            assertEquals(1, result.rows.size)
            assertEquals("أحمد علي", result.rows.single().name)
            assertEquals("777123", result.rows.single().value)
            assertTrue(result.usesIndex)
        } finally {
            file.delete()
        }
    }

    @Test
    fun prefixLookupRejectsAPlanUsingAnUnrelatedIndex() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-name-wrong-index-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_name ON contacts(name)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES ('أحمد علي', '777123')")
            }
            val error = runCatching {
                SqliteSourceSearchEngine.searchPrefixValues(
                    file = file,
                    tableName = "contacts",
                    matchColumn = "name",
                    nameColumn = "name",
                    valueColumn = "phone",
                    queryText = "أحمد",
                    limit = 10,
                    expectedIndexNames = setOf("idx_contacts_phone")
                )
            }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error?.message.orEmpty().contains("لم يستخدم فهرساً معروفاً"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun rejectsWithoutRowIdTablesInsteadOfFallingBackToFullScan() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-without-rowid-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (code TEXT PRIMARY KEY, name TEXT) WITHOUT ROWID")
                db.execSQL("INSERT INTO contacts(code, name) VALUES ('A', 'أحمد')")
            }
            val error = runCatching {
                SqliteSourceSearchEngine.searchPage(
                    file = file,
                    tableName = "contacts",
                    nameColumn = "name",
                    valueColumn = "code",
                    queryText = "A",
                    mode = SqliteSourceSearchEngine.MatchMode.EXACT
                )
            }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error?.message.orEmpty().contains("WITHOUT ROWID"))
        } finally {
            file.delete()
        }
    }
    @Test
    fun exactNameAggregationUsesPhoneIndexAndSupportsWithoutRowId() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-aggregate-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL) WITHOUT ROWID")
                db.execSQL("CREATE INDEX idx_aggregate_phone ON contacts(phone)")
                db.beginTransaction()
                try {
                    for (i in 1..120) {
                        val name = if (i % 3 == 0) "أحمد" else "محمد"
                        db.execSQL(
                            "INSERT INTO contacts(id, name, phone) VALUES (?, ?, ?)",
                            arrayOf<Any>(i, name, "777123456")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val rows = SqliteSourceSearchEngine.exactNameFrequencies(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "777123456"
            )
            assertEquals(2, rows.size)
            assertEquals("محمد", rows[0].name)
            assertEquals(80L, rows[0].occurrences)
            assertEquals("أحمد", rows[1].name)
            assertEquals(40L, rows[1].occurrences)
        } finally {
            file.delete()
        }
    }

    @Test
    fun refusesUnindexedColumnBeforeExecutingLookup() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-unindexed-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES ('أحمد', '777123456')")
            }
            val error = runCatching {
                SqliteSourceSearchEngine.searchPage(
                    file = file,
                    tableName = "contacts",
                    nameColumn = "name",
                    valueColumn = "phone",
                    queryText = "777123456",
                    mode = SqliteSourceSearchEngine.MatchMode.EXACT
                )
            }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error?.message.orEmpty().contains("لن يتم فحص الجدول كاملاً"))
        } finally {
            file.delete()
        }
    }


    @Test
    fun integerPrimaryKeyRemainsUsableWhenAllHiddenRowIdAliasesAreShadowed() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-shadowed-rowid-aliases.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (" +
                        "rowid TEXT, _rowid_ TEXT, oid TEXT, id INTEGER PRIMARY KEY, " +
                        "name TEXT NOT NULL, phone TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX idx_shadowed_phone ON contacts(phone)")
                db.execSQL(
                    "INSERT INTO contacts(rowid, _rowid_, oid, id, name, phone) " +
                        "VALUES ('r1', 'u1', 'o1', 41, 'أحمد', '777123456')"
                )
                db.execSQL(
                    "INSERT INTO contacts(rowid, _rowid_, oid, id, name, phone) " +
                        "VALUES ('r2', 'u2', 'o2', 93, 'محمد', '777123456')"
                )
            }

            val page = SqliteSourceSearchEngine.searchPage(
                file = file,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "777123456",
                mode = SqliteSourceSearchEngine.MatchMode.EXACT,
                pageSize = 1
            )
            assertEquals(1, page.rows.size)
            assertEquals(41L, page.rows.single().rowId)
            assertEquals(41L, page.nextAfterRowId)

            SqliteSourceSearchEngine.openIndexBuildScanner(file, "contacts", "phone").use { scanner ->
                val first = scanner.nextPage(null, 1)
                assertEquals(41L, first.single().rowId)
                val second = scanner.nextPage(first.last().rowId, 1)
                assertEquals(93L, second.single().rowId)
            }
        } finally {
            file.delete()
        }
    }




    @Test
    fun partialIndexesAreNotAcceptedAsGeneralNativeLookupIndexes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-partial-index-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, active INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_name_active ON contacts(name) WHERE active = 1")
            }
            assertFalse(SqliteSourceSearchEngine.hasLeadingIndex(file, "contacts", "name"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun compositeAndWithoutRowIdPrimaryKeysAreRecognizedOnlyThroughNativePrimaryKeyIndexes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-primary-key-shape-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL(
                    "CREATE TABLE composite_contacts (part_a INTEGER, part_b INTEGER, name TEXT, " +
                        "PRIMARY KEY(part_a, part_b))"
                )
                db.execSQL(
                    "CREATE TABLE without_rowid_contacts (id INTEGER PRIMARY KEY, name TEXT) WITHOUT ROWID"
                )
            }
            // The first column of the composite PK is natively indexed; the second is not
            // a leading key. WITHOUT ROWID primary keys are also native SQLite indexes.
            assertTrue(SqliteSourceSearchEngine.hasLeadingIndex(file, "composite_contacts", "part_a"))
            assertFalse(SqliteSourceSearchEngine.hasLeadingIndex(file, "composite_contacts", "part_b"))
            assertTrue(SqliteSourceSearchEngine.hasLeadingIndex(file, "without_rowid_contacts", "id"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun ordinarySingleIntegerPrimaryKeyIsAcceptedAsNativeRowIdIndex() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "source-integer-primary-key-test.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT)")
            }
            assertTrue(SqliteSourceSearchEngine.hasLeadingIndex(file, "contacts", "id"))
        } finally {
            file.delete()
        }
    }

}
