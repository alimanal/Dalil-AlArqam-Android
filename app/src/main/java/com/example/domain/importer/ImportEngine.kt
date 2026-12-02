package com.example.domain.importer

import androidx.room.withTransaction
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
        defaultRegion: String = "YE"
    ): Pair<ImportPreviewSummary, List<DirectoryEntryEntity>> {
        val seenInBatch = HashSet<String>(candidates.size)
        val existingEntries = database.directoryDao().getAllEntriesSync()
        val existingPairs = HashSet<String>(existingEntries.size)
        for (e in existingEntries) {
            existingPairs.add("${e.normalizedName}|${e.normalizedPhone}|${e.rawPhone}")
        }

        val existingSource = database.importSourceDao().findMatchingSource(fileUriHash, fileName)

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

            val dedupKey = "$normName|${phoneRes.normalizedPhone}|${phoneRes.rawPhone}"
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
        fun sha256(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
