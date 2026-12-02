package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DaleelApplication
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.ImportExecutionResult
import com.example.domain.importer.ImportPreviewSummary
import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.ReimportDiffReport
import com.example.domain.importer.SheetColumnMapping
import com.example.domain.importer.SpreadsheetImporter
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteDbInspectionException
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteTableInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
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
    val reimportDiff: ReimportDiffReport? = null,
    val isImporting: Boolean = false,
    val importProgressDone: Int = 0,
    val importProgressTotal: Int = 0,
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
    val tables: List<SqliteTableInfo> = emptyList(),
    val mappingConfig: SqliteMappingConfig? = null,
    val previewSummary: ImportPreviewSummary? = null,
    val preparedEntries: List<DirectoryEntryEntity> = emptyList(),
    val reimportDiff: ReimportDiffReport? = null,
    val isImporting: Boolean = false,
    val importProgressDone: Int = 0,
    val importProgressTotal: Int = 0,
    val executionResult: ImportExecutionResult? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null
)

class ImportViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as DaleelApplication
    private val importEngine = app.container.importEngine
    private val prefs = app.container.preferences
    private val userAccounts = app.container.userAccounts

    private val _sheetState = MutableStateFlow(SpreadsheetImportUiState())
    val sheetState: StateFlow<SpreadsheetImportUiState> = _sheetState.asStateFlow()

    private val _dbState = MutableStateFlow(DatabaseImportUiState())
    val dbState: StateFlow<DatabaseImportUiState> = _dbState.asStateFlow()

    private var activeImportJob: Job? = null
    private var cancelFlag = AtomicBoolean(false)
    // Keep SAF descriptors alive while SQLite performs random-access reads.
    private var activeDbDescriptor: ParcelFileDescriptor? = null
    private var stagedDbFile: File? = null
    private var activeDbPassphrase: String? = null
    private var activeDbSource: OpenedSqliteSource? = null

    private data class OpenedSqliteSource(
        val file: File,
        val contentHash: String,
        val sizeBytes: Long
    )

    // ==================== SPREADSHEET / CSV / VCF ====================

    fun loadSpreadsheetUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _sheetState.value = SpreadsheetImportUiState(isLoading = true)
            try {
                val fileName = resolveFileName(uri) ?: "imported_file"
                val tempFile = copyUriToTempFile(uri, "imp_sheet_")
                val bytesHeader = tempFile.inputStream().use {
                    val b = ByteArray(32)
                    val n = it.read(b)
                    if (n > 0) b.copyOf(n) else ByteArray(0)
                }
                val detectedType = SpreadsheetImporter.detectSourceType(fileName, bytesHeader)
                if (detectedType == null || detectedType == ImportSourceType.SQLITE_DB) {
                    tempFile.delete()
                    _sheetState.value = SpreadsheetImportUiState(
                        errorMessage = "صيغة الملف غير مدعومة في هذا القسم. استخدم XLSX أو XLS أو CSV أو VCF."
                    )
                    return@launch
                }

                val parsedSheets = SpreadsheetImporter.parseFile(tempFile, detectedType)
                val legacyContentHash = ImportEngine.sha256(tempFile)
                val contentHash = SpreadsheetImporter.computeContentHash(parsedSheets)
                tempFile.delete()

                if (parsedSheets.isEmpty()) {
                    _sheetState.value = SpreadsheetImportUiState(
                        errorMessage = "لم يتم العثور على صفوف أو أوراق عمل صالحة داخل الملف."
                    )
                    return@launch
                }

                val defaultMappings = parsedSheets.map { sheet ->
                    SheetColumnMapping(
                        sheetOrTableName = sheet.name,
                        include = true,
                        hasHeaderRow = sheet.hasHeaderRow,
                        nameColumnIndex = sheet.detectedNameColumn,
                        phoneColumnIndices = sheet.detectedPhoneColumns
                    )
                }

                _sheetState.value = SpreadsheetImportUiState(
                    isLoading = false,
                    fileName = fileName,
                    fileUriHash = ImportEngine.sha256(uri.toString()),
                    contentHash = contentHash,
                    legacyContentHash = legacyContentHash,
                    sourceType = detectedType,
                    sheets = parsedSheets,
                    mappings = defaultMappings
                )
            } catch (e: Exception) {
                _sheetState.value = SpreadsheetImportUiState(
                    errorMessage = "فشل قراءة الملف: ${e.message ?: "خطأ غير متوقع"}"
                )
            }
        }
    }

    fun updateSheetMapping(updated: SheetColumnMapping) {
        val current = _sheetState.value
        _sheetState.value = current.copy(
            mappings = current.mappings.map {
                if (it.sheetOrTableName == updated.sheetOrTableName) updated else it
            },
            previewSummary = null,
            reimportDiff = null
        )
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
        if (s.preparedEntries.isEmpty()) return

        cancelFlag = AtomicBoolean(false)
        activeImportJob = viewModelScope.launch(Dispatchers.IO) {
            _sheetState.value = _sheetState.value.copy(
                isImporting = true,
                importProgressDone = 0,
                importProgressTotal = s.preparedEntries.size,
                errorMessage = null
            )
            try {
                val result = importEngine.commitImportTransaction(
                    fileName = fileName,
                    fileUriHash = s.fileUriHash,
                    contentHash = s.contentHash,
                    sourceType = sourceType,
                    sheetOrTableCount = s.previewSummary?.sheetOrTableCount ?: s.sheets.size,
                    preparedEntries = s.preparedEntries,
                    cancelFlag = cancelFlag,
                    onProgress = { done, total ->
                        _sheetState.value = _sheetState.value.copy(
                            importProgressDone = done,
                            importProgressTotal = total
                        )
                    }
                )
                _sheetState.value = _sheetState.value.copy(
                    isImporting = false,
                    executionResult = result,
                    infoMessage = "تم استيراد ${result.insertedCount} سجل بنجاح داخل المعاملة الآمنة."
                )
            } catch (_: CancellationException) {
                _sheetState.value = _sheetState.value.copy(
                    isImporting = false,
                    infoMessage = "تم إلغاء الاستيراد والتراجع الكامل عن كافة التغييرات دون ترك أي بيانات جزئية."
                )
            } catch (e: Exception) {
                _sheetState.value = _sheetState.value.copy(
                    isImporting = false,
                    errorMessage = "فشل حفظ البيانات (تم التراجع التلقائي): ${e.message}"
                )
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
                _sheetState.value = _sheetState.value.copy(
                    isImporting = false,
                    reimportDiff = null,
                    previewSummary = null,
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
        cancelFlag.set(true)
        activeImportJob?.cancel()
    }

    fun resetSpreadsheetImport() {
        _sheetState.value = SpreadsheetImportUiState()
    }

    // ==================== SQLITE DATABASE IMPORT ====================

    fun loadDatabaseUri(uri: Uri, passphrase: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            cleanupDbTempFile()
            _dbState.value = DatabaseImportUiState(isLoading = true)
            activeDbPassphrase = passphrase
            try {
                val fileName = resolveFileName(uri) ?: "external.db"
                val source = openSqliteSource(uri)
                activeDbSource = source
                val tables = SqliteDbImporter.inspectDatabase(source.file, passphrase)
                val suggested = SqliteDbImporter.autoSuggestMapping(tables)
                // Unknown provider sizes must use the bounded-memory path as a safety default.
                val streaming = source.sizeBytes <= 0L || source.sizeBytes >= STREAMING_SQLITE_THRESHOLD_BYTES

                _dbState.value = DatabaseImportUiState(
                    isLoading = false,
                    fileName = fileName,
                    fileUriHash = ImportEngine.sha256(uri.toString()),
                    contentHash = source.contentHash,
                    tempFilePath = source.file.absolutePath,
                    isStreamingImport = streaming,
                    needsPassphrase = false,
                    tables = tables,
                    mappingConfig = suggested,
                    infoMessage = if (streaming) {
                        "قاعدة كبيرة (${formatSize(source.sizeBytes)}). ستتم معاينتها واستيرادها على دفعات دون تحميلها كاملة في الذاكرة."
                    } else null
                )
            } catch (e: SqliteDbInspectionException) {
                val source = activeDbSource
                _dbState.value = DatabaseImportUiState(
                    isLoading = false,
                    fileName = resolveFileName(uri) ?: "external.db",
                    fileUriHash = ImportEngine.sha256(uri.toString()),
                    contentHash = source?.contentHash.orEmpty(),
                    tempFilePath = source?.file?.absolutePath,
                    isStreamingImport = source?.sizeBytes?.let { it <= 0L || it >= STREAMING_SQLITE_THRESHOLD_BYTES } ?: true,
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
                    needsPassphrase = false,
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

    fun updateDatabaseMapping(config: SqliteMappingConfig) {
        _dbState.value = _dbState.value.copy(
            mappingConfig = config,
            previewSummary = null,
            reimportDiff = null
        )
    }

    fun generateDatabasePreview(passphrase: String? = null) {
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
        val d = _dbState.value
        val fileName = d.fileName ?: return
        if (d.isStreamingImport) {
            if (d.previewSummary == null || d.mappingConfig == null || d.tempFilePath == null) return
        } else if (d.preparedEntries.isEmpty()) return

        cancelFlag = AtomicBoolean(false)
        activeImportJob = viewModelScope.launch(Dispatchers.IO) {
            val expected = if (d.isStreamingImport) {
                d.previewSummary?.totalDetectedRecords ?: 0
            } else d.preparedEntries.size
            _dbState.value = _dbState.value.copy(
                isImporting = true,
                importProgressDone = 0,
                importProgressTotal = expected,
                errorMessage = null,
                infoMessage = null
            )
            try {
                val region = prefs.preferencesFlow.first().defaultRegionCode
                val result = if (d.isStreamingImport) {
                    importEngine.commitStreamingSqliteImport(
                        fileName = fileName,
                        fileUriHash = d.fileUriHash,
                        contentHash = d.contentHash,
                        sourceFile = File(d.tempFilePath!!),
                        tables = d.tables,
                        config = d.mappingConfig!!,
                        passphrase = activeDbPassphrase,
                        expectedTotal = expected,
                        defaultRegion = region,
                        cancelFlag = cancelFlag,
                        onProgress = { done, total ->
                            _dbState.value = _dbState.value.copy(
                                importProgressDone = done,
                                importProgressTotal = total
                            )
                        }
                    )
                } else {
                    importEngine.commitImportTransaction(
                        fileName = fileName,
                        fileUriHash = d.fileUriHash,
                        contentHash = d.contentHash,
                        sourceType = ImportSourceType.SQLITE_DB,
                        sheetOrTableCount = d.tables.size,
                        preparedEntries = d.preparedEntries,
                        cancelFlag = cancelFlag,
                        onProgress = { done, total ->
                            _dbState.value = _dbState.value.copy(
                                importProgressDone = done,
                                importProgressTotal = total
                            )
                        }
                    )
                }
                cleanupDbTempFile()
                activeDbPassphrase = null
                _dbState.value = _dbState.value.copy(
                    isImporting = false,
                    tempFilePath = null,
                    executionResult = result,
                    infoMessage = "تم استيراد ${result.insertedCount} سجل من قاعدة البيانات بنجاح، مع حفظ جميع التغييرات داخل معاملة واحدة."
                )
            } catch (_: CancellationException) {
                _dbState.value = _dbState.value.copy(
                    isImporting = false,
                    infoMessage = "تم إلغاء الاستيراد والتراجع الكامل عن كافة السجلات."
                )
            } catch (e: Exception) {
                _dbState.value = _dbState.value.copy(
                    isImporting = false,
                    errorMessage = "فشل الاستيراد (تم التراجع التلقائي): ${e.message ?: "خطأ غير متوقع"}"
                )
            }
        }
    }

    fun applyDatabaseReimportDiff(
        applyAdditions: Boolean,
        applyModifications: Boolean,
        applyDeletions: Boolean
    ) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.IMPORT_DATA)) return
        val d = _dbState.value
        val diff = d.reimportDiff ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _dbState.value = d.copy(isImporting = true, errorMessage = null)
            try {
                importEngine.applyApprovedReimportDiff(
                    report = diff,
                    newContentHash = d.contentHash,
                    newSheetCount = d.tables.size,
                    applyAdditions = applyAdditions,
                    applyModifications = applyModifications,
                    applyDeletions = applyDeletions
                )
                cleanupDbTempFile()
                _dbState.value = _dbState.value.copy(
                    isImporting = false,
                    reimportDiff = null,
                    previewSummary = null,
                    infoMessage = "تم تطبيق التغييرات المعتمدة على قاعدة المصدر بنجاح."
                )
            } catch (e: Exception) {
                _dbState.value = _dbState.value.copy(
                    isImporting = false,
                    errorMessage = "تعذر تطبيق التحديث: ${e.message}"
                )
            }
        }
    }

    fun resetDatabaseImport() {
        cleanupDbTempFile()
        _dbState.value = DatabaseImportUiState()
    }

    private fun cleanupDbTempFile() {
        runCatching { activeDbDescriptor?.close() }
        activeDbDescriptor = null
        stagedDbFile?.let { runCatching { it.delete() } }
        stagedDbFile = null
        activeDbSource = null
    }

    /**
     * Uses a seekable SAF file descriptor directly through /proc/self/fd, avoiding a second
     * 7+ GB copy. Providers that return pipes/non-seekable descriptors fall back to a streamed
     * private staging copy after checking available storage.
     */
    private suspend fun openSqliteSource(uri: Uri): OpenedSqliteSource {
        val descriptor = app.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("تعذر فتح ملف قاعدة البيانات")
        val sourceSize = runCatching { Os.fstat(descriptor.fileDescriptor).st_size }
            .getOrDefault(-1L)

        val directFile = runCatching {
            Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_SET)
            File("/proc/self/fd/${descriptor.fd}").takeIf { it.exists() && it.isFile }
        }.getOrNull()

        if (directFile != null) {
            activeDbDescriptor = descriptor
            val hash = ImportEngine.sha256(directFile)
            runCatching { Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_SET) }
            val actualSize = directFile.length().takeIf { it > 0L } ?: sourceSize
            return OpenedSqliteSource(directFile, hash, actualSize.coerceAtLeast(0L))
        }

        runCatching { descriptor.close() }
        return copyUriToStagingFile(uri, sourceSize)
    }

    private suspend fun copyUriToStagingFile(uri: Uri, knownSize: Long): OpenedSqliteSource {
        val stagingDir = File(app.filesDir, "sqlite_import_staging").apply { mkdirs() }
        val available = stagingDir.usableSpace
        if (knownSize > 0L && knownSize + MIN_FREE_SPACE_AFTER_STAGING_BYTES > available) {
            throw IllegalStateException(
                "مساحة التخزين غير كافية لفتح قاعدة البيانات بأمان. حجم الملف ${formatSize(knownSize)} والمساحة المتاحة ${formatSize(available)}. لم يتم نسخ الملف أو تعديل المصدر."
            )
        }

        val outFile = File.createTempFile("daleel_sqlite_", ".db", stagingDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = app.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر قراءة الملف المحدد")
            input.use { source ->
                outFile.outputStream().buffered(256 * 1024).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                }
            }
            stagedDbFile = outFile
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            return OpenedSqliteSource(outFile, hash, outFile.length())
        } catch (e: Exception) {
            outFile.delete()
            throw e
        }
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
        super.onCleared()
        cleanupDbTempFile()
    }

    companion object {
        private const val STREAMING_SQLITE_THRESHOLD_BYTES = 64L * 1024L * 1024L
        private const val MIN_FREE_SPACE_AFTER_STAGING_BYTES = 128L * 1024L * 1024L
    }
}
