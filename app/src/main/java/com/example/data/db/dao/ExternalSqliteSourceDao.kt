package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.db.entity.ExternalSqliteSourceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExternalSqliteSourceDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(source: ExternalSqliteSourceEntity): Long

    @Update
    suspend fun update(source: ExternalSqliteSourceEntity)

    @Query("SELECT * FROM external_sqlite_sources ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ExternalSqliteSourceEntity>>

    @Query("SELECT * FROM external_sqlite_sources ORDER BY createdAt DESC")
    suspend fun getAll(): List<ExternalSqliteSourceEntity>

    @Query("SELECT * FROM external_sqlite_sources WHERE enabled = 1 ORDER BY createdAt DESC")
    suspend fun getEnabled(): List<ExternalSqliteSourceEntity>

    @Query("SELECT * FROM external_sqlite_sources WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ExternalSqliteSourceEntity?

    @Query("SELECT * FROM external_sqlite_sources WHERE contentHash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): ExternalSqliteSourceEntity?

    @Query("UPDATE external_sqlite_sources SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE external_sqlite_sources SET indexingState = :state, lastIndexedRowId = :lastRowId, lastIndexedKey = :lastKey, lastError = :error WHERE id = :id")
    suspend fun updateIndexingState(id: Long, state: String, lastRowId: Long?, lastKey: String?, error: String?)

    @Query("UPDATE external_sqlite_sources SET indexingProgressDone = :done, indexingProgressTotal = :total WHERE id = :id")
    suspend fun updateIndexingProgress(id: Long, done: Long, total: Long)

    @Query("UPDATE external_sqlite_sources SET nameIndexState = :state, nameLastIndexedRowId = :lastRowId, nameLastIndexedKey = :lastKey, nameIndexError = :error WHERE id = :id")
    suspend fun updateNameIndexState(id: Long, state: String, lastRowId: Long?, lastKey: String?, error: String?)

    @Query("UPDATE external_sqlite_sources SET nameIndexingProgressDone = :done, nameIndexingProgressTotal = :total WHERE id = :id")
    suspend fun updateNameIndexProgress(id: Long, done: Long, total: Long)

    @Query("UPDATE external_sqlite_sources SET sourceRowCount = :rows, nonEmptyNameCount = :names, nonEmptyPhoneCount = :phones, statisticsState = :state, statisticsUpdatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStatistics(id: Long, rows: Long, names: Long, phones: Long, state: String, updatedAt: Long?)

    @Query("DELETE FROM external_sqlite_sources WHERE id = :id")
    suspend fun deleteById(id: Long)
}
