package com.example

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.ImportWorker
import com.example.domain.importer.SqliteColumnInfo
import com.example.domain.importer.SqliteTableInfo
import com.example.domain.importer.estimateSampledSqliteColumnsBytes
import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.ParsedContactCandidate
import com.example.domain.importer.SheetColumnMapping
import com.example.domain.importer.SpreadsheetImporter
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteDbInspectionException
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.search.SearchEngine
import com.example.security.BackupEngine
import com.example.security.MasterKeySealer
import com.example.security.PinVerificationResult
import com.example.security.SecurityManager
import com.example.security.StandardPinResult
import com.example.security.UserAccountManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DaleelIntegrationRobolectricTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: DaleelDatabase
    private lateinit var importEngine: ImportEngine
    private lateinit var searchEngine: SearchEngine
    private lateinit var backupEngine: BackupEngine

    private class JvmAesGcmSealer : MasterKeySealer {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun seal(plaintext: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key)
            val iv = c.iv
            val ct = c.doFinal(plaintext)
            return byteArrayOf(iv.size.toByte()) + iv + ct
        }

        override fun unseal(sealedData: ByteArray): ByteArray {
            val ivLen = sealedData[0].toInt() and 0xFF
            val iv = sealedData.copyOfRange(1, 1 + ivLen)
            val ct = sealedData.copyOfRange(1 + ivLen, sealedData.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return c.doFinal(ct)
        }
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        importEngine = ImportEngine(db)
        searchEngine = SearchEngine(db.directoryDao(), db.exceptionDao())
        backupEngine = BackupEngine(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `phone search prefers indexed prefixes and retains embedded digit fallback`() = runBlocking {
        val candidates = listOf(
            ParsedContactCandidate("جهة البداية", "777123456", "Sheet1", 2, "الهاتف"),
            ParsedContactCandidate("جهة الوسط", "711777123", "Sheet1", 3, "الهاتف")
        )
        val (_, entities) = importEngine.buildPreview(
            "phone-search.csv", "phone-search-uri", ImportSourceType.CSV, 1, candidates
        )
        importEngine.commitImportTransaction(
            "phone-search.csv", "phone-search-uri", "phone-search-hash",
            ImportSourceType.CSV, 1, entities
        )

        val importedEntries = db.directoryDao().getAllEntriesSync()
        val importedSource = db.importSourceDao().getAllSync().single()
        assertEquals(2, importedEntries.size)
        assertTrue(importedEntries.all { it.sourceId == importedSource.id })

        val response = searchEngine.search("77712")
        val names = response.individualResults.map { it.details.entry.rawName }.toSet()
        assertTrue("The indexed prefix match must be returned", "جهة البداية" in names)
        assertTrue("The embedded-digit fallback must remain available", "جهة الوسط" in names)
    }

    @Test
    fun `preview duplicate detection reads matching identities in bounded batches`() = runBlocking {
        val initialCandidates = listOf(
            ParsedContactCandidate("محمد أحمد", "777123456", "Sheet1", 2, "الجوال"),
            ParsedContactCandidate("محمد أحمد", "711654321", "Sheet1", 3, "الجوال")
        )
        val (_, initialEntities) = importEngine.buildPreview(
            "duplicate-source-a.csv", "duplicate-uri-a", ImportSourceType.CSV, 1, initialCandidates
        )
        importEngine.commitImportTransaction(
            "duplicate-source-a.csv", "duplicate-uri-a", "duplicate-hash-a",
            ImportSourceType.CSV, 1, initialEntities
        )

        val repeated = ParsedContactCandidate("محمد أحمد", "777123456", "Sheet1", 2, "الجوال")
        val different = ParsedContactCandidate("محمد أحمد", "773111222", "Sheet1", 4, "الجوال")
        val (summary, entities) = importEngine.buildPreview(
            "duplicate-source-b.csv", "duplicate-uri-b", ImportSourceType.CSV, 1,
            listOf(repeated, different)
        )

        assertEquals(1, summary.duplicateRecordsCount)
        assertEquals(2, entities.size)
    }

    @Test
    fun `duplicates across five files are preserved independently and caller lookup returns all names sorted by frequency`() = runBlocking {
        val files = listOf("f1.csv", "f2.csv", "f3.csv", "f4.csv", "f5.csv")
        files.forEachIndexed { idx, fname ->
            val candidates = listOf(
                ParsedContactCandidate("محمد أحمد", "777123456", "Sheet1", idx + 1, "الجوال"),
                ParsedContactCandidate(if (idx < 2) "أبو أحمد" else "محمد علي", "777123456", "Sheet1", idx + 2, "الجوال")
            )
            val (_, entities) = importEngine.buildPreview(fname, fname, ImportSourceType.CSV, 1, candidates)
            importEngine.commitImportTransaction(fname, fname, fname, ImportSourceType.CSV, 1, entities)
        }

        val allEntries = db.directoryDao().getAllEntriesSync()
        assertEquals(10, allEntries.size) // 5 files * 2 rows each, zero auto-deletion

        val caller = searchEngine.lookupForCaller("777123456")
        assertEquals(3, caller.namesByFrequency.size)
        assertEquals("محمد أحمد", caller.primaryName)
        assertEquals(5, caller.namesByFrequency[0].occurrenceCount)
        assertEquals(3, caller.namesByFrequency[1].occurrenceCount)
        assertEquals("محمد علي", caller.namesByFrequency[1].rawName)
        assertEquals(2, caller.namesByFrequency[2].occurrenceCount)
        assertEquals("أبو أحمد", caller.namesByFrequency[2].rawName)
        assertEquals(10, caller.totalMatchingEntries)
    }

    @Test
    fun `manual column mapping supports multiple phone columns and name-only rows`() = runBlocking {
        val csv = tempFolder.newFile("manual_map.csv")
        csv.writeText(
            "م,الاسم الكامل,الملاحظات,هاتف العمل,هاتف المنزل\n" +
                "1,عبدالرحمن صالح,تجاهل,777000111,733000222\n" +
                "2,مؤسسة الأمل,بدون رقم,,\n",
            Charsets.UTF_8
        )
        val sheets = SpreadsheetImporter.parseCsv(csv)
        val manualMap = listOf(
            SheetColumnMapping(
                sheetOrTableName = "CSV",
                include = true,
                hasHeaderRow = true,
                nameColumnIndex = 1,
                phoneColumnIndices = listOf(3, 4)
            )
        )
        val candidates = importEngine.extractCandidatesFromSheets(sheets, manualMap)
        assertEquals(3, candidates.size) // 2 phones for row 1 + 1 name-only for row 2
        val (preview, entities) = importEngine.buildPreview("manual_map.csv", "uri1", ImportSourceType.CSV, 1, candidates)
        assertEquals(1, preview.nameOnlyRecordsCount)
        importEngine.commitImportTransaction("manual_map.csv", "uri1", "h1", ImportSourceType.CSV, 1, entities)

        val searchResp = searchEngine.search("عبد الرحمن")
        assertTrue(searchResp.individualResults.isNotEmpty())
        assertEquals("عبدالرحمن صالح", searchResp.individualResults.first().details.entry.rawName)
    }

    @Test
    fun `normal phone search includes enabled external sqlite source records`() = runBlocking {
        val externalFile = tempFolder.newFile("external-directory.sqlite")
        SQLiteDatabase.openOrCreateDatabase(externalFile, null).use { externalDb ->
            externalDb.execSQL(
                "CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)"
            )
            externalDb.execSQL(
                "CREATE INDEX idx_contacts_phone ON contacts(phone)"
            )
            externalDb.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("جهة من قاعدة خارجية", "777123456")
            )
            externalDb.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("", "")
            )
        }

        val externalSources = ExternalSqliteSourceRepository(
            contentResolver = context.contentResolver,
            database = db,
            appContext = context,
            filesDir = tempFolder.root
        )
        val registration = externalSources.registerStagedFile(
            stagedFile = externalFile,
            contentHash = "external-fixture-content-hash",
            sizeBytes = externalFile.length(),
            displayName = "قاعدة اختبار خارجية",
            tableName = "contacts",
            nameColumn = "name",
            phoneColumn = "phone"
        )

        externalSources.refreshSourceStatistics(registration.source.id)
        val stats = db.externalSqliteSourceDao().getById(registration.source.id)!!
        assertEquals(2L, stats.sourceRowCount)
        assertEquals(1L, stats.nonEmptyNameCount)
        assertEquals(1L, stats.nonEmptyPhoneCount)

        val normalized = PhoneNormalizer.normalize("+967 777 123 456", "YE")
        val lookupKeys = PhoneNormalizer.externalLookupKeys("+967 777 123 456", normalized)
        val directNativeMatches = com.example.domain.importer.SqliteSourceSearchEngine.exactNameFrequencies(
            file = externalFile, tableName = "contacts", nameColumn = "name",
            valueColumn = "phone", queryText = "777123456", requireIndex = true
        )
        println("EXTERNAL_SQLITE_DIAGNOSTIC normalized=" + normalized + " keys=" + lookupKeys +
            " directNative=" + directNativeMatches + " registration=" +
            db.externalSqliteSourceDao().getById(registration.source.id))

        val externalSearchEngine = SearchEngine(
            db.directoryDao(),
            db.exceptionDao(),
            externalSources
        )
        val response = externalSearchEngine.search("+967 777 123 456", defaultRegion = "YE")
        println("EXTERNAL_SQLITE_SEARCH_DIAGNOSTIC response=" + response.externalPhoneResults +
            " source=" + db.externalSqliteSourceDao().getById(registration.source.id))

        assertTrue("Expected a phone query, got isPhoneQuery=${response.isPhoneQuery}", response.isPhoneQuery)
        assertTrue(
            "External result missing. results=${response.externalPhoneResults}; source=${db.externalSqliteSourceDao().getById(registration.source.id)}",
            response.externalPhoneResults.any {
                it.name == "جهة من قاعدة خارجية" &&
                    it.sourceName == "قاعدة اختبار خارجية"
            }
        )
    }

    @Test
    fun `sidecar preparation calculates source statistics during its count pass`() = runBlocking {
        val stagedDirectory = File(tempFolder.root, "sqlite-sources").apply { mkdirs() }
        val externalFile = File(stagedDirectory, "unindexed-external-directory.sqlite").apply { createNewFile() }
        SQLiteDatabase.openOrCreateDatabase(externalFile, null).use { externalDb ->
            externalDb.execSQL("CREATE TABLE contacts (name TEXT, phone TEXT)")
            externalDb.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("جهة أولى", "777123456")
            )
            externalDb.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("", "")
            )
            externalDb.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("جهة بلا رقم", null)
            )
        }
        val externalSources = ExternalSqliteSourceRepository(
            contentResolver = context.contentResolver,
            database = db,
            appContext = context,
            filesDir = tempFolder.root
        )
        val registration = externalSources.registerStagedFile(
            stagedFile = externalFile,
            contentHash = "unindexed-external-fixture",
            sizeBytes = externalFile.length(),
            displayName = "قاعدة بلا فهرس",
            tableName = "contacts",
            nameColumn = "name",
            phoneColumn = "phone"
        )
        externalSources.prepareSource(registration.source.id)
        val stats = db.externalSqliteSourceDao().getById(registration.source.id)!!
        assertEquals(3L, stats.sourceRowCount)
        assertEquals(2L, stats.nonEmptyNameCount)
        assertEquals(1L, stats.nonEmptyPhoneCount)
        assertEquals("AUXILIARY_READY", stats.indexingState)
    }

    @Test
    fun `external normalized sidecar matches formatted Arabic Indic phone values`() = runBlocking {
        val externalFile = tempFolder.newFile("formatted-external-directory.sqlite")
        SQLiteDatabase.openOrCreateDatabase(externalFile, null).use { externalDb ->
            externalDb.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
            externalDb.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
            externalDb.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("جهة برقم منسق", "+٩٦٧ ٧٧٧-١٢٣-٤٥٦")
            )
        }

        val externalSources = ExternalSqliteSourceRepository(
            contentResolver = context.contentResolver,
            database = db,
            appContext = context,
            filesDir = tempFolder.root
        )
        val registration = externalSources.registerStagedFile(
            stagedFile = externalFile,
            contentHash = "formatted-external-fixture",
            sizeBytes = externalFile.length(),
            displayName = "قاعدة أرقام منسقة",
            tableName = "contacts",
            nameColumn = "name",
            phoneColumn = "phone"
        )
        // Build explicitly in this test; production schedules it only after native exact lookup misses.
        externalSources.buildAuxiliaryIndex(registration.source.id)

        val engine = SearchEngine(db.directoryDao(), db.exceptionDao(), externalSources)
        val response = engine.search("777123456", defaultRegion = "YE")
        assertTrue(response.externalPhoneResults.any { it.name == "جهة برقم منسق" })
    }

    @Test
    fun `first owner setup uses fixed 6644 recovery code`() {
        val isolatedFiles = tempFolder.newFolder("security-fixed-recovery")
        val isolatedContext = object : ContextWrapper(context) {
            override fun getFilesDir() = isolatedFiles
        }
        val manager = SecurityManager(isolatedContext, JvmAesGcmSealer())

        val recoveryCode = manager.setupOwnerPinAndGenerateRecoveryKey("4826")

        assertEquals("6644", recoveryCode)
        assertTrue(manager.verifyRecoveryKeyMatches("6644"))
        assertEquals("6644", manager.getPendingRecoveryKey())
    }

    @Test
    fun `cancel during import transaction rolls back all changes completely`() = runBlocking {
        val candidates = (1..800).map { i ->
            ParsedContactCandidate("جهة $i", "777${100000 + i}", "Sheet1", i, "الرقم")
        }
        val (_, entities) = importEngine.buildPreview("big.csv", "uri_big", ImportSourceType.CSV, 1, candidates)
        val cancelFlag = AtomicBoolean(false)

        try {
            importEngine.commitImportTransaction(
                fileName = "big.csv",
                fileUriHash = "uri_big",
                contentHash = "hash_big",
                sourceType = ImportSourceType.CSV,
                sheetOrTableCount = 1,
                preparedEntries = entities,
                cancelFlag = cancelFlag,
                onProgress = { _, _ -> cancelFlag.set(true) } // Cancel after first chunk!
            )
        } catch (_: Exception) {
            // Expected CancellationException
        }

        assertEquals(0, db.directoryDao().getAllEntriesSync().size)
        assertEquals(0, db.importSourceDao().getAllSync().size)
    }

    @Test
    fun `cancelled streaming sqlite import rolls back rows and source metadata`() = runBlocking {
        val sourceFile = tempFolder.newFile("cancelled_streaming_import.db")
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL(
                "CREATE TABLE contacts (id INTEGER PRIMARY KEY, full_name TEXT NOT NULL, phone_number TEXT NOT NULL)"
            )
            val insert = external.compileStatement(
                "INSERT INTO contacts(id, full_name, phone_number) VALUES (?, ?, ?)"
            )
            external.beginTransaction()
            try {
                for (index in 1..5_000) {
                    insert.clearBindings()
                    insert.bindLong(1, index.toLong())
                    insert.bindString(2, "جهة اختبار $index")
                    insert.bindString(3, "777" + index.toString().padStart(6, '0'))
                    insert.executeInsert()
                }
                external.setTransactionSuccessful()
            } finally {
                insert.close()
                external.endTransaction()
            }
        }

        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
        val cancelFlag = AtomicBoolean(false)
        var cancellationObserved = false
        try {
            importEngine.commitStreamingSqliteImport(
                fileName = "cancelled_streaming_import.db",
                fileUriHash = "cancelled-streaming-uri",
                contentHash = ImportEngine.sha256(sourceFile),
                sourceFile = sourceFile,
                tables = tables,
                config = mapping,
                cancelFlag = cancelFlag,
                onProgress = { _, _ -> cancelFlag.set(true) }
            )
        } catch (_: java.util.concurrent.CancellationException) {
            cancellationObserved = true
        }

        assertTrue("Streaming import should report cancellation", cancellationObserved)
        assertTrue("No streamed rows may remain after rollback", db.directoryDao().getAllEntriesSync().isEmpty())
        assertTrue("The import-source row must roll back with the imported data", db.importSourceDao().getAllSync().isEmpty())
    }

    @Test
    fun `standard user cannot commit import through domain engine`() = runBlocking {
        context.filesDir.resolve("daleel_standard_user_vault.bin").delete()
        val accounts = UserAccountManager(context, JvmAesGcmSealer())
        accounts.activateOwnerSession()
        accounts.configureStandardPin("4826")
        assertTrue(accounts.verifyStandardPin("4826") is StandardPinResult.Success)

        val candidates = listOf(
            ParsedContactCandidate("اختبار صلاحية", "777123456", "Sheet1", 1, "الهاتف")
        )
        val (_, prepared) = importEngine.buildPreview(
            "guard.csv", "guard-uri", ImportSourceType.CSV, 1, candidates
        )
        val protectedEngine = ImportEngine(db, accounts)

        try {
            protectedEngine.commitImportTransaction(
                fileName = "guard.csv",
                fileUriHash = "guard-uri",
                contentHash = "guard-hash",
                sourceType = ImportSourceType.CSV,
                sheetOrTableCount = 1,
                preparedEntries = prepared
            )
            throw AssertionError("Standard user must not be able to import")
        } catch (_: SecurityException) {
            // Expected: the domain engine rejects standard-role writes.
        }
        assertEquals(0, db.directoryDao().getAllEntriesSync().size)
        assertEquals(0, db.importSourceDao().getAllSync().size)
    }

    @Test
    fun `reimport detects added modified and deleted records without automatic deletion`() = runBlocking {
        val initial = listOf(
            ParsedContactCandidate("أحمد", "777111111", "S1", 2, "رقم"),
            ParsedContactCandidate("سالم", "777222222", "S1", 3, "رقم")
        )
        val (_, initialEntities) = importEngine.buildPreview("staff.xlsx", "staff_uri", ImportSourceType.XLSX, 1, initial)
        val exec = importEngine.commitImportTransaction("staff.xlsx", "staff_uri", "h1", ImportSourceType.XLSX, 1, initialEntities)

        val updated = listOf(
            ParsedContactCandidate("أحمد المعدل", "777111111", "S1", 2, "رقم"), // modified row 2
            ParsedContactCandidate("ياسر الجديد", "777333333", "S1", 4, "رقم") // added row 4; row 3 deleted
        )
        val (_, updatedEntities) = importEngine.buildPreview("staff.xlsx", "staff_uri", ImportSourceType.XLSX, 1, updated)
        val diff = importEngine.computeReimportDiff(exec.sourceId, "staff.xlsx", updatedEntities)

        assertEquals(1, diff.addedEntries.size)
        assertEquals(1, diff.modifiedEntries.size)
        assertEquals(1, diff.deletedEntries.size)
        // Before owner approval, DB still contains original 2 records!
        assertEquals(2, db.directoryDao().getEntriesForSourceSync(exec.sourceId).size)

        // Approve additions & modifications, reject deletions
        importEngine.applyApprovedReimportDiff(
            report = diff,
            newContentHash = "h2",
            newSheetCount = 1,
            applyAdditions = true,
            applyModifications = true,
            applyDeletions = false
        )
        val after = db.directoryDao().getEntriesForSourceSync(exec.sourceId)
        assertEquals(3, after.size) // سالم preserved + أحمد المعدل + ياسر الجديد
    }

    @Test
    fun `sqlite db importer inspects and joins many-to-many external database`() = runBlocking {
        val extDbFile = tempFolder.newFile("external_contacts.db")
        SQLiteDatabase.openOrCreateDatabase(extDbFile, null).use { ext ->
            ext.execSQL("PRAGMA foreign_keys=ON;")
            ext.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY, full_name TEXT);")
            ext.execSQL("CREATE TABLE numbers (id INTEGER PRIMARY KEY, phone_number TEXT);")
            ext.execSQL(
                """
                CREATE TABLE people_numbers (
                    person_id INTEGER REFERENCES people(id),
                    number_id INTEGER REFERENCES numbers(id)
                );
                """.trimIndent()
            )
            ext.execSQL("INSERT INTO people VALUES (1, 'ناصر الحداد'), (2, 'مكتبة المعرفة');")
            ext.execSQL("INSERT INTO numbers VALUES (10, '777888999'), (11, '711222444');")
            ext.execSQL("INSERT INTO people_numbers VALUES (1, 10), (1, 11), (2, 10);")
        }

        val tables = SqliteDbImporter.inspectDatabase(extDbFile)
        assertEquals(3, tables.size)
        val suggested = SqliteDbImporter.autoSuggestMapping(tables)
        assertNotNull(suggested)
        assertEquals(SqliteJoinMode.MANY_TO_MANY, suggested!!.joinMode)

        val candidates = SqliteDbImporter.extractCandidates(extDbFile, tables, suggested)
        assertEquals(3, candidates.size)
    }

    @Test
    fun `SQLite text stored as UTF8 and UTF16 BLOB is preserved without dropping values`() {
        val sourceFile = tempFolder.newFile("sqlite_text_blobs.db")
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL("CREATE TABLE contacts (id INTEGER PRIMARY KEY, full_name TEXT, phone_number BLOB)")
            val insert = external.compileStatement(
                "INSERT INTO contacts (full_name, phone_number) VALUES (?, ?)"
            )
            try {
                insert.bindString(1, "اسم عربي")
                insert.bindBlob(2, "777123456".toByteArray(Charsets.UTF_8))
                insert.executeInsert()

                insert.clearBindings()
                insert.bindString(1, "اسم يونيكود")
                val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
                    "711654321".toByteArray(Charsets.UTF_16LE)
                insert.bindBlob(2, utf16)
                insert.executeInsert()
            } finally {
                insert.close()
            }
        }

        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = SqliteMappingConfig(
            joinMode = SqliteJoinMode.SINGLE_TABLE,
            namesTable = "contacts",
            nameColumn = "full_name",
            phonesTable = "contacts",
            phoneColumns = listOf("phone_number")
        )
        val candidates = SqliteDbImporter.extractCandidates(sourceFile, tables, mapping)
        assertEquals(2, candidates.size)
        assertEquals("777123456", candidates[0].rawPhone)
        assertEquals("711654321", candidates[1].rawPhone)
    }

    @Test
    fun `SQLite importer rejects arbitrary binary BLOB instead of silently discarding it`() {
        val sourceFile = tempFolder.newFile("sqlite_binary_blob.db")
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL("CREATE TABLE contacts (id INTEGER PRIMARY KEY, full_name TEXT, phone_number BLOB)")
            val insert = external.compileStatement(
                "INSERT INTO contacts (full_name, phone_number) VALUES (?, ?)"
            )
            try {
                insert.bindString(1, "اسم")
                insert.bindBlob(2, byteArrayOf(0x00, 0xFF.toByte(), 0x01))
                insert.executeInsert()
            } finally {
                insert.close()
            }
        }

        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = SqliteMappingConfig(
            joinMode = SqliteJoinMode.SINGLE_TABLE,
            namesTable = "contacts",
            nameColumn = "full_name",
            phonesTable = "contacts",
            phoneColumns = listOf("phone_number")
        )
        var rejected = false
        try {
            SqliteDbImporter.extractCandidates(sourceFile, tables, mapping)
        } catch (error: SqliteDbInspectionException) {
            rejected = error.message.orEmpty().contains("تجنب فقد")
        }
        assertTrue("Binary BLOB must be reported rather than imported as an empty phone", rejected)
    }

    @Test
    fun `prepared entry import reuses statements for full and final partial batches`() = runBlocking {
        val expectedRecords = 101 // 48 + 48 + 5: exercises statement reuse and the final partial batch.
        val candidates = (1..expectedRecords).map { index ->
            ParsedContactCandidate(
                rawName = "جهة مجهزة $index",
                rawPhone = "777" + (100000 + index),
                sheetOrTableName = "Prepared",
                rowNumber = index,
                sourceColumnName = "الهاتف"
            )
        }
        val (_, preparedEntries) = importEngine.buildPreview(
            fileName = "prepared-batch.csv",
            fileUriHash = "prepared-batch-uri",
            sourceType = ImportSourceType.CSV,
            sheetOrTableCount = 1,
            candidates = candidates
        )

        val result = importEngine.commitImportTransaction(
            fileName = "prepared-batch.csv",
            fileUriHash = "prepared-batch-uri",
            contentHash = "prepared-batch-hash",
            sourceType = ImportSourceType.CSV,
            sheetOrTableCount = 1,
            preparedEntries = preparedEntries
        )

        assertEquals(expectedRecords, result.insertedCount)
        val imported = db.directoryDao().getEntriesForSourceSync(result.sourceId)
        assertEquals(expectedRecords, imported.size)
        assertEquals("جهة مجهزة 1", imported.single { it.rowNumber == 1 }.rawName)
        assertEquals("777100001", imported.single { it.rowNumber == 1 }.rawPhone)
        assertEquals("جهة مجهزة $expectedRecords", imported.single { it.rowNumber == expectedRecords }.rawName)
        assertEquals("777100101", imported.single { it.rowNumber == expectedRecords }.rawPhone)
        assertEquals(1, db.importSourceDao().getAllSync().size)
    }

    @Test
    fun sqliteStreamingImportResumesFromCommittedBatchWithoutPublishingPartialRows() = runBlocking {
        val sourceFile = tempFolder.newFile("resumable_contacts.db")
        val expectedRecords = 4_097
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL(
                "CREATE TABLE contacts (id INTEGER PRIMARY KEY AUTOINCREMENT, full_name TEXT NOT NULL, phone_number TEXT NOT NULL)"
            )
            val insert = external.compileStatement(
                "INSERT INTO contacts (full_name, phone_number) VALUES (?, ?)"
            )
            external.beginTransaction()
            try {
                for (index in 1..expectedRecords) {
                    insert.clearBindings()
                    insert.bindString(1, "جهة استئناف $index")
                    insert.bindString(2, "777${200000 + index}")
                    insert.executeInsert()
                }
                external.setTransactionSuccessful()
            } finally {
                insert.close()
                external.endTransaction()
            }
        }

        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
        val cancelAfterFirstPersistedBatch = AtomicBoolean(false)
        var interrupted = false
        try {
            importEngine.commitStreamingSqliteImport(
                fileName = "resumable_contacts.db",
                fileUriHash = "resumable-uri",
                contentHash = ImportEngine.sha256(sourceFile),
                sourceFile = sourceFile,
                tables = tables,
                config = mapping,
                expectedTotal = expectedRecords,
                cancelFlag = cancelAfterFirstPersistedBatch,
                importTaskId = "resumable-sqlite-worker-task",
                onProgress = { done, _ ->
                    if (done >= 2_048) cancelAfterFirstPersistedBatch.set(true)
                }
            )
        } catch (_: CancellationException) {
            interrupted = true
        }

        assertTrue("The first run should be interrupted after a committed staging batch", interrupted)
        assertTrue(db.directoryDao().getAllEntriesSync().isEmpty())
        assertTrue(db.importSourceDao().getAllSync().isEmpty())

        val resumed = importEngine.commitStreamingSqliteImport(
            fileName = "resumable_contacts.db",
            fileUriHash = "resumable-uri",
            contentHash = ImportEngine.sha256(sourceFile),
            sourceFile = sourceFile,
            tables = tables,
            config = mapping,
            expectedTotal = expectedRecords,
            importTaskId = "resumable-sqlite-worker-task"
        )

        assertEquals(expectedRecords, resumed.insertedCount)
        val published = db.directoryDao().getEntriesForSourceSync(resumed.sourceId)
        assertEquals(expectedRecords, published.size)
        assertEquals("جهة استئناف 1", published.minBy { it.rowNumber }.rawName)
        assertEquals("جهة استئناف $expectedRecords", published.maxBy { it.rowNumber }.rawName)
        assertEquals(1, db.importSourceDao().getAllSync().size)
    }

    @Test
    fun `storage estimate sums the widest sample from every selected phone column`() {
        val table = SqliteTableInfo(
            name = "contacts",
            columns = listOf(
                SqliteColumnInfo("full_name", "TEXT", false),
                SqliteColumnInfo("mobile", "TEXT", false),
                SqliteColumnInfo("work_phone", "TEXT", false)
            ),
            foreignKeys = emptyList(),
            rowCount = -1,
            sampleRows = listOf(
                listOf("محمد", "777", "12345"),
                listOf("عبدالرحمن", "777123456", "12")
            )
        )

        assertEquals(9L * 4L + 5L * 4L,
            estimateSampledSqliteColumnsBytes(table, listOf("mobile", "work_phone")))
        assertEquals(0L, estimateSampledSqliteColumnsBytes(table, listOf("missing")))
    }

    @Test
    fun `sqlite full and no space errors remain recoverable but unrelated errors do not`() {
        assertTrue(
            ImportWorker.isStorageExhaustion(
                android.database.sqlite.SQLiteFullException("database or disk is full")
            )
        )
        assertTrue(ImportWorker.isStorageExhaustion(IllegalStateException("No space left on device")))
        assertTrue(
            ImportWorker.isStorageExhaustion(
                IllegalStateException("wrapped", android.database.sqlite.SQLiteFullException("SQLITE_FULL"))
            )
        )
        assertFalse(ImportWorker.isStorageExhaustion(IllegalStateException("database schema mismatch")))
    }

    @Test
    fun sqliteStreamingPathUsesBoundedBatchesAndImportsAllRows() = runBlocking {
        val sourceFile = tempFolder.newFile("streamed_contacts.db")
        val expectedRecords = 10_000

        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL(
                "CREATE TABLE contacts (id INTEGER PRIMARY KEY AUTOINCREMENT, full_name TEXT NOT NULL, phone_number TEXT NOT NULL)"
            )
            val insert = external.compileStatement(
                "INSERT INTO contacts (full_name, phone_number) VALUES (?, ?)"
            )
            external.beginTransaction()
            try {
                for (index in 1..expectedRecords) {
                    insert.clearBindings()
                    insert.bindString(1, "جهة اتصال $index")
                    insert.bindString(2, "777${100000 + index}")
                    insert.executeInsert()
                }
                external.setTransactionSuccessful()
            } finally {
                insert.close()
                external.endTransaction()
            }
        }

        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))

        var streamedCount = 0
        var largestBatch = 0
        var batchCount = 0
        val readerCount = SqliteDbImporter.forEachCandidateBatch(
            file = sourceFile,
            tables = tables,
            config = mapping,
            batchSize = 73
        ) { batch ->
            streamedCount += batch.size
            largestBatch = maxOf(largestBatch, batch.size)
            batchCount++
        }

        assertEquals(expectedRecords, streamedCount)
        assertEquals(expectedRecords, readerCount)
        assertTrue("A batch exceeded the configured bound: $largestBatch", largestBatch <= 73)
        assertTrue("The fixture should require multiple batches", batchCount > 1)

        val preview = importEngine.buildStreamingSqlitePreview(
            fileName = "streamed_contacts.db",
            fileUriHash = "streamed-uri",
            file = sourceFile,
            tables = tables,
            config = mapping
        )
        assertEquals(expectedRecords, preview.totalDetectedRecords)
        assertEquals(-1, preview.duplicateRecordsCount)

        val importStages = mutableListOf<String>()
        val importStartedAt = System.nanoTime()
        val result = importEngine.commitStreamingSqliteImport(
            fileName = "streamed_contacts.db",
            fileUriHash = "streamed-uri",
            contentHash = ImportEngine.sha256(sourceFile),
            sourceFile = sourceFile,
            tables = tables,
            config = mapping,
            expectedTotal = expectedRecords,
            onStage = { importStages += it },
            importTaskId = "test-sqlite-worker-task"
        )
        assertTrue(importStages.any { it.contains("إعادة بناء فهارس البحث") })
        assertEquals("اكتمل الاستيراد بنجاح.", importStages.last())
        val importElapsedMs = (System.nanoTime() - importStartedAt) / 1_000_000L
        val throughput = (expectedRecords * 1000L) / importElapsedMs.coerceAtLeast(1L)
        println("SQLITE_IMPORT_BENCHMARK records=$expectedRecords elapsedMs=$importElapsedMs recordsPerSecond=$throughput")
        assertEquals(expectedRecords, result.insertedCount)
        // Simulate process death after Room commits but before WorkManager records success.
        val retryResult = importEngine.commitStreamingSqliteImport(
            fileName = "streamed_contacts.db",
            fileUriHash = "streamed-uri",
            contentHash = ImportEngine.sha256(sourceFile),
            sourceFile = sourceFile,
            tables = tables,
            config = mapping,
            expectedTotal = expectedRecords,
            importTaskId = "test-sqlite-worker-task"
        )
        assertEquals(result.sourceId, retryResult.sourceId)
        assertEquals(result.insertedCount, retryResult.insertedCount)
        val importedRows = db.directoryDao().getEntriesForSourceSync(result.sourceId)
        assertEquals(expectedRecords, importedRows.size)
        // 10,000 is not divisible by the 48-row SQL statement size: the final
        // partial statement must also be rebound and executed without stale values.
        assertEquals(16, expectedRecords % 48)
        val firstRow = importedRows.single { it.rowNumber == 1 }
        val lastRow = importedRows.single { it.rowNumber == expectedRecords }
        assertEquals("جهة اتصال 1", firstRow.rawName)
        assertEquals("777100001", firstRow.rawPhone)
        assertEquals("جهة اتصال $expectedRecords", lastRow.rawName)
        assertEquals("777110000", lastRow.rawPhone)
        assertEquals(1, db.importSourceDao().getAllSync().size)
    }

    @Test
    fun `sqlite import preserves source text exactly and rebuilds search indexes`() = runBlocking {
        val sourceFile = tempFolder.newFile("raw_values.db")
        val originalName = "  أَحْمَد   علي  "
        val originalPhone = " ٠٧٧٧١٢٣٤٥٦ "

        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL(
                "CREATE TABLE contacts (id INTEGER PRIMARY KEY, full_name TEXT, phone_number TEXT)"
            )
            external.execSQL(
                "INSERT INTO contacts (id, full_name, phone_number) VALUES (1, ?, ?)",
                arrayOf(originalName, originalPhone)
            )
        }

        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = com.example.domain.importer.SqliteMappingConfig(
            joinMode = SqliteJoinMode.SINGLE_TABLE,
            namesTable = "contacts",
            nameColumn = "full_name",
            phonesTable = "contacts",
            phoneColumns = listOf("phone_number")
        )

        val result = importEngine.commitStreamingSqliteImport(
            fileName = "raw_values.db",
            fileUriHash = "raw-values-uri",
            contentHash = ImportEngine.sha256(sourceFile),
            sourceFile = sourceFile,
            tables = tables,
            config = mapping
        )

        assertEquals(1, result.insertedCount)
        val imported = db.directoryDao().getEntriesForSourceSync(result.sourceId).single()
        assertEquals("The imported raw name must not be trimmed or normalized", originalName, imported.rawName)
        assertEquals("The imported raw phone must preserve Arabic digits and spaces", originalPhone, imported.rawPhone)
        assertEquals("phone_number", imported.sourceColumnName)
        assertEquals(
            "Fingerprint must remain byte-for-byte compatible with the legacy pipe-delimited UTF-8 input",
            "0eb4eda9294018439bde6d727d3162c28027e74fb7d71e2a25d7904063731069",
            imported.recordFingerprint
        )
        assertEquals("احمد علي", imported.normalizedName)
        assertEquals("+967777123456", imported.normalizedPhone)

        val writable = db.openHelper.writableDatabase
        writable.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND tbl_name='directory_entries' AND sql IS NOT NULL"
        ).use { cursor ->
            assertTrue("Room indexes must be restored after bulk import", cursor.moveToFirst() && cursor.getInt(0) > 0)
        }
        writable.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND tbl_name='directory_entries' AND name LIKE 'room_fts_content_sync_directory_entries_fts_%'"
        ).use { cursor ->
            assertTrue("Room FTS triggers must be restored after bulk import", cursor.moveToFirst() && cursor.getInt(0) > 0)
        }

        val search = searchEngine.search("احمد")
        assertTrue("FTS must find rows after the one-time rebuild", search.individualResults.any {
            it.details.entry.rawName == originalName
        })
    }

    @Test
    fun `security manager enforces 6 digit pin 5 attempt lockout recovery reset and encrypted backup roundtrip`() = runBlocking {
        val secDir = tempFolder.newFolder("sec")
        val secContext = object : android.content.ContextWrapper(context) {
            override fun getFilesDir() = secDir
        }
        val secMgr = SecurityManager(secContext, JvmAesGcmSealer())
        val recKey = secMgr.setupOwnerPinAndGenerateRecoveryKey("123456")
        assertTrue(secMgr.isOwnerConfigured())

        // 5 failed attempts trigger lockout
        for (i in 1..4) {
            val res = secMgr.verifyOwnerPin("000000", nowMs = 10_000L)
            assertTrue(res is PinVerificationResult.WrongPin)
        }
        val locked = secMgr.verifyOwnerPin("000000", nowMs = 10_000L)
        assertTrue(locked is PinVerificationResult.LockedOut)

        // Manual lock
        secMgr.lockUiManually()
        assertTrue(secMgr.securityState.value.isAppManuallyLocked)

        // Reset PIN with recovery key
        assertTrue(secMgr.verifyRecoveryKeyAndResetPin(recKey, "654321"))
        assertTrue(secMgr.verifyOwnerPin("654321") is PinVerificationResult.Success)

        // Seed data and test encrypted backup + cross-device restore
        val candidates = listOf(
            ParsedContactCandidate("العميد للاتصالات", "777900800", "S1", 1, "الرقم"),
            ParsedContactCandidate("غير صالح", "123", "S1", 2, "الرقم")
        )
        val (_, entities) = importEngine.buildPreview("bak_src.csv", "u", ImportSourceType.CSV, 1, candidates)
        importEngine.commitImportTransaction("bak_src.csv", "u", "h", ImportSourceType.CSV, 1, entities)

        val outStream = ByteArrayOutputStream()
        val manifest = backupEngine.createEncryptedBackup(outStream, "654321", recKey)
        assertEquals(2L, manifest.entriesCount)
        assertEquals(2, manifest.formatVersion)
        val backupBytes = outStream.toByteArray()

        // Wipe DB and verify restore preview & restore
        db.directoryDao().deleteAll()
        db.importSourceDao().deleteAll()
        assertEquals(0, db.directoryDao().getAllEntriesSync().size)

        val preview = backupEngine.inspectAndVerifyBackup(ByteArrayInputStream(backupBytes), "654321", recKey)
        assertEquals(2L, preview.manifest.entriesCount)
        assertTrue(preview.stagedPayloadFile != null)
        backupEngine.restoreVerifiedBackup(preview)
        assertEquals(2, db.directoryDao().getAllEntriesSync().size)
    }

    @Test
    fun `streaming backup uses staged JSONL and can be canceled without retaining the temporary file`() = runBlocking {
        val sourceId = db.importSourceDao().insert(
            ImportSourceEntity(
                fileName = "streaming-backup.csv",
                fileUriHash = "streaming-backup-uri",
                contentHash = "streaming-backup-hash",
                sourceType = "CSV",
                sheetOrTableCount = 1,
                totalRecordsImported = 2,
                validPhoneCount = 2,
                invalidPhoneCount = 0,
                nameOnlyCount = 0
            )
        )
        val candidates = listOf(
            ParsedContactCandidate("سجل أرشيف 1", "777123456", "Sheet1", 1, "الهاتف"),
            ParsedContactCandidate("سجل أرشيف 2", "711654321", "Sheet1", 2, "الهاتف")
        )
        val (_, entries) = importEngine.buildPreview(
            "streaming-backup.csv", "streaming-backup-uri", ImportSourceType.CSV, 1, candidates
        )
        db.directoryDao().insertAll(entries.map { it.copy(sourceId = sourceId) })

        val output = ByteArrayOutputStream()
        val manifest = backupEngine.createEncryptedBackup(output, "654321", "RECOVERY-KEY")
        assertEquals(2L, manifest.entriesCount)
        val preview = backupEngine.inspectAndVerifyBackup(
            ByteArrayInputStream(output.toByteArray()),
            "654321",
            "RECOVERY-KEY"
        )
        val stagedPath = preview.stagedPayloadFile
        assertTrue(stagedPath != null)
        assertTrue(java.io.File(stagedPath!!).isFile)
        backupEngine.disposePreview(preview)
        assertFalse(java.io.File(stagedPath).exists())
    }

    @Test
    fun `search performance benchmark on 10000 records completes well under 1 second`() = runBlocking {
        val srcId = db.importSourceDao().insert(
            ImportSourceEntity(
                fileName = "perf_10k.xlsx",
                fileUriHash = "perf_uri",
                contentHash = "perf_hash",
                sourceType = "XLSX",
                sheetOrTableCount = 1,
                totalRecordsImported = 10_000,
                validPhoneCount = 10_000,
                invalidPhoneCount = 0,
                nameOnlyCount = 0
            )
        )
        val batch = ArrayList<DirectoryEntryEntity>(10_000)
        for (i in 1..10_000) {
            val rawName = if (i == 7777) "أحمد عبدالله المنصور" else "عميل رقم $i محمد"
            val rawPhone = "77${(1000000 + i)}"
            val (normName, condName) = ArabicNormalizer.normalizeAndCondense(rawName)
            val phone = PhoneNormalizer.normalize(rawPhone, "YE")
            batch.add(
                DirectoryEntryEntity(
                    sourceId = srcId,
                    rawName = rawName,
                    normalizedName = normName,
                    condensedName = condName,
                    rawPhone = rawPhone,
                    normalizedPhone = phone.normalizedPhone,
                    nationalDigits = phone.nationalDigits,
                    countryCode = phone.countryCode,
                    isYemeni = true,
                    isInternational = false,
                    isValidPhone = true,
                    hasPhone = true,
                    phoneValidationReason = "VALID",
                    sheetOrTableName = "Sheet1",
                    rowNumber = i,
                    sourceColumnName = "الجوال",
                    recordFingerprint = "fp_$i"
                )
            )
        }
        batch.chunked(1000).forEach { db.directoryDao().insertAll(it) }

        val nameSearch = searchEngine.search("احمد عبد الله")
        assertTrue(nameSearch.individualResults.any { it.details.entry.rawName == "أحمد عبدالله المنصور" })
        assertTrue("Name search took ${nameSearch.elapsedMillis}ms (>1000ms)", nameSearch.elapsedMillis < 1000L)

        val phoneSearch = searchEngine.search("771007777")
        assertTrue(phoneSearch.individualResults.isNotEmpty())
        assertTrue("Phone search took ${phoneSearch.elapsedMillis}ms (>1000ms)", phoneSearch.elapsedMillis < 1000L)

        val fuzzySearch = searchEngine.search("المنصو")
        assertTrue(fuzzySearch.individualResults.isNotEmpty())
        assertTrue("Fuzzy search took ${fuzzySearch.elapsedMillis}ms (>1000ms)", fuzzySearch.elapsedMillis < 1000L)
    }
}
