package com.example

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.data.db.entity.ExternalSqliteMappingEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.entity.InternalDirectoryImportRow
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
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
import java.security.MessageDigest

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
        val ownerPin = "93817362"
        val recoveryKey = "A1B2-C3D4-E5F6"
        // Deliberately leave a one-row tail in each 500-row compact batch so restore must flush parents before FK children.
        val rowCount = 12_501
        val progress = mutableListOf<Long>()
        var restoredExternalFile: File? = null
        var originalExternalFile: File? = null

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
                val compactBatch = (start until endExclusive).map { index ->
                    val digits = "7" + index.toString().padStart(8, '0')
                    InternalDirectoryImportRow(
                        phoneKey = "+967$digits",
                        rawPhone = digits,
                        nationalDigits = digits,
                        countryCode = "YE",
                        isValid = true,
                        rawName = "اسم دليل مضغوط $index",
                        normalizedName = "اسم دليل مضغوط $index",
                        condensedName = "اسمدليلمضغوط$index",
                        createdAt = System.currentTimeMillis()
                    )
                }.toMutableList()
                if (start == 0) {
                    compactBatch += InternalDirectoryImportRow(
                        phoneKey = "",
                        rawPhone = "",
                        nationalDigits = "",
                        countryCode = "",
                        isValid = false,
                        rawName = "اسم بلا رقم مستورد",
                        normalizedName = "اسم بلا رقم مستورد",
                        condensedName = "اسملارقممستورد",
                        createdAt = System.currentTimeMillis()
                    )
                }
                database.internalDirectoryDao().insertImportBatch(sourceId, compactBatch)
            }

            val externalDirectory = File(context.filesDir, "sqlite-sources").apply { mkdirs() }
            val externalFile = File(externalDirectory, "backup-fixture-${System.nanoTime()}.db")
            originalExternalFile = externalFile
            val externalDatabase = SQLiteDatabase.openOrCreateDatabase(externalFile, null)
            externalDatabase.execSQL("CREATE TABLE contacts (name TEXT NOT NULL, phone TEXT NOT NULL)")
            externalDatabase.execSQL("CREATE TABLE payloads (id INTEGER PRIMARY KEY NOT NULL, data BLOB NOT NULL)")
            externalDatabase.execSQL("INSERT INTO contacts(name, phone) VALUES ('اسم محفوظ', '777123456')")
            externalDatabase.execSQL("INSERT INTO contacts(name, phone) VALUES ('اسم آخر', '711987654')")
            // Force the V6 attachment writer through hundreds of 32 KiB chunks,
            // including non-compressible bytes and Base64 padding boundaries.
            repeat(8) { index ->
                val payload = ByteArray(1024 * 1024)
                java.util.Random(0xDA1EEL + index).nextBytes(payload)
                val statement = externalDatabase.compileStatement(
                    "INSERT INTO payloads(id, data) VALUES (?, ?)"
                )
                try {
                    statement.bindLong(1, index.toLong() + 1L)
                    statement.bindBlob(2, payload)
                    statement.executeInsert()
                } finally {
                    statement.close()
                    payload.fill(0)
                }
            }
            externalDatabase.close()
            val expectedExternalSize = externalFile.length()
            assertTrue(
                "Attachment fixture must span many bounded chunks.",
                expectedExternalSize >= 8L * 1024L * 1024L
            )
            val externalHash = sha256(externalFile)
            val externalSourceId = database.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "external-backup-fixture.db",
                    filePath = externalFile.absolutePath,
                    contentHash = externalHash,
                    fileSizeBytes = externalFile.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone",
                    sourceRowCount = 2L,
                    nonEmptyNameCount = 2L,
                    nonEmptyPhoneCount = 2L,
                    statisticsState = "READY",
                    nameIndexState = "READY"
                )
            )
            database.externalSqliteMappingDao().put(
                ExternalSqliteMappingEntity(
                    sourceId = externalSourceId,
                    mappingKey = "backup-mapping-fixture",
                    joinMode = "SINGLE_TABLE",
                    namesTable = "contacts",
                    nameColumn = "name",
                    phoneColumnsJson = """["phone"]""",
                    enabled = true
                )
            )

            val engine = BackupEngine(
                database = database,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x5A.toByte() } }
            )
            val expectedProgressTotal = rowCount.toLong() + (rowCount.toLong() * 4L) + externalFile.length() + 2L
            val deferredOutput = DeferredCountingOutputStream { FileOutputStream(backupFile) }
            val manifest = deferredOutput.use { output ->
                engine.createEncryptedBackup(
                    outputStream = output,
                    ownerPin = ownerPin,
                    recoveryKey = recoveryKey,
                    onProgress = { done, _ -> progress += done },
                    includeExternalSourceIds = setOf(externalSourceId)
                )
            }

            val version = FileInputStream(backupFile).use { input ->
                input.skip("DALEELBK1".length.toLong())
                input.read()
            }
            assertEquals("New backups must use portable V8 streaming format.", 8, version)
            val databaseDirectory = File(database.openHelper.writableDatabase.path).parentFile
            assertTrue(
                "Directory export must not stage another full-size encrypted payload on local storage.",
                databaseDirectory?.listFiles()?.none { file ->
                    file.name.startsWith("daleel-backup-v2-") &&
                        (file.name.endsWith(".payload.enc") || file.name.endsWith(".sms.payload.enc"))
                } != false
            )

            assertEquals("Export manifest must include every directory row.", rowCount.toLong(), manifest.entriesCount)
            assertEquals("Backup must include every external SQLite source.", 1L, manifest.externalSqliteSourcesCount)
            assertEquals("Backup must preserve each external SQLite logical mapping.", 1L, manifest.externalSqliteMappingsCount)
            assertEquals("Backup must include all compact phone keys.", rowCount.toLong(), manifest.compactPhonesCount)
            assertEquals("Backup must include all compact names.", rowCount.toLong(), manifest.compactNamesCount)
            assertEquals("Backup must preserve names without phone numbers.", 1L, manifest.compactNameOnlyCount)
            assertEquals("Backup must include every compact name/source relation.", rowCount.toLong(), manifest.compactOriginsCount)
            assertEquals("Backup must include every compact phone/source relation.", rowCount.toLong(), manifest.compactPhoneOriginsCount)
            assertEquals("Backup must include exact external SQLite bytes.", externalFile.length(), manifest.externalSqliteBytes)
            assertTrue("Backup file must be non-empty.", backupFile.isFile && backupFile.length() > 0L)
            assertTrue("Deferred output must open only for the final non-empty archive.", deferredOutput.bytesWritten > BackupExportWorker.MIN_VALID_BACKUP_BYTES)
            assertEquals("Output byte counter must match the persisted file size.", backupFile.length(), deferredOutput.bytesWritten)
            assertTrue("Export must report multiple bounded progress updates.", progress.size > 2)
            assertTrue("Progress persistence must be throttled for large exports.", progress.size <= 250)
            assertEquals("Export progress must finish at all directory, mapping and external-file work units.", expectedProgressTotal, progress.last())
            assertTrue("Export progress must never move backwards.", progress.zipWithNext().all { it.first <= it.second })

            val preview = FileInputStream(backupFile).use { input ->
                engine.inspectAndVerifyBackup(input, ownerPin, recoveryKey)
            }
            assertEquals("Verified manifest must retain the complete row count.", rowCount.toLong(), preview.manifest.entriesCount)
            assertEquals("Inspection must stage the exact external source count.", 1L, preview.manifest.externalSqliteSourcesCount)
            assertEquals("Inspection must verify the exact external mapping count.", 1L, preview.manifest.externalSqliteMappingsCount)
            assertEquals("Verified manifest must retain compact phone count.", rowCount.toLong(), preview.manifest.compactPhonesCount)

            engine.restoreVerifiedBackup(preview)
            val restoredExternal = database.externalSqliteSourceDao().getAll().single()
            restoredExternalFile = File(restoredExternal.filePath)
            assertTrue("Restored external SQLite file must exist.", restoredExternalFile!!.isFile)
            val restoredMappings = database.externalSqliteMappingDao().getForSource(restoredExternal.id)
            assertEquals("Restore must preserve every logical SQLite mapping.", 1, restoredMappings.size)
            assertEquals("backup-mapping-fixture", restoredMappings.single().mappingKey)
            assertEquals("contacts", restoredMappings.single().namesTable)
            assertEquals("""["phone"]""", restoredMappings.single().phoneColumnsJson)
            assertTrue("Restored logical mapping must remain enabled.", restoredMappings.single().enabled)
            assertEquals("Restored external SQLite file size must be byte-exact.", expectedExternalSize, restoredExternalFile!!.length())
            assertEquals("Restored external SQLite file hash must be byte-exact.", externalHash, sha256(restoredExternalFile!!))
            val restoredDb = SQLiteDatabase.openDatabase(
                restoredExternalFile!!.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
            try {
                restoredDb.rawQuery("SELECT COUNT(*) FROM contacts", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Restored native SQLite rows remain queryable.", 2L, cursor.getLong(0))
                }
            } finally {
                restoredDb.close()
            }
            assertEquals(
                "Restore must publish every exported row without truncation.",
                rowCount.toLong(),
                database.directoryDao().getTotalEntriesCountSync()
            )
            val distinctPhones = database.openHelper.writableDatabase.query(
                "SELECT COUNT(DISTINCT rawPhone) FROM directory_entries"
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            assertEquals("Restore must not collapse distinct source records.", rowCount.toLong(), distinctPhones)
            assertEquals("Restore must publish compact phones.", rowCount.toLong(), database.internalDirectoryDao().countPhones())
            assertEquals("Restore must publish compact names.", rowCount.toLong(), database.internalDirectoryDao().countNames())
            assertEquals("Restore must publish names without phone numbers.", 1L, database.internalDirectoryDao().countNameOnly())
            assertEquals("Restore must publish compact name/source links.", rowCount.toLong(), database.internalDirectoryDao().countOrigins())
            assertEquals("Restore must publish compact phone/source links.", rowCount.toLong(), database.internalDirectoryDao().countPhoneOrigins())
            val restoredPhoneSearch = database.internalDirectoryDao()
                .searchPhonePrefix("+967700000000", "", "", 10)
            assertTrue(
                "Restored compact phone lookup must return its associated name.",
                restoredPhoneSearch.any { it.rawName == "اسم دليل مضغوط 0" }
            )
            val restoredNameSearch = database.internalDirectoryDao().searchNameHitsFts("دليل", 10)
            assertTrue(
                "Restored compact name FTS index must return imported names.",
                restoredNameSearch.any { it.rawName == "اسم دليل مضغوط 0" }
            )
            val restoredNameOnlySearch = database.internalDirectoryDao().searchNameOnlyHitsFts("بلا", 10)
            assertTrue(
                "Restored name-only FTS index must return names without phone numbers.",
                restoredNameOnlySearch.any { it.rawName == "اسم بلا رقم مستورد" }
            )
        } finally {
            database.close()
            backupFile.delete()
            originalExternalFile?.delete()
            restoredExternalFile?.delete()
            context.deleteDatabase(databaseName)
        }
    }


    @Test
    fun backupSelectionExcludesUnselectedExternalDatabasesAndRestorePreservesThem() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "backup-selection-${System.nanoTime()}.db"
        val internalOnlyFile = File(context.cacheDir, "backup-internal-only-${System.nanoTime()}.daleel")
        val selectedFile = File(context.cacheDir, "backup-selected-${System.nanoTime()}.daleel")
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val externalDirectory = File(context.filesDir, "sqlite-sources").apply { mkdirs() }
        val selectedSourceFile = File(externalDirectory, "selected-${System.nanoTime()}.db")
        val unselectedSourceFile = File(externalDirectory, "unselected-${System.nanoTime()}.db")
        try {
            FileOutputStream(selectedSourceFile).use { it.write(ByteArray(4096) { (it * 13).toByte() }) }
            FileOutputStream(unselectedSourceFile).use { it.write(ByteArray(2048) { (it * 7 + 3).toByte() }) }
            val selectedHash = sha256(selectedSourceFile)
            val unselectedHash = sha256(unselectedSourceFile)
            val selectedId = database.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "selected-source.db",
                    filePath = selectedSourceFile.absolutePath,
                    contentHash = selectedHash,
                    fileSizeBytes = selectedSourceFile.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone"
                )
            )
            val unselectedId = database.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "unselected-source.db",
                    filePath = unselectedSourceFile.absolutePath,
                    contentHash = unselectedHash,
                    fileSizeBytes = unselectedSourceFile.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone"
                )
            )
            val engine = BackupEngine(
                database = database,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x5A.toByte() } }
            )
            val ownerPin = "93817364"
            val recoveryKey = "A1B2-C3D4-E5F6"

            // Empty selection means internal directory only, never "all external sources".
            val internalOnlyManifest = FileOutputStream(internalOnlyFile).use { output ->
                engine.createEncryptedBackup(output, ownerPin, recoveryKey)
            }
            assertEquals(0L, internalOnlyManifest.externalSqliteSourcesCount)
            assertEquals(0L, internalOnlyManifest.externalSqliteBytes)
            val internalPreview = FileInputStream(internalOnlyFile).use { input ->
                engine.inspectAndVerifyBackup(input, ownerPin, recoveryKey)
            }
            engine.restoreVerifiedBackup(internalPreview)
            var currentlyLinked = database.externalSqliteSourceDao().getAll()
            assertTrue("Internal-only restore must preserve every current external source.",
                currentlyLinked.any { it.id == selectedId && it.filePath == selectedSourceFile.absolutePath })
            assertTrue("Internal-only restore must preserve unselected source metadata.",
                currentlyLinked.any { it.id == unselectedId && it.filePath == unselectedSourceFile.absolutePath })

            // Explicitly select only the first source. The other linked database must survive restore.
            val selectedManifest = FileOutputStream(selectedFile).use { output ->
                engine.createEncryptedBackup(
                    outputStream = output,
                    ownerPin = ownerPin,
                    recoveryKey = recoveryKey,
                    includeExternalSourceIds = setOf(selectedId)
                )
            }
            assertEquals(1L, selectedManifest.externalSqliteSourcesCount)
            assertEquals(selectedSourceFile.length(), selectedManifest.externalSqliteBytes)
            val selectedPreview = FileInputStream(selectedFile).use { input ->
                engine.inspectAndVerifyBackup(input, ownerPin, recoveryKey)
            }
            engine.restoreVerifiedBackup(selectedPreview)
            currentlyLinked = database.externalSqliteSourceDao().getAll()
            assertEquals("Exactly one selected source should be restored.", 1,
                currentlyLinked.count { it.contentHash.equals(selectedHash, ignoreCase = true) })
            val preserved = currentlyLinked.single { it.id == unselectedId }
            assertEquals(unselectedHash, preserved.contentHash)
            assertEquals(unselectedSourceFile.absolutePath, preserved.filePath)
            assertTrue("The unselected external database file must remain untouched.", unselectedSourceFile.isFile)
        } finally {
            database.close()
            internalOnlyFile.delete()
            selectedFile.delete()
            selectedSourceFile.delete()
            unselectedSourceFile.delete()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun encryptedBackupStreamsExternalAttachmentPastPreviousOutOfMemoryOffset() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "backup-oom-regression-${System.nanoTime()}.db"
        val backupFile = File(context.cacheDir, "backup-oom-regression-${System.nanoTime()}.daleel")
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val externalDirectory = File(context.filesDir, "sqlite-sources").apply { mkdirs() }
        val externalFile = File(externalDirectory, "large-oom-regression-${System.nanoTime()}.db")
        var restoredFile: File? = null
        val fixtureSize = 160L * 1024L * 1024L
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val block = ByteArray(32 * 1024)
            val random = java.util.Random(0xD411EE5L)
            FileOutputStream(externalFile).use { output ->
                var written = 0L
                while (written < fixtureSize) {
                    val count = minOf(block.size.toLong(), fixtureSize - written).toInt()
                    random.nextBytes(block)
                    output.write(block, 0, count)
                    digest.update(block, 0, count)
                    written += count
                }
            }
            val expectedHash = digest.digest().joinToString("") { "%02x".format(it) }
            val externalSourceId = database.externalSqliteSourceDao().insert(
                ExternalSqliteSourceEntity(
                    displayName = "large-oom-regression.db",
                    filePath = externalFile.absolutePath,
                    contentHash = expectedHash,
                    fileSizeBytes = externalFile.length(),
                    tableName = "contacts",
                    nameColumn = "name",
                    phoneColumn = "phone"
                )
            )
            assertTrue("Synthetic external source must exceed the previous OOM checkpoint.", externalFile.length() > 155_451_392L)
            val engine = BackupEngine(
                database = database,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x5A.toByte() } }
            )
            var lastProgress = 0L
            var progressReports = 0
            val manifest = FileOutputStream(backupFile).use { output ->
                engine.createEncryptedBackup(
                    outputStream = output,
                    ownerPin = "93819381",
                    recoveryKey = "A1B2-C3D4-E5F6",
                    onProgress = { done, _ ->
                        lastProgress = done
                        progressReports++
                    },
                    includeExternalSourceIds = setOf(externalSourceId)
                )
            }
            assertEquals(1L, manifest.externalSqliteSourcesCount)
            assertEquals(fixtureSize, manifest.externalSqliteBytes)
            assertEquals(fixtureSize, lastProgress)
            assertTrue("Progress must be reported in bounded increments.", progressReports >= 20)
            assertTrue(
                "The encrypted archive must retain almost all incompressible source bytes; compression can make it slightly smaller than the raw SQLite attachment.",
                backupFile.isFile && backupFile.length() >= fixtureSize * 9L / 10L
            )
            val preview = FileInputStream(backupFile).use { input ->
                engine.inspectAndVerifyBackup(input, "93819381", "A1B2-C3D4-E5F6")
            }
            assertEquals(fixtureSize, preview.manifest.externalSqliteBytes)
            engine.restoreVerifiedBackup(preview)
            val restored = database.externalSqliteSourceDao().getAll().single()
            restoredFile = File(restored.filePath)
            assertEquals(fixtureSize, restoredFile!!.length())
            assertEquals(expectedHash, sha256(restoredFile!!))
        } finally {
            database.close()
            backupFile.delete()
            externalFile.delete()
            restoredFile?.delete()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun smsArchiveBackupRestoresOnlySmsDataAndLeavesDirectoryUntouched() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-backup-${System.nanoTime()}.db"
        val backupFile = File(context.cacheDir, "sms-backup-${System.nanoTime()}.daleel")
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val ownerPin = "93817363"
        val recoveryKey = "A1B2-C3D4-E5F6"
        try {
            val sourceId = database.importSourceDao().insert(
                ImportSourceEntity(
                    fileName = "directory-preserve.xlsx",
                    fileUriHash = "sms-backup-directory-uri",
                    contentHash = "sms-backup-directory-content",
                    sourceType = "EXCEL",
                    sheetOrTableCount = 1,
                    totalRecordsImported = 1,
                    validPhoneCount = 1,
                    invalidPhoneCount = 0,
                    nameOnlyCount = 0
                )
            )
            database.directoryDao().insertAll(
                listOf(
                    DirectoryEntryEntity(
                        sourceId = sourceId,
                        rawName = "اسم يجب أن يبقى",
                        normalizedName = "اسم يجب ان يبقى",
                        condensedName = "اسميجبانيبقى",
                        rawPhone = "777123456",
                        normalizedPhone = "+967777123456",
                        nationalDigits = "777123456",
                        countryCode = "YE",
                        isYemeni = true,
                        isInternational = false,
                        isValidPhone = true,
                        hasPhone = true,
                        phoneValidationReason = "VALID",
                        sheetOrTableName = "contacts",
                        rowNumber = 1,
                        sourceColumnName = "phone",
                        recordFingerprint = "sms-backup-directory-preserve"
                    )
                )
            )
            val smsDao = database.smsArchiveDao()
            // Cross the 500-row restore batch boundary and deliberately make the first
            // message reference the final (initially pending) file row.
            val archives = (1L..501L).map { id ->
                SmsArchiveEntity(
                    id = id, name = "تفريغات عام $id", ownerName = "صاحب الهاتف",
                    ownerPhone = "777123456", createdAt = 100L + id, updatedAt = 200L + id
                )
            }
            archives.chunked(250).forEach { smsDao.restoreArchives(it) }

            val files = (0L..500L).map { index ->
                SmsArchiveFileEntity(
                    id = 1001L + index, archiveId = 501L,
                    fileName = "messages-$index.xlsx", contentHash = "sms-file-hash-$index",
                    importedAt = 150L + index, totalRows = 1L, importedRows = 1L
                )
            }
            files.chunked(250).forEach { smsDao.restoreArchiveFiles(it) }

            val messages = (0L..500L).map { index ->
                val sourceFileId = if (index == 0L) 1501L else 1000L + index
                SmsMessageEntity(
                    id = 2001L + index, archiveId = 501L, sourceFileId = sourceFileId,
                    sheetName = "SMS-$index", rowNumber = index + 1L,
                    senderRaw = "777123456", receiverRaw = "711123456",
                    senderNormalized = "+967777123456", receiverNormalized = "+967711123456",
                    body = "رسالة محفوظة $index", timestampMs = 123456L + index, importedAt = 160L + index
                )
            }
            messages.chunked(250).forEach { smsDao.restoreMessages(it) }

            val directoryCountBefore = database.directoryDao().getTotalEntriesCountSync()
            val backupRecoveryCode = "M8jK5zYv2QpR9sTd4aWc6nHf1LxB7uGe3iPo0rVq"
            val engine = BackupEngine(
                database = database,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x5A.toByte() } }
            )
            val manifest = FileOutputStream(backupFile).use { output ->
                engine.createEncryptedSmsArchiveBackup(
                    output, ownerPin, recoveryKey,
                    backupRecoveryCode = backupRecoveryCode
                )
            }
            assertEquals("SMS backup must be clearly typed.", "SMS_ARCHIVES", manifest.backupType)
            assertEquals(501L, manifest.smsArchivesCount)
            assertEquals(501L, manifest.smsArchiveFilesCount)
            assertEquals(501L, manifest.smsMessagesCount)
            assertEquals("SMS backup must not include directory rows.", 0L, manifest.entriesCount)

            smsDao.deleteAllMessages()
            smsDao.deleteAllArchiveFiles()
            smsDao.deleteAllArchives()
            val ownerPreview = FileInputStream(backupFile).use { input ->
                engine.inspectAndVerifyBackup(input, ownerPin, recoveryKey)
            }
            assertEquals("New SMS backups must use the portable V8 format.", 8, ownerPreview.manifest.formatVersion)
            engine.disposePreview(ownerPreview)

            // A second phone has a different Android Keystore key. The independent,
            // high-entropy backup recovery code must unlock this V8 archive there.
            val receivingEngine = BackupEngine(
                database = database,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x6B.toByte() } }
            )
            var rejectedWrongRecoveryCode = false
            try {
                FileInputStream(backupFile).use { input ->
                    receivingEngine.inspectAndVerifyBackup(
                        input, "", "", useDeviceCredential = true,
                        standardRecoveryCode = "incorrect-recovery-code"
                    )
                }
            } catch (_: SecurityException) {
                rejectedWrongRecoveryCode = true
            }
            assertTrue("A wrong portable recovery code must be rejected.", rejectedWrongRecoveryCode)

            val preview = FileInputStream(backupFile).use { input ->
                receivingEngine.inspectAndVerifyBackup(
                    input, "", "", useDeviceCredential = true,
                    standardRecoveryCode = backupRecoveryCode
                )
            }
            receivingEngine.restoreVerifiedBackup(preview)
            assertEquals(501L, smsDao.countArchives())
            assertEquals(501L, smsDao.countArchiveFiles())
            assertEquals(501L, smsDao.countAllMessages())
            val restoredMessages = smsDao.exportMessagesAfter(0L, 1000)
            assertEquals("All restored SMS rows must retain their original payload.", 501, restoredMessages.size)
            assertEquals("رسالة محفوظة 0", restoredMessages.first().body)
            assertEquals("رسالة محفوظة 500", restoredMessages.last().body)
            assertEquals("SMS-only restore must not replace or erase the phone directory.", directoryCountBefore, database.directoryDao().getTotalEntriesCountSync())
        } finally {
            database.close()
            backupFile.delete()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun smsNumberAssociationsReturnOneCardPerDumpAndEveryMessageInThatDump() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-association-files-${System.nanoTime()}.db"
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            dao.restoreArchives(
                listOf(
                    SmsArchiveEntity(
                        id = 701L, name = "تفريغات عام 2020", ownerName = "صاحب التفريغ الأول",
                        ownerPhone = "+967777123456", createdAt = 1L, updatedAt = 3L
                    ),
                    SmsArchiveEntity(
                        id = 702L, name = "تفريغات عام 2021", ownerName = "صاحب التفريغ الثاني",
                        ownerPhone = "+967777123456", createdAt = 2L, updatedAt = 4L
                    )
                )
            )
            dao.restoreArchiveFiles(
                listOf(
                    SmsArchiveFileEntity(
                        id = 801L, archiveId = 701L, fileName = "تفريغ الهاتف الأول.xlsx",
                        contentHash = "sms-association-file-one", importedAt = 1L
                    ),
                    SmsArchiveFileEntity(
                        id = 802L, archiveId = 702L, fileName = "تفريغ الهاتف الثاني.xlsx",
                        contentHash = "sms-association-file-two", importedAt = 2L
                    )
                )
            )
            val lookup = "+967777123456"
            dao.restoreMessages(
                listOf(
                    SmsMessageEntity(
                        id = 901L, archiveId = 701L, sourceFileId = 801L,
                        sheetName = "SMS", rowNumber = 1L, senderRaw = lookup,
                        receiverRaw = "+967711111111", senderNormalized = lookup,
                        receiverNormalized = "+967711111111", body = "رسالة للطرف الأول",
                        timestampMs = 100L, importedAt = 1L
                    ),
                    SmsMessageEntity(
                        id = 902L, archiveId = 701L, sourceFileId = 801L,
                        sheetName = "SMS", rowNumber = 2L, senderRaw = "+967722222222",
                        receiverRaw = lookup, senderNormalized = "+967722222222",
                        receiverNormalized = lookup, body = "رسالة من الطرف الثاني",
                        timestampMs = 200L, importedAt = 1L
                    ),
                    SmsMessageEntity(
                        id = 903L, archiveId = 701L, sourceFileId = 801L,
                        sheetName = "SMS", rowNumber = 3L, senderRaw = lookup,
                        receiverRaw = "+967733333333", senderNormalized = lookup,
                        receiverNormalized = "+967733333333", body = "رسالة لطرف ثالث",
                        timestampMs = 300L, importedAt = 1L
                    ),
                    SmsMessageEntity(
                        id = 904L, archiveId = 702L, sourceFileId = 802L,
                        sheetName = "SMS", rowNumber = 1L, senderRaw = lookup,
                        receiverRaw = "+967744444444", senderNormalized = lookup,
                        receiverNormalized = "+967744444444", body = "رسالة في التفريغ الثاني",
                        timestampMs = 400L, importedAt = 2L
                    )
                )
            )

            val associations = dao.findAssociationsAcrossArchives(lookup)
            assertEquals("A source dump file must yield one association row.", 2, associations.size)
            val firstDump = associations.single { it.sourceFileId == 801L }
            assertEquals(3L, firstDump.messageCount)
            assertEquals("صاحب التفريغ الأول", firstDump.ownerName)
            assertEquals("+967777123456", firstDump.ownerPhone)

            val firstDumpMessages = dao.getAssociationConversationMessages(
                archiveId = 701L, sourceFileId = 801L, lookupPhone = lookup,
                limit = 20, offset = 0
            )
            assertEquals("Opening a dump must show every message containing the searched phone.", 3, firstDumpMessages.size)
            assertEquals(
                setOf("رسالة للطرف الأول", "رسالة من الطرف الثاني", "رسالة لطرف ثالث"),
                firstDumpMessages.map { it.body }.toSet()
            )
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun standardUserCanRestoreDirectoryBackupOnAnotherDeviceWithPortableRecoveryCode() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceDatabaseName = "portable-directory-source-${System.nanoTime()}.db"
        val targetDatabaseName = "portable-directory-target-${System.nanoTime()}.db"
        val backupFile = File(context.cacheDir, "portable-directory-${System.nanoTime()}.daleel")
        val sourceDatabase = Room.databaseBuilder(context, DaleelDatabase::class.java, sourceDatabaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val targetDatabase = Room.databaseBuilder(context, DaleelDatabase::class.java, targetDatabaseName)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val ownerPin = "93817362"
        val recoveryKey = "A1B2-C3D4-E5F6"
        val portableCode = "x5G7rT9mQ2vN4cB6zK8pL1sD3aF5hJ7wY9uP0eR2"
        try {
            val sourceId = sourceDatabase.importSourceDao().insert(
                ImportSourceEntity(
                    fileName = "portable-directory.xlsx",
                    fileUriHash = "portable-directory-uri",
                    contentHash = "portable-directory-content",
                    sourceType = "EXCEL",
                    sheetOrTableCount = 1,
                    totalRecordsImported = 1,
                    validPhoneCount = 1,
                    invalidPhoneCount = 0,
                    nameOnlyCount = 0
                )
            )
            sourceDatabase.directoryDao().insertAll(
                listOf(
                    DirectoryEntryEntity(
                        sourceId = sourceId,
                        rawName = "اسم صاحب الدليل",
                        normalizedName = "اسم صاحب الدليل",
                        condensedName = "اسمصاحبدليل",
                        rawPhone = "777123456",
                        normalizedPhone = "+967777123456",
                        nationalDigits = "777123456",
                        countryCode = "YE",
                        isYemeni = true,
                        isInternational = false,
                        isValidPhone = true,
                        hasPhone = true,
                        phoneValidationReason = "VALID",
                        sheetOrTableName = "contacts",
                        rowNumber = 1,
                        sourceColumnName = "phone",
                        recordFingerprint = "portable-directory-row"
                    )
                )
            )
            sourceDatabase.internalDirectoryDao().insertImportBatch(
                sourceId,
                mutableListOf(
                    InternalDirectoryImportRow(
                        phoneKey = "+967777123456",
                        rawPhone = "777123456",
                        nationalDigits = "777123456",
                        countryCode = "YE",
                        isValid = true,
                        rawName = "اسم صاحب الدليل",
                        normalizedName = "اسم صاحب الدليل",
                        condensedName = "اسمصاحبدليل",
                        createdAt = System.currentTimeMillis()
                    )
                )
            )

            val sourceEngine = BackupEngine(
                database = sourceDatabase,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x31.toByte() } }
            )
            val manifest = FileOutputStream(backupFile).use { output ->
                sourceEngine.createEncryptedBackup(
                    outputStream = output,
                    ownerPin = ownerPin,
                    recoveryKey = recoveryKey,
                    includeExternalSourceIds = emptySet(),
                    backupRecoveryCode = portableCode
                )
            }
            assertEquals(8, manifest.formatVersion)
            assertEquals(1L, manifest.compactPhonesCount)

            // Different local key simulates a separate Android installation.
            val targetEngine = BackupEngine(
                database = targetDatabase,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x6D.toByte() } }
            )
            val preview = FileInputStream(backupFile).use { input ->
                targetEngine.inspectAndVerifyBackup(
                    input,
                    ownerPin = "",
                    recoveryKey = "",
                    useDeviceCredential = true,
                    standardRecoveryCode = portableCode
                )
            }
            targetEngine.restoreVerifiedBackup(preview)

            assertEquals(1L, targetDatabase.directoryDao().getTotalEntriesCountSync())
            assertEquals(1L, targetDatabase.internalDirectoryDao().countPhones())
        } finally {
            sourceDatabase.close()
            targetDatabase.close()
            backupFile.delete()
            context.deleteDatabase(sourceDatabaseName)
            context.deleteDatabase(targetDatabaseName)
        }
    }

    @Test
    fun portableBackupRecoveryIndexPersistsBackupNameAndCodeInEncryptedStore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = com.example.security.BackupRecoveryIndexStore(context)
        val recoveryCode = "F7pR2mK9vQ4xB6nD8sT1aW3cH5jL0uYzG9eP2rV4"
        val createdAt = System.currentTimeMillis()
        val entry = store.add(
            displayName = "دليل الأرقام - نسخة اختبار فهرس الاستعادة",
            backupType = "DIRECTORY",
            createdAt = createdAt,
            recoveryCode = recoveryCode
        )
        try {
            val persisted = com.example.security.BackupRecoveryIndexStore(context)
                .list()
                .single { it.id == entry.id }

            assertEquals(entry.displayName, persisted.displayName)
            assertEquals(entry.backupType, persisted.backupType)
            assertEquals(entry.createdAt, persisted.createdAt)
            assertEquals(recoveryCode, persisted.recoveryCode)
        } finally {
            store.remove(entry.id)
            assertTrue(
                "Removing one recovery-index item must not leave it available.",
                store.list().none { it.id == entry.id }
            )
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
