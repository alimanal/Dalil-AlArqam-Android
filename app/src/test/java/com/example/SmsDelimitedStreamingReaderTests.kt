package com.example

import com.example.domain.sms.SmsStreamingReaderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmsDelimitedStreamingReaderTests {
    @Test
    fun onlyExcelExtensionsAreEligibleForSmsInspection() {
        listOf("messages.xlsx", "messages.xls", "messages.xlsm").forEach { name ->
            assertTrue("$name should be eligible for SMS inspection", SmsStreamingReaderFactory.isSupportedExtension(name))
        }
        listOf("messages.txt", "messages.xml", "messages.json", "messages.zip", "messages.csv", "messages.tsv", "messages")
            .forEach { name ->
                assertFalse("$name must be disabled for SMS import", SmsStreamingReaderFactory.isSupportedExtension(name))
            }
    }

    @Test
    fun factoryRejectsCsvAndTsvFiles() {
        listOf(".csv", ".tsv").forEach { extension ->
            val file = File.createTempFile("sms-delimited", extension)
            try {
                file.writeText("Sends,Receives,DateSend,DateReceive,Messages")
                val failure = runCatching {
                    SmsStreamingReaderFactory.open(file, file.parentFile!!)
                }.exceptionOrNull()
                assertTrue("Delimited file $extension must be rejected", failure is IllegalArgumentException)
            } finally {
                file.delete()
            }
        }
    }
}
