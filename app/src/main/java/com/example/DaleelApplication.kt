package com.example

import android.app.Application
import android.content.Context
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.example.data.db.DatabaseManager
import com.example.data.preferences.AppPreferences
import com.example.data.repository.DirectoryRepository
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.search.SearchEngine
import com.example.security.AndroidKeystoreSealer
import com.example.security.BackupEngine
import com.example.security.MasterKeySealer
import com.example.security.SecurityManager
import com.example.security.UserAccountManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(
    context: Context,
    customSealer: MasterKeySealer? = null,
    customDbFactory: SupportSQLiteOpenHelper.Factory? = null
) {
    val userAccounts: UserAccountManager = UserAccountManager(context, customSealer ?: AndroidKeystoreSealer())

    val securityManager: SecurityManager = if (customSealer != null) {
        SecurityManager(context, customSealer)
    } else {
        SecurityManager(context)
    }

    val databaseManager: DatabaseManager = DatabaseManager(
        context = context,
        securityManager = securityManager,
        customFactory = customDbFactory
    )

    val preferences: AppPreferences = AppPreferences(context)
    val repository: DirectoryRepository = DirectoryRepository(databaseManager, userAccounts)

    /** Registry for read-only external SQLite databases; no source rows are copied into Room. */
    val externalSqliteSources: ExternalSqliteSourceRepository by lazy {
        ExternalSqliteSourceRepository(
            contentResolver = context.applicationContext.contentResolver,
            database = databaseManager.getDatabase(),
            appContext = context.applicationContext,
            filesDir = context.applicationContext.filesDir
        )
    }

    val searchEngine: SearchEngine by lazy {
        val db = databaseManager.getDatabase()
        SearchEngine(db.directoryDao(), db.exceptionDao(), externalSqliteSources)
    }

    val importEngine: ImportEngine by lazy {
        ImportEngine(databaseManager.getDatabase(), userAccounts)
    }

    val backupEngine: BackupEngine by lazy {
        BackupEngine(databaseManager.getDatabase(), userAccounts)
    }
}

class DaleelApplication : Application() {
    lateinit var container: AppContainer
        private set

    // A call lookup must outlive a short-lived CallScreeningService binding.
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
