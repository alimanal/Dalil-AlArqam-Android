package com.example

import com.example.domain.sms.SmsArchiveFileFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class SmsArchiveFileFingerprintTests {
    @Test
    fun identicalBytesHaveSameHashRegardlessOfSourceFilename() {
        val directory = createTempDir(prefix = "sms-fingerprint-")
        try {
            val originalName = File(directory, "Messages.xlsx")
            val renamedCopy = File(directory, "SMS_Export.xlsx")
            originalName.writeBytes("same workbook bytes".toByteArray())
            renamedCopy.writeBytes(originalName.readBytes())

            assertEquals(
                SmsArchiveFileFingerprint.sha256(originalName),
                SmsArchiveFileFingerprint.sha256(renamedCopy)
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun sameFilenameWithDifferentBytesHasDifferentContentHash() {
        val firstDirectory = createTempDir(prefix = "sms-fingerprint-a-")
        val secondDirectory = createTempDir(prefix = "sms-fingerprint-b-")
        try {
            val first = File(firstDirectory, "Messages.xlsx")
            val second = File(secondDirectory, "Messages.xlsx")
            first.writeBytes("SMS export A".toByteArray())
            second.writeBytes("SMS export B".toByteArray())

            assertNotEquals(
                SmsArchiveFileFingerprint.sha256(first),
                SmsArchiveFileFingerprint.sha256(second)
            )
        } finally {
            firstDirectory.deleteRecursively()
            secondDirectory.deleteRecursively()
        }
    }
}
