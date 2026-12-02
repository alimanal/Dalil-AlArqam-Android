package com.example.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.model.CategoryWithCount
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(category: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(categories: List<CategoryEntity>)

    @Update
    suspend fun update(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM categories")
    suspend fun deleteAll()

    @Query("SELECT * FROM categories ORDER BY isDefault DESC, id ASC")
    suspend fun getAllSync(): List<CategoryEntity>

    @Query(
        """
        SELECT c.id, c.name, c.colorHex, c.iconName, c.isDefault, COUNT(e.id) AS entryCount
        FROM categories c
        LEFT JOIN directory_entries e ON e.categoryId = c.id
        GROUP BY c.id
        ORDER BY c.isDefault DESC, c.id ASC
        """
    )
    fun observeCategoriesWithCounts(): Flow<List<CategoryWithCount>>
}
