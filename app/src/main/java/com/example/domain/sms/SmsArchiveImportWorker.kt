package com.example.domain.sms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.R
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.dao.insertMessagesDeduplicatedFast
import com.example.data.db.dao.SmsArchiveDuplicateIndex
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
        val journal = SmsArchiveImportTaskJournal(applicationContext)
        val batchId = inputData.getString(KEY_BATCH_ID)
        return if (batchId != null) {
            processBatch(batchId, journal)
        } else {
            val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
            processTask(taskId, journal, mutableMapOf()).result
        }
    }

    /**
     * One durable WorkManager request owns the whole staged queue. Each completed task is
     * checkpointed in the manifest before its task record is deleted; stopped workers resume
     * from that manifest without consulting a ViewModel.
     */
    private suspend fun processBatch(
        batchId: String,
        journal: SmsArchiveImportTaskJournal
    ): Result {
        var manifest = journal.getBatchManifest(batchId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "سجل دفعة استيراد SMS غير موجود."))

        // Recover the crash window after the manifest commit and before task-file cleanup.
        manifest.completedTaskIds.forEach { completedTaskId ->
            journal.get(completedTaskId)?.let { completedTask ->
                File(completedTask.stagedFilePath).delete()
                journal.delete(completedTaskId)
            }
        }
        manifest = journal.getBatchManifest(batchId) ?: manifest
        val batchCount = manifest.taskIds.size

        if (manifest.isComplete) return batchSuccessResult(manifest)

        val duplicateIndexes = mutableMapOf<Long, SmsArchiveDuplicateIndex>()
        val pendingTaskIds = manifest.taskIds.filterNot { it in manifest.completedTaskIds }
        for (taskId in pendingTaskIds) {
            val task = journal.get(taskId)
                ?: return Result.failure(
                    workDataOf(KEY_ERROR to "تعذر استعادة ملف من دفعة SMS: $taskId")
                )
            val position = task.batchIndex.coerceAtLeast(1)
            val fileLabel = taskDisplayLabel(task, batchCount)
            val stage = "جارٍ تجهيز $fileLabel"
            setProgress(
                workDataOf(
                    KEY_BATCH_INDEX to position,
                    KEY_BATCH_COUNT to batchCount,
                    KEY_TOTAL_ROWS to manifest.totalRows,
                    KEY_IMPORTED_ROWS to manifest.importedRows,
                    KEY_STAGE to stage
                )
            )
            setForeground(createForegroundInfo("جارٍ استيراد $fileLabel"))

            val taskOutcome = processTask(task.taskId, journal, duplicateIndexes)
            val output = taskOutcome.outputData ?: return taskOutcome.result
            val skipped = output.getBoolean(KEY_SKIP_FILE, false)
            val duplicate = output.getBoolean(KEY_DUPLICATE_SOURCE, false)
            val taskResult = SmsArchiveImportTaskResult(
                importedFiles = if (!skipped && !duplicate) 1 else 0,
                skippedFiles = if (skipped) 1 else 0,
                duplicateFiles = if (duplicate) 1 else 0,
                importedRows = output.getLong(KEY_IMPORTED_ROWS, 0L),
                duplicateRows = output.getLong(KEY_DUPLICATE_ROWS, 0L),
                totalRows = output.getLong(KEY_TOTAL_ROWS, 0L),
                excludedRows = output.getLong(KEY_EXCLUDED_ROWS, 0L),
                invalidRows = output.getLong(KEY_INVALID_ROWS, 0L),
                reviewRows = output.getLong(KEY_REVIEW_ROWS, 0L),
                skippedIssue = output.getString(KEY_ERROR)?.takeIf { skipped },
                lastFileName = output.getString(KEY_FILE_NAME) ?: task.fileName
            )

            // Commit the cumulative counters before deleting any per-task recovery data.
            // A process death after this write is recovered from completedTaskIds and the
            // manifest's saved counters, without importing or counting this source twice.
            manifest = journal.recordTaskCompletion(batchId, taskId, taskResult)
            File(task.stagedFilePath).delete()
            journal.delete(taskId)

            setProgress(
                workDataOf(
                    KEY_BATCH_INDEX to position,
                    KEY_BATCH_COUNT to batchCount,
                    KEY_TOTAL_ROWS to manifest.totalRows,
                    KEY_IMPORTED_ROWS to manifest.importedRows,
                    KEY_DUPLICATE_ROWS to manifest.duplicateRows,
                    KEY_STAGE to "اكتمل $fileLabel • تمت معالجة ${manifest.totalRows} صفاً"
                )
            )
        }

        manifest = journal.getBatchManifest(batchId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر استعادة ملخص دفعة SMS."))
        if (!manifest.isComplete) {
            return Result.failure(workDataOf(KEY_ERROR to "توقفت دفعة SMS قبل اكتمال جميع ملفاتها."))
        }
        return batchSuccessResult(manifest)
    }

    private fun batchSuccessResult(manifest: SmsArchiveImportBatchManifest): Result {
        val displayedIssues = manifest.skippedIssues
            .take(12)
            .map { it.take(120) }
            .toMutableList()
        if (manifest.skippedIssues.size > displayedIssues.size) {
            displayedIssues += "وتوجد ${manifest.skippedIssues.size - displayedIssues.size} ملفات أخرى متخطاة."
        }
        return Result.success(
            workDataOf(
                KEY_BATCH_ID to manifest.batchId,
                KEY_IMPORTED_FILES_COUNT to manifest.importedFiles,
                KEY_SKIPPED_FILES_COUNT to manifest.skippedFiles,
                KEY_DUPLICATE_FILES_COUNT to manifest.duplicateFiles,
                KEY_SKIPPED_FILE_ISSUES to displayedIssues.joinToString("\n"),
                KEY_IMPORTED_ROWS to manifest.importedRows,
                KEY_DUPLICATE_ROWS to manifest.duplicateRows,
                KEY_TOTAL_ROWS to manifest.totalRows,
                KEY_EXCLUDED_ROWS to manifest.excludedRows,
                KEY_INVALID_ROWS to manifest.invalidRows,
                KEY_REVIEW_ROWS to manifest.reviewRows,
                KEY_FILE_NAME to manifest.lastFileName,
                KEY_BATCH_INDEX to manifest.taskIds.size,
                KEY_BATCH_COUNT to manifest.taskIds.size
            )
        )
    }

    private fun taskDisplayLabel(
        task: SmsArchiveImportTask,
        defaultBatchCount: Int = task.batchCount
    ): String {
        if (task.batchId == null) return task.fileName
        val folderLabel = if (task.batchFolderNumber != null && task.batchFolderCount != null) {
            "مجلد ${task.batchFolderNumber} من ${task.batchFolderCount}"
        } else null
        val fileLabel = "ملف ${task.batchIndex} من ${task.batchCount.takeIf { it > 0 } ?: defaultBatchCount}"
        return (listOfNotNull(folderLabel, fileLabel) + task.fileName).joinToString(" • ")
    }

    private data class TaskOutcome(
        val result: Result,
        val outputData: Data? = null
    )

    private suspend fun processTask(
        taskId: String,
        journal: SmsArchiveImportTaskJournal,
        duplicateIndexes: MutableMap<Long, SmsArchiveDuplicateIndex>
    ): TaskOutcome {
        // Count every actual execution of this file, including WorkManager restarts after
        // OS stops. The persisted count is task-local; the shared Worker counter is not used.
        val task = journal.incrementAttemptCount(taskId)
            ?: return TaskOutcome(Result.failure(workDataOf(KEY_ERROR to "بيانات مهمة أرشيف الرسائل غير موجودة.")))
        val sourceFile = File(task.stagedFilePath)
        val app = applicationContext as? DaleelApplication
            ?: return TaskOutcome(Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق.")))
        val database = app.container.databaseManager.getDatabase()
        val dao = database.smsArchiveDao()
        if (!sourceFile.isFile) {
            task.sourceFileId?.let { missingSourceId ->
                runCatching {
                    dao.deleteMessagesForSourceFile(missingSourceId)
                    dao.updateFileStats(missingSourceId, 0, 0, 0, 0, 0, "FAILED")
                }.fold(onSuccess = {}, onFailure = {})
            }
            val output = workDataOf(
                KEY_ERROR to "ملف Excel المؤقت غير موجود.",
                KEY_SKIP_FILE to true,
                KEY_FILE_NAME to task.fileName,
                KEY_IMPORTED_ROWS to 0L,
                KEY_TOTAL_ROWS to 0L
            )
            if (task.batchId == null) journal.delete(taskId)
            return TaskOutcome(Result.success(output), output)
        }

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
            val taskLabel = taskDisplayLabel(task)
            setForeground(createForegroundInfo("جارٍ استيراد $taskLabel"))
            // Recheck content identity at the durable worker boundary; the ViewModel precheck
            // is a UX optimization, not the final protection against duplicate source imports.
            if (sourceFileId == null &&
                withPersistenceFailure { dao.findCompletedFileByHash(task.archiveId, task.contentHash) } != null
            ) {
                if (task.batchId == null) {
                    sourceFile.delete()
                    journal.delete(taskId)
                }
                val output = workDataOf(
                    KEY_FILE_NAME to task.fileName,
                    KEY_DUPLICATE_SOURCE to true,
                    KEY_IMPORTED_ROWS to 0L,
                    KEY_TOTAL_ROWS to 0L
                )
                return TaskOutcome(Result.success(output), output)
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
            val archiveOwnerPhone = withPersistenceFailure { dao.getArchive(task.archiveId)?.ownerPhone }
            var duplicateIndex = duplicateIndexes[task.archiveId]
            if (duplicateIndex == null) {
                val existingKeys = withPersistenceFailure { dao.loadArchiveDuplicateKeys(task.archiveId) }
                duplicateIndex = SmsArchiveDuplicateIndex(task.archiveId, archiveOwnerPhone, existingKeys)
                duplicateIndexes[task.archiveId] = duplicateIndex
            }

            var totalRows = 0L
            var excludedRows = 0L
            var invalidRows = 0L
            var reviewRows = 0L
            var duplicateRows = 0L
            var batch = ArrayList<SmsMessageEntity>(BATCH_SIZE)
            val importedAt = System.currentTimeMillis()
            var lastProgressRows = 0L
            var lastProgressAtMs = SystemClock.elapsedRealtime()
            var lastForegroundAtMs = lastProgressAtMs

            suspend fun publishRowProgress(stage: String) {
                val visibleStage = if (task.batchId != null) {
                    "${taskDisplayLabel(task)} • $stage"
                } else stage
                val progressData = if (task.batchId != null) {
                    workDataOf(
                        KEY_BATCH_INDEX to task.batchIndex,
                        KEY_BATCH_COUNT to task.batchCount,
                        KEY_TOTAL_ROWS to totalRows,
                        KEY_EXCLUDED_ROWS to excludedRows,
                        KEY_INVALID_ROWS to invalidRows,
                        KEY_REVIEW_ROWS to reviewRows,
                        KEY_DUPLICATE_ROWS to duplicateRows,
                        KEY_STAGE to visibleStage
                    )
                } else {
                    workDataOf(
                        KEY_TOTAL_ROWS to totalRows,
                        KEY_EXCLUDED_ROWS to excludedRows,
                        KEY_INVALID_ROWS to invalidRows,
                        KEY_REVIEW_ROWS to reviewRows,
                        KEY_DUPLICATE_ROWS to duplicateRows,
                        KEY_STAGE to visibleStage
                    )
                }
                setProgress(progressData)
                val progressTimeMs = SystemClock.elapsedRealtime()
                if (progressTimeMs - lastForegroundAtMs >= FOREGROUND_UPDATE_INTERVAL_MS) {
                    setForeground(createForegroundInfo(visibleStage))
                    lastForegroundAtMs = progressTimeMs
                }
                lastProgressRows = totalRows
                lastProgressAtMs = progressTimeMs
            }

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
                                            val batchResult = withPersistenceFailure {
                                                dao.insertMessagesDeduplicatedFast(database, batch, archiveOwnerPhone, duplicateIndex)
                                            }
                                            duplicateRows += batchResult.duplicateInBatch +
                                                batchResult.duplicateInArchive +
                                                batchResult.ignoredSourceRowConflicts
                                            batch = ArrayList(BATCH_SIZE)
                                        }
                                    }
                                    else -> invalidRows++
                                }
                                val nowMs = SystemClock.elapsedRealtime()
                                if (
                                    totalRows == 1L ||
                                    totalRows - lastProgressRows >= PROGRESS_INTERVAL ||
                                    nowMs - lastProgressAtMs >= PROGRESS_INTERVAL_MS
                                ) {
                                    publishRowProgress("قراءة ورقة ${sheet.name} — تمت معالجة $totalRows صفاً")
                                }
                                true
                            }
                        }
    
                    } catch (error: IllegalArgumentException) {
                        if (error === persistenceFailure) throw error
                        throw IOException(error.message ?: "بنية صفوف ملف SMS غير صالحة.", error)
                    }
                    if (batch.isNotEmpty()) {
                        val batchResult = withPersistenceFailure {
                            dao.insertMessagesDeduplicatedFast(database, batch, archiveOwnerPhone)
                        }
                        duplicateRows += batchResult.duplicateInBatch +
                            batchResult.duplicateInArchive +
                            batchResult.ignoredSourceRowConflicts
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
                    publishRowProgress("اكتملت ورقة ${sheet.name} • تم حفظ $savedCount رسالة")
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
            if (task.batchId == null) {
                sourceFile.delete()
                journal.delete(taskId)
            }
            val output = workDataOf(
                KEY_IMPORTED_ROWS to savedCount,
                KEY_DUPLICATE_ROWS to duplicateRows,
                KEY_TOTAL_ROWS to totalRows,
                KEY_EXCLUDED_ROWS to excludedRows,
                KEY_INVALID_ROWS to invalidRows,
                KEY_REVIEW_ROWS to reviewRows,
                KEY_FILE_NAME to task.fileName
            )
            return TaskOutcome(Result.success(output), output)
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
                if (task.batchId == null) {
                    sourceFile.delete()
                    journal.delete(taskId)
                }
                val output = workDataOf(
                    KEY_ERROR to (error.message ?: "ملف Excel تالف أو محمي ولا يمكن قراءته."),
                    KEY_SKIP_FILE to true,
                    KEY_FILE_NAME to task.fileName,
                    KEY_IMPORTED_ROWS to 0L,
                    KEY_TOTAL_ROWS to 0L
                )
                return TaskOutcome(Result.success(output), output)
            }
            if (task.attemptCount <= MAX_RETRIES) {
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
                // The current attempt was already recorded atomically at task entry.
                return TaskOutcome(Result.retry())
            } else {
                sourceFileId?.let { failedFileId ->
                    runCatching {
                        dao.deleteMessagesForSourceFile(failedFileId)
                        dao.updateFileStats(failedFileId, 0, 0, 0, 0, 0, "FAILED")
                    }.fold(onSuccess = {}, onFailure = {})
                }
                val output = workDataOf(
                    KEY_ERROR to (error.message ?: "فشل استيراد أرشيف الرسائل بعد استنفاد محاولاته."),
                    KEY_SKIP_FILE to true,
                    KEY_FILE_NAME to task.fileName,
                    KEY_IMPORTED_ROWS to 0L,
                    KEY_TOTAL_ROWS to 0L
                )
                if (task.batchId == null) {
                    sourceFile.delete()
                    journal.delete(taskId)
                }
                // Exhausted tasks are checkpointed as failed/skipped; later files still run.
                return TaskOutcome(Result.success(output), output)
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo("جاري استيراد أرشيف رسائل SMS...")

    private fun createForegroundInfo(contentText: String): ForegroundInfo {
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
            .setContentText(contentText)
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
        const val KEY_BATCH_ID = "sms_archive_batch_id"
        const val KEY_BATCH_INDEX = "sms_archive_batch_index"
        const val KEY_BATCH_COUNT = "sms_archive_batch_count"
        const val KEY_IMPORTED_FILES_COUNT = "sms_archive_imported_files_count"
        const val KEY_SKIPPED_FILES_COUNT = "sms_archive_skipped_files_count"
        const val KEY_DUPLICATE_FILES_COUNT = "sms_archive_duplicate_files_count"
        const val KEY_SKIPPED_FILE_ISSUES = "sms_archive_skipped_file_issues"
        const val TAG = "sms_archive_import"
        const val KEY_ERROR = "sms_archive_error"
        const val KEY_SKIP_FILE = "sms_skip_corrupt_file"
        const val KEY_STAGE = "sms_archive_stage"
        const val KEY_TOTAL_ROWS = "sms_archive_total_rows"
        const val KEY_IMPORTED_ROWS = "sms_archive_imported_rows"
        const val KEY_DUPLICATE_ROWS = "sms_archive_duplicate_rows"
        const val KEY_EXCLUDED_ROWS = "sms_archive_excluded_rows"
        const val KEY_INVALID_ROWS = "sms_archive_invalid_rows"
        const val KEY_REVIEW_ROWS = "sms_archive_review_rows"
        const val KEY_FILE_NAME = "sms_archive_file_name"
        const val KEY_DUPLICATE_SOURCE = "sms_archive_duplicate_source"
        private const val CHANNEL_ID = "sms_archive_import"
        private const val NOTIFICATION_ID = 4207
        internal const val BATCH_SIZE = 3_000
        private const val PROGRESS_INTERVAL = 2_000L
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val FOREGROUND_UPDATE_INTERVAL_MS = 2_500L
        private const val MAX_RETRIES = 4
    }
}
