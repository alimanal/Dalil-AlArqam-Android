package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Transaction
import com.example.data.db.entity.ExternalSqliteMappingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExternalSqliteMappingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(mapping: ExternalSqliteMappingEntity): Long

    @Update
    suspend fun update(mapping: ExternalSqliteMappingEntity)

    @Query("SELECT * FROM external_sqlite_mappings WHERE sourceId = :sourceId ORDER BY createdAt, id")
    fun observeForSource(sourceId: Long): Flow<List<ExternalSqliteMappingEntity>>

    @Query("SELECT * FROM external_sqlite_mappings WHERE sourceId = :sourceId AND enabled = 1 ORDER BY createdAt, id")
    suspend fun getEnabledForSource(sourceId: Long): List<ExternalSqliteMappingEntity>

    @Query("SELECT * FROM external_sqlite_mappings WHERE sourceId = :sourceId ORDER BY createdAt, id")
    suspend fun getForSource(sourceId: Long): List<ExternalSqliteMappingEntity>

    @Query("DELETE FROM external_sqlite_mappings WHERE id = :mappingId AND sourceId = :sourceId")
    suspend fun delete(sourceId: Long, mappingId: Long)

    @Query("DELETE FROM external_sqlite_mappings WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: Long)

    @Query("DELETE FROM external_sqlite_mappings WHERE sourceId = :sourceId AND mappingKey LIKE 'legacy:%'")
    suspend fun deleteLegacyForSource(sourceId: Long)

    /** Atomically replaces only the compatibility mapping; user-created mappings are preserved. */
    @Transaction
    suspend fun replaceLegacyMapping(mapping: ExternalSqliteMappingEntity): Long {
        deleteLegacyForSource(mapping.sourceId)
        return put(mapping)
    }
}
