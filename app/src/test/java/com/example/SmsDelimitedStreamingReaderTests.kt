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
        listOf("messages.csv", "messages.tsv", "messages.txt", "messages.xml", "messages.json", "messages.zip", "messages")
            .forEach { name ->
                assertFalse("$name must be rejected for SMS import", SmsStreamingReaderFactory.isSupportedExtension(name))
            }
    }

    @Test
    fun factoryRejectsCsvAndTsvBeforeCheckingFileExistenceOrReadingBytes() {
        listOf("not-created.csv", "not-created.tsv").forEach { name ->
            val nonexistent = File(System.getProperty("java.io.tmpdir"), name)
            val failure = runCatching {
                SmsStreamingReaderFactory.open(nonexistent, nonexistent.parentFile!!)
            }.exceptionOrNull()
            assertTrue("$name must be rejected at the extension boundary", failure is IllegalArgumentException)
        }
    }
}