package com.example.security

import android.util.Base64
import java.security.SecureRandom

/**
 * A random, high-entropy recovery secret for one backup file.
 * It is independent of the four-digit standard-user login PIN.
 */
object BackupRecoveryCode {
    const val MIN_LENGTH = 40
    private val random = SecureRandom()

    fun generate(): String {
        val entropy = ByteArray(32).also(random::nextBytes)
        return try {
            Base64.encodeToString(
                entropy,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
        } finally {
            entropy.fill(0)
        }
    }
}
