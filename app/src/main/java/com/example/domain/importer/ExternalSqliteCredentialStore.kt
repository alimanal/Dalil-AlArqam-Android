package com.example.domain.importer

import android.content.Context
import android.system.Os
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Optional durable credentials for external SQLCipher sources.
 *
 * The credential is encrypted with an Android Keystore AES-GCM key, bound to the
 * numeric source ID as authenticated data, and stored outside backups. No plaintext
 * passphrase is written to Room, WorkManager input, preferences, or disk.
 */
internal class ExternalSqliteCredentialStore(context: Context) {
    private val root = File(context.noBackupFilesDir, "external-sqlite-credentials")

    fun store(sourceId: Long, passphrase: String) {
        require(sourceId > 0L) { "معرّف مصدر قاعدة البيانات غير صالح." }
        require(passphrase.isNotEmpty()) { "كلمة مرور قاعدة البيانات فارغة." }
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء مخزن بيانات اعتماد قواعد SQLite." }

        val aad = sourceId.toString().toByteArray(Charsets.US_ASCII)
        val plain = passphrase.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad)
        val encrypted = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }

        val temporary = File(root, "$sourceId.part")
        val destination = File(root, "$sourceId.bin")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(cipher.iv.size)
                output.write(cipher.iv)
                output.write(encrypted)
                output.fd.sync()
            }
            // POSIX rename replaces an existing destination atomically on the same filesystem.
            Os.rename(temporary.absolutePath, destination.absolutePath)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    fun read(sourceId: Long): String {
        require(sourceId > 0L) { "معرّف مصدر قاعدة البيانات غير صالح." }
        val file = File(root, "$sourceId.bin")
        require(file.isFile && file.length() in MIN_ENVELOPE_BYTES..MAX_ENVELOPE_BYTES) {
            "لا توجد كلمة مرور محفوظة لهذا المصدر."
        }
        DataInputStream(FileInputStream(file)).use { input ->
            val ivLength = input.readUnsignedByte()
            require(ivLength == GCM_IV_BYTES) { "ملف كلمة مرور قاعدة البيانات تالف." }
            val iv = ByteArray(ivLength)
            input.readFully(iv)
            val encrypted = input.readBytes()
            require(encrypted.size >= GCM_TAG_BYTES) { "ملف كلمة مرور قاعدة البيانات غير مكتمل." }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(sourceId.toString().toByteArray(Charsets.US_ASCII))
            val plain = cipher.doFinal(encrypted)
            return try {
                String(plain, Charsets.UTF_8)
            } finally {
                plain.fill(0)
            }
        }
    }

    fun delete(sourceId: Long) {
        if (sourceId <= 0L) return
        listOf(File(root, "$sourceId.bin"), File(root, "$sourceId.part")).forEach { file ->
            check(!file.exists() || file.delete()) {
                "تعذر حذف بيانات اعتماد قاعدة البيانات من التخزين الخاص."
            }
        }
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

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "daleel.external.sqlite.credentials.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        private const val MIN_ENVELOPE_BYTES = 1L + GCM_IV_BYTES + GCM_TAG_BYTES
        private const val MAX_ENVELOPE_BYTES = 4096L
    }
}
