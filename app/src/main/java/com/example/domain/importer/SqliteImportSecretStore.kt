package com.example.domain.importer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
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
 * Keeps a SQLCipher import passphrase available to a WorkManager retry without ever
 * placing plaintext credentials in WorkManager Data, preferences, or the database.
 *
 * The small envelope is stored under noBackupFilesDir and encrypted with an
 * Android Keystore AES-GCM key. The worker receives only the unguessable envelope ID.
 */
class SqliteImportSecretStore(context: Context) {
    private val root = File(context.noBackupFilesDir, "sqlite-import-secrets")

    fun store(passphrase: String): String {
        require(passphrase.isNotEmpty()) { "مفتاح قاعدة البيانات فارغ" }
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء مخزن مفاتيح الاستيراد" }
        val id = UUID.randomUUID().toString()
        val plain = passphrase.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(id.toByteArray(Charsets.US_ASCII))
        val encrypted = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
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
            check(temporary.renameTo(destination)) { "تعذر حفظ مفتاح الاستيراد المشفر" }
            return id
        } catch (error: Throwable) {
            temporary.delete()
            destination.delete()
            throw error
        }
    }

    fun read(id: String): String {
        require(isValidId(id)) { "معرّف مفتاح الاستيراد غير صالح" }
        val file = File(root, "$id.bin")
        require(file.isFile && file.length() in MIN_ENVELOPE_BYTES..MAX_ENVELOPE_BYTES) {
            "تعذر العثور على مفتاح قاعدة البيانات المحفوظ بأمان"
        }
        DataInputStream(FileInputStream(file)).use { input ->
            val ivLength = input.readUnsignedByte()
            require(ivLength == GCM_IV_BYTES) { "ملف مفتاح الاستيراد تالف" }
            val iv = ByteArray(ivLength)
            input.readFully(iv)
            val encrypted = input.readBytes()
            require(encrypted.size >= GCM_TAG_BYTES) { "ملف مفتاح الاستيراد غير مكتمل" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(id.toByteArray(Charsets.US_ASCII))
            val plain = cipher.doFinal(encrypted)
            return try {
                String(plain, Charsets.UTF_8)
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
        private const val KEY_ALIAS = "daleel.sqlite.import.passphrase.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        private const val MIN_ENVELOPE_BYTES = 1L + GCM_IV_BYTES + GCM_TAG_BYTES
        private const val MAX_ENVELOPE_BYTES = 4096L
    }
}
