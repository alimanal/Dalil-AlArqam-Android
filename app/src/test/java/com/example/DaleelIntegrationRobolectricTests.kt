package com.example

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.dao.DirectoryDao
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.data.repository.SmsArchiveRepository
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
        searchEngine = SearchEngine(db.directoryDao(), db.exceptionDao(), internalDirectoryDao = db.internalDirectoryDao())
        backupEngine = BackupEngine(
            database = db,
            filesDir = tempFolder.newFolder("backup-files"),
            deviceKeyProvider = { ByteArray(32) { 0x42.toByte() } }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `compact import is searchable and caller lookup reads compact relations`() = runBlocking {
        val candidates = listOf(
            ParsedContactCandidate(" محمد أحمد ", "0777123456", "CSV", 2, "الهاتف"),
            ParsedContactCandidate("محمد أحمد", "0777123456", "CSV", 3, "الهاتف"),
            ParsedContactCandidate("محمد  أحمد ⭐", "0777123456", "CSV", 4, "الهاتف"),
            ParsedContactCandidate("جهة بلا رقم", "", "CSV", 5, "الاسم")
        )
        val (_, entries) = importEngine.buildPreview(
            "compact.csv", "compact-uri", ImportSourceType.CSV, 1, candidates
        )
        val result = importEngine.commitCompactImportTransaction(
            "compact.csv", "compact-uri", "compact-content-hash",
            ImportSourceType.CSV, 1, entries
        )

        assertEquals(1L, db.internalDirectoryDao().countPhones())
        assertEquals(2L, db.internalDirectoryDao().countNames())
        assertEquals(1L, db.internalDirectoryDao().countNameOnly())
        assertTrue(db.directoryDao().getAllEntriesSync().isEmpty())

        val phoneResults = searchEngine.search("0777123456").internalDirectoryResults
        assertEquals(2, phoneResults.size)
        assertTrue(phoneResults.any { it.rawName == "محمد أحمد" })
        assertTrue(phoneResults.any { it.rawName == "محمد  أحمد ⭐" })
        assertTrue(phoneResults.all { it.rawPhone == "0777123456" })

        val nameOnlyResults = searchEngine.search("جهة بلا رقم").internalDirectoryResults
        assertEquals(1, nameOnlyResults.size)
        assertEquals("", nameOnlyResults.single().phoneKey)

        val caller = searchEngine.lookupForCaller("0777123456")
        assertEquals(2, caller.namesByFrequency.size)
        assertTrue(caller.namesByFrequency.any { it.rawName == "محمد أحمد" })
        assertEquals(result.sourceId, db.importSourceDao().getAllSync().single().id)
    }

    @Test
    fun nameSearchSkipsInfixScanWhenFtsFillsPageAndKeepsInfixFallbackWhenNeeded() = runBlocking {
        val sourceId = db.importSourceDao().insert(
            ImportSourceEntity(
                fileName = "search-names.csv",
                fileUriHash = "search-names-uri",
                contentHash = "search-names-content",
                sourceType = "CSV",
                sheetOrTableCount = 1,
                totalRecordsImported = 4,
                validPhoneCount = 4,
                invalidPhoneCount = 0,
                nameOnlyCount = 0
            )
        )
        val rawNames = listOf("محمد علي", "محمد أحمد", "محمد صالح", "عبدالرحمن")
        val entries = rawNames.mapIndexed { index, rawName ->
            val normalizedName = ArabicNormalizer.normalize(rawName)
            DirectoryEntryEntity(
                sourceId = sourceId,
                rawName = rawName,
                normalizedName = normalizedName,
                condensedName = ArabicNormalizer.condense(normalizedName),
                rawPhone = "077700000$index",
                normalizedPhone = "+96777700000$index",
                nationalDigits = "77700000$index",
                countryCode = "YE",
                isYemeni = true,
                isInternational = false,
                isValidPhone = true,
                hasPhone = true,
                phoneValidationReason = "",
                sheetOrTableName = "Contacts",
                rowNumber = index + 1,
                sourceColumnName = "Phone",
                recordFingerprint = "name-search-bounded-$index"
            )
        }
        db.directoryDao().insertAll(entries)

        val delegate = db.directoryDao()
        var infixFallbackCalls = 0
        val countedDao = object : DirectoryDao by delegate {
            override suspend fun searchByNormalizedLike(
                normalizedQuery: String,
                condensedQuery: String,
                limit: Int
            ): List<DirectoryEntryWithDetails> {
                infixFallbackCalls++
                return delegate.searchByNormalizedLike(normalizedQuery, condensedQuery, limit)
            }
        }
        val engine = SearchEngine(
            directoryDao = countedDao,
            exceptionDao = db.exceptionDao(),
            internalDirectoryDao = db.internalDirectoryDao()
        )

        // FTS supplies the full requested page, so the legacy infix scan is unnecessary.
        val prefixResponse = engine.search("محمد", limit = 3)
        assertEquals(3, prefixResponse.individualResults.size)
        assertEquals(0, infixFallbackCalls)

        // A mid-token fragment is not an FTS prefix; the infix fallback must still find it.
        val infixResponse = engine.search("رح", limit = 3)
        assertEquals(1, infixResponse.individualResults.size)
        assertEquals("عبدالرحمن", infixResponse.individualResults.single().details.entry.rawName)
        assertEquals(1, infixFallbackCalls)
    }

    @Test
    fun compactImportPreservesMultipleRawPhoneSpellingsForOneCanonicalPhone() = runBlocking {
        val sourceId = db.importSourceDao().insert(
            ImportSourceEntity(
                fileName = "raw-phone-variants.csv",
                fileUriHash = "raw-phone-variants-uri",
                contentHash = "raw-phone-variants-hash",
                sourceType = "CSV",
                sheetOrTableCount = 1,
                totalRecordsImported = 2,
                validPhoneCount = 2,
                invalidPhoneCount = 0,
                nameOnlyCount = 0
            )
        )
        val canonical = "+967777123456"
        db.internalDirectoryDao().insertImportBatch(
            sourceId,
            listOf(
                com.example.data.db.entity.InternalDirectoryImportRow(
                    phoneKey = canonical, rawPhone = "0777123456",
                    nationalDigits = "777123456", countryCode = "YE", isValid = true,
                    rawName = "جهة", normalizedName = "جهة", condensedName = "جهة",
                    createdAt = 1L
                ),
                com.example.data.db.entity.InternalDirectoryImportRow(
                    phoneKey = canonical, rawPhone = "+967 77 712 3456",
                    nationalDigits = "777123456", countryCode = "YE", isValid = true,
                    rawName = "جهة", normalizedName = "جهة", condensedName = "جهة",
                    createdAt = 1L
                )
            )
        )
        val variants = db.openHelper.readableDatabase.query(
            "SELECT rawPhone FROM internal_directory_phone_origins WHERE sourceId = ? AND phoneKey = ? ORDER BY rawPhone",
            arrayOf(sourceId.toString(), canonical)
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        assertEquals(listOf("+967 77 712 3456", "0777123456"), variants)
        assertEquals(1L, db.internalDirectoryDao().countPhones())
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
    fun `retired sqlite row conversion is rejected without changing internal directory`() = runBlocking {
        val sourceFile = tempFolder.newFile("external-only.db")
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { external ->
            external.execSQL("CREATE TABLE contacts (name TEXT, phone TEXT)")
            external.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
            external.execSQL(
                "INSERT INTO contacts(name, phone) VALUES (?, ?)",
                arrayOf("جهة خارجية", "777123456")
            )
        }
        val tables = SqliteDbImporter.inspectDatabase(sourceFile)
        val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
        var rejected = false
        try {
            importEngine.commitStreamingSqliteImport(
                fileName = sourceFile.name,
                fileUriHash = "external-only-uri",
                contentHash = ImportEngine.sha256(sourceFile),
                sourceFile = sourceFile,
                tables = tables,
                config = mapping
            )
        } catch (expected: UnsupportedOperationException) {
            rejected = expected.message?.contains("مصادر خارجية مستقلة") == true
        }
        assertTrue("SQLite-to-internal conversion must remain disabled", rejected)
        assertTrue("External SQLite rows must never be copied into the internal directory",
            db.directoryDao().getAllEntriesSync().isEmpty())
        assertTrue("Rejected conversion must not create an internal import source",
            db.importSourceDao().getAllSync().isEmpty())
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

        val expectedEntryCount = db.directoryDao().getTotalEntriesCountSync()
        assertTrue("The backup fixture must contain imported records", expectedEntryCount >= 2L)
        val outStream = ByteArrayOutputStream()
        val manifest = backupEngine.createEncryptedBackup(outStream, "654321", recKey)
        assertEquals(expectedEntryCount, manifest.entriesCount)
        assertEquals(7, manifest.formatVersion)
        val backupBytes = outStream.toByteArray()
        assertTrue("Encrypted backup must contain payload bytes", backupBytes.isNotEmpty())

        // Wipe DB and verify restore preview & restore
        db.directoryDao().deleteAll()
        db.importSourceDao().deleteAll()
        assertEquals(0, db.directoryDao().getAllEntriesSync().size)

        val preview = backupEngine.inspectAndVerifyBackup(ByteArrayInputStream(backupBytes), "654321", recKey)
        assertEquals(expectedEntryCount, preview.manifest.entriesCount)
        assertTrue(preview.stagedPayloadFile != null)
        backupEngine.restoreVerifiedBackup(preview)
        assertEquals(expectedEntryCount.toInt(), db.directoryDao().getAllEntriesSync().size)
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
    @Test
    fun smsArchiveUsesNativePairIndexesForBothConversationDirections() {
        val senderFirst = db.openHelper.readableDatabase.query(
            """
            EXPLAIN QUERY PLAN
            SELECT id FROM sms_messages
            WHERE archiveId = 1 AND senderNormalized = 'A' AND receiverNormalized = 'B'
            ORDER BY timestampMs ASC, id ASC
            """.trimIndent()
        ).use { cursor ->
            buildList {
                val detail = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) add(cursor.getString(detail))
            }
        }.joinToString(" ")

        val receiverFirst = db.openHelper.readableDatabase.query(
            """
            EXPLAIN QUERY PLAN
            SELECT id FROM sms_messages
            WHERE archiveId = 1 AND receiverNormalized = 'A' AND senderNormalized = 'B'
            ORDER BY timestampMs ASC, id ASC
            """.trimIndent()
        ).use { cursor ->
            buildList {
                val detail = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) add(cursor.getString(detail))
            }
        }.joinToString(" ")

        val nativePairIndexes = listOf(
            "index_sms_messages_archiveId_senderNormalized_receiverNormalized_timestampMs_id",
            "index_sms_messages_archiveId_receiverNormalized_senderNormalized_timestampMs_id"
        )
        assertTrue(
            "Sender-to-receiver lookup must use one of the native pair indexes: $senderFirst",
            nativePairIndexes.any(senderFirst::contains)
        )
        assertTrue(
            "Receiver-to-sender lookup must use one of the native pair indexes: $receiverFirst",
            nativePairIndexes.any(receiverFirst::contains)
        )
        assertFalse("Sender-to-receiver lookup must not scan the SMS table: $senderFirst", senderFirst.contains("SCAN sms_messages"))
        assertFalse("Receiver-to-sender lookup must not scan the SMS table: $receiverFirst", receiverFirst.contains("SCAN sms_messages"))
    }



    @Test
    fun smsCollectionKeepsHandsetsSeparateAndScopesDuplicateDetection() = runBlocking {
        val repository = SmsArchiveRepository(db.smsArchiveDao(), db.internalDirectoryDao())
        val collection = "تفريغات عام 2020"

        val ahmedArchive = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "أحمد",
            ownerPhone = "+967 777 123 456",
            fallbackDisplayName = "ahmed-export"
        )
        val sameAhmedArchive = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "أحمد علي",
            ownerPhone = "0777123456",
            fallbackDisplayName = "ahmed-second-export"
        )
        assertEquals("Phone formatting must resolve to the same handset archive.", ahmedArchive, sameAhmedArchive)

        val saraArchive = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "سارة",
            ownerPhone = "+967771234567",
            fallbackDisplayName = "sara-export"
        )
        assertTrue("Different verified phone numbers must never share an archive.", ahmedArchive != saraArchive)

        val nameOnlyArchive = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "name-only-export"
        )
        val sameNameOnlyArchive = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "another-name-only-export"
        )
        assertEquals("Name-only identity should reuse only the exact owner name.", nameOnlyArchive, sameNameOnlyArchive)

        val sameNameFolderA = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "folder-a",
            ownerFolderKey = "sms-owner-folder:collection-a:owner-a"
        )
        val sameNameFolderB = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "folder-b",
            ownerFolderKey = "sms-owner-folder:collection-a:owner-b"
        )
        val sameNameFolderAAgain = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "folder-a-again",
            ownerFolderKey = "sms-owner-folder:collection-a:owner-a"
        )
        assertTrue("Same-name owners in different physical folders must remain separate.", sameNameFolderA != sameNameFolderB)
        assertEquals("The same no-phone physical folder should reuse its own archive.", sameNameFolderA, sameNameFolderAAgain)

        val folderPathNameOnlyOne = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "year-folder-one",
            allowNameOnlyReuse = false
        )
        val folderPathNameOnlyTwo = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = "صاحب بلا رقم",
            ownerPhone = null,
            fallbackDisplayName = "year-folder-two",
            allowNameOnlyReuse = false
        )
        assertTrue("Folder-based name-only imports without a personal folder must not merge by name.", folderPathNameOnlyOne != folderPathNameOnlyTwo)

        val unknownArchiveOne = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = null,
            ownerPhone = null,
            fallbackDisplayName = "sms-export"
        )
        val unknownArchiveTwo = repository.getOrCreateArchiveForCollection(
            collectionName = collection,
            ownerName = null,
            ownerPhone = null,
            fallbackDisplayName = "sms-export"
        )
        assertTrue("Filename-only exports must not be merged as if the filename were a handset identity.", unknownArchiveOne != unknownArchiveTwo)

        val sourceFileId = repository.registerSourceFile(ahmedArchive, "ahmed.xlsx", "shared-content-hash")
        db.smsArchiveDao().updateFileStats(
            fileId = sourceFileId,
            totalRows = 1,
            importedRows = 1,
            excludedRows = 0,
            invalidRows = 0,
            reviewRows = 0,
            status = "COMPLETED"
        )
        assertTrue(repository.hasCompletedSourceFile(ahmedArchive, "shared-content-hash"))
        assertFalse("The same content hash in another handset archive must remain importable.",
            repository.hasCompletedSourceFile(saraArchive, "shared-content-hash"))
    }

    @Test
    fun smsArchiveRepositoryRejectsMessagesRoutedToAnotherHandsetArchive() = runBlocking {
        val repository = SmsArchiveRepository(db.smsArchiveDao(), db.internalDirectoryDao())
        val firstArchive = repository.getOrCreateArchiveForCollection(
            collectionName = "دفعة اختبار",
            ownerName = "أحمد",
            ownerPhone = "+967777000001",
            fallbackDisplayName = "ahmed"
        )
        val secondArchive = repository.getOrCreateArchiveForCollection(
            collectionName = "دفعة اختبار",
            ownerName = "سارة",
            ownerPhone = "+967777000002",
            fallbackDisplayName = "sara"
        )
        val firstFile = repository.registerSourceFile(firstArchive, "ahmed.xlsx", "ahmed-hash")
        val secondFile = repository.registerSourceFile(secondArchive, "sara.xlsx", "sara-hash")

        val firstMessage = SmsMessageEntity(
            archiveId = firstArchive,
            sourceFileId = firstFile,
            sheetName = "SMS",
            rowNumber = 2,
            senderRaw = "+967777000001",
            receiverRaw = "+967777123456",
            senderNormalized = "+967777000001",
            receiverNormalized = "+967777123456",
            body = "رسالة أحمد",
            timestampMs = 1_700_000_000_000,
            importedAt = 1_700_000_000_000
        )
        val foreignMessage = firstMessage.copy(
            archiveId = secondArchive,
            sourceFileId = secondFile,
            rowNumber = 3,
            body = "رسالة سارة"
        )

        var rejected = false
        try {
            repository.insertMessageBatches(firstArchive, sequenceOf(firstMessage, foreignMessage), batchSize = 10)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("A batch containing another handset's message must be rejected before insertion.", rejected)
        assertTrue("The rejected mixed batch must not partially insert messages.",
            repository.findConversations(firstArchive, "+967777000001").isEmpty())

        repository.insertMessageBatches(firstArchive, sequenceOf(firstMessage), batchSize = 10)
        assertTrue(repository.findConversations(firstArchive, "+967777000001").isNotEmpty())
        assertTrue("Messages must not appear in the other handset archive.",
            repository.findConversations(secondArchive, "+967777000002").isEmpty())
    }

}
