package com.example

import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.search.SearchEngine
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteSourceFileStore
import com.example.domain.importer.NativeRarExtractor
import com.example.domain.importer.mapWithConcurrencyLimit
import android.content.Context
import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.data.db.entity.ExternalSqliteMappingEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.util.Collections
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import com.example.domain.normalization.PhoneNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalSqliteSourceRepositoryTests {


    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun externalLookupKeysIncludeDigitsOnlyFormForFormattedArabicPhone() {
        val normalized = PhoneNormalizer.normalize("٧٧١٢٣٤٥٦٧", "YE")
        val keys = PhoneNormalizer.externalLookupKeys("+967 77-123-4567", normalized)
        assertEquals(true, keys.contains("967771234567"))
        assertEquals(true, keys.contains("771234567"))
    }

    @Test
    fun missingSidecarAlwaysResetsSavedCheckpoint() {
        assertEquals(
            null,
            ExternalSqliteSourceRepository.checkpointForExistingIndex(
                sidecarExists = false,
                savedCheckpoint = 9_000_000L
            )
        )
    }

    @Test
    fun existingSidecarPreservesCommittedCheckpoint() {
        assertEquals(
            9_000_000L,
            ExternalSqliteSourceRepository.checkpointForExistingIndex(
                sidecarExists = true,
                savedCheckpoint = 9_000_000L
            )
        )
    }

    @Test
    fun newSidecarStartsWithoutCheckpoint() {
        assertEquals(
            null,
            ExternalSqliteSourceRepository.checkpointForExistingIndex(
                sidecarExists = true,
                savedCheckpoint = null
            )
        )
    }


    @Test
    fun nameSidecarBuildIsLazyUntilNameSearchRequestsIt() {
        assertEquals(
            false,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = false,
                hasStructuralSidecar = false,
                state = "PENDING"
            )
        )
        assertEquals(
            true,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = false,
                hasStructuralSidecar = false,
                state = "REQUESTED"
            )
        )
        assertEquals(
            true,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = false,
                hasStructuralSidecar = true,
                state = "PENDING"
            )
        )
        assertEquals(
            false,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = true,
                hasStructuralSidecar = true,
                state = "BUILDING"
            )
        )
    }

    @Test
    fun dictionaryLookupRequiresSingleColumnUniqueTokenIndex() {
        android.database.sqlite.SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE name_token_dictionary(token TEXT NOT NULL UNIQUE)")
            assertEquals(true, ExternalSqliteSourceRepository.hasUniqueTokenDictionaryIndex(db))

            db.execSQL("DROP TABLE name_token_dictionary")
            db.execSQL("CREATE TABLE name_token_dictionary(token TEXT NOT NULL)")
            db.execSQL("CREATE INDEX idx_dictionary_token ON name_token_dictionary(token)")
            assertEquals(false, ExternalSqliteSourceRepository.hasUniqueTokenDictionaryIndex(db))

            db.execSQL("DROP INDEX idx_dictionary_token")
            db.execSQL("ALTER TABLE name_token_dictionary ADD COLUMN locale TEXT NOT NULL DEFAULT 'ar'")
            db.execSQL("CREATE UNIQUE INDEX idx_dictionary_composite ON name_token_dictionary(token, locale)")
            assertEquals(false, ExternalSqliteSourceRepository.hasUniqueTokenDictionaryIndex(db))
        }
    }


    @Test
    fun nameSearchDoesNotRequireAnIndexOnProjectedPhoneColumn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-name-search-unindexed-phone.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_name_only ON contacts(name)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES('أحمد علي', '777123')")
            }
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "مصدر اختبار",
                        filePath = sourceFile.absolutePath,
                        contentHash = "name-search-unindexed-phone",
                        fileSizeBytes = sourceFile.length(),
                        tableName = "contacts",
                        nameColumn = "name",
                        phoneColumn = "phone",
                        phoneColumnsJson = """["phone"]"""
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-name-search-files").apply { mkdirs() }
                )
                val results = repository.searchEnabledName("أحمد")
                assertEquals(1, results.size)
                assertEquals("أحمد علي", results.single().name)
                assertEquals("777123", results.single().phone)
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun exactPhoneLookupChecksEverySelectedPhoneColumn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-multi-phone-columns.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone_a TEXT, phone_b TEXT)")
                db.execSQL("CREATE INDEX idx_contacts_phone_a ON contacts(phone_a)")
                db.execSQL("CREATE INDEX idx_contacts_phone_b ON contacts(phone_b)")
                db.execSQL("INSERT INTO contacts(name, phone_a, phone_b) VALUES('محمد', '777123', '700456')")
            }
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                val sourceId = room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "مصدر أعمدة متعددة",
                        filePath = sourceFile.absolutePath,
                        contentHash = "multi-phone-columns",
                        fileSizeBytes = sourceFile.length(),
                        tableName = "contacts",
                        nameColumn = "name",
                        phoneColumn = "phone_a",
                        phoneColumnsJson = """["phone_a","phone_b"]"""
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-multi-phone-files").apply { mkdirs() }
                )
                val results = repository.lookupEnabledExactPhone(listOf("700456"))
                assertEquals(1, results.size)
                assertEquals("محمد", results.single().name)
                assertEquals(1L, results.single().occurrences)

                repository.refreshSourceStatistics(sourceId)
                val sourceStats = room.externalSqliteSourceDao().getById(sourceId)!!
                assertEquals("READY", sourceStats.statisticsState)
                assertEquals(1L, sourceStats.sourceRowCount)
                assertEquals(1L, sourceStats.nonEmptyNameCount)
                assertEquals(2L, sourceStats.nonEmptyPhoneCount)
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }


    @Test
    fun storesMultipleLogicalMappingsForOneExternalDatabaseFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-multi-table-mappings.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE people(person_id INTEGER PRIMARY KEY, display_name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE numbers(number_id INTEGER PRIMARY KEY, person_ref INTEGER NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_numbers_phone ON numbers(phone)")
                db.execSQL("CREATE INDEX idx_numbers_person_ref ON numbers(person_ref)")
                db.execSQL("CREATE INDEX idx_people_person_id ON people(person_id)")
                db.execSQL("CREATE INDEX idx_people_display_name ON people(display_name)")
                db.execSQL("INSERT INTO people(person_id, display_name) VALUES(1, 'محمد')")
                db.execSQL("INSERT INTO numbers(number_id, person_ref, phone) VALUES(1, 1, '777123')")
            }
            val originalSize = sourceFile.length()
            val originalHash = sha256(sourceFile)
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                val sourceId = room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "قاعدة متعددة الجداول",
                        filePath = sourceFile.absolutePath,
                        contentHash = "multi-table-mapping-test",
                        fileSizeBytes = originalSize,
                        tableName = "people",
                        nameColumn = "display_name",
                        phoneColumn = "phone"
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-multi-table-mapping-store").apply { mkdirs() }
                )
                val mappingId = repository.saveMappingConfig(
                    sourceId,
                    SqliteMappingConfig(
                        joinMode = SqliteJoinMode.ONE_TO_MANY,
                        namesTable = "people",
                        nameColumn = "display_name",
                        namesJoinKeyColumn = "person_id",
                        phonesTable = "numbers",
                        phoneColumns = listOf("phone"),
                        phonesJoinKeyColumn = "person_ref"
                    )
                )
                val mappings = repository.getMappingConfigs(sourceId)
                assertEquals(true, mappingId > 0L)
                assertEquals(1, mappings.size)
                assertEquals(SqliteJoinMode.ONE_TO_MANY, mappings.single().joinMode)
                assertEquals("people", mappings.single().namesTable)
                assertEquals("numbers", mappings.single().phonesTable)
                assertEquals(listOf("phone"), mappings.single().phoneColumns)
                // The legacy source row deliberately points at a phone column absent from
                // the names table. Preparation must validate the logical mapping instead.
                repository.prepareSource(sourceId)
                val prepared = room.externalSqliteSourceDao().getById(sourceId)!!
                assertEquals("READY", prepared.indexingState)
                assertEquals("NATIVE_READY", prepared.nameIndexState)
                val lookup = repository.lookupEnabledExactPhone(listOf("777123"))
                assertEquals(1, lookup.size)
                assertEquals("محمد", lookup.single().name)
                assertEquals(1L, lookup.single().occurrences)
                val nameMatches = repository.searchEnabledName("محمد")
                assertEquals(1, nameMatches.size)
                assertEquals("777123", nameMatches.single().phone)
                assertEquals(originalSize, sourceFile.length())
                assertEquals(originalHash, sha256(sourceFile))
                assertEquals(listOf("numbers", "people"), SQLiteDatabase.openDatabase(
                    sourceFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY
                ).use { db ->
                    db.rawQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('people','numbers') ORDER BY name",
                        null
                    ).use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
                })
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }
    @Test
    fun comprehensiveRegistrationRemainsReadOnlyWithoutContactMappingsOrPhoneIndexes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "explorer-only-registration.db")
        sourceFile.delete()
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
            db.execSQL("CREATE TABLE contacts(id INTEGER PRIMARY KEY, phones TEXT, name TEXT)")
            db.execSQL("CREATE INDEX idx_contacts_phones ON contacts(phones)")
            db.execSQL("INSERT INTO contacts VALUES(1, '777123456', 'Test Person')")
            db.execSQL("CREATE TABLE metadata(row_data_id INTEGER, payload TEXT)")
            db.execSQL("CREATE INDEX idx_metadata_row_data ON metadata(row_data_id)")
            db.execSQL("INSERT INTO metadata VALUES(1, 'linked payload')")
        }
        val originalHash = sha256(sourceFile)
        val originalSize = sourceFile.length()
        val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val repository = ExternalSqliteSourceRepository(
                context.contentResolver,
                room,
                context,
                File(context.cacheDir, "explorer-only-registration-store").apply { mkdirs() }
            )
            val registration = repository.registerExplorerOnlyStagedFile(
                stagedFile = sourceFile,
                contentHash = originalHash,
                sizeBytes = originalSize,
                displayName = sourceFile.name
            )
            val saved = room.externalSqliteSourceDao().getById(registration.source.id)!!
            assertEquals(ExternalSqliteSourceRepository.ALL_TABLES_READ_ONLY_MARKER, saved.tableName)
            assertTrue(saved.nameColumn.isEmpty())
            assertTrue(saved.phoneColumn.isEmpty())
            assertEquals("[]", saved.phoneColumnsJson)
            assertEquals("NOT_REQUIRED", saved.indexingState)
            assertEquals("NOT_REQUIRED", saved.nameIndexState)
            assertTrue(repository.getMappingConfigs(saved.id).isEmpty())

            repository.prepareSource(saved.id)
            repository.refreshSourceStatistics(saved.id)
            assertEquals("NOT_REQUIRED", room.externalSqliteSourceDao().getById(saved.id)!!.indexingState)
            assertEquals("NOT_REQUIRED", room.externalSqliteSourceDao().getById(saved.id)!!.statisticsState)
            assertTrue(repository.lookupEnabledExactPhone(listOf("777123456")).isEmpty())

            val schema = com.example.domain.importer.ExternalSqliteExplorerRepository.inspect(saved)
            assertEquals(setOf("contacts", "metadata"), schema.tables.map { it.name }.toSet())
            assertEquals(originalSize, sourceFile.length())
            assertEquals(originalHash, sha256(sourceFile))
        } finally {
            room.close()
            sourceFile.delete()
        }
    }

    @Test
    fun actualExternalPreviewMapsOnlyTwoHundredRowsFromTenThousandRowDatabase() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceDirectory = File(context.cacheDir, "sqlite-sources").apply { mkdirs() }
        val sourceFile = File(sourceDirectory, "external-preview-${UUID.randomUUID()}.db")
        val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.beginTransaction()
                try {
                    val insert = db.compileStatement(
                        "INSERT INTO contacts(id, name, phone) VALUES (?, ?, ?)"
                    )
                    try {
                        for (id in 1..10_000) {
                            insert.clearBindings()
                            insert.bindLong(1, id.toLong())
                            insert.bindString(2, "Person-$id")
                            insert.bindString(3, "777" + id.toString().padStart(6, '0'))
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
            val tables = SqliteDbImporter.inspectDatabase(sourceFile)
            val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
            val preview = ImportEngine(room).buildStreamingSqlitePreview(
                fileName = sourceFile.name,
                fileUriHash = "content://test/external-preview",
                file = sourceFile,
                tables = tables,
                config = mapping
            )

            assertEquals(10_000L, preview.sourceRowsCount)
            assertEquals(true, preview.isSampledPreview)
            assertEquals(
                "The external preview must process only its bounded 200-row sample, not every source row.",
                200,
                preview.totalDetectedRecords
            )
            assertEquals(15, preview.sampleRows.size)

            val repository = ExternalSqliteSourceRepository(
                context.contentResolver, room, context, context.cacheDir
            )
            val registration = repository.registerStagedFile(
                stagedFile = sourceFile,
                contentHash = sha256(sourceFile),
                sizeBytes = sourceFile.length(),
                displayName = sourceFile.name,
                tableName = mapping.namesTable,
                nameColumn = mapping.nameColumn,
                phoneColumn = mapping.phoneColumns.first(),
                phoneColumns = mapping.phoneColumns
            )
            repository.saveMappingConfig(registration.source.id, mapping)
            repository.prepareSource(registration.source.id)
            val savedSource = room.externalSqliteSourceDao().getById(registration.source.id)!!
            assertEquals(
                "Registration and native-index verification must not run the full aggregate statistics scan.",
                "PENDING",
                savedSource.statisticsState
            )
            assertEquals(0L, savedSource.sourceRowCount)
        } finally {
            room.close()
            sourceFile.delete()
        }
    }

    @Test
    fun registersEightRarExternalSqliteSourcesWithAtMostFourConcurrentWorkers() = runBlocking {
        assumeTrue("Native archive extraction is verified in Android instrumentation tests.", NativeRarExtractor.isAvailable())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixtureDirectory = File(context.cacheDir, "rar-source-fixtures").apply { mkdirs() }
        val sourceFiles = (1..8).map { index ->
            File(fixtureDirectory, "rar-source-$index.db").also { file ->
                SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                    db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone TEXT NOT NULL)")
                    db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                    db.execSQL(
                        "INSERT INTO contacts(name, phone) VALUES(?, ?)",
                        arrayOf("Name-$index", "77700000$index")
                    )
                }
            }
        }
        val archiveUris = sourceFiles.mapIndexed { index, source ->
            val archive = RarTestFixtures.rar4Stored("nested/parallel-$index.db", source.readBytes())
            Uri.fromFile(File(fixtureDirectory, "parallel-rar-$index.bin").apply { writeBytes(archive) })
        }
        val store = SqliteSourceFileStore(context.contentResolver, context.cacheDir)
        val stagedFiles = Collections.synchronizedList(mutableListOf<File>())
        val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val repository = ExternalSqliteSourceRepository(
                context.contentResolver,
                room,
                context,
                context.cacheDir
            )
            val activeWorkers = AtomicInteger(0)
            val peakWorkers = AtomicInteger(0)

            val registrations = archiveUris.mapWithConcurrencyLimit(maxConcurrency = 4) { uri ->
                val active = activeWorkers.incrementAndGet()
                peakWorkers.updateAndGet { previous -> maxOf(previous, active) }
                try {
                    delay(40)
                    val staged = store.stage(uri)
                    stagedFiles += staged.file
                    val tables = SqliteDbImporter.inspectDatabase(staged.file)
                    val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
                    require(mapping.phoneColumns.isNotEmpty())
                    val registration = repository.registerStagedFile(
                        stagedFile = staged.file,
                        contentHash = staged.sha256,
                        sizeBytes = staged.sizeBytes,
                        displayName = uri.lastPathSegment.orEmpty().removeSuffix(".bin") + ".rar",
                        tableName = mapping.namesTable,
                        nameColumn = mapping.nameColumn,
                        phoneColumn = mapping.phoneColumns.first(),
                        phoneColumns = mapping.phoneColumns
                    )
                    repository.saveMappingConfig(registration.source.id, mapping)
                    repository.prepareSource(registration.source.id)
                    registration
                } finally {
                    activeWorkers.decrementAndGet()
                }
            }

            assertEquals(8, registrations.size)
            assertEquals(8, registrations.map { it.source.id }.distinct().size)
            assertEquals(4, peakWorkers.get())
            assertEquals(0, activeWorkers.get())
            assertEquals(8, stagedFiles.size)
        } finally {
            room.close()
            stagedFiles.forEach { store.delete(it) }
            sourceFiles.forEach { it.delete() }
            fixtureDirectory.deleteRecursively()
        }
    }

    @Test
    fun integerPrimaryKeyPhoneColumnIsRecognizedAsNativeLookupIndex() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-integer-primary-phone.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(number INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                db.execSQL("INSERT INTO contacts(number, name) VALUES(777123456, 'سالم')")
            }
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-integer-primary-store").apply { mkdirs() }
                )
                val registration = repository.registerStagedFile(
                    stagedFile = sourceFile,
                    contentHash = sha256(sourceFile),
                    sizeBytes = sourceFile.length(),
                    displayName = "قاعدة مفتاح رقم أساسي",
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "number"
                )
                assertEquals("READY", registration.source.indexingState)
                repository.prepareSource(registration.source.id)
                val page = repository.searchPage(registration.source.id, "777123456")
                assertEquals(1, page.rows.size)
                assertEquals("سالم", page.rows.single().name)

                // Caller-ID lookup must accept SQLite's native INTEGER PRIMARY KEY path too.
                val exactMatches = repository.lookupEnabledExactPhone(listOf("777123456"))
                assertEquals(1, exactMatches.size)
                assertEquals("سالم", exactMatches.single().name)
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun singleTableMappingWithoutNameIndexStillAllowsIndexedPhoneLookup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-phone-index-only.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE nambers_thabeet(names TEXT, phone TEXT)")
                db.execSQL("CREATE INDEX idx_nambers_phone ON nambers_thabeet(phone)")
                db.execSQL("INSERT INTO nambers_thabeet(names, phone) VALUES('محمد', '777123456')")
            }
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                val sourceId = room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "قاعدة بلا فهرس أسماء",
                        filePath = sourceFile.absolutePath,
                        contentHash = "phone-index-only-test",
                        fileSizeBytes = sourceFile.length(),
                        tableName = "nambers_thabeet",
                        nameColumn = "names",
                        phoneColumn = "phone"
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-phone-index-only-store").apply { mkdirs() }
                )
                val mappingId = repository.saveMappingConfig(
                    sourceId,
                    SqliteMappingConfig(
                        joinMode = SqliteJoinMode.SINGLE_TABLE,
                        namesTable = "nambers_thabeet",
                        nameColumn = "names",
                        phoneColumns = listOf("phone")
                    )
                )
                assertEquals(true, mappingId > 0L)

                repository.prepareSource(sourceId)
                val prepared = room.externalSqliteSourceDao().getById(sourceId)!!
                assertEquals("READY", prepared.indexingState)
                assertEquals("NO_NATIVE_INDEX", prepared.nameIndexState)

                repository.refreshSourceStatistics(sourceId)
                val withStats = room.externalSqliteSourceDao().getById(sourceId)!!
                assertEquals("READY", withStats.statisticsState)
                assertEquals(1L, withStats.sourceRowCount)
                assertEquals(1L, withStats.nonEmptyNameCount)
                assertEquals(1L, withStats.nonEmptyPhoneCount)

                val phoneMatches = repository.lookupEnabledExactPhone(listOf("777123456"))
                assertEquals(1, phoneMatches.size)
                assertEquals("محمد", phoneMatches.single().name)

                // Name-prefix search is intentionally unavailable without a native name index.
                assertEquals(true, repository.searchEnabledName("محمد").isEmpty())
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }
    @Test
    fun manyToManyLookupUsesNativeIndexesAcrossAllThreeTables() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-many-to-many-lookup.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE people(person_id INTEGER PRIMARY KEY, display_name TEXT NOT NULL)")
                db.execSQL("CREATE TABLE numbers(number_id INTEGER PRIMARY KEY, phone TEXT NOT NULL)")
                db.execSQL("CREATE TABLE person_number(person_ref INTEGER NOT NULL, number_ref INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX idx_numbers_phone ON numbers(phone)")
                db.execSQL("CREATE INDEX idx_bridge_number ON person_number(number_ref)")
                db.execSQL("CREATE INDEX idx_people_person ON people(person_id)")
                db.execSQL("CREATE INDEX idx_people_display_name ON people(display_name)")
                db.execSQL("CREATE INDEX idx_bridge_person ON person_number(person_ref)")
                db.execSQL("INSERT INTO people(person_id, display_name) VALUES(7, 'سالم')")
                db.execSQL("INSERT INTO numbers(number_id, phone) VALUES(9, '771234567')")
                db.execSQL("INSERT INTO person_number(person_ref, number_ref) VALUES(7, 9)")
            }
            val originalSize = sourceFile.length()
            val originalHash = sha256(sourceFile)
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                val sourceId = room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "مصدر متعدد لمتعدد",
                        filePath = sourceFile.absolutePath,
                        contentHash = "many-to-many-lookup",
                        fileSizeBytes = originalSize,
                        tableName = "people",
                        nameColumn = "display_name",
                        phoneColumn = "phone"
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-many-to-many-store").apply { mkdirs() }
                )
                repository.saveMappingConfig(
                    sourceId,
                    SqliteMappingConfig(
                        joinMode = SqliteJoinMode.MANY_TO_MANY,
                        namesTable = "people",
                        nameColumn = "display_name",
                        namesJoinKeyColumn = "person_id",
                        phonesTable = "numbers",
                        phoneColumns = listOf("phone"),
                        phonesJoinKeyColumn = "number_id",
                        bridgeTable = "person_number",
                        bridgeToNamesColumn = "person_ref",
                        bridgeToPhonesColumn = "number_ref"
                    )
                )
                val lookup = repository.lookupEnabledExactPhone(listOf("771234567"))
                assertEquals(1, lookup.size)
                assertEquals("سالم", lookup.single().name)
                assertEquals(1L, lookup.single().occurrences)
                val nameMatches = repository.searchEnabledName("سالم")
                assertEquals(1, nameMatches.size)
                assertEquals("771234567", nameMatches.single().phone)
                assertEquals(originalSize, sourceFile.length())
                assertEquals(originalHash, sha256(sourceFile))
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }


    @Test
    fun unifiedSearchAndCallerLookupIncludeIndexedEightTableRelationalRecords() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "unified-eight-table-search.db")
        sourceFile.delete()
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
            db.execSQL("CREATE TABLE companys_numbers(number TEXT PRIMARY KEY, names TEXT, sim_numbers TEXT, imsi_number TEXT, imei_number TEXT, card_number TEXT, card_type TEXT, activation_date TEXT, activation_address TEXT, activation_state TEXT)")
            db.execSQL("CREATE INDEX idx_company_number ON companys_numbers(number)")
            db.execSQL("CREATE INDEX idx_company_names ON companys_numbers(names)")
            db.execSQL("CREATE TABLE rowdata(id INTEGER PRIMARY KEY, phone_accounts TEXT, phone_more_data_row TEXT, phone_serial TEXT, sim_imei TEXT, created_at TEXT, sim TEXT)")
            db.execSQL("CREATE INDEX idx_rowdata_accounts ON rowdata(phone_accounts)")
            db.execSQL("CREATE TABLE contacts_nambers(id INTEGER PRIMARY KEY, phones TEXT, name TEXT, sim_imei TEXT, phone_serial TEXT, imsi TEXT, sim TEXT, created_at TEXT, row_data_id INTEGER)")
            db.execSQL("CREATE INDEX index_contacts_nambers_phones ON contacts_nambers(phones)")
            db.execSQL("CREATE INDEX index_contacts_nambers_name ON contacts_nambers(name)")
            db.execSQL("CREATE INDEX index_contacts_nambers_phone_serial ON contacts_nambers(phone_serial)")
            db.execSQL("CREATE INDEX idx_contacts_row_data ON contacts_nambers(row_data_id)")
            db.execSQL("CREATE TABLE contacts_nambers2(id INTEGER PRIMARY KEY, phones TEXT, name TEXT, sim_imei TEXT, phone_serial TEXT, imsi TEXT, sim TEXT, created_at TEXT, row_data_id INTEGER)")
            db.execSQL("CREATE INDEX idx_contacts2_phones ON contacts_nambers2(phones)")
            db.execSQL("CREATE INDEX idx_contacts2_row_data ON contacts_nambers2(row_data_id)")
            db.execSQL("CREATE TABLE nambers_logs(id INTEGER PRIMARY KEY, search_field TEXT, sim_imei TEXT, phone_serial TEXT, imsi TEXT, sim TEXT, created_at TEXT, row_data_id INTEGER)")
            db.execSQL("CREATE INDEX idx_nambers_logs_search_field ON nambers_logs(search_field)")
            db.execSQL("CREATE INDEX idx_nambers_logs_rowdata ON nambers_logs(row_data_id)")
            db.execSQL("CREATE TABLE search_logs(id INTEGER PRIMARY KEY, search_field TEXT, sim_imei TEXT, phone_serial TEXT, imsi TEXT, sim TEXT, created_at TEXT, row_data_id INTEGER)")
            db.execSQL("CREATE INDEX idx_search_logs_search_field ON search_logs(search_field)")
            db.execSQL("CREATE INDEX idx_search_logs_rowdata ON search_logs(row_data_id)")
            db.execSQL("CREATE TABLE sources(source_code TEXT PRIMARY KEY, source TEXT)")
            db.execSQL("CREATE UNIQUE INDEX idx_sources_code ON sources(source_code)")
            db.execSQL("CREATE TABLE sources_data(id INTEGER PRIMARY KEY, number TEXT, name TEXT, rource_code TEXT, date TEXT, note TEXT)")
            db.execSQL("CREATE INDEX idx_sources_data_number ON sources_data(number)")
            db.execSQL("CREATE INDEX idx_sources_data_rource_code ON sources_data(rource_code)")

            db.execSQL("INSERT INTO companys_numbers VALUES('777900001','شركة الاختبار','777900002','IMSI-001','IMEI-001','CARD-001','NATIONAL','2026-01-01','صنعاء','ACTIVE')")
            db.execSQL("INSERT INTO rowdata VALUES(101,'777100006 accounts payload','extra data','SERIAL-001','IMEI-001','2026-01-02','SIM-001')")
            db.execSQL("INSERT INTO contacts_nambers VALUES(201,'777100001','Alice','IMEI-001','SERIAL-001','IMSI-001','SIM-001','2026-01-03',101)")
            db.execSQL("INSERT INTO contacts_nambers2 VALUES(202,'777100002','Bob','IMEI-001','SERIAL-001','IMSI-001','SIM-001','2026-01-04',101)")
            db.execSQL("INSERT INTO nambers_logs VALUES(301,'777100003','IMEI-001','SERIAL-001','IMSI-001','SIM-001','2026-01-05',101)")
            db.execSQL("INSERT INTO search_logs VALUES(302,'777100005','IMEI-001','SERIAL-001','IMSI-001','SIM-001','2026-01-06',101)")
            db.execSQL("INSERT INTO sources VALUES('SRC-001','Imported operator database')")
            db.execSQL("INSERT INTO sources_data VALUES(401,'777100004','Carol','SRC-001','2026-01-07','Source-linked note')")
        }

        val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val repository = ExternalSqliteSourceRepository(
                context.contentResolver,
                room,
                context,
                File(context.cacheDir, "unified-eight-table-source-store").apply { mkdirs() }
            )
            repository.registerExplorerOnlyStagedFile(
                stagedFile = sourceFile,
                contentHash = sha256(sourceFile),
                sizeBytes = sourceFile.length(),
                displayName = "logsdb.db"
            )
            val engine = SearchEngine(
                directoryDao = room.directoryDao(),
                exceptionDao = room.exceptionDao(),
                externalSqliteSources = repository,
                internalDirectoryDao = room.internalDirectoryDao()
            )

            val response = engine.search("777100001")
            val relational = response.externalRelationalResults.first {
                it.hit.table == "contacts_nambers" && it.hit.value == "777100001"
            }
            val searchRecords = listOf(relational.details.record) +
                relational.details.related.flatMap { it.records }
            assertEquals("Alice", relational.details.record.fields.toMap()["name"])
            assertTrue(searchRecords.any { it.table == "rowdata" &&
                it.fields.toMap()["phone_accounts"] == "777100006 accounts payload" })
            assertTrue(searchRecords.any { it.table == "contacts_nambers2" &&
                it.fields.toMap()["name"] == "Bob" })
            assertTrue(searchRecords.any { it.table == "nambers_logs" &&
                it.fields.toMap()["search_field"] == "777100003" })
            assertTrue(searchRecords.any { it.table == "search_logs" &&
                it.fields.toMap()["search_field"] == "777100005" })

            val caller = engine.lookupForCaller("777100001", respectExceptions = false)
            assertTrue(caller.namesByFrequency.any { it.rawName == "Alice" })
            assertTrue(caller.externalRelationshipDetails.any {
                it.contains("rowdata.phone_accounts") && it.contains("777100006 accounts payload")
            })
            assertTrue(caller.externalRelationshipDetails.any {
                it.contains("contacts_nambers.phones") && it.contains("777100001")
            })
        } finally {
            room.close()
            sourceFile.delete()
        }
    }

    @Test
    fun legacyMappingFallsBackToOriginalPhoneColumnWithoutJsonEscaping() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val originalColumnName = """phone\backup"""
            val sourceId = room.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "مصدر قديم",
                    filePath = File(context.cacheDir, "legacy-mapping-placeholder.db").absolutePath,
                    contentHash = "legacy-empty-phone-json",
                    fileSizeBytes = 0L,
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = originalColumnName,
                    phoneColumnsJson = "[]"
                )
            )
            room.externalSqliteMappingDao().put(
                ExternalSqliteMappingEntity(
                    sourceId = sourceId,
                    mappingKey = "legacy:$sourceId",
                    joinMode = SqliteJoinMode.SINGLE_TABLE.name,
                    namesTable = "contacts",
                    nameColumn = "name",
                    phoneColumnsJson = "[]"
                )
            )
            val repository = ExternalSqliteSourceRepository(
                context.contentResolver,
                room,
                context,
                File(context.cacheDir, "legacy-mapping-fallback-store").apply { mkdirs() }
            )
            val mappings = repository.getMappingConfigs(sourceId)
            assertEquals(1, mappings.size)
            assertEquals(listOf(originalColumnName), mappings.single().phoneColumns)
        } finally {
            room.close()
        }
    }


}
