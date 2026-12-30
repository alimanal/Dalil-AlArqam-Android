package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsArchiveFolderManagementTests {

    @Test
    fun movingMonthFolderKeepsRowsAndDeletingYearRemovesAllDescendants() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            dao.insertArchive(
                SmsArchiveEntity(
                    name = "2024",
                    createdAt = 1L,
                    updatedAt = 1L,
                    isPeriodContainer = true,
                    archiveYear = 2024
                )
            )
            dao.insertArchive(
                SmsArchiveEntity(
                    name = "يونيو",
                    createdAt = 2L,
                    updatedAt = 2L,
                    isPeriodContainer = true,
                    archiveYear = 2024,
                    archiveMonth = 6
                )
            )

            val archiveIds = (1..2).map { index ->
                dao.insertArchive(
                    SmsArchiveEntity(
                        name = "أرشيف شخص $index",
                        ownerName = "صاحب $index",
                        createdAt = index.toLong() + 2L,
                        updatedAt = index.toLong() + 2L,
                        archiveYear = 2024,
                        archiveMonth = 6
                    )
                )
            }

            archiveIds.forEachIndexed { index, archiveId ->
                val sourceFileId = dao.insertArchiveFiles(
                    listOf(
                        SmsArchiveFileEntity(
                            archiveId = archiveId,
                            fileName = "messages-$index.xlsx",
                            contentHash = "hash-$index",
                            importedAt = 10L + index
                        )
                    )
                ).single()
                dao.restoreMessages(
                    listOf(
                        SmsMessageEntity(
                            archiveId = archiveId,
                            sourceFileId = sourceFileId,
                            sheetName = "Messages",
                            rowNumber = 2L,
                            senderRaw = "+96777123456$index",
                            receiverRaw = "+96777000000$index",
                            senderNormalized = "+96777123456$index",
                            receiverNormalized = "+96777000000$index",
                            body = "رسالة اختبار $index",
                            timestampMs = 1_800_000_000_000L + index,
                            importedAt = 1_800_000_100_000L + index
                        )
                    )
                )
            }

            assertEquals(2, dao.moveArchiveMonthFolder(2024, 6, 2025))
            archiveIds.forEach { archiveId ->
                val moved = requireNotNull(dao.getArchive(archiveId))
                assertEquals(2025, moved.archiveYear)
                assertEquals(6, moved.archiveMonth)
                assertEquals(1, dao.countFilesForArchive(archiveId))
            }
            assertEquals(2L, dao.countAllMessages())

            val preview = dao.getArchiveFolderDeletionSummary(2025, null)
            assertEquals(2, preview.folderCount)
            assertEquals(2, preview.archiveCount)
            assertEquals(2L, preview.messageCount)

            val deleted = dao.deleteArchiveFolderRecursively(2025, null)
            assertEquals(preview, deleted)
            archiveIds.forEach { assertNull(dao.getArchive(it)) }
            assertEquals(0L, dao.countAllMessages())
            assertEquals(0L, dao.countArchives())
            assertEquals(0L, dao.countArchiveFiles())
        } finally {
            database.close()
        }
    }

    @Test
    fun observableSmsTotalChangesAfterInsertAndArchiveDelete() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            assertEquals(0L, dao.observeAllMessageCount().first())

            val archiveId = dao.insertArchive(
                SmsArchiveEntity(name = "عداد الرسائل", createdAt = 1L, updatedAt = 1L)
            )
            val sourceFileId = dao.insertArchiveFiles(
                listOf(
                    SmsArchiveFileEntity(
                        archiveId = archiveId,
                        fileName = "counter.xlsx",
                        contentHash = "counter-hash",
                        importedAt = 2L
                    )
                )
            ).single()
            dao.restoreMessages(
                listOf(
                    SmsMessageEntity(
                        archiveId = archiveId,
                        sourceFileId = sourceFileId,
                        sheetName = "Messages",
                        rowNumber = 1L,
                        senderRaw = "111",
                        receiverRaw = "222",
                        senderNormalized = "111",
                        receiverNormalized = "222",
                        body = "رسالة واحدة",
                        timestampMs = 3L,
                        importedAt = 3L
                    )
                )
            )
            assertEquals(1L, dao.observeAllMessageCount().first())

            dao.deleteArchive(archiveId)
            assertEquals(0L, dao.observeAllMessageCount().first())
        } finally {
            database.close()
        }
    }
}
