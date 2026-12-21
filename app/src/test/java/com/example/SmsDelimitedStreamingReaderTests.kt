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

    @Test fun extensionlessSniffRequiresSmsHeaderSignature() {
        val sms = "Sends,Receives,DateSend,DateReceive,Messages".toByteArray()
        val contacts = "SNo,Full Name,Mobile 1".toByteArray()
        assertTrue(SmsStreamingReaderFactory.looksLikeSupportedExtensionlessFile(sms))
        assertTrue(!SmsStreamingReaderFactory.looksLikeSupportedExtensionlessFile(contacts))
    }
}
