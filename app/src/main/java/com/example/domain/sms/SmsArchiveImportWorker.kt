package com.example.domain.sms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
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

/** Staged file metadata prepared before the bounded producer/consumer pipeline starts. */
private data class PreparedBatchTask(
    val task: SmsArchiveImportTask,
    val sourceFile: File,
    val sourceFileId: Long,
    val ownerPhone: String?
)

private data class SmsArchiveBatchChunk(
    val taskId: String,
    val messages: List<SmsMessageEntity> = emptyList(),
    val totalRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L,
    val isTerminal: Boolean = false,
    val failure: Exception? = null
)

private class BatchTaskCounters {
    var totalRows: Long = 0L
    var excludedRows: Long = 0L
    var invalidRows: Long = 0L
    var reviewRows: Long = 0L
    var insertedRows: Long = 0L
    var duplicateRows: Long = 0L
}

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
     * One durable WorkManager request owns the whole staged queue. Four spreadsheet producers
     * parse independently; the bounded chunk channel has exactly one SQLCipher consumer.
     * Only that consumer mutates duplicate indexes, inserts messages, updates file statistics,
     * and commits task completion to the recovery journal.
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

        val app = applicationContext as? DaleelApplication
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق."))
        val database = app.container.databaseManager.getDatabase()
        val dao = database.smsArchiveDao()
        val pendingTaskIds = manifest.taskIds.filterNot { it in manifest.completedTaskIds }
        logBatchMemory("database-open pendingTasks=${pendingTaskIds.size}")

        val duplicateIndexes = mutableMapOf<Long, SmsArchiveDuplicateIndex>()
        val archiveOwnerPhones = mutableMapOf<Long, String?>()
        val seenSourceHashes = mutableMapOf<Long, MutableSet<String>>()
        val preparedTasks = ArrayList<PreparedBatchTask>(pendingTaskIds.size)
        val taskCounters = mutableMapOf<String, BatchTaskCounters>()

        suspend fun checkpointTask(
            task: SmsArchiveImportTask,
            result: SmsArchiveImportTaskResult
        ) {
            // The serial batch writer commits skipped/completed tasks here. WorkManager progress
            // is published only by the single chunk consumer below.
            manifest = journal.recordTaskCompletion(batchId, task.taskId, result)
            File(task.stagedFilePath).delete()
            journal.delete(task.taskId)
        }

        // Single writer ownership: archive lookups, completed-source checks, source-file row
        // creation/resume, file statistics, and journal source IDs are resolved serially here.
        // The four producers receive only immutable task metadata and staged file handles; they
        // never receive a DAO/database and can only decode/map rows into in-memory chunks.
        try {
            for (taskId in pendingTaskIds) {
                val task = journal.incrementAttemptCount(taskId)
                    ?: return Result.failure(
                        workDataOf(KEY_ERROR to "تعذر استعادة ملف من دفعة SMS: ${taskId}")
                    )
                val sourceFile = File(task.stagedFilePath)
                val fileLabel = taskDisplayLabel(task, batchCount)

                if (!sourceFile.isFile) {
                    task.sourceFileId?.let { missingSourceId ->
                        runCatching {
                            dao.deleteMessagesForSourceFile(missingSourceId)
                            dao.updateFileStats(missingSourceId, 0, 0, 0, 0, 0, "FAILED")
                        }.fold(onSuccess = {}, onFailure = {})
                    }
                    checkpointTask(
                        task = task,
                        result = SmsArchiveImportTaskResult(
                            skippedFiles = 1,
                            skippedIssue = "ملف Excel المؤقت غير موجود.",
                            lastFileName = task.fileName
                        )
                    )
                    continue
                }

                val ownerPhone = if (archiveOwnerPhones.containsKey(task.archiveId)) {
                    archiveOwnerPhones[task.archiveId]
                } else {
                    dao.getArchive(task.archiveId)?.ownerPhone.also {
                        archiveOwnerPhones[task.archiveId] = it
                    }
                }

                val archiveHashes = seenSourceHashes.getOrPut(task.archiveId) { HashSet() }
                if (task.sourceFileId == null) {
                    val completedSource = dao.findCompletedFileByHash(task.archiveId, task.contentHash)
                    val alreadyQueued = !archiveHashes.add(task.contentHash)
                    if (completedSource != null || alreadyQueued) {
                        checkpointTask(
                            task = task,
                            result = SmsArchiveImportTaskResult(
                                duplicateFiles = 1,
                                lastFileName = task.fileName
                            )
                        )
                        continue
                    }
                } else {
                    archiveHashes.add(task.contentHash)
                }

                val sourceFileId = task.sourceFileId ?: dao.insertArchiveFile(
                    SmsArchiveFileEntity(
                        archiveId = task.archiveId,
                        fileName = task.fileName,
                        contentHash = task.contentHash,
                        importedAt = System.currentTimeMillis(),
                        status = "IMPORTING"
                    )
                ).also { newId ->
                    // Save the source ID before parsing so a WorkManager retry resumes this file.
                    journal.save(task.copy(sourceFileId = newId))
                }

                if (task.sourceFileId != null) {
                    dao.updateFileStats(
                        fileId = sourceFileId,
                        totalRows = 0,
                        importedRows = dao.countMessagesForSourceFile(sourceFileId),
                        excludedRows = 0,
                        invalidRows = 0,
                        reviewRows = 0,
                        status = "IMPORTING"
                    )
                }

                preparedTasks += PreparedBatchTask(
                    task = task.copy(sourceFileId = sourceFileId),
                    sourceFile = sourceFile,
                    sourceFileId = sourceFileId,
                    ownerPhone = ownerPhone
                )
                taskCounters[task.taskId] = BatchTaskCounters()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Bound operational retries. Per-file parser failures are converted to terminal chunks
            // by produceBatchTask and do not enter this batch-wide retry path.
            return retryBatchOrFail(
                error.message ?: "تعذر تجهيز دفعة استيراد SMS."
            )
        }

        manifest = journal.getBatchManifest(batchId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر استعادة ملخص دفعة SMS."))
        if (manifest.isComplete) return batchSuccessResult(manifest)
        if (preparedTasks.isEmpty()) {
            return Result.failure(workDataOf(KEY_ERROR to "لم يتبق أي ملف صالح للمعالجة في دفعة SMS."))
        }

        val preparedById = preparedTasks.associateBy { it.task.taskId }
        val progressReporter = SmsArchiveMonotonicProgressReporter(
            initial = SmsArchiveProgressSnapshot(
                completedFiles = manifest.progressCompletedFiles,
                totalFiles = batchCount,
                totalRows = maxOf(manifest.progressTotalRows, manifest.totalRows),
                importedRows = maxOf(manifest.progressImportedRows, manifest.importedRows),
                duplicateRows = maxOf(manifest.progressDuplicateRows, manifest.duplicateRows),
                excludedRows = maxOf(manifest.progressExcludedRows, manifest.excludedRows),
                invalidRows = maxOf(manifest.progressInvalidRows, manifest.invalidRows),
                reviewRows = maxOf(manifest.progressReviewRows, manifest.reviewRows)
            )
        )
        // Sample only at coarse row milestones so diagnostics do not become a hot-path cost.
        var nextMemorySnapshotRows = MEMORY_SNAPSHOT_ROW_INTERVAL

        try {
            logBatchMemory("pipeline-start tasks=${preparedTasks.size}")
            SmsArchiveParallelBatchPipeline.run(
                items = preparedTasks,
                producer = { preparedTask, emit ->
                    produceBatchTask(preparedTask, emit)
                },
                consume = { chunk ->
                    val preparedTask = preparedById[chunk.taskId]
                        ?: error("وصلت حزمة SMS لمهمة غير معروفة: ${chunk.taskId}")
                    val counters = taskCounters.getValue(chunk.taskId)
                    counters.totalRows += chunk.totalRows
                    counters.excludedRows += chunk.excludedRows
                    counters.invalidRows += chunk.invalidRows
                    counters.reviewRows += chunk.reviewRows

                    val aggregateRows = taskCounters.values.sumOf { it.totalRows }
                    if (aggregateRows >= nextMemorySnapshotRows) {
                        logBatchMemory(
                            "producer-progress rows=$aggregateRows activeTasks=${taskCounters.size}"
                        )
                        nextMemorySnapshotRows =
                            (aggregateRows / MEMORY_SNAPSHOT_ROW_INTERVAL + 1L) *
                                MEMORY_SNAPSHOT_ROW_INTERVAL
                    }

                    // Progress-only chunks must not load the archive's duplicate keys.
                    // Defer this index until a producer actually has messages to persist.
                    val duplicateIndex = if (chunk.messages.isNotEmpty()) {
                        duplicateIndexes[preparedTask.task.archiveId]
                            ?: SmsArchiveDuplicateIndex(
                                archiveId = preparedTask.task.archiveId,
                                ownerPhone = preparedTask.ownerPhone,
                                existing = dao.loadArchiveDuplicateKeys(preparedTask.task.archiveId)
                            ).also { duplicateIndexes[preparedTask.task.archiveId] = it }
                    } else {
                        null
                    }

                    if (chunk.messages.isNotEmpty()) {
                        // This is the only call site in the batch path that writes message rows
                        // or mutates the archive duplicate index.
                        logBatchMemory(
                            "before-sqlcipher-insert task=${chunk.taskId} rows=${chunk.messages.size}"
                        )
                        val insertResult = dao.insertMessagesDeduplicatedFast(
                            database = database,
                            messages = chunk.messages,
                            ownerPhone = preparedTask.ownerPhone,
                            duplicateIndex = requireNotNull(duplicateIndex)
                        )
                        counters.insertedRows += insertResult.inserted
                        counters.duplicateRows += insertResult.duplicateInBatch +
                            insertResult.duplicateInArchive +
                            insertResult.ignoredSourceRowConflicts
                        logBatchMemory(
                            "after-sqlcipher-insert task=${chunk.taskId} inserted=${insertResult.inserted}"
                        )
                    }

                    var terminalCheckpointed = false
                    if (chunk.isTerminal) {
                        val task = preparedTask.task
                        val failure = chunk.failure
                        if (failure == null) {
                            val savedCount = dao.countMessagesForSourceFile(preparedTask.sourceFileId)
                            dao.updateFileStats(
                                fileId = preparedTask.sourceFileId,
                                totalRows = counters.totalRows,
                                importedRows = savedCount,
                                excludedRows = counters.excludedRows,
                                invalidRows = counters.invalidRows,
                                reviewRows = counters.reviewRows,
                                status = "COMPLETED"
                            )
                            dao.touchArchive(task.archiveId, System.currentTimeMillis())
                            manifest = journal.recordTaskCompletion(
                                batchId = batchId,
                                taskId = task.taskId,
                                result = SmsArchiveImportTaskResult(
                                    importedFiles = 1,
                                    importedRows = savedCount,
                                    duplicateRows = counters.duplicateRows,
                                    totalRows = counters.totalRows,
                                    excludedRows = counters.excludedRows,
                                    invalidRows = counters.invalidRows,
                                    reviewRows = counters.reviewRows,
                                    lastFileName = task.fileName
                                )
                            )
                            preparedTask.sourceFile.delete()
                            journal.delete(task.taskId)
                            terminalCheckpointed = true
                        } else {
                            // A source read/parse error belongs to this task only. Remove any
                            // partially committed rows, rebuild this archive's duplicate index,
                            // checkpoint the skipped file, and let the other three producers run.
                            dao.deleteMessagesForSourceFile(preparedTask.sourceFileId)
                            duplicateIndexes[task.archiveId]?.rebuild(
                                dao.loadArchiveDuplicateKeys(task.archiveId)
                            )
                            dao.updateFileStats(
                                preparedTask.sourceFileId,
                                0,
                                0,
                                0,
                                0,
                                0,
                                "FAILED"
                            )
                            val issue = failure.message?.takeIf(String::isNotBlank)
                                ?: "تعذر قراءة ملف Excel؛ تم تخطي هذا الملف دون إيقاف بقية الدفعة."
                            manifest = journal.recordTaskCompletion(
                                batchId = batchId,
                                taskId = task.taskId,
                                result = SmsArchiveImportTaskResult(
                                    skippedFiles = 1,
                                    skippedIssue = issue,
                                    lastFileName = task.fileName
                                )
                            )
                            preparedTask.sourceFile.delete()
                            journal.delete(task.taskId)
                            terminalCheckpointed = true
                        }
                    }

                    // Completed/skipped task totals are already in the durable manifest.
                    // Keep only unfinished producers in the live progress overlay so concurrent
                    // files contribute together and progress never jumps back to one file's count.
                    if (terminalCheckpointed) taskCounters.remove(chunk.taskId)
                    val visibleRows = taskCounters.values.sumOf { it.totalRows }
                    val visibleImportedRows = taskCounters.values.sumOf { it.insertedRows }
                    val visibleDuplicateRows = taskCounters.values.sumOf { it.duplicateRows }
                    val visibleExcludedRows = taskCounters.values.sumOf { it.excludedRows }
                    val visibleInvalidRows = taskCounters.values.sumOf { it.invalidRows }
                    val visibleReviewRows = taskCounters.values.sumOf { it.reviewRows }
                    val completedFiles = manifest.completedTaskIds.size
                    val candidate = SmsArchiveProgressSnapshot(
                        completedFiles = completedFiles,
                        totalFiles = batchCount,
                        totalRows = manifest.totalRows + visibleRows,
                        importedRows = manifest.importedRows + visibleImportedRows,
                        duplicateRows = manifest.duplicateRows + visibleDuplicateRows,
                        excludedRows = manifest.excludedRows + visibleExcludedRows,
                        invalidRows = manifest.invalidRows + visibleInvalidRows,
                        reviewRows = manifest.reviewRows + visibleReviewRows
                    )
                    val publication = progressReporter.update(
                        candidate = candidate,
                        nowMs = SystemClock.elapsedRealtime()
                    )
                    if (publication != null) {
                        // Persist the high-water mark before exposing it to WorkManager. A retry
                        // starts from this watermark rather than resetting to the first file.
                        manifest = journal.recordProgressWatermark(batchId, publication.snapshot)
                        val snapshot = publication.snapshot
                        val stage = "أُنجز ${snapshot.completedFiles} من $batchCount ملفات • " +
                            "تمت معالجة ${snapshot.totalRows} صفاً"

                        if (publication.publishUi) {
                            setProgress(
                                workDataOf(
                                    KEY_BATCH_INDEX to preparedTask.task.batchIndex.coerceAtLeast(1),
                                    KEY_BATCH_COMPLETED_FILES to snapshot.completedFiles,
                                    KEY_BATCH_COUNT to batchCount,
                                    KEY_TOTAL_ROWS to snapshot.totalRows,
                                    KEY_IMPORTED_ROWS to snapshot.importedRows,
                                    KEY_DUPLICATE_ROWS to snapshot.duplicateRows,
                                    KEY_EXCLUDED_ROWS to snapshot.excludedRows,
                                    KEY_INVALID_ROWS to snapshot.invalidRows,
                                    KEY_REVIEW_ROWS to snapshot.reviewRows,
                                    KEY_STAGE to stage
                                )
                            )
                        }
                        if (publication.publishNotification) {
                            setForeground(createForegroundInfo(stage))
                        }
                    }
                }
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Transactions roll back atomically. Retry operational failures only a bounded
            // number of times; a permanent database/worker failure must not loop forever.
            return retryBatchOrFail(
                error.message ?: "تعذر إكمال كتابة دفعة رسائل SMS."
            )
        }

        manifest = journal.getBatchManifest(batchId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر استعادة ملخص دفعة SMS."))
        if (!manifest.isComplete) {
            return Result.failure(workDataOf(KEY_ERROR to "توقفت دفعة SMS قبل اكتمال جميع ملفاتها."))
        }
        logBatchMemory(
            "batch-complete files=${manifest.completedTaskIds.size} rows=${manifest.importedRows}"
        )
        return batchSuccessResult(manifest)
    }

    private suspend fun produceBatchTask(
        preparedTask: PreparedBatchTask,
        sendChunk: suspend (SmsArchiveBatchChunk) -> Unit
    ) {
        val task = preparedTask.task
        // Persist in medium chunks; wall-clock progress ticks below are metadata-only and
        // must never force tiny SQLCipher transactions.
        var messages = ArrayList<SmsMessageEntity>(PARALLEL_BATCH_SIZE)
        var totalRows = 0L
        var excludedRows = 0L
        var invalidRows = 0L
        var reviewRows = 0L
        var deltaTotalRows = 0L
        var deltaExcludedRows = 0L
        var deltaInvalidRows = 0L
        var deltaReviewRows = 0L
        var lastPublishedRows = 0L
        var lastPublishedAtMs = SystemClock.elapsedRealtime()

        suspend fun emitChunk(
            isTerminal: Boolean = false,
            failure: Exception? = null,
            flushMessages: Boolean = true
        ) {
            val messagesToPersist = if (flushMessages) messages.toList() else emptyList()
            if (!isTerminal && messagesToPersist.isEmpty() &&
                deltaTotalRows == 0L && deltaExcludedRows == 0L &&
                deltaInvalidRows == 0L && deltaReviewRows == 0L
            ) return

            sendChunk(
                SmsArchiveBatchChunk(
                    taskId = task.taskId,
                    messages = messagesToPersist,
                    totalRows = deltaTotalRows,
                    excludedRows = deltaExcludedRows,
                    invalidRows = deltaInvalidRows,
                    reviewRows = deltaReviewRows,
                    isTerminal = isTerminal,
                    failure = failure
                )
            )
            if (flushMessages) {
                messages = ArrayList(PARALLEL_BATCH_SIZE)
            }
            deltaTotalRows = 0L
            deltaExcludedRows = 0L
            deltaInvalidRows = 0L
            deltaReviewRows = 0L
        }

        try {
            val mappings = Json.decodeFromString<List<SmsSheetImportMapping>>(task.mappingsJson)
                .associateBy { it.sheetName }
            require(mappings.isNotEmpty()) { "لم يتم تعيين أعمدة رسائل لأي ورقة." }

            val reader = try {
                SmsStreamingReaderFactory.open(preparedTask.sourceFile, applicationContext.cacheDir)
            } catch (error: IllegalArgumentException) {
                throw IOException(error.message ?: "بنية ملف SMS غير صالحة.", error)
            }
            reader.use { openedReader ->
                val sheets = try {
                    openedReader.sheets()
                } catch (error: IllegalArgumentException) {
                    throw IOException(error.message ?: "تعذر قراءة بنية أوراق ملف SMS.", error)
                }
                val selectedSheets = sheets.filter { it.name in mappings.keys }
                require(selectedSheets.isNotEmpty()) { "لم يتم اختيار أي ورقة لها تعيين أعمدة." }
                val importedAt = System.currentTimeMillis()
                val filterSettings = SmsImportFilter.Settings(
                    allowedSenders = task.allowedSenders.toSet(),
                    allowedPhrases = task.allowedPhrases.toSet(),
                    excludeKnownCarriers = task.excludeKnownCarriers,
                    excludeAdvertisements = task.excludeAdvertisements,
                    excludeMissedCallNotifications = task.excludeMissedCallNotifications
                )

                for (sheet in selectedSheets) {
                    val sheetMapping = mappings.getValue(sheet.name)
                    val mapping = sheetMapping.toDomain()
                    try {
                        openedReader.forEachRow(sheet) { row ->
                            if (
                                (sheetMapping.hasHeaderRow && row.rowNumber <= sheetMapping.headerRowNumber) ||
                                SmsColumnDetector.isRepeatedHeaderRow(row.cells)
                            ) {
                                true
                            } else {
                                totalRows++
                                deltaTotalRows++
                                val result = SmsImportPipeline.mapRow(
                                    row = row,
                                    mapping = mapping,
                                    archiveId = task.archiveId,
                                    sourceFileId = preparedTask.sourceFileId,
                                    importedAt = importedAt,
                                    filterSettings = filterSettings
                                )
                                when {
                                    result.excluded -> {
                                        excludedRows++
                                        deltaExcludedRows++
                                    }
                                    result.message != null -> {
                                        if (result.needsReview) {
                                            reviewRows++
                                            deltaReviewRows++
                                        }
                                        messages.add(result.message)
                                    }
                                    else -> {
                                        invalidRows++
                                        deltaInvalidRows++
                                    }
                                }

                                val nowMs = SystemClock.elapsedRealtime()
                                if (messages.size >= PARALLEL_BATCH_SIZE) {
                                    // Only a bounded message batch reaches the SQLCipher writer.
                                    emitChunk(flushMessages = true)
                                    lastPublishedRows = totalRows
                                    lastPublishedAtMs = nowMs
                                } else if (
                                    totalRows == 1L ||
                                    totalRows - lastPublishedRows >= PROGRESS_INTERVAL ||
                                    nowMs - lastPublishedAtMs >= PROGRESS_INTERVAL_MS
                                ) {
                                    // Publish row counters without flushing the producer's
                                    // pending messages into a tiny database transaction.
                                    emitChunk(flushMessages = false)
                                    lastPublishedRows = totalRows
                                    lastPublishedAtMs = nowMs
                                }
                                true
                            }
                        }
                    } catch (error: IllegalArgumentException) {
                        throw IOException(error.message ?: "بنية صفوف ملف SMS غير صالحة.", error)
                    }
                }
            }
            emitChunk(isTerminal = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            emitChunk(isTerminal = true, failure = error)
        }
    }

    /**
     * Captures process memory at the batch and SQLCipher boundaries. Native SQLCipher,
     * SQLite, ZIP and XML allocations are not fully represented by the Java heap alone.
     */
    private fun logBatchMemory(stage: String) {
        val runtime = Runtime.getRuntime()
        val memoryInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memoryInfo)
        val javaUsedKb = (runtime.totalMemory() - runtime.freeMemory()) / 1024L
        val javaMaxKb = runtime.maxMemory() / 1024L
        val nativeAllocatedKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val nativeHeapKb = Debug.getNativeHeapSize() / 1024L
        Log.i(
            MEMORY_TAG,
            "stage=$stage pssKb=${memoryInfo.totalPss} nativePssKb=${memoryInfo.nativePss} " +
                "javaUsedKb=$javaUsedKb javaMaxKb=$javaMaxKb " +
                "nativeAllocatedKb=$nativeAllocatedKb nativeHeapKb=$nativeHeapKb"
        )
    }

    private fun retryBatchOrFail(message: String): Result =
        if (runAttemptCount < MAX_BATCH_RETRIES) {
            Result.retry()
        } else {
            Result.failure(workDataOf(KEY_ERROR to message))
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
                KEY_BATCH_COMPLETED_FILES to manifest.completedTaskIds.size,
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
        const val KEY_BATCH_COMPLETED_FILES = "sms_archive_batch_completed_files"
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
        private const val MEMORY_TAG = "SmsArchiveImportMemory"
        private const val MEMORY_SNAPSHOT_ROW_INTERVAL = 128L
        internal const val PARALLEL_BATCH_SIZE = 256
        internal const val BATCH_SIZE = 2_000
        private const val PROGRESS_INTERVAL = 2_000L
        private const val PROGRESS_INTERVAL_MS = SmsArchiveMonotonicProgressReporter.UI_INTERVAL_MS
        private const val FOREGROUND_UPDATE_INTERVAL_MS = SmsArchiveMonotonicProgressReporter.NOTIFICATION_INTERVAL_MS
        private const val MAX_RETRIES = 4
        private const val MAX_BATCH_RETRIES = 6
    }
}
