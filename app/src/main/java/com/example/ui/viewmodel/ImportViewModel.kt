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
import com.example.domain.importer.ExternalSqliteExplorerRepository
import com.example.domain.importer.RarExtractionWorker
import com.example.domain.importer.SqliteDbInspectionException
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteTableInfo
import com.example.domain.importer.ImportWorker
import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.importer.FolderOwnerGroupPreview
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import com.example.domain.importer.SqliteImportSecretStore
import com.example.domain.importer.SqliteImportTaskJournal
import com.example.domain.importer.mapWithConcurrencyLimit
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class FolderSheetClassification(
    val sheetName: String,
    val type: SheetContentType,
    val confidencePercent: Int,
    val evidence: List<String>,
    val recordCount: Long
)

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
    val excludedSheetsCount: Int = 0,
    val sheetClassifications: List<FolderSheetClassification> = emptyList(),
    val folderScanIssues: List<String> = emptyList(),
    val hasMoreFolderFiles: Boolean = false,
    val isFolderImport: Boolean = false,
    val folderOwnerLevel: Int = 0,
    val folderOwnerGroups: List<FolderOwnerGroupPreview> = emptyList(),
    val selectedFolderOwnerKey: String? = null,
    val folderOwnerOverrides: Map<String, String> = emptyMap(),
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
    val infoMessage: String? = null,
    val copyElapsedMs: Long = 0L,
    val inspectionElapsedMs: Long = 0L,
    val registrationElapsedMs: Long = 0L,
    val batchSourceTotal: Int = 0,
    val batchSourceCompleted: Int = 0,
    val batchSourceRegistered: Int = 0,
    val batchSourceFailures: List<String> = emptyList()
)

private data class ExternalSqliteBatchResult(
    val fileName: String,
    val sourceId: Long?,
    val copyElapsedMs: Long,
    val inspectionElapsedMs: Long,
    val registrationElapsedMs: Long,
    val error: String? = null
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
    private var activeFolderScanSession: FolderScanSession? = null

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

    suspend fun loadExternalExplorerRecord(
        sourceId: Long,
        table: String,
        rowId: Long
    ): com.example.domain.importer.ExternalSqliteSourceRepository.ExplorerRecordSnapshot =
        app.container.externalSqliteSources.loadExplorerRecord(sourceId, table, rowId)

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
                    val importedFiles = output.getInt(ImportWorker.KEY_IMPORTED_FILES_COUNT, 0)
                    val skippedFiles = output.getInt(ImportWorker.KEY_SKIPPED_FILES_COUNT, 0)
                    val skippedIssues = output.getString(ImportWorker.KEY_SKIPPED_FILE_ISSUES)
                        ?.lines()?.filter(String::isNotBlank).orEmpty()
                    val completedMessage = buildString {
                        if (result.sourceId == 0L && importedFiles == 0) {
                            append("لم يتم استيراد أي ملف قابل للقراءة.")
                        } else {
                            append("اكتمل الاستيراد في الخلفية: ")
                            append(importedFiles)
                            append(" ملفاً ناجحاً، ")
                            append(result.insertedCount)
                            append(" سجل محفوظاً.")
                        }
                        if (skippedFiles > 0) {
                            append(" تم تخطي ")
                            append(skippedFiles)
                            append(" ملفاً معطوباً؛ راجع أسماء الملفات وأسباب التخطي أدناه.")
                        }
                    }
                    _sheetState.value = SpreadsheetImportUiState(
                        executionResult = result,
                        excludedFilesCount = skippedFiles,
                        folderScanIssues = skippedIssues,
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

    fun loadSpreadsheetUri(uri: Uri) = loadSpreadsheetUris(listOf(uri))

    fun loadSpreadsheetUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        activeFolderScanSession = null
        viewModelScope.launch(Dispatchers.IO) {
            processSpreadsheetUris(uris.distinctBy { it.toString() }.mapIndexed { index, uri ->
                DiscoveredSpreadsheetFile(
                    uri = uri,
                    fileName = resolveFileName(uri) ?: ("import_" + (index + 1)),
                    pathSegments = emptyList(),
                    mimeType = app.contentResolver.getType(uri)
                )
            })
        }
    }

    fun loadSpreadsheetTree(treeUri: Uri) {
        activeFolderScanSession = null
        viewModelScope.launch(Dispatchers.IO) {
            _sheetState.value = SpreadsheetImportUiState(isLoading = true)
            try {
                runCatching {
                    app.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }.fold(onSuccess = {}, onFailure = {})
                val batch = collectSpreadsheetUrisFromTree(treeUri)
                if (batch.files.isEmpty() && !batch.hasMore) {
                    _sheetState.value = SpreadsheetImportUiState(
                        excludedFilesCount = batch.skippedUnsupportedCount,
                        folderScanIssues = batch.issues,
                        errorMessage = if (batch.issues.isEmpty()) {
                            "لم يُعثر على ملفات جداول أو جهات اتصال مدعومة داخل المجلد."
                        } else {
                            "لم تُكتشف ملفات قابلة للقراءة. راجع أسباب التجاوز."
                        }
                    )
                    return@launch
                }
                processSpreadsheetUris(batch.files, folderBatch = batch)
            } catch (error: Exception) {
                activeFolderScanSession = null
                _sheetState.value = SpreadsheetImportUiState(
                    errorMessage = "تعذر بدء مسح المجلد: " + (error.message ?: "خطأ غير متوقع")
                )
            }
        }
    }

    /** Continues the current 500-file scan without revisiting previously discovered documents. */
    fun continueFolderTreeScan() {
        val session = activeFolderScanSession ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val batch = scanNextFolderBatch(session)
                if (batch.files.isEmpty() && !batch.hasMore) {
                    _sheetState.value = _sheetState.value.copy(
                        hasMoreFolderFiles = false,
                        excludedFilesCount = _sheetState.value.excludedFilesCount +
                            batch.skippedUnsupportedCount,
                        folderScanIssues = (_sheetState.value.folderScanIssues + batch.issues)
                            .distinct().take(MAX_FOLDER_ISSUES),
                        infoMessage = "اكتمل مسح المجلد؛ لم تبقَ ملفات إضافية مدعومة."
                    )
                } else {
                    processSpreadsheetUris(
                        batch.files,
                        appendToExisting = true,
                        folderBatch = batch
                    )
                }
            } catch (error: Exception) {
                activeFolderScanSession = null
                _sheetState.value = _sheetState.value.copy(
                    isLoading = false,
                    hasMoreFolderFiles = false,
                    folderScanIssues = (_sheetState.value.folderScanIssues +
                        ("تعذر استكمال مسح المجلد: " + (error.message ?: "خطأ غير متوقع")))
                        .distinct().take(MAX_FOLDER_ISSUES)
                )
            }
        }
    }

    private data class DiscoveredSpreadsheetFile(
        val uri: Uri,
        val fileName: String,
        val pathSegments: List<String>,
        val mimeType: String? = null
    )

    private data class FolderScanDirectory(
        val documentId: String,
        val depth: Int,
        val pathSegments: List<String>
    )

    private data class FolderScanSession(
        val treeUri: Uri,
        val pendingDirectories: MutableList<FolderScanDirectory>,
        val visitedDocumentIds: MutableSet<String>
    )

    private data class FolderScanBatch(
        val files: List<DiscoveredSpreadsheetFile>,
        val issues: List<String>,
        val hasMore: Boolean,
        val skippedUnsupportedCount: Int = 0
    )

    private fun collectSpreadsheetUrisFromTree(treeUri: Uri): FolderScanBatch {
        val resolver = app.contentResolver
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocumentId)
        val rootName = runCatching {
            resolver.query(
                rootUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex >= 0) cursor.getString(nameIndex) else null
            }
        }.getOrNull()
        val session = FolderScanSession(
            treeUri = treeUri,
            pendingDirectories = mutableListOf(
                FolderScanDirectory(
                    documentId = rootDocumentId,
                    depth = 0,
                    pathSegments = rootName?.takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
                )
            ),
            visitedDocumentIds = mutableSetOf(rootDocumentId)
        )
        activeFolderScanSession = session
        return scanNextFolderBatch(session)
    }

    private fun scanNextFolderBatch(session: FolderScanSession): FolderScanBatch {
        val resolver = app.contentResolver
        val found = mutableListOf<DiscoveredSpreadsheetFile>()
        val issues = mutableListOf<String>()
        var skippedUnsupportedCount = 0
        var reachedBatchLimit = false
        var examinedDocuments = 0

        while (session.pendingDirectories.isNotEmpty() &&
            found.size < MAX_FOLDER_FILES &&
            examinedDocuments < MAX_FOLDER_DOCUMENTS
        ) {
            val directory = session.pendingDirectories.removeAt(0)
            if (directory.depth > MAX_FOLDER_DEPTH) {
                issues += "تجاوز عمق المجلد " +
                    directory.pathSegments.joinToString("/") + " الحد الآمن " + MAX_FOLDER_DEPTH + "."
                continue
            }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                session.treeUri,
                directory.documentId
            )
            val cursor = try {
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
                )
            } catch (error: SecurityException) {
                issues += "صلاحية مفقودة لقراءة المجلد " +
                    (directory.pathSegments.lastOrNull() ?: "المجلد المحدد") + "."
                null
            } catch (error: Exception) {
                issues += "تعذر فتح المجلد " +
                    (directory.pathSegments.lastOrNull() ?: "المجلد المحدد") + ": " +
                    (error.message ?: "خطأ غير معروف")
                null
            }

            if (cursor == null) {
                if (issues.isEmpty() || !issues.last().contains(directory.pathSegments.lastOrNull().orEmpty())) {
                    issues += "لم يتمكن مزود الملفات من فتح المجلد " +
                        (directory.pathSegments.lastOrNull() ?: "المجلد المحدد") + "."
                }
                continue
            }

            try {
                cursor.use { current ->
                    val idIndex = current.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIndex = current.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIndex = current.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    var childOrdinal = 0
                    while (current.moveToNext()) {
                        val rowOrdinal = childOrdinal++
                        val documentId = if (idIndex >= 0) current.getString(idIndex) else null
                        val name = if (nameIndex >= 0) current.getString(nameIndex).orEmpty() else ""
                        val mime = if (mimeIndex >= 0) current.getString(mimeIndex).orEmpty() else ""
                        val visitKey = documentId?.takeIf(String::isNotBlank)
                            ?: "__missing__:${directory.documentId}:$rowOrdinal"
                        if (visitKey in session.visitedDocumentIds) continue
                        if (examinedDocuments >= MAX_FOLDER_DOCUMENTS) {
                            session.pendingDirectories.add(0, directory)
                            reachedBatchLimit = true
                            break
                        }
                        session.visitedDocumentIds.add(visitKey)
                        examinedDocuments++
                        if (documentId.isNullOrBlank()) {
                            issues += "تجاهل مستنداً بلا معرّف داخل " +
                                (directory.pathSegments.lastOrNull() ?: "المجلد المحدد") + "."
                            continue
                        }

                        val directoryMime = isDirectoryMime(mime)
                        val directoryProbe = !directoryMime &&
                            name.substringAfterLast('.', "").isBlank() &&
                            isDirectoryDocument(session.treeUri, documentId)
                        if (directoryMime || directoryProbe) {
                            if (directory.depth + 1 > MAX_FOLDER_DEPTH) {
                                issues += "تجاوز المجلد " + name + " الحد الآمن لعمق المجلدات."
                            } else {
                                session.pendingDirectories.add(
                                    FolderScanDirectory(
                                        documentId = documentId,
                                        depth = directory.depth + 1,
                                        pathSegments = directory.pathSegments + name
                                    )
                                )
                            }
                            continue
                        }

                        if (name.endsWith(".zip", ignoreCase = true)) {
                            // ZIP archives are intentionally ignored, not extracted or parsed.
                            continue
                        }
                        if (SheetContentClassifier.isContactSpreadsheetFileName(name) ||
                            SheetContentClassifier.isExcludedContactImportFileName(name)
                        ) {
                            skippedUnsupportedCount++
                            continue
                        }
                        if (isPotentialSpreadsheetDocument(name)) {
                            found += DiscoveredSpreadsheetFile(
                                uri = DocumentsContract.buildDocumentUriUsingTree(session.treeUri, documentId),
                                fileName = name.ifBlank { "ملف بلا اسم" },
                                pathSegments = directory.pathSegments,
                                mimeType = mime
                            )
                            if (found.size >= MAX_FOLDER_FILES) {
                                // Re-query this parent on resume; visited IDs suppress prior siblings.
                                session.pendingDirectories.add(0, directory)
                                reachedBatchLimit = true
                                break
                            }
                        } else {
                            skippedUnsupportedCount++
                            if (issues.size < MAX_FOLDER_ISSUES) {
                                issues += name.ifBlank { "مستند بلا اسم" } + ": نوع ملف غير مدعوم."
                            }
                        }
                    }
                }
            } catch (error: SecurityException) {
                issues += "فُقدت صلاحية قراءة عناصر المجلد " +
                    (directory.pathSegments.lastOrNull() ?: "المجلد المحدد") + "."
            } catch (error: Exception) {
                issues += "تعذرت قراءة بعض عناصر المجلد " +
                    (directory.pathSegments.lastOrNull() ?: "المجلد المحدد") + ": " +
                    (error.message ?: "خطأ غير معروف")
            }
            if (reachedBatchLimit) break
        }

        val hasMore = session.pendingDirectories.isNotEmpty()
        if (!hasMore) activeFolderScanSession = null
        return FolderScanBatch(
            files = found,
            issues = issues.distinct().take(MAX_FOLDER_ISSUES),
            hasMore = hasMore,
            skippedUnsupportedCount = skippedUnsupportedCount
        )
    }

    private fun isDirectoryDocument(treeUri: Uri, documentId: String): Boolean = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        app.contentResolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null,
            null,
            null
        )?.use { cursor -> cursor.moveToFirst() } ?: false
    }.getOrDefault(false)

    private fun isDirectoryMime(mime: String): Boolean {
        val normalized = mime.lowercase(java.util.Locale.ROOT)
        return normalized == DocumentsContract.Document.MIME_TYPE_DIR ||
            normalized.contains("directory") || normalized == "inode/dir"
    }

    private fun isPotentialSpreadsheetDocument(name: String): Boolean =
        SheetContentClassifier.isSupportedExcelImportFileName(name)

    private suspend fun processSpreadsheetUris(
        discoveredFiles: List<DiscoveredSpreadsheetFile>,
        appendToExisting: Boolean = false,
        folderBatch: FolderScanBatch? = null
    ) {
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

        val previousState = _sheetState.value
        val previousStaging = previousState.stagedDirectoryPath?.let(::File)
        val canAppend = appendToExisting && previousState.isFolderImport &&
            (previousStaging == null || previousStaging.isDirectory)
        val folderOwnerLevel = if (canAppend) previousState.folderOwnerLevel else 0
        val folderOwnerOverrides = if (canAppend) previousState.folderOwnerOverrides else emptyMap()
        if (!canAppend) {
            previousState.stagedDirectoryPath?.let { path ->
                runCatching { File(path).deleteRecursively() }.fold(onSuccess = {}, onFailure = {})
            }
        }
        val stagingDirectory = if (canAppend && previousStaging?.isDirectory == true) {
            previousStaging
        } else {
            File(app.noBackupFilesDir, "spreadsheet-import-staging/" + UUID.randomUUID()).also {
                check(it.mkdirs()) { "تعذر إنشاء مساحة مرحلية آمنة لملفات الاستيراد." }
            }
        }

        val stagedSources = if (canAppend) previousState.stagedSources.toMutableList() else mutableListOf()
        val combinedSheets = if (canAppend) previousState.sheets.toMutableList() else mutableListOf()
        val mappings = if (canAppend) previousState.mappings.toMutableList() else mutableListOf()
        val classifications = if (canAppend) previousState.sheetClassifications.toMutableList() else mutableListOf()
        val folderIssues = if (canAppend) previousState.folderScanIssues.toMutableList() else mutableListOf()
        folderIssues += folderBatch?.issues.orEmpty()
        var excludedFiles = if (canAppend) previousState.excludedFilesCount else 0
        val skippedFiles = mutableListOf<String>()
        var excludedSheets = if (canAppend) previousState.excludedSheetsCount else 0
        val nextOrder = (stagedSources.maxOfOrNull { it.order } ?: 0) + 1

        _sheetState.value = (if (canAppend) previousState else SpreadsheetImportUiState()).copy(
            isLoading = true,
            errorMessage = null,
            hasMoreFolderFiles = folderBatch?.hasMore ?: false,
            isFolderImport = folderBatch != null || (canAppend && previousState.isFolderImport),
            folderScanIssues = folderIssues.distinct().take(MAX_FOLDER_ISSUES)
        )

        try {
            discoveredFiles.forEachIndexed { index, discovered ->
                coroutineContext.ensureActive()
                val order = nextOrder + index
                val fileName = discovered.fileName
                // Filename-only exclusions run before opening the SAF URI, copying,
                // signature inspection, staging, or preview creation.
                if (SheetContentClassifier.isContactSpreadsheetFileName(fileName) ||
                    SheetContentClassifier.isExcludedContactImportFileName(fileName)
                ) {
                    skippedFiles += fileName
                    return@forEachIndexed
                }
                if (!SheetContentClassifier.isSupportedExcelImportFileName(fileName)) {
                    skippedFiles += fileName
                    folderIssues += fileName + ": تم تجاوز الملف؛ يُسمح بملفات Excel فقط (XLSX/XLSM/XLS)."
                    return@forEachIndexed
                }
                // Resolve each file against its complete relative folder path. Technical export
                // app directories are skipped so the nearest real owner ancestor is retained.
                val ownerName = if (folderBatch != null || canAppend) {
                    val selectedOwner = OwnerFolderNameResolver.resolveAtLevel(
                        discovered.pathSegments,
                        fileName,
                        folderOwnerLevel
                    )
                    folderOwnerOverrides[selectedOwner.key]
                        ?.trim()?.takeIf(String::isNotBlank) ?: selectedOwner.ownerName
                } else {
                    OwnerFolderNameResolver.resolve(
                        pathSegments = discovered.pathSegments,
                        fileName = fileName
                    )
                }
                _sheetState.value = _sheetState.value.copy(
                    infoMessage = "تحليل الملف " + order + ": " + fileName
                )
                var tempFile: File? = null
                val stagedFile = File(stagingDirectory, order.toString() + ".source")
                val partialStagedFile = File(stagingDirectory, order.toString() + ".source.part")
                try {
                    tempFile = copyUriToTempFile(discovered.uri, "imp_sheet_")
                    val detectedType = SpreadsheetImporter.detectSourceType(
                        fileName,
                        discovered.mimeType,
                        tempFile
                    )
                    if (detectedType == null || detectedType == ImportSourceType.SQLITE_DB) {
                        skippedFiles += fileName
                        folderIssues += if (fileName.endsWith(".zip", ignoreCase = true)) {
                            fileName + ": أرشيف ZIP مستبعد تماماً من استيراد المجلدات."
                        } else {
                            fileName + ": نوع غير مدعوم أو ترويسة تالفة أو بنية غير صالحة."
                        }
                        return@forEachIndexed
                    }

                    val parsed = if (folderBatch != null) {
                        SpreadsheetImporter.parsePreviewFile(tempFile, detectedType)
                    } else {
                        SpreadsheetImporter.parseFile(tempFile, detectedType)
                    }
                    if (parsed.isEmpty()) {
                        skippedFiles += fileName
                        folderIssues += fileName + ": الملف فارغ أو لا يحتوي على أوراق قابلة للقراءة."
                        return@forEachIndexed
                    }

                    val decisions = parsed.map { sheet ->
                        sheet to SheetContentClassifier.classify(sheet, fileName)
                    }
                    val sourcePrefix = order.toString() + " • " + fileName + " •"
                    excludedSheets += decisions.count { (_, result) ->
                        result.type == SheetContentType.SMS || result.type == SheetContentType.CALL_LOG
                    }
                    decisions.filter { (_, result) ->
                        result.type == SheetContentType.CONTACTS || result.type == SheetContentType.UNCERTAIN
                    }.forEach { (sheet, result) ->
                        val qualifiedName = sourcePrefix + " " + sheet.name
                        classifications += FolderSheetClassification(
                            sheetName = qualifiedName,
                            type = result.type,
                            confidencePercent = result.confidencePercent,
                            evidence = result.evidence,
                            recordCount = sheet.sourceRowCount
                        )
                    }

                    val eligible = decisions.filter { (_, result) ->
                        result.type == SheetContentType.CONTACTS ||
                            result.type == SheetContentType.UNCERTAIN
                    }
                    if (eligible.isEmpty()) {
                        skippedFiles += fileName
                        return@forEachIndexed
                    }

                    tempFile.copyTo(partialStagedFile, overwrite = true)
                    check(partialStagedFile.renameTo(stagedFile)) {
                        "تعذر تثبيت النسخة المرحلية للملف: " + fileName
                    }
                    val stagedFileHash = ImportEngine.sha256(stagedFile)
                    var previewRowsRemaining = FOLDER_PREVIEW_ROWS
                    val samples = mutableListOf<List<String>>()
                    eligible.forEach { (sheet, result) ->
                        val qualifiedName = sourcePrefix + " " + sheet.name
                        val previewRows = sheet.rows.take(previewRowsRemaining)
                        previewRowsRemaining -= previewRows.size
                        combinedSheets += sheet.copy(name = qualifiedName, rows = previewRows)
                        mappings += SheetColumnMapping(
                            sheetOrTableName = qualifiedName,
                            include = result.type == SheetContentType.CONTACTS,
                            hasHeaderRow = sheet.hasHeaderRow,
                            nameColumnIndex = SheetContentClassifier.suggestedNameColumn(sheet),
                            phoneColumnIndices = SheetContentClassifier.suggestedPhoneColumns(sheet)
                        )
                        if (samples.size < 2) {
                            samples += sheet.rows.take(2 - samples.size)
                        }
                    }

                    val recordCount = eligible.sumOf { it.first.sourceRowCount }
                    stagedSources += ImportWorker.SerializableSpreadsheetSource(
                        order = order,
                        fileName = fileName,
                        sourceType = detectedType.name,
                        filePath = stagedFile.absolutePath,
                        ownerName = ownerName,
                        pathSegments = discovered.pathSegments,
                        fileUriHash = ImportEngine.sha256(discovered.uri.toString()),
                        contentHash = if (folderBatch == null) {
                            SpreadsheetImporter.computeContentHash(parsed)
                        } else "",
                        stagedFileHash = stagedFileHash,
                        recordCount = recordCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        sampleRows = samples
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    stagedFile.delete()
                    partialStagedFile.delete()
                    skippedFiles += fileName
                    folderIssues += fileName + ": تعذرت قراءة الملف أو تحليله (" +
                        (error.message ?: "خطأ غير معروف") + ")."
                } finally {
                    tempFile?.delete()
                }
            }

            excludedFiles += skippedFiles.size + (folderBatch?.skippedUnsupportedCount ?: 0)
            val acceptedCount = classifications.count { it.type == SheetContentType.CONTACTS }
            val uncertainCount = classifications.count { it.type == SheetContentType.UNCERTAIN }
            val rejectedCount = excludedSheets
            val allRawHashes = stagedSources.map { it.stagedFileHash }.filter(String::isNotBlank).sorted()
            val allUriHashes = stagedSources.map { it.fileUriHash }.filter(String::isNotBlank).sorted()
            val sourceType = when {
                folderBatch != null -> ImportSourceType.BATCH
                stagedSources.size == 1 -> ImportSourceType.valueOf(stagedSources.first().sourceType)
                stagedSources.isNotEmpty() -> ImportSourceType.BATCH
                else -> null
            }
            val displayName = when {
                stagedSources.isEmpty() -> null
                stagedSources.size == 1 -> stagedSources.first().fileName
                else -> "مجموعة ملفات (" + stagedSources.size + ")"
            }
            val hasMore = folderBatch?.hasMore == true
            val isFolderImport = folderBatch != null || (canAppend && previousState.isFolderImport)
            val (resolvedStagedSources, folderOwnerGroups) = if (isFolderImport) {
                buildFolderOwnerGroups(
                    stagedSources,
                    folderOwnerLevel,
                    folderOwnerOverrides
                )
            } else {
                stagedSources to emptyList()
            }
            if (resolvedStagedSources.isEmpty()) stagingDirectory.deleteRecursively()

            val summary = "أوراق دليل الهاتف المقبولة: " + acceptedCount +
                " — تحتاج مراجعة: " + uncertainCount +
                " — أوراق الرسائل/المكالمات المستبعدة: " + rejectedCount +
                " — الملفات المتعذرة/غير المدعومة: " + excludedFiles + "."

            _sheetState.value = SpreadsheetImportUiState(
                isLoading = false,
                fileName = displayName,
                fileUriHash = ImportEngine.sha256(allUriHashes.joinToString("|")),
                contentHash = ImportEngine.sha256(allRawHashes.joinToString("|")),
                sourceType = sourceType,
                sheets = combinedSheets,
                mappings = mappings,
                stagedSources = resolvedStagedSources,
                stagedDirectoryPath = stagingDirectory.absolutePath.takeIf { resolvedStagedSources.isNotEmpty() },
                excludedFilesCount = excludedFiles,
                excludedSheetsCount = excludedSheets,
                sheetClassifications = classifications,
                folderScanIssues = folderIssues.distinct().take(MAX_FOLDER_ISSUES),
                hasMoreFolderFiles = hasMore,
                isFolderImport = isFolderImport,
                folderOwnerLevel = folderOwnerLevel,
                folderOwnerGroups = folderOwnerGroups,
                selectedFolderOwnerKey = previousState.selectedFolderOwnerKey
                    ?.takeIf { key -> canAppend && folderOwnerGroups.any { it.key == key } }
                    ?: folderOwnerGroups.firstOrNull()?.key,
                folderOwnerOverrides = folderOwnerOverrides,
                infoMessage = buildList {
                    add(summary)
                    if (folderBatch != null) {
                        add("تمت معاينة عينة موزعة لا تتجاوز 100 صف لكل ورقة؛ سيُعاد تحليل المصدر المرحلي كاملاً عند الاستيراد.")
                    }
                    if (hasMore) {
                        add("بلغ المسح حد الدفعة: " + MAX_FOLDER_FILES +
                            " ملفاً مقبولاً أو " + MAX_FOLDER_DOCUMENTS +
                            " مستنداً مفحوصاً؛ تابع المسح لاستكشاف بقية المجلد قبل تنفيذ الاستيراد.")
                    }
                    if (folderIssues.isNotEmpty()) add("توجد تفاصيل ملفات أو مجلدات متعذرة في قائمة الأسباب.")
                }.joinToString("\n"),
                errorMessage = if (combinedSheets.isEmpty() && !hasMore) {
                    "لم يُعثر على أوراق دليل هاتف مؤكدة أو غير محسومة قابلة للمراجعة."
                } else null
            )
        } catch (cancelled: CancellationException) {
            if (!canAppend) stagingDirectory.deleteRecursively()
            _sheetState.value = SpreadsheetImportUiState(
                errorMessage = "أُلغيت قراءة الملفات قبل اكتمالها."
            )
            throw cancelled
        } catch (error: Exception) {
            if (!canAppend) stagingDirectory.deleteRecursively()
            _sheetState.value = (if (canAppend) previousState else SpreadsheetImportUiState()).copy(
                isLoading = false,
                errorMessage = "فشل تحليل الملفات: " + (error.message ?: "خطأ غير متوقع")
            )
        }
    }


    private fun buildFolderOwnerGroups(
        sources: List<ImportWorker.SerializableSpreadsheetSource>,
        level: Int,
        overrides: Map<String, String>
    ): Pair<List<ImportWorker.SerializableSpreadsheetSource>, List<FolderOwnerGroupPreview>> {
        val selections = sources.associate { source ->
            source.order to OwnerFolderNameResolver.resolveAtLevel(
                source.pathSegments,
                source.fileName,
                level
            )
        }
        val groups = sources.groupBy { source -> selections.getValue(source.order).key }
            .map { (key, groupedSources) ->
                val firstSource = groupedSources.first()
                val selection = selections.getValue(firstSource.order)
                FolderOwnerGroupPreview(
                    key = key,
                    folderName = selection.folderName,
                    ownerName = overrides[key]?.trim()?.takeIf(String::isNotBlank) ?: selection.ownerName,
                    fileCount = groupedSources.size,
                    contextLabel = (selection.folderSegments.ifEmpty {
                        firstSource.pathSegments + firstSource.fileName
                    }).joinToString(" / ")
                )
            }
        val names = groups.associate { it.key to it.ownerName }
        val resolved = sources.map { source ->
            val selection = selections.getValue(source.order)
            source.copy(ownerName = names[selection.key] ?: source.ownerName)
        }
        return resolved to groups
    }

    fun setFolderOwnerLevel(level: Int) {
        if (level !in 0..2) return
        val current = _sheetState.value
        if (!current.isFolderImport) return
        val (sources, groups) = buildFolderOwnerGroups(
            current.stagedSources,
            level,
            current.folderOwnerOverrides
        )
        _sheetState.value = current.copy(
            folderOwnerLevel = level,
            stagedSources = sources,
            folderOwnerGroups = groups,
            selectedFolderOwnerKey = groups.firstOrNull()?.key
        )
    }

    fun selectFolderOwnerGroup(key: String) {
        _sheetState.value = _sheetState.value.copy(
            selectedFolderOwnerKey = key.takeIf { candidate ->
                _sheetState.value.folderOwnerGroups.any { it.key == candidate }
            }
        )
    }

    fun updateFolderOwnerGroup(key: String, ownerName: String) {
        val current = _sheetState.value
        if (current.folderOwnerGroups.none { it.key == key }) return
        val overrides = current.folderOwnerOverrides + (key to ownerName)
        val (sources, groups) = buildFolderOwnerGroups(
            current.stagedSources,
            current.folderOwnerLevel,
            overrides
        )
        _sheetState.value = current.copy(
            stagedSources = sources,
            folderOwnerGroups = groups,
            folderOwnerOverrides = overrides
        )
    }


    fun updateFolderSource(order: Int, ownerName: String? = null, included: Boolean? = null) {
        val current = _sheetState.value
        val selected = current.stagedSources.firstOrNull { it.order == order }
        val ownerKey = selected?.let {
            OwnerFolderNameResolver.resolveAtLevel(it.pathSegments, it.fileName, current.folderOwnerLevel).key
        }
        val overrides = if (ownerName != null && ownerKey != null) {
            current.folderOwnerOverrides + (ownerKey to ownerName)
        } else current.folderOwnerOverrides
        val (resolvedSources, groups) = buildFolderOwnerGroups(
            current.stagedSources.map { source ->
                if (source.order == order) source.copy(included = included ?: source.included)
                else source
            },
            current.folderOwnerLevel,
            overrides
        )
        val selectedSource = resolvedSources.firstOrNull { it.order == order }
        val prefix = selectedSource?.let { "${it.order} • ${it.fileName} •" }
        val classifications = current.sheetClassifications.associateBy { it.sheetName }
        val mappings = if (prefix != null && included != null) current.mappings.map { mapping ->
            if (!mapping.sheetOrTableName.startsWith(prefix)) mapping
            else if (!included) mapping.copy(include = false)
            else {
                val type = classifications[mapping.sheetOrTableName]?.type
                mapping.copy(include = mapping.include || type == SheetContentType.CONTACTS)
            }
        } else current.mappings
        _sheetState.value = current.copy(
            stagedSources = resolvedSources,
            mappings = mappings,
            folderOwnerGroups = groups,
            folderOwnerOverrides = overrides
        )
    }

    fun updateSheetMapping(updated: SheetColumnMapping) {
        val current = _sheetState.value
        val classification = current.sheetClassifications.firstOrNull {
            it.sheetName == updated.sheetOrTableName
        }
        if (updated.include && classification != null &&
            classification.type !in setOf(SheetContentType.CONTACTS, SheetContentType.UNCERTAIN)
        ) return
        val source = current.sheets.firstOrNull { it.name == updated.sheetOrTableName }
        val templateKey = source?.let {
            com.example.domain.importer.SpreadsheetTemplateIdentity.key(it.headers, it.hasHeaderRow)
        }
        val sourceType = classification?.type
        val mappings = current.mappings.map { mapping ->
            val target = current.sheets.firstOrNull { it.name == mapping.sheetOrTableName }
            val targetType = current.sheetClassifications.firstOrNull {
                it.sheetName == mapping.sheetOrTableName
            }?.type
            val sameTemplate = templateKey != null && target != null &&
                targetType == sourceType &&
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
        if (s.hasMoreFolderFiles) {
            _sheetState.value = s.copy(
                errorMessage = "أكمل مسح بقية المجلد قبل تنفيذ الاستيراد حتى لا تُترك ملفات غير مفحوصة."
            )
            return
        }
        val selectedSources = s.stagedSources.filter { it.included }
        if (s.isFolderImport && s.mappings.none { it.include }) {
            _sheetState.value = s.copy(errorMessage = "لم يتم تأكيد أي ورقة دليل هاتف للاستيراد.")
            return
        }
        if (selectedSources.isEmpty() || s.stagedDirectoryPath.isNullOrBlank()) {
            _sheetState.value = s.copy(errorMessage = "ملفات الاستيراد المرحلية غير موجودة؛ أعد اختيار الملفات.")
            return
        }
        _sheetState.value = s.copy(
            isImporting = true,
            excludedFilesCount = 0,
            folderScanIssues = emptyList(),
            errorMessage = null,
            infoMessage = "جارٍ تجهيز مهمة الاستيراد الخلفية..."
        )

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

    /**
     * Stages, inspects and registers several independent external databases with a strict
     * four-worker ceiling. Every source remains a separate read-only file and Room metadata row.
     */
    fun loadDatabaseUris(uris: List<Uri>) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        val uniqueUris = uris.distinct()
        if (uniqueUris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val activeWork = runCatching {
                workManager.getWorkInfosForUniqueWork(ImportWorker.SQLITE_UNIQUE_WORK_NAME).get()
                    .any { !it.state.isFinished }
            }.getOrDefault(false)
            if (activeWork || !cleanupDbTempFile()) {
                _dbState.value = DatabaseImportUiState(
                    errorMessage = "تعذر بدء مجموعة قواعد SQLite لأن هناك مهمة أخرى نشطة أو نسخة مؤقتة لم تُحذف."
                )
                return@launch
            }

            activeDbSource = null
            activeDbPassphrase = null
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val progressLock = Any()
            _dbState.value = DatabaseImportUiState(
                isLoading = true,
                batchSourceTotal = uniqueUris.size,
                infoMessage = "تجهيز ${uniqueUris.size} قواعد SQLite بأربعة عمال متوازيين..."
            )
            val results = uniqueUris.mapWithConcurrencyLimit(maxConcurrency = SQLITE_BATCH_WORKERS) { uri ->
                val fileName = runCatching { resolveFileName(uri) }.getOrNull() ?: uri.lastPathSegment ?: "external.db"
                var stagedFile: File? = null
                var ownershipTransferred = false
                var copyElapsedMs = 0L
                var inspectionElapsedMs = 0L
                var registrationElapsedMs = 0L
                var sourceId: Long? = null
                var errorMessage: String? = null
                try {
                    val copyStartedAt = android.os.SystemClock.elapsedRealtime()
                    val sourceSize = app.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                        runCatching { Os.fstat(descriptor.fileDescriptor).st_size }.getOrDefault(-1L)
                    } ?: throw IllegalStateException("تعذر فتح مستند SAF: $fileName")
                    val staged = stageExternalSqliteDocument(uri, sourceSize)
                    stagedFile = staged.file
                    copyElapsedMs = android.os.SystemClock.elapsedRealtime() - copyStartedAt

                    val inspectionStartedAt = android.os.SystemClock.elapsedRealtime()
                    val tables = SqliteDbImporter.inspectDatabase(staged.file)
                    val config = SqliteDbImporter.autoSuggestMapping(tables)
                        ?: throw IllegalArgumentException("تعذر تحديد جدول الأسماء والأرقام تلقائياً في $fileName.")
                    require(config.phoneColumns.isNotEmpty()) {
                        "لم يُعثر على عمود أرقام مناسب في $fileName."
                    }
                    inspectionElapsedMs = android.os.SystemClock.elapsedRealtime() - inspectionStartedAt

                    val registrationStartedAt = android.os.SystemClock.elapsedRealtime()
                    val registration = app.container.externalSqliteSources.registerStagedFile(
                        stagedFile = staged.file,
                        contentHash = staged.sha256,
                        sizeBytes = staged.sizeBytes,
                        displayName = fileName,
                        tableName = config.namesTable,
                        nameColumn = config.nameColumn,
                        phoneColumn = config.phoneColumns.first(),
                        phoneColumns = config.phoneColumns,
                        validatePhoneColumnsInSourceTable = config.joinMode == SqliteJoinMode.SINGLE_TABLE,
                        persistLegacySingleTableMapping = config.joinMode == SqliteJoinMode.SINGLE_TABLE
                    )
                    ownershipTransferred = true
                    val registeredId = registration.source.id
                    sourceId = registeredId
                    app.container.externalSqliteSources.saveMappingConfig(registeredId, config)
                    // Validate both name and phone index readiness while this source still
                    // occupies one of the four bounded preparation workers.
                    app.container.externalSqliteSources.prepareSource(registeredId)
                    registrationElapsedMs = android.os.SystemClock.elapsedRealtime() - registrationStartedAt
                } catch (error: Exception) {
                    errorMessage = error.message ?: error.javaClass.simpleName
                } finally {
                    if (!ownershipTransferred) {
                        stagedFile?.let { staged ->
                            try {
                                sqliteSourceFileStore.delete(staged)
                            } catch (_: Exception) {
                                // Keep the original registration error; stale staging cleanup is best-effort.
                            }
                        }
                    }
                }

                val result = ExternalSqliteBatchResult(
                    fileName = fileName,
                    sourceId = sourceId,
                    copyElapsedMs = copyElapsedMs,
                    inspectionElapsedMs = inspectionElapsedMs,
                    registrationElapsedMs = registrationElapsedMs,
                    error = errorMessage
                )
                synchronized(progressLock) {
                    val current = _dbState.value
                    val completed = current.batchSourceCompleted + 1
                    val newlyRegistered = current.batchSourceRegistered + if (sourceId != null) 1 else 0
                    val failures = if (errorMessage == null) current.batchSourceFailures
                        else current.batchSourceFailures + "$fileName: $errorMessage"
                    _dbState.value = current.copy(
                        batchSourceCompleted = completed,
                        batchSourceRegistered = newlyRegistered,
                        batchSourceFailures = failures,
                        copyElapsedMs = current.copyElapsedMs + copyElapsedMs,
                        inspectionElapsedMs = current.inspectionElapsedMs + inspectionElapsedMs,
                        registrationElapsedMs = current.registrationElapsedMs + registrationElapsedMs,
                        infoMessage = "اكتمل تجهيز $completed من ${uniqueUris.size} قواعد؛ المسجلة $newlyRegistered."
                    )
                }
                result
            }

            val registeredIds = results.mapNotNull { it.sourceId }
            val totalElapsedMs = android.os.SystemClock.elapsedRealtime() - startedAt
            val failures = results.filter { it.error != null }.map { "${it.fileName}: ${it.error}" }
            _dbState.value = _dbState.value.copy(
                isLoading = false,
                batchSourceCompleted = uniqueUris.size,
                batchSourceRegistered = registeredIds.size,
                batchSourceFailures = failures,
                infoMessage = buildString {
                    append("اكتمل ربط ${registeredIds.size} من ${uniqueUris.size} قواعد SQLite كمصادر خارجية مستقلة.")
                    append(" إجمالي زمن المجموعة: ${totalElapsedMs} ms.")
                    if (failures.isNotEmpty()) append(" تعذر ربط ${failures.size} ملفات؛ راجع تفاصيل الأخطاء.")
                },
                errorMessage = failures.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                fileName = null,
                tables = emptyList(),
                mappingConfig = null,
                tempFilePath = null,
                copyElapsedMs = results.sumOf { it.copyElapsedMs },
                inspectionElapsedMs = results.sumOf { it.inspectionElapsedMs },
                registrationElapsedMs = results.sumOf { it.registrationElapsedMs }
            )

            // Statistics can scan millions of rows; keep this work off the registration path.
            viewModelScope.launch(Dispatchers.IO) {
                registeredIds.forEach { sourceId ->
                    try {
                        app.container.externalSqliteSources.refreshSourceStatistics(sourceId)
                    } catch (_: Exception) {
                        // Statistics are read-only and can be refreshed on the next source visit.
                    }
                }
            }
        }
    }

    fun loadDatabaseTree(treeUri: Uri) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        viewModelScope.launch(Dispatchers.IO) {
            val files = runCatching { findExternalSqliteDocuments(treeUri) }.getOrElse { error ->
                _dbState.value = DatabaseImportUiState(
                    errorMessage = "تعذر فحص مجلد قواعد SQLite: ${error.message ?: "خطأ غير متوقع"}"
                )
                return@launch
            }
            if (files.isEmpty()) {
                _dbState.value = DatabaseImportUiState(errorMessage = "لم يُعثر على ملفات .db أو .sqlite أو .sqlite3 أو .zip أو .rar داخل المجلد المحدد.")
                return@launch
            }
            loadDatabaseUris(files)
        }
    }

    private fun findExternalSqliteDocuments(treeUri: Uri): List<Uri> {
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val pending = java.util.ArrayDeque<Pair<String, Int>>()
        pending.add(rootDocumentId to 0)
        val found = mutableListOf<Uri>()
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        while (pending.isNotEmpty() && found.size < MAX_EXTERNAL_SQLITE_FILES) {
            val (parentId, depth) = pending.removeFirst()
            if (depth >= MAX_EXTERNAL_SQLITE_FOLDER_DEPTH) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            app.contentResolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext() && found.size < MAX_EXTERNAL_SQLITE_FILES) {
                    val documentId = cursor.getString(idIndex) ?: continue
                    val displayName = cursor.getString(nameIndex).orEmpty()
                    val mimeType = cursor.getString(mimeIndex).orEmpty()
                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        pending.add(documentId to depth + 1)
                    } else if (isSupportedExternalSqliteName(displayName)) {
                        found += DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                    }
                }
            }
        }
        return found
    }

    private fun isSupportedExternalSqliteName(fileName: String): Boolean {
        val extension = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        return extension in setOf("db", "sqlite", "sqlite3", "zip", "rar")
    }

    /**
     * Reads only the SQLite pages required for schema metadata. ZIP/RAR payloads are
     * prefix-decoded to a bounded temporary file; table rows are never materialized.
     */
    fun generateDatabaseSchemaReport(uri: Uri, onReportReady: (String) -> Unit) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_EXTERNAL_DATABASE)) return
        viewModelScope.launch(Dispatchers.IO) {
            var prefixFile: File? = null
            _dbState.value = _dbState.value.copy(
                isLoading = true,
                errorMessage = null,
                infoMessage = "قراءة صفحات مخطط SQLite الأولى فقط..."
            )
            try {
                val prefix = sqliteSourceFileStore.extractDatabasePrefix(uri)
                prefixFile = prefix.file
                val schema = ExternalSqliteExplorerRepository.inspectSchemaPrefix(prefix.file)
                val fileName = resolveFileName(uri) ?: uri.lastPathSegment ?: "database"
                val report = buildString {
                    appendLine("تقرير هيكل قاعدة SQLite")
                    appendLine("الملف: $fileName")
                    appendLine("عدد الجداول: ${schema.tables.size}")
                    appendLine("البادئة المقروءة: ${prefix.prefixBytes} بايت")
                    appendLine("الحجم المنطقي للقاعدة: ${prefix.logicalDatabaseSizeBytes} بايت")
                    schema.tables.forEachIndexed { index, table ->
                        appendLine()
                        appendLine("${index + 1}. ${table.name}")
                        appendLine("الأعمدة (${table.columns.size}):")
                        table.columns.forEach { column ->
                            val properties = buildList {
                                if (column.notNull) add("NOT NULL")
                                if (column.primaryKeyOrder > 0) add("PK#${column.primaryKeyOrder}")
                            }
                            append("  • ").append(column.name)
                            append(" : ").append(column.type.ifBlank { "UNSPECIFIED" })
                            if (properties.isNotEmpty()) {
                                append(" [").append(properties.joinToString(", ")).append("]")
                            }
                            appendLine()
                        }
                        if (table.indexes.isNotEmpty()) {
                            appendLine("الفهارس (${table.indexes.size}):")
                            table.indexes.forEach { indexInfo ->
                                append("  • ").append(indexInfo.name)
                                append(" (").append(indexInfo.columns.joinToString(", ")).append(")")
                                if (indexInfo.unique) append(" UNIQUE")
                                if (indexInfo.partial) append(" PARTIAL")
                                appendLine()
                            }
                        }
                        val relations = schema.relationships.filter { it.childTable == table.name }
                        if (relations.isNotEmpty()) {
                            appendLine("العلاقات:")
                            relations.forEach { relation ->
                                appendLine("  • ${relation.childColumn} → ${relation.parentTable}.${relation.parentColumn}")
                            }
                        }
                    }
                    appendLine()
                    appendLine("إجمالي العلاقات: ${schema.relationships.size}")
                    appendLine("ملاحظة: هذا تقرير بنية فقط؛ لم تُقرأ سجلات الجداول.")
                }
                withContext(Dispatchers.Main.immediate) {
                    _dbState.value = _dbState.value.copy(
                        isLoading = false,
                        errorMessage = null,
                        infoMessage = "اكتمل تقرير الهيكل من بادئة محدودة دون فك القاعدة كاملة."
                    )
                    onReportReady(report)
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    _dbState.value = _dbState.value.copy(
                        isLoading = false,
                        errorMessage = "تعذر إعداد تقرير هيكل SQLite: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
            } finally {
                prefixFile?.delete()
            }
        }
    }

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
                val copyStartedAt = android.os.SystemClock.elapsedRealtime()
                val source = openSqliteSource(uri)
                val copyElapsedMs = android.os.SystemClock.elapsedRealtime() - copyStartedAt
                activeDbSource = source
                val inspectionStartedAt = android.os.SystemClock.elapsedRealtime()
                val tables = SqliteDbImporter.inspectDatabase(source.file, passphrase)
                val suggested = SqliteDbImporter.autoSuggestMapping(tables)
                val estimatedRows = suggested?.let {
                    SqliteDbImporter.estimateSourceRows(source.file, tables, it, passphrase)
                } ?: -1L
                val displayTables = tables.map { table ->
                    if (suggested?.namesTable == table.name && estimatedRows >= 0L) {
                        table.copy(estimatedRowCount = estimatedRows)
                    } else table
                }
                val inspectionElapsedMs = android.os.SystemClock.elapsedRealtime() - inspectionStartedAt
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
                    tables = displayTables,
                    mappingConfig = suggested,
                    copyElapsedMs = copyElapsedMs,
                    inspectionElapsedMs = inspectionElapsedMs,
                    infoMessage = "تم تجهيز المصدر وفحص السكيمة دون مسح سجلاته. زمن النسخ: ${copyElapsedMs} ms • فحص السكيمة: ${inspectionElapsedMs} ms."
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
                val inspectionStartedAt = android.os.SystemClock.elapsedRealtime()
                val tables = SqliteDbImporter.inspectDatabase(tempFile, passphrase)
                val suggested = SqliteDbImporter.autoSuggestMapping(tables)
                val estimatedRows = suggested?.let {
                    SqliteDbImporter.estimateSourceRows(tempFile, tables, it, passphrase)
                } ?: -1L
                val displayTables = tables.map { table ->
                    if (suggested?.namesTable == table.name && estimatedRows >= 0L) {
                        table.copy(estimatedRowCount = estimatedRows)
                    } else table
                }
                val inspectionElapsedMs = android.os.SystemClock.elapsedRealtime() - inspectionStartedAt
                _dbState.value = current.copy(
                    isLoading = false,
                    isStreamingImport = true,
                    needsPassphrase = false,
                    encryptedDatabase = true,
                    tables = displayTables,
                    mappingConfig = suggested,
                    inspectionElapsedMs = inspectionElapsedMs,
                    errorMessage = null,
                    infoMessage = "اكتمل فحص قاعدة SQLCipher خلال ${inspectionElapsedMs} ms."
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
        val comprehensiveReadOnly = SqliteDbImporter.shouldUseComprehensiveReadOnlyLink(state.tables)
        val source = activeDbSource
        val fileName = state.fileName
        if (source == null || fileName.isNullOrBlank() || state.needsPassphrase ||
            (!comprehensiveReadOnly && config == null)
        ) return
        if (!comprehensiveReadOnly && config!!.phoneColumns.isEmpty()) {
            _dbState.value = state.copy(errorMessage = "حدد عمود رقم واحداً على الأقل قبل تسجيل قاعدة SQLite.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _dbState.value = state.copy(isLoading = true, errorMessage = null)
            try {
                val registrationStartedAt = android.os.SystemClock.elapsedRealtime()
                val registry = app.container.externalSqliteSources
                val registration = if (comprehensiveReadOnly) {
                    registry.registerExplorerOnlyStagedFile(
                        stagedFile = source.file,
                        contentHash = source.contentHash,
                        sizeBytes = source.sizeBytes,
                        displayName = fileName,
                        passphrase = activeDbPassphrase,
                        rememberPassphraseForBackground = rememberPassphraseForBackground
                    )
                } else {
                    val manualConfig = requireNotNull(config)
                    require(manualConfig.phoneColumns.none(SqliteDbImporter::isForbiddenPhoneColumnName)) {
                        "لا يجوز استخدام id أو أي عمود ينتهي بـ _id كرقم هاتف."
                    }
                    val registered = registry.registerStagedFile(
                        stagedFile = source.file,
                        contentHash = source.contentHash,
                        sizeBytes = source.sizeBytes,
                        displayName = fileName,
                        tableName = manualConfig.namesTable,
                        nameColumn = manualConfig.nameColumn,
                        phoneColumn = manualConfig.phoneColumns.first(),
                        phoneColumns = manualConfig.phoneColumns,
                        passphrase = activeDbPassphrase,
                        rememberPassphraseForBackground = rememberPassphraseForBackground,
                        validatePhoneColumnsInSourceTable = manualConfig.joinMode == SqliteJoinMode.SINGLE_TABLE,
                        persistLegacySingleTableMapping = manualConfig.joinMode == SqliteJoinMode.SINGLE_TABLE
                    )
                    registry.saveMappingConfig(registered.source.id, manualConfig)
                    registered
                }
                val registrationElapsedMs = android.os.SystemClock.elapsedRealtime() - registrationStartedAt
                // Ownership has moved to the registry, or the duplicate staging copy was removed.
                stagedDbFile = null
                activeDbSource = null
                activeDbPassphrase = null
                _dbState.value = DatabaseImportUiState(
                    copyElapsedMs = state.copyElapsedMs,
                    inspectionElapsedMs = state.inspectionElapsedMs,
                    registrationElapsedMs = registrationElapsedMs,
                    infoMessage = buildString {
                        append(
                            if (registration.alreadyRegistered) {
                                "قاعدة البيانات مسجلة مسبقاً: ${registration.source.displayName}."
                            } else if (comprehensiveReadOnly) {
                                "تم ربط جميع جداول القاعدة كمصدر خارجي للقراءة فقط؛ لم تُنقل أي صفوف إلى دليل الهاتف ولم تُنشأ فهارس أو ملفات جانبية."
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
                // Contact-source mapping preparation applies only to the simple one-to-three-table
                // path. Comprehensive sources deliberately have no phone mapping or index task.
                if (!comprehensiveReadOnly) {
                    viewModelScope.launch(Dispatchers.IO) {
                        try {
                            registry.prepareSource(registration.source.id)
                        } catch (_: Exception) {
                            // Preparation failures remain visible through the source's persisted state.
                        }
                        try {
                            registry.refreshSourceStatistics(registration.source.id)
                        } catch (_: Exception) {
                            // Statistics can be refreshed independently when the source is opened again.
                        }
                    }
                }
            } catch (error: Exception) {
                _dbState.value = _dbState.value.copy(
                    isLoading = false,
                    errorMessage = "تعذر ربط قاعدة البيانات الخارجية: ${error.message ?: "خطأ غير متوقع"}"
                )
            }
        }
    }

    fun updateDatabaseMapping(config: SqliteMappingConfig) {
        val safeConfig = config.copy(
            phoneColumns = config.phoneColumns.filterNot(SqliteDbImporter::isForbiddenPhoneColumnName)
        )
        _dbState.value = _dbState.value.copy(
            mappingConfig = safeConfig,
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
                        infoMessage = buildString {
                            append("اكتملت معاينة عينة أول 200 صف فقط دون مسح الجدول كاملاً.")
                            if (summary.sourceRowsCount >= 0L) {
                                append(" إجمالي الصفوف التقديري: ${summary.sourceRowsCount}.")
                            }
                            append(" النسب والعدادات المعروضة تخص العينة فقط.")
                        }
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
    private suspend fun stageExternalSqliteDocument(
        uri: Uri,
        expectedSizeBytes: Long,
        onInlineProgress: (Long) -> Unit = {}
    ): SqliteSourceFileStore.StagedSource {
        // The compressed archive length does not reveal the uncompressed entry size. Route every
        // RAR through the serialized foreground worker so even a small compressed 26 GiB entry
        // cannot accidentally run as an ordinary in-process staging operation.
        if (!sqliteSourceFileStore.isRarArchive(uri)) {
            return sqliteSourceFileStore.stage(uri, expectedSizeBytes, onInlineProgress)
        }

        // SAF's persistable grant lets WorkManager reopen the original document after process death.
        try {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some providers grant only transient access; the immediate worker can still use the URI.
        }
        val request = OneTimeWorkRequestBuilder<RarExtractionWorker>()
            .setInputData(
                workDataOf(
                    RarExtractionWorker.KEY_URI to uri.toString(),
                    RarExtractionWorker.KEY_EXPECTED_SIZE to expectedSizeBytes
                )
            )
            .addTag(RarExtractionWorker.TAG)
            .build()
        // A single append-only chain prevents several multi-gigabyte decompressions from
        // competing for the device's native memory and internal storage at the same time.
        workManager.enqueueUniqueWork(
            RAR_EXTRACTION_UNIQUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        ).result.get()

        var completedWorkInfo: WorkInfo? = null
        withContext(Dispatchers.IO) {
            while (completedWorkInfo == null) {
                currentCoroutineContext().ensureActive()
                // getWorkInfoById is part of WorkManager's stable base API. Query it on IO and
                // poll at a relaxed interval rather than depending on newer KTX Flow extensions.
                val info = workManager.getWorkInfoById(request.id).get()
                if (info != null) {
                    val stage = info.progress.getString(RarExtractionWorker.KEY_STAGE)
                    if (!stage.isNullOrBlank()) {
                        _dbState.value = _dbState.value.copy(infoMessage = stage)
                    }
                    if (info.state.isFinished) completedWorkInfo = info
                }
                if (completedWorkInfo == null) delay(350L)
            }
        }
        val workInfo = completedWorkInfo
            ?: throw IllegalStateException("تعذر استرجاع حالة مهمة استخراج RAR.")
        if (workInfo.state != WorkInfo.State.SUCCEEDED) {
            throw IllegalStateException(
                workInfo.outputData.getString(RarExtractionWorker.KEY_ERROR)
                    ?: "فشلت مهمة استخراج قاعدة البيانات من RAR."
            )
        }

        val path = workInfo.outputData.getString(RarExtractionWorker.KEY_RESULT_PATH)
            ?: throw IllegalStateException("لم تُرجع مهمة RAR مسار قاعدة البيانات المستخرجة.")
        val stagedFile = File(path)
        val expectedDirectory = File(app.filesDir, "sqlite-sources").canonicalFile
        check(stagedFile.canonicalFile.parentFile == expectedDirectory && stagedFile.isFile) {
            "مسار staging الذي أعادته مهمة RAR غير صالح."
        }
        val size = workInfo.outputData.getLong(RarExtractionWorker.KEY_RESULT_SIZE, -1L)
        val sha256 = workInfo.outputData.getString(RarExtractionWorker.KEY_RESULT_SHA256)
            ?: throw IllegalStateException("لم تُرجع مهمة RAR بصمة SHA-256.")
        check(size >= 16L && stagedFile.length() == size) {
            "حجم ملف قاعدة البيانات المستخرج لا يطابق نتيجة مهمة RAR."
        }
        return SqliteSourceFileStore.StagedSource(
            file = stagedFile,
            originalUri = uri.toString(),
            sizeBytes = size,
            sha256 = sha256
        )
    }

    private suspend fun openSqliteSource(uri: Uri): OpenedSqliteSource {
        // stage() detects SQLite, ZIP, RAR4 and RAR5 from content signatures.
        // The compressed SAF source remains read-only; only the extracted DB is staged.
        val sourceSize = app.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            runCatching { Os.fstat(descriptor.fileDescriptor).st_size }.getOrDefault(-1L)
        } ?: throw IllegalStateException("تعذر فتح ملف قاعدة البيانات من منتقي الملفات")
        val staged = stageExternalSqliteDocument(uri, sourceSize) { copied ->
            _dbState.value = _dbState.value.copy(
                infoMessage = "تجهيز قاعدة البيانات في مساحة داخلية آمنة: ${formatSize(copied)}"
            )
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
        private const val SQLITE_BATCH_WORKERS = 4
        private const val RAR_EXTRACTION_UNIQUE_WORK_NAME = "large-rar-extraction-queue"
        private const val MAX_EXTERNAL_SQLITE_FILES = 500
        private const val MAX_EXTERNAL_SQLITE_FOLDER_DEPTH = 32
        private const val STREAMING_SQLITE_THRESHOLD_BYTES = 64L * 1024L * 1024L
        private const val FOLDER_PREVIEW_ROWS = 50
        private const val MAX_FOLDER_DEPTH = 32
        private const val MAX_FOLDER_FILES = 500
        private const val MAX_FOLDER_DOCUMENTS = 2_000
        private const val MAX_FOLDER_ISSUES = 200
        private const val MIN_FREE_SPACE_AFTER_STAGING_BYTES = 128L * 1024L * 1024L
    }
}
