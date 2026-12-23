package com.example.domain.sms

import java.io.IOException

/** Explicitly identifies permanent source-read failures that are safe to skip within a batch. */
internal object SmsArchiveImportFailurePolicy {
    fun isPermanentReadFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        repeat(8) {
            val cause = current ?: return false
            if (cause is IOException || cause.javaClass.simpleName in setOf(
                    "EncryptedDocumentException",
                    "InvalidFormatException",
                    "NotOfficeXmlFileException"
                )
            ) return true
            current = cause.cause
        }
        return false
    }
}
