package com.example.domain.sms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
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
import com.example.data.db.entity.SmsMessageEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Staged file metadata prepared before the bounded producer/consumer pipeline starts. */
private data class PreparedBatchTask(
    val task: SmsArchiveImportTask,
    val sourceFile: File,
    val sourceFileId: Long,
    val ownerPhone: String?,
    val checkSourceRowReplay: Boolean
)

private fun isExcludedSmsImportFileName(fileName: String): Boolean =
    SmsImportFilter.isExcludedFileName(fileName) ||
        SmsArchiveFilenameParser.isExcludedNonSmsFileName(fileName)

private data class SmsArchiveBatchChunk(
    val taskId: String,
    val messages: List<SmsMessageEntity> = emptyList(),
    val totalRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L,
    val rowReasonCounts: Map<String, Long> = emptyMap(),
    val lastRowNumber: Long = 0L,
    val isTerminal: Boolean = false,
    val failure: Exception? = null,
    val enqueuedAtNanos: Long = 0L
)

private class BatchTaskCounters(task: SmsArchiveImportTask) {
    var totalRows: Long = task.committedTotalRows
    var excludedRows: Long = task.committedExcludedRows
    var invalidRows: Long = task.committedInvalidRows
    var reviewRows: Long = task.committedReviewRows
    val rowReasonCounts: MutableMap<String, Long> = SmsImportFailureReasons.decode(task.committedRowReasonCountsJson)
    var insertedRows: Long = task.committedInsertedRows
    var duplicateRows: Long = task.committedDuplicateRows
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
        val workerStartedAtMs = SystemClock.elapsedRealtime()
        val archiveStartedAtEpochMs = inputData.getLong(KEY_ARCHIVE_STARTED_AT_EPOCH_MS, 0L)
        val journal = SmsArchiveImportTaskJournal(applicationContext)
        val batchId = inputData.getString(KEY_BATCH_ID)
        return if (batchId != null) {
            processBatch(batchId, journal, workerStartedAtMs, archiveStartedAtEpochMs)
        } else {
            val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
            processTask(taskId, journal).result
        }
    }

    /**
     * One durable WorkManager request owns the whole staged queue. Four spreadsheet producers
     * parse independently; the bounded chunk channel has exactly one SQLCipher consumer.
     * Only that consumer inserts messages and updates file statistics,
     * and commits task completion to the recovery journal.
     */
    private suspend fun processBatch(
        batchId: String,
        journal: SmsArchiveImportTaskJournal,
        workerStartedAtMs: Long,
        archiveStartedAtEpochMs: Long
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
        if (manifest.isComplete) {
            return batchSuccessResult(
                manifest,
                workerElapsedMs = (SystemClock.elapsedRealtime() - workerStartedAtMs).coerceAtLeast(0L),
                archiveTotalElapsedMs = archiveTotalElapsedMs(archiveStartedAtEpochMs)
            )
        }

        val app = applicationContext as? DaleelApplication
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق."))
        val database = app.container.databaseManager.getDatabase()
        val dao = database.smsArchiveDao()
        val pendingTaskIds = manifest.taskIds.filterNot { it in manifest.completedTaskIds }

        val archiveOwnerPhones = mutableMapOf<Long, String?>()
        val seenSourceHashes = mutableMapOf<Long, MutableSet<String>>()
        val preparedTasks = ArrayList<PreparedBatchTask>(pendingTaskIds.size)
        val taskCounters = mutableMapOf<String, BatchTaskCounters>()

        suspend fun checkpointTask(
            task: SmsArchiveImportTask,
            result: SmsArchiveImportTaskResult
        ) {
            // Archive overviews intentionally observe only sms_archives. Touch the archive once
            // at this terminal task boundary so its final COUNT(*) values become visible.
            dao.touchArchive(task.archiveId, System.currentTimeMillis())
            manifest = journal.recordTaskCompletion(batchId, task.taskId, result)
            File(task.stagedFilePath).delete()
            journal.delete(task.taskId)
        }

        // Prepare all source rows at the single batch-initialization writer boundary.
        // Hash checks are grouped per archive and new source records are inserted in one
        // Room call, avoiding one query + one insert round-trip for every file.
        try {
            setForeground(createForegroundInfo("جارٍ تجهيز سجلات دفعة SMS…"))
            val loadedTasks = ArrayList<SmsArchiveImportTask>(pendingTaskIds.size)
            for (taskId in pendingTaskIds) {
                val task = journal.get(taskId)
                    ?: return Result.failure(
                        workDataOf(KEY_ERROR to "تعذر استعادة ملف من دفعة SMS: " + taskId)
                    )
                loadedTasks += task
            }

            val existingStageFiles = ArrayList<SmsArchiveImportTask>()
            for (task in loadedTasks) {
                if (isExcludedSmsImportFileName(task.fileName) ||
                    !SmsStreamingReaderFactory.isSupportedExtension(task.fileName)
                ) {
                    task.sourceFileId?.let { sourceId ->
                        // The exclusion policy also applies to tasks persisted by older app versions.
                        // Remove any partial rows left by a previous attempt; a skipped source must
                        // never remain partially represented in the archive.
                        dao.deleteMessagesForSourceFile(sourceId)
                        dao.updateFileStats(sourceId, 0, 0, 0, 0, 0, "SKIPPED")
                    }
                    checkpointTask(
                        task = task,
                        result = SmsArchiveImportTaskResult(
                            skippedFiles = 1,
                            skippedIssue = "تم تجاوز الملف قبل فحص محتواه: اسم الملف مستبعد أو امتداده غير مدعوم.",
                            lastFileName = task.fileName
                        )
                    )
                    continue
                }
                if (File(task.stagedFilePath).isFile) {
                    existingStageFiles += task
                } else {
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
                }
            }

            for ((archiveId, archiveTasksUnordered) in existingStageFiles.groupBy { it.archiveId }) {
                val archiveTasks = archiveTasksUnordered.sortedWith(
                    compareBy<SmsArchiveImportTask> { if (it.sourceFileId != null) 0 else 1 }
                        .thenBy { it.batchIndex }
                )
                val ownerPhone = dao.getArchive(archiveId)?.ownerPhone
                archiveOwnerPhones[archiveId] = ownerPhone
                val archiveHashes = seenSourceHashes.getOrPut(archiveId) { HashSet() }

                val freshHashes = archiveTasks
                    .filter { it.sourceFileId == null }
                    .map { it.contentHash }
                    .distinct()
                val completedHashes = freshHashes
                    .chunked(SOURCE_HASH_LOOKUP_CHUNK_SIZE)
                    .flatMap { hashes ->
                        if (hashes.isEmpty()) emptyList()
                        else dao.findCompletedFilesByHashes(archiveId, hashes)
                    }
                    .map { it.contentHash }
                    .toHashSet()

                val acceptedTasks = ArrayList<SmsArchiveImportTask>(archiveTasks.size)
                for (task in archiveTasks) {
                    if (task.sourceFileId != null) {
                        if (archiveHashes.add(task.contentHash)) {
                            acceptedTasks += task
                        } else {
                            checkpointTask(
                                task = task,
                                result = SmsArchiveImportTaskResult(
                                    duplicateFiles = 1,
                                    lastFileName = task.fileName
                                )
                            )
                        }
                    } else {
                        val completedBeforeBatch = task.contentHash in completedHashes
                        val alreadyQueued = !archiveHashes.add(task.contentHash)
                        if (completedBeforeBatch || alreadyQueued) {
                            checkpointTask(
                                task = task,
                                result = SmsArchiveImportTaskResult(
                                    duplicateFiles = 1,
                                    lastFileName = task.fileName
                                )
                            )
                        } else {
                            acceptedTasks += task
                        }
                    }
                }

                val newTasks = acceptedTasks.filter { it.sourceFileId == null }
                val insertedIds = if (newTasks.isEmpty()) {
                    emptyList()
                } else {
                    dao.insertArchiveFiles(
                        newTasks.map { task ->
                            SmsArchiveFileEntity(
                                archiveId = archiveId,
                                fileName = task.fileName,
                                contentHash = task.contentHash,
                                importedAt = System.currentTimeMillis(),
                                status = "IMPORTING"
                            )
                        }
                    )
                }
                check(insertedIds.size == newTasks.size) {
                    "تعذر ربط سجلات الملفات المؤقتة بمهام دفعة SMS."
                }

                var nextInsertedId = 0
                for (task in acceptedTasks) {
                    val sourceFileId = task.sourceFileId ?: insertedIds[nextInsertedId++]
                    if (task.sourceFileId == null) {
                        // Checkpoint the ID before parsing so a WorkManager retry can resume.
                        journal.save(task.copy(sourceFileId = sourceFileId))
                    } else {
                        dao.updateFileStats(
                            fileId = sourceFileId,
                            totalRows = task.committedTotalRows,
                            importedRows = dao.countMessagesForSourceFile(sourceFileId),
                            excludedRows = task.committedExcludedRows,
                            invalidRows = task.committedInvalidRows,
                            reviewRows = task.committedReviewRows,
                            status = "IMPORTING"
                        )
                    }

                    preparedTasks += PreparedBatchTask(
                        task = task.copy(sourceFileId = sourceFileId),
                        sourceFile = File(task.stagedFilePath),
                        sourceFileId = sourceFileId,
                        ownerPhone = ownerPhone,
                        checkSourceRowReplay = task.sourceFileId != null
                    )
                    taskCounters[task.taskId] = BatchTaskCounters(task.copy(sourceFileId = sourceFileId))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Any partially prepared task remains in the journal and staged files remain intact.
            return if (runAttemptCount < MAX_BATCH_RETRIES) {
                Result.retry()
            } else {
                try {
                    journal.pauseBatch(batchId, error.message ?: "تعذر تجهيز دفعة SMS.")
                } catch (pauseError: Exception) {
                    error.addSuppressed(pauseError)
                }
                Result.failure(workDataOf(
                    KEY_ERROR to "تعذر تجهيز دفعة SMS بعد $MAX_BATCH_RETRIES محاولات. بقيت ملفات الاستعادة محفوظة."
                ))
            }
        }


        manifest = journal.getBatchManifest(batchId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر استعادة ملخص دفعة SMS."))
        if (manifest.isComplete) {
            return batchSuccessResult(
                manifest,
                workerElapsedMs = (SystemClock.elapsedRealtime() - workerStartedAtMs).coerceAtLeast(0L),
                archiveTotalElapsedMs = archiveTotalElapsedMs(archiveStartedAtEpochMs)
            )
        }
        if (preparedTasks.isEmpty()) {
            return Result.failure(workDataOf(KEY_ERROR to "لم يتبق أي ملف صالح للمعالجة في دفعة SMS."))
        }

        // Validate the durable progress sidecar before consuming any per-file retry budget.
        // Corrupt/mismatched checkpoints are terminal recovery errors, not failed file attempts.
        val persistedProgress = try {
            journal.getProgressHighWater(batchId)
        } catch (error: Exception) {
            return Result.failure(
                workDataOf(
                    KEY_ERROR to "تعذرت استعادة تقدم دفعة SMS الآمن؛ حُفظ سجل الملفات دون استهلاك محاولات جديدة. ${error.message.orEmpty()}"
                )
            )
        }

        val monotonicProgress = SmsArchiveMonotonicProgress(
            SmsArchiveProgressSnapshot(
                totalRows = maxOf(manifest.totalRows, persistedProgress.totalRows),
                importedRows = maxOf(manifest.importedRows, persistedProgress.importedRows),
                duplicateRows = maxOf(manifest.duplicateRows, persistedProgress.duplicateRows),
                excludedRows = maxOf(manifest.excludedRows, persistedProgress.excludedRows),
                invalidRows = maxOf(manifest.invalidRows, persistedProgress.invalidRows),
                reviewRows = maxOf(manifest.reviewRows, persistedProgress.reviewRows)
            )
        )
        val preparedById = preparedTasks.associateBy { it.task.taskId }
        // Producers increment attemptCount before sending a chunk; the consumer then
        // advances row checkpoints. Use a concurrent map so both durable updates compose
        // instead of the consumer persisting a stale pre-attempt task snapshot.
        val durableTasksById = ConcurrentHashMap<String, SmsArchiveImportTask>().apply {
            preparedTasks.forEach { put(it.task.taskId, it.task) }
        }
        // Increment only when a bounded producer actually starts this source file.
        // Files still waiting in the producer queue must not burn retry attempts.
        val startedAttemptCounts = ConcurrentHashMap<String, Int>()
        var retryRequired = false
        var terminalFailure: String? = null
        val batchStartedNanos = System.nanoTime()
        val metricRows = AtomicLong()
        val metricCandidates = AtomicLong()
        val metricInserted = AtomicLong()
        val metricChunks = AtomicLong()
        val metricSendWaitNanos = AtomicLong()
        val metricQueueWaitNanos = AtomicLong()
        val metricSqlNanos = AtomicLong()
        val metricSqlTransactions = AtomicLong()
        val metricSqlDurationsMs = ArrayList<Long>()
        val metricPeakHeapBytes = AtomicLong()
        val metricProducerElapsedNanos = AtomicLong()
        var lastForegroundAtMs = SystemClock.elapsedRealtime()
        var lastUiProgressAtMs = lastForegroundAtMs

        try {
            SmsArchiveParallelBatchPipeline.run(
                items = preparedTasks,
                producer = { preparedTask, emit ->
                    val attemptedTask = journal.incrementAttemptCount(preparedTask.task.taskId)
                        ?: throw IllegalStateException(
                            "تعذر تحديث سجل محاولة ملف SMS: ${preparedTask.task.fileName}"
                        )
                    durableTasksById[preparedTask.task.taskId] = attemptedTask
                    startedAttemptCounts[preparedTask.task.taskId] = attemptedTask.attemptCount
                    val producerStartedNanos = System.nanoTime()
                    produceBatchTask(preparedTask.copy(task = attemptedTask)) { chunk ->
                        val sendStartedNanos = System.nanoTime()
                        emit(chunk.copy(enqueuedAtNanos = System.nanoTime()))
                        metricSendWaitNanos.addAndGet(System.nanoTime() - sendStartedNanos)
                        metricChunks.incrementAndGet()
                        metricRows.addAndGet(chunk.totalRows)
                        metricCandidates.addAndGet(chunk.messages.size.toLong())
                    }
                    metricProducerElapsedNanos.addAndGet(System.nanoTime() - producerStartedNanos)
                },
                consume = { chunk ->
                    val preparedTask = preparedById[chunk.taskId]
                        ?: error("وصلت حزمة SMS لمهمة غير معروفة: ${chunk.taskId}")
                    if (chunk.enqueuedAtNanos > 0L) {
                        metricQueueWaitNanos.addAndGet((System.nanoTime() - chunk.enqueuedAtNanos).coerceAtLeast(0L))
                    }
                    val counters = taskCounters.getValue(chunk.taskId)
                    val durableTask = durableTasksById.getValue(chunk.taskId)
                    val runtime = Runtime.getRuntime()
                    val usedHeapBytes = runtime.totalMemory() - runtime.freeMemory()
                    metricPeakHeapBytes.updateAndGet { old -> maxOf(old, usedHeapBytes) }
                    counters.totalRows += chunk.totalRows
                    counters.excludedRows += chunk.excludedRows
                    counters.invalidRows += chunk.invalidRows
                    counters.reviewRows += chunk.reviewRows
                    SmsImportFailureReasons.merge(counters.rowReasonCounts, chunk.rowReasonCounts)

                    if (chunk.messages.isNotEmpty()) {
                        // The DAO checks only the bounded candidate tuples against the
                        // composite SQLCipher indexes; no whole-archive metadata preload.
                        val sqlStartedNanos = System.nanoTime()
                        val insertResult = try {
                            dao.insertMessagesDeduplicatedFast(
                                database = database,
                                messages = chunk.messages,
                                ownerPhone = preparedTask.ownerPhone,
                                detectSourceRowReplay = preparedTask.checkSourceRowReplay
                            )
                        } finally {
                            val durationNanos = System.nanoTime() - sqlStartedNanos
                            metricSqlNanos.addAndGet(durationNanos)
                            metricSqlTransactions.incrementAndGet()
                            metricSqlDurationsMs += durationNanos / 1_000_000L
                        }
                        metricInserted.addAndGet(insertResult.inserted.toLong())
                        counters.insertedRows += insertResult.inserted
                        counters.duplicateRows += insertResult.duplicateInBatch +
                            insertResult.duplicateInArchive +
                            insertResult.ignoredSourceRowConflicts
                    }

                    // Progress-only chunks may contain counts beyond the last committed row,
                    // but never advance the durable cursor. Commit SQL first, then atomically
                    // persist the new row cursor and all cumulative counters together.
                    if (chunk.lastRowNumber > durableTask.lastCommittedRowNumber) {
                        val checkpointedTask = durableTask.copy(
                            lastCommittedRowNumber = chunk.lastRowNumber,
                            committedTotalRows = counters.totalRows,
                            committedExcludedRows = counters.excludedRows,
                            committedInvalidRows = counters.invalidRows,
                            committedReviewRows = counters.reviewRows,
                            committedRowReasonCountsJson = SmsImportFailureReasons.encode(counters.rowReasonCounts),
                            committedInsertedRows = counters.insertedRows,
                            committedDuplicateRows = counters.duplicateRows
                        )
                        journal.save(checkpointedTask)
                        durableTasksById[chunk.taskId] = checkpointedTask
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
                            dao.updateFileRowReasonCounts(preparedTask.sourceFileId, SmsImportFailureReasons.encode(counters.rowReasonCounts))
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
                            val permanentFailure =
                                SmsArchiveImportFailurePolicy.isPermanentReadFailure(failure)
                            val attemptCount = startedAttemptCounts[task.taskId] ?: task.attemptCount
                            if (!permanentFailure && attemptCount <= MAX_RETRIES) {
                                // Keep both staged source and task journal; earlier committed
                                // chunks remain durable and are recognized by indexed SQL lookups.
                                dao.updateFileStats(
                                    fileId = preparedTask.sourceFileId,
                                    totalRows = counters.totalRows,
                                    importedRows = dao.countMessagesForSourceFile(preparedTask.sourceFileId),
                                    excludedRows = counters.excludedRows,
                                    invalidRows = counters.invalidRows,
                                    reviewRows = counters.reviewRows,
                                    status = "RETRYING"
                                )
                                dao.updateFileRowReasonCounts(preparedTask.sourceFileId, SmsImportFailureReasons.encode(counters.rowReasonCounts))
                                retryRequired = true
                            } else {
                                // A terminal read failure is not a successful skip: retain the
                                // staged workbook, task journal and committed rows for recovery.
                                val reason = failure.message
                                    ?: "تعذر قراءة ملف Excel بعد استنفاد محاولاته."
                                dao.updateFileStats(
                                    fileId = preparedTask.sourceFileId,
                                    totalRows = counters.totalRows,
                                    importedRows = dao.countMessagesForSourceFile(preparedTask.sourceFileId),
                                    excludedRows = counters.excludedRows,
                                    invalidRows = counters.invalidRows,
                                    reviewRows = counters.reviewRows,
                                    status = "FAILED"
                                )
                                dao.updateFileRowReasonCounts(preparedTask.sourceFileId, SmsImportFailureReasons.encode(counters.rowReasonCounts))
                                dao.touchArchive(task.archiveId, System.currentTimeMillis())
                                terminalFailure = terminalFailure ?: task.fileName + ": " + reason
                            }
                        }
                    }

                    // Completed/skipped task totals are already in the durable manifest.
                    // Keep only unfinished producers in the live progress overlay so concurrent
                    // files contribute together and progress never jumps back to one file's count.
                    if (terminalCheckpointed) taskCounters.remove(chunk.taskId)
                    val nowMs = SystemClock.elapsedRealtime()
                    // The manifest is updated synchronously when a task is checkpointed.
                    // Avoid a journal lookup on every chunk just to rediscover completion.
                    val batchComplete = manifest.isComplete
                    val shouldPublishUi =
                        batchComplete || nowMs - lastUiProgressAtMs >= UI_PROGRESS_INTERVAL_MS
                    val shouldUpdateForeground =
                        batchComplete || nowMs - lastForegroundAtMs >= FOREGROUND_UPDATE_INTERVAL_MS

                    if (shouldPublishUi || shouldUpdateForeground) {
                        val stage = when {
                            batchComplete -> "اكتملت دفعة SMS • تمت معالجة ${manifest.totalRows} صفاً"
                            terminalCheckpointed ->
                                "اكتمل ${taskDisplayLabel(preparedTask.task, batchCount)} • تمت معالجة ${manifest.totalRows} صفاً"
                            else ->
                                "قراءة ${taskDisplayLabel(preparedTask.task, batchCount)} • تمت معالجة ${counters.totalRows} صفاً"
                        }

                        if (shouldPublishUi) {
                            // Aggregate active files only at the actual UI publication cadence,
                            // not once for every producer chunk.
                            val progress = monotonicProgress.update(
                                SmsArchiveProgressSnapshot(
                                    totalRows = manifest.totalRows + taskCounters.values.sumOf { it.totalRows },
                                    importedRows = manifest.importedRows + taskCounters.values.sumOf { it.insertedRows },
                                    duplicateRows = manifest.duplicateRows + taskCounters.values.sumOf { it.duplicateRows },
                                    excludedRows = manifest.excludedRows + taskCounters.values.sumOf { it.excludedRows },
                                    invalidRows = manifest.invalidRows + taskCounters.values.sumOf { it.invalidRows },
                                    reviewRows = manifest.reviewRows + taskCounters.values.sumOf { it.reviewRows }
                                )
                            )
                            // Persist the exact high-water snapshot before exposing it to WorkManager.
                            // A replacement Worker therefore starts from at least the last visible value.
                            val publishedProgress = journal.updateProgressHighWater(batchId, progress)
                            setProgress(
                                workDataOf(
                                    KEY_BATCH_INDEX to journal.completedTaskCount(batchId),
                                    KEY_BATCH_COUNT to batchCount,
                                    KEY_TOTAL_ROWS to publishedProgress.totalRows,
                                    KEY_IMPORTED_ROWS to publishedProgress.importedRows,
                                    KEY_DUPLICATE_ROWS to publishedProgress.duplicateRows,
                                    KEY_EXCLUDED_ROWS to publishedProgress.excludedRows,
                                    KEY_INVALID_ROWS to publishedProgress.invalidRows,
                                    KEY_REVIEW_ROWS to publishedProgress.reviewRows,
                                    KEY_STAGE to stage
                                )
                            )
                            lastUiProgressAtMs = nowMs
                        }

                        if (shouldUpdateForeground) {
                            setForeground(createForegroundInfo(stage))
                            lastForegroundAtMs = nowMs
                        }
                    }
                }
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A failed writer transaction rolls back. Earlier committed chunks remain safe:
            // the indexed duplicate lookup recognizes them on resume. Preserve journal/files.
            return if (runAttemptCount < MAX_BATCH_RETRIES) {
                Result.retry()
            } else {
                try {
                    journal.pauseBatch(batchId, error.message ?: "تعذر إكمال دفعة SMS.")
                } catch (pauseError: Exception) {
                    error.addSuppressed(pauseError)
                }
                Result.failure(workDataOf(
                    KEY_ERROR to "تعذر إكمال دفعة SMS بعد $MAX_BATCH_RETRIES محاولات. احتُفظ بنقاط الاستعادة والبيانات المحفوظة."
                ))
            }
        }

        manifest = journal.getBatchManifest(batchId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر استعادة ملخص دفعة SMS."))
        terminalFailure?.let { reason ->
            journal.pauseBatch(batchId, reason)
            logBatchMetrics(batchId, batchStartedNanos, metricRows, metricCandidates, metricInserted, metricChunks,
                metricSendWaitNanos, metricQueueWaitNanos, metricSqlNanos, metricSqlTransactions,
                metricSqlDurationsMs, metricPeakHeapBytes, metricProducerElapsedNanos, "paused", preparedTasks.size)
            return Result.failure(workDataOf(KEY_ERROR to "توقفت دفعة SMS دون حذف ملفات الاستعادة أو الرسائل المحفوظة. " + reason))
        }
        if (retryRequired) {
            logBatchMetrics(batchId, batchStartedNanos, metricRows, metricCandidates, metricInserted, metricChunks,
                metricSendWaitNanos, metricQueueWaitNanos, metricSqlNanos, metricSqlTransactions,
                metricSqlDurationsMs, metricPeakHeapBytes, metricProducerElapsedNanos, "retry", preparedTasks.size)
            return Result.retry()
        }
        if (!manifest.isComplete) {
            logBatchMetrics(batchId, batchStartedNanos, metricRows, metricCandidates, metricInserted, metricChunks,
                metricSendWaitNanos, metricQueueWaitNanos, metricSqlNanos, metricSqlTransactions,
                metricSqlDurationsMs, metricPeakHeapBytes, metricProducerElapsedNanos, "incomplete", preparedTasks.size)
            return Result.failure(workDataOf(KEY_ERROR to "توقفت دفعة SMS قبل اكتمال جميع ملفاتها."))
        }
        logBatchMetrics(batchId, batchStartedNanos, metricRows, metricCandidates, metricInserted, metricChunks,
            metricSendWaitNanos, metricQueueWaitNanos, metricSqlNanos, metricSqlTransactions,
                metricSqlDurationsMs, metricPeakHeapBytes, metricProducerElapsedNanos, "success", preparedTasks.size)
        return batchSuccessResult(
            manifest = manifest,
            sqlCipherElapsedMs = metricSqlNanos.get() / 1_000_000L,
            workerElapsedMs = (SystemClock.elapsedRealtime() - workerStartedAtMs).coerceAtLeast(0L),
            archiveTotalElapsedMs = archiveTotalElapsedMs(archiveStartedAtEpochMs)
        )
    }

    private suspend fun produceBatchTask(
        preparedTask: PreparedBatchTask,
        sendChunk: suspend (SmsArchiveBatchChunk) -> Unit
    ) {
        val task = preparedTask.task
        var messages = ArrayList<SmsMessageEntity>(BATCH_SIZE)
        var totalRows = 0L
        var excludedRows = 0L
        var invalidRows = 0L
        var reviewRows = 0L
        var deltaTotalRows = 0L
        var deltaExcludedRows = 0L
        var deltaInvalidRows = 0L
        var deltaReviewRows = 0L
        val deltaReasonCounts = linkedMapOf<String, Long>()
        var lastPublishedRows = 0L
        var lastProcessedRowNumber = task.lastCommittedRowNumber
        var lastCommittedRowNumber = task.lastCommittedRowNumber
        var lastPublishedAtMs = SystemClock.elapsedRealtime()

        suspend fun emitChunk(
            isTerminal: Boolean = false,
            failure: Exception? = null
        ) {
            if (!isTerminal && messages.isEmpty() &&
                deltaTotalRows == 0L && deltaExcludedRows == 0L &&
                deltaInvalidRows == 0L && deltaReviewRows == 0L && deltaReasonCounts.isEmpty()
            ) return

            sendChunk(
                SmsArchiveBatchChunk(
                    taskId = task.taskId,
                    // Ownership transfers to the consumer; the producer replaces this list
                    // after send and never mutates it, avoiding a second copy per batch.
                    messages = messages,
                    totalRows = deltaTotalRows,
                    excludedRows = deltaExcludedRows,
                    invalidRows = deltaInvalidRows,
                    reviewRows = deltaReviewRows,
                    rowReasonCounts = deltaReasonCounts.toMap(),
                    lastRowNumber = lastProcessedRowNumber,
                    isTerminal = isTerminal,
                    failure = failure
                )
            )
            lastCommittedRowNumber = lastProcessedRowNumber
            messages = ArrayList(BATCH_SIZE)
            deltaTotalRows = 0L
            deltaExcludedRows = 0L
            deltaInvalidRows = 0L
            deltaReviewRows = 0L
            deltaReasonCounts.clear()
        }

        suspend fun emitProgressChunk() {
            if (deltaTotalRows == 0L && deltaExcludedRows == 0L &&
                deltaInvalidRows == 0L && deltaReviewRows == 0L && deltaReasonCounts.isEmpty()
            ) return
            sendChunk(
                SmsArchiveBatchChunk(
                    taskId = task.taskId,
                    totalRows = deltaTotalRows,
                    excludedRows = deltaExcludedRows,
                    invalidRows = deltaInvalidRows,
                    reviewRows = deltaReviewRows,
                    rowReasonCounts = deltaReasonCounts.toMap(),
                    // Progress-only chunks must never checkpoint uncommitted message objects.
                    lastRowNumber = lastCommittedRowNumber
                )
            )
            deltaTotalRows = 0L
            deltaExcludedRows = 0L
            deltaInvalidRows = 0L
            deltaReviewRows = 0L
            deltaReasonCounts.clear()
        }

        try {
            val mappingList = Json.decodeFromString<List<SmsSheetImportMapping>>(task.mappingsJson)
            if (mappingList.size != 1) {
                throw SmsArchivePermanentReadException("يجب أن يحتوي تعيين ملف SMS على نموذج واحد فقط.")
            }
            val sheetMapping = mappingList.single()

            val reader = try {
                SmsStreamingReaderFactory.openWithDiskSpaceGuard(preparedTask.sourceFile, applicationContext.cacheDir, diskSpaceGuard = AndroidSmsSharedStringsDiskSpaceGuard(applicationContext))
            } catch (error: IllegalArgumentException) {
                throw SmsArchivePermanentReadException(error.message ?: "بنية ملف SMS غير صالحة.", error)
            }
            reader.use { openedReader ->
                val sheet = try {
                    openedReader.resolveValidatedSingleSheet(sheetMapping.sheetName, sheetMapping.sheetEntryPath)
                        ?: throw IllegalArgumentException("يجب أن يطابق ملف SMS الورقة الوحيدة التي اجتازت الفحص.")
                } catch (error: IllegalArgumentException) {
                    throw SmsArchivePermanentReadException(error.message ?: "تعذر قراءة ورقة ملف SMS الوحيدة.", error)
                }
                val importedAt = System.currentTimeMillis()
                val filterSettings = SmsImportFilter.Settings(
                    allowedSenders = task.allowedSenders.toSet(),
                    allowedPhrases = task.allowedPhrases.toSet(),
                    excludeKnownCarriers = task.excludeKnownCarriers,
                    excludeAdvertisements = task.excludeAdvertisements,
                    excludeMissedCallNotifications = task.excludeMissedCallNotifications
                )

                run {
                    val mapping = sheetMapping.toDomain()
                    try {
                        openedReader.forEachRow(sheet) { row ->
                            if (row.rowNumber <= task.lastCommittedRowNumber) {
                                true
                            } else if (
                                (sheetMapping.hasHeaderRow && row.rowNumber <= sheetMapping.headerRowNumber) ||
                                SmsColumnDetector.isRepeatedHeaderRow(row.cells, mapping)
                            ) {
                                true
                            } else {
                                val result = SmsImportPipeline.mapRow(
                                    row = row,
                                    mapping = mapping,
                                    archiveId = task.archiveId,
                                    sourceFileId = preparedTask.sourceFileId,
                                    importedAt = importedAt,
                                    filterSettings = filterSettings
                                )
                                // Count only rows whose mapping/normalization returned.
                                // If conversion throws, the row cursor and committed counters
                                // both stay before this row so a retry cannot double-count it.
                                totalRows++
                                deltaTotalRows++
                                SmsImportFailureReasons.record(deltaReasonCounts, result)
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

                                // Never advance the durable cursor beyond a row whose mapping
                                // or normalization threw before this producer classified it.
                                lastProcessedRowNumber = row.rowNumber
                                val nowMs = SystemClock.elapsedRealtime()
                                if (
                                    messages.size >= BATCH_SIZE ||
                                    totalRows - lastPublishedRows >= PROGRESS_INTERVAL ||
                                    nowMs - lastPublishedAtMs >= PROGRESS_INTERVAL_MS
                                ) {
                                    // A progress tick must not force a partial SQLCipher write.
                                    // Flush only full batches; send counters separately otherwise.
                                    if (messages.size >= BATCH_SIZE) {
                                        emitChunk()
                                    } else {
                                        emitProgressChunk()
                                    }
                                    lastPublishedRows = totalRows
                                    lastPublishedAtMs = nowMs
                                }
                                true
                            }
                        }
                    } catch (error: IllegalArgumentException) {
                        throw SmsArchivePermanentReadException(error.message ?: "بنية صفوف ملف SMS غير صالحة.", error)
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

    private fun logBatchMetrics(
        batchId: String, startedNanos: Long, rows: AtomicLong, candidates: AtomicLong, inserted: AtomicLong,
        chunks: AtomicLong, sendWaitNanos: AtomicLong, queueWaitNanos: AtomicLong, sqlNanos: AtomicLong,
        sqlTransactions: AtomicLong, sqlDurationsMs: List<Long>, peakHeapBytes: AtomicLong,
        producerElapsedNanos: AtomicLong, outcome: String, taskCount: Int
    ) {
        val elapsedNanos = (System.nanoTime() - startedNanos).coerceAtLeast(1L)
        val rowCount = rows.get()
        val rowsPerSecond = rowCount * 1_000_000_000.0 / elapsedNanos
        val insertedPerSecond = inserted.get() * 1_000_000_000.0 / elapsedNanos
        val filesPerMinute = taskCount * 60_000_000_000.0 / elapsedNanos
        val rate = String.format(java.util.Locale.ROOT, "%.1f", rowsPerSecond)
        val insertedRate = String.format(java.util.Locale.ROOT, "%.1f", insertedPerSecond)
        val filesRate = String.format(java.util.Locale.ROOT, "%.2f", filesPerMinute)
        val sortedDurations = sqlDurationsMs.sorted()
        val sqlP50Ms = percentile(sortedDurations, 0.50)
        val sqlP95Ms = percentile(sortedDurations, 0.95)
        Log.i(METRICS_TAG, "batch=" + batchId + " outcome=" + outcome + " files=" + taskCount +
            " filesPerMin=" + filesRate + " rows=" + rowCount +
            " rowsPerSec=" + rate + " insertedPerSec=" + insertedRate +
            " candidates=" + candidates.get() + " inserted=" + inserted.get() +
            " chunks=" + chunks.get() + " sqlTransactions=" + sqlTransactions.get() +
            " sqlMs=" + sqlNanos.get() / 1_000_000L + " sqlP50Ms=" + sqlP50Ms + " sqlP95Ms=" + sqlP95Ms +
            " sendWaitMs=" + sendWaitNanos.get() / 1_000_000L +
            " queueWaitMs=" + queueWaitNanos.get() / 1_000_000L +
            " peakHeapBytes=" + peakHeapBytes.get() +
            " producerElapsedMs=" + producerElapsedNanos.get() / 1_000_000L +
            " wallMs=" + elapsedNanos / 1_000_000L)
    }

    private fun percentile(sorted: List<Long>, fraction: Double): Long {
        if (sorted.isEmpty()) return 0L
        val index = kotlin.math.ceil((sorted.size - 1) * fraction).toInt().coerceIn(sorted.indices)
        return sorted[index]
    }

    private fun archiveTotalElapsedMs(archiveStartedAtEpochMs: Long): Long =
        if (archiveStartedAtEpochMs > 0L) {
            (System.currentTimeMillis() - archiveStartedAtEpochMs).coerceAtLeast(0L)
        } else {
            -1L
        }

    private fun batchSuccessResult(
        manifest: SmsArchiveImportBatchManifest,
        sqlCipherElapsedMs: Long = -1L,
        workerElapsedMs: Long = -1L,
        archiveTotalElapsedMs: Long = -1L
    ): Result {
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
                KEY_SQLCIPHER_MS to sqlCipherElapsedMs,
                KEY_WORKER_MS to workerElapsedMs,
                KEY_ARCHIVE_TOTAL_MS to archiveTotalElapsedMs,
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
        journal: SmsArchiveImportTaskJournal
    ): TaskOutcome {
        // Load the durable task first. Preflight failures must not consume a file-read attempt.
        var task = journal.get(taskId)
            ?: return TaskOutcome(Result.failure(workDataOf(KEY_ERROR to "بيانات مهمة أرشيف الرسائل غير موجودة.")))
        // Capture before a newly assigned source ID is saved and the incremented task is reloaded.
        val shouldDetectSourceRowReplay = task.sourceFileId != null
        val sourceFile = File(task.stagedFilePath)
        val app = applicationContext as? DaleelApplication
            ?: return TaskOutcome(Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق.")))
        val database = app.container.databaseManager.getDatabase()
        val dao = database.smsArchiveDao()
        if (isExcludedSmsImportFileName(task.fileName) ||
            !SmsStreamingReaderFactory.isSupportedExtension(task.fileName)
        ) {
            task.sourceFileId?.let { sourceId ->
                // A legacy/retried task can already have committed partial rows. Enforce the
                // filename exclusion at execution time and clear those rows before skipping it.
                dao.deleteMessagesForSourceFile(sourceId)
                dao.updateFileStats(sourceId, 0, 0, 0, 0, 0, "SKIPPED")
            }
            sourceFile.delete()
            if (task.batchId == null) journal.delete(taskId)
            val output = workDataOf(
                KEY_ERROR to "تم تجاوز الملف قبل فحص محتواه: اسم الملف مستبعد أو امتداده غير مدعوم.",
                KEY_SKIP_FILE to true,
                KEY_FILE_NAME to task.fileName,
                KEY_IMPORTED_ROWS to 0L,
                KEY_TOTAL_ROWS to 0L
            )
            return TaskOutcome(Result.success(output), output)
        }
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
        // Keep counters outside try so the outer catch can persist accurate failure diagnostics.
        var totalRows = 0L
        var excludedRows = 0L
        var invalidRows = 0L
        var reviewRows = 0L
        val rowReasonCounts = SmsImportFailureReasons.decode(task.committedRowReasonCountsJson)
        var duplicateRows = 0L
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

            val mappingList = Json.decodeFromString<List<SmsSheetImportMapping>>(task.mappingsJson)
            if (mappingList.size != 1) {
                throw SmsArchivePermanentReadException("يجب أن يحتوي تعيين ملف SMS على نموذج واحد فقط.")
            }
            val sheetImportMapping = mappingList.single()
            val archiveOwnerPhone = withPersistenceFailure { dao.getArchive(task.archiveId)?.ownerPhone }
            var batch = ArrayList<SmsMessageEntity>(BATCH_SIZE)
            val importedAt = System.currentTimeMillis()
            val filterSettings = SmsImportFilter.Settings(
                allowedSenders = task.allowedSenders.toSet(),
                allowedPhrases = task.allowedPhrases.toSet(),
                excludeKnownCarriers = task.excludeKnownCarriers,
                excludeAdvertisements = task.excludeAdvertisements,
                excludeMissedCallNotifications = task.excludeMissedCallNotifications
            )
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

            // Count only after the staged source, archive, mapping and SQLCipher preflight
            // are ready; the Worker retry counter still bounds failures before this point.
            task = journal.incrementAttemptCount(taskId)
                ?: return TaskOutcome(Result.failure(workDataOf(KEY_ERROR to "تعذر تحديث محاولة استيراد ملف SMS.")))
            val openedReader = try {
                SmsStreamingReaderFactory.openWithDiskSpaceGuard(sourceFile, applicationContext.cacheDir, diskSpaceGuard = AndroidSmsSharedStringsDiskSpaceGuard(applicationContext))
            } catch (error: IllegalArgumentException) {
                // Signature, extension and package validation belongs to this source boundary.
                // Mapping/Room IllegalArgumentException elsewhere must never skip a valid file.
                throw SmsArchivePermanentReadException(error.message ?: "بنية ملف SMS غير صالحة.", error)
            }
            openedReader.use { reader ->
                val sheet = try {
                    reader.resolveValidatedSingleSheet(sheetImportMapping.sheetName, sheetImportMapping.sheetEntryPath)
                        ?: throw IllegalArgumentException("يجب أن يطابق ملف SMS الورقة الوحيدة التي اجتازت الفحص.")
                } catch (error: IllegalArgumentException) {
                    throw SmsArchivePermanentReadException(error.message ?: "تعذر قراءة ورقة ملف SMS الوحيدة.", error)
                }
                val sheetMapping = sheetImportMapping.toDomain()
                run {
                    try {
                        reader.forEachRow(sheet) { row ->
                            if ((sheetImportMapping.hasHeaderRow && row.rowNumber <= sheetImportMapping.headerRowNumber) || SmsColumnDetector.isRepeatedHeaderRow(row.cells)) {
                                true
                            } else {
                                totalRows++
                                val result = SmsImportPipeline.mapRow(
                                    row = row,
                                    mapping = sheetMapping,
                                    archiveId = task.archiveId,
                                    sourceFileId = resolvedSourceFileId,
                                    importedAt = importedAt,
                                    filterSettings = filterSettings
                                )
                                SmsImportFailureReasons.record(rowReasonCounts, result)
                                when {
                                    result.excluded -> excludedRows++
                                    result.message != null -> {
                                        if (result.needsReview) reviewRows++
                                        batch.add(result.message)
                                        if (batch.size >= BATCH_SIZE) {
                                            val batchResult = withPersistenceFailure {
                                                dao.insertMessagesDeduplicatedFast(
                                                database,
                                                batch,
                                                archiveOwnerPhone,
                                                detectSourceRowReplay = shouldDetectSourceRowReplay
                                            )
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
                        throw SmsArchivePermanentReadException(error.message ?: "بنية صفوف ملف SMS غير صالحة.", error)
                    }
                    if (batch.isNotEmpty()) {
                        val batchResult = withPersistenceFailure {
                            dao.insertMessagesDeduplicatedFast(
                                database,
                                batch,
                                archiveOwnerPhone,
                                detectSourceRowReplay = shouldDetectSourceRowReplay
                            )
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
                        withPersistenceFailure { dao.updateFileRowReasonCounts(resolvedSourceFileId, SmsImportFailureReasons.encode(rowReasonCounts)) }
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
                withPersistenceFailure { dao.updateFileRowReasonCounts(resolvedSourceFileId, SmsImportFailureReasons.encode(rowReasonCounts)) }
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
                        dao.updateFileStats(failedFileId, totalRows, dao.countMessagesForSourceFile(failedFileId),
                            excludedRows, invalidRows, reviewRows, "FAILED")
                        dao.touchArchive(task.archiveId, System.currentTimeMillis())
                    }.fold(onSuccess = {}, onFailure = {})
                }
                // Preserve the staged source and journal; failure is never reported as a successful skip.
                val output = workDataOf(
                    KEY_ERROR to (error.message ?: "تعذر قراءة ملف Excel."),
                    KEY_FILE_NAME to task.fileName,
                    KEY_IMPORTED_ROWS to 0L,
                    KEY_TOTAL_ROWS to totalRows
                )
                return TaskOutcome(Result.failure(output), output)
            }
            if (task.attemptCount <= MAX_RETRIES && runAttemptCount < MAX_BATCH_RETRIES) {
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
                // The current file-read attempt was recorded immediately before opening the reader.
                rowReasonCounts.clear()
                return TaskOutcome(Result.retry())
            } else {
                sourceFileId?.let { failedFileId ->
                    runCatching {
                        dao.updateFileStats(failedFileId, totalRows, dao.countMessagesForSourceFile(failedFileId),
                            excludedRows, invalidRows, reviewRows, "FAILED")
                        dao.touchArchive(task.archiveId, System.currentTimeMillis())
                    }.fold(onSuccess = {}, onFailure = {})
                }
                val output = workDataOf(
                    KEY_ERROR to (error.message ?: "فشل الاستيراد بعد استنفاد المحاولات؛ بقي الملف المرحلي وسجل الاستعادة محفوظين."),
                    KEY_FILE_NAME to task.fileName,
                    KEY_IMPORTED_ROWS to 0L,
                    KEY_TOTAL_ROWS to totalRows
                )
                return TaskOutcome(Result.failure(output), output)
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
        const val KEY_SQLCIPHER_MS = "sms_archive_sqlcipher_elapsed_ms"
        const val KEY_WORKER_MS = "sms_archive_worker_elapsed_ms"
        const val KEY_ARCHIVE_TOTAL_MS = "sms_archive_total_elapsed_ms"
        const val KEY_ARCHIVE_STARTED_AT_EPOCH_MS = "sms_archive_started_at_epoch_ms"
        const val KEY_DUPLICATE_ROWS = "sms_archive_duplicate_rows"
        const val KEY_EXCLUDED_ROWS = "sms_archive_excluded_rows"
        const val KEY_INVALID_ROWS = "sms_archive_invalid_rows"
        const val KEY_REVIEW_ROWS = "sms_archive_review_rows"
        const val KEY_FILE_NAME = "sms_archive_file_name"
        const val KEY_DUPLICATE_SOURCE = "sms_archive_duplicate_source"
        private const val SOURCE_HASH_LOOKUP_CHUNK_SIZE = 500
        private const val CHANNEL_ID = "sms_archive_import"
        private const val METRICS_TAG = "SmsArchiveImportMetrics"
        private const val NOTIFICATION_ID = 4207
        internal const val BATCH_SIZE = 2_000
        private const val PROGRESS_INTERVAL = 2_000L
        private const val PROGRESS_INTERVAL_MS = 350L
        private const val UI_PROGRESS_INTERVAL_MS = 350L
        private const val FOREGROUND_UPDATE_INTERVAL_MS = 500L
        private const val MAX_RETRIES = 4
        private const val MAX_BATCH_RETRIES = 4
    }
}
