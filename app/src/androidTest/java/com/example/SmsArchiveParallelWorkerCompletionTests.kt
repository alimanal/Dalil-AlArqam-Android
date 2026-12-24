package com.example

import androidx.lifecycle.Observer
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.domain.sms.SmsArchiveImportTask
import com.example.domain.sms.SmsArchiveImportTaskJournal
import com.example.domain.sms.SmsArchiveImportWorker
import com.example.domain.sms.SmsSheetImportMapping
import com.example.DaleelApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Runs the real CoroutineWorker through WorkManager against the app's SQLCipher Room database.
 * Four valid XLSX files and one corrupt XLSX are scheduled in the same parallel batch.
 */
@RunWith(AndroidJUnit4::class)
class SmsArchiveParallelWorkerCompletionTests {

    private data class ProgressPoint(
        val completedFiles: Long,
        val totalFiles: Long,
        val totalRows: Long,
        val importedRows: Long
    )

    @Test
    fun parallelBatchPublishesMonotonicProgressPersistsEveryMessageAndSucceeds() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as DaleelApplication
        val database = app.container.databaseManager.getDatabase()
        val dao = database.smsArchiveDao()
        val ownerPhone = "+967777123456"
        val validFileCount = 4
        val rowsPerFile = 600
        val expectedRows = validFileCount.toLong() * rowsPerFile
        val batchId = UUID.randomUUID().toString()
        val stageDirectory = File(context.cacheDir, "sms-worker-completion-$batchId")
            .apply { check(mkdirs()) }
        val journal = SmsArchiveImportTaskJournal(context)
        val archiveId = app.container.smsArchives.createArchive(
            name = "SMS parallel WorkManager integration $batchId",
            ownerName = "CI test",
            ownerPhone = ownerPhone
        )
        val mappingJson = Json.encodeToString(
            listOf(
                SmsSheetImportMapping(
                    sheetName = "Messages",
                    senderColumn = 0,
                    receiverColumn = 1,
                    bodyColumn = 4,
                    dateColumn = 2,
                    ownerPhone = ownerPhone,
                    ownerName = "CI test",
                    hasHeaderRow = true,
                    headerRowNumber = 1L
                )
            )
        )

        val tasks = buildList {
            repeat(validFileCount) { fileIndex ->
                val file = File(stageDirectory, "parallel-$fileIndex.xlsx")
                createWorkbook(file, fileIndex, rowsPerFile)
                add(
                    SmsArchiveImportTask(
                        taskId = UUID.randomUUID().toString(),
                        archiveId = archiveId,
                        fileName = file.name,
                        stagedFilePath = file.absolutePath,
                        contentHash = "worker-completion-$batchId-$fileIndex",
                        mappingsJson = mappingJson,
                        batchId = batchId,
                        batchIndex = fileIndex + 1,
                        batchCount = validFileCount + 1
                    )
                )
            }
            val corrupt = File(stageDirectory, "corrupt-source.xlsx").apply {
                writeText("This is not a ZIP or XLSX workbook.")
            }
            add(
                SmsArchiveImportTask(
                    taskId = UUID.randomUUID().toString(),
                    archiveId = archiveId,
                    fileName = corrupt.name,
                    stagedFilePath = corrupt.absolutePath,
                    contentHash = "worker-completion-$batchId-corrupt",
                    mappingsJson = mappingJson,
                    batchId = batchId,
                    batchIndex = validFileCount + 1,
                    batchCount = validFileCount + 1
                )
            )
        }

        var observer: Observer<WorkInfo?>? = null
        var workManager: WorkManager? = null
        var workId: UUID? = null
        val progressPoints = CopyOnWriteArrayList<ProgressPoint>()
        try {
            journal.saveBatch(tasks)

            // Initialize the test WorkManager before retrieving the singleton. The app's
            // production WorkerFactory and real SmsArchiveImportWorker remain in use.
            WorkManagerTestInitHelper.initializeTestWorkManager(
                context,
                Configuration.Builder()
                    .setMinimumLoggingLevel(android.util.Log.WARN)
                    .build()
            )
            workManager = WorkManager.getInstance(context)
            val request = OneTimeWorkRequestBuilder<SmsArchiveImportWorker>()
                .setInputData(
                    androidx.work.workDataOf(SmsArchiveImportWorker.KEY_BATCH_ID to batchId)
                )
                .addTag("sms_parallel_completion_integration")
                .build()
            workId = request.id

            val live = workManager.getWorkInfoByIdLiveData(request.id)
            observer = Observer { info ->
                if (info != null) {
                    val completedFiles = info.progress.getInt(
                        SmsArchiveImportWorker.KEY_BATCH_COMPLETED_FILES,
                        -1
                    )
                    val totalFiles = info.progress.getInt(
                        SmsArchiveImportWorker.KEY_BATCH_COUNT,
                        -1
                    )
                    if (completedFiles >= 0 && totalFiles > 0) {
                        progressPoints += ProgressPoint(
                            completedFiles = completedFiles.toLong(),
                            totalFiles = totalFiles.toLong(),
                            totalRows = info.progress.getLong(
                                SmsArchiveImportWorker.KEY_TOTAL_ROWS,
                                0L
                            ),
                            importedRows = info.progress.getLong(
                                SmsArchiveImportWorker.KEY_IMPORTED_ROWS,
                                0L
                            )
                        )
                    }
                }
            }
            observer?.let { registeredObserver ->
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    live.observeForever(registeredObserver)
                }
            }

            workManager.enqueueUniqueWork(
                "sms-worker-completion-$batchId",
                ExistingWorkPolicy.KEEP,
                request
            ).result.get(15, TimeUnit.SECONDS)

            val finalInfo = withTimeout(180_000L) {
                while (true) {
                    val info = workManager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS)
                    if (info != null && info.state.isFinished) return@withTimeout info
                    delay(100L)
                }
                @Suppress("UNREACHABLE_CODE")
                error("WorkManager polling ended unexpectedly.")
            }

            assertEquals(
                "A corrupt source is isolated; it must not fail or retry the complete batch.",
                WorkInfo.State.SUCCEEDED,
                finalInfo.state
            )
            assertEquals(
                validFileCount,
                finalInfo.outputData.getInt(SmsArchiveImportWorker.KEY_IMPORTED_FILES_COUNT, -1)
            )
            assertEquals(
                1,
                finalInfo.outputData.getInt(SmsArchiveImportWorker.KEY_SKIPPED_FILES_COUNT, -1)
            )
            assertEquals(
                expectedRows,
                finalInfo.outputData.getLong(SmsArchiveImportWorker.KEY_TOTAL_ROWS, -1L)
            )
            assertEquals(
                expectedRows,
                finalInfo.outputData.getLong(SmsArchiveImportWorker.KEY_IMPORTED_ROWS, -1L)
            )
            assertEquals(expectedRows, dao.countArchiveMessages(archiveId))

            val persistedFiles = dao.observeFiles(archiveId).first()
            assertEquals(validFileCount + 1, persistedFiles.size)
            assertEquals(
                validFileCount,
                persistedFiles.count { it.status == "COMPLETED" }
            )
            assertEquals(
                1,
                persistedFiles.count { it.status == "FAILED" }
            )
            persistedFiles.filter { it.status == "COMPLETED" }.forEach { file ->
                assertEquals(rowsPerFile.toLong(), dao.countMessagesForSourceFile(file.id))
                assertEquals(rowsPerFile.toLong(), file.totalRows)
                assertEquals(rowsPerFile.toLong(), file.importedRows)
            }
            val corruptFile = persistedFiles.single { it.fileName == "corrupt-source.xlsx" }
            assertEquals(0L, dao.countMessagesForSourceFile(corruptFile.id))

            assertTrue(
                "The worker must publish progress through WorkManager.",
                progressPoints.isNotEmpty()
            )
            assertTrue(
                "Every progress event must retain the same batch file count.",
                progressPoints.all { it.totalFiles == (validFileCount + 1).toLong() }
            )
            assertTrue(
                "Completed files must never decrease while parallel producers interleave.",
                progressPoints.zipWithNext().all { (previous, next) ->
                    next.completedFiles >= previous.completedFiles
                }
            )
            assertTrue(
                "Total rows must never decrease while progress events are observed.",
                progressPoints.zipWithNext().all { (previous, next) ->
                    next.totalRows >= previous.totalRows
                }
            )
            assertTrue(
                "Imported rows must never decrease while progress events are observed.",
                progressPoints.zipWithNext().all { (previous, next) ->
                    next.importedRows >= previous.importedRows
                }
            )
            assertTrue(progressPoints.all { it.completedFiles <= it.totalFiles })
            assertTrue(progressPoints.all { it.totalRows <= expectedRows })
            assertFalse(finalInfo.outputData.getString(SmsArchiveImportWorker.KEY_ERROR).orEmpty().isNotBlank())
            assertNotNull(journal.getBatchManifest(batchId)?.takeIf { it.isComplete })
        } finally {
            val id = workId
            if (id != null) {
                runCatching { workManager?.getWorkInfoById(id)?.get(5, TimeUnit.SECONDS) }
                    .getOrNull()
                    ?.takeIf { !it.state.isFinished }
                    ?.let { workManager?.cancelWorkById(id)?.result?.get(5, TimeUnit.SECONDS) }
                observer?.let { registeredObserver ->
                    InstrumentationRegistry.getInstrumentation().runOnMainSync {
                        workManager?.getWorkInfoByIdLiveData(id)?.removeObserver(registeredObserver)
                    }
                }
            }
            tasks.forEach { journal.delete(it.taskId) }
            journal.deleteBatch(batchId)
            runCatching { dao.deleteArchive(archiveId) }
            stageDirectory.deleteRecursively()
        }
    }

    private fun createWorkbook(file: File, fileIndex: Int, rowCount: Int) {
        ZipOutputStream(file.outputStream()).use { zip ->
            addEntry(
                zip,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>""".trimIndent()
            )
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1"
                        Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
                        Target="worksheets/sheet1.xml"/>
                    </Relationships>""".trimIndent()
            )
            val rows = StringBuilder()
            rows.append(
                """<row r="1">
                  <c r="A1" t="inlineStr"><is><t>Sender</t></is></c>
                  <c r="B1" t="inlineStr"><is><t>Receiver</t></is></c>
                  <c r="C1" t="inlineStr"><is><t>DateSend</t></is></c>
                  <c r="D1" t="inlineStr"><is><t>DateReceive</t></is></c>
                  <c r="E1" t="inlineStr"><is><t>Messages</t></is></c>
                </row>""".trimIndent()
            )
            for (row in 1..rowCount) {
                val excelRow = row + 1
                val body = "parallel-$fileIndex-message-$row"
                rows.append(
                    """<row r="$excelRow">
                      <c r="A$excelRow" t="inlineStr"><is><t>777123456</t></is></c>
                      <c r="B$excelRow" t="inlineStr"><is><t>712345678</t></is></c>
                      <c r="C$excelRow" t="inlineStr"><is><t>2022-04-03 10:00:00</t></is></c>
                      <c r="D$excelRow" t="inlineStr"><is><t>2022-04-03 10:00:00</t></is></c>
                      <c r="E$excelRow" t="inlineStr"><is><t>$body</t></is></c>
                    </row>""".trimIndent()
                )
            }
            addEntry(
                zip,
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <sheetData>$rows</sheetData>
                    </worksheet>""".trimIndent()
            )
        }
    }

    private fun addEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}
