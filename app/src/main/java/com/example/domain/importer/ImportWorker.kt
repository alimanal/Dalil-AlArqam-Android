package com.example.domain.importer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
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
        val file = File(tempFilePath)
        val sourceType = runCatching { ImportSourceType.valueOf(sourceTypeName) }.getOrNull()
            ?: return Result.failure(workDataOf(KEY_ERROR to "نوع ملف غير مدعوم"))
        val app = applicationContext as? DaleelApplication
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق"))
        val secretId = inputData.getString(KEY_PASSPHRASE_SECRET_ID)
        val secretStore = SqliteImportSecretStore(applicationContext)

        if (!file.isFile) {
            if (sourceType == ImportSourceType.SQLITE_DB) {
                runCatching { app.container.importEngine.discardSqliteImportCheckpoint(id.toString()) }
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
                    val configJson = inputData.getString(KEY_SQLITE_MAPPING_JSON)
                        ?: throw IllegalArgumentException("إعدادات ربط جداول SQLite غير موجودة")
                    val config = decodeSqliteMapping(configJson)
                    val passphrase = secretId?.let(secretStore::read)
                    val tables = SqliteDbImporter.inspectDatabase(file, passphrase)
                    currentCoroutineContext().ensureActive()
                    val contentHash = inputData.getString(KEY_CONTENT_HASH).orEmpty()
                    require(contentHash.isNotBlank()) { "بصمة قاعدة المصدر غير موجودة" }
                    val suppliedTotalRows = inputData.getLong(KEY_EXPECTED_TOTAL_ROWS, -1L)
                    // Unknown totals stay unknown: never scan the full source just to calculate
                    // a percentage before the actual bounded-batch import begins.
                    val expectedTotalRows = resolveExpectedTotalRows(suppliedTotalRows)

                    var lastRowsDone = 0L
                    var lastProgressDone = 0
                    var lastProgressTotal = 0
                    var lastStage = "جاري قراءة قاعدة البيانات..."
                    var indexingInProgress = false
                    fun progressData(): Data = Data.Builder()
                        .putInt(KEY_PROGRESS_DONE, lastProgressDone)
                        .putInt(KEY_PROGRESS_TOTAL, lastProgressTotal)
                        .putLong(KEY_ROW_PROGRESS_DONE, lastRowsDone)
                        .putLong(KEY_ROW_PROGRESS_TOTAL, expectedTotalRows)
                        .putString(KEY_STAGE, lastStage)
                        .putBoolean(KEY_IS_INDEXING, indexingInProgress)
                        .build()

                    val result = app.container.importEngine.commitStreamingSqliteImport(
                        fileName = fileName,
                        fileUriHash = uriHash,
                        contentHash = contentHash,
                        sourceFile = file,
                        tables = tables,
                        config = config,
                        passphrase = passphrase,
                        expectedTotal = 0,
                        expectedTotalRows = expectedTotalRows,
                        defaultRegion = defaultRegion,
                        cancelFlag = AtomicBoolean(false),
                        onProgress = { done, total ->
                            lastProgressDone = done
                            lastProgressTotal = total
                            setProgressAsync(progressData())
                        },
                        onRowProgress = { done, total ->
                            lastKnownRowProgressDone = done
                            lastKnownRowProgressTotal = total
                            lastRowsDone = done
                            if (total > 0L) lastProgressTotal = total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                            setProgressAsync(progressData())
                        },
                        onStage = { stage ->
                            lastStage = stage
                            indexingInProgress = stage.contains("فهارس البحث") || stage.contains("الفهرس النصي")
                            if (indexingInProgress) lastRowsDone = expectedTotalRows
                            setProgressAsync(progressData())
                        },
                        importTaskId = id.toString()
                    )
                    Result.success(
                        workDataOf(
                            KEY_RESULT_COUNT to result.insertedCount,
                            KEY_RESULT_SOURCE_ID to result.sourceId,
                            KEY_RESULT_VALID_COUNT to result.validPhonesCount,
                            KEY_RESULT_INVALID_COUNT to result.invalidPhonesCount,
                            KEY_RESULT_NAME_ONLY_COUNT to result.nameOnlyCount,
                            KEY_FILE_NAME to result.fileName
                        )
                    )
                }

                else -> {
                    val sheets = if (sourceType == ImportSourceType.BATCH) {
                        val manifest = decodeSpreadsheetBatchManifest(file.readText(Charsets.UTF_8))
                        val manifestRoot = file.parentFile.canonicalFile
                        val orderedSources = manifest.files.sortedBy { it.order }
                        require(orderedSources.isNotEmpty()) { "بيان مجموعة الاستيراد فارغ." }
                        val stagedSources = orderedSources.map { source ->
                            val sourceFile = File(source.filePath).canonicalFile
                            require(sourceFile.parentFile == manifestRoot) {
                                "مسار ملف داخل بيان الاستيراد خارج مجلد المهمة."
                            }
                            additionalCleanupFiles.add(sourceFile)
                            source to sourceFile
                        }
                        stagedSources.forEach { (source, sourceFile) ->
                            require(sourceFile.isFile) { "ملف مصدر مفقود من مجموعة الاستيراد: ${source.fileName}" }
                        }
                        stagedSources.flatMap { (source, sourceFile) ->
                            val parsed = SpreadsheetImporter.parseFile(
                                sourceFile,
                                ImportSourceType.valueOf(source.sourceType)
                            )
                            parsed.map { sheet ->
                                sheet.copy(
                                    name = "${source.order} • ${source.fileName} • ${sheet.name}"
                                )
                            }
                        }
                    } else {
                        SpreadsheetImporter.parseFile(file, sourceType).map { sheet ->
                            sheet.copy(name = "1 • $fileName • ${sheet.name}")
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    require(sheets.isNotEmpty()) { "لم يتم العثور على أوراق أو صفوف صالحة في الملفات المحددة." }
                    val mappings = if (!mappingsJson.isNullOrBlank()) {
                        Json.decodeFromString<List<SerializableSheetMapping>>(mappingsJson).map {
                            SheetColumnMapping(
                                sheetOrTableName = it.sheetOrTableName,
                                include = it.include,
                                hasHeaderRow = it.hasHeaderRow,
                                nameColumnIndex = it.nameColumnIndex,
                                phoneColumnIndices = it.phoneColumnIndices
                            )
                        }
                    } else {
                        sheets.map {
                            SheetColumnMapping(
                                sheetOrTableName = it.name,
                                include = true,
                                hasHeaderRow = it.hasHeaderRow,
                                nameColumnIndex = it.detectedNameColumn,
                                phoneColumnIndices = it.detectedPhoneColumns
                            )
                        }
                    }

                    val candidates = app.container.importEngine.extractCandidatesFromSheets(sheets, mappings)
                    currentCoroutineContext().ensureActive()
                    val (_, entities) = app.container.importEngine.buildPreview(
                        fileName = fileName,
                        fileUriHash = uriHash,
                        sourceType = sourceType,
                        sheetOrTableCount = mappings.count { it.include },
                        candidates = candidates,
                        defaultRegion = defaultRegion
                    )

                    currentCoroutineContext().ensureActive()
                    val contentHash = inputData.getString(KEY_CONTENT_HASH)
                        ?.takeIf { it.isNotBlank() }
                        ?: ImportEngine.sha256(file)
                    val result = app.container.importEngine.commitImportTransaction(
                        fileName = fileName,
                        fileUriHash = uriHash,
                        contentHash = contentHash,
                        sourceType = sourceType,
                        sheetOrTableCount = mappings.count { it.include },
                        preparedEntries = entities,
                        onProgress = { done, total ->
                            setProgressAsync(
                                workDataOf(
                                    KEY_PROGRESS_DONE to done,
                                    KEY_PROGRESS_TOTAL to total,
                                    KEY_STAGE to "جاري حفظ السجلات: $done من $total"
                                )
                            )
                        }
                    )
                    Result.success(
                        workDataOf(
                            KEY_RESULT_COUNT to result.insertedCount,
                            KEY_RESULT_SOURCE_ID to result.sourceId,
                            KEY_RESULT_VALID_COUNT to result.validPhonesCount,
                            KEY_RESULT_INVALID_COUNT to result.invalidPhonesCount,
                            KEY_RESULT_NAME_ONLY_COUNT to result.nameOnlyCount,
                            KEY_FILE_NAME to result.fileName
                        )
                    )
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
                    runCatching { app.container.importEngine.discardSqliteImportCheckpoint(id.toString()) }
                    runCatching {
                        SqliteSourceFileStore(
                            applicationContext.contentResolver,
                            applicationContext.filesDir
                        ).delete(file)
                    }
                } else {
                    file.delete()
                    additionalCleanupFiles.forEach { source -> source.delete() }
                    file.parentFile?.delete()
                }
                secretStore.delete(secretId)
                SqliteImportTaskJournal(applicationContext).delete(id.toString())
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText("جاري استيراد البيانات إلى القاعدة المشفرة...")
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
        val order: Int,
        val fileName: String,
        val sourceType: String,
        val filePath: String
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
