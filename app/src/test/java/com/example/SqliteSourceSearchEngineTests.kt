package com.example

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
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

    init {
        val nativePath = System.getProperty("sqlcipher.native.path")
        if (!nativePath.isNullOrBlank()) System.load(nativePath)
        else System.loadLibrary("sqlcipher")
    }

    private val testSidecarKey = ByteArray(32) { (it + 1).toByte() }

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
    fun auxiliaryIndexStoresOnlyPhoneAndRowIdAndResolvesNamesInBatches() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = File(context.cacheDir, "source-aux-build-test.db")
        val sidecar = File(context.cacheDir, "source-aux-index-test.db")
        source.delete()
        sidecar.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT)")
                db.beginTransaction()
                try {
                    for (i in 1..2750) {
                        val name = if (i % 10 == 0) "أحمد" else "محمد"
                        val phone = if (i % 5 == 0) {
                            when (i % 3) {
                                0 -> "٥٥٥١٢٣"
                                1 -> "555-123"
                                else -> "555123"
                            }
                        } else "700000"
                        db.execSQL(
                            "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                            arrayOf(name, phone)
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, testSidecarKey, null, null).use { indexDb ->
                indexDb.execSQL(
                    "CREATE TABLE phone_row_index (phone TEXT NOT NULL, source_rowid INTEGER NOT NULL, source_key TEXT NOT NULL, PRIMARY KEY(phone, source_rowid)) WITHOUT ROWID"
                )
                var after: Long? = null
                while (true) {
                    val batch = SqliteSourceSearchEngine.readIndexBuildPage(
                        file = source,
                        tableName = "contacts",
                        valueColumn = "phone",
                        afterRowId = after,
                        pageSize = 500
                    )
                    if (batch.isEmpty()) break
                    indexDb.beginTransaction()
                    try {
                        batch.forEach { row ->
                            val phone = row.phoneValue?.let(PhoneNormalizer::extractDigitsQuery)
                            if (!phone.isNullOrEmpty()) {
                                dbInsertIndex(indexDb, phone, row.rowId, row.sourceKey)
                            }
                        }
                        indexDb.setTransactionSuccessful()
                    } finally {
                        indexDb.endTransaction()
                    }
                    after = batch.last().rowId
                    if (batch.size < 500) break
                }
                val columns = mutableListOf<String>()
                indexDb.rawQuery("PRAGMA table_info(phone_row_index)", null).use { cursor ->
                    while (cursor.moveToNext()) columns += cursor.getString(1)
                }
                assertEquals(listOf("phone", "source_rowid", "source_key"), columns)
            }

            val rows = SqliteSourceSearchEngine.exactNameFrequenciesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                queryText = "555123"
            )
            assertEquals(2, rows.size)
            assertEquals(275L, rows[0].occurrences)
            assertEquals(275L, rows[1].occurrences)
            assertEquals(setOf("محمد", "أحمد"), rows.map { it.name }.toSet())
            assertTrue(SqliteSourceSearchEngine.inspectIndexes(source, "contacts").isEmpty())
        } finally {
            source.delete()
            sidecar.delete()
        }
    }

    @Test
    fun auxiliaryLookupIncludesMinimumLongSidecarCursorValueAcrossKeysetPages() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = File(context.cacheDir, "source-aux-min-rowid-test.db")
        val sidecar = File(context.cacheDir, "source-aux-min-rowid-index-test.db")
        source.delete()
        sidecar.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.beginTransaction()
                try {
                    for (id in 1..401) {
                        db.execSQL(
                            "INSERT INTO contacts(id, name, phone) VALUES (?, ?, ?)",
                            arrayOf<Any>(id, "اسم الحد الأدنى", "777123")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, testSidecarKey, null, null).use { db ->
                db.execSQL(
                    "CREATE TABLE phone_row_index (phone TEXT NOT NULL, source_rowid INTEGER NOT NULL, source_key TEXT NOT NULL, PRIMARY KEY(phone, source_rowid)) WITHOUT ROWID"
                )
                db.beginTransaction()
                try {
                    db.execSQL(
                        "INSERT INTO phone_row_index(phone, source_rowid, source_key) VALUES (?, ?, ?)",
                        arrayOf<Any>("777123", Long.MIN_VALUE, "r:1")
                    )
                    for (id in 2..401) {
                        db.execSQL(
                            "INSERT INTO phone_row_index(phone, source_rowid, source_key) VALUES (?, ?, ?)",
                            arrayOf<Any>("777123", (id - 1).toLong(), "r:$id")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val rows = SqliteSourceSearchEngine.exactNameFrequenciesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                queryText = "777123"
            )
            assertEquals(1, rows.size)
            assertEquals("اسم الحد الأدنى", rows.single().name)
            assertEquals(401L, rows.single().occurrences)
        } finally {
            source.delete()
            sidecar.delete()
        }
    }

    @Test
    fun auxiliaryIndexSupportsWithoutRowIdWithSingleIntegerPrimaryKey() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = File(context.cacheDir, "source-without-rowid-integer-pk.db")
        val sidecar = File(context.cacheDir, "source-without-rowid-integer-pk-index.db")
        source.delete()
        sidecar.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT) WITHOUT ROWID"
                )
                db.beginTransaction()
                try {
                    for (i in 1..1250) {
                        db.execSQL(
                            "INSERT INTO contacts(id, name, phone) VALUES (?, ?, ?)",
                            arrayOf<Any>(i * 3, if (i % 5 == 0) "أحمد" else "محمد", "777000")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, testSidecarKey, null, null).use { indexDb ->
                indexDb.execSQL(
                    "CREATE TABLE phone_row_index (phone TEXT NOT NULL, source_rowid INTEGER NOT NULL, source_key TEXT NOT NULL, PRIMARY KEY(phone, source_rowid)) WITHOUT ROWID"
                )
                SqliteSourceSearchEngine.openIndexBuildScanner(
                    source, "contacts", "phone"
                ).use { scanner ->
                    var after: Long? = null
                    var afterKey: String? = null
                    while (true) {
                        val batch = scanner.nextPage(after, 250, afterKey)
                        if (batch.isEmpty()) break
                        indexDb.beginTransaction()
                        try {
                            batch.forEach { row ->
                                row.phoneValue?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                    dbInsertIndex(indexDb, it, row.rowId, row.sourceKey)
                                }
                            }
                            indexDb.setTransactionSuccessful()
                        } finally {
                            indexDb.endTransaction()
                        }
                        after = batch.last().rowId
                        afterKey = batch.last().sourceKey
                        if (batch.size < 250) break
                    }
                }
            }

            val matches = SqliteSourceSearchEngine.exactNameFrequenciesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                queryText = "777000"
            )
            assertEquals(2, matches.size)
            assertEquals(1000L, matches.first { it.name == "محمد" }.occurrences)
            assertEquals(250L, matches.first { it.name == "أحمد" }.occurrences)
        } finally {
            source.delete()
            sidecar.delete()
        }
    }

    @Test
    fun auxiliaryIndexSupportsWithoutRowIdCompositeTextPrimaryKeysAndResumes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = File(context.cacheDir, "source-without-rowid-composite-text.db")
        val sidecar = File(context.cacheDir, "source-without-rowid-composite-text-index.db")
        source.delete()
        sidecar.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (" +
                        "tenant TEXT NOT NULL, contact_code TEXT NOT NULL, " +
                        "name TEXT NOT NULL, phone TEXT NOT NULL, " +
                        "PRIMARY KEY(tenant, contact_code)) WITHOUT ROWID"
                )
                db.beginTransaction()
                try {
                    for (i in 1..1250) {
                        db.execSQL(
                            "INSERT INTO contacts(tenant, contact_code, name, phone) VALUES (?, ?, ?, ?)",
                            arrayOf<Any>(
                                "tenant-${i % 7}",
                                "contact-${i.toString().padStart(5, '0')}",
                                if (i % 5 == 0) "أحمد" else "محمد",
                                "777000"
                            )
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            val originalIndexes = SqliteSourceSearchEngine.inspectIndexes(source, "contacts")
            val firstCheckpoint = SqliteSourceSearchEngine.openIndexBuildScanner(
                source, "contacts", "phone"
            ).use { scanner ->
                val first = scanner.nextPage(null, 300)
                assertEquals(300, first.size)
                first.last()
            }
            val resumedRows = SqliteSourceSearchEngine.openIndexBuildScanner(
                source, "contacts", "phone"
            ).use { scanner ->
                scanner.nextPage(firstCheckpoint.rowId, 300, firstCheckpoint.sourceKey)
            }
            assertEquals(300, resumedRows.size)
            assertTrue(resumedRows.first().rowId > firstCheckpoint.rowId)
            assertNotEquals(firstCheckpoint.sourceKey, resumedRows.first().sourceKey)

            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, testSidecarKey, null, null).use { indexDb ->
                indexDb.execSQL(
                    "CREATE TABLE phone_row_index (" +
                        "phone TEXT NOT NULL, source_rowid INTEGER NOT NULL, source_key TEXT NOT NULL, " +
                        "PRIMARY KEY(phone, source_rowid)) WITHOUT ROWID"
                )
                SqliteSourceSearchEngine.openIndexBuildScanner(source, "contacts", "phone").use { scanner ->
                    var after: Long? = null
                    var afterKey: String? = null
                    while (true) {
                        val batch = scanner.nextPage(after, 200, afterKey)
                        if (batch.isEmpty()) break
                        indexDb.beginTransaction()
                        try {
                            batch.forEach { row ->
                                val values = ContentValues().apply {
                                    put("phone", row.phoneValue)
                                    put("source_rowid", row.rowId)
                                    put("source_key", row.sourceKey)
                                }
                                indexDb.insertOrThrow("phone_row_index", null, values)
                            }
                            indexDb.setTransactionSuccessful()
                        } finally {
                            indexDb.endTransaction()
                        }
                        after = batch.last().rowId
                        afterKey = batch.last().sourceKey
                        if (batch.size < 200) break
                    }
                }
            }

            val matches = SqliteSourceSearchEngine.exactNameFrequenciesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                queryText = "777000"
            )
            assertEquals(2, matches.size)
            assertEquals(250L, matches.first { it.name == "أحمد" }.occurrences)
            assertEquals(1000L, matches.first { it.name == "محمد" }.occurrences)
            assertEquals(originalIndexes, SqliteSourceSearchEngine.inspectIndexes(source, "contacts"))
        } finally {
            source.delete()
            sidecar.delete()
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
    fun normalizedNameSidecarFindsArabicVariantsAndPreservesDuplicateRowsOnCompositeKeys() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = File(context.cacheDir, "source-name-sidecar-composite.db")
        val sidecar = File(context.cacheDir, "source-name-sidecar-composite-index.db")
        source.delete()
        sidecar.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts (tenant TEXT NOT NULL, code TEXT NOT NULL, " +
                        "name TEXT NOT NULL, phone TEXT NOT NULL, PRIMARY KEY(tenant, code)) WITHOUT ROWID"
                )
                db.execSQL("INSERT INTO contacts VALUES ('a', '1', 'أحمد علي', '777111')")
                db.execSQL("INSERT INTO contacts VALUES ('a', '2', 'إَحْمَد علي', '777222')")
                db.execSQL("INSERT INTO contacts VALUES ('b', '3', 'محمد علي', '700000')")
                db.execSQL("INSERT INTO contacts VALUES ('b', '4', 'أحمد محمود', '700004')")
            }

            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, testSidecarKey, null, null).use { indexDb ->
                indexDb.execSQL(
                    "CREATE TABLE name_row_index (" +
                        "source_rowid INTEGER PRIMARY KEY, normalized_name TEXT NOT NULL, " +
                        "condensed_name TEXT NOT NULL, source_key TEXT NOT NULL)"
                )
                indexDb.execSQL(
                    "CREATE TABLE name_token_index (" +
                        "token TEXT NOT NULL, source_rowid INTEGER NOT NULL, source_key TEXT NOT NULL, " +
                        "PRIMARY KEY(token, source_rowid)) WITHOUT ROWID"
                )
                indexDb.execSQL("CREATE TABLE name_token_dictionary (token TEXT NOT NULL UNIQUE)")
                indexDb.execSQL(
                    "CREATE TABLE name_token_trigram (" +
                        "trigram TEXT NOT NULL, token TEXT NOT NULL, PRIMARY KEY(trigram, token)) WITHOUT ROWID"
                )
                SqliteSourceSearchEngine.openIndexBuildScanner(
                    source, "contacts", "phone", nameColumn = "name"
                ).use { scanner ->
                    var after: Long? = null
                    var afterKey: String? = null
                    while (true) {
                        val batch = scanner.nextPage(after, 2, afterKey)
                        if (batch.isEmpty()) break
                        indexDb.beginTransaction()
                        try {
                            batch.forEach { row ->
                                val normalized = ArabicNormalizer.normalize(row.nameValue.orEmpty())
                                if (normalized.isNotEmpty()) {
                                    indexDb.execSQL(
                                        "INSERT INTO name_row_index VALUES (?, ?, ?, ?)",
                                        arrayOf<Any>(
                                            row.rowId, normalized,
                                            ArabicNormalizer.condense(normalized), row.sourceKey
                                        )
                                    )
                                    normalized.split(' ').filter { it.isNotBlank() }.distinct().forEach { token ->
                                        indexDb.execSQL(
                                            "INSERT INTO name_token_index VALUES (?, ?, ?)",
                                            arrayOf<Any>(token, row.rowId, row.sourceKey)
                                        )
                                        indexDb.execSQL(
                                            "INSERT OR IGNORE INTO name_token_dictionary(token) VALUES (?)",
                                            arrayOf<Any>(token)
                                        )
                                        ArabicNormalizer.characterTrigrams(token).forEach { trigram ->
                                            indexDb.execSQL(
                                                "INSERT OR IGNORE INTO name_token_trigram(trigram, token) VALUES (?, ?)",
                                                arrayOf<Any>(trigram, token)
                                            )
                                        }
                                    }
                                }
                            }
                            indexDb.setTransactionSuccessful()
                        } finally {
                            indexDb.endTransaction()
                        }
                        after = batch.last().rowId
                        afterKey = batch.last().sourceKey
                        if (batch.size < 2) break
                    }
                }
                indexDb.execSQL(
                    "CREATE INDEX idx_name_normalized_rowid ON name_row_index(normalized_name COLLATE BINARY, source_rowid)"
                )
                indexDb.execSQL(
                    "CREATE INDEX idx_name_condensed_rowid ON name_row_index(condensed_name COLLATE BINARY, source_rowid)"
                )
            }

            val matches = SqliteSourceSearchEngine.searchNamesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "إحمد",
                limit = 10
            )
            assertEquals(3, matches.rows.size)
            assertEquals(setOf("أحمد علي", "إَحْمَد علي", "أحمد محمود"), matches.rows.map { it.name }.toSet())
            assertEquals(setOf("777111", "777222", "700004"), matches.rows.map { it.value }.toSet())
            assertTrue(matches.usesIndex)
            assertEquals("احمد علي", ArabicNormalizer.normalize("إَحْمَد عَلِي"))
            val reordered = SqliteSourceSearchEngine.searchNamesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "علي احمد",
                limit = 10
            )
            assertEquals(2, reordered.rows.size)
            assertEquals(setOf("777111", "777222"), reordered.rows.map { it.value }.toSet())
            assertFalse(reordered.rows.any { it.value == "700004" })

            // One typo in a multi-token query must recover the intended name while
            // intersecting all query terms and excluding the unrelated أحمد محمود row.
            val fuzzy = SqliteSourceSearchEngine.searchNamesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "احمذ علي",
                limit = 10
            )
            assertEquals(2, fuzzy.rows.size)
            assertEquals(setOf("777111", "777222"), fuzzy.rows.map { it.value }.toSet())
            assertFalse(fuzzy.rows.any { it.value == "700004" })
            assertTrue(fuzzy.usesIndex)

            // Short tokens remain exact/prefix-only and do not enter trigram correction.
            val shortToken = SqliteSourceSearchEngine.searchNamesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "اخ علي",
                limit = 10
            )
            assertTrue(shortToken.rows.isEmpty())

            val oneToken = SqliteSourceSearchEngine.searchNamesUsingAuxiliaryIndex(
                file = source,
                sidecarFile = sidecar,
                sidecarPassphrase = testSidecarKey,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "علي",
                limit = 10
            )
            assertEquals(3, oneToken.rows.size)
        } finally {
            source.delete()
            sidecar.delete()
        }
    }

    private fun dbInsertIndex(db: CipherSQLiteDatabase, phone: String, rowId: Long, sourceKey: String) {
        db.execSQL(
            "INSERT OR REPLACE INTO phone_row_index(phone, source_rowid, source_key) VALUES (?, ?, ?)",
            arrayOf<Any>(phone, rowId, sourceKey)
        )
    }

}
