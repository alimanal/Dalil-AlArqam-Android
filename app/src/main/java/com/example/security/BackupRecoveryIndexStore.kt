package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class BackupRecoveryIndexEntry(
    val id: String,
    val displayName: String,
    val backupType: String,
    val createdAt: Long,
    val recoveryCode: String
)

/**
 * Local encrypted index for backup names and their portable recovery codes.
 * The index is protected by an Android Keystore key and is never included in
 * the backup payload itself.
 */
class BackupRecoveryIndexStore(context: Context) {
    private val file = File(context.noBackupFilesDir, INDEX_FILE_NAME)
    private val atomicFile = AtomicFile(file)

    @Synchronized
    fun list(): List<BackupRecoveryIndexEntry> = runCatching {
        if (!file.isFile) return emptyList()
        val envelope = atomicFile.openRead().use { it.readBytes() }
        require(envelope.size.toLong() in MIN_ENVELOPE_BYTES..MAX_ENVELOPE_BYTES)
        DataInputStream(ByteArrayInputStream(envelope)).use { input ->
            val ivSize = input.readUnsignedByte()
            require(ivSize == GCM_IV_BYTES)
            val iv = ByteArray(ivSize).also(input::readFully)
            val encrypted = input.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(FILE_AAD.toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(encrypted)
            try {
                val array = JSONArray(String(plain, Charsets.UTF_8))
                buildList {
                    for (index in 0 until array.length()) {
                        val item = array.getJSONObject(index)
                        val entry = BackupRecoveryIndexEntry(
                            id = item.getString("id"),
                            displayName = item.getString("displayName"),
                            backupType = item.getString("backupType"),
                            createdAt = item.getLong("createdAt"),
                            recoveryCode = item.getString("recoveryCode")
                        )
                        if (isValidId(entry.id) && entry.displayName.isNotBlank() &&
                            entry.recoveryCode.length >= BackupRecoveryCode.MIN_LENGTH
                        ) add(entry)
                    }
                }.sortedByDescending { it.createdAt }
            } finally {
                plain.fill(0)
            }
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun add(
        displayName: String,
        backupType: String,
        createdAt: Long,
        recoveryCode: String
    ): BackupRecoveryIndexEntry {
        require(displayName.isNotBlank()) { "اسم ملف النسخة غير متاح لحفظ فهرس الاستعادة." }
        require(recoveryCode.length >= BackupRecoveryCode.MIN_LENGTH) { "رمز استعادة النسخة غير صالح." }
        val entry = BackupRecoveryIndexEntry(
            id = UUID.randomUUID().toString(),
            displayName = displayName.trim(),
            backupType = backupType,
            createdAt = createdAt,
            recoveryCode = recoveryCode
        )
        write(list().filterNot { it.displayName == entry.displayName && it.createdAt == entry.createdAt } + entry)
        return entry
    }

    @Synchronized
    fun remove(id: String) {
        if (!isValidId(id)) return
        write(list().filterNot { it.id == id })
    }

    private fun write(entries: List<BackupRecoveryIndexEntry>) {
        val json = JSONArray()
        entries.sortedByDescending { it.createdAt }.take(MAX_ENTRIES).forEach { entry ->
            json.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("displayName", entry.displayName)
                    .put("backupType", entry.backupType)
                    .put("createdAt", entry.createdAt)
                    .put("recoveryCode", entry.recoveryCode)
            )
        }
        val plain = json.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(FILE_AAD.toByteArray(Charsets.UTF_8))
        val encrypted = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }

        var stream: FileOutputStream? = null
        try {
            stream = atomicFile.startWrite()
            stream.write(byteArrayOf(cipher.iv.size.toByte()))
            stream.write(cipher.iv)
            stream.write(encrypted)
            atomicFile.finishWrite(stream)
        } catch (error: Throwable) {
            if (stream != null) atomicFile.failWrite(stream)
            throw IllegalStateException("تعذر حفظ فهرس رموز استعادة النسخ بأمان.", error)
        } finally {
            encrypted.fill(0)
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

    private fun isValidId(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "daleel.backup.recovery.index.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FILE_AAD = "DALEEL_BACKUP_RECOVERY_INDEX_V1"
        private const val INDEX_FILE_NAME = "daleel_backup_recovery_index.enc"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val MIN_ENVELOPE_BYTES = 1L + GCM_IV_BYTES + 16L
        private const val MAX_ENVELOPE_BYTES = 4L * 1024L * 1024L
        private const val MAX_ENTRIES = 500
    }
}
