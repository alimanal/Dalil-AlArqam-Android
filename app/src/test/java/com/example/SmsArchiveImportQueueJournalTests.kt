package com.example

import com.example.domain.sms.SmsArchiveImportTask
import com.example.domain.sms.SmsArchiveImportTaskJournal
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
}
