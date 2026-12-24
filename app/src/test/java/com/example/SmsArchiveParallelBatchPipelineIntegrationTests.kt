package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.dao.SmsArchiveDuplicateIndex
import com.example.data.db.dao.insertMessagesDeduplicatedFast
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.sms.SmsArchiveParallelBatchPipeline
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsArchiveParallelBatchPipelineIntegrationTests {

    private data class ProducedChunk(
        val messages: List<SmsMessageEntity>
    )

    @Test
    fun fourProducersFeedOneRoomWriterAndSharedDuplicateIndexAcrossSources() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()

        try {
            val dao = database.smsArchiveDao()
            val ownerPhone = "+967771234567"
            val archiveId = dao.insertArchive(
                SmsArchiveEntity(
                    name = "اختبار خط الأرشفة المتوازي",
                    ownerName = "اختبار",
                    ownerPhone = ownerPhone,
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            val sourceFileIds = (0 until SmsArchiveParallelBatchPipeline.PRODUCER_COUNT).map { index ->
                dao.insertArchiveFile(
                    SmsArchiveFileEntity(
                        archiveId = archiveId,
                        fileName = "parallel-$index.xlsx",
                        contentHash = "parallel-content-$index",
                        importedAt = index.toLong() + 1L,
                        status = "IMPORTING"
                    )
                )
            }
            val duplicateIndex = SmsArchiveDuplicateIndex(
                archiveId = archiveId,
                ownerPhone = ownerPhone,
                existing = dao.loadArchiveDuplicateKeys(archiveId)
            )

            val activeProducers = AtomicInteger()
            val maximumProducers = AtomicInteger()
            val activeConsumers = AtomicInteger()
            val maximumConsumers = AtomicInteger()
            val consumedSourceIds = ConcurrentLinkedQueue<Long>()
            val insertedRows = AtomicInteger()
            val duplicateRows = AtomicInteger()

            SmsArchiveParallelBatchPipeline.run(
                items = sourceFileIds,
                producer = { sourceFileId, emit ->
                    val active = activeProducers.incrementAndGet()
                    maximumProducers.updateAndGet { previous -> maxOf(previous, active) }
                    try {
                        // Keep all four producers active together to verify the configured fan-out.
                        delay(60L)
                        val message = SmsMessageEntity(
                            archiveId = archiveId,
                            sourceFileId = sourceFileId,
                            sheetName = "Messages",
                            rowNumber = 1L,
                            senderRaw = ownerPhone,
                            receiverRaw = "+967770000001",
                            senderNormalized = ownerPhone,
                            receiverNormalized = "+967770000001",
                            body = "نص رسالة واحد مكرر بين المصادر",
                            timestampMs = 1_800_000_000_000L,
                            importedAt = 1_800_000_000_100L
                        )
                        emit(ProducedChunk(listOf(message)))
                    } finally {
                        activeProducers.decrementAndGet()
                    }
                },
                consume = { chunk ->
                    val active = activeConsumers.incrementAndGet()
                    maximumConsumers.updateAndGet { previous -> maxOf(previous, active) }
                    try {
                        val result = dao.insertMessagesDeduplicatedFast(
                            database = database,
                            messages = chunk.messages,
                            ownerPhone = ownerPhone,
                            duplicateIndex = duplicateIndex
                        )
                        insertedRows.addAndGet(result.inserted)
                        duplicateRows.addAndGet(
                            result.duplicateInBatch +
                                result.duplicateInArchive +
                                result.ignoredSourceRowConflicts
                        )
                        consumedSourceIds += chunk.messages.single().sourceFileId
                    } finally {
                        activeConsumers.decrementAndGet()
                    }
                }
            )

            assertEquals(4, SmsArchiveParallelBatchPipeline.PRODUCER_COUNT)
            assertEquals(8, SmsArchiveParallelBatchPipeline.CHANNEL_CAPACITY)
            assertEquals(
                "All four producers should overlap before emitting their chunks.",
                4,
                maximumProducers.get()
            )
            assertEquals("The SQL/Room consumer must never run concurrently.", 1, maximumConsumers.get())
            assertEquals(sourceFileIds.toSet(), consumedSourceIds.toSet())
            assertEquals("Only one canonical SMS identity may be stored.", 1, insertedRows.get())
            assertEquals("The other source rows must be counted as duplicates.", 3, duplicateRows.get())
            assertEquals(1L, dao.countArchiveMessages(archiveId))
        } finally {
            database.close()
        }
    }
}
