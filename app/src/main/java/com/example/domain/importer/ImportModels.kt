package com.example.domain.importer

import com.example.data.db.entity.DirectoryEntryEntity

enum class ImportSourceType(val arabicLabel: String) {
    XLSX("ملف Excel (XLSX)"),
    XLS("ملف Excel (XLS)"),
    CSV("ملف نصي (CSV)"),
    SQLITE_DB("قاعدة بيانات SQLite"),
    VCF("ملف جهات اتصال (VCF)"),
    BATCH("مجموعة ملفات")
}

data class ParsedSheetTable(
    val name: String,
    val headers: List<String>,
    val rows: List<List<String>>,
    val hasHeaderRow: Boolean,
    val detectedNameColumn: Int?,
    val detectedPhoneColumns: List<Int>,
    /** One-based source row where the first importable data row starts. */
    val firstDataRowNumber: Int = if (hasHeaderRow) 2 else 1,
    /** Total non-empty source data rows; preview tables may retain only a bounded sample. */
    val sourceRowCount: Long = rows.size.toLong(),
    /** First five non-empty source rows, retained for classification before header detection. */
    val sourceTopRows: List<List<String>> = emptyList(),
    /** Last five non-empty source rows, retained for end-of-table classification markers. */
    val sourceBottomRows: List<List<String>> = emptyList()
)

data class SheetColumnMapping(
    val sheetOrTableName: String,
    val include: Boolean = true,
    val hasHeaderRow: Boolean = true,
    val nameColumnIndex: Int?,
    val phoneColumnIndices: List<Int>
)

data class ParsedContactCandidate(
    val rawName: String,
    val rawPhone: String,
    val sheetOrTableName: String,
    val rowNumber: Int,
    val sourceColumnName: String
)

data class PreparedImportEntry(
    val entity: DirectoryEntryEntity,
    val isDuplicateInBatch: Boolean,
    val matchesExistingInDb: Boolean
)

data class ImportPreviewSummary(
    val fileName: String,
    val sourceType: ImportSourceType,
    val sheetOrTableCount: Int,
    val totalDetectedRecords: Int,
    val namesCount: Int,
    val phoneNumbersCount: Int,
    val validNumbersCount: Int,
    val invalidNumbersCount: Int,
    val nameOnlyRecordsCount: Int,
    val duplicateRecordsCount: Int,
    val sampleRows: List<ParsedContactCandidate>,
    val existingSourceIdForReimport: Long? = null,
    /** Number of SQLite query rows; distinct from expanded candidate count. */
    val sourceRowsCount: Long = -1L,
    /** True when counts and validity ratios are derived from a bounded sample, not every row. */
    val isSampledPreview: Boolean = false
)

data class SqliteColumnInfo(
    val name: String,
    val type: String,
    val isPrimaryKey: Boolean,
    /** 1-based position in the declared composite PRIMARY KEY; zero means not a key. */
    val primaryKeyPosition: Int = 0
)

data class SqliteForeignKeyInfo(
    val fromColumn: String,
    val targetTable: String,
    val toColumn: String
)

data class SqliteTableInfo(
    val name: String,
    val columns: List<SqliteColumnInfo>,
    val foreignKeys: List<SqliteForeignKeyInfo>,
    val rowCount: Int,
    val sampleRows: List<List<String>>,
    val suggestedNameCol: String? = null,
    val suggestedPhoneCols: List<String> = emptyList(),
    /** False for views and WITHOUT ROWID tables; used for deterministic resume ordering. */
    val supportsRowId: Boolean = true,
    /** Fast non-exact estimate from MAX(rowid) or sqlite_stat1; -1 when unavailable. */
    val estimatedRowCount: Long = -1L
)

enum class SqliteJoinMode(val arabicLabel: String) {
    SINGLE_TABLE("جدول واحد (الأسماء والأرقام معاً)"),
    ONE_TO_MANY("جدولان مرتبطان (جدول أسماء + جدول أرقام)"),
    MANY_TO_MANY("ثلاثة جداول (علاقة متعدد لمتعدد)")
}

data class SqliteMappingConfig(
    val joinMode: SqliteJoinMode,
    val namesTable: String,
    val nameColumn: String,
    val namesJoinKeyColumn: String? = null,
    val phonesTable: String? = null,
    val phoneColumns: List<String> = emptyList(),
    val phonesJoinKeyColumn: String? = null,
    val bridgeTable: String? = null,
    val bridgeToNamesColumn: String? = null,
    val bridgeToPhonesColumn: String? = null
)

data class ModifiedEntryDiff(
    val existing: DirectoryEntryEntity,
    val incoming: DirectoryEntryEntity
)

data class ReimportDiffReport(
    val sourceId: Long,
    val fileName: String,
    val addedEntries: List<DirectoryEntryEntity>,
    val modifiedEntries: List<ModifiedEntryDiff>,
    val deletedEntries: List<DirectoryEntryEntity>,
    val unchangedCount: Int
)

data class ImportExecutionResult(
    val sourceId: Long,
    val fileName: String,
    val insertedCount: Int,
    val validPhonesCount: Int,
    val invalidPhonesCount: Int,
    val nameOnlyCount: Int
)


/** Stable identity for worksheets with the same declared headers and column order. */
object SpreadsheetTemplateIdentity {
    fun key(headers: List<String>, hasHeaderRow: Boolean): String? {
        if (!hasHeaderRow || headers.isEmpty()) return null
        return headers.joinToString("|") {
            com.example.domain.normalization.ArabicNormalizer.normalize(it).replace(" ", "").trim()
        }
    }
}
