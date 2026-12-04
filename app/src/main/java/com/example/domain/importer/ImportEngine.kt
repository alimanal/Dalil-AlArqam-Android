package com.example.domain.importer

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import com.example.security.OwnerPermission
import com.example.security.UserAccountManager
import java.io.File

class ImportEngine(
    private val database: DaleelDatabase,
    private val userAccounts: UserAccountManager? = null
) {
    private fun requireImportPermission() {
        if (userAccounts != null && !userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            throw SecurityException("الاستيراد متاح للمدير فقط")
        }
    }

    fun extractCandidatesFromSheets(
        sheets: List<ParsedSheetTable>,
        mappings: List<SheetColumnMapping>
    ): List<ParsedContactCandidate> {
        val mappingByName = mappings.associateBy { it.sheetOrTableName }
        val candidates = ArrayList<ParsedContactCandidate>()

        for (sheet in sheets) {
            val map = mappingByName[sheet.name] ?: SheetColumnMapping(
                sheetOrTableName = sheet.name,
                include = true,
                hasHeaderRow = sheet.hasHeaderRow,
                nameColumnIndex = sheet.detectedNameColumn,
                phoneColumnIndices = sheet.detectedPhoneColumns
            )
            if (!map.include) continue

            val rowsToProcess = if (map.hasHeaderRow && !sheet.hasHeaderRow) {
                sheet.rows.drop(1)
            } else {
                sheet.rows
            }

            rowsToProcess.forEachIndexed { idx, row ->
                val rowNum = idx + (if (map.hasHeaderRow) 2 else 1)
                val rawName = map.nameColumnIndex?.let { row.getOrNull(it)?.trim() }.orEmpty()

                val phoneValues = map.phoneColumnIndices.mapNotNull { colIdx ->
                    val rawPhone = row.getOrNull(colIdx)?.trim().orEmpty()
                    if (rawPhone.isNotEmpty()) {
                        val colHeader = sheet.headers.getOrNull(colIdx) ?: "عمود ${colIdx + 1}"
                        colHeader to rawPhone
                    } else null
                }

                if (phoneValues.isEmpty()) {
                    // Preserve records containing a name even without a phone number
                    if (rawName.isNotEmpty()) {
                        val nameColHeader = map.nameColumnIndex?.let { sheet.headers.getOrNull(it) } ?: "الاسم"
                        candidates.add(
                            ParsedContactCandidate(
                                rawName = rawName,
                                rawPhone = "",
                                sheetOrTableName = sheet.name,
                                rowNumber = rowNum,
                                sourceColumnName = nameColHeader
                            )
                        )
                    }
                } else {
                    for ((colHeader, rawPhone) in phoneValues) {
                        candidates.add(
                            ParsedContactCandidate(
                                rawName = rawName,
                                rawPhone = rawPhone,
                                sheetOrTableName = sheet.name,
                                rowNumber = rowNum,
                                sourceColumnName = colHeader
                            )
                        )
                    }
                }
            }
        }
        return candidates
    }

    suspend fun buildPreview(
        fileName: String,
        fileUriHash: String,
        sourceType: ImportSourceType,
        sheetOrTableCount: Int,
        candidates: List<ParsedContactCandidate>,
        defaultRegion: String = "YE",
        contentHash: String = "",
        legacyContentHash: String = ""
    ): Pair<ImportPreviewSummary, List<DirectoryEntryEntity>> {
        data class PreparedCandidate(
            val candidate: ParsedContactCandidate,
            val normalizedName: String,
            val condensedName: String,
            val phone: com.example.domain.normalization.NormalizedPhoneResult,
            val phoneIdentity: String
        )

        val seenInBatch = HashSet<String>(candidates.size)

        // A matching filename or URI is not enough: identical content is the only
        // automatic re-import identity. Old versions may be matched using their raw hash.
        val existingSource = contentHash.takeIf { it.isNotBlank() }?.let {
            database.importSourceDao().findByContentHash(it)
        } ?: legacyContentHash.takeIf { it.isNotBlank() }?.let {
            database.importSourceDao().findByLegacyUriAndContentHash(fileUriHash, it)
        }

        var namesCount = 0
        var phoneCount = 0
        var validCount = 0
        var invalidCount = 0
        var nameOnlyCount = 0
        var duplicateCount = 0

        val now = System.currentTimeMillis()
        val entities = ArrayList<DirectoryEntryEntity>(candidates.size)

        // Do not read the whole destination directory into RAM. Look up only candidate
        // identities from each bounded batch using the normalized-name/phone indexes.
        // Three bind values per candidate stays below SQLite's conservative 999 limit.
        for (candidateChunk in candidates.chunked(DUPLICATE_LOOKUP_BATCH_SIZE)) {
            val prepared = candidateChunk.map { candidate ->
                val (normalizedName, condensedName) =
                    ArabicNormalizer.normalizeAndCondense(candidate.rawName)
                val phone = PhoneNormalizer.normalize(candidate.rawPhone, defaultRegion)
                val phoneIdentity = phone.normalizedPhone.ifBlank {
                    phone.nationalDigits.ifBlank {
                        PhoneNormalizer.extractDigitsQuery(phone.rawPhone)
                    }
                }
                PreparedCandidate(
                    candidate = candidate,
                    normalizedName = normalizedName,
                    condensedName = condensedName,
                    phone = phone,
                    phoneIdentity = phoneIdentity
                )
            }

            val lookupPairs = prepared
                .map { Triple(it.normalizedName, it.phone.normalizedPhone, it.phone.nationalDigits) }
                .distinct()
            val existingEntries = if (lookupPairs.isEmpty()) {
                emptyList()
            } else {
                val where = lookupPairs.joinToString(" OR ") {
                    "(normalizedName = ? AND (normalizedPhone = ? OR nationalDigits = ? " +
                        "OR (normalizedPhone = '' AND nationalDigits = '')))"
                }
                val args = ArrayList<Any>(lookupPairs.size * 3)
                lookupPairs.forEach { (name, normalizedPhone, nationalDigits) ->
                    args += name
                    args += normalizedPhone
                    args += nationalDigits
                }
                database.directoryDao().findExistingIdentityCandidates(
                    SimpleSQLiteQuery(
                        "SELECT * FROM directory_entries WHERE $where",
                        args.toTypedArray()
                    )
                )
            }

            val existingPairs = HashSet<String>(existingEntries.size)
            for (entry in existingEntries) {
                val phoneIdentity = entry.normalizedPhone.ifBlank {
                    entry.nationalDigits.ifBlank {
                        PhoneNormalizer.extractDigitsQuery(entry.rawPhone)
                    }
                }
                existingPairs.add("${entry.normalizedName}|$phoneIdentity")
            }

            for (preparedCandidate in prepared) {
                val candidate = preparedCandidate.candidate
                val normName = preparedCandidate.normalizedName
                val condensedName = preparedCandidate.condensedName
                val phoneRes = preparedCandidate.phone

                if (candidate.rawName.isNotBlank()) namesCount++
                if (phoneRes.hasPhone) {
                    phoneCount++
                    if (phoneRes.isValid) validCount++ else invalidCount++
                } else {
                    nameOnlyCount++
                }

                val dedupKey = "$normName|${preparedCandidate.phoneIdentity}"
                val isDup = !seenInBatch.add(dedupKey) || existingPairs.contains(dedupKey)
                if (isDup) duplicateCount++

                val fingerprint = sha256(
                    "${candidate.sheetOrTableName}|${candidate.rowNumber}|${candidate.sourceColumnName}|${candidate.rawName}|${candidate.rawPhone}"
                )

                entities.add(
                    DirectoryEntryEntity(
                        sourceId = 0L,
                        rawName = candidate.rawName,
                        normalizedName = normName,
                        condensedName = condensedName,
                        rawPhone = phoneRes.rawPhone,
                        normalizedPhone = phoneRes.normalizedPhone,
                        nationalDigits = phoneRes.nationalDigits,
                        countryCode = phoneRes.countryCode,
                        isYemeni = phoneRes.isYemeni,
                        isInternational = phoneRes.isInternational,
                        isValidPhone = phoneRes.isValid,
                        hasPhone = phoneRes.hasPhone,
                        phoneValidationReason = phoneRes.validationStatus.name,
                        sheetOrTableName = candidate.sheetOrTableName,
                        rowNumber = candidate.rowNumber,
                        sourceColumnName = candidate.sourceColumnName,
                        categoryId = null,
                        recordFingerprint = fingerprint,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        }

        val summary = ImportPreviewSummary(
            fileName = fileName,
            sourceType = sourceType,
            sheetOrTableCount = sheetOrTableCount,
            totalDetectedRecords = entities.size,
            namesCount = namesCount,
            phoneNumbersCount = phoneCount,
            validNumbersCount = validCount,
            invalidNumbersCount = invalidCount,
            nameOnlyRecordsCount = nameOnlyCount,
            duplicateRecordsCount = duplicateCount,
            sampleRows = candidates.take(15),
            existingSourceIdForReimport = existingSource?.id
        )
        return summary to entities
    }

    /**
     * Builds only a small preview from a large SQLite source. The sample is bounded to 15 rows;
     * no source rows or destination entities are accumulated in memory.
     */
    suspend fun buildStreamingSqlitePreview(
        fileName: String,
        fileUriHash: String,
        file: File,
        tables: List<SqliteTableInfo>,
        config: SqliteMappingConfig,
        passphrase: String? = null,
        defaultRegion: String = "YE"
    ): ImportPreviewSummary {
        requireImportPermission()
        var total = 0
        var namesCount = 0
        var phoneCount = 0
        var validCount = 0
        var invalidCount = 0
        var nameOnlyCount = 0
        val samples = ArrayList<ParsedContactCandidate>(15)
        var sourceRowsCount = 0L

        SqliteDbImporter.forEachCandidateBatch(
            file = file,
            tables = tables,
            config = config,
            passphrase = passphrase,
            batchSize = 500,
            onRowsScanned = { rows -> sourceRowsCount = rows }
        ) { batch ->
            requireImportPermission()
            for (candidate in batch) {
                val phone = PhoneNormalizer.normalize(candidate.rawPhone, defaultRegion)
                if (candidate.rawName.isNotBlank()) namesCount++
                if (phone.hasPhone) {
                    phoneCount++
                    if (phone.isValid) validCount++ else invalidCount++
                } else {
                    nameOnlyCount++
                }
                if (samples.size < 15) samples.add(candidate)
                total++
            }
        }

        // Re-import diffing requires holding all old/new entities. Large sources intentionally
        // avoid that unbounded allocation; the UI identifies this as a separate-source import.
        return ImportPreviewSummary(
            fileName = fileName,
            sourceType = ImportSourceType.SQLITE_DB,
            sheetOrTableCount = tables.size,
            totalDetectedRecords = total,
            namesCount = namesCount,
            phoneNumbersCount = phoneCount,
            validNumbersCount = validCount,
            invalidNumbersCount = invalidCount,
            nameOnlyRecordsCount = nameOnlyCount,
            duplicateRecordsCount = -1,
            sampleRows = samples,
            existingSourceIdForReimport = null,
            sourceRowsCount = sourceRowsCount
        )
    }

    /**
     * Imports a multi-gigabyte SQLite file as a single rollback-safe Room transaction while
     * reading and inserting only bounded batches. The source database is opened read-only.
     */
    suspend fun commitStreamingSqliteImport(
        fileName: String,
        fileUriHash: String,
        contentHash: String,
        sourceFile: File,
        tables: List<SqliteTableInfo>,
        config: SqliteMappingConfig,
        passphrase: String? = null,
        expectedTotal: Int = 0,
        expectedTotalRows: Long = 0L,
        defaultRegion: String = "YE",
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        onRowProgress: (Long, Long) -> Unit = { _, _ -> },
        onStage: (String) -> Unit = {},
        importTaskId: String? = null
    ): ImportExecutionResult {
        requireImportPermission()

        // Room may commit just before WorkManager stores the worker's SUCCEEDED state.
        // A retry with the same UUID must return that committed result instead of inserting twice.
        if (!importTaskId.isNullOrBlank()) {
            val committed = database.importSourceDao().findByImportTaskId(importTaskId)
            if (committed != null) {
                return ImportExecutionResult(
                    sourceId = committed.id,
                    fileName = committed.fileName,
                    insertedCount = committed.totalRecordsImported,
                    validPhonesCount = committed.validPhoneCount,
                    invalidPhonesCount = committed.invalidPhoneCount,
                    nameOnlyCount = committed.nameOnlyCount
                )
            }
        }
        var sourceId = 0L
        var inserted = 0
        var validPhones = 0
        var invalidPhones = 0
        var nameOnly = 0
        val now = System.currentTimeMillis()
        // Reuse one SHA-256 instance for all row fingerprints in this import.
        val fingerprintDigest = MessageDigest.getInstance("SHA-256")

        // Do not scan a large source once just to count it and then scan it again to import.
        // A preview may supply a known total; otherwise report live rows with an indeterminate
        // total and close the progress at 100% when the single import pass finishes.
        val totalRows = expectedTotalRows.coerceAtLeast(0L)
        onRowProgress(0L, totalRows)
        onStage(
            if (totalRows > 0L) "بدء تجهيز الاستيراد وفتح قاعدة المصدر..."
            else "بدء الاستيراد بقراءة واحدة؛ يجري حساب عدد الصفوف أثناء المعالجة..."
        )
        database.withTransaction {
            requireImportPermission()
            if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد")
            coroutineContext.ensureActive()
            sourceId = database.importSourceDao().insert(
                ImportSourceEntity(
                    fileName = fileName,
                    fileUriHash = fileUriHash,
                    contentHash = contentHash,
                    importTaskId = importTaskId,
                    sourceType = ImportSourceType.SQLITE_DB.name,
                    sheetOrTableCount = tables.size,
                    totalRecordsImported = 0,
                    validPhoneCount = 0,
                    invalidPhoneCount = 0,
                    nameOnlyCount = 0,
                    importedAt = now
                )
            )

            val writableDb = database.openHelper.writableDatabase
            // Large imports are much faster when secondary indexes and the FTS4 content
            // synchronizers are rebuilt once, instead of maintained for every inserted row.
            // These schema changes are part of this same transaction and roll back on failure.
            val deferredSchema = deferDirectoryIndexesAndFts(writableDb)
            // Reserve a 32 MiB page cache for this bulk transaction; restore the previous setting afterwards.
            val previousCacheSize = readPragmaInt(writableDb, "cache_size")
            writableDb.execSQL("PRAGMA cache_size = -32768")
            onStage("قراءة السجلات وتحويلها وإدخالها على دفعات...")
            val reusableInsertStatements = HashMap<Int, SupportSQLiteStatement>()
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = sourceFile,
                    tables = tables,
                    config = config,
                    passphrase = passphrase,
                    batchSize = SQLITE_IMPORT_BATCH_SIZE,
                    onRowsScanned = { rows -> onRowProgress(rows, totalRows) }
                ) { candidates ->
                    requireImportPermission()
                    if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
                    coroutineContext.ensureActive()

                    // Reuse one bounded entity buffer. Avoid chunked() and map() creating
                    // temporary lists for every 48-row SQL insert during very large imports.
                    val entities = ArrayList<DirectoryEntryEntity>(SQLITE_MULTI_ROW_INSERT_SIZE)
                    var candidateIndex = 0
                    while (candidateIndex < candidates.size) {
                        entities.clear()
                        val insertEnd = minOf(
                            candidateIndex + SQLITE_MULTI_ROW_INSERT_SIZE,
                            candidates.size
                        )
                        while (candidateIndex < insertEnd) {
                            val entity = candidateToEntity(
                                candidates[candidateIndex],
                                defaultRegion,
                                now,
                                sourceId,
                                fingerprintDigest
                            )
                            entities.add(entity)
                            when {
                                !entity.hasPhone -> nameOnly++
                                entity.isValidPhone -> validPhones++
                                else -> invalidPhones++
                            }
                            candidateIndex++
                        }
                        insertDirectoryEntriesBulk(writableDb, entities, reusableInsertStatements)
                    }
                    inserted += candidates.size
                    // A zero total means indeterminate progress; never report a false 100% per batch.
                    onProgress(inserted, if (expectedTotal > 0) expectedTotal.coerceAtLeast(inserted) else 0)
                }
            } finally {
                reusableInsertStatements.values.forEach { it.close() }
                reusableInsertStatements.clear()
                writableDb.execSQL("PRAGMA cache_size = $previousCacheSize")
            }

            // Index/FTS rebuild can take substantial time after the final source row.
            // Keep the UI in an explicit finalization phase instead of appearing stuck at 100%.
            onStage("إعادة بناء فهارس البحث والفهرس النصي الكامل...")
            restoreDirectoryIndexesAndFts(writableDb, deferredSchema)

            onRowProgress(inserted.toLong(), inserted.toLong())
            onStage("حفظ الإحصاءات وإنهاء المعاملة بأمان...")
            requireImportPermission()
            if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
            val source = database.importSourceDao().getById(sourceId)
                ?: throw IllegalStateException("تعذر العثور على سجل مصدر الاستيراد")
            database.importSourceDao().update(
                source.copy(
                    totalRecordsImported = inserted,
                    validPhoneCount = validPhones,
                    invalidPhoneCount = invalidPhones,
                    nameOnlyCount = nameOnly
                )
            )
            requireImportPermission()
        }

        onStage("اكتمل الاستيراد بنجاح.")
        return ImportExecutionResult(
            sourceId = sourceId,
            fileName = fileName,
            insertedCount = inserted,
            validPhonesCount = validPhones,
            invalidPhonesCount = invalidPhones,
            nameOnlyCount = nameOnly
        )
    }

    /**
     * Captures and temporarily drops only the secondary indexes and Room FTS4 sync triggers
     * attached to directory_entries. The import transaction guarantees that readers never see
     * this transient schema and that any failure restores the original schema by rollback.
     */
    private fun deferDirectoryIndexesAndFts(db: SupportSQLiteDatabase): DeferredDirectorySchema {
        val indexes = mutableListOf<Pair<String, String>>()
        db.query(
            "SELECT name, sql FROM sqlite_master WHERE type='index' AND tbl_name='directory_entries' AND sql IS NOT NULL"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                indexes += cursor.getString(0) to cursor.getString(1)
            }
        }

        val ftsTriggers = mutableListOf<Pair<String, String>>()
        db.query(
            """
            SELECT name, sql FROM sqlite_master
            WHERE type='trigger'
              AND tbl_name='directory_entries'
              AND name LIKE 'room_fts_content_sync_%'
              AND sql IS NOT NULL
            """.trimIndent()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                ftsTriggers += cursor.getString(0) to cursor.getString(1)
            }
        }

        ftsTriggers.forEach { (name, _) ->
            db.execSQL("DROP TRIGGER ${quoteSqlIdentifier(name)}")
        }
        indexes.forEach { (name, _) ->
            db.execSQL("DROP INDEX ${quoteSqlIdentifier(name)}")
        }
        return DeferredDirectorySchema(
            indexes = indexes.map { it.second },
            ftsTriggers = ftsTriggers.map { it.second }
        )
    }

    private fun restoreDirectoryIndexesAndFts(
        db: SupportSQLiteDatabase,
        schema: DeferredDirectorySchema
    ) {
        schema.indexes.forEach { sql -> db.execSQL(sql) }
        schema.ftsTriggers.forEach { sql -> db.execSQL(sql) }
        // FTS4 external-content table command. Rebuild exactly once after bulk loading.
        db.execSQL("INSERT INTO directory_entries_fts(directory_entries_fts) VALUES('rebuild')")
    }

    /**
     * Multi-row VALUES insert. 20 bound parameters per row and 48 rows per VM
     * keeps the statement below SQLite's traditional 999-variable limit.
     */
    private fun insertDirectoryEntriesBulk(
        db: SupportSQLiteDatabase,
        entities: List<DirectoryEntryEntity>,
        reusableStatements: MutableMap<Int, SupportSQLiteStatement>? = null,
        sourceIdOverride: Long? = null
    ) {
        if (entities.isEmpty()) return
        require(entities.size <= SQLITE_MULTI_ROW_INSERT_SIZE)
        val statement = if (reusableStatements == null) {
            val row = "(" + List(DIRECTORY_ENTRY_COLUMN_COUNT) { "?" }.joinToString(",") + ")"
            val values = List(entities.size) { row }.joinToString(",")
            db.compileStatement(DIRECTORY_ENTRY_INSERT_PREFIX + values)
        } else {
            reusableStatements.getOrPut(entities.size) {
                val row = "(" + List(DIRECTORY_ENTRY_COLUMN_COUNT) { "?" }.joinToString(",") + ")"
                val values = List(entities.size) { row }.joinToString(",")
                db.compileStatement(DIRECTORY_ENTRY_INSERT_PREFIX + values)
            }.also { it.clearBindings() }
        }
        try {
            var parameter = 1
            entities.forEach { entity ->
                statement.bindLong(parameter++, sourceIdOverride ?: entity.sourceId)
                statement.bindString(parameter++, entity.rawName)
                statement.bindString(parameter++, entity.normalizedName)
                statement.bindString(parameter++, entity.condensedName)
                statement.bindString(parameter++, entity.rawPhone)
                statement.bindString(parameter++, entity.normalizedPhone)
                statement.bindString(parameter++, entity.nationalDigits)
                statement.bindString(parameter++, entity.countryCode)
                statement.bindLong(parameter++, if (entity.isYemeni) 1L else 0L)
                statement.bindLong(parameter++, if (entity.isInternational) 1L else 0L)
                statement.bindLong(parameter++, if (entity.isValidPhone) 1L else 0L)
                statement.bindLong(parameter++, if (entity.hasPhone) 1L else 0L)
                statement.bindString(parameter++, entity.phoneValidationReason)
                statement.bindString(parameter++, entity.sheetOrTableName)
                statement.bindLong(parameter++, entity.rowNumber.toLong())
                statement.bindString(parameter++, entity.sourceColumnName)
                if (entity.categoryId == null) statement.bindNull(parameter++) else statement.bindLong(parameter++, entity.categoryId)
                statement.bindString(parameter++, entity.recordFingerprint)
                statement.bindLong(parameter++, entity.createdAt)
                statement.bindLong(parameter++, entity.updatedAt)
            }
            statement.execute()
        } finally {
            if (reusableStatements == null) statement.close()
        }
    }

    private fun readPragmaInt(db: SupportSQLiteDatabase, pragma: String): Int {
        require(pragma.matches(Regex("[a-z_]+")))
        db.query("PRAGMA $pragma").use { cursor ->
            check(cursor.moveToFirst()) { "Unable to read SQLite pragma: $pragma" }
            return cursor.getInt(0)
        }
    }

    private fun ByteArray.toLowerHexString(): String {
        val alphabet = "0123456789abcdef"
        val chars = CharArray(size * 2)
        for (index in indices) {
            val value = this[index].toInt() and 0xff
            chars[index * 2] = alphabet[value ushr 4]
            chars[index * 2 + 1] = alphabet[value and 0x0f]
        }
        return String(chars)
    }

    private fun quoteSqlIdentifier(identifier: String): String =
        "\"" + identifier.replace("\"", "\"\"") + "\""

    private data class DeferredDirectorySchema(
        val indexes: List<String>,
        val ftsTriggers: List<String>
    )

    private fun candidateToEntity(
        candidate: ParsedContactCandidate,
        defaultRegion: String,
        now: Long,
        sourceId: Long,
        fingerprintDigest: MessageDigest
    ): DirectoryEntryEntity {
        // The original DB text is kept verbatim in rawName/rawPhone. Search-only normalized
        // columns are derived separately and never overwrite those source values.
        val (normalizedName, condensedName) =
            ArabicNormalizer.normalizeAndCondense(candidate.rawName)
        val phone = PhoneNormalizer.normalize(candidate.rawPhone, defaultRegion)
        // Feed the exact legacy UTF-8 field sequence into SHA-256 without building
        // one large interpolated String for every source row.
        fingerprintDigest.reset()
        val separator = FINGERPRINT_SEPARATOR
        fingerprintDigest.update(candidate.sheetOrTableName.toByteArray(Charsets.UTF_8))
        fingerprintDigest.update(separator)
        fingerprintDigest.update(candidate.rowNumber.toString().toByteArray(Charsets.UTF_8))
        fingerprintDigest.update(separator)
        fingerprintDigest.update(candidate.sourceColumnName.toByteArray(Charsets.UTF_8))
        fingerprintDigest.update(separator)
        fingerprintDigest.update(candidate.rawName.toByteArray(Charsets.UTF_8))
        fingerprintDigest.update(separator)
        fingerprintDigest.update(candidate.rawPhone.toByteArray(Charsets.UTF_8))
        val fingerprint = fingerprintDigest.digest().toLowerHexString()
        return DirectoryEntryEntity(
            sourceId = sourceId,
            rawName = candidate.rawName,
            normalizedName = normalizedName,
            condensedName = condensedName,
            rawPhone = candidate.rawPhone,
            normalizedPhone = phone.normalizedPhone,
            nationalDigits = phone.nationalDigits,
            countryCode = phone.countryCode,
            isYemeni = phone.isYemeni,
            isInternational = phone.isInternational,
            isValidPhone = phone.isValid,
            hasPhone = phone.hasPhone,
            phoneValidationReason = phone.validationStatus.name,
            sheetOrTableName = candidate.sheetOrTableName,
            rowNumber = candidate.rowNumber,
            sourceColumnName = candidate.sourceColumnName,
            categoryId = null,
            recordFingerprint = fingerprint,
            createdAt = now,
            updatedAt = now
        )
    }

    suspend fun commitImportTransaction(
        fileName: String,
        fileUriHash: String,
        contentHash: String,
        sourceType: ImportSourceType,
        sheetOrTableCount: Int,
        preparedEntries: List<DirectoryEntryEntity>,
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ImportExecutionResult {
        requireImportPermission()
        val total = preparedEntries.size
        var validPhones = 0
        var invalidPhones = 0
        var nameOnly = 0
        for (e in preparedEntries) {
            if (!e.hasPhone) nameOnly++
            else if (e.isValidPhone) validPhones++
            else invalidPhones++
        }

        var insertedSourceId = 0L

        database.withTransaction {
            requireImportPermission()
            if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد من قبل المالك")
            coroutineContext.ensureActive()

            val sourceId = database.importSourceDao().insert(
                ImportSourceEntity(
                    fileName = fileName,
                    fileUriHash = fileUriHash,
                    contentHash = contentHash,
                    sourceType = sourceType.name,
                    sheetOrTableCount = sheetOrTableCount,
                    totalRecordsImported = total,
                    validPhoneCount = validPhones,
                    invalidPhoneCount = invalidPhones,
                    nameOnlyCount = nameOnly,
                    importedAt = System.currentTimeMillis()
                )
            )
            insertedSourceId = sourceId

            val writableDb = database.openHelper.writableDatabase
            val deferredSchema = deferDirectoryIndexesAndFts(writableDb)
            val previousCacheSize = readPragmaInt(writableDb, "cache_size")
            writableDb.execSQL("PRAGMA cache_size = -32768")
            // Reuse compiled statements across all chunks, including the final partial
            // batch, instead of compiling and closing a statement for every insert.
            val reusableStatements = HashMap<Int, SupportSQLiteStatement>()
            try {
                var processed = 0
                var batchStart = 0
                while (batchStart < preparedEntries.size) {
                    requireImportPermission()
                    if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
                    coroutineContext.ensureActive()

                    val batchEnd = minOf(batchStart + SQLITE_IMPORT_BATCH_SIZE, preparedEntries.size)
                    var insertStart = batchStart
                    while (insertStart < batchEnd) {
                        val insertEnd = minOf(insertStart + SQLITE_MULTI_ROW_INSERT_SIZE, batchEnd)
                        insertDirectoryEntriesBulk(
                            db = writableDb,
                            entities = preparedEntries.subList(insertStart, insertEnd),
                            reusableStatements = reusableStatements,
                            sourceIdOverride = sourceId
                        )
                        insertStart = insertEnd
                    }
                    processed += batchEnd - batchStart
                    batchStart = batchEnd
                    onProgress(processed, total)
                }
            } finally {
                try {
                    reusableStatements.values.forEach { it.close() }
                    reusableStatements.clear()
                } finally {
                    writableDb.execSQL("PRAGMA cache_size = $previousCacheSize")
                }
            }
            // Honor cancellation requested from the final progress callback as well as
            // cancellation between batches; a completed last batch must not auto-commit.
            if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
            coroutineContext.ensureActive()
            restoreDirectoryIndexesAndFts(writableDb, deferredSchema)
            requireImportPermission()
            if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
            coroutineContext.ensureActive()
        }

        return ImportExecutionResult(
            sourceId = insertedSourceId,
            fileName = fileName,
            insertedCount = total,
            validPhonesCount = validPhones,
            invalidPhonesCount = invalidPhones,
            nameOnlyCount = nameOnly
        )
    }

    suspend fun computeReimportDiff(
        existingSourceId: Long,
        fileName: String,
        incomingEntries: List<DirectoryEntryEntity>
    ): ReimportDiffReport {
        val existingEntries = database.directoryDao().getEntriesForSourceSync(existingSourceId)

        val existingByLocation = existingEntries.associateBy {
            "${it.sheetOrTableName}|${it.rowNumber}|${it.sourceColumnName}"
        }
        val incomingByLocation = incomingEntries.associateBy {
            "${it.sheetOrTableName}|${it.rowNumber}|${it.sourceColumnName}"
        }

        val added = mutableListOf<DirectoryEntryEntity>()
        val modified = mutableListOf<ModifiedEntryDiff>()
        val deleted = mutableListOf<DirectoryEntryEntity>()
        var unchanged = 0

        val matchedExistingIds = HashSet<Long>()
        val matchedIncomingIndices = HashSet<Int>()

        // Pass 1: exact content fingerprint matches
        val existingByFingerprint = existingEntries.groupBy { it.recordFingerprint }
            .mapValues { it.value.toMutableList() }

        incomingEntries.forEachIndexed { idx, inc ->
            val bucket = existingByFingerprint[inc.recordFingerprint]
            if (!bucket.isNullOrEmpty()) {
                val match = bucket.removeAt(0)
                matchedExistingIds.add(match.id)
                matchedIncomingIndices.add(idx)
                unchanged++
            }
        }

        // Pass 2: match remaining by location key (sheet + row + column) -> modified
        incomingEntries.forEachIndexed { idx, inc ->
            if (idx in matchedIncomingIndices) return@forEachIndexed
            val locKey = "${inc.sheetOrTableName}|${inc.rowNumber}|${inc.sourceColumnName}"
            val existing = existingByLocation[locKey]
            if (existing != null && existing.id !in matchedExistingIds) {
                matchedExistingIds.add(existing.id)
                matchedIncomingIndices.add(idx)
                modified.add(ModifiedEntryDiff(existing = existing, incoming = inc.copy(sourceId = existingSourceId)))
            } else {
                added.add(inc.copy(sourceId = existingSourceId))
            }
        }

        for (existing in existingEntries) {
            if (existing.id !in matchedExistingIds) {
                deleted.add(existing)
            }
        }

        return ReimportDiffReport(
            sourceId = existingSourceId,
            fileName = fileName,
            addedEntries = added,
            modifiedEntries = modified,
            deletedEntries = deleted,
            unchangedCount = unchanged
        )
    }

    suspend fun applyApprovedReimportDiff(
        report: ReimportDiffReport,
        newContentHash: String,
        newSheetCount: Int,
        applyAdditions: Boolean,
        applyModifications: Boolean,
        applyDeletions: Boolean
    ) {
        requireImportPermission()
        database.withTransaction {
            requireImportPermission()
            if (applyAdditions && report.addedEntries.isNotEmpty()) {
                report.addedEntries.chunked(500).forEach { chunk ->
                    requireImportPermission()
                    database.directoryDao().insertAll(chunk)
                }
            }
            if (applyModifications && report.modifiedEntries.isNotEmpty()) {
                val now = System.currentTimeMillis()
                for (diff in report.modifiedEntries) {
                    requireImportPermission()
                    val updated = diff.incoming.copy(
                        id = diff.existing.id,
                        sourceId = diff.existing.sourceId,
                        categoryId = diff.existing.categoryId,
                        createdAt = diff.existing.createdAt,
                        updatedAt = now
                    )
                    database.directoryDao().update(updated)
                }
            }
            if (applyDeletions && report.deletedEntries.isNotEmpty()) {
                report.deletedEntries.map { it.id }.chunked(500).forEach { ids ->
                    requireImportPermission()
                    database.directoryDao().deleteByIds(ids)
                }
            }

            requireImportPermission()
            val finalEntries = database.directoryDao().getEntriesForSourceSync(report.sourceId)
            val source = database.importSourceDao().getById(report.sourceId)
            if (source != null) {
                database.importSourceDao().update(
                    source.copy(
                        contentHash = newContentHash,
                        sheetOrTableCount = newSheetCount,
                        totalRecordsImported = finalEntries.size,
                        validPhoneCount = finalEntries.count { it.hasPhone && it.isValidPhone },
                        invalidPhoneCount = finalEntries.count { it.hasPhone && !it.isValidPhone },
                        nameOnlyCount = finalEntries.count { !it.hasPhone },
                        lastReimportedAt = System.currentTimeMillis()
                    )
                )
            }
            requireImportPermission()
        }
    }

    companion object {
        private const val DUPLICATE_LOOKUP_BATCH_SIZE = 250

        private const val SQLITE_IMPORT_BATCH_SIZE = 2_048
        private const val SQLITE_MULTI_ROW_INSERT_SIZE = 48
        private val FINGERPRINT_SEPARATOR = byteArrayOf('|'.code.toByte())
        private const val DIRECTORY_ENTRY_COLUMN_COUNT = 20
        private const val DIRECTORY_ENTRY_INSERT_PREFIX = """
            INSERT INTO directory_entries (
                sourceId, rawName, normalizedName, condensedName, rawPhone,
                normalizedPhone, nationalDigits, countryCode, isYemeni, isInternational,
                isValidPhone, hasPhone, phoneValidationReason, sheetOrTableName,
                rowNumber, sourceColumnName, categoryId, recordFingerprint, createdAt, updatedAt
            ) VALUES
        """

        fun sha256(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        /** Streams the file through SHA-256 using a fixed-size buffer (safe for multi-GB files). */
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(256 * 1024).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
