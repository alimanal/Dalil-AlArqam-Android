package com.example.domain.importer

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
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
        val seenInBatch = HashSet<String>(candidates.size)
        val existingEntries = database.directoryDao().getAllEntriesSync()
        val existingPairs = HashSet<String>(existingEntries.size)
        for (e in existingEntries) {
            val phoneIdentity = e.normalizedPhone.ifBlank {
                e.nationalDigits.ifBlank { PhoneNormalizer.extractDigitsQuery(e.rawPhone) }
            }
            existingPairs.add("${e.normalizedName}|$phoneIdentity")
        }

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

        for (c in candidates) {
            val (normName, condensedName) = ArabicNormalizer.normalizeAndCondense(c.rawName)
            val phoneRes = PhoneNormalizer.normalize(c.rawPhone, defaultRegion)

            if (c.rawName.isNotBlank()) namesCount++
            if (phoneRes.hasPhone) {
                phoneCount++
                if (phoneRes.isValid) validCount++ else invalidCount++
            } else {
                nameOnlyCount++
            }

            val phoneIdentity = phoneRes.normalizedPhone.ifBlank {
                PhoneNormalizer.extractDigitsQuery(phoneRes.rawPhone)
            }
            val dedupKey = "$normName|$phoneIdentity"
            val isDup = !seenInBatch.add(dedupKey) || existingPairs.contains(dedupKey)
            if (isDup) duplicateCount++

            val fingerprint = sha256(
                "${c.sheetOrTableName}|${c.rowNumber}|${c.sourceColumnName}|${c.rawName}|${c.rawPhone}"
            )

            entities.add(
                DirectoryEntryEntity(
                    sourceId = 0L, // bound inside transaction
                    rawName = c.rawName,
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
                    sheetOrTableName = c.sheetOrTableName,
                    rowNumber = c.rowNumber,
                    sourceColumnName = c.sourceColumnName,
                    categoryId = null,
                    recordFingerprint = fingerprint,
                    createdAt = now,
                    updatedAt = now
                )
            )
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

        SqliteDbImporter.forEachCandidateBatch(
            file = file,
            tables = tables,
            config = config,
            passphrase = passphrase,
            batchSize = 500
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
            existingSourceIdForReimport = null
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
        defaultRegion: String = "YE",
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ImportExecutionResult {
        requireImportPermission()
        var sourceId = 0L
        var inserted = 0
        var validPhones = 0
        var invalidPhones = 0
        var nameOnly = 0
        val now = System.currentTimeMillis()
        // Reuse one SHA-256 instance for all row fingerprints in this import.
        val fingerprintDigest = MessageDigest.getInstance("SHA-256")

        database.withTransaction {
            requireImportPermission()
            if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد")
            coroutineContext.ensureActive()
            sourceId = database.importSourceDao().insert(
                ImportSourceEntity(
                    fileName = fileName,
                    fileUriHash = fileUriHash,
                    contentHash = contentHash,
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
            val insertStatement = writableDb.compileStatement(DIRECTORY_ENTRY_INSERT_SQL)
            try {
                SqliteDbImporter.forEachCandidateBatch(
                    file = sourceFile,
                    tables = tables,
                    config = config,
                    passphrase = passphrase,
                    batchSize = SQLITE_IMPORT_BATCH_SIZE
                ) { candidates ->
                    requireImportPermission()
                    if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
                    coroutineContext.ensureActive()

                    for (candidate in candidates) {
                        val entity = candidateToEntity(
                            candidate = candidate,
                            defaultRegion = defaultRegion,
                            now = now,
                            sourceId = sourceId,
                            fingerprintDigest = fingerprintDigest
                        )
                        when {
                            !entity.hasPhone -> nameOnly++
                            entity.isValidPhone -> validPhones++
                            else -> invalidPhones++
                        }
                        insertDirectoryEntry(insertStatement, entity)
                    }
                    inserted += candidates.size
                    onProgress(inserted, expectedTotal.coerceAtLeast(inserted))
                }
            } finally {
                insertStatement.close()
            }

            // Restore the exact Room-managed schema and rebuild FTS from the now-complete table.
            restoreDirectoryIndexesAndFts(writableDb, deferredSchema)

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

    private fun insertDirectoryEntry(
        statement: SupportSQLiteStatement,
        entity: DirectoryEntryEntity
    ) {
        statement.clearBindings()
        statement.bindLong(1, entity.sourceId)
        statement.bindString(2, entity.rawName)
        statement.bindString(3, entity.normalizedName)
        statement.bindString(4, entity.condensedName)
        statement.bindString(5, entity.rawPhone)
        statement.bindString(6, entity.normalizedPhone)
        statement.bindString(7, entity.nationalDigits)
        statement.bindString(8, entity.countryCode)
        statement.bindLong(9, if (entity.isYemeni) 1L else 0L)
        statement.bindLong(10, if (entity.isInternational) 1L else 0L)
        statement.bindLong(11, if (entity.isValidPhone) 1L else 0L)
        statement.bindLong(12, if (entity.hasPhone) 1L else 0L)
        statement.bindString(13, entity.phoneValidationReason)
        statement.bindString(14, entity.sheetOrTableName)
        statement.bindLong(15, entity.rowNumber.toLong())
        statement.bindString(16, entity.sourceColumnName)
        if (entity.categoryId == null) statement.bindNull(17) else statement.bindLong(17, entity.categoryId)
        statement.bindString(18, entity.recordFingerprint)
        statement.bindLong(19, entity.createdAt)
        statement.bindLong(20, entity.updatedAt)
        statement.executeInsert()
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
        val fingerprintInput =
            "${candidate.sheetOrTableName}|${candidate.rowNumber}|${candidate.sourceColumnName}|${candidate.rawName}|${candidate.rawPhone}"
        fingerprintDigest.reset()
        val fingerprint = fingerprintDigest.digest(fingerprintInput.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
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

            val chunkSize = 500
            var processed = 0
            for (chunk in preparedEntries.chunked(chunkSize)) {
                requireImportPermission()
                if (cancelFlag.get()) throw CancellationException("تم إلغاء الاستيراد والتراجع الكامل")
                coroutineContext.ensureActive()

                val boundChunk = chunk.map { it.copy(sourceId = sourceId) }
                database.directoryDao().insertAll(boundChunk)
                processed += boundChunk.size
                onProgress(processed, total)
            }
            requireImportPermission()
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
        private const val SQLITE_IMPORT_BATCH_SIZE = 2_048

        private const val DIRECTORY_ENTRY_INSERT_SQL = """
            INSERT INTO directory_entries (
                sourceId, rawName, normalizedName, condensedName, rawPhone,
                normalizedPhone, nationalDigits, countryCode, isYemeni, isInternational,
                isValidPhone, hasPhone, phoneValidationReason, sheetOrTableName,
                rowNumber, sourceColumnName, categoryId, recordFingerprint, createdAt, updatedAt
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
