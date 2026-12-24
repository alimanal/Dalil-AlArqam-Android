package com.example

import com.example.domain.sms.SmsArchiveImportTask
import com.example.domain.sms.SmsArchiveImportTaskJournal
import com.example.domain.sms.SmsArchiveImportTaskResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsArchiveImportQueueJournalTests {
    @Test
    fun durableBatchJournalRestoresOriginalOrderAndRemainingTasksAfterOneCompletes() {
        val context = RuntimeEnvironment.getApplication()
        val journal = SmsArchiveImportTaskJournal(context)
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..3).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = index.toLong(),
                fileName = "message-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("stage-$index.xlsx").absolutePath,
                contentHash = "hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 3
            )
        }
        try {
            // Incomplete task records are not visible as a runnable batch until
            // the complete ordered manifest is atomically published.
            journal.save(tasks.first())
            assertTrue(journal.getBatch(batchId).isEmpty())
            journal.saveBatch(tasks.reversed())
            assertEquals(listOf(1, 2, 3), journal.getBatch(batchId).map { it.batchIndex })

            journal.recordTaskCompletion(
                batchId,
                tasks.first().taskId,
                SmsArchiveImportTaskResult(importedFiles = 1, importedRows = 18, totalRows = 20)
            )
            // A completed worker deletes only its own journal record. A new worker
            // attempt therefore resumes the remaining files in their original order.
            journal.delete(tasks.first().taskId)
            val remaining = journal.getBatch(batchId)
            assertEquals(listOf(2, 3), remaining.map { it.batchIndex })
            assertEquals(3, remaining.first().batchCount)
            assertTrue(remaining.all { it.batchId == batchId })
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }
    @Test
    fun attemptCountsAreIndependentPerTaskAndPersistAcrossJournalInstances() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..2).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = index.toLong(),
                fileName = "retry-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("retry-stage-$index.xlsx").absolutePath,
                contentHash = "retry-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 2
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            journal.saveBatch(tasks)
            repeat(4) {
                assertEquals(it + 1, journal.incrementAttemptCount(tasks.first().taskId)?.attemptCount)
            }

            // Reopening the journal simulates a new worker/process; task 2 has not
            // inherited task 1's retry budget.
            val restoredJournal = SmsArchiveImportTaskJournal(context)
            assertEquals(4, restoredJournal.get(tasks.first().taskId)?.attemptCount)
            assertEquals(0, restoredJournal.get(tasks.last().taskId)?.attemptCount)
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }

    @Test
    fun cumulativeBatchStatisticsSurviveRestartAndFinalTaskCheckpointIsIdempotent() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..3).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = index.toLong(),
                fileName = "stats-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("stats-stage-$index.xlsx").absolutePath,
                contentHash = "stats-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 3
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            journal.saveBatch(tasks)
            journal.recordTaskCompletion(
                batchId,
                tasks[0].taskId,
                SmsArchiveImportTaskResult(
                    importedFiles = 1,
                    importedRows = 100,
                    totalRows = 120,
                    excludedRows = 10,
                    invalidRows = 5,
                    reviewRows = 2,
                    lastFileName = tasks[0].fileName,
                    duplicateRows = 20
                )
            )
            journal.delete(tasks[0].taskId)

            val afterFirstFile = SmsArchiveImportTaskJournal(context)
                .getBatchManifest(batchId)!!
            assertEquals(1, afterFirstFile.importedFiles)
            assertEquals(100L, afterFirstFile.importedRows)
            assertEquals(20L, afterFirstFile.duplicateRows)
            assertEquals(120L, afterFirstFile.totalRows)
            assertEquals(1, afterFirstFile.completedTaskIds.size)
            assertEquals(false, afterFirstFile.isComplete)

            // Replaying the same durable completion must not add its counters twice.
            SmsArchiveImportTaskJournal(context).recordTaskCompletion(
                batchId,
                tasks[0].taskId,
                SmsArchiveImportTaskResult(importedFiles = 1, importedRows = 100, totalRows = 120)
            )
            val afterReplay = SmsArchiveImportTaskJournal(context).getBatchManifest(batchId)!!
            assertEquals(1, afterReplay.importedFiles)
            assertEquals(100L, afterReplay.importedRows)

            SmsArchiveImportTaskJournal(context).recordTaskCompletion(
                batchId,
                tasks[1].taskId,
                SmsArchiveImportTaskResult(
                    duplicateFiles = 1,
                    duplicateRows = 12,
                    lastFileName = tasks[1].fileName
                )
            )
            journal.delete(tasks[1].taskId)
            val afterSecondFile = SmsArchiveImportTaskJournal(context).getBatchManifest(batchId)!!
            assertEquals(1, afterSecondFile.duplicateFiles)
            assertEquals(32L, afterSecondFile.duplicateRows)
            assertEquals(2, afterSecondFile.completedTaskIds.size)
            assertEquals(tasks[1].fileName, afterSecondFile.lastFileName)

            SmsArchiveImportTaskJournal(context).recordTaskCompletion(
                batchId,
                tasks[2].taskId,
                SmsArchiveImportTaskResult(
                    skippedFiles = 1,
                    skippedIssue = "stats-3.xlsx: ملف تالف",
                    lastFileName = tasks[2].fileName
                )
            )
            journal.delete(tasks[2].taskId)

            // New journal instance represents process recreation after the final file
            // was checkpointed but before WorkManager received Result.success().
            val restored = SmsArchiveImportTaskJournal(context).getBatchManifest(batchId)!!
            assertEquals(true, restored.isComplete)
            assertEquals(listOf(tasks[0].taskId, tasks[1].taskId, tasks[2].taskId), restored.completedTaskIds)
            assertEquals(1, restored.importedFiles)
            assertEquals(1, restored.duplicateFiles)
            assertEquals(1, restored.skippedFiles)
            assertEquals(100L, restored.importedRows)
            assertEquals(32L, restored.duplicateRows)
            assertEquals(120L, restored.totalRows)
            assertEquals(10L, restored.excludedRows)
            assertEquals(5L, restored.invalidRows)
            assertEquals(2L, restored.reviewRows)
            assertEquals(listOf("stats-3.xlsx: ملف تالف"), restored.skippedIssues)
            assertEquals(tasks[2].fileName, restored.lastFileName)
            assertTrue(restored.completedTaskIds.size == restored.taskIds.size)
            assertEquals(false, restored.resultAcknowledged)
            assertTrue(journal.getPendingBatchIds().contains(batchId))

            // Keep the complete manifest recoverable until WorkManager's terminal
            // success is observed, then acknowledge and retire it.
            journal.markBatchResultAcknowledged(batchId)
            assertEquals(true, journal.getBatchManifest(batchId)?.resultAcknowledged)
            assertTrue(!journal.getPendingBatchIds().contains(batchId))
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }

    @Test
    fun persistedProgressWatermarkNeverRegressesAcrossWorkerRetry() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..4).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = 99L,
                fileName = "progress-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("progress-stage-$index.xlsx").absolutePath,
                contentHash = "progress-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 4
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            journal.saveBatch(tasks)
            // Model two tasks whose durable completion checkpoints were committed before
            // the retry. The progress watermark must survive a lower replayed snapshot.
            repeat(2) { index ->
                journal.recordTaskCompletion(
                    batchId = batchId,
                    taskId = tasks[index].taskId,
                    result = SmsArchiveImportTaskResult(
                        importedFiles = 1,
                        importedRows = 2_250L,
                        duplicateRows = 50L,
                        totalRows = 2_400L
                    )
                )
            }
            val high = journal.recordProgressWatermark(
                batchId,
                com.example.domain.sms.SmsArchiveProgressSnapshot(
                    completedFiles = 2,
                    totalFiles = 4,
                    totalRows = 4_800,
                    importedRows = 4_500,
                    duplicateRows = 100
                )
            )
            assertEquals(2, high.progressCompletedFiles)
            assertEquals(4_800L, high.progressTotalRows)

            // Simulate a new WorkManager attempt replaying rows from the beginning.
            val retry = SmsArchiveImportTaskJournal(context).recordProgressWatermark(
                batchId,
                com.example.domain.sms.SmsArchiveProgressSnapshot(
                    completedFiles = 1,
                    totalFiles = 4,
                    totalRows = 120,
                    importedRows = 90,
                    duplicateRows = 2
                )
            )
            assertEquals(2, retry.progressCompletedFiles)
            assertEquals(4_800L, retry.progressTotalRows)
            assertEquals(4_500L, retry.progressImportedRows)
            assertEquals(100L, retry.progressDuplicateRows)

            val afterCompletion = journal.recordTaskCompletion(
                batchId,
                tasks[2].taskId,
                SmsArchiveImportTaskResult(importedFiles = 1, importedRows = 20, totalRows = 20)
            )
            assertEquals(3, afterCompletion.progressCompletedFiles)
            assertEquals(4_820L, afterCompletion.progressTotalRows)
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }

}
