package com.example

import com.example.domain.sms.SmsArchiveImportTask
import com.example.domain.sms.SmsArchiveImportTaskJournal
import com.example.domain.sms.SmsArchiveImportTaskResult
import com.example.domain.sms.SmsArchiveProgressSnapshot
import com.example.domain.sms.SmsArchiveParallelBatchPipeline
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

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
    fun completionIdsAppendWithoutRewritingManifestAndRecoverAfterWorkerRestart() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..100).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = 99L,
                fileName = "append-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("append-stage-$index.xlsx").absolutePath,
                contentHash = "append-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 100
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        val journalDirectory = context.filesDir.resolve("sms-archive-import-journal")
        val manifestFile = journalDirectory.resolve("$batchId.batch.json")
        val logFile = journalDirectory.resolve("$batchId.completed_ids.log")
        try {
            journal.saveBatch(tasks)
            val initialManifestBytes = manifestFile.readBytes()
            tasks.dropLast(1).forEachIndexed { index, task ->
                journal.recordTaskCompletion(
                    batchId,
                    task.taskId,
                    SmsArchiveImportTaskResult(
                        importedFiles = 1,
                        importedRows = (index + 1).toLong(),
                        totalRows = (index + 1).toLong(),
                        lastFileName = task.fileName
                    )
                )
            }

            assertTrue("The initial manifest must remain unchanged during per-file checkpoints.",
                initialManifestBytes.contentEquals(manifestFile.readBytes()))
            assertEquals(99, logFile.readLines().size)

            // A new journal object simulates process death and worker recreation.
            val restoredJournal = SmsArchiveImportTaskJournal(context)
            val recovered = restoredJournal.getBatchManifest(batchId)!!
            assertEquals(99, recovered.completedTaskIds.size)
            assertEquals((1L..99L).sum(), recovered.importedRows)
            assertEquals(false, recovered.isComplete)

            restoredJournal.recordTaskCompletion(
                batchId,
                tasks.last().taskId,
                SmsArchiveImportTaskResult(
                    importedFiles = 1,
                    importedRows = 100,
                    totalRows = 100,
                    lastFileName = tasks.last().fileName
                )
            )
            val finalManifest = SmsArchiveImportTaskJournal(context).getBatchManifest(batchId)!!
            assertEquals(100, finalManifest.completedTaskIds.size)
            assertEquals(5050L, finalManifest.importedRows)
            assertEquals(true, finalManifest.isComplete)
            assertTrue("Only the final checkpoint should replace the manifest.", !initialManifestBytes.contentEquals(manifestFile.readBytes()))
            assertEquals(100, logFile.readLines().size)
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }

    @Test
    fun queuedFilesDoNotConsumeRetryAttemptsBeforeAProducerStartsThem() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..5).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = 401L,
                fileName = "queued-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("queued-stage-$index.xlsx").absolutePath,
                contentHash = "queued-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 5
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        val firstWaveStarted = CountDownLatch(4)
        val releaseFirstWave = CountDownLatch(1)
        val startedIds = ConcurrentLinkedQueue<String>()
        try {
            journal.saveBatch(tasks)
            val pipeline = async(Dispatchers.IO) {
                SmsArchiveParallelBatchPipeline.run(
                    items = tasks,
                    producer = { task, emit ->
                        journal.incrementAttemptCount(task.taskId)
                            ?: error("Missing task journal: ${task.taskId}")
                        startedIds += task.taskId
                        firstWaveStarted.countDown()
                        check(releaseFirstWave.await(10, TimeUnit.SECONDS))
                        emit(task.taskId)
                    },
                    consume = {}
                )
            }

            val fourStarted = withContext(Dispatchers.IO) {
                firstWaveStarted.await(10, TimeUnit.SECONDS)
            }
            assertTrue("Exactly four producer slots should start before the fifth file is dequeued.", fourStarted)
            assertEquals(4, startedIds.size)
            val queuedTask = tasks.single { it.taskId !in startedIds }
            assertEquals(
                "A file still waiting in the producer queue must not consume an attempt.",
                0,
                journal.get(queuedTask.taskId)?.attemptCount
            )

            releaseFirstWave.countDown()
            pipeline.await()
            assertEquals(tasks.size, tasks.count { journal.get(it.taskId)?.attemptCount == 1 })
        } finally {
            releaseFirstWave.countDown()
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
            assertEquals(tasks.map { it.taskId }, restored.completedTaskIds)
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
    fun corruptedProgressCheckpointIsNotSilentlyResetToZero() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val task = SmsArchiveImportTask(
            taskId = UUID.randomUUID().toString(),
            archiveId = 301L,
            fileName = "corrupt-progress.xlsx",
            stagedFilePath = context.filesDir.resolve("corrupt-progress-stage.xlsx").absolutePath,
            contentHash = "corrupt-progress-hash",
            mappingsJson = "[]",
            batchId = batchId,
            batchIndex = 1,
            batchCount = 1
        )
        val journal = SmsArchiveImportTaskJournal(context)
        val checkpoint = context.filesDir.resolve("sms-archive-import-journal/$batchId.progress.json")
        try {
            journal.saveBatch(listOf(task))
            journal.updateProgressHighWater(
                batchId,
                SmsArchiveProgressSnapshot(totalRows = 500, importedRows = 420)
            )
            checkpoint.writeText(
                """{"batchId":"different-batch","totalRows":1,"importedRows":1}""",
                Charsets.UTF_8
            )

            var rejected = false
            try {
                SmsArchiveImportTaskJournal(context).getProgressHighWater(batchId)
            } catch (error: IllegalArgumentException) {
                rejected = error.message.orEmpty().contains("لا يطابق معرّف الدفعة")
            }
            assertTrue(
                "A mismatched checkpoint must fail explicitly instead of resetting visible progress to zero.",
                rejected
            )
        } finally {
            task.let { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }

    @Test
    fun progressHighWaterSurvivesRetryWithoutDoubleCountingRecoveredTaskResults() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..2).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = 300L,
                fileName = "progress-$index.xlsx",
                stagedFilePath = context.filesDir.resolve("progress-stage-$index.xlsx").absolutePath,
                contentHash = "progress-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 2
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            journal.saveBatch(tasks)
            journal.recordTaskCompletion(
                batchId,
                tasks.first().taskId,
                SmsArchiveImportTaskResult(
                    importedFiles = 1,
                    importedRows = 10,
                    totalRows = 25,
                    excludedRows = 5,
                    lastFileName = tasks.first().fileName
                )
            )

            val visible = SmsArchiveProgressSnapshot(
                totalRows = 350,
                importedRows = 280,
                duplicateRows = 20,
                excludedRows = 30,
                invalidRows = 10,
                reviewRows = 10
            )
            assertEquals(visible, journal.updateProgressHighWater(batchId, visible))
            assertEquals(
                "A stale snapshot from a restarted/rolled-back parser must not lower visible progress.",
                visible,
                journal.updateProgressHighWater(
                    batchId,
                    SmsArchiveProgressSnapshot(totalRows = 120, importedRows = 80)
                )
            )

            // Simulate process death: result records rebuild the manifest, while the
            // independent sidecar restores the last user-visible progress snapshot.
            val restoredJournal = SmsArchiveImportTaskJournal(context)
            val recovered = restoredJournal.getBatchManifest(batchId)!!
            assertEquals(1, recovered.importedFiles)
            assertEquals(10L, recovered.importedRows)
            assertEquals(25L, recovered.totalRows)
            assertEquals(5L, recovered.excludedRows)
            assertEquals(visible, restoredJournal.getProgressHighWater(batchId))

            restoredJournal.recordTaskCompletion(
                batchId,
                tasks.last().taskId,
                SmsArchiveImportTaskResult(
                    importedFiles = 1,
                    importedRows = 20,
                    totalRows = 40,
                    lastFileName = tasks.last().fileName
                )
            )
            val completedJournal = SmsArchiveImportTaskJournal(context)
            val completed = completedJournal.getBatchManifest(batchId)!!
            assertEquals(2, completed.importedFiles)
            assertEquals(30L, completed.importedRows)
            assertEquals(65L, completed.totalRows)
            assertEquals(visible, completedJournal.getProgressHighWater(batchId))
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }


    @Test
    fun explicitPausedBatchRetryResetsOnlyUnfinishedAttemptBudgetAndKeepsRowCheckpoint() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = UUID.randomUUID().toString()
        val tasks = (1..2).map { index ->
            SmsArchiveImportTask(
                taskId = UUID.randomUUID().toString(),
                archiveId = 890L + index,
                fileName = "paused-retry-$index.xlsx",
                stagedFilePath = context.cacheDir.resolve("paused-retry-$index.xlsx").absolutePath,
                contentHash = "paused-retry-hash-$index",
                mappingsJson = "[]",
                batchId = batchId,
                batchIndex = index,
                batchCount = 2
            )
        }
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            journal.saveBatch(tasks)
            repeat(3) { journal.incrementAttemptCount(tasks.first().taskId) }
            repeat(4) { journal.incrementAttemptCount(tasks.last().taskId) }
            journal.save(
                journal.get(tasks.last().taskId)!!.copy(
                    lastCommittedRowNumber = 12_345L,
                    committedTotalRows = 12_345L,
                    committedInsertedRows = 9_876L,
                    committedDuplicateRows = 2_469L
                )
            )
            journal.recordTaskCompletion(
                batchId,
                tasks.first().taskId,
                SmsArchiveImportTaskResult(importedFiles = 1, importedRows = 10, totalRows = 10)
            )
            journal.pauseBatch(batchId, "Injected transient storage failure")

            val resumed = SmsArchiveImportTaskJournal(context).preparePausedBatchForRetry(batchId)
            assertNull(resumed.pausedFailure)
            assertEquals(1, resumed.completedTaskIds.size)
            assertEquals(3, journal.get(tasks.first().taskId)!!.attemptCount)
            val pending = SmsArchiveImportTaskJournal(context).get(tasks.last().taskId)!!
            assertEquals(0, pending.attemptCount)
            assertEquals(12_345L, pending.lastCommittedRowNumber)
            assertEquals(12_345L, pending.committedTotalRows)
            assertEquals(9_876L, pending.committedInsertedRows)
            assertEquals(2_469L, pending.committedDuplicateRows)
            assertTrue(batchId in SmsArchiveImportTaskJournal(context).getPendingBatchIds())
            assertFalse(batchId in SmsArchiveImportTaskJournal(context).getPausedBatchIds())
        } finally {
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
        }
    }

    @Test
    fun durableRowCheckpointAndCommittedCountersSurviveJournalReopen() {
        val context = RuntimeEnvironment.getApplication()
        val batchId = "durable-row-checkpoint-${System.nanoTime()}"
        val taskId = "durable-row-task-${System.nanoTime()}"
        val task = SmsArchiveImportTask(
            taskId = taskId,
            archiveId = 778L,
            fileName = "durable-row-checkpoint.xlsx",
            stagedFilePath = context.cacheDir.resolve("durable-row-checkpoint.xlsx").absolutePath,
            contentHash = "durable-row-checkpoint-hash",
            mappingsJson = "[]",
            batchId = batchId,
            sourceFileId = 779L
        )
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            journal.saveBatch(listOf(task))
            journal.save(
                task.copy(
                    lastCommittedRowNumber = 2_000L,
                    committedTotalRows = 2_000L,
                    committedExcludedRows = 40L,
                    committedInvalidRows = 8L,
                    committedReviewRows = 12L,
                    committedInsertedRows = 1_700L,
                    committedDuplicateRows = 240L
                )
            )

            val recovered = SmsArchiveImportTaskJournal(context).get(taskId)!!
            assertEquals(2_000L, recovered.lastCommittedRowNumber)
            assertEquals(2_000L, recovered.committedTotalRows)
            assertEquals(40L, recovered.committedExcludedRows)
            assertEquals(8L, recovered.committedInvalidRows)
            assertEquals(12L, recovered.committedReviewRows)
            assertEquals(1_700L, recovered.committedInsertedRows)
            assertEquals(240L, recovered.committedDuplicateRows)
        } finally {
            journal.delete(taskId)
            journal.deleteBatch(batchId)
        }
    }

}
