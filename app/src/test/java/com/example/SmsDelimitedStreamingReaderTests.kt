package com.example

import com.example.domain.sms.SmsStreamingReaderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmsDelimitedStreamingReaderTests {
    @Test
    fun excelAndDelimitedExtensionsAreEligibleForSmsInspection() {
        listOf("messages.xlsx", "messages.xls", "messages.xlsm", "messages.csv", "messages.tsv").forEach { name ->
            assertTrue("$name should be eligible for SMS inspection", SmsStreamingReaderFactory.isSupportedExtension(name))
        }
        listOf("messages.txt", "messages.xml", "messages.json", "messages.zip", "messages")
            .forEach { name ->
                assertFalse("$name must be disabled for SMS import", SmsStreamingReaderFactory.isSupportedExtension(name))
            }
    }

    @Test
    fun factoryOpensCsvAndTsvButRejectsExtensionlessFiles() {
        listOf(".csv", ".tsv").forEach { extension ->
            val file = File.createTempFile("sms-delimited", extension)
            try {
                file.writeText("Sends,Receives,DateSend,DateReceive,Messages\n771234567,712345678,2022-04-03,2022-04-03,مرحبا")
                val reader = SmsStreamingReaderFactory.open(file, file.parentFile!!)
                assertNotNull("Delimited file $extension should have a streaming reader", reader)
                reader.close()
            } finally {
                file.delete()
            }
        }
        val extensionless = File.createTempFile("sms-extensionless", "")
        try {
            extensionless.writeText("Sends,Receives,DateSend,DateReceive,Messages")
            val failure = runCatching {
                SmsStreamingReaderFactory.open(extensionless, extensionless.parentFile!!)
            }.exceptionOrNull()
            assertTrue("Extensionless files must be rejected", failure is IllegalArgumentException)
        } finally {
            extensionless.delete()
        }
    }
}
