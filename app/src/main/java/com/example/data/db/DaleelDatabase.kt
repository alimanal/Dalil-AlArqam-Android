package com.example.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.db.dao.AppMetaDao
import com.example.data.db.dao.CategoryDao
import com.example.data.db.dao.DirectoryDao
import com.example.data.db.dao.ExceptionDao
import com.example.data.db.dao.ImportSourceDao
import com.example.data.db.entity.AppMetaEntity
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.DirectoryEntryFtsEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity

@Database(
    entities = [
        DirectoryEntryEntity::class,
        DirectoryEntryFtsEntity::class,
        ImportSourceEntity::class,
        CategoryEntity::class,
        ExceptionNumberEntity::class,
        AppMetaEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class DaleelDatabase : RoomDatabase() {
    abstract fun directoryDao(): DirectoryDao
    abstract fun importSourceDao(): ImportSourceDao
    abstract fun categoryDao(): CategoryDao
    abstract fun exceptionDao(): ExceptionDao
    abstract fun appMetaDao(): AppMetaDao

    companion object {
        const val DATABASE_NAME = "daleel_alarqam_encrypted.db"

        val DEFAULT_CATEGORIES = listOf(
            CategoryEntity(name = "أفراد", colorHex = "#0E6B5E", iconName = "person", isDefault = true),
            CategoryEntity(name = "شركات", colorHex = "#1E5F8A", iconName = "business", isDefault = true),
            CategoryEntity(name = "مؤسسات", colorHex = "#7D5D18", iconName = "apartment", isDefault = true),
            CategoryEntity(name = "جهات أخرى", colorHex = "#5A5A6E", iconName = "label", isDefault = true)
        )

        // Preserves all user data safely across future app updates without destructive fallback.
        val ALL_MIGRATIONS: Array<Migration> = emptyArray()

        val SEED_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                val now = System.currentTimeMillis()
                DEFAULT_CATEGORIES.forEach { cat ->
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO categories (name, colorHex, iconName, isDefault, createdAt)
                        VALUES (?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any>(cat.name, cat.colorHex, cat.iconName, if (cat.isDefault) 1 else 0, now)
                    )
                }
            }
        }
    }
}
