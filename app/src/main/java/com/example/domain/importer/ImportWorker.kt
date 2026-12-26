package com.example.domain.importer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.Data
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Durable owner of staged import files. SQLite inputs are read directly in bounded batches;
 * spreadsheet imports retain their existing parser until their streaming parser refactor.
 */
private data class ParsedSpreadsheetSource(
    val sourceFile: File,
    val sourceType: ImportSourceType,
    val sheets: List<ParsedSheetTable>,
    val logicalHash: String
)

class ImportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val tempFilePath = inputData.getString(KEY_TEMP_FILE_PATH) ?: return Result.failure()
        val fileName = inputData.getString(KEY_FILE_NAME) ?: return Result.failure()
        val uriHash = inputData.getString(KEY_URI_HASH) ?: ""
        val sourceTypeName = inputData.getString(KEY_SOURCE_TYPE) ?: return Result.failure()
        val defaultRegion = inputData.getString(KEY_DEFAULT_REGION) ?: "YE"
        val mappingsJson = inputData.getString(KEY_MAPPINGS_JSON)
            ?: SpreadsheetImportTaskJournal(applicationContext).get(id)?.mappingsJson
        val file = File(tempFilePath)
        val sourceType = runCatching { ImportSourceType.valueOf(sourceTypeName) }.getOrNull()
            ?: return Result.failure(workDataOf(KEY_ERROR to "نوع ملف غير مدعوم"))
        if (sourceType !in setOf(
                ImportSourceType.XLSX, ImportSourceType.XLS,
                ImportSourceType.BATCH, ImportSourceType.SQLITE_DB
            )
        ) {
            return Result.failure(workDataOf(KEY_ERROR to "يُسمح باستيراد ملفات Excel فقط (XLSX/XLSM/XLS)."))
        }
        if (sourceType != ImportSourceType.BATCH && sourceType != ImportSourceType.SQLITE_DB &&
            (!SheetContentClassifier.isSupportedExcelImportFileName(fileName) ||
                SheetContentClassifier.isContactSpreadsheetFileName(fileName))
        ) {
            return Result.failure(workDataOf(KEY_ERROR to "تم استبعاد الملف بالاسم أو الامتداد قبل الاستيراد."))
        }
        val app = applicationContext as? DaleelApplication
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق"))
        val secretId = inputData.getString(KEY_PASSPHRASE_SECRET_ID)
        val secretStore = SqliteImportSecretStore(applicationContext)

        if (!file.isFile) {
            if (sourceType == ImportSourceType.SQLITE_DB) {
                runCatching { app.container.importEngine.discardSqliteImportCheckpoint(id.toString()) }.fold(onSuccess = {}, onFailure = {})
            }
            secretStore.delete(secretId)
            SqliteImportTaskJournal(applicationContext).delete(id.toString())
            return Result.failure(workDataOf(KEY_ERROR to "الملف المؤقت غير موجود"))
        }

        var cleanupResources = true
        val additionalCleanupFiles = mutableListOf<File>()
        var lastKnownRowProgressDone = 0L
        var lastKnownRowProgressTotal = 0L
        return try {
            setForeground(getForegroundInfo())
            setProgress(workDataOf(KEY_STAGE to "جاري تجهيز ملفات الاستيراد..."))
            when (sourceType) {
                ImportSourceType.SQLITE_DB -> {
                    // SQLite files are immutable external sources. This worker branch belonged
                    // to the retired row-conversion pipeline; fail any stale queued task so an
                    // app upgrade can never silently merge a DB into the internal directory.
                    return Result.failure(
                        workDataOf(
                            KEY_ERROR to "تغيّر مسار استيراد SQLite: لا تُحوّل قواعد DB إلى الدليل الداخلي. أعد تسجيل القاعدة من شاشة المصادر الخارجية."
                        )
                    )
                }

                else -> {
                    val manifestRoot = requireNotNull(file.parentFile) { "ملف الاستيراد يجب أن يكون داخل مجلد مرحلي." }.canonicalFile
                    val manifestSources = if (sourceType == ImportSourceType.BATCH) {
                        decodeSpreadsheetBatchManifest(file.readText(Charsets.UTF_8)).files
                    } else {
                        listOf(SerializableSpreadsheetSource(
                            order = 1, fileName = fileName, sourceType = sourceType.name,
                            filePath = file.absolutePath, ownerName = OwnerFolderNameResolver.cleanFileName(fileName),
                            fileUriHash = uriHash, contentHash = inputData.getString(KEY_CONTENT_HASH).orEmpty()
                        ))
                    }
                    val selectedSources = selectIncludedSources(manifestSources)
                    require(selectedSources.isNotEmpty()) { "لم يتم تحديد أي ملف للاستيراد." }
                    require(selectedSources.all { source ->
                        SheetContentClassifier.isSupportedExcelImportFileName(source.fileName) &&
                            !SheetContentClassifier.isContactSpreadsheetFileName(source.fileName) &&
                            ImportSourceType.valueOf(source.sourceType) in setOf(ImportSourceType.XLSX, ImportSourceType.XLS)
                    }) {
                        "يحتوي بيان الاستيراد على ملف غير Excel أو ملف جهات اتصال مستبعد."
                    }
                    val mappingsProvided = !mappingsJson.isNullOrBlank()
                    val mappings = if (mappingsProvided) {
                        Json.decodeFromString<List<SerializableSheetMapping>>(requireNotNull(mappingsJson)).map {
                            SheetColumnMapping(it.sheetOrTableName, it.include, it.hasHeaderRow, it.nameColumnIndex, it.phoneColumnIndices)
                        }
                    } else emptyList()
                    var totalInserted = 0
                    var totalValid = 0
                    var totalInvalid = 0
                    var totalNameOnly = 0
                    var lastSourceId = 0L

                    val batchSummary = ResilientFileBatchProcessor.process(
                        sources = selectedSources,
                        fileName = { it.fileName },
                        onStarted = { source, index, total ->
                            val stage = "ملف ${index + 1} من $total • جاري فحص واستيراد: ${source.ownerName} — ${source.fileName}"
                            setProgress(workDataOf(
                                KEY_PROGRESS_DONE to (index + 1),
                                KEY_PROGRESS_TOTAL to total,
                                KEY_STAGE to stage
                            ))
                            setForeground(createForegroundInfo(stage))
                        },
                        parse = { source ->
                            currentCoroutineContext().ensureActive()
                            val sourceFile = File(source.filePath).canonicalFile
                            require(sourceFile.parentFile == manifestRoot) {
                                "مسار ملف داخل بيان الاستيراد خارج مجلد المهمة."
                            }
                            require(sourceFile.isFile) { "ملف مصدر مفقود: ${source.fileName}" }
                            additionalCleanupFiles.add(sourceFile)
                            require(SheetContentClassifier.isSupportedExcelImportFileName(source.fileName) &&
                                !SheetContentClassifier.isContactSpreadsheetFileName(source.fileName)
                            ) { "تم استبعاد الملف قبل فحص محتواه: ${source.fileName}" }
                            val actualType = ImportSourceType.valueOf(source.sourceType)
                            require(actualType == ImportSourceType.XLSX || actualType == ImportSourceType.XLS) {
                                "يُسمح باستيراد ملفات Excel فقط: ${source.fileName}"
                            }
                            val actualStagedHash = ImportEngine.sha256(sourceFile)
                            require(stagedFileMatchesFingerprint(source.stagedFileHash, actualStagedHash)) {
                                "تغير محتوى الملف المرحلي بعد المعاينة: ${source.fileName}. أعد اختيار المجلد."
                            }
                            val parsed = SpreadsheetImporter.parseFile(sourceFile, actualType)
                            require(parsed.isNotEmpty()) { "الملف ${source.fileName} لا يحتوي على بيانات قابلة للقراءة." }
                            val logicalHash = SpreadsheetImporter.computeContentHash(parsed)
                            require(stagedFileMatchesFingerprint(source.contentHash, logicalHash)) {
                                "تغير محتوى جداول الملف بعد المعاينة: ${source.fileName}. أعد اختيار المجلد."
                            }
                            ParsedSpreadsheetSource(
                                sourceFile = sourceFile,
                                sourceType = actualType,
                                sheets = parsed,
                                logicalHash = logicalHash
                            )
                        },
                        consume = { source, parsedSource ->
                            val sheets = parsedSource.sheets.map { sheet ->
                                sheet.copy(name = "${source.order} • ${source.fileName} • ${sheet.name}")
                            }
                            // Missing mappings are a legacy-task compatibility case only.
                            // Even legacy tasks must pass the classifier: SMS/call-log sheets
                            // are never importable, while UNCERTAIN requires explicit user choice.
                            val requestedMappings = resolveSourceMappings(
                                sheets = sheets,
                                mappings = mappings,
                                mappingsProvided = mappingsProvided,
                                sourcePrefix = "${source.order} • ${source.fileName} •"
                            )
                            val sourceMappings = filterSafeSheetMappings(
                                sheets = sheets,
                                mappings = requestedMappings,
                                mappingsProvided = mappingsProvided,
                                fileName = source.fileName
                            )
                            if (sourceMappings.isEmpty()) {
                                false
                            } else {
                                currentCoroutineContext().ensureActive()
                                val sourcePosition = selectedSources.indexOfFirst { it.order == source.order } + 1
                                var lastProgressRows = 0
                                var lastProgressAtMs = SystemClock.elapsedRealtime()
                                val result = app.container.importEngine.commitParsedSpreadsheetSource(
                                    fileName = source.ownerName,
                                    fileUriHash = source.fileUriHash.ifBlank { ImportEngine.sha256(parsedSource.sourceFile) },
                                    contentHash = parsedSource.logicalHash,
                                    sourceType = parsedSource.sourceType,
                                    sheets = sheets,
                                    mappings = sourceMappings,
                                    defaultRegion = defaultRegion,
                                    onProgress = { done, total ->
                                        val nowMs = SystemClock.elapsedRealtime()
                                        if (
                                            done == total ||
                                            done - lastProgressRows >= PROGRESS_ROWS_INTERVAL ||
                                            nowMs - lastProgressAtMs >= PROGRESS_INTERVAL_MS
                                        ) {
                                            val stage = "ملف $sourcePosition من ${selectedSources.size} • ${source.fileName} • تم معالجة $done من $total صفاً"
                                            setProgressAsync(workDataOf(
                                                KEY_PROGRESS_DONE to sourcePosition,
                                                KEY_PROGRESS_TOTAL to selectedSources.size,
                                                KEY_ROW_PROGRESS_DONE to done.toLong(),
                                                KEY_ROW_PROGRESS_TOTAL to total.toLong(),
                                                KEY_STAGE to stage
                                            ))
                                            setForegroundAsync(createForegroundInfo(stage))
                                            lastProgressRows = done
                                            lastProgressAtMs = nowMs
                                        }
                                    }
                                )
                                lastSourceId = result.sourceId
                                totalInserted += result.insertedCount
                                totalValid += result.validPhonesCount
                                totalInvalid += result.invalidPhonesCount
                                totalNameOnly += result.nameOnlyCount
                                true
                            }
                        },
                        onSkipped = { source, error, index, total ->
                            val stage = "ملف ${index + 1} من $total • تم تخطي الملف المعطوب ${source.fileName}: ${error.message ?: error.javaClass.simpleName}"
                            setProgress(workDataOf(
                                KEY_PROGRESS_DONE to (index + 1),
                                KEY_PROGRESS_TOTAL to total,
                                KEY_STAGE to stage
                            ))
                            setForeground(createForegroundInfo(stage))
                        }
                    )
                    val skippedIssues = batchSummary.skippedFiles.map { it.displayText }
                    val displayedSkippedIssues = skippedIssues.take(12).map { it.take(120) }.toMutableList()
                    if (skippedIssues.size > displayedSkippedIssues.size) {
                        displayedSkippedIssues += "وتوجد ${skippedIssues.size - displayedSkippedIssues.size} ملفات أخرى متخطاة."
                    }
                    // WorkManager Data is limited to 10 KB; keep UTF-8 output comfortably below it.
                    val skippedPayload = displayedSkippedIssues.joinToString("\n")

                    if (batchSummary.importedCount == 0) {
                        return Result.success(workDataOf(
                            KEY_RESULT_COUNT to 0,
                            KEY_RESULT_SOURCE_ID to 0L,
                            KEY_FILE_NAME to fileName,
                            KEY_IMPORTED_FILES_COUNT to 0,
                            KEY_SKIPPED_FILES_COUNT to batchSummary.skippedFiles.size,
                            KEY_SKIPPED_FILE_ISSUES to skippedPayload,
                            KEY_STAGE to if (skippedIssues.isEmpty()) {
                                "لم يتم الاستيراد لأن جميع أوراق الملفات المحددة مستبعدة."
                            } else {
                                "لم ينجح أي ملف قابل للاستيراد؛ تم تخطي ${skippedIssues.size} ملفاً معطوباً."
                            }
                        ))
                    }
                    Result.success(workDataOf(
                        KEY_RESULT_COUNT to totalInserted,
                        KEY_RESULT_SOURCE_ID to lastSourceId,
                        KEY_RESULT_VALID_COUNT to totalValid,
                        KEY_RESULT_INVALID_COUNT to totalInvalid,
                        KEY_RESULT_NAME_ONLY_COUNT to totalNameOnly,
                        KEY_FILE_NAME to fileName,
                        KEY_IMPORTED_FILES_COUNT to batchSummary.importedCount,
                        KEY_SKIPPED_FILES_COUNT to batchSummary.skippedFiles.size,
                        KEY_SKIPPED_FILE_ISSUES to skippedPayload
                    ))

                }
            }
        } catch (error: ImportInsufficientStorageException) {
            // Retain the private staged batches, source file and key handle. WorkManager retries
            // with backoff; once space is available, the next attempt resumes from the checkpoint.
            cleanupResources = false
            setProgress(
                workDataOf(
                    KEY_STAGE to (error.message ?: "المساحة غير كافية؛ المهمة بانتظار تحرير مساحة تخزين."),
                    KEY_IS_INDEXING to false,
                    KEY_ROW_PROGRESS_DONE to lastKnownRowProgressDone,
                    KEY_ROW_PROGRESS_TOTAL to lastKnownRowProgressTotal
                )
            )
            Result.retry()
        } catch (cancelled: CancellationException) {
            // The OS can stop foreground work for resource pressure or execution limits.
            // Keep staged input and the encrypted one-time secret so WorkManager can retry.
            // Explicit user cancellation is cleaned only after WorkManager confirms CANCELLED.
            cleanupResources = false
            throw cancelled
        } catch (error: Exception) {
            if (isStorageExhaustion(error)) {
                // SQLite may reach SQLITE_FULL between preflight checks (for example when
                // another app consumes storage). Preserve staged rows, source and key handle.
                cleanupResources = false
                setProgress(
                    workDataOf(
                        KEY_STAGE to "امتلأت مساحة التخزين أثناء الكتابة؛ حُفظت الدفعات السابقة وستُستأنف بعد تحرير مساحة.",
                        KEY_IS_INDEXING to false,
                        KEY_ROW_PROGRESS_DONE to lastKnownRowProgressDone,
                        KEY_ROW_PROGRESS_TOTAL to lastKnownRowProgressTotal
                    )
                )
                Result.retry()
            } else if (runAttemptCount < MAX_RETRIES) {
                cleanupResources = false
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR to (error.message ?: "فشل الاستيراد")))
            }
        } finally {
            if (cleanupResources) {
                if (sourceType == ImportSourceType.SQLITE_DB) {
                    runCatching { app.container.importEngine.discardSqliteImportCheckpoint(id.toString()) }.fold(onSuccess = {}, onFailure = {})
                    runCatching {
                        SqliteSourceFileStore(
                            applicationContext.contentResolver,
                            applicationContext.filesDir
                        ).delete(file)
                    }.fold(onSuccess = {}, onFailure = {})
                } else {
                    file.delete()
                    additionalCleanupFiles.forEach { source -> source.delete() }
                    // Also remove staged files excluded by the user; they are intentionally
                    // absent from additionalCleanupFiles but belong to this private batch dir.
                    file.parentFile?.deleteRecursively()
                }
                secretStore.delete(secretId)
                SqliteImportTaskJournal(applicationContext).delete(id.toString())
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo("جاري استيراد البيانات إلى القاعدة المشفرة...")

    private fun createForegroundInfo(contentText: String): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        applicationContext.getString(R.string.import_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    @Serializable
    data class SerializableSpreadsheetBatchManifest(
        val files: List<SerializableSpreadsheetSource>
    )

    @Serializable
    data class SerializableSpreadsheetSource(
        val order: Int, val fileName: String, val sourceType: String, val filePath: String,
        val ownerName: String = fileName.substringBeforeLast('.', fileName),
        val pathSegments: List<String> = emptyList(), val fileUriHash: String = "",
        val contentHash: String = "", val recordCount: Int = 0, val included: Boolean = true,
        val stagedFileHash: String = "", val sampleRows: List<List<String>> = emptyList()
    )

    @Serializable
    data class SerializableSheetMapping(
        val sheetOrTableName: String,
        val include: Boolean,
        val hasHeaderRow: Boolean,
        val nameColumnIndex: Int?,
        val phoneColumnIndices: List<Int>
    )

    @Serializable
    data class SerializableSqliteMapping(
        val joinMode: String,
        val namesTable: String,
        val nameColumn: String,
        val namesJoinKeyColumn: String? = null,
        val phonesTable: String? = null,
        val phoneColumns: List<String> = emptyList(),
        val phonesJoinKeyColumn: String? = null,
        val bridgeTable: String? = null,
        val bridgeToNamesColumn: String? = null,
        val bridgeToPhonesColumn: String? = null
    ) {
        fun toDomain(): SqliteMappingConfig = SqliteMappingConfig(
            joinMode = SqliteJoinMode.valueOf(joinMode),
            namesTable = namesTable,
            nameColumn = nameColumn,
            namesJoinKeyColumn = namesJoinKeyColumn,
            phonesTable = phonesTable,
            phoneColumns = phoneColumns,
            phonesJoinKeyColumn = phonesJoinKeyColumn,
            bridgeTable = bridgeTable,
            bridgeToNamesColumn = bridgeToNamesColumn,
            bridgeToPhonesColumn = bridgeToPhonesColumn
        )
    }

    companion object {
        internal fun selectIncludedSources(
            sources: List<SerializableSpreadsheetSource>
        ): List<SerializableSpreadsheetSource> = sources.filter { it.included }.sortedBy { it.order }

        /**
         * Resolves mappings for one staged file. Null/absent mappings are accepted only for
         * legacy tasks; an explicit mapping payload is authoritative, including all-false sets.
         */
        internal fun resolveSourceMappings(
            sheets: List<ParsedSheetTable>,
            mappings: List<SheetColumnMapping>,
            mappingsProvided: Boolean,
            sourcePrefix: String
        ): List<SheetColumnMapping> {
            if (!mappingsProvided) {
                return sheets.map { sheet ->
                    SheetColumnMapping(
                        sheetOrTableName = sheet.name,
                        include = true,
                        hasHeaderRow = sheet.hasHeaderRow,
                        nameColumnIndex = SheetContentClassifier.suggestedNameColumn(sheet),
                        phoneColumnIndices = SheetContentClassifier.suggestedPhoneColumns(sheet)
                    )
                }
            }
            return mappings.filter { mapping ->
                mapping.include && mapping.sheetOrTableName.startsWith(sourcePrefix)
            }
        }

        internal fun stagedFileMatchesFingerprint(expected: String, actual: String): Boolean =
            expected.isBlank() || expected.equals(actual, ignoreCase = true)

        /**
         * The worker is the final trust boundary: user mappings can include CONTACTS and
         * explicitly confirmed UNCERTAIN sheets, but never SMS or call-log sheets.
         */
        internal fun filterSafeSheetMappings(
            sheets: List<ParsedSheetTable>,
            mappings: List<SheetColumnMapping>,
            mappingsProvided: Boolean,
            fileName: String? = null
        ): List<SheetColumnMapping> {
            if (SheetContentClassifier.isSmsFileName(fileName.orEmpty())) return emptyList()
            val mappingsByName = mappings.associateBy { it.sheetOrTableName }
            return sheets.mapNotNull { sheet ->
                val mapping = mappingsByName[sheet.name] ?: if (!mappingsProvided) {
                    SheetColumnMapping(
                        sheetOrTableName = sheet.name,
                        include = true,
                        hasHeaderRow = sheet.hasHeaderRow,
                        nameColumnIndex = SheetContentClassifier.suggestedNameColumn(sheet),
                        phoneColumnIndices = SheetContentClassifier.suggestedPhoneColumns(sheet)
                    )
                } else null
                if (mapping == null || !mapping.include) return@mapNotNull null
                when (SheetContentClassifier.classify(sheet, fileName).type) {
                    SheetContentType.CONTACTS -> mapping
                    SheetContentType.UNCERTAIN -> mapping.takeIf { mappingsProvided }
                    SheetContentType.SMS, SheetContentType.CALL_LOG -> null
                }
            }
        }

        internal fun decodeSpreadsheetBatchManifest(encoded: String): SerializableSpreadsheetBatchManifest =
            Json.decodeFromString(encoded)

        internal fun encodeSpreadsheetBatchManifest(
            files: List<SerializableSpreadsheetSource>
        ): String = Json.encodeToString(SerializableSpreadsheetBatchManifest(files))

        /**
         * Keeps progress indeterminate when the user skips preview. A positive total is supplied
         * only by an explicitly requested preview; negative legacy/missing values mean unknown.
         */
        internal fun resolveExpectedTotalRows(suppliedTotalRows: Long): Long =
            suppliedTotalRows.takeIf { it >= 0L } ?: 0L

        /** True only for errors that indicate exhausted destination storage, not arbitrary SQL failures. */
        internal fun isStorageExhaustion(error: Throwable): Boolean {
            var current: Throwable? = error
            repeat(8) {
                val cause = current ?: return false
                if (cause is android.database.sqlite.SQLiteFullException) return true
                val message = cause.message?.lowercase(java.util.Locale.ROOT).orEmpty()
                if (listOf(
                    "database or disk is full",
                    "sqlite_full",
                    "no space left on device",
                    "enospc"
                ).any(message::contains)
                ) return true
                current = cause.cause
            }
            return false
        }

        const val CHANNEL_ID = "daleel_import_channel"
        const val NOTIFICATION_ID = 2001
        const val MAX_RETRIES = 2
        private const val PROGRESS_ROWS_INTERVAL = 500
        private const val PROGRESS_INTERVAL_MS = 350L
        const val TAG = "daleel_import"
        const val SQLITE_TAG = "daleel_sqlite_import"
        const val SQLITE_UNIQUE_WORK_NAME = "daleel_sqlite_import_singleton"
        const val SPREADSHEET_TAG = "daleel_spreadsheet_import"
        const val SPREADSHEET_UNIQUE_WORK_NAME = "daleel_spreadsheet_import_singleton"

        const val KEY_TEMP_FILE_PATH = "temp_file_path"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_URI_HASH = "uri_hash"
        const val KEY_CONTENT_HASH = "content_hash"
        const val KEY_SOURCE_TYPE = "source_type"
        const val KEY_DEFAULT_REGION = "default_region"
        const val KEY_MAPPINGS_JSON = "mappings_json"
        const val KEY_SQLITE_MAPPING_JSON = "sqlite_mapping_json"
        const val KEY_PASSPHRASE_SECRET_ID = "passphrase_secret_id"

        const val KEY_PROGRESS_DONE = "progress_done"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_ROW_PROGRESS_DONE = "row_progress_done"
        const val KEY_ROW_PROGRESS_TOTAL = "row_progress_total"
        const val KEY_EXPECTED_TOTAL_ROWS = "expected_total_rows"
        const val KEY_IS_INDEXING = "is_indexing"
        const val KEY_STAGE = "import_stage"
        const val KEY_RESULT_COUNT = "result_count"
        const val KEY_RESULT_SOURCE_ID = "result_source_id"
        const val KEY_RESULT_VALID_COUNT = "result_valid_count"
        const val KEY_RESULT_INVALID_COUNT = "result_invalid_count"
        const val KEY_RESULT_NAME_ONLY_COUNT = "result_name_only_count"
        const val KEY_IMPORTED_FILES_COUNT = "imported_files_count"
        const val KEY_SKIPPED_FILES_COUNT = "skipped_files_count"
        const val KEY_SKIPPED_FILE_ISSUES = "skipped_file_issues"
        const val KEY_ERROR = "error"

        fun encodeMappings(mappings: List<SheetColumnMapping>): String =
            Json.encodeToString(
                mappings.map {
                    SerializableSheetMapping(
                        it.sheetOrTableName,
                        it.include,
                        it.hasHeaderRow,
                        it.nameColumnIndex,
                        it.phoneColumnIndices
                    )
                }
            )

        fun encodeSqliteMapping(config: SqliteMappingConfig): String =
            Json.encodeToString(
                SerializableSqliteMapping(
                    joinMode = config.joinMode.name,
                    namesTable = config.namesTable,
                    nameColumn = config.nameColumn,
                    namesJoinKeyColumn = config.namesJoinKeyColumn,
                    phonesTable = config.phonesTable,
                    phoneColumns = config.phoneColumns,
                    phonesJoinKeyColumn = config.phonesJoinKeyColumn,
                    bridgeTable = config.bridgeTable,
                    bridgeToNamesColumn = config.bridgeToNamesColumn,
                    bridgeToPhonesColumn = config.bridgeToPhonesColumn
                )
            )

        fun decodeSqliteMapping(encoded: String): SqliteMappingConfig =
            Json.decodeFromString<SerializableSqliteMapping>(encoded).toDomain()
    }
}
