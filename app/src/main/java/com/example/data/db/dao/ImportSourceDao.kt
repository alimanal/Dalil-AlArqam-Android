package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.db.entity.ImportSourceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ImportSourceDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(source: ImportSourceEntity): Long

    @Update
    suspend fun update(source: ImportSourceEntity)

    @Query("SELECT * FROM import_sources ORDER BY importedAt DESC")
    fun observeAll(): Flow<List<ImportSourceEntity>>

    @Query("SELECT * FROM import_sources ORDER BY importedAt DESC")
    suspend fun getAllSync(): List<ImportSourceEntity>

    @Query("SELECT * FROM import_sources WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ImportSourceEntity?

    @Query("SELECT * FROM import_sources WHERE fileUriHash = :uriHash OR fileName = :fileName ORDER BY importedAt DESC LIMIT 1")
    suspend fun findMatchingSource(uriHash: String, fileName: String): ImportSourceEntity?

    /** Match the exact logical file contents, never its display name. */
    @Query("SELECT * FROM import_sources WHERE contentHash = :contentHash ORDER BY importedAt DESC LIMIT 1")
    suspend fun findByContentHash(contentHash: String): ImportSourceEntity?

    /** Match identical content only when it belongs to the same logical owner/source name. */
    @Query("SELECT * FROM import_sources WHERE contentHash = :contentHash AND fileName = :ownerName ORDER BY importedAt DESC LIMIT 1")
    suspend fun findByOwnerAndContentHash(ownerName: String, contentHash: String): ImportSourceEntity?

    /** Return the completed SQLite import committed by this exact WorkManager request. */
    @Query("SELECT * FROM import_sources WHERE importTaskId = :taskId LIMIT 1")
    suspend fun findByImportTaskId(taskId: String): ImportSourceEntity?

    /** Supports sources created by old builds that stored raw bytes in contentHash. */
    @Query("SELECT * FROM import_sources WHERE fileUriHash = :uriHash AND contentHash = :legacyHash ORDER BY importedAt DESC LIMIT 1")
    suspend fun findByLegacyUriAndContentHash(uriHash: String, legacyHash: String): ImportSourceEntity?

    @Query("DELETE FROM import_sources WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM import_sources")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM import_sources WHERE sourceType != 'SQLITE_DB' AND sourceType != 'MANUAL'")
    fun observeImportedFilesCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM import_sources WHERE sourceType = 'SQLITE_DB'")
    fun observeImportedDatabasesCount(): Flow<Int>

    @Query("SELECT MAX(importedAt) FROM import_sources")
    fun observeLastImportTimestamp(): Flow<Long?>
}
