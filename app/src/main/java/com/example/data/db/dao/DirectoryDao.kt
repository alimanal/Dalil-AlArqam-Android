package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.room.Update
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.DuplicateRecordSummary
import com.example.data.db.model.MultiNamePhoneSummary
import com.example.data.db.model.MultiPhoneNameSummary
import com.example.data.db.model.NameFrequency
import kotlinx.coroutines.flow.Flow

@Dao
interface DirectoryDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entries: List<DirectoryEntryEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: DirectoryEntryEntity): Long

    @Update
    suspend fun update(entry: DirectoryEntryEntity)

    @Query("DELETE FROM directory_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM directory_entries WHERE sourceId = :sourceId")
    suspend fun deleteBySourceId(sourceId: Long)

    @Query("DELETE FROM directory_entries WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM directory_entries")
    suspend fun deleteAll()

    @Query("UPDATE directory_entries SET categoryId = :categoryId, updatedAt = :updatedAt WHERE id = :entryId")
    suspend fun assignCategory(entryId: Long, categoryId: Long?, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE directory_entries SET categoryId = :categoryId, updatedAt = :updatedAt WHERE id IN (:entryIds)")
    suspend fun assignCategoryBulk(entryIds: List<Long>, categoryId: Long?, updatedAt: Long = System.currentTimeMillis())

    @Query("SELECT * FROM directory_entries WHERE sourceId = :sourceId ORDER BY sheetOrTableName, rowNumber")
    suspend fun getEntriesForSourceSync(sourceId: Long): List<DirectoryEntryEntity>

    @Query("SELECT * FROM directory_entries ORDER BY id ASC")
    suspend fun getAllEntriesSync(): List<DirectoryEntryEntity>

    @Query("SELECT COALESCE(MAX(id), 0) FROM directory_entries")
    suspend fun getMaxEntryIdSync(): Long

    @Query("SELECT COUNT(*) FROM directory_entries")
    suspend fun getTotalEntriesCountSync(): Long

    /** Keyset page used by streaming backup; avoids OFFSET scans and full-table materialization. */
    @Query("SELECT * FROM directory_entries WHERE id > :afterId AND id <= :maxId ORDER BY id ASC LIMIT :limit")
    suspend fun getEntriesAfterId(afterId: Long, maxId: Long, limit: Int): List<DirectoryEntryEntity>

    /** Exact duplicate candidates for a bounded import-preview batch. */
    @RawQuery(observedEntities = [DirectoryEntryEntity::class])
    suspend fun findExistingIdentityCandidates(query: SupportSQLiteQuery): List<DirectoryEntryEntity>

    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        ORDER BY e.id DESC
        LIMIT :limit OFFSET :offset
        """
    )
    fun observePagedEntries(limit: Int, offset: Int): Flow<List<DirectoryEntryWithDetails>>

    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE e.hasPhone = 0
        ORDER BY e.id DESC
        LIMIT :limit
        """
    )
    fun observeNameOnlyEntries(limit: Int = 500): Flow<List<DirectoryEntryWithDetails>>

    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE e.hasPhone = 1 AND e.isValidPhone = 0
        ORDER BY e.id DESC
        LIMIT :limit
        """
    )
    fun observeInvalidPhoneEntries(limit: Int = 500): Flow<List<DirectoryEntryWithDetails>>

    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE e.sourceId = :sourceId
        ORDER BY e.sheetOrTableName, e.rowNumber
        LIMIT :limit
        """
    )
    fun observeEntriesBySource(sourceId: Long, limit: Int = 500): Flow<List<DirectoryEntryWithDetails>>

    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE e.categoryId = :categoryId
        ORDER BY e.id DESC
        LIMIT :limit
        """
    )
    fun observeEntriesByCategory(categoryId: Long, limit: Int = 500): Flow<List<DirectoryEntryWithDetails>>

    // Fast exact + national digits lookup for Caller ID (background service)
    @Query(
        """
        SELECT e.rawName AS rawName,
               e.normalizedName AS normalizedName,
               COUNT(*) AS occurrenceCount,
               GROUP_CONCAT(DISTINCT s.fileName) AS sourcesSummary,
               MAX(c.name) AS categoryName
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE (e.normalizedPhone = :normalizedPhone AND :normalizedPhone != '')
           OR (e.nationalDigits = :nationalDigits AND :nationalDigits != '')
        GROUP BY e.normalizedName
        ORDER BY occurrenceCount DESC, e.rawName ASC
        LIMIT 1000
        """
    )
    suspend fun lookupCallerNamesByPhone(
        normalizedPhone: String,
        nationalDigits: String
    ): List<NameFrequency>

    @Query(
        """
        SELECT COUNT(*) FROM directory_entries
        WHERE (normalizedPhone = :normalizedPhone AND :normalizedPhone != '')
           OR (nationalDigits = :nationalDigits AND :nationalDigits != '')
        """
    )
    suspend fun countMatchingEntriesByPhone(
        normalizedPhone: String,
        nationalDigits: String
    ): Int

    // Index-friendly exact and prefix lookup. The contains scan is deliberately separate.
    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE (:e164Query != '' AND e.normalizedPhone = :e164Query)
           OR (:digits != '' AND e.nationalDigits >= :digits
               AND e.nationalDigits < :digitsUpperBound)
        ORDER BY
            CASE
                WHEN :e164Query != '' AND e.normalizedPhone = :e164Query THEN 0
                WHEN :digits != '' AND e.nationalDigits = :digits THEN 1
                ELSE 2
            END,
            e.id DESC
        LIMIT :limit
        """
    )
    suspend fun searchByPhoneFast(
        digits: String,
        digitsUpperBound: String,
        e164Query: String,
        limit: Int = 300
    ): List<DirectoryEntryWithDetails>

    // Compatibility path for embedded-digit searches. Called only after the indexed path
    // when the fast result set is smaller than the requested result limit.
    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE (:digits != '' AND (
                e.normalizedPhone LIKE '%' || :digits || '%'
                OR e.nationalDigits LIKE '%' || :digits || '%'
           ))
           OR (:rawQuery != '' AND e.rawPhone LIKE '%' || :rawQuery || '%')
        ORDER BY e.id DESC
        LIMIT :limit
        """
    )
    suspend fun searchByPhoneContains(
        digits: String,
        rawQuery: String,
        limit: Int = 300
    ): List<DirectoryEntryWithDetails>

    // Fast FTS4 search for Arabic/Latin names
    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN directory_entries_fts fts ON e.id = fts.rowid
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE directory_entries_fts MATCH :ftsQuery
        LIMIT :limit
        """
    )
    suspend fun searchByFts(ftsQuery: String, limit: Int = 300): List<DirectoryEntryWithDetails>

    // Infix fallback for partial/condensed Arabic names. The leading wildcard can
    // scan the legacy directory table, so SearchEngine calls this only when FTS did
    // not already produce the requested number of sufficiently-scored results.
    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE e.normalizedName LIKE '%' || :normalizedQuery || '%'
           OR e.condensedName LIKE '%' || :condensedQuery || '%'
        LIMIT :limit
        """
    )
    suspend fun searchByNormalizedLike(
        normalizedQuery: String,
        condensedQuery: String,
        limit: Int = 300
    ): List<DirectoryEntryWithDetails>

    // Fuzzy candidate fetch using first token/character prefix or condensed prefix
    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE e.normalizedName LIKE :prefix || '%'
           OR e.condensedName LIKE :condensedPrefix || '%'
           OR e.normalizedName LIKE '%' || :token || '%'
        LIMIT :limit
        """
    )
    suspend fun fetchFuzzyCandidates(
        prefix: String,
        condensedPrefix: String,
        token: String,
        limit: Int = 600
    ): List<DirectoryEntryWithDetails>

    @Query(
        """
        SELECT e.*, s.fileName AS sourceFileName, s.sourceType AS sourceType,
               c.name AS categoryName, c.colorHex AS categoryColorHex
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        LEFT JOIN categories c ON e.categoryId = c.id
        WHERE (e.normalizedPhone = :normalizedPhone AND :normalizedPhone != '')
           OR (e.nationalDigits = :nationalDigits AND :nationalDigits != '')
        ORDER BY e.id DESC
        """
    )
    suspend fun getAllEntriesForPhone(
        normalizedPhone: String,
        nationalDigits: String
    ): List<DirectoryEntryWithDetails>

    @Query(
        """
        SELECT MAX(rawName) AS rawName,
               MAX(rawPhone) AS rawPhone,
               normalizedPhone AS normalizedPhone,
               COUNT(*) AS occurrenceCount,
               GROUP_CONCAT(DISTINCT s.fileName) AS filesSummary,
               GROUP_CONCAT(DISTINCT e.sheetOrTableName) AS sheetsSummary
        FROM directory_entries e
        INNER JOIN import_sources s ON e.sourceId = s.id
        GROUP BY e.normalizedName, e.normalizedPhone
        HAVING COUNT(*) > 1
        ORDER BY occurrenceCount DESC
        LIMIT :limit
        """
    )
    fun observeDuplicateRecords(limit: Int = 300): Flow<List<DuplicateRecordSummary>>

    @Query(
        """
        SELECT normalizedPhone AS normalizedPhone,
               MAX(rawPhone) AS sampleRawPhone,
               MAX(countryCode) AS countryCode,
               COUNT(DISTINCT normalizedName) AS distinctNameCount,
               COUNT(*) AS totalOccurrences,
               GROUP_CONCAT(DISTINCT rawName) AS namesPreview
        FROM directory_entries
        WHERE isValidPhone = 1 AND normalizedPhone != '' AND normalizedName != ''
        GROUP BY normalizedPhone
        HAVING COUNT(DISTINCT normalizedName) > 1
        ORDER BY distinctNameCount DESC, totalOccurrences DESC
        LIMIT :limit
        """
    )
    fun observePhonesWithMultipleNames(limit: Int = 300): Flow<List<MultiNamePhoneSummary>>

    @Query(
        """
        SELECT normalizedName AS normalizedName,
               MAX(rawName) AS sampleRawName,
               COUNT(DISTINCT normalizedPhone) AS distinctPhoneCount,
               COUNT(*) AS totalOccurrences,
               GROUP_CONCAT(DISTINCT rawPhone) AS phonesPreview
        FROM directory_entries
        WHERE normalizedName != '' AND isValidPhone = 1 AND normalizedPhone != ''
        GROUP BY normalizedName
        HAVING COUNT(DISTINCT normalizedPhone) > 1
        ORDER BY distinctPhoneCount DESC, totalOccurrences DESC
        LIMIT :limit
        """
    )
    fun observeNamesWithMultiplePhones(limit: Int = 300): Flow<List<MultiPhoneNameSummary>>

    // Real-time Statistics Queries
    @Query("SELECT COUNT(*) FROM directory_entries")
    fun observeTotalRecords(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT normalizedName) FROM directory_entries WHERE normalizedName != ''")
    fun observeTotalDistinctNames(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT normalizedPhone) FROM directory_entries WHERE isValidPhone = 1 AND normalizedPhone != ''")
    fun observeTotalDistinctNumbers(): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM (
            SELECT normalizedPhone FROM directory_entries
            WHERE isValidPhone = 1 AND normalizedPhone != '' AND normalizedName != ''
            GROUP BY normalizedPhone
            HAVING COUNT(DISTINCT normalizedName) > 1
        )
        """
    )
    fun observeNumbersWithMultipleNamesCount(): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM (
            SELECT normalizedName FROM directory_entries
            WHERE normalizedName != '' AND isValidPhone = 1 AND normalizedPhone != ''
            GROUP BY normalizedName
            HAVING COUNT(DISTINCT normalizedPhone) > 1
        )
        """
    )
    fun observeNamesWithMultipleNumbersCount(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT normalizedPhone) FROM directory_entries WHERE isValidPhone = 1 AND isYemeni = 1 AND normalizedPhone != ''")
    fun observeYemeniNumbersCount(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT normalizedPhone) FROM directory_entries WHERE isValidPhone = 1 AND isInternational = 1 AND normalizedPhone != ''")
    fun observeInternationalNumbersCount(): Flow<Int>

    @Query(
        """
        SELECT COALESCE(SUM(cnt - 1), 0) FROM (
            SELECT COUNT(*) AS cnt FROM directory_entries
            GROUP BY normalizedName, normalizedPhone
            HAVING COUNT(*) > 1
        )
        """
    )
    fun observeDuplicateCopiesCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM directory_entries WHERE hasPhone = 1 AND isValidPhone = 0")
    fun observeInvalidNumbersCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM directory_entries WHERE hasPhone = 0")
    fun observeNameOnlyRecordsCount(): Flow<Int>
}
