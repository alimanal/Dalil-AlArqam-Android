package com.example.domain.sms

import java.io.EOFException
import java.util.zip.ZipException
import org.xmlpull.v1.XmlPullParserException

/**
 * Only deterministic workbook-format failures are safe to skip.
 * Generic IOException is deliberately recoverable: SAF/storage I/O can fail transiently.
 */
internal class SmsArchivePermanentReadException(
    message: String,
    cause: Throwable? = null
) : java.io.IOException(message, cause)

internal object SmsArchiveImportFailurePolicy {
    private val permanentFormatFailureTypes = setOf(
        "EncryptedDocumentException",
        "InvalidFormatException",
        "NotOfficeXmlFileException",
        "BiffException",
        "RecordFormatException"
    )

    fun isPermanentReadFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        repeat(8) {
            val cause = current ?: return false
            if (cause is SmsArchivePermanentReadException ||
                cause is EOFException || cause is ZipException || cause is XmlPullParserException ||
                cause.javaClass.simpleName in permanentFormatFailureTypes
            ) return true
            current = cause.cause
        }
        return false
    }
}
