package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores backup credentials in an app-private AES-GCM envelope. WorkManager receives
 * only an opaque random ID; the PIN and recovery key never enter its input/output Data.
 */
class BackupExportSecretStore(context: Context) {
    data class Credentials(
        val ownerPin: String,
        val recoveryKey: String,
        val backupRecoveryCode: String
    )

    private val root = File(context.noBackupFilesDir, "backup-export-secrets")

    fun store(ownerPin: String, recoveryKey: String, backupRecoveryCode: String): String {
        require(ownerPin.length >= 4 && ownerPin.all(Char::isDigit)) { "رمز المالك غير صالح" }
        require(recoveryKey.isNotBlank()) { "مفتاح الاسترداد فارغ" }
        require(backupRecoveryCode.length >= BackupRecoveryCode.MIN_LENGTH) { "رمز استعادة النسخة غير صالح" }
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء مخزن بيانات النسخ الاحتياطي" }

        val id = UUID.randomUUID().toString()
        val pinBytes = ownerPin.toByteArray(Charsets.UTF_8)
        val recoveryBytes = recoveryKey.toByteArray(Charsets.UTF_8)
        val backupRecoveryBytes = backupRecoveryCode.toByteArray(Charsets.UTF_8)
        val plain = ByteArrayOutputStream()
        try {
            DataOutputStream(plain).use { output ->
                output.writeInt(pinBytes.size)
                output.write(pinBytes)
                output.writeInt(recoveryBytes.size)
                output.write(recoveryBytes)
                output.writeInt(backupRecoveryBytes.size)
                output.write(backupRecoveryBytes)
            }
            val plainBytes = plain.toByteArray()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(id.toByteArray(Charsets.US_ASCII))
            val encrypted = try {
                cipher.doFinal(plainBytes)
            } finally {
                plainBytes.fill(0)
                pinBytes.fill(0)
                recoveryBytes.fill(0)
                backupRecoveryBytes.fill(0)
            }

            val temporary = File(root, "$id.part")
            val destination = File(root, "$id.bin")
            try {
                FileOutputStream(temporary).use { output ->
                    output.write(byteArrayOf(cipher.iv.size.toByte()))
                    output.write(cipher.iv)
                    output.write(encrypted)
                    output.fd.sync()
                }
                check(temporary.renameTo(destination)) { "تعذر حفظ بيانات النسخ الاحتياطي المشفرة" }
                return id
            } catch (error: Throwable) {
                temporary.delete()
                destination.delete()
                throw error
            }
        } finally {
            pinBytes.fill(0)
            recoveryBytes.fill(0)
            backupRecoveryBytes.fill(0)
        }
    }

    fun read(id: String): Credentials {
        require(isValidId(id)) { "معرّف بيانات النسخ الاحتياطي غير صالح" }
        val file = File(root, "$id.bin")
        require(file.isFile && file.length() in MIN_ENVELOPE_BYTES..MAX_ENVELOPE_BYTES) {
            "بيانات اعتماد النسخ الاحتياطي المشفرة غير موجودة أو تالفة"
        }
        DataInputStream(FileInputStream(file)).use { input ->
            val ivLength = input.readUnsignedByte()
            require(ivLength == GCM_IV_BYTES) { "ترويسة بيانات النسخ الاحتياطي تالفة" }
            val iv = ByteArray(ivLength)
            input.readFully(iv)
            val encrypted = input.readBytes()
            require(encrypted.size >= GCM_TAG_BYTES) { "ملف بيانات النسخ الاحتياطي غير مكتمل" }

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(id.toByteArray(Charsets.US_ASCII))
            val plain = cipher.doFinal(encrypted)
            try {
                DataInputStream(ByteArrayInputStream(plain)).use { decoded ->
                    val pinLength = decoded.readInt()
                    require(pinLength in 4..MAX_CREDENTIAL_BYTES) { "حجم رمز المالك غير صالح" }
                    val pinBytes = ByteArray(pinLength)
                    decoded.readFully(pinBytes)
                    val recoveryLength = decoded.readInt()
                    require(recoveryLength in 1..MAX_CREDENTIAL_BYTES) { "حجم مفتاح الاسترداد غير صالح" }
                    val recoveryBytes = ByteArray(recoveryLength)
                    decoded.readFully(recoveryBytes)
                    // Compatibility: a queued V7 export may still have only the first two fields.
                    val backupRecoveryBytes = if (decoded.available() > 0) {
                        val length = decoded.readInt()
                        require(length in BackupRecoveryCode.MIN_LENGTH..MAX_CREDENTIAL_BYTES) {
                            "حجم رمز استعادة النسخة غير صالح"
                        }
                        ByteArray(length).also(decoded::readFully)
                    } else {
                        ByteArray(0)
                    }
                    require(decoded.available() == 0) { "بيانات اعتماد النسخ الاحتياطي تحتوي بيانات زائدة" }
                    return try {
                        Credentials(
                            ownerPin = String(pinBytes, Charsets.UTF_8),
                            recoveryKey = String(recoveryBytes, Charsets.UTF_8),
                            backupRecoveryCode = String(backupRecoveryBytes, Charsets.UTF_8)
                        )
                    } finally {
                        pinBytes.fill(0)
                        recoveryBytes.fill(0)
                        backupRecoveryBytes.fill(0)
                    }
                }
            } finally {
                plain.fill(0)
            }
        }
    }

    fun delete(id: String?) {
        if (id.isNullOrBlank() || !isValidId(id)) return
        File(root, "$id.bin").delete()
        File(root, "$id.part").delete()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun isValidId(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "daleel.backup.export.credentials.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        private const val MAX_CREDENTIAL_BYTES = 1024
        private const val MIN_ENVELOPE_BYTES = 1L + GCM_IV_BYTES + GCM_TAG_BYTES
        private const val MAX_ENVELOPE_BYTES = 4096L
    }
}
