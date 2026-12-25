package com.example

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.dao.SmsArchiveDuplicateIndex
import com.example.data.db.dao.insertMessagesDeduplicatedFast
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.sms.SmsArchiveParallelBatchPipeline
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * Exercises the bounded parallel producer pipeline against a real encrypted Room/SQLCipher
 * database. The Robolectric integration test covers the same scheduling and dedupe contract
 * in the fast PR gate; this instrumentation test verifies the production SQLCipher driver.
 */
@RunWith(AndroidJUnit4::class)
class SmsArchiveParallelPipelineSqlCipherTests {

    @Test
    fun parallelProducersUseOneSqlCipherWriterAndDeduplicateAcrossSources() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-parallel-pipeline-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val database = Room.databaseBuilder(
            context,
            DaleelDatabase::class.java,
            databaseName
        )
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()

        try {
            database.openHelper.writableDatabase
            val dao = database.smsArchiveDao()
            val ownerPhone = "+967771234567"
            val archiveId = dao.insertArchive(
                SmsArchiveEntity(
                    name = "SQLCipher parallel import integration",
                    ownerName = "CI",
                    ownerPhone = ownerPhone,
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            val sourceFileIds = (0 until SmsArchiveParallelBatchPipeline.PRODUCER_COUNT).map { index ->
                dao.insertArchiveFile(
                    SmsArchiveFileEntity(
                        archiveId = archiveId,
                        fileName = "cipher-parallel-$index.xlsx",
                        contentHash = "cipher-parallel-content-$index",
                        importedAt = index.toLong() + 1L,
                        status = "IMPORTING"
                    )
                )
            }

            val activeProducers = AtomicInteger()
            val maximumProducers = AtomicInteger()
            val activeConsumers = AtomicInteger()
            val maximumConsumers = AtomicInteger()
            val inserted = AtomicInteger()
            val duplicates = AtomicInteger()
            val duplicateIndex = SmsArchiveDuplicateIndex(
                archiveId = archiveId,
                ownerPhone = ownerPhone,
                existing = dao.loadArchiveDuplicateMetadata(archiveId)
            )

            SmsArchiveParallelBatchPipeline.run(
                items = sourceFileIds,
                producer = { sourceFileId, emit ->
                    val active = activeProducers.incrementAndGet()
                    maximumProducers.updateAndGet { previous -> maxOf(previous, active) }
                    try {
                        delay(80L)
                        emit(
                            listOf(
                                SmsMessageEntity(
                                    archiveId = archiveId,
                                    sourceFileId = sourceFileId,
                                    sheetName = "Messages",
                                    rowNumber = 1L,
                                    senderRaw = ownerPhone,
                                    receiverRaw = "+967770000001",
                                    senderNormalized = ownerPhone,
                                    receiverNormalized = "+967770000001",
                                    body = "same message from separate exports",
                                    timestampMs = 1_800_000_000_000L,
                                    importedAt = 1_800_000_000_100L
                                )
                            )
                        )
                    } finally {
                        activeProducers.decrementAndGet()
                    }
                },
                consume = { messages ->
                    val active = activeConsumers.incrementAndGet()
                    maximumConsumers.updateAndGet { previous -> maxOf(previous, active) }
                    try {
                        val result = dao.insertMessagesDeduplicatedFast(
                            database = database,
                            messages = messages,
                            ownerPhone = ownerPhone,
                            duplicateIndex = duplicateIndex
                        )
                        inserted.addAndGet(result.inserted)
                        duplicates.addAndGet(
                            result.duplicateInBatch +
                                result.duplicateInArchive +
                                result.ignoredSourceRowConflicts
                        )
                    } finally {
                        activeConsumers.decrementAndGet()
                    }
                }
            )

            assertEquals(4, maximumProducers.get())
            assertEquals(1, maximumConsumers.get())
            assertEquals(1, inserted.get())
            assertEquals(3, duplicates.get())
            assertEquals(1L, dao.countArchiveMessages(archiveId))
        } finally {
            database.close()
            passphrase.fill(0)
            context.deleteDatabase(databaseName)
            File(databaseFile.path + "-wal").delete()
            File(databaseFile.path + "-shm").delete()
        }
    }
}
