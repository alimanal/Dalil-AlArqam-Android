package com.example.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.example.security.SecurityManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

class DatabaseManager(
    private val context: Context,
    private val securityManager: SecurityManager,
    private val customFactory: SupportSQLiteOpenHelper.Factory? = null
) {
    @Volatile
    private var instance: DaleelDatabase? = null

    fun getDatabase(): DaleelDatabase {
        return instance ?: synchronized(this) {
            instance ?: buildDatabase().also { instance = it }
        }
    }

    private fun buildDatabase(): DaleelDatabase {
        val factory: SupportSQLiteOpenHelper.Factory = if (customFactory != null) {
            customFactory
        } else {
            System.loadLibrary("sqlcipher")
            val dekBytes = securityManager.getOrCreateDatabaseKey()
            SupportOpenHelperFactory(dekBytes)
        }

        return Room.databaseBuilder(
            context.applicationContext,
            DaleelDatabase::class.java,
            DaleelDatabase.DATABASE_NAME
        )
            .openHelperFactory(factory)
            .addMigrations(*DaleelDatabase.ALL_MIGRATIONS)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
    }

    fun getDatabaseSizeBytes(): Long {
        val dbFile = context.getDatabasePath(DaleelDatabase.DATABASE_NAME)
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        return listOf(dbFile, walFile, shmFile)
            .filter { it.exists() }
            .sumOf { it.length() }
    }

    fun closeDatabase() {
        synchronized(this) {
            instance?.close()
            instance = null
        }
    }
}
