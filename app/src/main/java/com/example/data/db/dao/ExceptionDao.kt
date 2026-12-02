package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.db.entity.ExceptionNumberEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExceptionDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ExceptionNumberEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<ExceptionNumberEntity>)

    @Query("DELETE FROM exception_numbers WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM exception_numbers")
    suspend fun deleteAll()

    @Query("SELECT * FROM exception_numbers ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ExceptionNumberEntity>>

    @Query("SELECT * FROM exception_numbers ORDER BY createdAt DESC")
    suspend fun getAllSync(): List<ExceptionNumberEntity>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM exception_numbers
            WHERE suppressCallerPopup = 1
              AND ((normalizedPhone = :normalizedPhone AND :normalizedPhone != '')
                   OR rawPhone = :rawPhone)
        )
        """
    )
    suspend fun isSuppressedNumber(normalizedPhone: String, rawPhone: String): Boolean
}
