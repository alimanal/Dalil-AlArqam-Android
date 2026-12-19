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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
        ImportEngine(databaseManager.getDatabase(), userAccounts, context.applicationContext)
    }

    val backupEngine: BackupEngine by lazy {
        BackupEngine(
            database = databaseManager.getDatabase(),
            userAccounts = userAccounts,
            filesDir = context.applicationContext.filesDir,
            deviceKeyProvider = securityManager::getOrCreateDatabaseKey,
            appContext = context.applicationContext
        )
    }
}

data class DatabaseStartupState(val isChecking: Boolean = true, val errorMessage: String? = null)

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

    private val _databaseStartupState = MutableStateFlow(DatabaseStartupState())
    val databaseStartupState: StateFlow<DatabaseStartupState> = _databaseStartupState.asStateFlow()
    @Volatile private var startupCheckStarted = false

    override fun onCreate() {
        super.onCreate()
        // Keep Application startup lightweight. Room/SQLCipher open and migrations run on IO
        // only after MainActivity can display a loading or recovery state.
        container = AppContainer(this)
    }

    @Synchronized
    fun startDatabaseStartupCheck() {
        if (startupCheckStarted) return
        startupCheckStarted = true
        runDatabaseStartupCheck(retry = false)
    }

    fun retryDatabaseStartup() {
        startupCheckStarted = true
        _databaseStartupState.value = DatabaseStartupState(isChecking = true)
        runDatabaseStartupCheck(retry = true)
    }

    private fun runDatabaseStartupCheck(retry: Boolean) {
        applicationScope.launch {
            val failure = runCatching {
                if (retry) container.databaseManager.closeDatabase()
                container.databaseManager.getDatabase().openHelper.writableDatabase
            }.exceptionOrNull()
            if (failure != null) {
                Log.e("DaleelApplication", "Database startup failed; original user data was preserved", failure)
            }
            _databaseStartupState.value = DatabaseStartupState(
                isChecking = false,
                errorMessage = failure?.localizedMessage ?: failure?.javaClass?.simpleName
            )
        }
    }
}
