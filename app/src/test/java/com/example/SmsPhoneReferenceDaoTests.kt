package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.data.db.dao.insertMessagesDeduplicatedFast
import com.example.data.repository.SmsArchiveRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsPhoneReferenceDaoTests {
    private lateinit var database: DaleelDatabase
    private lateinit var repository: SmsArchiveRepository

    @Before
    fun createDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = SmsArchiveRepository(
            database.smsArchiveDao(),
            database.internalDirectoryDao()
        )
    }

    @After
    fun closeDatabase() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun numberReferenceFindsSenderReceiverAndFormattedSmsBodyTokens() = runBlocking {
        val archiveId = database.smsArchiveDao().insertArchive(
            SmsArchiveEntity(
                name = "أرشيف اختبار صيغ الرقم",
                ownerName = "صاحب آخر",
                ownerPhone = "+967700000099",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L
            )
        )
        val sourceId = database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "تفريغ اختبار.xlsx",
                contentHash = "hash-sms-phone-reference",
                importedAt = 1_700_000_000_000L
            )
        )
        database.smsArchiveDao().insertMessages(
            listOf(
                message(archiveId, sourceId, 1, "+967771234567", "+967700000002", "الرقم طرف مرسل"),
                message(archiveId, sourceId, 2, "+967700000003", "+967771234567", "الرقم طرف مستقبل"),
                message(archiveId, sourceId, 3, "+967700000004", "+967700000005", "رقم دولي بصيغة 00967771234567"),
                message(archiveId, sourceId, 4, "+967700000006", "+967700000007", "رقم محلي: 0771-234-567"),
                message(archiveId, sourceId, 5, "+967700000008", "+967700000009", "أرقام عربية: ٠٧٧١٢٣٤٥٦٧"),
                message(archiveId, sourceId, 6, "+967700000010", "+967700000011", "رقم أطول لا يجب مطابقته: 97712345678")
            )
        )

        val found = repository.findAssociationsAcrossArchives("+967771234567")
        assertEquals(1, found.size)
        assertEquals(archiveId, found.single().archiveId)
        assertEquals(sourceId, found.single().sourceFileId)
        assertEquals(5L, found.single().messageCount)

        val conversation = repository.getAssociationConversation(
            archiveId = archiveId,
            sourceFileId = sourceId,
            rawLookupPhone = "+967771234567"
        )
        assertEquals(5, conversation.size)
        assertTrue(conversation.none { it.body.contains("97712345678") })
    }

    @Test
    fun archiveOwnerPhoneCreatesAssociationEvenWhenMessageEndpointsDoNotMatch() = runBlocking {
        val archiveId = database.smsArchiveDao().insertArchive(
            SmsArchiveEntity(
                name = "أرشيف صاحب الرقم",
                ownerName = "صاحب الأرشيف",
                ownerPhone = "+967771234567",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L
            )
        )
        val sourceId = database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "رسائل صاحب الأرشيف.xlsx",
                contentHash = "hash-sms-owner-phone",
                importedAt = 1_700_000_000_000L
            )
        )
        database.smsArchiveDao().insertMessages(
            listOf(
                message(
                    archiveId, sourceId, 1,
                    "+967700000001", "+967700000002",
                    "محتوى لا يحتوي رقم صاحب الأرشيف"
                )
            )
        )

        repository.updateArchiveOwnerIdentity(archiveId, "صاحب الأرشيف", "0771 234 567")
        val storedOwner = database.smsArchiveDao().getArchive(archiveId)
        assertEquals("+967771234567", storedOwner?.ownerPhone)

        val found = repository.findAssociationsAcrossArchives("+967771234567")
        assertEquals(1, found.size)
        assertEquals(archiveId, found.single().archiveId)
        assertEquals(1L, found.single().messageCount)
    }

    @Test
    fun sameFilenameWithDifferentContentHashesCanBeRegisteredInOneArchive() = runBlocking {
        val archiveId = database.smsArchiveDao().insertArchive(
            SmsArchiveEntity(
                name = "أرشيف تكرار أسماء الملفات",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L
            )
        )
        database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "Messages.xlsx",
                contentHash = "sha256-content-a",
                importedAt = 1_700_000_000_001L,
                status = "COMPLETED"
            )
        )
        database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "Messages.xlsx",
                contentHash = "sha256-content-b",
                importedAt = 1_700_000_000_002L,
                status = "COMPLETED"
            )
        )

        assertTrue(repository.hasCompletedSourceFile(archiveId, "sha256-content-a"))
        assertTrue(repository.hasCompletedSourceFile(archiveId, "sha256-content-b"))
        assertEquals(2, repository.observeFiles(archiveId).first().size)
        assertEquals(false, repository.hasCompletedSourceFile(archiveId, "sha256-unseen-content"))
    }

    @Test
    fun identicalMessagesFromDifferentSourceFilesAreStoredOnlyOncePerArchive() = runBlocking {
        val archiveId = database.smsArchiveDao().insertArchive(
            SmsArchiveEntity(
                name = "أرشيف إزالة تكرار الرسائل",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L
            )
        )
        val firstSourceId = database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(archiveId = archiveId, fileName = "Messages.xlsx", contentHash = "source-a", importedAt = 1_700_000_000_001L)
        )
        val secondSourceId = database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(archiveId = archiveId, fileName = "Messages.xlsx", contentHash = "source-b", importedAt = 1_700_000_000_002L)
        )
        val original = message(
            archiveId, firstSourceId, 1,
            "+967771234567", "+967700000001", "موعد الاجتماع غداً الساعة العاشرة"
        )
        val identicalInSecondExport = original.copy(
            sourceFileId = secondSourceId,
            rowNumber = 7,
            importedAt = original.importedAt + 1
        )
        val distinctInSecondExport = original.copy(
            sourceFileId = secondSourceId,
            rowNumber = 8,
            body = "رسالة مختلفة من ملف التفريغ الثاني"
        )

        assertEquals(1L, repository.insertMessageBatches(archiveId, sequenceOf(original)))
        assertEquals(
            1L,
            repository.insertMessageBatches(archiveId, sequenceOf(identicalInSecondExport, distinctInSecondExport))
        )
        assertEquals(1L, database.smsArchiveDao().countMessagesForSourceFile(firstSourceId))
        assertEquals(1L, database.smsArchiveDao().countMessagesForSourceFile(secondSourceId))
    }

    @Test
    fun preparedTwoThousandRowBatchDeduplicatesInMemoryAndAgainstTimestampRange() = runBlocking {
        val dao = database.smsArchiveDao()
        val archiveId = dao.insertArchive(
            SmsArchiveEntity(name = "أرشيف الدفعة السريعة", createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L)
        )
        val firstSource = dao.insertArchiveFile(
            SmsArchiveFileEntity(archiveId = archiveId, fileName = "first.xlsx",
                contentHash = "fast-batch-a", importedAt = 1_700_000_000_001L)
        )
        val secondSource = dao.insertArchiveFile(
            SmsArchiveFileEntity(archiveId = archiveId, fileName = "second.xlsx",
                contentHash = "fast-batch-b", importedAt = 1_700_000_000_002L)
        )
        val twoThousandRows = (0 until 1_000).flatMap { index ->
            val original = message(
                archiveId, firstSource, row = (index * 2L) + 1L,
                sender = "+967771234567", receiver = "+967700000001",
                body = " رسالة رقم $index "
            )
            listOf(
                original,
                original.copy(rowNumber = (index * 2L) + 2L, body = "رسالة   رقم $index")
            )
        }
        assertEquals(2_000, twoThousandRows.size)
        val firstResult = dao.insertMessagesDeduplicatedFast(database, twoThousandRows)
        assertEquals(1_000, firstResult.inserted)
        assertEquals(1_000, firstResult.duplicateInBatch)
        assertEquals(0, firstResult.duplicateInArchive)

        val crossSourceRows = (0 until 1_000).map { index ->
            message(
                archiveId, secondSource, row = (index * 2L) + 1L,
                sender = "+967771234567", receiver = "+967700000001",
                body = "رسالة رقم $index"
            )
        }
        val secondResult = dao.insertMessagesDeduplicatedFast(database, crossSourceRows)
        assertEquals(0, secondResult.inserted)
        assertEquals(0, secondResult.duplicateInBatch)
        assertEquals(1_000, secondResult.duplicateInArchive)
        assertEquals(0, secondResult.ignoredSourceRowConflicts)
        assertEquals(1_000L, dao.countArchiveMessages(archiveId))
    }

    @Test
    fun unrelatedPhoneDoesNotCreateAnSmsArchiveAssociation() = runBlocking {
        val archiveId = database.smsArchiveDao().insertArchive(
            SmsArchiveEntity(
                name = "أرشيف بدون ارتباط",
                ownerName = "صاحب آخر",
                ownerPhone = "+967700000001",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L
            )
        )
        val sourceId = database.smsArchiveDao().insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "رسائل.xlsx",
                contentHash = "hash-unrelated-sms-phone",
                importedAt = 1_700_000_000_000L
            )
        )
        database.smsArchiveDao().insertMessages(
            listOf(
                message(
                    archiveId, sourceId, row = 1,
                    sender = "+967700000001", receiver = "+967700000002",
                    body = "رسالة بلا رقم مطابق"
                )
            )
        )

        assertTrue(repository.findAssociationsAcrossArchives("+967771234567").isEmpty())
    }

    private fun message(
        archiveId: Long,
        sourceFileId: Long,
        row: Long,
        sender: String,
        receiver: String,
        body: String
    ) = SmsMessageEntity(
        archiveId = archiveId,
        sourceFileId = sourceFileId,
        sheetName = "Sheet1",
        rowNumber = row,
        senderRaw = sender,
        receiverRaw = receiver,
        senderNormalized = sender,
        receiverNormalized = receiver,
        body = body,
        timestampMs = 1_700_000_000_000L + row,
        importedAt = 1_700_000_000_000L,
        peerNameRaw = "جهة $row"
    )
}
