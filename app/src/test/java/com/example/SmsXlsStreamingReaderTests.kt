package com.example

import com.example.domain.sms.SmsStreamingReaderFactory
import com.example.domain.sms.SmsArchivePrecheck
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsXlsStreamingReader
import com.example.domain.sms.SmsXlsDeadlineInputStream
import com.example.domain.sms.SmsXlsPreviewDeadlineExceededException
import jxl.Workbook
import jxl.write.Label
import kotlinx.coroutines.runBlocking
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import android.os.SystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.util.concurrent.TimeUnit
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsXlsStreamingReaderTests {

    @Test
    fun previewStopsAtPhysicalRowTwoHundredForTenThousandRowXlsUnderTwoHundredMs() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xls-event-preview").toFile()
        val warmup = File(directory, "warmup.xls")
        val fileName = "SMS_٠١-فبراير-٢٠٢٤-٠٧-٥١.xls"
        val file = File(directory, fileName)
        try {
            writeWorkbook(warmup, rowCount = 3)
            // Warm class loading and BIFF formatter initialization outside the measured open().
            SmsStreamingReaderFactory.open(warmup, directory, previewMode = true).use { reader ->
                val sheet = reader.sheets().single()
                assertTrue(reader.readSampleRows(sheet, 5).isNotEmpty())
            }

            writeWorkbook(file, rowCount = 10_000)
            val startedNanos = System.nanoTime()
            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            val openElapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
            try {
                assertTrue(
                    "Binary XLS preview must finish below 200 ms; actual ${openElapsedMs}ms.",
                    openElapsedMs < 200L
                )
                val eventReader = reader as SmsXlsStreamingReader
                assertEquals(201L, eventReader.abortedAtPhysicalRowNumberForTest)
                assertEquals(200L, eventReader.maxProcessedPhysicalRowNumberForTest)
                assertEquals(200L, eventReader.previewRowsSnapshot.last().rowNumber)

                val sheet = reader.sheets().single()
                val rows = reader.readSampleRows(sheet, 60)
                assertEquals(6, rows.size)
                assertEquals(6L, rows.last().rowNumber)
                assertEquals(
                    listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
                    rows.first().cells
                )
                val inspection = SmsTemplatePeek.inspectWithSnapshot(fileName, file)
                assertEquals(SmsTemplatePeekResult.MATCH, inspection.result)
                assertEquals(6, inspection.sampleRows.size)
                assertEquals("Messages", inspection.sheetName)
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun threeStagedXlsFilesPassAfterNonSeekableProcFdPeekFallsBackUnderOneSecond() {
        val directory = java.nio.file.Files.createTempDirectory("sms-xls-three-preview").toFile()
        val files = (1..3).map { File(directory, "sms-$it.xls") }
        try {
            files.forEach { file -> writeFullHssfWorkbook(file, messageRows = 5, styledBlankRows = 0) }
            // Warm POI class loading and OLE2 metadata parsing outside the measured batch.
            assertEquals(SmsTemplatePeekResult.MATCH, SmsTemplatePeek.inspectWithSnapshot(files.first().name, files.first()).result)
            val safStreams = files.map { ByteArrayInputStream(it.readBytes()) }
            val startedNanos = System.nanoTime()
            files.forEachIndexed { index, stagedFile ->
                // This INDETERMINATE SAF peek is the branch stageAndInspect uses when
                // /proc/self/fd is unavailable or cannot provide a seekable XLS handle.
                val stagedInspection = runBlocking {
                    SmsArchivePrecheck.stageIfAccepted(
                        peek = { SmsTemplatePeek.inspect(stagedFile.name, safStreams[index]) },
                        stage = { SmsTemplatePeek.inspectWithSnapshot(stagedFile.name, stagedFile) }
                    )
                }
                assertEquals("Every valid staged XLS must pass the /proc fallback preview: ${stagedFile.name}",
                    SmsTemplatePeekResult.MATCH, stagedInspection?.result)
                assertEquals(6, stagedInspection?.sampleRows?.size)
            }
            val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
            assertTrue("Three staged XLS previews must complete below 1,000ms; actual ${elapsedMs}ms.",
                elapsedMs < 1_000L)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullXlsImportStreamsThirtyMessagesAndSkipsSixtyFiveThousandStyledBlankRowsUnderThreeHundredMs() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xls-full-event").toFile()
        val warmup = File(directory, "warmup-full.xls")
        val file = File(directory, "full-65000-blank.xls")
        try {
            writeFullHssfWorkbook(warmup, messageRows = 3, styledBlankRows = 50)
            SmsStreamingReaderFactory.open(warmup, directory, previewMode = false).use { reader ->
                val sheet = reader.sheets().single()
                reader.forEachRow(sheet) { true }
            }

            writeFullHssfWorkbook(file, messageRows = 30, styledBlankRows = 65_000)
            val startedNanos = System.nanoTime()
            var messageRows = 0
            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = false)
            val deliveredRows = reader.use { opened ->
                val sheet = opened.sheets().single()
                opened.forEachRow(sheet) { row ->
                    if (row.rowNumber > 1L && row.cells.getOrNull(4).orEmpty().startsWith("رسالة اختبار")) {
                        messageRows++
                    }
                    true
                }
            }
            val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L

            assertEquals(31L, deliveredRows)
            assertEquals(30, messageRows)
            assertTrue(
                "Full HSSF import of 30 messages and 65,000 styled blank rows must finish below 300 ms; actual ${elapsedMs}ms.",
                elapsedMs < 300L
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullXlsImportReadsOnlyFirstWorksheetWhenWorkbookContainsMultipleSheets() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xls-first-sheet").toFile()
        val file = File(directory, "multiple-sheets.xls")
        try {
            HSSFWorkbook().use { workbook ->
                val first = workbook.createSheet("First")
                first.createRow(0).createCell(0).setCellValue("first-sheet-message")
                val second = workbook.createSheet("Second")
                second.createRow(0).createCell(0).setCellValue("second-sheet-must-not-import")
                FileOutputStream(file).use(workbook::write)
            }

            SmsStreamingReaderFactory.open(file, directory, previewMode = false).use { reader ->
                val sheets = reader.sheets()
                assertEquals(1, sheets.size)
                assertEquals("First", sheets.single().name)
                val values = mutableListOf<String>()
                reader.forEachRow(sheets.single()) { row ->
                    values += row.cells.firstOrNull().orEmpty()
                    true
                }
                assertEquals(listOf("first-sheet-message"), values)
            }
            SmsStreamingReaderFactory.open(file, directory, previewMode = true).use { previewReader ->
                assertEquals("Preview must retain the same first-sheet-only behavior as Worker.",
                    listOf("First"), previewReader.sheets().map { it.name })
                val previewRows = previewReader.readSampleRows(previewReader.sheets().single(), 5)
                assertEquals("first-sheet-message", previewRows.single().cells.first())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun deadlineInputStreamAbortsSlowPoifsConstructionBeforeFifteenSeconds() {
        val output = ByteArrayOutputStream()
        HSSFWorkbook().use { workbook ->
            val sheet = workbook.createSheet("Messages")
            val headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
            headers.forEachIndexed { column, value ->
                sheet.createRow(0).createCell(column).setCellValue(value)
            }
            for (rowIndex in 1..2_000) {
                val row = sheet.createRow(rowIndex)
                row.createCell(0).setCellValue("712345678")
                row.createCell(1).setCellValue("771234567")
                row.createCell(2).setCellValue("2024-02-01 07:51:00")
                row.createCell(3).setCellValue("2024-02-01 07:52:00")
                row.createCell(4).setCellValue("رسالة بطيئة ".repeat(20))
            }
            workbook.write(output)
        }
        val sourceBytes = output.toByteArray()
        val slowSource = object : ByteArrayInputStream(sourceBytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                // POIFS requests bounded header blocks. Return tiny chunks slowly so its
                // constructor must request another chunk after the shared deadline has elapsed.
                ShadowSystemClock.advanceBy(200L, TimeUnit.MILLISECONDS)
                return super.read(buffer, offset, minOf(length, 16))
            }

            override fun read(): Int {
                ShadowSystemClock.advanceBy(200L, TimeUnit.MILLISECONDS)
                return super.read()
            }
        }
        val deadlineMs = SystemClock.elapsedRealtime() + 150L
        val startedAtMs = SystemClock.elapsedRealtime()
        var deadlineError: SmsXlsPreviewDeadlineExceededException? = null
        try {
            SmsXlsDeadlineInputStream(slowSource, deadlineMs).use { guarded ->
                POIFSFileSystem(guarded).use { }
            }
        } catch (error: SmsXlsPreviewDeadlineExceededException) {
            deadlineError = error
        }
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs

        assertTrue("The artificial slow stream must exceed its deadline.", deadlineError != null)
        assertTrue("POIFS opening must be interrupted within 15 seconds; actual ${elapsedMs}ms.", elapsedMs < 15_000L)
    }

    private fun writeFullHssfWorkbook(file: File, messageRows: Int, styledBlankRows: Int) {
        HSSFWorkbook().use { workbook ->
            val sheet = workbook.createSheet("Messages")
            val headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
            val header = sheet.createRow(0)
            headers.forEachIndexed { column, value -> header.createCell(column).setCellValue(value) }
            for (rowIndex in 1..messageRows) {
                val row = sheet.createRow(rowIndex)
                row.createCell(0).setCellValue("712345678")
                row.createCell(1).setCellValue("771234567")
                row.createCell(2).setCellValue("2024-02-01 07:51:00")
                row.createCell(3).setCellValue("2024-02-01 07:52:00")
                row.createCell(4).setCellValue("رسالة اختبار $rowIndex")
            }
            val styledBlank = workbook.createCellStyle()
            styledBlank.dataFormat = workbook.createDataFormat().getFormat("0.00")
            val firstBlankRow = messageRows + 1
            repeat(styledBlankRows) { offset ->
                sheet.createRow(firstBlankRow + offset).createCell(0).cellStyle = styledBlank
            }
            FileOutputStream(file).use(workbook::write)
        }
    }

    private fun writeWorkbook(file: File, rowCount: Int) {
        val workbook = Workbook.createWorkbook(file)
        try {
            val sheet = workbook.createSheet("Messages", 0)
            val headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
            headers.forEachIndexed { column, value ->
                sheet.addCell(Label(column, 0, value))
            }
            for (row in 1 until rowCount) {
                sheet.addCell(Label(0, row, "712345678"))
                sheet.addCell(Label(1, row, "771234567"))
                sheet.addCell(Label(2, row, "2024-02-01 07:51:00"))
                sheet.addCell(Label(3, row, "2024-02-01 07:52:00"))
                sheet.addCell(Label(4, row, "رسالة اختبار $row"))
            }
            workbook.write()
        } finally {
            workbook.close()
        }
    }
}
