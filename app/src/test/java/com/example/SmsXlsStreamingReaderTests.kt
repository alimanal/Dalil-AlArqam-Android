package com.example

import com.example.domain.sms.SmsStreamingReaderFactory
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsXlsStreamingReader
import jxl.Workbook
import jxl.write.Label
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsXlsStreamingReaderTests {

    @Test
    fun previewStopsAtPhysicalRowSixtyFiveForTenThousandRowXlsUnderTwoHundredMs() = runBlocking {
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
                assertEquals(66L, eventReader.abortedAtPhysicalRowNumberForTest)
                assertEquals(65L, eventReader.maxProcessedPhysicalRowNumberForTest)
                assertEquals(65L, eventReader.previewRowsSnapshot.last().rowNumber)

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
