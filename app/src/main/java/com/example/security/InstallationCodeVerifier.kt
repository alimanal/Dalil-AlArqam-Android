package com.example.security

import android.util.Base64
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

sealed class OwnerInstallationActivationResult {
    data class Activated(val recoveryKey: String?) : OwnerInstallationActivationResult()
    data object InvalidCode : OwnerInstallationActivationResult()
    data class Failed(val message: String) : OwnerInstallationActivationResult()
}

/**
 * Verifies one-time installation access codes without embedding their clear text in the APK.
 * The derived values are salted PBKDF2 verifiers; the entered PIN is never persisted.
 */
object InstallationCodeVerifier {
    private const val ITERATIONS = 250_000
    private const val KEY_BITS = 256

    private val ownerSalt = Base64.decode("yvJxvk2Wlajr4ZTbIW3dhQ==", Base64.NO_WRAP)
    private val ownerVerifier = Base64.decode("p6t1zRi0niorOv3XkJLaSe2CWhpXy2CyiKc8jIjU+XA=", Base64.NO_WRAP)
    private val standardSalt = Base64.decode("zZguZUy7QJ5/G6n3BrvPEw==", Base64.NO_WRAP)
    private val standardVerifier = Base64.decode("TEqNc8qUD2q6ZCa5Os2mpoW49eTFeNRcM6JS/6dfcwo=", Base64.NO_WRAP)

    fun matchesOwner(input: String): Boolean = matches(input, ownerSalt, ownerVerifier)
    fun matchesStandard(input: String): Boolean = matches(input, standardSalt, standardVerifier)

    fun normalizeDigits(input: String): String = buildString(input.length) {
        input.forEach { ch ->
            val ascii = when (ch) {
                in '0'..'9' -> ch
                in '\u0660'..'\u0669' -> ('0'.code + (ch.code - '\u0660'.code)).toChar()
                in '\u06f0'..'\u06f9' -> ('0'.code + (ch.code - '\u06f0'.code)).toChar()
                else -> null
            }
            if (ascii != null) append(ascii)
        }
    }

    private fun matches(input: String, salt: ByteArray, expected: ByteArray): Boolean {
        val normalized = normalizeDigits(input)
        if (normalized.length != 4) return false
        val spec = PBEKeySpec(normalized.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            val candidate = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            MessageDigest.isEqual(candidate, expected)
        } finally {
            spec.clearPassword()
        }
    }
}
