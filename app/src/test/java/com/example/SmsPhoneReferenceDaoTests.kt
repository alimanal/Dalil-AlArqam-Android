package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.data.repository.SmsArchiveRepository
import kotlinx.coroutines.runBlocking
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
    fun numberReferenceFindsArchiveOwnerSenderReceiverAndSmsBodyFormats() = runBlocking {
        val archiveId = database.smsArchiveDao().insertArchive(
            SmsArchiveEntity(
                name = "أرشيف اختبار الرقم",
                ownerName = "صاحب الأرشيف",
                ownerPhone = "+967771234567",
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
                message(
                    archiveId, sourceId, row = 1,
                    sender = "+967700000001", receiver = "+967700000002",
                    body = "رسالة لا تحتوي الرقم محل البحث"
                ),
                message(
                    archiveId, sourceId, row = 2,
                    sender = "+967771234567", receiver = "+967700000002",
                    body = "الرقم طرف مرسل"
                ),
                message(
                    archiveId, sourceId, row = 3,
                    sender = "+967700000003", receiver = "+967771234567",
                    body = "الرقم طرف مستقبل"
                ),
                message(
                    archiveId, sourceId, row = 4,
                    sender = "+967700000004", receiver = "+967700000005",
                    body = "رقم في النص: 00967771234567"
                ),
                message(
                    archiveId, sourceId, row = 5,
                    sender = "+967700000006", receiver = "+967700000007",
                    body = "رقم محلي: 77-123-4567"
                ),
                message(
                    archiveId, sourceId, row = 6,
                    sender = "+967700000008", receiver = "+967700000009",
                    body = "أرقام عربية: ٠٧٧١٢٣٤٥٦٧"
                )
            )
        )

        val found = repository.findAssociationsAcrossArchives("+967771234567")
        assertEquals(1, found.size)
        assertEquals(archiveId, found.single().archiveId)
        assertEquals(sourceId, found.single().sourceFileId)
        assertEquals(6L, found.single().messageCount)

        val conversation = repository.getAssociationConversation(
            archiveId = archiveId,
            sourceFileId = sourceId,
            rawLookupPhone = "+967771234567"
        )
        assertEquals(6, conversation.size)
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
