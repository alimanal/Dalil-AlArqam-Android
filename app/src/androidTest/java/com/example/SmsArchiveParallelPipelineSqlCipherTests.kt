package com.example

import androidx.room.Room
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import com.example.domain.sms.SmsSheetImportMapping
import com.example.domain.sms.SmsRawSpreadsheetRow
import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsImportPipeline
import com.example.domain.sms.SmsArchiveImportWorker
import com.example.DaleelApplication
import androidx.work.workDataOf
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.ListenableWorker
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.dao.insertMessagesDeduplicatedFast
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.security.BackupEngine
import com.example.domain.sms.SmsArchiveParallelBatchPipeline
import com.example.domain.sms.SmsArchiveImportTaskJournal
import com.example.domain.sms.SmsArchiveImportTask
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import com.example.data.db.dao.SmsArchiveOverview
import com.example.ui.viewmodel.SmsArchiveHierarchyBuilder
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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
    fun archiveOverviewDoesNotRecountMessageRowsUntilSourceFileCompletion() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-overview-invalidation-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val emissions = Channel<List<SmsArchiveOverview>>(Channel.UNLIMITED)
        var observer: kotlinx.coroutines.Job? = null
        var archiveId = 0L
        try {
            database.openHelper.writableDatabase
            val dao = database.smsArchiveDao()
            archiveId = dao.insertArchive(
                SmsArchiveEntity(
                    name = "SQLCipher archive overview invalidation",
                    ownerName = "CI",
                    ownerPhone = "+967771234567",
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            val sourceFileId = dao.insertArchiveFile(
                SmsArchiveFileEntity(
                    archiveId = archiveId,
                    fileName = "overview-invalidation.xlsx",
                    contentHash = "overview-invalidation-${System.nanoTime()}",
                    importedAt = 1L,
                    status = "IMPORTING"
                )
            )

            observer = launch(Dispatchers.IO) {
                dao.observeArchives().collect { snapshot -> emissions.send(snapshot) }
            }
            val initial = withTimeout(5_000L) { emissions.receive().single() }
            assertEquals(0L, initial.messageCount)

            // Only sms_messages changes here. It must not invalidate the overview query.
            dao.restoreMessages(
                listOf(
                    SmsMessageEntity(
                        archiveId = archiveId,
                        sourceFileId = sourceFileId,
                        sheetName = "Messages",
                        rowNumber = 1L,
                        senderRaw = "+967771234567",
                        receiverRaw = "+967770000001",
                        senderNormalized = "+967771234567",
                        receiverNormalized = "+967770000001",
                        body = "SQLCipher invalidation test message",
                        timestampMs = 1_800_000_000_001L,
                        importedAt = 1_800_000_000_100L
                    )
                )
            )
            val unexpectedMessageWriteEmission = withTimeoutOrNull(750L) { emissions.receive() }
            assertEquals(
                "An SMS insert transaction must not re-run the archive overview COUNT(*) query.",
                null,
                unexpectedMessageWriteEmission
            )

            // File completion is the deliberate refresh boundary; the final count must now appear.
            dao.updateFileStats(
                fileId = sourceFileId,
                totalRows = 1L,
                importedRows = 1L,
                excludedRows = 0L,
                invalidRows = 0L,
                reviewRows = 0L,
                status = "COMPLETED"
            )
            val fileOnlyEmission = withTimeoutOrNull(300L) { emissions.receive() }
            assertEquals(
                "File status writes alone must not run the archive overview COUNT(*) query.",
                null,
                fileOnlyEmission
            )
            dao.invalidateArchiveOverview()
            val completed = withTimeout(5_000L) { emissions.receive().single() }
            assertEquals(1L, completed.messageCount)
            assertEquals(1, completed.fileCount)
        } finally {
            observer?.cancelAndJoin()
            emissions.close()
            database.close()
            passphrase.fill(0)
            if (archiveId > 0L) context.deleteDatabase(databaseName)
            File(databaseFile.path + "-wal").delete()
            File(databaseFile.path + "-shm").delete()
        }
    }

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
                            ownerPhone = ownerPhone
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
            passphrase.fill(0)
        }
    }

    @Test
    fun bulkYearMovePreservesMessagesFilesOwnersAndRemovesOnlyEmptyOldContainers() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-year-move-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            val now = System.currentTimeMillis()
            val oldYearContainer = dao.insertArchive(
                SmsArchiveEntity(name = "أرشيف عام 2020", createdAt = now, updatedAt = now,
                    isPeriodContainer = true, archiveYear = 2020)
            )
            val retainedYearContainer = dao.insertArchive(
                SmsArchiveEntity(name = "أرشيف عام 2022", createdAt = now, updatedAt = now,
                    isPeriodContainer = true, archiveYear = 2022)
            )
            val yearWithMonthMarker = dao.insertArchive(
                SmsArchiveEntity(name = "أرشيف عام 2019", createdAt = now, updatedAt = now,
                    isPeriodContainer = true, archiveYear = 2019)
            )
            val monthMarker = dao.insertArchive(
                SmsArchiveEntity(name = "أرشيف شهر 3 2019", createdAt = now, updatedAt = now,
                    isPeriodContainer = true, archiveYear = 2019, archiveMonth = 3)
            )
            val firstArchive = dao.insertArchive(
                SmsArchiveEntity(name = "أحمد", ownerName = "أحمد", ownerPhone = "+967777000001",
                    ownerPhoneAliases = "|+967711111111|", folderUri = "content://folder/first",
                    collectionName = "تفريغات 2020", collectionId = "collection-2020",
                    createdAt = now, updatedAt = now, archiveYear = 2020, archiveMonth = 4,
                    archiveNote = "أبريل")
            )
            val secondArchive = dao.insertArchive(
                SmsArchiveEntity(name = "محمد", ownerName = "محمد", ownerPhone = "+967777000002",
                    createdAt = now, updatedAt = now, archiveYear = 2022, archiveMonth = 11)
            )
            val archiveIn2019 = dao.insertArchive(
                SmsArchiveEntity(name = "سالم", ownerName = "سالم", ownerPhone = "+967777000004",
                    createdAt = now, updatedAt = now, archiveYear = 2019, archiveMonth = 3)
            )
            val remainingArchive = dao.insertArchive(
                SmsArchiveEntity(name = "علي", ownerName = "علي", ownerPhone = "+967777000003",
                    createdAt = now, updatedAt = now, archiveYear = 2022, archiveMonth = 12)
            )
            val firstFile = dao.insertArchiveFile(
                SmsArchiveFileEntity(archiveId = firstArchive, fileName = "first.xlsx",
                    contentHash = "move-first", importedAt = now, totalRows = 1, importedRows = 1)
            )
            val secondFile = dao.insertArchiveFile(
                SmsArchiveFileEntity(archiveId = secondArchive, fileName = "second.xls",
                    contentHash = "move-second", importedAt = now, totalRows = 1, importedRows = 1)
            )
            dao.insertMessages(listOf(
                SmsMessageEntity(archiveId = firstArchive, sourceFileId = firstFile, sheetName = "SMS",
                    rowNumber = 1, senderRaw = "+967777000001", receiverRaw = "+967770000001",
                    senderNormalized = "+967777000001", receiverNormalized = "+967770000001",
                    body = "رسالة أحمد", timestampMs = now, importedAt = now),
                SmsMessageEntity(archiveId = secondArchive, sourceFileId = secondFile, sheetName = "SMS",
                    rowNumber = 1, senderRaw = "+967777000002", receiverRaw = "+967770000002",
                    senderNormalized = "+967777000002", receiverNormalized = "+967770000002",
                    body = "رسالة محمد", timestampMs = now + 1, importedAt = now)
            ))

            assertEquals(3, dao.moveArchivesToYear(listOf(firstArchive, secondArchive, archiveIn2019), 2026))
            val movedFirst = dao.getArchive(firstArchive)!!
            val movedSecond = dao.getArchive(secondArchive)!!
            assertEquals(2026, movedFirst.archiveYear)
            assertEquals(4, movedFirst.archiveMonth)
            assertEquals("أبريل", movedFirst.archiveNote)
            assertEquals("+967777000001", movedFirst.ownerPhone)
            assertEquals("|+967711111111|", movedFirst.ownerPhoneAliases)
            assertEquals("أحمد", movedFirst.ownerName)
            assertEquals("content://folder/first", movedFirst.folderUri)
            assertEquals("collection-2020", movedFirst.collectionId)
            assertEquals(2026, movedSecond.archiveYear)
            assertEquals(11, movedSecond.archiveMonth)
            assertNotNull(dao.findPeriodContainer(2026, null))
            assertNull("An emptied 2020 year container should be removed.", dao.getArchive(oldYearContainer))
            assertNotNull("A year with another month archive must retain its container.", dao.getArchive(retainedYearContainer))
            assertNotNull("A year with a remaining month marker must retain its container.", dao.getArchive(yearWithMonthMarker))
            assertNotNull("Moving a month must not delete its month marker.", dao.getArchive(monthMarker))
            assertEquals(2026, dao.getArchive(archiveIn2019)!!.archiveYear)
            assertEquals(remainingArchive, dao.getArchive(remainingArchive)!!.id)
            assertEquals(2L, dao.countArchiveFiles())
            assertEquals(2L, dao.countAllMessages())
            val movedFiles = dao.exportFilesAfter(0L, 10)
            assertEquals(setOf(firstFile, secondFile), movedFiles.map { it.id }.toSet())
            assertEquals(mapOf(firstFile to firstArchive, secondFile to secondArchive),
                movedFiles.associate { it.id to it.archiveId })
            val movedMessages = dao.exportMessagesAfter(0L, 10)
            assertEquals(setOf(firstFile, secondFile), movedMessages.map { it.sourceFileId }.toSet())
            assertEquals(setOf("رسالة أحمد", "رسالة محمد"), movedMessages.map { it.body }.toSet())
            val movedHierarchy = SmsArchiveHierarchyBuilder.build(dao.observeArchives().first())
            assertEquals(3, movedHierarchy.years.first { it.year == 2026 }.months.sumOf { it.archiveCount })
            assertEquals(1, movedHierarchy.years.first { it.year == 2022 }.months.sumOf { it.archiveCount })

            assertEquals(1, dao.moveArchivesToYear(listOf(remainingArchive), 2026))
            assertNotNull("The existing target year container must be reused.", dao.findPeriodContainer(2026, null))
            assertEquals(2L, dao.countArchiveFiles())
            assertEquals(2L, dao.countAllMessages())
        } finally {
            database.close()
            passphrase.fill(0)
            databaseFile.delete()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun sqlCipherSmsBackupRestorePreservesClassificationAndRepairsLegacyYearContainers() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-classified-backup-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val backupFile = File(context.cacheDir, "sms-classified-backup-${System.nanoTime()}.daleel")
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val dao = database.smsArchiveDao()
            val now = System.currentTimeMillis()
            val year2020Container = dao.insertArchive(SmsArchiveEntity(name = "أرشيف عام 2020", createdAt = now,
                updatedAt = now, isPeriodContainer = true, archiveYear = 2020))
            val year2026Container = dao.insertArchive(SmsArchiveEntity(name = "أرشيف عام 2026", createdAt = now,
                updatedAt = now, isPeriodContainer = true, archiveYear = 2026))
            val april = dao.insertArchive(SmsArchiveEntity(
                name = "أحمد", folderUri = "content://sms/folder/ahmed",
                ownerName = "أحمد", ownerPhone = "+967777000001",
                ownerPhoneAliases = "|+967711111111|", createdAt = now, updatedAt = now,
                collectionName = "تفريغات 2020", collectionId = "collection-2020",
                archiveYear = 2020, archiveMonth = 4, archiveNote = "تفريغ أبريل"
            ))
            val december = dao.insertArchive(SmsArchiveEntity(
                name = "محمد", folderUri = "content://sms/folder/mohamed",
                ownerName = "محمد", ownerPhone = "+967777000002",
                createdAt = now, updatedAt = now, archiveYear = 2026, archiveMonth = 12
            ))
            val aprilFile = dao.insertArchiveFile(SmsArchiveFileEntity(
                archiveId = april, fileName = "ahmed.xlsx", contentHash = "backup-ahmed",
                importedAt = now, totalRows = 1, importedRows = 1
            ))
            val decemberFile = dao.insertArchiveFile(SmsArchiveFileEntity(
                archiveId = december, fileName = "mohamed.xlsm", contentHash = "backup-mohamed",
                importedAt = now, totalRows = 1, importedRows = 1
            ))
            dao.insertMessages(listOf(
                SmsMessageEntity(archiveId = april, sourceFileId = aprilFile, sheetName = "SMS",
                    rowNumber = 1, senderRaw = "+967777000001", receiverRaw = "+967770000001",
                    senderNormalized = "+967777000001", receiverNormalized = "+967770000001",
                    body = "رسالة أبريل", timestampMs = now, importedAt = now),
                SmsMessageEntity(archiveId = december, sourceFileId = decemberFile, sheetName = "SMS",
                    rowNumber = 1, senderRaw = "+967777000002", receiverRaw = "+967770000002",
                    senderNormalized = "+967777000002", receiverNormalized = "+967770000002",
                    body = "رسالة ديسمبر", timestampMs = now + 1, importedAt = now)
            ))
            val engine = BackupEngine(
                database = database,
                filesDir = context.filesDir,
                deviceKeyProvider = { ByteArray(32) { 0x5A.toByte() } }
            )
            val manifest = FileOutputStream(backupFile).use {
                engine.createEncryptedSmsArchiveBackup(it, "93817362", "A1B2-C3D4-E5F6")
            }
            assertEquals(4L, manifest.smsArchivesCount)
            assertEquals(2L, manifest.smsArchiveFilesCount)
            assertEquals(2L, manifest.smsMessagesCount)

            dao.deleteAllMessages()
            dao.deleteAllArchiveFiles()
            dao.deleteAllArchives()
            val preview = FileInputStream(backupFile).use {
                engine.inspectAndVerifyBackup(it, "93817362", "A1B2-C3D4-E5F6")
            }
            engine.restoreVerifiedBackup(preview)
            assertEquals(4L, dao.countArchives())
            assertEquals(2L, dao.countArchiveFiles())
            assertEquals(2L, dao.countAllMessages())
            val restoredApril = dao.getArchive(april)!!
            assertEquals(april, restoredApril.id)
            assertEquals(2020, restoredApril.archiveYear)
            assertEquals(4, restoredApril.archiveMonth)
            assertEquals("تفريغ أبريل", restoredApril.archiveNote)
            assertEquals("تفريغات 2020", restoredApril.collectionName)
            assertEquals("collection-2020", restoredApril.collectionId)
            assertEquals("|+967711111111|", restoredApril.ownerPhoneAliases)
            assertEquals("أحمد", restoredApril.ownerName)
            assertEquals("+967777000001", restoredApril.ownerPhone)
            assertEquals("content://sms/folder/ahmed", restoredApril.folderUri)
            assertEquals(december, dao.getArchive(december)!!.id)
            assertEquals(2026, dao.getArchive(december)!!.archiveYear)
            assertEquals(12, dao.getArchive(december)!!.archiveMonth)
            assertEquals(true, dao.getArchive(year2020Container)!!.isPeriodContainer)
            assertEquals(2020, dao.getArchive(year2020Container)!!.archiveYear)
            assertEquals(true, dao.getArchive(year2026Container)!!.isPeriodContainer)
            val restoredFiles = dao.exportFilesAfter(0L, 10)
            assertEquals(setOf(aprilFile, decemberFile), restoredFiles.map { it.id }.toSet())
            assertEquals(mapOf(aprilFile to april, decemberFile to december),
                restoredFiles.associate { it.id to it.archiveId })
            val restoredMessages = dao.exportMessagesAfter(0L, 10)
            assertEquals(setOf(aprilFile, decemberFile), restoredMessages.map { it.sourceFileId }.toSet())
            assertEquals(setOf("رسالة أبريل", "رسالة ديسمبر"), restoredMessages.map { it.body }.toSet())
            assertNotNull(dao.findPeriodContainer(dao.getArchive(april)!!.archiveYear!!, null))
            assertNotNull(dao.findPeriodContainer(dao.getArchive(december)!!.archiveYear!!, null))
            val restoredHierarchy = SmsArchiveHierarchyBuilder.build(dao.observeArchives().first())
            assertEquals(setOf(2020, 2026), restoredHierarchy.years.map { it.year }.toSet())
            assertEquals(1, restoredHierarchy.years.first { it.year == 2020 }.months.single { it.month == 4 }.archiveCount)
            assertEquals(1, restoredHierarchy.years.first { it.year == 2026 }.months.single { it.month == 12 }.archiveCount)

            // Simulate an older archive backup that includes archiveYear/archiveMonth
            // on handset rows but has no explicit annual container records.
            dao.deleteAllMessages()
            dao.deleteAllArchiveFiles()
            dao.deleteAllArchives()
            val legacy2024 = dao.insertArchive(SmsArchiveEntity(name = "قديم 2024", ownerName = "قديم",
                createdAt = now, updatedAt = now, archiveYear = 2024, archiveMonth = 2))
            val legacy2025 = dao.insertArchive(SmsArchiveEntity(name = "قديم 2025", ownerName = "قديم آخر",
                createdAt = now, updatedAt = now, archiveYear = 2025, archiveMonth = 8))
            val legacyManifest = FileOutputStream(backupFile).use {
                engine.createEncryptedSmsArchiveBackup(it, "93817362", "A1B2-C3D4-E5F6")
            }
            assertEquals(2L, legacyManifest.smsArchivesCount)
            dao.deleteAllMessages()
            dao.deleteAllArchiveFiles()
            dao.deleteAllArchives()
            val legacyPreview = FileInputStream(backupFile).use {
                engine.inspectAndVerifyBackup(it, "93817362", "A1B2-C3D4-E5F6")
            }
            engine.restoreVerifiedBackup(legacyPreview)
            assertEquals(4L, dao.countArchives())
            assertEquals(2024, dao.getArchive(legacy2024)!!.archiveYear)
            assertEquals(2, dao.getArchive(legacy2024)!!.archiveMonth)
            assertEquals(2025, dao.getArchive(legacy2025)!!.archiveYear)
            assertEquals(8, dao.getArchive(legacy2025)!!.archiveMonth)
            assertNotNull(dao.findPeriodContainer(2024, null))
            assertNotNull(dao.findPeriodContainer(2025, null))
            assertEquals(setOf(2024, 2025), dao.exportArchivesAfter(0L, 20)
                .filter { it.isPeriodContainer }.mapNotNull { it.archiveYear }.toSet())
            val legacyHierarchy = SmsArchiveHierarchyBuilder.build(dao.observeArchives().first())
            assertEquals(setOf(2024, 2025), legacyHierarchy.years.map { it.year }.toSet())
        } finally {
            database.close()
            passphrase.fill(0)
            databaseFile.delete()
            backupFile.delete()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun rowCheckpointResumesAfterSqlCipherCommitWindowWithoutLosingOrDuplicatingRows() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sms-row-checkpoint-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val database = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        val batchId = "row-checkpoint-${System.nanoTime()}"
        val taskId = "row-checkpoint-task-${System.nanoTime()}"
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            database.openHelper.writableDatabase
            val dao = database.smsArchiveDao()
            val ownerPhone = "+967771234567"
            val archiveId = dao.insertArchive(
                SmsArchiveEntity(
                    name = "SQLCipher row checkpoint integration",
                    ownerName = "CI",
                    ownerPhone = ownerPhone,
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
            val sourceFileId = dao.insertArchiveFile(
                SmsArchiveFileEntity(
                    archiveId = archiveId,
                    fileName = "row-checkpoint.xlsx",
                    contentHash = "row-checkpoint-content",
                    importedAt = 1L,
                    status = "IMPORTING"
                )
            )
            val task = SmsArchiveImportTask(
                taskId = taskId,
                archiveId = archiveId,
                fileName = "row-checkpoint.xlsx",
                stagedFilePath = File(context.cacheDir, "row-checkpoint.xlsx").absolutePath,
                contentHash = "row-checkpoint-content",
                mappingsJson = "[]",
                sourceFileId = sourceFileId,
                batchId = batchId,
                lastCommittedRowNumber = 0L
            )
            journal.saveBatch(listOf(task))

            fun message(row: Long, body: String) = SmsMessageEntity(
                archiveId = archiveId,
                sourceFileId = sourceFileId,
                sheetName = "Messages",
                rowNumber = row,
                senderRaw = ownerPhone,
                receiverRaw = "+967770000001",
                senderNormalized = ownerPhone,
                receiverNormalized = "+967770000001",
                body = body,
                timestampMs = 1_800_000_000_000L + row,
                importedAt = 1_800_000_000_100L
            )

            // Simulate process death after SQLCipher committed row 1 but before the
            // separate AtomicFile journal checkpoint was advanced.
            val firstCommit = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = listOf(message(1L, "committed before crash")),
                ownerPhone = ownerPhone,
                detectSourceRowReplay = false
            )
            assertEquals(1, firstCommit.inserted)
            assertEquals(0L, journal.get(taskId)!!.lastCommittedRowNumber)

            // A replacement Worker must replay from row 1. The SQLCipher source-row
            // identity recognizes the already committed row, then allows row 2 to insert.
            val afterCrashReplay = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = listOf(
                    message(1L, "committed before crash"),
                    message(2L, "committed after resume")
                ),
                ownerPhone = ownerPhone,
                detectSourceRowReplay = true
            )
            assertEquals(1, afterCrashReplay.inserted)
            assertEquals(0, afterCrashReplay.duplicateInArchive)
            assertEquals(0, afterCrashReplay.ignoredSourceRowConflicts)
            assertEquals(2L, dao.countMessagesForSourceFile(sourceFileId))

            val recoveredTask = journal.get(taskId)!!
            assertEquals(0L, recoveredTask.lastCommittedRowNumber)
            // This save is deliberately after the successful Room/SQLCipher transaction.
            journal.save(
                recoveredTask.copy(
                    lastCommittedRowNumber = 2L,
                    committedTotalRows = 2L,
                    committedInsertedRows = 1L,
                    committedDuplicateRows = 0L
                )
            )

            // Simulate another Worker instance and ensure the complete durable counters
            // are restored before it continues beyond the committed row cursor.
            val resumed = SmsArchiveImportTaskJournal(context).get(taskId)!!
            assertEquals(2L, resumed.lastCommittedRowNumber)
            assertEquals(2L, resumed.committedTotalRows)
            assertEquals(1L, resumed.committedInsertedRows)
            assertEquals(0L, resumed.committedDuplicateRows)
            val finalChunk = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = listOf(message(3L, "third row after resume")),
                ownerPhone = ownerPhone,
                detectSourceRowReplay = true
            )
            assertEquals(1, finalChunk.inserted)
            journal.save(
                resumed.copy(
                    lastCommittedRowNumber = 3L,
                    committedTotalRows = 3L,
                    committedInsertedRows = 2L,
                    committedDuplicateRows = 0L
                )
            )
            assertEquals(3L, dao.countMessagesForSourceFile(sourceFileId))
            assertEquals(3L, SmsArchiveImportTaskJournal(context).get(taskId)!!.lastCommittedRowNumber)
        } finally {
            journal.delete(taskId)
            journal.deleteBatch(batchId)
            database.close()
            passphrase.fill(0)
            context.deleteDatabase(databaseName)
            File(databaseFile.path + "-wal").delete()
            File(databaseFile.path + "-shm").delete()
        }
    }

    @Test
    fun actualBatchWorkerResumesCommittedSqlCipherRowAndCompletesArchive() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as DaleelApplication
        val database = app.container.databaseManager.getDatabase()
        database.openHelper.writableDatabase
        val dao = database.smsArchiveDao()
        val ownerPhone = "+967771234567"
        val peerPhone = "+967770000001"
        val now = System.currentTimeMillis()
        val archiveId = dao.insertArchive(
            SmsArchiveEntity(
                name = "SQLCipher real SMS Worker integration",
                ownerName = "CI Worker",
                ownerPhone = ownerPhone,
                createdAt = now,
                updatedAt = now
            )
        )
        val contentHash = "sms-worker-e2e-" + UUID.randomUUID().toString()
        val sourceFileId = dao.insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "sms-worker-e2e.xlsx",
                contentHash = contentHash,
                importedAt = now,
                status = "IMPORTING"
            )
        )
        val batchId = "worker-e2e-" + UUID.randomUUID().toString()
        val taskId = "worker-task-" + UUID.randomUUID().toString()
        val stagedFile = File(context.cacheDir, "sms-worker-e2e-" + UUID.randomUUID().toString() + ".xlsx")
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            fun cell(reference: String, value: String): String =
                "<c r=\"$reference\" t=\"inlineStr\"><is><t>$value</t></is></c>"

            fun row(number: Int, values: List<String>): String =
                "<row r=\"$number\">" + values.mapIndexed { column, value ->
                    cell("${('A'.code + column).toChar()}$number", value)
                }.joinToString("") + "</row>"

            val headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
            val firstValues = listOf(
                ownerPhone,
                peerPhone,
                "2026-12-05 14:35:00",
                "2026-12-05 14:36:00",
                "رسالة شخصية محفوظة قبل توقف العامل"
            )
            val secondValues = listOf(
                ownerPhone,
                peerPhone,
                "2026-12-05 14:37:00",
                "2026-12-05 14:38:00",
                "رسالة شخصية بعد استئناف العامل"
            )
            val worksheet = """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>${row(1, headers)}${row(2, firstValues)}${row(3, secondValues)}</sheetData></worksheet>"""
            ZipOutputStream(stagedFile.outputStream().buffered()).use { zip ->
                fun addEntry(name: String, value: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                addEntry(
                    "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
                )
                addEntry(
                    "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
                )
                addEntry("xl/worksheets/sheet1.xml", worksheet)
            }

            val mapping = SmsSheetImportMapping(
                sheetName = "Messages",
                senderColumn = 0,
                receiverColumn = 1,
                bodyColumn = 4,
                dateColumn = 2,
                receivedTimestampColumn = 3,
                sentTimestampColumn = 2,
                ownerPhone = ownerPhone,
                ownerName = "CI Worker",
                sheetEntryPath = "xl/worksheets/sheet1.xml",
                hasHeaderRow = true,
                headerRowNumber = 1L,
                ownerPhoneRequired = true
            )
            val serializedMapping = Json.encodeToString(listOf(mapping))
            val preexistingMessage = SmsImportPipeline.mapRow(
                row = SmsRawSpreadsheetRow("Messages", 2L, firstValues),
                mapping = mapping.toDomain(),
                archiveId = archiveId,
                sourceFileId = sourceFileId
            ).message ?: throw AssertionError("The SQLCipher replay fixture must map to a valid SMS message.")
            val preexisting = dao.insertMessagesDeduplicatedFast(
                database = database,
                messages = listOf(preexistingMessage),
                ownerPhone = ownerPhone,
                detectSourceRowReplay = false
            )
            assertEquals(1, preexisting.inserted)
            assertEquals(1L, dao.countMessagesForSourceFile(sourceFileId))

            journal.saveBatch(
                listOf(
                    SmsArchiveImportTask(
                        taskId = taskId,
                        archiveId = archiveId,
                        fileName = "sms-worker-e2e.xlsx",
                        stagedFilePath = stagedFile.absolutePath,
                        contentHash = contentHash,
                        mappingsJson = serializedMapping,
                        sourceFileId = sourceFileId,
                        batchId = batchId,
                        batchIndex = 1,
                        batchCount = 1
                    )
                )
            )

            // The production Worker deliberately requires the Application type so it
            // uses the real SQLCipher DatabaseManager and the app's encryption key.
            val worker = TestListenableWorkerBuilder<SmsArchiveImportWorker>(
                app,
                inputData = workDataOf(SmsArchiveImportWorker.KEY_BATCH_ID to batchId)
            ).build()
            val workResult = worker.doWork()

            assertTrue("The real SMS batch worker must finish successfully.", workResult is ListenableWorker.Result.Success)
            // The Worker owns a separate journal instance; reopen after doWork() to
            // assert the manifest persisted to disk rather than the pre-run in-memory cache.
            val completed = requireNotNull(SmsArchiveImportTaskJournal(context).getBatchManifest(batchId))
            assertEquals(true, completed.isComplete)
            assertEquals(1, completed.importedFiles)
            assertEquals(2L, completed.totalRows)
            assertEquals(2L, completed.importedRows)
            assertEquals(
                "A replay of the committed row from this same source file is not an archive-level duplicate.",
                0L,
                completed.duplicateRows
            )
            assertEquals(2L, dao.countMessagesForSourceFile(sourceFileId))
            assertEquals("COMPLETED", dao.observeFiles(archiveId).first().single().status)
        } finally {
            journal.deleteBatch(batchId)
            stagedFile.delete()
            dao.deleteArchive(archiveId)
        }
    }



    @Test
    fun sixColumnXlsxFilesWith626And5004MessagesPreviewAndArchiveAllRowsInSqlCipher() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as DaleelApplication
        val database = app.container.databaseManager.getDatabase()
        database.openHelper.writableDatabase
        val dao = database.smsArchiveDao()
        val ownerPhone = "+967771234567"
        val peerPhone = "+967712345678"
        val now = System.currentTimeMillis()
        val archiveId = dao.insertArchive(
            SmsArchiveEntity(
                name = "SQLCipher six-column XLSX regression",
                ownerName = "CI six-column",
                ownerPhone = ownerPhone,
                createdAt = now,
                updatedAt = now
            )
        )
        val batchId = "six-column-batch-" + UUID.randomUUID().toString()
        val taskIds = listOf(
            "six-column-task-1-" + UUID.randomUUID().toString(),
            "six-column-task-2-" + UUID.randomUUID().toString()
        )
        val files = listOf(
            File(context.cacheDir, "SMS_31-يناير-2024_10-00-${UUID.randomUUID()}.xlsx") to
                Triple("SMS_31-يناير-2024_10-00.xlsx", 626, "2024-01-31 10:00:00"),
            File(context.cacheDir, "SMS_٠١-فبراير-٢٠٢٤-٠٧-٥١-${UUID.randomUUID()}.xlsx") to
                Triple("SMS_٠١-فبراير-٢٠٢٤-٠٧-٥١.xlsx", 5_004, "2024-02-01 07:51:00")
        )
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            fun inlineCell(reference: String, value: String): String =
                "<c r=\"$reference\" t=\"inlineStr\"><is><t>$value</t></is></c>"

            fun numericCell(reference: String, value: Int): String =
                "<c r=\"$reference\"><v>$value</v></c>"

            fun writeWorkbook(file: File, messageCount: Int, date: String, bodyPrefix: String) {
                ZipOutputStream(file.outputStream().buffered()).use { zip ->
                    fun addEntry(name: String, value: String) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(value.toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                    addEntry(
                        "xl/workbook.xml",
                        """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
                    )
                    addEntry(
                        "xl/_rels/workbook.xml.rels",
                        """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
                    )
                    zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                    zip.write("""<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>""".toByteArray(Charsets.UTF_8))
                    val headers = listOf("SNo", "Name", "Phone", "Body", "Date", "Type")
                    val headerXml = "<row r=\"1\">" + headers.mapIndexed { index, value ->
                        inlineCell("${('A'.code + index).toChar()}1", value)
                    }.joinToString("") + "</row>"
                    zip.write(headerXml.toByteArray(Charsets.UTF_8))
                    for (index in 1..messageCount) {
                        val rowNumber = index + 1
                        val type = if (index % 2 == 0) "Inbox" else "Sent"
                        val rowXml = buildString {
                            append("<row r=\"$rowNumber\">")
                            append(numericCell("A$rowNumber", index))
                            append(inlineCell("B$rowNumber", "Peer $index"))
                            append(inlineCell("C$rowNumber", peerPhone))
                            append(inlineCell("D$rowNumber", "$bodyPrefix message $index"))
                            append(inlineCell("E$rowNumber", date))
                            append(inlineCell("F$rowNumber", type))
                            append("</row>")
                        }
                        zip.write(rowXml.toByteArray(Charsets.UTF_8))
                    }
                    zip.write("</sheetData></worksheet>".toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }

            val tasks = ArrayList<SmsArchiveImportTask>(2)
            files.forEachIndexed { index, (stagedFile, details) ->
                val (displayName, messageCount, date) = details
                writeWorkbook(stagedFile, messageCount, date, "six-column-$index")
                assertTrue("The generated XLSX must exist before inspection.", stagedFile.isFile)

                val previewStarted = System.nanoTime()
                val inspection = SmsTemplatePeek.inspectWithSnapshot(displayName, stagedFile)
                val previewElapsedMs = (System.nanoTime() - previewStarted) / 1_000_000L
                assertEquals("The six-column sample must pass staging inspection: $displayName",
                    SmsTemplatePeekResult.MATCH, inspection.result)
                assertEquals(6, inspection.sampleRows.size)
                val previewBudgetMs = InstrumentationRegistry.getArguments()
                    .getString("smsPreviewBudgetMs")
                    ?.toLongOrNull()
                    ?: 500L
                assertTrue(
                    "The bounded snapshot must finish in under ${previewBudgetMs}ms for $displayName; actual ${previewElapsedMs}ms.",
                    previewElapsedMs < previewBudgetMs
                )

                val detection = SmsColumnDetector.detect(inspection.sampleRows)
                val auto = requireNotNull(detection.mapping) {
                    "The SNo/Name/Phone/Body/Date/Type sample must yield an automatic mapping."
                }
                assertEquals(2, auto.peerPhoneColumn)
                assertEquals(3, auto.bodyColumn)
                assertEquals(4, auto.dateColumn)
                assertEquals(5, auto.directionColumn)
                assertEquals(1, auto.peerNameColumn)

                val contentHash = "six-column-${UUID.randomUUID()}"
                val sourceFileId = dao.insertArchiveFile(
                    SmsArchiveFileEntity(
                        archiveId = archiveId,
                        fileName = displayName,
                        contentHash = contentHash,
                        importedAt = now + index,
                        status = "IMPORTING"
                    )
                )
                val mapping = SmsSheetImportMapping(
                    sheetName = requireNotNull(inspection.sheetName),
                    bodyColumn = auto.bodyColumn,
                    dateColumn = auto.dateColumn,
                    peerPhoneColumn = auto.peerPhoneColumn,
                    directionColumn = auto.directionColumn,
                    peerNameColumn = auto.peerNameColumn,
                    ownerPhone = ownerPhone,
                    ownerName = "CI six-column",
                    hasHeaderRow = detection.hasHeaderRow,
                    headerRowNumber = detection.headerRowNumber ?: 1L,
                    ownerPhoneRequired = auto.ownerPhoneRequired,
                    receivedTimestampColumn = auto.receivedTimestampColumn,
                    sentTimestampColumn = auto.sentTimestampColumn,
                    sheetEntryPath = inspection.sheetEntryPath
                )
                tasks += SmsArchiveImportTask(
                    taskId = taskIds[index],
                    archiveId = archiveId,
                    fileName = displayName,
                    stagedFilePath = stagedFile.absolutePath,
                    contentHash = contentHash,
                    mappingsJson = Json.encodeToString(listOf(mapping)),
                    sourceFileId = sourceFileId,
                    batchId = batchId,
                    batchIndex = index + 1,
                    batchCount = files.size
                )
            }

            journal.saveBatch(tasks)
            val worker = TestListenableWorkerBuilder<SmsArchiveImportWorker>(
                app,
                inputData = workDataOf(SmsArchiveImportWorker.KEY_BATCH_ID to batchId)
            ).build()
            // API 35 / 16 KB diagnostics keep ART JIT disabled and showed steady progress:
            // the 5,004-row workbook reached row 2,204 after 10 minutes, with no worker hang.
            // Allow 30 minutes for this full 5,630-row SQLCipher test, still below the CI step's 35-minute limit.
            val result = withTimeout(1_800_000L) { worker.doWork() }

            assertTrue("The production worker must complete both six-column workbooks.",
                result is ListenableWorker.Result.Success)
            val completed = requireNotNull(SmsArchiveImportTaskJournal(context).getBatchManifest(batchId))
            assertTrue(completed.isComplete)
            assertEquals(2, completed.importedFiles)
            assertEquals(0, completed.skippedFiles)
            assertEquals(5_630L, completed.totalRows)
            assertEquals(5_630L, completed.importedRows)
            assertEquals(0L, completed.invalidRows)
            assertEquals(0L, completed.duplicateRows)

            val sourceFiles = dao.observeFiles(archiveId).first()
            assertEquals(2, sourceFiles.size)
            assertTrue(sourceFiles.all { it.status == "COMPLETED" })
            assertEquals(626L, dao.countMessagesForSourceFile(tasks[0].sourceFileId!!))
            assertEquals(5_004L, dao.countMessagesForSourceFile(tasks[1].sourceFileId!!))
            assertEquals(5_630L, sourceFiles.sumOf { it.importedRows })
        } finally {
            journal.deleteBatch(batchId)
            files.forEach { it.first.delete() }
            dao.deleteArchive(archiveId)
        }
    }

}
