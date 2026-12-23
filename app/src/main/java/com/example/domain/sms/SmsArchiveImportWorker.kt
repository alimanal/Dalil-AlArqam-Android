package com.example.domain.sms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.R
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.dao.insertMessagesDeduplicated
import com.example.data.db.entity.SmsMessageEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * Durable, row-streaming XLSX archive importer. The WorkManager payload contains only a
 * compact journal key; the file path, mappings and source identity live in the private journal.
 */
class SmsArchiveImportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val journal = SmsArchiveImportTaskJournal(applicationContext)
        val task = journal.get(taskId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "بيانات مهمة أرشيف الرسائل غير موجودة."))
        val sourceFile = File(task.stagedFilePath)
        if (!sourceFile.isFile) {
            journal.delete(taskId)
            return Result.failure(workDataOf(KEY_ERROR to "ملف Excel المؤقت غير موجود."))
        }
        val app = applicationContext as? DaleelApplication
            ?: run {
                sourceFile.delete()
                journal.delete(taskId)
                return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق."))
            }
        val dao = app.container.databaseManager.getDatabase().smsArchiveDao()

        var sourceFileId = task.sourceFileId
        var persistenceFailure: Throwable? = null
        suspend fun <T> withPersistenceFailure(block: suspend () -> T): T {
            return try {
                block()
            } catch (error: Exception) {
                persistenceFailure = error
                throw error
            }
        }
        try {
            setForeground(getForegroundInfo())
            // Recheck content identity at the durable worker boundary; the ViewModel precheck
            // is a UX optimization, not the final protection against duplicate source imports.
            if (sourceFileId == null &&
                withPersistenceFailure { dao.findCompletedFileByHash(task.archiveId, task.contentHash) } != null
            ) {
                sourceFile.delete()
                journal.delete(taskId)
                return Result.success(
                    workDataOf(
                        KEY_FILE_NAME to task.fileName,
                        KEY_DUPLICATE_SOURCE to true,
                        KEY_IMPORTED_ROWS to 0L,
                        KEY_TOTAL_ROWS to 0L
                    )
                )
            }
            val resolvedSourceFileId = sourceFileId ?: withPersistenceFailure {
                dao.insertArchiveFile(
                SmsArchiveFileEntity(
                    archiveId = task.archiveId,
                    fileName = task.fileName,
                    contentHash = task.contentHash,
                    importedAt = System.currentTimeMillis(),
                    status = "IMPORTING"
                )
                )
            }.also {
                sourceFileId = it
                journal.save(task.copy(sourceFileId = it))
            }

            if (task.sourceFileId != null) {
                withPersistenceFailure {
                    dao.updateFileStats(
                    fileId = resolvedSourceFileId,
                    totalRows = 0,
                    importedRows = withPersistenceFailure { dao.countMessagesForSourceFile(resolvedSourceFileId) },
                    excludedRows = 0,
                    invalidRows = 0,
                    reviewRows = 0,
                    status = "IMPORTING"
                    )
                }
            }

            val mappings = Json.decodeFromString<List<SmsSheetImportMapping>>(task.mappingsJson)
                .associateBy { it.sheetName }
            require(mappings.isNotEmpty()) { "لم يتم تعيين أعمدة رسائل لأي ورقة." }

            var totalRows = 0L
            var excludedRows = 0L
            var invalidRows = 0L
            var reviewRows = 0L
            var batch = ArrayList<SmsMessageEntity>(BATCH_SIZE)
            val importedAt = System.currentTimeMillis()

            val openedReader = try {
                SmsStreamingReaderFactory.open(sourceFile, applicationContext.cacheDir)
            } catch (error: IllegalArgumentException) {
                // Signature, extension and package validation belongs to this source boundary.
                // Mapping/Room IllegalArgumentException elsewhere must never skip a valid file.
                throw IOException(error.message ?: "بنية ملف SMS غير صالحة.", error)
            }
            openedReader.use { reader ->
                val sheets = try {
                    reader.sheets()
                } catch (error: IllegalArgumentException) {
                    throw IOException(error.message ?: "تعذر قراءة بنية أوراق ملف SMS.", error)
                }
                val selectedSheets = sheets.filter { it.name in mappings.keys }
                require(selectedSheets.isNotEmpty()) { "لم يتم اختيار أي ورقة لها تعيين أعمدة." }
                for (sheet in selectedSheets) {
                    val mapping = mappings.getValue(sheet.name)
                    try {
                        reader.forEachRow(sheet) { row ->
                            if ((mapping.hasHeaderRow && row.rowNumber <= mapping.headerRowNumber) || SmsColumnDetector.isRepeatedHeaderRow(row.cells)) {
                                true
                            } else {
                                totalRows++
                                val result = SmsImportPipeline.mapRow(
                                    row = row,
                                    mapping = mapping.toDomain(),
                                    archiveId = task.archiveId,
                                    sourceFileId = resolvedSourceFileId,
                                    importedAt = importedAt,
                                    filterSettings = SmsImportFilter.Settings(
                                        allowedSenders = task.allowedSenders.toSet(),
                                        allowedPhrases = task.allowedPhrases.toSet(),
                                        excludeKnownCarriers = task.excludeKnownCarriers,
                                        excludeAdvertisements = task.excludeAdvertisements,
                                        excludeMissedCallNotifications = task.excludeMissedCallNotifications
                                    )
                                )
                                when {
                                    result.excluded -> excludedRows++
                                    result.message != null -> {
                                        if (result.needsReview) reviewRows++
                                        batch.add(result.message)
                                        if (batch.size >= BATCH_SIZE) {
                                            withPersistenceFailure { dao.insertMessagesDeduplicated(batch) }
                                            batch = ArrayList(BATCH_SIZE)
                                            setProgress(
                                                workDataOf(
                                                    KEY_TOTAL_ROWS to totalRows,
                                                    KEY_EXCLUDED_ROWS to excludedRows,
                                                    KEY_INVALID_ROWS to invalidRows,
                                                    KEY_REVIEW_ROWS to reviewRows,
                                                    KEY_STAGE to "جاري حفظ رسائل Excel..."
                                                )
                                            )
                                        }
                                    }
                                    else -> invalidRows++
                                }
                                if (totalRows == 1L || totalRows % PROGRESS_INTERVAL == 0L) {
                                    setProgress(
                                        workDataOf(
                                            KEY_TOTAL_ROWS to totalRows,
                                            KEY_EXCLUDED_ROWS to excludedRows,
                                            KEY_INVALID_ROWS to invalidRows,
                                            KEY_REVIEW_ROWS to reviewRows,
                                            KEY_STAGE to "قراءة ورقة ${sheet.name} — تمت معالجة $totalRows صفاً"
                                        )
                                    )
                                }
                                true
                            }
                        }
    
                    } catch (error: IllegalArgumentException) {
                        if (error === persistenceFailure) throw error
                        throw IOException(error.message ?: "بنية صفوف ملف SMS غير صالحة.", error)
                    }
                    if (batch.isNotEmpty()) {
                        withPersistenceFailure { dao.insertMessagesDeduplicated(batch) }
                        batch = ArrayList(BATCH_SIZE)
                    }
                    val savedCount = withPersistenceFailure { dao.countMessagesForSourceFile(resolvedSourceFileId) }
                    withPersistenceFailure {
                        dao.updateFileStats(
                        fileId = resolvedSourceFileId,
                        totalRows = totalRows,
                        importedRows = savedCount,
                        excludedRows = excludedRows,
                        invalidRows = invalidRows,
                        reviewRows = reviewRows,
                        status = "IMPORTING"
                        )
                    }
                    setProgress(
                        workDataOf(
                            KEY_TOTAL_ROWS to totalRows,
                            KEY_IMPORTED_ROWS to savedCount,
                            KEY_EXCLUDED_ROWS to excludedRows,
                            KEY_INVALID_ROWS to invalidRows,
                            KEY_REVIEW_ROWS to reviewRows,
                            KEY_STAGE to "اكتملت ورقة ${sheet.name}"
                        )
                    )
                }
            }

            val savedCount = withPersistenceFailure { dao.countMessagesForSourceFile(resolvedSourceFileId) }
            withPersistenceFailure {
                dao.updateFileStats(
                fileId = resolvedSourceFileId,
                totalRows = totalRows,
                importedRows = savedCount,
                excludedRows = excludedRows,
                invalidRows = invalidRows,
                reviewRows = reviewRows,
                status = "COMPLETED"
                )
            }
            withPersistenceFailure { dao.touchArchive(task.archiveId, System.currentTimeMillis()) }
            sourceFile.delete()
            journal.delete(taskId)
            return Result.success(
                workDataOf(
                    KEY_IMPORTED_ROWS to savedCount,
                    KEY_TOTAL_ROWS to totalRows,
                    KEY_EXCLUDED_ROWS to excludedRows,
                    KEY_INVALID_ROWS to invalidRows,
                    KEY_REVIEW_ROWS to reviewRows,
                    KEY_FILE_NAME to task.fileName
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error !== persistenceFailure && SmsArchiveImportFailurePolicy.isPermanentReadFailure(error)) {
                sourceFileId?.let { failedFileId ->
                    runCatching {
                        dao.deleteMessagesForSourceFile(failedFileId)
                        dao.updateFileStats(failedFileId, 0, 0, 0, 0, 0, "FAILED")
                    }.fold(onSuccess = {}, onFailure = {})
                }
                sourceFile.delete()
                journal.delete(taskId)
                return Result.failure(workDataOf(KEY_ERROR to (error.message ?: "ملف Excel تالف أو محمي ولا يمكن قراءته."), KEY_SKIP_FILE to true))
            }
            if (runAttemptCount < MAX_RETRIES) {
                sourceFileId?.let { retryFileId ->
                    runCatching {
                        dao.updateFileStats(
                            fileId = retryFileId,
                            totalRows = 0,
                            importedRows = dao.countMessagesForSourceFile(retryFileId),
                            excludedRows = 0,
                            invalidRows = 0,
                            reviewRows = 0,
                            status = "RETRYING"
                        )
                    }.fold(onSuccess = {}, onFailure = {})
                }
                return Result.retry()
            } else {
                sourceFileId?.let { failedFileId ->
                    runCatching {
                        dao.deleteMessagesForSourceFile(failedFileId)
                        dao.updateFileStats(failedFileId, 0, 0, 0, 0, 0, "FAILED")
                    }.fold(onSuccess = {}, onFailure = {})
                }
                sourceFile.delete()
                journal.delete(taskId)
                return Result.failure(workDataOf(KEY_ERROR to (error.message ?: "فشل استيراد أرشيف الرسائل.")))
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID) == null
        ) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "استيراد أرشيف الرسائل", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText("جاري استيراد أرشيف رسائل SMS...")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }


    companion object {
        const val KEY_TASK_ID = "sms_archive_task_id"
        const val KEY_ERROR = "sms_archive_error"
        const val KEY_SKIP_FILE = "sms_skip_corrupt_file"
        const val KEY_STAGE = "sms_archive_stage"
        const val KEY_TOTAL_ROWS = "sms_archive_total_rows"
        const val KEY_IMPORTED_ROWS = "sms_archive_imported_rows"
        const val KEY_EXCLUDED_ROWS = "sms_archive_excluded_rows"
        const val KEY_INVALID_ROWS = "sms_archive_invalid_rows"
        const val KEY_REVIEW_ROWS = "sms_archive_review_rows"
        const val KEY_FILE_NAME = "sms_archive_file_name"
        const val KEY_DUPLICATE_SOURCE = "sms_archive_duplicate_source"
        private const val CHANNEL_ID = "sms_archive_import"
        private const val NOTIFICATION_ID = 4207
        private const val BATCH_SIZE = 40
        private const val PROGRESS_INTERVAL = 25L
        private const val MAX_RETRIES = 4
    }
}
