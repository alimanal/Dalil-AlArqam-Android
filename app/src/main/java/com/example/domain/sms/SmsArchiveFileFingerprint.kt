package com.example.domain.sms

import java.io.File
import java.security.MessageDigest

/** Content identity for imported source workbooks; the display name and URI are never identity. */
object SmsArchiveFileFingerprint {
    fun sha256(file: File): String {
        require(file.isFile) { "ملف المصدر غير موجود لحساب بصمته." }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }
}
