package com.example

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.work.Configuration
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.example.data.db.DatabaseManager
import com.example.data.preferences.AppPreferences
import com.example.data.repository.DirectoryRepository
import com.example.data.repository.SmsArchiveRepository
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

    val smsArchives: SmsArchiveRepository by lazy {
        val db = databaseManager.getDatabase()
        SmsArchiveRepository(db.smsArchiveDao(), db.internalDirectoryDao())
    }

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
        SearchEngine(db.directoryDao(), db.exceptionDao(), externalSqliteSources, db.internalDirectoryDao())
    }

    val importEngine: ImportEngine by lazy {
        ImportEngine(databaseManager.getDatabase(), userAccounts)
    }

    val backupEngine: BackupEngine by lazy {
        BackupEngine(
            database = databaseManager.getDatabase(),
            userAccounts = userAccounts,
            filesDir = context.applicationContext.filesDir,
            deviceKeyProvider = securityManager::getOrCreateDatabaseKey
        )
    }
}

class DaleelApplication : Application(), Configuration.Provider {
    // WorkManager's automatic Startup initializer is intentionally absent in the merged
    // app manifest. Providing configuration lets WorkManager initialize lazily and safely
    // when external SQLite indexing is first scheduled (including call-screening paths).
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    lateinit var container: AppContainer
        private set

    // A call lookup must outlive a short-lived CallScreeningService binding.
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var databaseStartupFailure: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        databaseStartupFailure = try {
            container.databaseManager.getDatabase().openHelper.writableDatabase
            null
        } catch (error: Exception) {
            Log.e("DaleelApplication", "Database startup failed; original user data was preserved", error)
            error.localizedMessage ?: "تعذر فتح قاعدة البيانات الحالية بأمان."
        }
    }

    fun retryDatabaseStartup(): Boolean {
        return try {
            container.databaseManager.closeDatabase()
            container.databaseManager.getDatabase().openHelper.writableDatabase
            databaseStartupFailure = null
            true
        } catch (error: Exception) {
            Log.e("DaleelApplication", "Database startup retry failed; original user data was preserved", error)
            databaseStartupFailure = error.localizedMessage ?: "تعذر فتح قاعدة البيانات الحالية بأمان."
            false
        }
    }
}
