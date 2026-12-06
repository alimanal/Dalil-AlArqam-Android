package com.example

import android.database.sqlite.SQLiteDatabase
import android.content.Context
import android.content.ContentValues
import androidx.room.Room
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.importer.ExternalSqliteSidecarKeyStore
import com.example.domain.search.SearchEngine
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.domain.importer.SqliteSourceSearchEngine
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.ArabicNormalizer
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SQLCipher sidecar search tests run on Android instrumentation because the SQLCipher
 * JNI binary in sqlcipher-android is linked against Android system libraries and cannot
 * be loaded by the host Linux JVM used by Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class SqliteSourceSearchEngineCipherTests {
    private val testSidecarKey = ByteArray(32) { (it + 1).toByte() }
    private lateinit var context: Context
    private lateinit var room: DaleelDatabase

    @Before
    fun loadSqlCipherNativeLibrary() {
        System.loadLibrary("sqlcipher")
        context = InstrumentationRegistry.getInstrumentation().targetContext
        room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
    }

    @After
    fun closeRoomDatabase() {
        if (::room.isInitialized) room.close()
    }

    @Test
    fun auxiliaryIndexStoresOnlyPhoneAndRowIdAndResolvesNamesInBatches() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
    fun normalizedNameSidecarFindsArabicVariantsAndPreservesDuplicateRowsOnCompositeKeys() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
    @Test
    fun externalSidecarPreparationCalculatesStatisticsDuringCountPass() = runBlocking {
        val root = File(context.cacheDir, "external-stats-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "unindexed-source.sqlite")
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT, phone TEXT)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES (?, ?)", arrayOf("جهة أولى", "777123456"))
                db.execSQL("INSERT INTO contacts(name, phone) VALUES (?, ?)", arrayOf("", ""))
                db.execSQL("INSERT INTO contacts(name, phone) VALUES (?, ?)", arrayOf("جهة بلا رقم", null))
            }
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            val sourceId = room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "قاعدة بلا فهرس",
                    filePath = source.absolutePath,
                    contentHash = "instrumented-stats-${System.nanoTime()}",
                    fileSizeBytes = source.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone",
                    indexingState = "INDEX_REQUIRED"
                )
            )
            assertTrue(sourceId > 0L)
            repository.prepareSource(sourceId)
            val stats = room.externalSqliteSourceDao().getById(sourceId)!!
            assertEquals(3L, stats.sourceRowCount)
            assertEquals(2L, stats.nonEmptyNameCount)
            assertEquals(1L, stats.nonEmptyPhoneCount)
            assertEquals("AUXILIARY_READY", stats.indexingState)
            room.externalSqliteSourceDao().deleteById(sourceId)
        } finally {
            root.deleteRecursively()
        }
    }


    @Test
    fun phoneIndexCancellationInsideUncommittedBatchRollsBackAndResumes() = runBlocking {
        val root = File(context.cacheDir, "external-index-cancel-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "cancel-source.sqlite")
        var sourceId = -1L
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.beginTransaction()
                try {
                    for (i in 1..1250) {
                        db.execSQL(
                            "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                            arrayOf<Any>("جهة $i", "777${i.toString().padStart(6, '0')}")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            sourceId = room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "قاعدة اختبار الإلغاء داخل الدفعة",
                    filePath = source.absolutePath,
                    contentHash = "instrumented-index-cancel-${System.nanoTime()}",
                    fileSizeBytes = source.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone",
                    indexingState = "INDEX_REQUIRED"
                )
            )
            assertTrue(sourceId > 0L)

            val cancelledOnce = AtomicBoolean(false)
            val indexingJob = Job(coroutineContext[Job])
            repository.phoneIndexRowObserver = {
                if (cancelledOnce.compareAndSet(false, true)) indexingJob.cancel()
            }
            var cancellationObserved = false
            try {
                withContext(indexingJob) {
                    repository.buildAuxiliaryIndex(sourceId)
                }
            } catch (_: CancellationException) {
                cancellationObserved = true
            }
            assertTrue("Cancellation must occur after a row is inserted but before batch commit", cancelledOnce.get())
            assertTrue("The in-flight index batch must propagate cancellation", cancellationObserved)

            val sidecar = File(File(root, "sqlite-source-index"), "$sourceId.sqlite")
            assertTrue(sidecar.isFile)
            val sidecarKey = ExternalSqliteSidecarKeyStore(
                File(root, "sqlite-source-index-keys")
            ).getKeyOrNull("${sourceId}-phone") ?: throw AssertionError("Missing sidecar key")
            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, sidecarKey, null, null).use { indexDb ->
                indexDb.rawQuery("SELECT COUNT(*) FROM phone_row_index", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0L, cursor.getLong(0))
                }
                indexDb.rawQuery("SELECT last_scanned_rows FROM index_state WHERE id = 1", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0L, cursor.getLong(0))
                }
            }

            repository.phoneIndexRowObserver = null
            repository.buildAuxiliaryIndex(sourceId)
            val ready = room.externalSqliteSourceDao().getById(sourceId)!!
            assertEquals("AUXILIARY_READY", ready.indexingState)
            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, sidecarKey, null, null).use { indexDb ->
                indexDb.rawQuery("SELECT COUNT(*) FROM phone_row_index", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1250L, cursor.getLong(0))
                }
                indexDb.rawQuery("SELECT last_scanned_rows FROM index_state WHERE id = 1", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1250L, cursor.getLong(0))
                }
            }
        } finally {
            if (sourceId > 0L) room.externalSqliteSourceDao().deleteById(sourceId)
            root.deleteRecursively()
        }
    }

    @Test
    fun nameIndexCancellationInsideUncommittedBatchRollsBackAndResumes() = runBlocking {
        val root = File(context.cacheDir, "external-name-index-cancel-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "name-cancel-source.sqlite")
        var sourceId = -1L
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.beginTransaction()
                try {
                    for (i in 1..1250) {
                        db.execSQL(
                            "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                            arrayOf<Any>("جهة اختبار $i", "777${i.toString().padStart(6, '0')}")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            sourceId = room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "قاعدة اختبار استئناف فهرس الأسماء",
                    filePath = source.absolutePath,
                    contentHash = "instrumented-name-index-cancel-${System.nanoTime()}",
                    fileSizeBytes = source.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone",
                    indexingState = "INDEX_REQUIRED"
                )
            )
            assertTrue(sourceId > 0L)

            val cancelledOnce = AtomicBoolean(false)
            val indexingJob = Job(coroutineContext[Job])
            repository.nameIndexRowObserver = {
                if (cancelledOnce.compareAndSet(false, true)) indexingJob.cancel()
            }
            var cancellationObserved = false
            try {
                withContext(indexingJob) {
                    repository.prepareSource(sourceId)
                }
            } catch (_: CancellationException) {
                cancellationObserved = true
            }
            assertTrue("Cancellation must occur after a name row insert but before batch commit", cancelledOnce.get())
            assertTrue("The in-flight name-index batch must propagate cancellation", cancellationObserved)

            val sidecar = File(File(root, "sqlite-source-index"), "$sourceId-names.sqlite")
            assertTrue(sidecar.isFile)
            val sidecarKey = ExternalSqliteSidecarKeyStore(
                File(root, "sqlite-source-index-keys")
            ).getKeyOrNull("${sourceId}-names") ?: throw AssertionError("Missing name sidecar key")
            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, sidecarKey, null, null).use { indexDb ->
                listOf(
                    "name_row_index",
                    "name_token_index",
                    "name_token_dictionary",
                    "name_token_trigram"
                ).forEach { table ->
                    indexDb.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("Uncommitted $table rows must roll back", 0L, cursor.getLong(0))
                    }
                }
                indexDb.rawQuery("SELECT last_scanned_rows FROM index_state WHERE id = 1", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0L, cursor.getLong(0))
                }
            }

            repository.nameIndexRowObserver = null
            repository.prepareSource(sourceId)
            val ready = room.externalSqliteSourceDao().getById(sourceId)!!
            assertEquals("READY", ready.nameIndexState)
            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, sidecarKey, null, null).use { indexDb ->
                indexDb.rawQuery("SELECT COUNT(*) FROM name_row_index", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1250L, cursor.getLong(0))
                }
                indexDb.rawQuery("SELECT COUNT(*) FROM name_token_index", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertTrue("Resumed name index must contain token postings", cursor.getLong(0) > 0L)
                }
                indexDb.rawQuery("SELECT last_scanned_rows FROM index_state WHERE id = 1", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1250L, cursor.getLong(0))
                }
            }
        } finally {
            if (sourceId > 0L) room.externalSqliteSourceDao().deleteById(sourceId)
            root.deleteRecursively()
        }
    }

    @Test
    fun externalNormalizedSidecarMatchesFormattedArabicIndicPhoneValues() = runBlocking {
        val root = File(context.cacheDir, "external-normalized-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "formatted-source.sqlite")
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.execSQL(
                    "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                    arrayOf("جهة برقم منسق", "+٩٦٧ ٧٧٧-١٢٣-٤٥٦")
                )
            }
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            val sourceId = room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "قاعدة أرقام منسقة",
                    filePath = source.absolutePath,
                    contentHash = "instrumented-formatted-${System.nanoTime()}",
                    fileSizeBytes = source.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone",
                    indexingState = "INDEX_REQUIRED"
                )
            )
            assertTrue(sourceId > 0L)
            repository.buildAuxiliaryIndex(sourceId)
            val engine = SearchEngine(room.directoryDao(), room.exceptionDao(), repository)
            val response = engine.search("777123456", defaultRegion = "YE")
            assertTrue(response.externalPhoneResults.any { it.name == "جهة برقم منسق" })
            room.externalSqliteSourceDao().deleteById(sourceId)
        } finally {
            root.deleteRecursively()
        }
    }


    @Test
    fun externalCallerLookupReturnsMoreThanFiveHundredConflictingNames() = runBlocking {
        val root = File(context.cacheDir, "external-all-conflicts-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, "many-conflicts.sqlite")
        var sourceId = -1L
        try {
            SQLiteDatabase.openOrCreateDatabase(source, null).use { db ->
                db.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.beginTransaction()
                try {
                    for (i in 1..620) {
                        db.execSQL(
                            "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                            arrayOf<Any>("اسم جهة متعارضة $i", "777123456")
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            val repository = ExternalSqliteSourceRepository(context.contentResolver, room, context, root)
            sourceId = room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "مصدر الأسماء المتعارضة",
                    filePath = source.absolutePath,
                    contentHash = "instrumented-all-conflicts-${System.nanoTime()}",
                    fileSizeBytes = source.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone",
                    indexingState = "INDEX_REQUIRED"
                )
            )
            assertTrue(sourceId > 0L)
            repository.buildAuxiliaryIndex(sourceId)

            val engine = SearchEngine(room.directoryDao(), room.exceptionDao(), repository)
            val result = engine.lookupForCaller("777123456", defaultRegion = "YE")

            assertEquals("Every distinct source name must be returned, not truncated at 100 or 500", 620,
                result.namesByFrequency.size)
            assertEquals(620, result.totalMatchingEntries)
            assertEquals(620, result.namesByFrequency.map { it.rawName }.distinct().size)
        } finally {
            if (sourceId > 0L) room.externalSqliteSourceDao().deleteById(sourceId)
            root.deleteRecursively()
        }
    }

}
