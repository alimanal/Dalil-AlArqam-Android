package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.ImportExecutionResult
import com.example.domain.importer.ImportPreviewSummary
import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.ReimportDiffReport
import com.example.domain.importer.SheetColumnMapping
import com.example.domain.importer.SpreadsheetImporter
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteSourceFileStore
import com.example.domain.importer.SqliteDbInspectionException
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteTableInfo
import com.example.domain.importer.ImportWorker
import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.importer.ContactsOnlyFileFilter
import com.example.domain.importer.SqliteImportSecretStore
import com.example.domain.importer.SqliteImportTaskJournal
import com.example.domain.importer.SpreadsheetImportTaskJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class SpreadsheetImportUiState(
    val isLoading: Boolean = false,
    val fileName: String? = null,
    val fileUriHash: String = "",
    val contentHash: String = "",
    val legacyContentHash: String = "",
    val sourceType: ImportSourceType? = null,
    val sheets: List<ParsedSheetTable> = emptyList(),
    val mappings: List<SheetColumnMapping> = emptyList(),
    val previewSummary: ImportPreviewSummary? = null,
    val preparedEntries: List<DirectoryEntryEntity> = emptyList(),
    val stagedSources: List<ImportWorker.SerializableSpreadsheetSource> = emptyList(),
    val stagedDirectoryPath: String? = null,
    val excludedFilesCount: Int = 0,
    val reimportDiff: ReimportDiffReport? = null,
    val isImporting: Boolean = false,
    val importProgressDone: Int = 0,
    val importProgressTotal: Int = 0,
    val progressDoneRows: Long = 0L,
    val progressTotalRows: Long = 0L,
    val isIndexing: Boolean = false,
    val executionResult: ImportExecutionResult? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null
)

data class DatabaseImportUiState(
    val isLoading: Boolean = false,
    val fileName: String? = null,
    val fileUriHash: String = "",
    val contentHash: String = "",
    val tempFilePath: String? = null,
    val isStreamingImport: Boolean = false,
    val needsPassphrase: Boolean = false,
    val encryptedDatabase: Boolean = false,
    val tables: List<SqliteTableInfo> = emptyList(),
    val mappingConfig: SqliteMappingConfig? = null,
    val previewSummary: ImportPreviewSummary? = null,
    val preparedEntries: List<DirectoryEntryEntity> = emptyList(),
    val reimportDiff: ReimportDiffReport? = null,
    val isImporting: Boolean = false,
    val importProgressDone: Int = 0,
    val importProgressTotal: Int = 0,
    val progressDoneRows: Long = 0L,
    val progressTotalRows: Long = 0L,
    val isIndexing: Boolean = false,
    val executionResult: ImportExecutionResult? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null
)

class ImportViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as DaleelApplication
    private val importEngine = app.container.importEngine
    private val prefs = app.container.preferences
    private val userAccounts = app.container.userAccounts
    private val sqliteSourceFileStore = SqliteSourceFileStore(app.contentResolver, app.filesDir, app)
    private val workManager = WorkManager.getInstance(app)
    private val sqliteImportSecretStore = SqliteImportSecretStore(app)
    private val sqliteImportTaskJournal = SqliteImportTaskJournal(app)
    private val spreadsheetImportTaskJournal = SpreadsheetImportTaskJournal(app)
    private var activeSqliteWorkId: UUID? = null
    private var activeSqliteWorkLiveData: LiveData<WorkInfo?>? = null
    private var activeSqliteWorkObserver: Observer<WorkInfo?>? = null
    private var activeSqliteFileForCleanup: File? = null
    private var activeSqliteSecretId: String? = null
    private var activeSpreadsheetWorkId: UUID? = null
    private var activeSpreadsheetWorkLiveData: LiveData<WorkInfo?>? = null
    private var activeSpreadsheetWorkObserver: Observer<WorkInfo?>? = null
    private var clearSpreadsheetScreenWhenIdle = false
    private var clearDatabaseScreenWhenIdle = false

    private val _sheetState = MutableStateFlow(SpreadsheetImportUiState())
    val sheetState: StateFlow<SpreadsheetImportUiState> = _sheetState.asStateFlow()

    private val _dbState = MutableStateFlow(DatabaseImportUiState())
    val dbState: StateFlow<DatabaseImportUiState> = _dbState.asStateFlow()

    val externalSqliteSources: StateFlow<List<ExternalSqliteSourceEntity>> =
        app.container.externalSqliteSources.observeAll().stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList()
        )

    init {
        viewModelScope.launch {
            _sheetState.collect { clearSpreadsheetScreenIfIdle() }
        }
        viewModelScope.launch {
            _dbState.collect { clearDatabaseScreenIfIdle() }
        }
    }

    fun setExternalSqliteSourceEnabled(id: Long, enabled: Boolean) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.container.externalSqliteSources.setEnabled(id, enabled) }.fold(onSuccess = {}, onFailure = {})
        }
    }

    fun unlockExternalSqliteSource(id: Long, passphrase: String, onResult: (String?) -> Unit = {}) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        viewModelScope.launch(Dispatchers.IO) {
            val error = runCatching {
                app.container.externalSqliteSources.unlockSource(id, passphrase)
            }.exceptionOrNull()?.message
            withContext(Dispatchers.Main) {
                onResult(error)
            }
        }
    }

    fun lockExternalSqliteSource(id: Long) {
        app.container.externalSqliteSources.lockSource(id)
    }

    fun deleteExternalSqliteSource(id: Long) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.container.externalSqliteSources.remove(id) }.fold(onSuccess = {}, onFailure = {})
        }
    }

    private var activeImportJob: Job? = null
    private var cancelFlag = AtomicBoolean(false)
    private var stagedDbFile: File? = null
    private var activeDbPassphrase: String? = null
    private var activeDbSource: OpenedSqliteSource? = null

    private data class OpenedSqliteSource(
        val file: File,
        val contentHash: String,
        val sizeBytes: Long
    )

    init {
        // Recover older external sources whose metadata/statistics were left PENDING by
        // previous builds. This runs off the UI thread and does not create indexes or alter DBs.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.container.externalSqliteSources.refreshPendingSources() }.fold(onSuccess = {}, onFailure = {})
        }
        // WorkInfo does not expose inputData. The local journal maps its UUID to staged input
        // metadata and the encrypted one-time secret handle after process recreation.
        viewModelScope.launch(Dispatchers.IO) {
            restoreSpreadsheetWork()
            val workInfos = runCatching {
                workManager.getWorkInfosForUniqueWork(ImportWorker.SQLITE_UNIQUE_WORK_NAME).get()
            }.getOrDefault(emptyList())
            val knownIds = workInfos.map { it.id.toString() }.toSet()
            sqliteImportTaskJournal.list().filter { it.workId !in knownIds }.forEach {
                cleanupSqliteJournalEntry(it)
            }

            val active = workInfos.firstOrNull { !it.state.isFinished }
            if (active == null) {
                workInfos.filter { it.state.isFinished }.forEach { cleanupFinishedSqliteWork(it.id) }
                return@launch
            }
            val entry = sqliteImportTaskJournal.get(active.id)
            withContext(Dispatchers.Main.immediate) {
                activeSqliteWorkId = active.id
                activeSqliteFileForCleanup = entry?.filePath?.let(::File)
                activeSqliteSecretId = entry?.secretId
                _dbState.value = DatabaseImportUiState(
                    fileName = entry?.fileName,
                    fileUriHash = entry?.fileUriHash.orEmpty(),
                    contentHash = entry?.contentHash.orEmpty(),
                    tempFilePath = entry?.filePath,
                    isStreamingImport = true,
                    isImporting = true,
                    progressDoneRows = active.progress.getLong(ImportWorker.KEY_ROW_PROGRESS_DONE, 0L),
                    progressTotalRows = active.progress.getLong(ImportWorker.KEY_ROW_PROGRESS_TOTAL, 0L),
                    isIndexing = active.progress.getBoolean(ImportWorker.KEY_IS_INDEXING, false),
                    infoMessage = active.progress.getString(ImportWorker.KEY_STAGE)
                        ?: "تستمر مهمة استيراد SQLite في الخلفية."
                )
                observeSqliteWork(active.id)
            }
        }
    }

    private suspend fun cleanupFinishedSqliteWork(workId: UUID) {
        sqliteImportTaskJournal.get(workId)?.let { cleanupSqliteJournalEntry(it) }
    }

    private suspend fun cleanupSqliteJournalEntry(entry: SqliteImportTaskJournal.Entry) {
        runCatching { importEngine.discardSqliteImportCheckpoint(entry.workId) }.fold(onSuccess = {}, onFailure = {})
        runCatching { sqliteSourceFileStore.delete(File(entry.filePath)) }.fold(onSuccess = {}, onFailure = {})
        runCatching { sqliteImportSecretStore.delete(entry.secretId) }.fold(onSuccess = {}, onFailure = {})
        sqliteImportTaskJournal.delete(entry.workId)
    }

    private fun clearSqliteWorkObservation() {
        val liveData = activeSqliteWorkLiveData
        val observer = activeSqliteWorkObserver
        if (liveData != null && observer != null) liveData.removeObserver(observer)
        activeSqliteWorkLiveData = null
        activeSqliteWorkObserver = null
    }

    private fun observeSqliteWork(workId: UUID) {
        clearSqliteWorkObservation()
        val liveData = workManager.getWorkInfoByIdLiveData(workId)
        val observer = Observer<WorkInfo?> { info ->
            if (info == null) return@Observer
            val current = _dbState.value
            val rowDone = info.progress.getLong(ImportWorker.KEY_ROW_PROGRESS_DONE, 0L)
            val rowTotal = info.progress.getLong(ImportWorker.KEY_ROW_PROGRESS_TOTAL, 0L)
            val stage = info.progress.getString(ImportWorker.KEY_STAGE) ?: current.infoMessage
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val output = info.outputData
                    val result = ImportExecutionResult(
                        sourceId = output.getLong(ImportWorker.KEY_RESULT_SOURCE_ID, 0L),
                        fileName = output.getString(ImportWorker.KEY_FILE_NAME) ?: current.fileName.orEmpty(),
                        insertedCount = output.getInt(ImportWorker.KEY_RESULT_COUNT, 0),
                        validPhonesCount = output.getInt(ImportWorker.KEY_RESULT_VALID_COUNT, 0),
                        invalidPhonesCount = output.getInt(ImportWorker.KEY_RESULT_INVALID_COUNT, 0),
                        nameOnlyCount = output.getInt(ImportWorker.KEY_RESULT_NAME_ONLY_COUNT, 0)
                    )
                    _dbState.value = DatabaseImportUiState(
                        executionResult = result,
                        infoMessage = "اكتمل الاستيراد في الخلفية: ${result.insertedCount} سجل."
                    )
                    finishSqliteWorkOwnership(deleteStagedInput = false)
                }
                WorkInfo.State.FAILED -> {
                    val error = info.outputData.getString(ImportWorker.KEY_ERROR) ?: "فشل الاستيراد بعد محاولات إعادة التنفيذ."
                    _dbState.value = DatabaseImportUiState(errorMessage = error)
                    finishSqliteWorkOwnership(deleteStagedInput = true)
                }
                WorkInfo.State.CANCELLED -> {
                    _dbState.value = DatabaseImportUiState(infoMessage = "تم تأكيد إلغاء مهمة الاستيراد.")
                    finishSqliteWorkOwnership(deleteStagedInput = true)
                }
                else -> {
                    _dbState.value = current.copy(
                        isImporting = true,
                        isIndexing = info.progress.getBoolean(ImportWorker.KEY_IS_INDEXING, false),
                        progressDoneRows = rowDone,
                        progressTotalRows = rowTotal,
                        infoMessage = stage ?: "مهمة الاستيراد تعمل في الخلفية."
                    )
                }
            }
        }
        activeSqliteWorkLiveData = liveData
        activeSqliteWorkObserver = observer
        liveData.observeForever(observer)
    }

    private fun finishSqliteWorkOwnership(deleteStagedInput: Boolean) {
        val file = activeSqliteFileForCleanup
        val secretId = activeSqliteSecretId
        val workId = activeSqliteWorkId
        activeSqliteWorkId = null
        clearDatabaseScreenIfIdle()
        activeSqliteFileForCleanup = null
        activeSqliteSecretId = null
        activeDbPassphrase = null
        clearSqliteWorkObservation()
        viewModelScope.launch(Dispatchers.IO) {
            if (deleteStagedInput && workId != null) {
                runCatching { importEngine.discardSqliteImportCheckpoint(workId.toString()) }.fold(onSuccess = {}, onFailure = {})
            }
            if (deleteStagedInput && file != null) runCatching { sqliteSourceFileStore.delete(file) }.fold(onSuccess = {}, onFailure = {})
            if (secretId != null) runCatching { sqliteImportSecretStore.delete(secretId) }.fold(onSuccess = {}, onFailure = {})
            if (workId != null) sqliteImportTaskJournal.delete(workId.toString())
        }
    }

    private suspend fun enqueueSqliteBackgroundImport(state: DatabaseImportUiState, fileName: String) {
        val filePath = state.tempFilePath ?: throw IllegalStateException("نسخة قاعدة المصدر المؤقتة غير موجودة")
        val config = state.mappingConfig ?: throw IllegalStateException("لم يتم تحديد ربط جداول SQLite")
        val existing = workManager.getWorkInfosForUniqueWork(ImportWorker.SQLITE_UNIQUE_WORK_NAME).get()
        currentCoroutineContext().ensureActive()
        if (existing.any { !it.state.isFinished }) {
            throw IllegalStateException("توجد مهمة استيراد SQLite أخرى قيد التنفيذ؛ انتظر اكتمالها أو ألغها أولاً.")
        }

        val secretId = activeDbPassphrase?.takeIf { it.isNotEmpty() }?.let(sqliteImportSecretStore::store)
        var journalWorkId: UUID? = null
        var transferredToWorker = false
        try {
            // WorkManager Data cannot contain null values; omit this handle for plaintext DB files.
            val inputBuilder = Data.Builder()
                .putString(ImportWorker.KEY_TEMP_FILE_PATH, filePath)
                .putString(ImportWorker.KEY_FILE_NAME, fileName)
                .putString(ImportWorker.KEY_URI_HASH, state.fileUriHash)
                .putString(ImportWorker.KEY_CONTENT_HASH, state.contentHash)
                .putString(ImportWorker.KEY_SOURCE_TYPE, ImportSourceType.SQLITE_DB.name)
                .putString(ImportWorker.KEY_DEFAULT_REGION, prefs.preferencesFlow.first().defaultRegionCode)
                .putString(ImportWorker.KEY_SQLITE_MAPPING_JSON, ImportWorker.encodeSqliteMapping(config))
                .putLong(ImportWorker.KEY_EXPECTED_TOTAL_ROWS, state.previewSummary?.sourceRowsCount?.coerceAtLeast(0L) ?: 0L)
            if (secretId != null) inputBuilder.putString(ImportWorker.KEY_PASSPHRASE_SECRET_ID, secretId)
            val input = inputBuilder.build()
            currentCoroutineContext().ensureActive()

            val request = OneTimeWorkRequestBuilder<ImportWorker>()
                .setInputData(input)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(ImportWorker.TAG)
                .addTag(ImportWorker.SQLITE_TAG)
                .build()

            sqliteImportTaskJournal.put(
                workId = request.id,
                filePath = filePath,
                fileName = fileName,
                fileUriHash = state.fileUriHash,
                contentHash = state.contentHash,
                secretId = secretId
            )
            journalWorkId = request.id

            val operation = workManager.enqueueUniqueWork(
                ImportWorker.SQLITE_UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )

            // Transfer ownership immediately after enqueue returns, before waiting on its Future.
            activeSqliteWorkId = request.id
            activeSqliteFileForCleanup = File(filePath)
            activeSqliteSecretId = secretId
            stagedDbFile = null
            activeDbSource = null
            activeDbPassphrase = null
            transferredToWorker = true
            _dbState.value = state.copy(
                isLoading = false,
                isImporting = true,
                tempFilePath = filePath,
                importProgressDone = 0,
                importProgressTotal = 0,
                progressDoneRows = 0L,
                progressTotalRows = 0L,
                infoMessage = "بدأت مهمة استيراد SQLite في الخلفية. ستواصل العمل عند مغادرة التطبيق."
            )
            // LiveData observers must be attached on the main thread even though enqueue runs on IO.
            withContext(Dispatchers.Main.immediate) {
                observeSqliteWork(request.id)
            }
            operation.result.get()
        } catch (error: Throwable) {
            if (!transferredToWorker) {
                journalWorkId?.let { sqliteImportTaskJournal.delete(it.toString()) }
                sqliteImportSecretStore.delete(secretId)
            }
            // Once transferred, both the journal and encrypted secret handle belong to the worker.
            throw error
        }
    }

      fun loadSpreadsheetUri(uri: Uri) = loadSpreadsheetUris(listOf(uri))

    fun loadSpreadsheetUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            processSpreadsheetUris(uris.distinctBy { it.toString() }.mapIndexed { index, uri ->
                DiscoveredSpreadsheetFile(uri, resolveFileName(uri) ?: ("import_" + (index + 1)), emptyList())
            })
        }
    }

    fun loadSpreadsheetTree(treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetState.value = SpreadsheetImportUiState(isLoading = true)
            try {
                runCatching {
                    app.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }.fold(onSuccess = {}, onFailure = {})
                val files = collectSpreadsheetUrisFromTree(treeUri)
                if (files.isEmpty()) {
                    _sheetState.value = SpreadsheetImportUiState(
                        errorMessage = "لم يُعثر على ملفات XLSX أو XLS أو CSV أو VCF داخل المجلد."
                    )
                    return@launch
                }
                processSpreadsheetUris(files)
            } catch (error: Exception) {
                _sheetState.value = SpreadsheetImportUiState(
                    errorMessage = "تعذر قراءة المجلد المحدد: " + (error.message ?: "خطأ غير متوقع")
                )
            }
        }
    }

    private suspend fun restoreSpreadsheetWork() {
        val workInfos = runCatching {
            workManager.getWorkInfosForUniqueWork(ImportWorker.SPREADSHEET_UNIQUE_WORK_NAME).get()
        }.getOrDefault(emptyList())
        val knownIds = workInfos.map { it.id.toString() }.toSet()
        spreadsheetImportTaskJournal.list().filter { it.workId !in knownIds }.forEach { entry ->
            runCatching { File(entry.directoryPath).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
            spreadsheetImportTaskJournal.delete(entry.workId)
        }
        val active = workInfos.firstOrNull { !it.state.isFinished }
        if (active == null) {
            workInfos.filter { it.state.isFinished }.forEach { info ->
                spreadsheetImportTaskJournal.get(info.id)?.let { entry ->
                    runCatching { File(entry.directoryPath).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
                    spreadsheetImportTaskJournal.delete(entry.workId)
                }
            }
            return
        }
        val entry = spreadsheetImportTaskJournal.get(active.id)
        if (entry == null) {
            workManager.cancelWorkById(active.id)
            return
        }
        activeSpreadsheetWorkId = active.id
        withContext(Dispatchers.Main.immediate) {
            _sheetState.value = SpreadsheetImportUiState(
                fileName = entry.fileName,
                fileUriHash = entry.fileUriHash,
                contentHash = entry.contentHash,
                isImporting = true,
                importProgressDone = active.progress.getInt(ImportWorker.KEY_PROGRESS_DONE, 0),
                importProgressTotal = active.progress.getInt(ImportWorker.KEY_PROGRESS_TOTAL, 0),
                infoMessage = active.progress.getString(ImportWorker.KEY_STAGE)
                    ?: "تستمر مهمة استيراد الملفات في الخلفية."
            )
            observeSpreadsheetWork(active.id)
        }
    }

    private fun clearSpreadsheetWorkObservation() {
        val liveData = activeSpreadsheetWorkLiveData
        val observer = activeSpreadsheetWorkObserver
        if (liveData != null && observer != null) liveData.removeObserver(observer)
        activeSpreadsheetWorkLiveData = null
        activeSpreadsheetWorkObserver = null
    }

    private fun observeSpreadsheetWork(workId: UUID) {
        clearSpreadsheetWorkObservation()
        val liveData = workManager.getWorkInfoByIdLiveData(workId)
        val observer = Observer<WorkInfo?> { info ->
            if (info == null) return@Observer
            val current = _sheetState.value
            val done = info.progress.getInt(ImportWorker.KEY_PROGRESS_DONE, 0)
            val total = info.progress.getInt(ImportWorker.KEY_PROGRESS_TOTAL, 0)
            val stage = info.progress.getString(ImportWorker.KEY_STAGE)
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val output = info.outputData
                    val result = ImportExecutionResult(
                        sourceId = output.getLong(ImportWorker.KEY_RESULT_SOURCE_ID, 0L),
                        fileName = output.getString(ImportWorker.KEY_FILE_NAME) ?: current.fileName.orEmpty(),
                        insertedCount = output.getInt(ImportWorker.KEY_RESULT_COUNT, 0),
                        validPhonesCount = output.getInt(ImportWorker.KEY_RESULT_VALID_COUNT, 0),
                        invalidPhonesCount = output.getInt(ImportWorker.KEY_RESULT_INVALID_COUNT, 0),
                        nameOnlyCount = output.getInt(ImportWorker.KEY_RESULT_NAME_ONLY_COUNT, 0)
                    )
                    val completedMessage = if (result.sourceId == 0L) {
                        "لم يتم الاستيراد لأن جميع أوراق الملفات المحددة مستبعدة."
                    } else {
                        "اكتمل الاستيراد في الخلفية: ${result.insertedCount} سجل."
                    }
                    _sheetState.value = SpreadsheetImportUiState(
                        executionResult = result,
                        infoMessage = completedMessage
                    )
                    spreadsheetImportTaskJournal.get(workId)?.let { entry ->
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { File(entry.directoryPath).deleteRecursively() }
                                .fold(onSuccess = {}, onFailure = {})
                        }
                    }
                    spreadsheetImportTaskJournal.delete(workId.toString())
                    activeSpreadsheetWorkId = null
                    clearSpreadsheetScreenIfIdle()
                    clearSpreadsheetWorkObservation()
                }
                WorkInfo.State.FAILED -> {
                    val entry = spreadsheetImportTaskJournal.get(workId)
                    if (entry != null) {
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { File(entry.directoryPath).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
                            spreadsheetImportTaskJournal.delete(entry.workId)
                        }
                    }
                    _sheetState.value = SpreadsheetImportUiState(
                        errorMessage = info.outputData.getString(ImportWorker.KEY_ERROR)
                            ?: "فشل استيراد الملفات بعد محاولات إعادة التنفيذ."
                    )
                    spreadsheetImportTaskJournal.delete(workId.toString())
                    activeSpreadsheetWorkId = null
                    clearSpreadsheetScreenIfIdle()
                    clearSpreadsheetWorkObservation()
                }
                WorkInfo.State.CANCELLED -> {
                    val entry = spreadsheetImportTaskJournal.get(workId)
                    if (entry != null) {
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { File(entry.directoryPath).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
                            spreadsheetImportTaskJournal.delete(entry.workId)
                        }
                    }
                    _sheetState.value = SpreadsheetImportUiState(
                        infoMessage = "تم إلغاء الاستيراد وتنظيف الملفات المرحلية."
                    )
                    activeSpreadsheetWorkId = null
                    clearSpreadsheetScreenIfIdle()
                    clearSpreadsheetWorkObservation()
                }
                else -> {
                    _sheetState.value = current.copy(
                        isImporting = true,
                        importProgressDone = done,
                        importProgressTotal = total,
                        infoMessage = stage ?: "مهمة استيراد الملفات تعمل في الخلفية."
                    )
                }
            }
        }
        activeSpreadsheetWorkLiveData = liveData
        activeSpreadsheetWorkObserver = observer
        liveData.observeForever(observer)
    }

    private suspend fun processSpreadsheetUris(discoveredFiles: List<DiscoveredSpreadsheetFile>) {
        val activeSpreadsheetWork = runCatching {
            workManager.getWorkInfosForUniqueWork(ImportWorker.SPREADSHEET_UNIQUE_WORK_NAME).get()
                .any { !it.state.isFinished }
        }.getOrDefault(false)
        if (activeSpreadsheetWork) {
            _sheetState.value = _sheetState.value.copy(
                isLoading = false,
                errorMessage = "هناك استيراد ملفات يعمل في الخلفية؛ انتظر اكتماله أو ألغِه قبل اختيار دفعة جديدة."
            )
            return
        }
        _sheetState.value.stagedDirectoryPath?.let { oldPath ->
            runCatching { File(oldPath).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
        }
        val stagingDirectory = File(
            app.noBackupFilesDir,
            "spreadsheet-import-staging/${UUID.randomUUID()}"
        )
        check(stagingDirectory.mkdirs()) { "تعذر إنشاء مساحة مرحلية آمنة لملفات الاستيراد." }
        val stagedSources = mutableListOf<ImportWorker.SerializableSpreadsheetSource>()
        _sheetState.value = SpreadsheetImportUiState(isLoading = true)
        val combinedSheets = mutableListOf<ParsedSheetTable>()
        val usedTypes = mutableListOf<ImportSourceType>()
        val logicalHashes = mutableListOf<String>()
        val rawHashes = mutableListOf<String>()
        val successfulFileNames = mutableListOf<String>()
        val skippedFiles = mutableListOf<String>()

        try {
            discoveredFiles.forEachIndexed { index, discovered ->
                coroutineContext.ensureActive()
                val uri = discovered.uri
                val fileName = discovered.fileName
                val ownerName = OwnerFolderNameResolver.resolve(discovered.pathSegments, fileName)
                if (ContactsOnlyFileFilter.isSmsLikeFile(fileName)) {
                    skippedFiles.add(fileName)
                    return@forEachIndexed
                }
                _sheetState.value = _sheetState.value.copy(
                    infoMessage = "تحليل الملف " + (index + 1) + " من " + discoveredFiles.size + ": " + fileName
                )
                var tempFile: File? = null
                val stagedFile = File(stagingDirectory, "${index + 1}.source")
                val partialStagedFile = File(stagingDirectory, "${index + 1}.source.part")
                try {
                    // Opening/copying the SAF document is part of this file's isolated attempt.
                    // A provider failure must not abort the remaining files in the selected batch.
                    tempFile = copyUriToTempFile(uri, "imp_sheet_")
                    val sourceFile = tempFile
                    val header = sourceFile.inputStream().use { input ->
                        val bytes = ByteArray(32)
                        val count = input.read(bytes)
                        if (count > 0) bytes.copyOf(count) else ByteArray(0)
                    }
                    val detectedType = SpreadsheetImporter.detectSourceType(fileName, header)
                    if (detectedType == null || detectedType == ImportSourceType.SQLITE_DB) {
                        skippedFiles.add(fileName)
                        return@forEachIndexed
                    }

                    val parsed = SpreadsheetImporter.parseFile(sourceFile, detectedType)
                    if (parsed.isEmpty() || !ContactsOnlyFileFilter.isContactsOnlyCandidate(fileName, parsed)) {
                        skippedFiles.add(fileName)
                        return@forEachIndexed
                    }

                    // Publish a staged source atomically: the worker must never observe a
                    // partially copied file after a process interruption or storage error.
                    sourceFile.copyTo(partialStagedFile, overwrite = true)
                    check(partialStagedFile.renameTo(stagedFile)) {
                        "تعذر تثبيت النسخة المرحلية للملف: $fileName"
                    }
                    var previewRowsRemaining = FOLDER_PREVIEW_ROWS
                    parsed.forEach { sheet ->
                        // Bound the whole file's preview sample, not 50 rows per worksheet.
                        // Headers and detected mappings are retained for every sheet; the staged
                        // source remains complete and ImportWorker reparses it during import.
                        val previewRows = sheet.rows.take(previewRowsRemaining)
                        previewRowsRemaining -= previewRows.size
                        combinedSheets.add(
                            sheet.copy(
                                name = (index + 1).toString() + " • " + fileName + " • " + sheet.name,
                                rows = previewRows
                            )
                        )
                    }
                    val logicalHash = SpreadsheetImporter.computeContentHash(parsed)
                    stagedSources.add(
                        ImportWorker.SerializableSpreadsheetSource(
                            order = index + 1, fileName = fileName, sourceType = detectedType.name,
                            filePath = stagedFile.absolutePath, ownerName = ownerName,
                            pathSegments = discovered.pathSegments,
                            fileUriHash = ImportEngine.sha256(uri.toString()),
                            contentHash = logicalHash, recordCount = parsed.sumOf { it.rows.size }
                        )
                    )
                    usedTypes.add(detectedType)
                    logicalHashes.add(logicalHash)
                    rawHashes.add(ImportEngine.sha256(sourceFile))
                    successfulFileNames.add(fileName)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // A damaged, unreadable, or partially copied file must not discard valid
                    // files from the same selected folder/batch.
                    stagedFile.delete()
                    partialStagedFile.delete()
                    skippedFiles.add(fileName)
                } finally {
                    tempFile?.delete()
                }
            }

            if (combinedSheets.isEmpty()) {
                stagingDirectory.deleteRecursively()
                _sheetState.value = SpreadsheetImportUiState(
                    excludedFilesCount = skippedFiles.size,
                    infoMessage = "اكتُشف 0 ملف دليل هاتف، واستُبعد تلقائياً ${skippedFiles.size} ملف رسائل أو ملف غير مطابق.",
                    errorMessage = if (skippedFiles.isEmpty()) {
                        "لم يتم العثور على صفوف أو أوراق عمل صالحة داخل الملفات المحددة."
                    } else {
                        "لم يُعثر على ملفات دليل هاتف صالحة بعد استبعاد الملفات غير المطابقة."
                    }
                )
                return
            }

            val mappings = combinedSheets.map { sheet ->
                SheetColumnMapping(
                    sheetOrTableName = sheet.name,
                    include = true,
                    hasHeaderRow = sheet.hasHeaderRow,
                    nameColumnIndex = sheet.detectedNameColumn,
                    phoneColumnIndices = sheet.detectedPhoneColumns
                )
            }
            val contentHash = ImportEngine.sha256(logicalHashes.sorted().joinToString("|"))
            val legacyHash = ImportEngine.sha256(rawHashes.sorted().joinToString("|"))
            val uriHash = ImportEngine.sha256(discoveredFiles.map { it.uri.toString() }.sorted().joinToString("|"))
            val sourceType = if (successfulFileNames.size == 1 && discoveredFiles.size == 1) {
                usedTypes.first()
            } else {
                ImportSourceType.BATCH
            }
            val displayName = if (successfulFileNames.size == 1) {
                successfulFileNames.first()
            } else {
                "مجموعة ملفات (" + successfulFileNames.size + ")"
            }
            val skippedMessage = if (skippedFiles.isEmpty()) null else {
                val sample = skippedFiles.take(5).joinToString("، ")
                val remainder = skippedFiles.size - minOf(skippedFiles.size, 5)
                "تم تجاوز " + skippedFiles.size + " ملف غير مدعوم أو فارغ أو تعذر قراءته: " +
                    sample + if (remainder > 0) "، وملفات أخرى (" + remainder + ")" else ""
            }

            _sheetState.value = SpreadsheetImportUiState(
                isLoading = false,
                fileName = displayName,
                fileUriHash = uriHash,
                contentHash = contentHash,
                legacyContentHash = legacyHash,
                sourceType = sourceType,
                sheets = combinedSheets,
                mappings = mappings,
                stagedSources = stagedSources,
                stagedDirectoryPath = stagingDirectory.absolutePath,
                excludedFilesCount = skippedFiles.size,
                infoMessage = listOfNotNull(
                    "اكتُشف ${stagedSources.size} ملف دليل هاتف، واستُبعد تلقائياً ${skippedFiles.size} ملف رسائل أو ملف غير مطابق. المعاينة تعرض أول ${FOLDER_PREVIEW_ROWS} صفوف فقط لكل ورقة؛ سيُعاد تحليل الملف المرحلي الكامل عند الاستيراد.",
                    skippedMessage
                ).joinToString("\n")
            )
        } catch (cancelled: CancellationException) {
            stagingDirectory.deleteRecursively()
            _sheetState.value = SpreadsheetImportUiState(
                errorMessage = "أُلغيت قراءة الملفات قبل اكتمالها."
            )
            throw cancelled
        } catch (error: Exception) {
            stagingDirectory.deleteRecursively()
            _sheetState.value = SpreadsheetImportUiState(
                errorMessage = "فشل تحليل الملفات: " + (error.message ?: "خطأ غير متوقع")
            )
        }
    }

    private data class DiscoveredSpreadsheetFile(
        val uri: Uri, val fileName: String, val pathSegments: List<String>
    )

    private fun collectSpreadsheetUrisFromTree(treeUri: Uri): List<DiscoveredSpreadsheetFile> {
        val resolver = app.contentResolver
        val found = mutableListOf<DiscoveredSpreadsheetFile>()
        val visited = HashSet<String>()

        fun visit(parentDocumentId: String, depth: Int, parentSegments: List<String>) {
            if (depth > MAX_FOLDER_DEPTH) {
                throw IllegalStateException("المجلد يحتوي على تداخل أعمق من الحد الآمن.")
            }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val id = if (idIndex >= 0) cursor.getString(idIndex) else null
                    val name = if (nameIndex >= 0) cursor.getString(nameIndex).orEmpty() else ""
                    val mime = if (mimeIndex >= 0) cursor.getString(mimeIndex).orEmpty() else ""
                    if (id.isNullOrBlank() || !visited.add(id)) continue

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        visit(id, depth + 1, parentSegments + name)
                    } else if (SUPPORTED_SPREADSHEET_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }) {
                        found.add(DiscoveredSpreadsheetFile(
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                            fileName = name, pathSegments = parentSegments
                        ))
                        if (found.size > MAX_FOLDER_FILES) {
                            throw IllegalStateException(
                                "المجلد يتجاوز الحد الآمن البالغ " + MAX_FOLDER_FILES + " ملفاً في الدفعة الواحدة."
                            )
                        }
                    }
                }
            }
        }

        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocumentId)
        val rootName = resolver.query(
            rootUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) cursor.getString(nameIndex) else null
        }
        val rootSegments = rootName?.takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
        visit(rootDocumentId, 0, rootSegments)
        return found
    }


    fun updateFolderSource(order: Int, ownerName: String? = null, included: Boolean? = null) {
        val current = _sheetState.value
        val updatedSources = current.stagedSources.map { source ->
            if (source.order == order) source.copy(
                ownerName = ownerName?.trim()?.takeIf(String::isNotBlank) ?: source.ownerName,
                included = included ?: source.included
            ) else source
        }
        val selected = updatedSources.firstOrNull { it.order == order }
        val prefix = selected?.let { "${it.order} • ${it.fileName} •" }
        val mappings = if (prefix != null && included != null) current.mappings.map { mapping ->
            if (mapping.sheetOrTableName.startsWith(prefix)) mapping.copy(include = included) else mapping
        } else current.mappings
        _sheetState.value = current.copy(stagedSources = updatedSources, mappings = mappings)
    }

    fun updateSheetMapping(updated: SheetColumnMapping) {
        val current = _sheetState.value
        val source = current.sheets.firstOrNull { it.name == updated.sheetOrTableName }
        val templateKey = source?.let {
            com.example.domain.importer.SpreadsheetTemplateIdentity.key(it.headers, it.hasHeaderRow)
        }
        val mappings = current.mappings.map { mapping ->
            val target = current.sheets.firstOrNull { it.name == mapping.sheetOrTableName }
            val sameTemplate = templateKey != null && target != null &&
                com.example.domain.importer.SpreadsheetTemplateIdentity.key(target.headers, target.hasHeaderRow) == templateKey
            if (mapping.sheetOrTableName == updated.sheetOrTableName || sameTemplate) {
                mapping.copy(include = updated.include, hasHeaderRow = updated.hasHeaderRow,
                    nameColumnIndex = updated.nameColumnIndex, phoneColumnIndices = updated.phoneColumnIndices)
            } else mapping
        }
        _sheetState.value = current.copy(mappings = mappings, previewSummary = null, reimportDiff = null)
    }

    fun generateSpreadsheetPreview() {
        val s = _sheetState.value
        val sourceType = s.sourceType ?: return
        val fileName = s.fileName ?: return

        viewModelScope.launch(Dispatchers.IO) {
            _sheetState.value = s.copy(isLoading = true, errorMessage = null)
            try {
                val region = prefs.preferencesFlow.first().defaultRegionCode
                val candidates = importEngine.extractCandidatesFromSheets(s.sheets, s.mappings)
                val (summary, entities) = importEngine.buildPreview(
                    fileName = fileName,
                    fileUriHash = s.fileUriHash,
                    sourceType = sourceType,
                    sheetOrTableCount = s.sheets.count { sh ->
                        s.mappings.firstOrNull { it.sheetOrTableName == sh.name }?.include != false
                    },
                    candidates = candidates,
                    defaultRegion = region,
                    contentHash = s.contentHash,
                    legacyContentHash = s.legacyContentHash
                )

                val diff = summary.existingSourceIdForReimport?.let { existingId ->
                    importEngine.computeReimportDiff(existingId, fileName, entities)
                }

                _sheetState.value = _sheetState.value.copy(
                    isLoading = false,
                    previewSummary = summary,
                    preparedEntries = entities,
                    reimportDiff = diff
                )
            } catch (e: Exception) {
                _sheetState.value = _sheetState.value.copy(
                    isLoading = false,
                    errorMessage = "تعذر تجهيز المعاينة: ${e.message}"
                )
            }
        }
    }

    fun executeSpreadsheetImport() {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        val s = _sheetState.value
        val sourceType = s.sourceType ?: return
        val fileName = s.fileName ?: return
        if (s.isImporting) return
        val selectedSources = s.stagedSources.filter { it.included }
        if (selectedSources.isEmpty() || s.stagedDirectoryPath.isNullOrBlank()) {
            _sheetState.value = s.copy(errorMessage = "ملفات الاستيراد المرحلية غير موجودة؛ أعد اختيار الملفات.")
            return
        }
        _sheetState.value = s.copy(isImporting = true, errorMessage = null, infoMessage = "جارٍ تجهيز مهمة الاستيراد الخلفية...")

        viewModelScope.launch(Dispatchers.IO) {
            var transferredToWorker = false
            var stagedWorkId: UUID? = null
            try {
                val existing = workManager.getWorkInfosForUniqueWork(
                    ImportWorker.SPREADSHEET_UNIQUE_WORK_NAME
                ).get()
                currentCoroutineContext().ensureActive()
                if (existing.any { !it.state.isFinished }) {
                    throw IllegalStateException("توجد مهمة استيراد ملفات جداول تعمل بالفعل؛ انتظر اكتمالها أو ألغها.")
                }
                val directory = File(s.stagedDirectoryPath)
                check(directory.isDirectory) { "مجلد الملفات المرحلية غير موجود." }
                val manifest = File(directory, "manifest.json")
                manifest.writeText(
                    ImportWorker.encodeSpreadsheetBatchManifest(selectedSources), Charsets.UTF_8
                )
                val inputFile = manifest
                check(inputFile.isFile) { "ملف المصدر المرحلي غير موجود." }
                val region = prefs.preferencesFlow.first().defaultRegionCode
                val input = workDataOf(
                    ImportWorker.KEY_TEMP_FILE_PATH to inputFile.absolutePath,
                    ImportWorker.KEY_FILE_NAME to fileName,
                    ImportWorker.KEY_URI_HASH to s.fileUriHash,
                    ImportWorker.KEY_CONTENT_HASH to s.contentHash,
                    ImportWorker.KEY_SOURCE_TYPE to ImportSourceType.BATCH.name,
                    ImportWorker.KEY_DEFAULT_REGION to region
                )
                val request = OneTimeWorkRequestBuilder<ImportWorker>()
                    .setInputData(input)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .addTag(ImportWorker.TAG)
                    .addTag(ImportWorker.SPREADSHEET_TAG)
                    .build()
                currentCoroutineContext().ensureActive()
                stagedWorkId = request.id
                spreadsheetImportTaskJournal.put(
                    workId = request.id,
                    directoryPath = directory.absolutePath,
                    filePath = inputFile.absolutePath,
                    fileName = fileName,
                    fileUriHash = s.fileUriHash,
                    contentHash = s.contentHash,
                    mappingsJson = ImportWorker.encodeMappings(s.mappings)
                )
                val operation = workManager.enqueueUniqueWork(
                    ImportWorker.SPREADSHEET_UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    request
                )
                operation.result.get()
                activeSpreadsheetWorkId = request.id
                transferredToWorker = true
                withContext(Dispatchers.Main.immediate) {
                    _sheetState.value = s.copy(
                        isImporting = true,
                        importProgressDone = 0,
                        importProgressTotal = selectedSources.size,
                        errorMessage = null,
                        infoMessage = "بدأ الاستيراد في الخلفية؛ سيستمر عند مغادرة التطبيق."
                    )
                    observeSpreadsheetWork(request.id)
                }
            } catch (error: Throwable) {
                if (!transferredToWorker) {
                    stagedWorkId?.let { spreadsheetImportTaskJournal.delete(it.toString()) }
                    withContext(Dispatchers.Main.immediate) {
                        _sheetState.value = _sheetState.value.copy(
                            isImporting = false,
                            errorMessage = "تعذر بدء الاستيراد في الخلفية: ${error.message}"
                        )
                    }
                }
            }
        }
    }

    fun applySpreadsheetReimportDiff(
        applyAdditions: Boolean,
        applyModifications: Boolean,
        applyDeletions: Boolean
    ) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        val s = _sheetState.value
        val diff = s.reimportDiff ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _sheetState.value = s.copy(isImporting = true, errorMessage = null)
            try {
                importEngine.applyApprovedReimportDiff(
                    report = diff,
                    newContentHash = s.contentHash,
                    newSheetCount = s.sheets.size,
                    applyAdditions = applyAdditions,
                    applyModifications = applyModifications,
                    applyDeletions = applyDeletions
                )
                _sheetState.value = SpreadsheetImportUiState(
                    infoMessage = "تم تطبيق التغييرات المعتمدة على الملف بنجاح."
                )
            } catch (e: Exception) {
                _sheetState.value = _sheetState.value.copy(
                    isImporting = false,
                    errorMessage = "تعذر تطبيق التحديث: ${e.message}"
                )
            }
        }
    }

    fun cancelActiveImport() {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        val spreadsheetWorkId = activeSpreadsheetWorkId
        if (spreadsheetWorkId != null) {
            workManager.cancelWorkById(spreadsheetWorkId)
            _sheetState.value = _sheetState.value.copy(
                infoMessage = "طلبنا إلغاء الاستيراد؛ سيُنظف العامل الملفات المرحلية بعد تأكيد التوقف."
            )
            return
        }
        val workId = activeSqliteWorkId
        if (workId != null) {
            workManager.cancelWorkById(workId)
            _dbState.value = _dbState.value.copy(
                infoMessage = "طلبنا إلغاء المهمة؛ سيُحذف الملف المؤقت بعد تأكيد WorkManager توقف العامل."
            )
            return
        }
        cancelFlag.set(true)
        activeImportJob?.cancel()
    }

    fun clearSpreadsheetScreenStateOnExit() {
        clearSpreadsheetScreenWhenIdle = true
        clearSpreadsheetScreenIfIdle()
    }

    private fun clearSpreadsheetScreenIfIdle() {
        if (!clearSpreadsheetScreenWhenIdle) return
        val current = _sheetState.value
        if (activeSpreadsheetWorkId != null || activeImportJob?.isActive == true ||
            current.isLoading || current.isImporting || current.isIndexing
        ) return
        clearSpreadsheetScreenWhenIdle = false
        resetSpreadsheetImport()
    }

    fun resetSpreadsheetImport() {
        val workId = activeSpreadsheetWorkId
        if (workId != null) {
            workManager.cancelWorkById(workId)
            _sheetState.value = _sheetState.value.copy(
                infoMessage = "طلبنا إلغاء الاستيراد؛ سيُنظف العامل الملفات المرحلية بعد تأكيد الإلغاء."
            )
            return
        }
        _sheetState.value.stagedDirectoryPath?.let { path ->
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { File(path).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
            }
        }
        _sheetState.value = SpreadsheetImportUiState()
    }

    // ==================== SQLITE DATABASE IMPORT ====================

    fun loadDatabaseUri(uri: Uri, passphrase: String? = null) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        viewModelScope.launch(Dispatchers.IO) {
            val activeWork = runCatching {
                workManager.getWorkInfosForUniqueWork(ImportWorker.SQLITE_UNIQUE_WORK_NAME).get()
                    .any { !it.state.isFinished }
            }.getOrDefault(false)
            if (activeWork) {
                _dbState.value = DatabaseImportUiState(
                    errorMessage = "هناك عملية استيراد SQLite تعمل في الخلفية؛ لا يمكن استبدال ملفها قبل اكتمالها أو إلغائها."
                )
                return@launch
            }
            if (!cleanupDbTempFile()) {
                _dbState.value = DatabaseImportUiState(
                    errorMessage = "تعذر تحرير مساحة قاعدة البيانات السابقة؛ لم يبدأ الاستيراد الجديد حتى لا تتراكم الملفات."
                )
                return@launch
            }
            _dbState.value = DatabaseImportUiState(isLoading = true)
            activeDbPassphrase = passphrase
            try {
                val fileName = resolveFileName(uri) ?: "external.db"
                val isZipArchive = fileName.endsWith(".zip", ignoreCase = true)
                val source = openSqliteSource(uri, isZipArchive)
                activeDbSource = source
                val tables = SqliteDbImporter.inspectDatabase(source.file, passphrase)
                val suggested = SqliteDbImporter.autoSuggestMapping(tables)
                // Use the bounded-memory path for every DB; skip a full preview pass.
                val streaming = true

                _dbState.value = DatabaseImportUiState(
                    isLoading = false,
                    fileName = fileName,
                    fileUriHash = ImportEngine.sha256(uri.toString()),
                    contentHash = source.contentHash,
                    tempFilePath = source.file.absolutePath,
                    isStreamingImport = streaming,
                    needsPassphrase = false,
                    encryptedDatabase = !passphrase.isNullOrEmpty(),
                    tables = tables,
                    mappingConfig = suggested,
                    infoMessage = "تم فحص بنية القاعدة فقط دون عدّ الصفوف. بعد تحديد الجداول والأعمدة سيبدأ الاستيراد مباشرة على دفعات."
                )
            } catch (e: SqliteDbInspectionException) {
                val source = activeDbSource
                _dbState.value = DatabaseImportUiState(
                    isLoading = false,
                    fileName = resolveFileName(uri) ?: "external.db",
                    fileUriHash = ImportEngine.sha256(uri.toString()),
                    contentHash = source?.contentHash.orEmpty(),
                    tempFilePath = source?.file?.absolutePath,
                    isStreamingImport = true,
                    needsPassphrase = e.isPossiblyEncrypted,
                    errorMessage = e.message
                )
            } catch (e: Exception) {
                cleanupDbTempFile()
                _dbState.value = DatabaseImportUiState(
                    errorMessage = "فشل فحص قاعدة البيانات: ${e.message ?: "خطأ غير متوقع"}"
                )
            }
        }
    }

    fun inspectTempDatabaseWithPassphrase(passphrase: String) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        activeDbPassphrase = passphrase
        val current = _dbState.value
        val path = current.tempFilePath ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _dbState.value = current.copy(isLoading = true, errorMessage = null)
            try {
                val tempFile = File(path)
                val tables = SqliteDbImporter.inspectDatabase(tempFile, passphrase)
                val suggested = SqliteDbImporter.autoSuggestMapping(tables)
                _dbState.value = current.copy(
                    isLoading = false,
                    isStreamingImport = true,
                    needsPassphrase = false,
                    encryptedDatabase = true,
                    tables = tables,
                    mappingConfig = suggested,
                    errorMessage = null
                )
            } catch (e: Exception) {
                _dbState.value = current.copy(
                    isLoading = false,
                    needsPassphrase = true,
                    errorMessage = e.message ?: "فشل فك تشفير قاعدة البيانات"
                )
            }
        }
    }

    /**
     * Links a single-table SQLite source without copying its rows into Room.
     * Multi-table relationships remain on the normal import path until the external
     * query planner supports their join mapping.
     */
    fun registerExternalSqliteSource(rememberPassphraseForBackground: Boolean = false) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        val state = _dbState.value
        val config = state.mappingConfig
        val source = activeDbSource
        val fileName = state.fileName
        if (config == null || source == null || fileName.isNullOrBlank() || state.needsPassphrase) return
        if (config.phoneColumns.isEmpty()) {
            _dbState.value = state.copy(errorMessage = "حدد عمود رقم واحداً على الأقل قبل تسجيل قاعدة SQLite.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _dbState.value = state.copy(isLoading = true, errorMessage = null)
            try {
                val registration = app.container.externalSqliteSources.registerStagedFile(
                    stagedFile = source.file,
                    contentHash = source.contentHash,
                    sizeBytes = source.sizeBytes,
                    displayName = fileName,
                    tableName = config.namesTable,
                    nameColumn = config.nameColumn,
                    phoneColumn = config.phoneColumns.first(),
                    phoneColumns = config.phoneColumns,
                    passphrase = activeDbPassphrase,
                    rememberPassphraseForBackground = rememberPassphraseForBackground,
                    validatePhoneColumnsInSourceTable = config.joinMode == SqliteJoinMode.SINGLE_TABLE,
                    persistLegacySingleTableMapping = config.joinMode == SqliteJoinMode.SINGLE_TABLE
                )
                app.container.externalSqliteSources.saveMappingConfig(
                    sourceId = registration.source.id,
                    config = config
                )
                // Re-check the final saved mapping so the UI reports the actual native
                // phone/name index states (rather than leaving the default PENDING label).
                app.container.externalSqliteSources.prepareSource(registration.source.id)
                // Ownership has moved to the registry, or the duplicate staging copy was removed.
                stagedDbFile = null
                activeDbSource = null
                activeDbPassphrase = null
                _dbState.value = DatabaseImportUiState(
                    infoMessage = buildString {
                        append(
                            if (registration.alreadyRegistered) {
                                "قاعدة البيانات مسجلة مسبقاً: ${registration.source.displayName}."
                            } else {
                                "تم ربط قاعدة البيانات كمصدر خارجي للبحث دون نسخ سجلاتها إلى قاعدة التطبيق. حالة الفهرسة: ${registration.source.indexingState}."
                            }
                        )
                        if (rememberPassphraseForBackground && registration.source.encrypted) {
                            append(
                                if (registration.backgroundCredentialSaved) {
                                    " حُفظت كلمة المرور مشفرة بمفتاح Android Keystore لاستئناف الفهرسة بالخلفية."
                                } else {
                                    " تعذر حفظ كلمة المرور بأمان؛ افتح المصدر يدوياً بعد إعادة تشغيل التطبيق لاستكمال الفهرسة."
                                }
                            )
                        }
                    }
                )
                // Exact aggregate statistics are calculated separately from search/indexing.
                // This may read the source table once, but never writes to the external DB.
                runCatching {
                    app.container.externalSqliteSources.refreshSourceStatistics(registration.source.id)
                }.fold(onSuccess = {}, onFailure = {})
            } catch (error: Exception) {
                _dbState.value = _dbState.value.copy(
                    isLoading = false,
                    errorMessage = "تعذر ربط قاعدة البيانات الخارجية: ${error.message ?: "خطأ غير متوقع"}"
                )
            }
        }
    }

    fun updateDatabaseMapping(config: SqliteMappingConfig) {
        _dbState.value = _dbState.value.copy(
            mappingConfig = config,
            previewSummary = null,
            reimportDiff = null
        )
    }

    fun generateDatabasePreview(passphrase: String? = null) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        val d = _dbState.value
        val path = d.tempFilePath ?: return
        val config = d.mappingConfig ?: return
        val fileName = d.fileName ?: return
        val effectivePassphrase = passphrase ?: activeDbPassphrase
        if (passphrase != null) activeDbPassphrase = passphrase

        viewModelScope.launch(Dispatchers.IO) {
            _dbState.value = d.copy(isLoading = true, errorMessage = null)
            try {
                val region = prefs.preferencesFlow.first().defaultRegionCode
                if (d.isStreamingImport) {
                    val summary = importEngine.buildStreamingSqlitePreview(
                        fileName = fileName,
                        fileUriHash = d.fileUriHash,
                        file = File(path),
                        tables = d.tables,
                        config = config,
                        passphrase = effectivePassphrase,
                        defaultRegion = region
                    )
                    _dbState.value = _dbState.value.copy(
                        isLoading = false,
                        previewSummary = summary,
                        preparedEntries = emptyList(),
                        reimportDiff = null,
                        infoMessage = "اكتملت المعاينة المتدرجة. لم تُنشأ قائمة ضخمة في الذاكرة؛ عدد التكرارات التفصيلي غير محسوب لهذا الحجم، وأي استيراد سابق سيبقى محفوظاً كمصدر مستقل."
                    )
                } else {
                    val candidates = SqliteDbImporter.extractCandidates(
                        file = File(path),
                        tables = d.tables,
                        config = config,
                        passphrase = effectivePassphrase
                    )
                    val (summary, entities) = importEngine.buildPreview(
                        fileName = fileName,
                        fileUriHash = d.fileUriHash,
                        sourceType = ImportSourceType.SQLITE_DB,
                        sheetOrTableCount = d.tables.size,
                        candidates = candidates,
                        defaultRegion = region,
                        contentHash = d.contentHash
                    )
                    val diff = summary.existingSourceIdForReimport?.let { existingId ->
                        importEngine.computeReimportDiff(existingId, fileName, entities)
                    }
                    _dbState.value = _dbState.value.copy(
                        isLoading = false,
                        previewSummary = summary,
                        preparedEntries = entities,
                        reimportDiff = diff,
                        infoMessage = null
                    )
                }
            } catch (e: Exception) {
                _dbState.value = _dbState.value.copy(
                    isLoading = false,
                    errorMessage = "فشل استخراج السجلات للمعاينة: ${e.message ?: "خطأ غير متوقع"}"
                )
            }
        }
    }

    fun executeDatabaseImport() {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        val state = _dbState.value
        val config = state.mappingConfig
        val source = activeDbSource
        val fileName = state.fileName
        if (config == null || source == null || fileName.isNullOrBlank() || state.needsPassphrase) {
            _dbState.value = state.copy(
                isImporting = false,
                errorMessage = "تعذر تسجيل قاعدة SQLite كمصدر خارجي؛ أكمل تحديد الجداول والأعمدة وافتح القاعدة أولاً."
            )
            return
        }

        // SQLite databases are immutable external sources. They must never be published
        // into Room's file-fed internal directory, regardless of file size or preview mode.
        registerExternalSqliteSource()
    }

    fun applyDatabaseReimportDiff(
        applyAdditions: Boolean,
        applyModifications: Boolean,
        applyDeletions: Boolean
    ) {
        // External SQLite sources are immutable; re-import diff application is forbidden.
        _dbState.value = _dbState.value.copy(
            isImporting = false,
            errorMessage = "قواعد SQLite الخارجية للقراءة والبحث فقط؛ لا يمكن تطبيق إضافات أو تعديلات أو حذف على بياناتها."
        )
    }

    fun clearDatabaseScreenStateOnExit() {
        clearDatabaseScreenWhenIdle = true
        clearDatabaseScreenIfIdle()
    }

    private fun clearDatabaseScreenIfIdle() {
        if (!clearDatabaseScreenWhenIdle) return
        val current = _dbState.value
        if (activeSqliteWorkId != null || current.isLoading || current.isImporting ||
            current.isStreamingImport || current.isIndexing
        ) return
        clearDatabaseScreenWhenIdle = false
        resetDatabaseImport()
    }

    fun resetDatabaseImport() {
        if (activeSqliteWorkId != null) {
            // Linking a separate external source is allowed for the standard role, but
            // cancelling an in-progress import worker remains an owner-only operation.
            if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
            cancelActiveImport()
            return
        }
        if (!cleanupDbTempFile()) {
            _dbState.value = _dbState.value.copy(
                errorMessage = "تعذر حذف النسخة المؤقتة؛ لم يتم تصفير حالة الاستيراد حتى لا نفقد مرجع الملف."
            )
            return
        }
        _dbState.value = DatabaseImportUiState()
    }

    /**
     * Keep the staged-file reference until deletion is confirmed. Previously a failed
     * File.delete() was swallowed and the reference cleared, leaving an untracked large DB
     * copy in app-private storage.
     */
    private fun cleanupDbTempFile(): Boolean {
        val file = stagedDbFile ?: return true
        val deleted = runCatching { sqliteSourceFileStore.delete(file) }.getOrDefault(false)
        if (deleted) {
            stagedDbFile = null
            if (activeDbSource?.file == file) activeDbSource = null
        }
        return deleted
    }

    /**
     * SAF providers may expose a document as /proc/self/fd/N, but SQLite opens database paths
     * natively and may receive EACCES for that procfs descriptor (notably on Android/OEM builds).
     * Stage a private, seekable copy instead; SQLite and SQLCipher then receive a normal app-owned
     * path. The source document is opened read-only and is never modified.
     */
    private suspend fun openSqliteSource(uri: Uri, isZipArchive: Boolean): OpenedSqliteSource {
        val staged = if (isZipArchive) {
            sqliteSourceFileStore.stageZip(uri) { extracted ->
                _dbState.value = _dbState.value.copy(
                    infoMessage = "استخراج قاعدة البيانات من ZIP: ${formatSize(extracted)}"
                )
            }
        } else {
            val sourceSize = app.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                runCatching { Os.fstat(descriptor.fileDescriptor).st_size }.getOrDefault(-1L)
            } ?: throw IllegalStateException("تعذر فتح ملف قاعدة البيانات من منتقي الملفات")
            sqliteSourceFileStore.stage(uri, expectedSizeBytes = sourceSize) { copied ->
                _dbState.value = _dbState.value.copy(
                    infoMessage = "تجهيز نسخة آمنة من قاعدة البيانات: ${formatSize(copied)}"
                )
            }
        }
        stagedDbFile = staged.file
        return OpenedSqliteSource(staged.file, staged.sha256, staged.sizeBytes)
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes بايت"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) String.format(java.util.Locale.US, "%.2f GB", gb)
        else String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    private fun resolveFileName(uri: Uri): String? {
        val resolver = app.contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return uri.lastPathSegment
    }

    private fun copyUriToTempFile(uri: Uri, prefix: String): File {
        val outFile = File.createTempFile(prefix, ".tmp", app.cacheDir)
        app.contentResolver.openInputStream(uri)?.use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("تعذر فتح الملف المختار")
        return outFile
    }

    override fun onCleared() {
        clearSqliteWorkObservation()
        clearSpreadsheetWorkObservation()
        super.onCleared()
        // A file transferred to WorkManager belongs to the worker, not this ViewModel.
        if (activeSqliteWorkId == null) runCatching { cleanupDbTempFile() }.fold(onSuccess = {}, onFailure = {})
    }

    companion object {
        private const val STREAMING_SQLITE_THRESHOLD_BYTES = 64L * 1024L * 1024L
        private const val FOLDER_PREVIEW_ROWS = 50
        private const val MAX_FOLDER_DEPTH = 32
        private const val MAX_FOLDER_FILES = 500
        private val SUPPORTED_SPREADSHEET_EXTENSIONS = listOf(".xlsx", ".xls", ".csv", ".vcf")
        private const val MIN_FREE_SPACE_AFTER_STAGING_BYTES = 128L * 1024L * 1024L
    }
}
