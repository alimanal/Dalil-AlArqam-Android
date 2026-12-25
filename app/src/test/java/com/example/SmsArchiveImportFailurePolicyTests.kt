package com.example

import com.example.domain.sms.SmsArchiveImportFailurePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.zip.ZipException

class SmsArchiveImportFailurePolicyTests {
    @Test
    fun corruptZipIsPermanentButGenericIoFailureRemainsRetryable() {
        assertTrue(SmsArchiveImportFailurePolicy.isPermanentReadFailure(ZipException("invalid ZIP signature")))
        assertFalse(SmsArchiveImportFailurePolicy.isPermanentReadFailure(IOException("temporary SAF read failure")))
    }

    @Test
    fun explicitWorkbookFormatFailuresArePermanent() {
        assertTrue(
            SmsArchiveImportFailurePolicy.isPermanentReadFailure(
                com.example.domain.sms.SmsArchivePermanentReadException("malformed workbook")
            )
        )
    }

    @Test
    fun mappingValidationErrorsAreNotClassifiedAsCorruptSourceFiles() {
        assertFalse(SmsArchiveImportFailurePolicy.isPermanentReadFailure(IllegalArgumentException("missing sheet mapping")))
    }

    @Test
    fun operationalDatabaseErrorsAreNotClassifiedAsSkippableSourceReadErrors() {
        assertFalse(SmsArchiveImportFailurePolicy.isPermanentReadFailure(IllegalStateException("database transaction failed")))
    }

    @Test
    fun wrappedSourceReadErrorsRemainClassifiedAsSkippable() {
        val wrapped = IllegalStateException("workbook processing failed", ZipException("invalid xlsx"))
        assertTrue(SmsArchiveImportFailurePolicy.isPermanentReadFailure(wrapped))
    }
}
