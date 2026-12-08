package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.data.db.entity.InternalDirectoryImportRow
import com.example.data.db.model.InternalDirectorySearchHit
import com.example.data.db.model.NameFrequency
import com.example.data.db.entity.InternalDirectoryNameEntity
import com.example.data.db.entity.InternalDirectoryNameOnlyEntity
import com.example.data.db.entity.InternalDirectoryOriginEntity
import com.example.data.db.entity.InternalDirectoryPhoneEntity
import com.example.data.db.entity.InternalDirectoryPhoneOriginEntity

@Dao
interface InternalDirectoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPhones(phones: List<InternalDirectoryPhoneEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNames(names: List<InternalDirectoryNameEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrigins(origins: List<InternalDirectoryOriginEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPhoneOrigins(origins: List<InternalDirectoryPhoneOriginEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNameOnlyEntries(entries: List<InternalDirectoryNameOnlyEntity>)

    @Query("SELECT * FROM internal_directory_names WHERE phoneKey IN (:phoneKeys)")
    suspend fun namesForPhones(phoneKeys: List<String>): List<InternalDirectoryNameEntity>

    /** Inserts one bounded chunk inside the importer's outer atomic source transaction. */
    suspend fun insertImportBatch(sourceId: Long, rows: List<InternalDirectoryImportRow>) {
        if (rows.isEmpty()) return
        val cleaned = rows.map { it.copy(rawName = it.rawName.trim()) }
        val phones = cleaned.asSequence()
            .filter { it.phoneKey.isNotBlank() }
            .distinctBy { it.phoneKey }
            .map {
                InternalDirectoryPhoneEntity(
                    phoneKey = it.phoneKey,
                    rawPhone = it.rawPhone,
                    nationalDigits = it.nationalDigits,
                    countryCode = it.countryCode,
                    isValid = it.isValid,
                    createdAt = it.createdAt
                )
            }.toList()
        if (phones.isNotEmpty()) insertPhones(phones)
        // Retain every original spelling that maps to the same canonical phone.
        val phoneOrigins = cleaned.asSequence()
            .filter { it.phoneKey.isNotBlank() }
            .distinctBy { it.phoneKey to it.rawPhone }
            .map {
                InternalDirectoryPhoneOriginEntity(
                    sourceId = sourceId,
                    phoneKey = it.phoneKey,
                    rawPhone = it.rawPhone
                )
            }.toList()
        if (phoneOrigins.isNotEmpty()) insertPhoneOrigins(phoneOrigins)

        val names = cleaned.asSequence()
            .filter { it.phoneKey.isNotBlank() && it.rawName.isNotEmpty() }
            .distinctBy { it.phoneKey to it.rawName }
            .map {
                InternalDirectoryNameEntity(
                    phoneKey = it.phoneKey,
                    rawName = it.rawName,
                    normalizedName = it.normalizedName,
                    condensedName = it.condensedName
                )
            }.toList()
        if (names.isNotEmpty()) insertNames(names)

        val nameOnly = cleaned.asSequence()
            .filter { it.phoneKey.isBlank() && it.rawName.isNotEmpty() }
            .distinctBy { it.rawName }
            .map {
                InternalDirectoryNameOnlyEntity(
                    sourceId = sourceId,
                    rawName = it.rawName,
                    normalizedName = it.normalizedName,
                    condensedName = it.condensedName
                )
            }.toList()
        if (nameOnly.isNotEmpty()) insertNameOnlyEntries(nameOnly)

        if (phones.isNotEmpty() && names.isNotEmpty()) {
            // Keep the IN-list below SQLite's conservative 999 bind-variable limit.
            val ids = phones.map { it.phoneKey }.distinct().chunked(400)
                .flatMap { keys -> namesForPhones(keys) }
                .associateBy { it.phoneKey to it.rawName }
            val origins = names.mapNotNull { name ->
                ids[name.phoneKey to name.rawName]?.id?.let { nameId ->
                    InternalDirectoryOriginEntity(sourceId = sourceId, nameId = nameId)
                }
            }.distinctBy { it.nameId }
            if (origins.isNotEmpty()) insertOrigins(origins)
        }
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPhone(phone: InternalDirectoryPhoneEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertName(name: InternalDirectoryNameEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrigin(origin: InternalDirectoryOriginEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNameOnly(entry: InternalDirectoryNameOnlyEntity): Long

    @Query("SELECT id FROM internal_directory_names WHERE phoneKey = :phoneKey AND rawName = :rawName LIMIT 1")
    suspend fun findNameId(phoneKey: String, rawName: String): Long?

    @Query("""
        SELECT n.id, n.phoneKey, n.rawName, n.normalizedName, n.condensedName
        FROM internal_directory_names n
        WHERE n.phoneKey = :phoneKey
        ORDER BY n.rawName COLLATE NOCASE
        LIMIT :limit
    """)
    suspend fun namesForPhone(phoneKey: String, limit: Int = 1000): List<InternalDirectoryNameEntity>

    @Query("""
        SELECT n.id, n.phoneKey, n.rawName, n.normalizedName, n.condensedName
        FROM internal_directory_names_fts f
        JOIN internal_directory_names n ON n.id = f.rowid
        WHERE internal_directory_names_fts MATCH :query
        LIMIT :limit
    """)
    suspend fun searchNamesFts(query: String, limit: Int = 300): List<InternalDirectoryNameEntity>

    @Query("""
        SELECT p.phoneKey
        FROM internal_directory_phones p
        WHERE p.phoneKey = :phoneKey
        LIMIT 1
    """)
    suspend fun findPhone(phoneKey: String): String?

    @Query("SELECT COUNT(*) FROM internal_directory_phones WHERE isValid = 1")
    fun observeCompactPhoneCount(): kotlinx.coroutines.flow.Flow<Int>

    @Query("""
        SELECT
            (SELECT COUNT(*) FROM internal_directory_names) +
            (SELECT COUNT(*) FROM internal_directory_name_only) +
            (SELECT COUNT(*) FROM internal_directory_phones p
             WHERE NOT EXISTS (SELECT 1 FROM internal_directory_names n WHERE n.phoneKey = p.phoneKey))
    """)
    fun observeCompactRecordCount(): kotlinx.coroutines.flow.Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT normalizedName FROM internal_directory_names
            UNION
            SELECT normalizedName FROM internal_directory_name_only
        ) WHERE normalizedName != ''
    """)
    fun observeCompactDistinctNameCount(): kotlinx.coroutines.flow.Flow<Int>

    @Query("SELECT COUNT(*) FROM internal_directory_phones WHERE isValid = 1 AND countryCode = 'YE'")
    fun observeCompactYemeniPhoneCount(): kotlinx.coroutines.flow.Flow<Int>

    @Query("SELECT COUNT(*) FROM internal_directory_phones WHERE isValid = 1 AND countryCode != '' AND countryCode != 'YE'")
    fun observeCompactInternationalPhoneCount(): kotlinx.coroutines.flow.Flow<Int>

    @Query("SELECT COUNT(*) FROM internal_directory_phones WHERE isValid = 0")
    fun observeCompactInvalidPhoneCount(): kotlinx.coroutines.flow.Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT phoneKey FROM internal_directory_names
            GROUP BY phoneKey HAVING COUNT(DISTINCT rawName) > 1
        )
    """)
    fun observeCompactPhonesWithMultipleNames(): kotlinx.coroutines.flow.Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT normalizedName FROM internal_directory_names
            WHERE normalizedName != ''
            GROUP BY normalizedName HAVING COUNT(DISTINCT phoneKey) > 1
        )
    """)
    fun observeCompactNamesWithMultiplePhones(): kotlinx.coroutines.flow.Flow<Int>

    @Query("SELECT COUNT(*) FROM internal_directory_name_only")
    fun observeCompactNameOnlyCount(): kotlinx.coroutines.flow.Flow<Int>

    // Stable keyset export APIs used by encrypted backup; each page is bounded.
    @Query("SELECT * FROM internal_directory_phones WHERE phoneKey > :afterKey ORDER BY phoneKey LIMIT :limit")
    suspend fun exportPhonesAfter(afterKey: String, limit: Int): List<InternalDirectoryPhoneEntity>

    @Query("SELECT * FROM internal_directory_names WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun exportNamesAfter(afterId: Long, limit: Int): List<InternalDirectoryNameEntity>

    @Query("SELECT * FROM internal_directory_name_only WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun exportNameOnlyAfter(afterId: Long, limit: Int): List<InternalDirectoryNameOnlyEntity>

    @Query("SELECT * FROM internal_directory_origins WHERE sourceId > :afterSourceId OR (sourceId = :afterSourceId AND nameId > :afterNameId) ORDER BY sourceId, nameId LIMIT :limit")
    suspend fun exportOriginsAfter(afterSourceId: Long, afterNameId: Long, limit: Int): List<InternalDirectoryOriginEntity>

    @Query("SELECT * FROM internal_directory_phone_origins WHERE sourceId > :afterSourceId OR (sourceId = :afterSourceId AND phoneKey > :afterPhoneKey) OR (sourceId = :afterSourceId AND phoneKey = :afterPhoneKey AND rawPhone > :afterRawPhone) ORDER BY sourceId, phoneKey, rawPhone LIMIT :limit")
    suspend fun exportPhoneOriginsAfter(afterSourceId: Long, afterPhoneKey: String, afterRawPhone: String, limit: Int): List<InternalDirectoryPhoneOriginEntity>

    @Query("SELECT COUNT(*) FROM internal_directory_phones")
    suspend fun countPhones(): Long

    @Query("SELECT COUNT(*) FROM internal_directory_names")
    suspend fun countNames(): Long

    @Query("SELECT COUNT(*) FROM internal_directory_name_only")
    suspend fun countNameOnly(): Long

    @Query("SELECT COUNT(*) FROM internal_directory_origins")
    suspend fun countOrigins(): Long

    @Query("SELECT COUNT(*) FROM internal_directory_phone_origins")
    suspend fun countPhoneOrigins(): Long

    @Transaction
    suspend fun addPhoneName(
        sourceId: Long,
        phoneKey: String,
        nationalDigits: String,
        countryCode: String,
        isValid: Boolean,
        rawName: String,
        normalizedName: String,
        condensedName: String,
        createdAt: Long
    ) {
        val exactName = rawName.trim()
        if (phoneKey.isBlank() || exactName.isEmpty()) return
        insertPhone(InternalDirectoryPhoneEntity(phoneKey = phoneKey, rawPhone = phoneKey, nationalDigits = nationalDigits, countryCode = countryCode, isValid = isValid, createdAt = createdAt))
        insertName(InternalDirectoryNameEntity(
            phoneKey = phoneKey,
            rawName = exactName,
            normalizedName = normalizedName,
            condensedName = condensedName
        ))
        val nameId = findNameId(phoneKey, exactName) ?: return
        insertOrigin(InternalDirectoryOriginEntity(sourceId = sourceId, nameId = nameId))
        insertPhoneOrigins(listOf(InternalDirectoryPhoneOriginEntity(sourceId, phoneKey, phoneKey)))
    }

    @Transaction
    suspend fun addNameWithoutPhone(
        sourceId: Long,
        rawName: String,
        normalizedName: String,
        condensedName: String
    ) {
        val exactName = rawName.trim()
        if (exactName.isEmpty()) return
        insertNameOnly(InternalDirectoryNameOnlyEntity(
            sourceId = sourceId,
            rawName = exactName,
            normalizedName = normalizedName,
            condensedName = condensedName
        ))
    }


    @Query("""
        SELECT COALESCE(n.rawName, '') AS rawName, p.phoneKey AS phoneKey,
               COALESCE(MAX(po.rawPhone), p.rawPhone) AS rawPhone,
               p.nationalDigits AS nationalDigits, p.countryCode AS countryCode,
               COALESCE(GROUP_CONCAT(DISTINCT s.fileName), '') AS sourceNames,
               COUNT(DISTINCT COALESCE(o.sourceId, po.sourceId)) AS occurrences
        FROM internal_directory_phones p
        LEFT JOIN internal_directory_names n ON n.phoneKey = p.phoneKey
        LEFT JOIN internal_directory_origins o ON o.nameId = n.id
        LEFT JOIN internal_directory_phone_origins po ON po.phoneKey = p.phoneKey
        LEFT JOIN import_sources s ON s.id = COALESCE(o.sourceId, po.sourceId)
        WHERE (:normalizedPhone != '' AND p.phoneKey = :normalizedPhone)
           OR (:nationalDigits != '' AND p.nationalDigits >= :nationalDigits
               AND p.nationalDigits < :digitsUpperBound)
        GROUP BY p.phoneKey, n.id
        ORDER BY n.rawName
        LIMIT :limit
    """)
    suspend fun searchPhonePrefix(
        normalizedPhone: String,
        nationalDigits: String,
        digitsUpperBound: String,
        limit: Int = 250
    ): List<InternalDirectorySearchHit>

    @Query("""
        SELECT n.rawName AS rawName, p.phoneKey AS phoneKey, p.rawPhone AS rawPhone,
               p.nationalDigits AS nationalDigits, p.countryCode AS countryCode,
               COALESCE(GROUP_CONCAT(DISTINCT s.fileName), '') AS sourceNames,
               COUNT(DISTINCT o.sourceId) AS occurrences
        FROM internal_directory_names_fts f
        JOIN internal_directory_names n ON n.id = f.rowid
        JOIN internal_directory_phones p ON p.phoneKey = n.phoneKey
        LEFT JOIN internal_directory_origins o ON o.nameId = n.id
        LEFT JOIN import_sources s ON s.id = o.sourceId
        WHERE internal_directory_names_fts MATCH :query
        GROUP BY n.id
        LIMIT :limit
    """)
    suspend fun searchNameHitsFts(query: String, limit: Int = 300): List<InternalDirectorySearchHit>

    @Query("""
        SELECT n.rawName AS rawName, '' AS phoneKey, '' AS rawPhone,
               '' AS nationalDigits, '' AS countryCode,
               COALESCE(GROUP_CONCAT(DISTINCT s.fileName), '') AS sourceNames,
               COUNT(DISTINCT n.sourceId) AS occurrences
        FROM internal_directory_name_only_fts f
        JOIN internal_directory_name_only n ON n.id = f.rowid
        LEFT JOIN import_sources s ON s.id = n.sourceId
        WHERE internal_directory_name_only_fts MATCH :query
        GROUP BY n.id
        LIMIT :limit
    """)
    suspend fun searchNameOnlyHitsFts(query: String, limit: Int = 300): List<InternalDirectorySearchHit>

    @Query("""
        SELECT n.rawName AS rawName,
               n.normalizedName AS normalizedName,
               COUNT(DISTINCT o.sourceId) AS occurrenceCount,
               COALESCE(GROUP_CONCAT(DISTINCT s.fileName), '') AS sourcesSummary,
               NULL AS categoryName
        FROM internal_directory_names n
        JOIN internal_directory_phones p ON p.phoneKey = n.phoneKey
        LEFT JOIN internal_directory_origins o ON o.nameId = n.id
        LEFT JOIN import_sources s ON s.id = o.sourceId
        WHERE (:normalizedPhone != '' AND p.phoneKey = :normalizedPhone)
           OR (:nationalDigits != '' AND p.nationalDigits = :nationalDigits)
        GROUP BY n.normalizedName, n.rawName
        ORDER BY occurrenceCount DESC, n.rawName
        LIMIT 1000
    """)
    suspend fun lookupCallerNames(
        normalizedPhone: String,
        nationalDigits: String
    ): List<NameFrequency>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restorePhones(items: List<InternalDirectoryPhoneEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restoreNames(items: List<InternalDirectoryNameEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restoreNameOnly(items: List<InternalDirectoryNameOnlyEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restoreOrigins(items: List<InternalDirectoryOriginEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restorePhoneOrigins(items: List<InternalDirectoryPhoneOriginEntity>)

    @Query("DELETE FROM internal_directory_phone_origins")
    suspend fun deleteAllPhoneOrigins()

    @Query("DELETE FROM internal_directory_origins")
    suspend fun deleteAllOrigins()

    @Query("DELETE FROM internal_directory_name_only")
    suspend fun deleteAllNameOnly()

    @Query("DELETE FROM internal_directory_names")
    suspend fun deleteAllNames()

    @Query("DELETE FROM internal_directory_phones")
    suspend fun deleteAllPhones()

    @Query("DELETE FROM internal_directory_names_fts")
    suspend fun clearNamesFts()

    @Query("DELETE FROM internal_directory_name_only_fts")
    suspend fun clearNameOnlyFts()

    @Query("DELETE FROM internal_directory_names WHERE id NOT IN (SELECT nameId FROM internal_directory_origins)")
    suspend fun deleteOrphanNames()

    @Query("DELETE FROM internal_directory_phones WHERE phoneKey NOT IN (SELECT phoneKey FROM internal_directory_names) AND phoneKey NOT IN (SELECT phoneKey FROM internal_directory_phone_origins)")
    suspend fun deleteOrphanPhones()

    @Query("DELETE FROM internal_directory_phone_origins WHERE sourceId = :sourceId")
    suspend fun deletePhoneOriginsForSource(sourceId: Long)

    @Query("DELETE FROM internal_directory_origins WHERE sourceId = :sourceId")
    suspend fun deleteOriginsForSource(sourceId: Long)

    @Query("DELETE FROM internal_directory_name_only WHERE sourceId = :sourceId")
    suspend fun deleteNameOnlyForSource(sourceId: Long)
}
