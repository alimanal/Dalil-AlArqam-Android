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
    fun actualArabicCellebriteTwentyEightColumnWorkbookPersistsAllRowsInSqlCipher() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as DaleelApplication
        val database = app.container.databaseManager.getDatabase()
        database.openHelper.writableDatabase
        val dao = database.smsArchiveDao()
        val ownerPhone = "+967770000001"
        val now = System.currentTimeMillis()
        val archiveId = dao.insertArchive(
            SmsArchiveEntity(
                name = "Cellebrite Arabic 28-column SQLCipher verification",
                ownerName = "صاحب الهاتف",
                ownerPhone = ownerPhone,
                createdAt = now,
                updatedAt = now
            )
        )
        val contentHash = "cellebrite-28-" + UUID.randomUUID().toString()
        val sourceFileId = dao.insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = "cellebrite-arabic-28.xlsx",
                contentHash = contentHash,
                importedAt = now,
                status = "IMPORTING"
            )
        )
        val batchId = "cellebrite-28-batch-" + UUID.randomUUID().toString()
        val taskId = "cellebrite-28-task-" + UUID.randomUUID().toString()
        val stagedFile = File(context.cacheDir, "cellebrite-28-" + UUID.randomUUID().toString() + ".xlsx")
        val journal = SmsArchiveImportTaskJournal(context)

        val headers = listOf(
            "#", "من", "إلى", "نسخة", "نسخة مختفية", "الأولوية", "الاتجاه", "الموضوع",
            "المضمون", "نوع الرسالة", "SMSC", "وصف الجهاز", "المجلد", "الموقع", "المصدر",
            "الختم الزمني-التاريخ", "الختم الزمني-الوقت", "أرسل-التاريخ", "أرسل-الوقت",
            "مقروءة-التاريخ", "مقروءة-الوقت", "محذوف", "التسمية", "ملاحظة علامة",
            "معلومات الملف المصدر", "رسالة بنجمة", "مصور", "مشفر يدويًا"
        )
        fun dataRow(
            from: String,
            to: String,
            direction: String,
            body: String,
            timestampDate: String = "",
            timestampTime: String = "",
            sentDate: String = "",
            sentTime: String = "",
            receivedDate: String = "",
            receivedTime: String = "",
            numericCells: Set<Int> = emptySet()
        ): Pair<List<String>, Set<Int>> {
            val cells = MutableList(28) { "" }
            cells[1] = from
            cells[2] = to
            cells[6] = direction
            cells[8] = body
            cells[9] = "SMS"
            cells[15] = timestampDate
            cells[16] = timestampTime
            cells[17] = sentDate
            cells[18] = sentTime
            cells[19] = receivedDate
            cells[20] = receivedTime
            return cells to numericCells
        }

        val rows = listOf(
            headers to emptySet(),
            dataRow(
                "+967771234567 (أحمد)", "", "وارد", "رسالة واردة من رقم مختلط",
                timestampDate = "2020-05-24", timestampTime = "10:30:00 ص",
                receivedDate = "24/05/2020", receivedTime = "10:30:00 ص"
            ),
            dataRow(
                "", "771234568 محمد", "صادر", "رسالة صادرة إلى رقم مختلط",
                sentDate = "2024-05-25", sentTime = "04:15:00 م"
            ),
            dataRow(
                "BankOTP", "", "Incoming", "رمز أمان من معرّف خدمة نصي",
                receivedDate = "45292", receivedTime = "0.5",
                numericCells = setOf(19, 20)
            ),
            dataRow(
                "", "54321", "Outgoing", "رسالة إلى كود قصير",
                sentDate = "45292", sentTime = "0.5",
                numericCells = setOf(17, 18)
            ),
            dataRow(
                "+967771234569 (خالد)", "", "مستلمة", "تاريخ صحيح ووقت تالف",
                receivedDate = "2020-05-24", receivedTime = "وقت غير صالح"
            ),
            dataRow(
                "", "771234570 ناصر", "مرسلة", "تاريخ ISO مع وقت فارغ",
                sentDate = "2024-05-26"
            )
        )

        try {
            fun excelColumnName(zeroBased: Int): String {
                var number = zeroBased + 1
                var name = ""
                while (number > 0) {
                    val remainder = (number - 1) % 26
                    name = ('A'.code + remainder).toChar() + name
                    number = (number - 1) / 26
                }
                return name
            }
            fun escapeXml(value: String): String = value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
            fun cell(reference: String, value: String, numeric: Boolean): String =
                if (numeric) {
                    "<c r=\"$reference\" t=\"n\"><v>$value</v></c>"
                } else {
                    "<c r=\"$reference\" t=\"inlineStr\"><is><t>${escapeXml(value)}</t></is></c>"
                }
            val sheetXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                rows.forEachIndexed { rowIndex, (values, numericCells) ->
                    val rowNumber = rowIndex + 1
                    append("<row r=\"$rowNumber\">")
                    values.forEachIndexed { column, value ->
                        if (value.isNotEmpty()) {
                            val reference = excelColumnName(column) + rowNumber
                            append(cell(reference, value, column in numericCells))
                        }
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }
            ZipOutputStream(stagedFile.outputStream().buffered()).use { zip ->
                fun addEntry(name: String, value: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                addEntry(
                    "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="رسائل" sheetId="1" r:id="rId1"/></sheets></workbook>"""
                )
                addEntry(
                    "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
                )
                addEntry("xl/worksheets/sheet1.xml", sheetXml)
            }

            val inspection = SmsTemplatePeek.inspectWithSnapshot(stagedFile.name, stagedFile)
            assertEquals(
                "The strict preview must recognize the approved 28-column Arabic Cellebrite SMS layout: ${inspection.diagnosticSummary()}",
                SmsTemplatePeekResult.MATCH,
                inspection.result
            )
            val detection = SmsColumnDetector.detect(inspection.sampleRows)
            val detected = detection.mapping
                ?: throw AssertionError("Cellebrite 28-column header did not produce a complete mapping.")
            assertEquals(6, detected.directionColumn)
            assertEquals(15, detected.dateColumn)
            assertEquals(17, detected.sentTimestampColumn)
            assertEquals(18, detected.sentTimeColumn)
            assertEquals(19, detected.receivedTimestampColumn)
            assertEquals(20, detected.receivedTimeColumn)

            val mapping = SmsSheetImportMapping(
                sheetName = inspection.sheetName ?: "رسائل",
                senderColumn = detected.senderColumn,
                receiverColumn = detected.receiverColumn,
                senderNameColumn = detected.senderNameColumn,
                receiverNameColumn = detected.receiverNameColumn,
                bodyColumn = detected.bodyColumn,
                dateColumn = detected.dateColumn,
                timeColumn = detected.timeColumn,
                directionColumn = detected.directionColumn,
                ownerPhone = ownerPhone,
                ownerName = "صاحب الهاتف",
                hasHeaderRow = true,
                headerRowNumber = inspection.sampleRows.firstOrNull()?.rowNumber ?: 1L,
                receivedTimestampColumn = detected.receivedTimestampColumn,
                sentTimestampColumn = detected.sentTimestampColumn,
                receivedTimeColumn = detected.receivedTimeColumn,
                sentTimeColumn = detected.sentTimeColumn,
                ownerPhoneRequired = detected.ownerPhoneRequired,
                sheetEntryPath = inspection.sheetEntryPath
            )
            val mappingsJson = Json.encodeToString(listOf(mapping))
            journal.saveBatch(
                listOf(
                    SmsArchiveImportTask(
                        taskId = taskId,
                        archiveId = archiveId,
                        fileName = "cellebrite-arabic-28.xlsx",
                        stagedFilePath = stagedFile.absolutePath,
                        contentHash = contentHash,
                        mappingsJson = mappingsJson,
                        excludeKnownCarriers = false,
                        excludeAdvertisements = false,
                        excludeMissedCallNotifications = false,
                        sourceFileId = sourceFileId,
                        batchId = batchId,
                        batchIndex = 1,
                        batchCount = 1
                    )
                )
            )

            val worker = TestListenableWorkerBuilder<SmsArchiveImportWorker>(
                app,
                inputData = workDataOf(SmsArchiveImportWorker.KEY_BATCH_ID to batchId)
            ).build()
            val workResult = worker.doWork()
            assertTrue("The real SQLCipher SMS worker must complete.", workResult is ListenableWorker.Result.Success)

            val completed = requireNotNull(SmsArchiveImportTaskJournal(context).getBatchManifest(batchId))
            assertEquals(true, completed.isComplete)
            assertEquals(1, completed.importedFiles)
            assertEquals(6L, completed.totalRows)
            assertEquals(6L, completed.importedRows)
            assertEquals(0L, completed.invalidRows)
            assertEquals(0L, completed.excludedRows)
            assertEquals(2L, completed.reviewRows)
            assertEquals(6L, dao.countMessagesForSourceFile(sourceFileId))

            val reviewCount = database.openHelper.readableDatabase.query(
                "SELECT COUNT(*) FROM sms_messages WHERE sourceFileId = ? AND importDecision = 'REVIEW'",
                arrayOf(sourceFileId.toString())
            ).use { cursor ->
                check(cursor.moveToFirst()) { "SQLCipher did not return the review-row count." }
                cursor.getLong(0)
            }
            assertEquals(2L, reviewCount)

            val archivedFile = dao.observeFiles(archiveId).first().single()
            assertEquals("COMPLETED", archivedFile.status)
            assertEquals(6L, archivedFile.importedRows)
            assertEquals(2L, archivedFile.reviewRows)
            assertEquals("{}", archivedFile.rowReasonCountsJson)
        } finally {
            journal.deleteBatch(batchId)
            stagedFile.delete()
            dao.deleteArchive(archiveId)
        }
    }

    @Test
    fun threeSharedStringXlsxFiles29_626_5004PreviewAndArchiveAllRowsInSqlCipher() = runBlocking {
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
                name = "SQLCipher original-shape XLSX regression",
                ownerName = "CI six-column",
                ownerPhone = ownerPhone,
                createdAt = now,
                updatedAt = now
            )
        )
        val batchId = "shared-string-three-file-batch-" + UUID.randomUUID().toString()
        val taskIds = (1..3).map { "shared-string-task-$it-" + UUID.randomUUID().toString() }
        val files = listOf(
            File(context.cacheDir, "sms-29-${UUID.randomUUID()}.xlsx") to
                Triple("accepted-29.xlsx", 29, "2024-01-31 10:00:00"),
            File(context.cacheDir, "sms-626-${UUID.randomUUID()}.xlsx") to
                Triple("skipped-626.xlsx", 626, "2024-01-31 10:00:00"),
            File(context.cacheDir, "sms-5004-${UUID.randomUUID()}.xlsx") to
                Triple("skipped-5004.xlsx", 5_004, "2024-02-01 07:51:00")
        )
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            fun writeWorkbook(file: File, messageCount: Int, date: String, bodyPrefix: String) {
                val targetUniqueStrings = when (messageCount) {
                    29 -> 81
                    626 -> 1_197
                    5_004 -> 9_017
                    else -> error("Unexpected fixture row count: $messageCount")
                }
                val sharedStrings = ArrayList<String>(targetUniqueStrings)
                val indexes = HashMap<String, Int>(targetUniqueStrings * 2)
                fun shared(value: String): Int = indexes.getOrPut(value) {
                    sharedStrings += value
                    sharedStrings.lastIndex
                }

                val headers = listOf("SNo", "Name", "Phone", "Body", "Date", "Type")
                val headerIndexes = headers.map(::shared)
                val phoneIndex = shared(peerPhone)
                val endpointIndexes = mapOf(
                    "111" to shared("111"),
                    "181" to shared("181"),
                    "5991" to shared("5991"),
                    "287898" to shared("287898"),
                    "bbv@urdoc.us" to shared("bbv@urdoc.us"),
                    "266278" to shared("266278"),
                    "1112" to shared("1112"),
                    "96166" to shared("96166"),
                    "84011" to shared("84011"),
                    "INFO" to shared("INFO"),
                    "5555" to shared("5555"),
                    "36742" to shared("36742"),
                    "86961" to shared("86961"),
                    "227898" to shared("227898"),
                    "87808" to shared("87808"),
                    "872265" to shared("872265"),
                    "6200" to shared("6200"),
                    "732873" to shared("732873"),
                    "81010" to shared("81010"),
                    "32665" to shared("32665"),
                    "YemenMobile" to shared("YemenMobile"),
                    "WhatsApp" to shared("WhatsApp")
                )
                val dateIndex = shared(date)
                val inboxIndex = shared("inbox")
                val sentIndex = shared("sent")
                val uniqueNameCount = minOf(
                    messageCount,
                    (targetUniqueStrings - messageCount - sharedStrings.size).coerceAtLeast(0)
                )
                val nameIndexes = (1..messageCount).map { row ->
                    shared(if (row <= uniqueNameCount) "Peer $row" else "Peer 1")
                }
                val peerIndexes = (1..messageCount).map { row ->
                    val endpoint = when (messageCount) {
                        626 -> when (row) {
                            in 1..169 -> "111"
                            in 170..193 -> "181"
                            194 -> "5991"
                            195 -> "YemenMobile"
                            196 -> "WhatsApp"
                            else -> null
                        }
                        5_004 -> when (row) {
                            in 1..28 -> "111"
                            in 29..70 -> "287898"
                            in 71..83 -> "bbv@urdoc.us"
                            in 84..92 -> "266278"
                            in 93..96 -> "96166"
                            in 97..99 -> "84011"
                            in 100..101 -> "INFO"
                            in 102..105 -> "1112"
                            in 106..107 -> "5555"
                            in 108..109 -> "36742"
                            in 110..111 -> "86961"
                            in 112..113 -> "227898"
                            114 -> "87808"
                            115 -> "872265"
                            116 -> "6200"
                            117 -> "732873"
                            118 -> "81010"
                            119 -> "32665"
                            else -> null
                        }
                        else -> null
                    }
                    endpoint?.let(endpointIndexes::get) ?: phoneIndex
                }
                val directionIndexes = (1..messageCount).map { row ->
                    val isInbox = when (messageCount) {
                        29 -> row <= 20
                        626 -> when (row) {
                            in 1..169, in 194..196 -> true
                            in 170..193 -> false
                            in 197..382 -> true
                            else -> false
                        }
                        5_004 -> when (row) {
                            in 1..68, in 71..82, in 84..101, in 102..103, in 106..119 -> true
                            in 69..70, 83, in 104..105 -> false
                            in 120..2_490 -> true
                            else -> false
                        }
                        else -> row % 2 == 0
                    }
                    if (isInbox) inboxIndex else sentIndex
                }
                val bodyIndexes = (1..messageCount).map { row ->
                    shared("$bodyPrefix message $row " + "x".repeat(60))
                }
                while (sharedStrings.size < targetUniqueStrings) {
                    shared("unused shared value ${sharedStrings.size}")
                }
                require(sharedStrings.size == targetUniqueStrings) {
                    "Unexpected unique shared-string count: ${sharedStrings.size}."
                }

                fun xml(value: String): String = value
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                    .replace("'", "&apos;")

                val sharedStringsXml = buildString {
                    append(
                        """<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${6 + messageCount * 5}" uniqueCount="${sharedStrings.size}">"""
                    )
                    sharedStrings.forEach { append("<si><t>${xml(it)}</t></si>") }
                    append("</sst>")
                }
                val worksheetXml = buildString {
                    append(
                        """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1"/><sheetData>"""
                    )
                    append("""<row r="1">""")
                    headerIndexes.forEachIndexed { column, index ->
                        append("""<c r="${('A'.code + column).toChar()}1" t="s"><v>$index</v></c>""")
                    }
                    append("</row>")
                    for (row in 1..messageCount) {
                        val physicalRow = row + 1
                        append("""<row r="$physicalRow">""")
                        append("""<c r="A$physicalRow"><v>$row</v></c>""")
                        append("""<c r="B$physicalRow" t="s"><v>${nameIndexes[row - 1]}</v></c>""")
                        append("""<c r="C$physicalRow" t="s"><v>${peerIndexes[row - 1]}</v></c>""")
                        append("""<c r="D$physicalRow" t="s"><v>${bodyIndexes[row - 1]}</v></c>""")
                        append("""<c r="E$physicalRow" t="s"><v>$dateIndex</v></c>""")
                        append("""<c r="F$physicalRow" t="s"><v>${directionIndexes[row - 1]}</v></c>""")
                        append("</row>")
                    }
                    append("</sheetData></worksheet>")
                }

                ZipOutputStream(file.outputStream().buffered()).use { zip ->
                    fun addEntry(name: String, value: String) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(value.toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                    addEntry(
                        "_rels/.rels",
                        """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
                    )
                    addEntry(
                        "[Content_Types].xml",
                        """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>"""
                    )
                    addEntry("docProps/app.xml", """<?xml version="1.0" encoding="UTF-8"?><Properties/>""")
                    addEntry("docProps/core.xml", """<?xml version="1.0" encoding="UTF-8"?><coreProperties/>""")
                    // Match the supplied exports: the large SST precedes workbook metadata.
                    addEntry("xl/sharedStrings.xml", sharedStringsXml)
                    addEntry(
                        "xl/styles.xml",
                        """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"/>"""
                    )
                    addEntry(
                        "xl/workbook.xml",
                        """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="SMS Backup" sheetId="1" r:id="rId3"/></sheets></workbook>"""
                    )
                    addEntry(
                        "xl/_rels/workbook.xml.rels",
                        """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>"""
                    )
                    addEntry("xl/worksheets/sheet1.xml", worksheetXml)
                }
            }

            val tasks = ArrayList<SmsArchiveImportTask>(files.size)
            files.forEachIndexed { index, (stagedFile, details) ->
                val (displayName, messageCount, date) = details
                writeWorkbook(stagedFile, messageCount, date, "six-column-$index")
                assertTrue("The generated XLSX must exist before inspection.", stagedFile.isFile)

                val streamStarted = System.nanoTime()
                val streamInspection = stagedFile.inputStream().use { input ->
                    SmsTemplatePeek.inspectWithSnapshot(displayName, input)
                }
                val streamElapsedMs = (System.nanoTime() - streamStarted) / 1_000_000L
                assertEquals(
                    "The SAF snapshot must match the strict six-column schema: $displayName",
                    SmsTemplatePeekResult.MATCH,
                    streamInspection.result
                )
                assertTrue(
                    "The SAF preview must finish below 500ms for $displayName; actual ${streamElapsedMs}ms.",
                    streamElapsedMs < 500L
                )

                val previewStarted = System.nanoTime()
                val inspection = SmsTemplatePeek.inspectWithSnapshot(displayName, stagedFile)
                val previewElapsedMs = (System.nanoTime() - previewStarted) / 1_000_000L
                assertEquals(
                    "The staged snapshot must match the strict six-column schema: $displayName",
                    SmsTemplatePeekResult.MATCH,
                    inspection.result
                )
                assertTrue(
                    "The staged preview must return a non-empty prefix within 65 physical worksheet rows for $displayName.",
                    inspection.sampleRows.isNotEmpty() &&
                        inspection.sampleRows.size <= 65 &&
                        inspection.sampleRows.last().rowNumber <= 65L
                )
                assertEquals(
                    listOf("SNo", "Name", "Phone", "Body", "Date", "Type"),
                    inspection.sampleRows.first().cells
                )
                val previewBudgetMs = InstrumentationRegistry.getArguments()
                    .getString("smsPreviewBudgetMs")
                    ?.toLongOrNull()
                    ?: 500L
                assertTrue(
                    "The staged preview must finish in under ${previewBudgetMs}ms for $displayName; actual ${previewElapsedMs}ms.",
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

                val contentHash = "shared-six-column-${UUID.randomUUID()}"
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
                    excludeKnownCarriers = false,
                    excludeAdvertisements = false,
                    excludeMissedCallNotifications = false,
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
            // Run the 5,659-row production worker only on the JIT-enabled API 36 AVD.
            // The separate Android 15 / 16 KB interpreter suite covers SQLCipher startup,
            // checkpoint/resume, and smaller worker paths without imposing a multi-minute
            // interpreter-only regression unrelated to production-device execution.
            val result = withTimeout(120_000L) { worker.doWork() }

            assertTrue("The production worker must complete all three six-column workbooks.",
                result is ListenableWorker.Result.Success)
            val completed = requireNotNull(SmsArchiveImportTaskJournal(context).getBatchManifest(batchId))
            assertTrue(completed.isComplete)
            assertEquals(3, completed.importedFiles)
            assertEquals(0, completed.skippedFiles)
            assertEquals(5_659L, completed.totalRows)
            assertEquals(5_659L, completed.importedRows)
            assertEquals(0L, completed.invalidRows)
            assertEquals(315L, completed.reviewRows)
            assertEquals(0L, completed.duplicateRows)

            val sourceFiles = dao.observeFiles(archiveId).first()
            assertEquals(3, sourceFiles.size)
            assertTrue(sourceFiles.all { it.status == "COMPLETED" })
            assertEquals(29L, dao.countMessagesForSourceFile(tasks[0].sourceFileId!!))
            assertEquals(626L, dao.countMessagesForSourceFile(tasks[1].sourceFileId!!))
            assertEquals(5_004L, dao.countMessagesForSourceFile(tasks[2].sourceFileId!!))
            assertEquals(5_659L, sourceFiles.sumOf { it.importedRows })
        } finally {
            journal.deleteBatch(batchId)
            files.forEach { it.first.delete() }
            dao.deleteArchive(archiveId)
        }
    }



    @Test
    fun realShapeMultiSheetSmsBackupOnSecondTabArchivesAllRowsInSqlCipherWithin15Seconds() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as DaleelApplication
        val database = app.container.databaseManager.getDatabase()
        database.openHelper.writableDatabase
        val dao = database.smsArchiveDao()
        val ownerPhone = "+967777000001"
        val now = System.currentTimeMillis()
        val archiveId = dao.insertArchive(
            SmsArchiveEntity(
                name = "SQLCipher multi-sheet SMS Backup regression",
                ownerName = "CI multi-sheet",
                ownerPhone = ownerPhone,
                createdAt = now,
                updatedAt = now
            )
        )
        val batchId = "multi-sheet-sms-backup-" + UUID.randomUUID().toString()
        val taskId = "multi-sheet-sms-backup-task-" + UUID.randomUUID().toString()
        val stagedFile = File(context.cacheDir, "sms-backup-multisheet-${UUID.randomUUID()}.xlsx")
        val journal = SmsArchiveImportTaskJournal(context)
        try {
            fun xml(value: String): String = value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;")

            val sharedStrings = ArrayList<String>()
            val sharedIndexes = HashMap<String, Int>()
            fun shared(value: String): Int = sharedIndexes.getOrPut(value) {
                sharedStrings += value
                sharedStrings.lastIndex
            }

            val headers = listOf("SNo", "Name", "Phone", "Body", "Date", "Type")
            val headerIndexes = headers.map(::shared)
            val peerIndex = shared("+967771687367")
            val dateIndex = shared("السبت ١٤/٠٣/٢٠٢٠ at ٠٥:٠٣:٥٧ م")
            val nameIndexes = (1..36).map { row -> shared("جهة اتصال $row") }
            val bodyIndexes = (1..36).map { row -> shared("رسالة اختبار SQLCipher رقم $row") }
            val directionIndexes = (1..36).map { row -> shared(if (row % 2 == 0) "inbox" else "sent") }

            val sharedStringsXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" uniqueCount="${sharedStrings.size}">""")
                sharedStrings.forEach { value ->
                    append("<si><t xml:space=\"preserve\">${xml(value)}</t></si>")
                }
                append("</sst>")
            }
            val emptyWorksheet = """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1"/><sheetData/></worksheet>"""
            val messageWorksheet = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1"/><sheetData>""")
                append("""<row r="1">""")
                headerIndexes.forEachIndexed { column, index ->
                    append("""<c r="${('A'.code + column).toChar()}1" t="s"><v>$index</v></c>""")
                }
                append("</row>")
                for (row in 1..36) {
                    val physicalRow = row + 1
                    append("""<row r="$physicalRow">""")
                    append("""<c r="A$physicalRow"><v>$row</v></c>""")
                    append("""<c r="B$physicalRow" t="s"><v>${nameIndexes[row - 1]}</v></c>""")
                    append("""<c r="C$physicalRow" t="s"><v>$peerIndex</v></c>""")
                    append("""<c r="D$physicalRow" t="s"><v>${bodyIndexes[row - 1]}</v></c>""")
                    append("""<c r="E$physicalRow" t="s"><v>$dateIndex</v></c>""")
                    append("""<c r="F$physicalRow" t="s"><v>${directionIndexes[row - 1]}</v></c>""")
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }

            ZipOutputStream(stagedFile.outputStream().buffered()).use { zip ->
                fun addEntry(name: String, value: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                addEntry(
                    "[Content_Types].xml",
                    """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>"""
                )
                addEntry(
                    "_rels/.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
                )
                // Match the real export: workbook relationships are stored before workbook.xml.
                addEntry(
                    "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/></Relationships>"""
                )
                addEntry("xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/><sheet name="SMS Backup" sheetId="2" r:id="rId2"/></sheets></workbook>"""
                )
                addEntry("xl/sharedStrings.xml", sharedStringsXml)
                addEntry("xl/worksheets/sheet1.xml", emptyWorksheet)
                addEntry("xl/worksheets/sheet2.xml", messageWorksheet)
            }

            // SAF cannot choose a worksheet until workbook relationships are known; stage it.
            val streamInspection = stagedFile.inputStream().use { input ->
                SmsTemplatePeek.inspectWithSnapshot(stagedFile.name, input)
            }
            assertEquals(SmsTemplatePeekResult.INDETERMINATE, streamInspection.result)

            // The seekable inspector must pick the only valid SMS tab, not the blank first tab.
            val inspection = SmsTemplatePeek.inspectWithSnapshot(stagedFile.name, stagedFile)
            assertEquals(SmsTemplatePeekResult.MATCH, inspection.result)
            assertEquals("SMS Backup", inspection.sheetName)
            assertEquals("xl/worksheets/sheet2.xml", inspection.sheetEntryPath)
            val detection = SmsColumnDetector.detect(inspection.sampleRows)
            val detectedMapping = requireNotNull(detection.mapping)
            assertEquals(2, detectedMapping.peerPhoneColumn)
            assertEquals(3, detectedMapping.bodyColumn)
            assertEquals(4, detectedMapping.dateColumn)
            assertEquals(5, detectedMapping.directionColumn)

            val contentHash = "multi-sheet-sms-backup-${UUID.randomUUID()}"
            val sourceFileId = dao.insertArchiveFile(
                SmsArchiveFileEntity(
                    archiveId = archiveId,
                    fileName = stagedFile.name,
                    contentHash = contentHash,
                    importedAt = now,
                    status = "IMPORTING"
                )
            )
            val mapping = SmsSheetImportMapping(
                sheetName = requireNotNull(inspection.sheetName),
                bodyColumn = detectedMapping.bodyColumn,
                dateColumn = detectedMapping.dateColumn,
                peerPhoneColumn = detectedMapping.peerPhoneColumn,
                directionColumn = detectedMapping.directionColumn,
                peerNameColumn = detectedMapping.peerNameColumn,
                ownerPhone = ownerPhone,
                ownerName = "CI multi-sheet",
                hasHeaderRow = detection.hasHeaderRow,
                headerRowNumber = detection.headerRowNumber ?: 1L,
                ownerPhoneRequired = detectedMapping.ownerPhoneRequired,
                receivedTimestampColumn = detectedMapping.receivedTimestampColumn,
                sentTimestampColumn = detectedMapping.sentTimestampColumn,
                sheetEntryPath = inspection.sheetEntryPath
            )
            journal.saveBatch(
                listOf(
                    SmsArchiveImportTask(
                        taskId = taskId,
                        archiveId = archiveId,
                        fileName = stagedFile.name,
                        stagedFilePath = stagedFile.absolutePath,
                        contentHash = contentHash,
                        mappingsJson = Json.encodeToString(listOf(mapping)),
                        excludeKnownCarriers = false,
                        excludeAdvertisements = false,
                        excludeMissedCallNotifications = false,
                        sourceFileId = sourceFileId,
                        batchId = batchId,
                        batchIndex = 1,
                        batchCount = 1
                    )
                )
            )

            val worker = TestListenableWorkerBuilder<SmsArchiveImportWorker>(
                app,
                inputData = workDataOf(SmsArchiveImportWorker.KEY_BATCH_ID to batchId)
            ).build()
            val result = withTimeout(15_000L) { worker.doWork() }
            assertTrue(
                "The production SQLCipher Worker must archive the second worksheet inside 15 seconds.",
                result is ListenableWorker.Result.Success
            )

            val completed = requireNotNull(SmsArchiveImportTaskJournal(context).getBatchManifest(batchId))
            assertTrue(completed.isComplete)
            assertEquals(1, completed.importedFiles)
            assertEquals(0, completed.skippedFiles)
            assertEquals(36L, completed.totalRows)
            assertEquals(36L, completed.importedRows)
            assertEquals(0L, completed.invalidRows)
            assertEquals(0L, completed.duplicateRows)
            assertEquals(36L, dao.countMessagesForSourceFile(sourceFileId))
            val completedSource = dao.observeFiles(archiveId).first().single()
            assertEquals("COMPLETED", completedSource.status)
            assertEquals(36L, completedSource.importedRows)
        } finally {
            journal.deleteBatch(batchId)
            stagedFile.delete()
            dao.deleteArchive(archiveId)
        }
    }

}
