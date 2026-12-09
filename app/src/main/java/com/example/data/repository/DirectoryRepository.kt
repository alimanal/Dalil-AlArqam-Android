package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.db.DaleelDatabase
import com.example.data.db.DatabaseManager
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.model.CategoryWithCount
import com.example.data.db.model.CompactDirectoryManagementEntry
import com.example.data.db.model.DatabaseStats
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.DuplicateRecordSummary
import com.example.data.db.model.MultiNamePhoneSummary
import com.example.data.db.model.MultiPhoneNameSummary
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import com.example.security.OwnerPermission
import com.example.security.UserAccountManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

class DirectoryRepository(
    private val databaseManager: DatabaseManager,
    private val userAccounts: UserAccountManager? = null
) {
    private fun requireOwner(permission: OwnerPermission) {
        if (userAccounts != null && !userAccounts.isAllowed(permission)) {
            throw SecurityException("هذه العملية متاحة للمدير فقط")
        }
    }
    private val db: DaleelDatabase get() = databaseManager.getDatabase()
    private val directoryDao get() = db.directoryDao()
    private val internalDirectoryDao get() = db.internalDirectoryDao()
    private val sourceDao get() = db.importSourceDao()
    private val categoryDao get() = db.categoryDao()
    private val exceptionDao get() = db.exceptionDao()

    fun observeStats(): Flow<DatabaseStats> {
        val legacyCoreCounts = combine(
            directoryDao.observeTotalRecords(),
            directoryDao.observeTotalDistinctNames(),
            directoryDao.observeTotalDistinctNumbers(),
            directoryDao.observeNumbersWithMultipleNamesCount(),
            directoryDao.observeNamesWithMultipleNumbersCount()
        ) { total, names, numbers, multiNames, multiPhones ->
            intArrayOf(total, names, numbers, multiNames, multiPhones)
        }
        val compactCoreCounts = combine(
            internalDirectoryDao.observeCompactRecordCount(),
            internalDirectoryDao.observeCompactDistinctNameCount(),
            internalDirectoryDao.observeCompactPhoneCount(),
            internalDirectoryDao.observeCompactPhonesWithMultipleNames(),
            internalDirectoryDao.observeCompactNamesWithMultiplePhones()
        ) { records, names, phones, multiNames, multiPhones ->
            intArrayOf(records, names, phones, multiNames, multiPhones)
        }
        val coreCounts = combine(legacyCoreCounts, compactCoreCounts) { legacy, compact ->
            intArrayOf(
                legacy[0] + compact[0],
                legacy[1] + compact[1],
                legacy[2] + compact[2],
                legacy[3] + compact[3],
                legacy[4] + compact[4]
            )
        }

        val legacyRegionAndQuality = combine(
            directoryDao.observeYemeniNumbersCount(),
            directoryDao.observeInternationalNumbersCount(),
            directoryDao.observeDuplicateCopiesCount(),
            directoryDao.observeInvalidNumbersCount(),
            directoryDao.observeNameOnlyRecordsCount()
        ) { yemeni, intl, dups, invalid, nameOnly ->
            intArrayOf(yemeni, intl, dups, invalid, nameOnly)
        }
        val compactRegionQuality = combine(
            internalDirectoryDao.observeCompactYemeniPhoneCount(),
            internalDirectoryDao.observeCompactInternationalPhoneCount(),
            internalDirectoryDao.observeCompactInvalidPhoneCount(),
            internalDirectoryDao.observeCompactNameOnlyCount(),
            internalDirectoryDao.observeCompactDuplicateCopiesCount()
        ) { yemeni, international, invalid, nameOnly, duplicateCopies ->
            intArrayOf(yemeni, international, invalid, nameOnly, duplicateCopies)
        }
        val regionAndQuality = combine(legacyRegionAndQuality, compactRegionQuality) { legacy, compact ->
            intArrayOf(
                legacy[0] + compact[0],
                legacy[1] + compact[1],
                legacy[2] + compact[4],
                legacy[3] + compact[2],
                legacy[4] + compact[3]
            )
        }

        val sourcesFlow = combine(
            sourceDao.observeImportedFilesCount(),
            sourceDao.observeImportedDatabasesCount(),
            sourceDao.observeLastImportTimestamp()
        ) { files, dbs, lastTs ->
            Triple(files, dbs, lastTs)
        }

        return combine(coreCounts, regionAndQuality, sourcesFlow) { core, rq, src ->
            DatabaseStats(
                totalRecords = core[0],
                totalDistinctNames = core[1],
                totalDistinctNumbers = core[2],
                numbersWithMultipleNames = core[3],
                namesWithMultipleNumbers = core[4],
                yemeniNumbersCount = rq[0],
                internationalNumbersCount = rq[1],
                importedFilesCount = src.first,
                importedDatabasesCount = src.second,
                duplicateRecordsCount = rq[2],
                invalidNumbersCount = rq[3],
                nameOnlyRecordsCount = rq[4],
                databaseSizeBytes = databaseManager.getDatabaseSizeBytes(),
                lastImportTimestamp = src.third
            )
        }
    }

    fun observeAllEntries(limit: Int = 500, offset: Int = 0): Flow<List<DirectoryEntryWithDetails>> =
        directoryDao.observePagedEntries(limit, offset)

    fun observeCompactManagementEntries(limit: Int = 500): Flow<List<CompactDirectoryManagementEntry>> =
        internalDirectoryDao.observeCompactManagementEntries(limit)

    fun observeCompactNameOnlyManagementEntries(limit: Int = 500): Flow<List<CompactDirectoryManagementEntry>> =
        internalDirectoryDao.observeCompactNameOnlyManagementEntries(limit)

    fun observeNameOnlyEntries(): Flow<List<DirectoryEntryWithDetails>> =
        directoryDao.observeNameOnlyEntries()

    fun observeInvalidPhoneEntries(): Flow<List<DirectoryEntryWithDetails>> =
        directoryDao.observeInvalidPhoneEntries()

    fun observeEntriesBySource(sourceId: Long): Flow<List<DirectoryEntryWithDetails>> =
        directoryDao.observeEntriesBySource(sourceId)

    fun observeEntriesByCategory(categoryId: Long): Flow<List<DirectoryEntryWithDetails>> =
        directoryDao.observeEntriesByCategory(categoryId)

    fun observeDuplicates(): Flow<List<DuplicateRecordSummary>> =
        combine(directoryDao.observeDuplicateRecords(), internalDirectoryDao.observeCompactDuplicateRecords()) { legacy, compact ->
            (compact + legacy).sortedByDescending { it.occurrenceCount }.take(300)
        }

    fun observePhonesWithMultipleNames(): Flow<List<MultiNamePhoneSummary>> =
        combine(
            directoryDao.observePhonesWithMultipleNames(),
            internalDirectoryDao.observeCompactPhonesWithMultipleNamesSummary()
        ) { legacy, compact ->
            (compact + legacy).distinctBy { it.normalizedPhone }.sortedWith(
                compareByDescending<MultiNamePhoneSummary> { it.distinctNameCount }
                    .thenByDescending { it.totalOccurrences }
            ).take(300)
        }

    fun observeNamesWithMultiplePhones(): Flow<List<MultiPhoneNameSummary>> =
        combine(
            directoryDao.observeNamesWithMultiplePhones(),
            internalDirectoryDao.observeCompactNamesWithMultiplePhonesSummary()
        ) { legacy, compact ->
            (compact + legacy).distinctBy { it.normalizedName }.sortedWith(
                compareByDescending<MultiPhoneNameSummary> { it.distinctPhoneCount }
                    .thenByDescending { it.totalOccurrences }
            ).take(300)
        }

    fun observeImportSources(): Flow<List<ImportSourceEntity>> =
        sourceDao.observeAll()

    fun observeCategoriesWithCounts(): Flow<List<CategoryWithCount>> =
        categoryDao.observeCategoriesWithCounts()

    fun observeExceptions(): Flow<List<ExceptionNumberEntity>> =
        exceptionDao.observeAll()

    suspend fun addManualEntry(
        rawName: String,
        rawPhone: String,
        categoryId: Long?,
        defaultRegion: String = "YE"
    ) {
        requireOwner(OwnerPermission.ADD_RECORD)
        val (normName, condensedName) = ArabicNormalizer.normalizeAndCondense(rawName)
        val phoneRes = PhoneNormalizer.normalize(rawPhone, defaultRegion)
        val now = System.currentTimeMillis()
        db.withTransaction {
            val manualSource = sourceDao.findMatchingSource("MANUAL_SOURCE", "إدخال يدوي")
            val sourceId = if (manualSource != null) {
                sourceDao.update(
                    manualSource.copy(
                        totalRecordsImported = manualSource.totalRecordsImported + 1,
                        validPhoneCount = manualSource.validPhoneCount + if (phoneRes.isValid) 1 else 0,
                        invalidPhoneCount = manualSource.invalidPhoneCount + if (phoneRes.hasPhone && !phoneRes.isValid) 1 else 0,
                        nameOnlyCount = manualSource.nameOnlyCount + if (!phoneRes.hasPhone) 1 else 0,
                        importedAt = now
                    )
                )
                manualSource.id
            } else {
                sourceDao.insert(
                    ImportSourceEntity(
                        fileName = "إدخال يدوي",
                        fileUriHash = "MANUAL_SOURCE",
                        contentHash = "MANUAL",
                        sourceType = "MANUAL",
                        sheetOrTableCount = 1,
                        totalRecordsImported = 1,
                        validPhoneCount = if (phoneRes.isValid) 1 else 0,
                        invalidPhoneCount = if (phoneRes.hasPhone && !phoneRes.isValid) 1 else 0,
                        nameOnlyCount = if (!phoneRes.hasPhone) 1 else 0,
                        importedAt = now
                    )
                )
            }

            directoryDao.insert(
                DirectoryEntryEntity(
                    sourceId = sourceId,
                    rawName = rawName.trim(),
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
                    sheetOrTableName = "إدخال يدوي",
                    rowNumber = 0,
                    sourceColumnName = "يدوي",
                    categoryId = categoryId,
                    recordFingerprint = "manual_${now}_${rawName}_${rawPhone}",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun updateEntry(
        entry: DirectoryEntryEntity,
        newName: String,
        newPhone: String,
        categoryId: Long?,
        defaultRegion: String = "YE"
    ) {
        requireOwner(OwnerPermission.EDIT_RECORD)
        val (normName, condensedName) = ArabicNormalizer.normalizeAndCondense(newName)
        val phoneRes = PhoneNormalizer.normalize(newPhone, defaultRegion)
        directoryDao.update(
            entry.copy(
                rawName = newName.trim(),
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
                categoryId = categoryId,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteEntry(id: Long) {
        requireOwner(OwnerPermission.DELETE_RECORD)
        directoryDao.deleteById(id)
    }

    suspend fun deleteSource(sourceId: Long) {
        requireOwner(OwnerPermission.DELETE_RECORD)
        sourceDao.deleteById(sourceId)
        internalDirectoryDao.deleteOriginsForSource(sourceId)
        internalDirectoryDao.deletePhoneOriginsForSource(sourceId)
        internalDirectoryDao.deleteNameOnlyForSource(sourceId)
        internalDirectoryDao.deleteOrphanNames()
        internalDirectoryDao.deleteOrphanPhones()
    }

    suspend fun assignCategory(entryId: Long, categoryId: Long?) {
        requireOwner(OwnerPermission.MANAGE_CATEGORIES)
        directoryDao.assignCategory(entryId, categoryId)
    }

    suspend fun createCategory(name: String, colorHex: String, iconName: String): Long {
        requireOwner(OwnerPermission.MANAGE_CATEGORIES)
        return categoryDao.insert(
            CategoryEntity(name = name.trim(), colorHex = colorHex, iconName = iconName, isDefault = false)
        )
    }

    suspend fun updateCategory(category: CategoryEntity) {
        requireOwner(OwnerPermission.MANAGE_CATEGORIES)
        categoryDao.update(category)
    }

    suspend fun deleteCategory(id: Long) {
        requireOwner(OwnerPermission.MANAGE_CATEGORIES)
        categoryDao.deleteById(id)
    }

    suspend fun addException(
        rawPhone: String,
        label: String,
        suppressCallerPopup: Boolean,
        defaultRegion: String = "YE"
    ) {
        requireOwner(OwnerPermission.MANAGE_EXCEPTIONS)
        val norm = PhoneNormalizer.normalize(rawPhone, defaultRegion)
        val key = norm.normalizedPhone.ifBlank { rawPhone.trim() }
        exceptionDao.upsert(
            ExceptionNumberEntity(
                rawPhone = rawPhone.trim(),
                normalizedPhone = key,
                label = label.trim(),
                suppressCallerPopup = suppressCallerPopup
            )
        )
    }

    suspend fun deleteException(id: Long) {
        requireOwner(OwnerPermission.MANAGE_EXCEPTIONS)
        exceptionDao.deleteById(id)
    }
}
