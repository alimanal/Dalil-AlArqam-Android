package com.example.data.db.model

import androidx.room.Embedded
import com.example.data.db.entity.DirectoryEntryEntity

data class InternalDirectorySearchHit(
    val rawName: String,
    val phoneKey: String,
    val rawPhone: String,
    val nationalDigits: String,
    val countryCode: String,
    val sourceNames: String,
    val occurrences: Int
)

data class DirectoryEntryWithDetails(
    @Embedded val entry: DirectoryEntryEntity,
    val sourceFileName: String,
    val sourceType: String,
    val categoryName: String?,
    val categoryColorHex: String?
)

/**
 * Read-only projection of the compact directory used by current imports and caller-ID.
 * One row represents a distinct name/phone relation (or a name-only/phone-only record),
 * while sourceNames retains all known source files without expanding the compact tables.
 */
data class CompactDirectoryManagementEntry(
    val id: String,
    val rawName: String,
    val rawPhone: String,
    val normalizedPhone: String,
    val countryCode: String,
    val isValidPhone: Boolean,
    val sourceNames: String,
    val occurrenceCount: Int,
    val isNameOnly: Boolean
)

data class NameFrequency(
    val rawName: String,
    val normalizedName: String,
    val occurrenceCount: Int,
    val sourcesSummary: String,
    val categoryName: String?
)

data class DuplicateRecordSummary(
    val rawName: String,
    val rawPhone: String,
    val normalizedPhone: String,
    val occurrenceCount: Int,
    val filesSummary: String,
    val sheetsSummary: String
)

data class MultiNamePhoneSummary(
    val normalizedPhone: String,
    val sampleRawPhone: String,
    val countryCode: String,
    val distinctNameCount: Int,
    val totalOccurrences: Int,
    val namesPreview: String
)

data class MultiPhoneNameSummary(
    val normalizedName: String,
    val sampleRawName: String,
    val distinctPhoneCount: Int,
    val totalOccurrences: Int,
    val phonesPreview: String
)

data class CategoryWithCount(
    val id: Long,
    val name: String,
    val colorHex: String,
    val iconName: String,
    val isDefault: Boolean,
    val entryCount: Int
)

data class DatabaseStats(
    val totalRecords: Int = 0,
    val totalDistinctNames: Int = 0,
    val totalDistinctNumbers: Int = 0,
    val numbersWithMultipleNames: Int = 0,
    val namesWithMultipleNumbers: Int = 0,
    val yemeniNumbersCount: Int = 0,
    val internationalNumbersCount: Int = 0,
    val importedFilesCount: Int = 0,
    val importedDatabasesCount: Int = 0,
    val duplicateRecordsCount: Int = 0,
    val invalidNumbersCount: Int = 0,
    val nameOnlyRecordsCount: Int = 0,
    val databaseSizeBytes: Long = 0L,
    val lastImportTimestamp: Long? = null,
    val externalSqliteSourcesCount: Int = 0,
    val externalSqlitePhoneCellsCount: Long = 0L,
    val externalSqliteStatisticsPendingCount: Int = 0,
    val externalSqliteStatisticsUnavailableCount: Int = 0
)

data class CallerExternalRecordTarget(
    val sourceId: Long,
    val sourceName: String,
    val table: String,
    val rowId: Long
)

data class CallerLookupResult(
    val queriedRawNumber: String,
    val normalizedNumber: String,
    val isExempted: Boolean,
    val primaryName: String?,
    val namesByFrequency: List<NameFrequency>,
    val totalMatchingEntries: Int,
    val simLabel: String? = null,
    val externalRelationshipDetails: List<String> = emptyList(),
    val externalRecordTargets: List<CallerExternalRecordTarget> = emptyList()
)
