package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.db.entity.InternalDirectoryNameEntity
import com.example.data.db.entity.InternalDirectoryNameOnlyEntity
import com.example.data.db.entity.InternalDirectoryOriginEntity
import com.example.data.db.entity.InternalDirectoryPhoneEntity

@Dao
interface InternalDirectoryDao {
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

    @Query("SELECT COUNT(*) FROM internal_directory_phones")
    suspend fun countPhones(): Long

    @Query("SELECT COUNT(*) FROM internal_directory_names")
    suspend fun countNames(): Long

    @Query("SELECT COUNT(*) FROM internal_directory_name_only")
    suspend fun countNameOnly(): Long

    @Query("DELETE FROM internal_directory_origins WHERE sourceId = :sourceId")
    suspend fun deleteOriginsForSource(sourceId: Long)

    @Query("DELETE FROM internal_directory_name_only WHERE sourceId = :sourceId")
    suspend fun deleteNameOnlyForSource(sourceId: Long)
}
