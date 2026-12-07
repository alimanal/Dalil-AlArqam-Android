package com.example

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.security.BackupEngine
import com.example.security.BackupExportWorker
import com.example.security.DeferredCountingOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Regression coverage for large backup export/verification/restore.
 * Rows are inserted and exported in bounded pages; the test deliberately avoids
 * ByteArrayOutputStream so the test itself does not hide an unbounded-memory path.
 */
@RunWith(AndroidJUnit4::class)
class BackupStreamingSafetyTests {

    @Test
    fun encryptedBackupStreamsLargeDirectoryAndRestoresEveryRecord() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "backup-streaming-${System.nanoTime()}.db"
        val backupFile = File(context.cacheDir, "backup-streaming-${System.nanoTime()}.daleel")
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val ownerPin = "test-owner-pin-9381"
        val recoveryKey = "A1B2-C3D4-E5F6"
        val rowCount = 12_500
        val progress = mutableListOf<Long>()

        try {
            val sourceId = database.importSourceDao().insert(
                ImportSourceEntity(
                    fileName = "large-source.sqlite",
                    fileUriHash = "backup-streaming-uri",
                    contentHash = "backup-streaming-content",
                    sourceType = "SQLITE_DB",
                    sheetOrTableCount = 1,
                    totalRecordsImported = rowCount,
                    validPhoneCount = rowCount,
                    invalidPhoneCount = 0,
                    nameOnlyCount = 0
                )
            )

            repeat((rowCount + 499) / 500) { batchIndex ->
                val start = batchIndex * 500
                val endExclusive = minOf(start + 500, rowCount)
                val batch = (start until endExclusive).map { index ->
                    val digits = "7" + index.toString().padStart(8, '0')
                    DirectoryEntryEntity(
                        sourceId = sourceId,
                        rawName = "اسم نسخة احتياطية $index",
                        normalizedName = "اسم نسخه احتياطيه $index",
                        condensedName = "اسمنسخه احتياطيه$index",
                        rawPhone = digits,
                        normalizedPhone = "+967$digits",
                        nationalDigits = digits,
                        countryCode = "YE",
                        isYemeni = true,
                        isInternational = false,
                        isValidPhone = true,
                        hasPhone = true,
                        phoneValidationReason = "VALID",
                        sheetOrTableName = "contacts",
                        rowNumber = index + 1,
                        sourceColumnName = "phone",
                        recordFingerprint = "backup-streaming-$index"
                    )
                }
                database.directoryDao().insertAll(batch)
            }

            val engine = BackupEngine(database)
            val deferredOutput = DeferredCountingOutputStream { FileOutputStream(backupFile) }
            val manifest = deferredOutput.use { output ->
                engine.createEncryptedBackup(
                    outputStream = output,
                    ownerPin = ownerPin,
                    recoveryKey = recoveryKey,
                    onProgress = { done, _ -> progress += done }
                )
            }

            assertEquals("Export manifest must include every directory row.", rowCount.toLong(), manifest.entriesCount)
            assertTrue("Backup file must be non-empty.", backupFile.isFile && backupFile.length() > 0L)
            assertTrue("Deferred output must open only for the final non-empty archive.", deferredOutput.bytesWritten > BackupExportWorker.MIN_VALID_BACKUP_BYTES)
            assertEquals("Output byte counter must match the persisted file size.", backupFile.length(), deferredOutput.bytesWritten)
            assertTrue("Export must report multiple bounded progress updates.", progress.size > 2)
            assertEquals("Export progress must finish at the total row count.", rowCount.toLong(), progress.last())
            assertTrue("Export progress must never move backwards.", progress.zipWithNext().all { it.first <= it.second })

            val preview = FileInputStream(backupFile).use { input ->
                engine.inspectAndVerifyBackup(input, ownerPin, recoveryKey)
            }
            assertEquals("Verified manifest must retain the complete row count.", rowCount.toLong(), preview.manifest.entriesCount)

            engine.restoreVerifiedBackup(preview)
            assertEquals(
                "Restore must publish every exported row without truncation.",
                rowCount.toLong(),
                database.directoryDao().getTotalEntriesCountSync()
            )
            val distinctPhones = database.openHelper.writableDatabase.query(
                "SELECT COUNT(DISTINCT rawPhone) FROM directory_entries"
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            assertEquals("Restore must not collapse distinct source records.", rowCount.toLong(), distinctPhones)
        } finally {
            database.close()
            backupFile.delete()
            context.deleteDatabase(databaseName)
        }
    }
}
