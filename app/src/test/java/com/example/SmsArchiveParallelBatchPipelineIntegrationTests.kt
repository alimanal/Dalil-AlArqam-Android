package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.dao.insertMessagesDeduplicatedFast
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.sms.SmsArchiveParallelBatchPipeline
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
    fun retryReplayDoesNotInflateArchiveDuplicatesButOtherSourcesStillDo() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            val archiveId = dao.insertArchive(
                SmsArchiveEntity(
                    name = "اختبار إعادة المحاولة",
                    ownerName = "اختبار",
                    ownerPhone = "+967771234567",
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            val firstSource = dao.insertArchiveFile(
                SmsArchiveFileEntity(archiveId = archiveId, fileName = "first.xlsx",
                    contentHash = "first", importedAt = 1L, status = "IMPORTING")
            )
            val secondSource = dao.insertArchiveFile(
                SmsArchiveFileEntity(archiveId = archiveId, fileName = "second.xlsx",
                    contentHash = "second", importedAt = 2L, status = "IMPORTING")
            )
            fun message(sourceId: Long, row: Long, body: String) = SmsMessageEntity(
                archiveId = archiveId,
                sourceFileId = sourceId,
                sheetName = "Messages",
                rowNumber = row,
                senderRaw = "+967771234567",
                receiverRaw = "+967770000001",
                senderNormalized = "+967771234567",
                receiverNormalized = "+967770000001",
                body = body,
                timestampMs = 1_800_000_000_000L,
                importedAt = 1_800_000_000_100L
            )

            val original = message(firstSource, 7L, "مرحبا   بك")
            // A newly allocated source ID has no prior message rows; the first import can skip
            // the source-row replay lookup without weakening the unique source-row constraint.
            assertEquals(
                1,
                dao.insertMessagesDeduplicatedFast(
                    database,
                    listOf(original),
                    detectSourceRowReplay = false
                ).inserted
            )

            // Even when the replay query is skipped, the unique source-row index remains
            // authoritative if the same physical row is presented with changed parsed content.
            val changedPhysicalSourceRow = dao.insertMessagesDeduplicatedFast(
                database,
                listOf(message(firstSource, 7L, "محتوى معدل للصف نفسه")),
                detectSourceRowReplay = false
            )
            assertEquals(0, changedPhysicalSourceRow.inserted)
            assertEquals(0, changedPhysicalSourceRow.duplicateInArchive)
            assertEquals(1, changedPhysicalSourceRow.ignoredSourceRowConflicts)

            // A journal-restored source must still use replay detection after interruption.
            val replay = dao.insertMessagesDeduplicatedFast(
                database,
                listOf(original),
                detectSourceRowReplay = true
            )
            assertEquals(0, replay.inserted)
            assertEquals("A replay of the same source row is not a new archive duplicate.", 0, replay.duplicateInArchive)

            val crossSourceDuplicate = dao.insertMessagesDeduplicatedFast(
                database,
                listOf(message(secondSource, 3L, "مرحبا بك"))
            )
            assertEquals(0, crossSourceDuplicate.inserted)
            assertEquals(1, crossSourceDuplicate.duplicateInArchive)

            val distinctBodySameTimestamp = dao.insertMessagesDeduplicatedFast(
                database,
                listOf(message(secondSource, 4L, "رسالة أخرى مختلفة"))
            )
            assertEquals(1, distinctBodySameTimestamp.inserted)
            assertEquals(0, distinctBodySameTimestamp.duplicateInArchive)
            assertEquals(2L, dao.countArchiveMessages(archiveId))
        } finally {
            database.close()
        }
    }


    @Test
    fun duplicateLookupBatchesThreeHundredRowsWithinLegacySqliteBindLimit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            val ownerPhone = "+967771234567"
            val archiveId = dao.insertArchive(
                SmsArchiveEntity(
                    name = "اختبار تجميع استعلامات التكرار",
                    ownerName = "اختبار",
                    ownerPhone = ownerPhone,
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            val firstSource = dao.insertArchiveFile(
                SmsArchiveFileEntity(
                    archiveId = archiveId,
                    fileName = "first-300.xlsx",
                    contentHash = "first-300",
                    importedAt = 1L,
                    status = "IMPORTING"
                )
            )
            val secondSource = dao.insertArchiveFile(
                SmsArchiveFileEntity(
                    archiveId = archiveId,
                    fileName = "second-300.xlsx",
                    contentHash = "second-300",
                    importedAt = 2L,
                    status = "IMPORTING"
                )
            )

            fun message(sourceId: Long, row: Long) = SmsMessageEntity(
                archiveId = archiveId,
                sourceFileId = sourceId,
                sheetName = "Messages",
                rowNumber = row,
                senderRaw = ownerPhone,
                receiverRaw = "+967770000001",
                senderNormalized = ownerPhone,
                receiverNormalized = "+967770000001",
                body = "رسالة اختبار $row",
                timestampMs = 1_800_000_000_000L + row,
                importedAt = 1_800_000_000_100L
            )

            val firstBatch = (1L..300L).map { message(firstSource, it) }
            val inserted = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = firstBatch,
                ownerPhone = ownerPhone,
                detectSourceRowReplay = false
            )
            assertEquals(300, inserted.inserted)
            assertEquals(0, inserted.duplicateInArchive)

            // Exercises both 900-parameter source-row replay and 901-parameter archive
            // duplicate lookups, without approaching SQLite's legacy 999-variable limit.
            val crossSourceDuplicates = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = (1L..300L).map { message(secondSource, it) },
                ownerPhone = ownerPhone,
                detectSourceRowReplay = true
            )
            assertEquals(0, crossSourceDuplicates.inserted)
            assertEquals(300, crossSourceDuplicates.duplicateInArchive)

            // A retry of the original physical source rows is still classified as replay,
            // not as 300 additional archive-level duplicates.
            val replay = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = firstBatch,
                ownerPhone = ownerPhone,
                detectSourceRowReplay = true
            )
            assertEquals(0, replay.inserted)
            assertEquals(0, replay.duplicateInArchive)
            assertEquals(300L, dao.countArchiveMessages(archiveId))
        } finally {
            database.close()
        }
    }

    @Test
    fun fourProducersFeedOneRoomWriterAndDatabaseDeduplicatesAcrossSources() = runBlocking {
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
                            ownerPhone = ownerPhone
                        )
                        insertedRows.addAndGet(result.inserted)
                        duplicateRows.addAndGet(
                            result.duplicateInBatch +
                                result.duplicateInArchive +
                                result.ignoredSourceRowConflicts
                        )
                        consumedSourceIds.add(chunk.messages.single().sourceFileId)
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
