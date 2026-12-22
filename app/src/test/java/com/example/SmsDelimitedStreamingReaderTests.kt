package com.example

import com.example.domain.sms.SmsStreamingReaderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsDelimitedStreamingReaderTests {
    @Test
    fun onlyExcelExtensionsAreEligibleForSmsImport() {
        listOf("messages.xlsx", "messages.xls", "messages.xlsm").forEach { name ->
            assertTrue("$name should be eligible for Excel inspection", SmsStreamingReaderFactory.isSupportedExtension(name))
        }
        listOf("messages.csv", "messages.tsv", "messages.txt", "messages.xml", "messages.json", "messages.zip", "messages")
            .forEach { name ->
                assertFalse("$name must be disabled for SMS import", SmsStreamingReaderFactory.isSupportedExtension(name))
            }
    }

    @Test
    fun factoryRejectsDelimitedAndExtensionlessFilesEvenWithSmsHeaders() {
        listOf(".csv", ".tsv", "").forEach { extension ->
            val file = java.io.File.createTempFile("sms-disabled", extension)
            try {
                file.writeText("Sends,Receives,DateSend,DateReceive,Messages\n771234567,712345678,2022-04-03,2022-04-03,مرحبا")
                val failure = runCatching {
                    SmsStreamingReaderFactory.open(file, file.parentFile!!)
                }.exceptionOrNull()
                assertTrue("extension '$extension' must be rejected", failure is IllegalArgumentException)
            } finally {
                file.delete()
            }
        }
    }
}
