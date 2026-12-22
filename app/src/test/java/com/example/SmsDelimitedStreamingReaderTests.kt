package com.example

import com.example.domain.sms.SmsStreamingReaderFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmsDelimitedStreamingReaderTests {
    @Test fun streamsSemicolonDelimitedArabicRowsAndQuotedMultilineMessage() = runBlocking {
        val file = File.createTempFile("sms-export", ".csv")
        try {
            file.writeText(listOf(
                "Sends;Receives;DateSend;DateReceive;Messages",
                "771234567;712345678;2022-04-03 10:00;2022-04-03 10:01;\"سطر أول،",
                "سطر ثانٍ\""
            ).joinToString("\n"))
            SmsStreamingReaderFactory.open(file, file.parentFile!!).use { reader ->
                val sheet = reader.sheets().single()
                val rows = mutableListOf<List<String>>()
                reader.forEachRow(sheet) { row -> rows.add(row.cells); true }
                assertEquals(2, rows.size)
                assertEquals("Sends", rows[0][0])
                assertEquals("سطر أول،\nسطر ثانٍ", rows[1][4])
            }
        } finally {
            file.delete()
        }
    }

    @Test fun detectsSemicolonDelimiterAfterBriefMessageTitleRow() = runBlocking {
        val file = File.createTempFile("sms-title-export", ".csv")
        try {
            file.writeText(listOf(
                "Brief Message Export",
                "Sends;Receives;DateSend;DateReceive;Messages",
                "771234567;712345678;2022-04-03 10:00;2022-04-03 10:01;مرحبا"
            ).joinToString("\n"))
            SmsStreamingReaderFactory.open(file, file.parentFile!!).use { reader ->
                val sheet = reader.sheets().single()
                val rows = reader.readSampleRows(sheet, 10)
                assertEquals(listOf("Brief Message Export"), rows[0].cells)
                assertEquals("Sends", rows[1].cells[0])
                assertEquals("Messages", rows[1].cells[4])
                assertEquals("مرحبا", rows[2].cells[4])
            }
        } finally {
            file.delete()
        }
    }

    @Test fun extensionlessSniffRequiresSmsHeaderSignature() {
        val sms = "Sends,Receives,DateSend,DateReceive,Messages".toByteArray()
        val contacts = "SNo,Full Name,Mobile 1".toByteArray()
        assertTrue(SmsStreamingReaderFactory.looksLikeSupportedExtensionlessFile(sms))
        assertTrue(!SmsStreamingReaderFactory.looksLikeSupportedExtensionlessFile(contacts))
    }

    @Test fun factoryRejectsExtensionlessTextWithoutSmsSignature() {
        val file = File.createTempFile("sms-unknown", "")
        try {
            file.writeText("ordinary notes without a recognized spreadsheet or SMS header")
            val failure = runCatching { SmsStreamingReaderFactory.open(file, file.parentFile!!) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        } finally {
            file.delete()
        }
    }

    @Test fun factoryAcceptsExtensionlessCsvWithRecognizedSmsHeader() {
        val file = File.createTempFile("sms-export", "")
        try {
            file.writeText(
                "Sends,Receives,DateSend,DateReceive,Messages\n" +
                    "771234567,712345678,2022-04-03 10:00,2022-04-03 10:01,مرحبا"
            )
            SmsStreamingReaderFactory.open(file, file.parentFile!!).use { reader ->
                assertEquals(1, reader.sheets().size)
            }
        } finally {
            file.delete()
        }
    }

}
