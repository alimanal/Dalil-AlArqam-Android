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
 * Stores short-lived worker credentials locally under Android Keystore.
 * WorkManager receives only an opaque random ID; user PINs and recovery codes
 * never enter WorkManager input/output Data.
 *
 * The recovery index is separately encrypted with the same installation-local
 * Keystore key. It is a convenience for the owner on the exporting device; the
 * portable recovery code remains embedded only as a salted key wrapper in the
 * backup file and must also be kept outside that device.
 */
data class BackupRecoveryIndexEntry(
    val id: String,
    val backupName: String,
    val recoveryCode: String,
    val backupType: String,
    val createdAt: Long
)

class BackupExportSecretStore(context: Context) {
    data class Credentials(
        val ownerPin: String,
        val recoveryKey: String,
        val backupRecoveryCode: String = "",
        val backupName: String = ""
    )

    private val root = File(context.noBackupFilesDir, "backup-export-secrets")
    private val recoveryIndexFile = File(context.noBackupFilesDir, "backup-recovery-index.bin")

    fun store(
        ownerPin: String,
        recoveryKey: String,
        backupRecoveryCode: String = "",
        backupName: String = ""
    ): String {
        require(ownerPin.length >= 4 && ownerPin.all(Char::isDigit)) { "رمز المالك غير صالح" }
        require(recoveryKey.isNotBlank()) { "مفتاح الاسترداد فارغ" }
        require(backupRecoveryCode.isBlank() || backupRecoveryCode.trim().matches(Regex("[0-9A-Fa-f]{64}"))) {
            "رمز الاستعادة المحمول غير صالح."
        }
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء مخزن بيانات النسخ الاحتياطي" }

        val id = UUID.randomUUID().toString()
        val pinBytes = ownerPin.toByteArray(Charsets.UTF_8)
        val recoveryBytes = recoveryKey.toByteArray(Charsets.UTF_8)
        val portableBytes = backupRecoveryCode.trim().uppercase().toByteArray(Charsets.US_ASCII)
        val nameBytes = backupName.take(MAX_BACKUP_NAME_CHARS).toByteArray(Charsets.UTF_8)
        val plain = ByteArrayOutputStream()
        try {
            DataOutputStream(plain).use { output ->
                output.writeInt(SECRET_ENVELOPE_MAGIC)
                output.writeInt(pinBytes.size)
                output.write(pinBytes)
                output.writeInt(recoveryBytes.size)
                output.write(recoveryBytes)
                output.writeInt(portableBytes.size)
                output.write(portableBytes)
                output.writeInt(nameBytes.size)
                output.write(nameBytes)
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
                portableBytes.fill(0)
                nameBytes.fill(0)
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
            } finally {
                encrypted.fill(0)
            }
        } finally {
            pinBytes.fill(0)
            recoveryBytes.fill(0)
            portableBytes.fill(0)
            nameBytes.fill(0)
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
                    val first = decoded.readInt()
                    val hasNewEnvelope = first == SECRET_ENVELOPE_MAGIC
                    val pinLength = if (hasNewEnvelope) decoded.readInt() else first
                    require(pinLength in 4..MAX_CREDENTIAL_BYTES) { "حجم رمز المالك غير صالح" }
                    val pinBytes = ByteArray(pinLength)
                    decoded.readFully(pinBytes)
                    val recoveryLength = decoded.readInt()
                    require(recoveryLength in 1..MAX_CREDENTIAL_BYTES) { "حجم مفتاح الاسترداد غير صالح" }
                    val recoveryBytes = ByteArray(recoveryLength)
                    decoded.readFully(recoveryBytes)
                    val portableBytes = if (hasNewEnvelope) {
                        val length = decoded.readInt()
                        require(length == 0 || length == PORTABLE_RECOVERY_CODE_CHARS) { "حجم رمز الاستعادة المحمول غير صالح" }
                        ByteArray(length).also(decoded::readFully)
                    } else ByteArray(0)
                    val nameBytes = if (hasNewEnvelope) {
                        val length = decoded.readInt()
                        require(length in 0..MAX_BACKUP_NAME_BYTES) { "اسم النسخة في مهمة التصدير غير صالح" }
                        ByteArray(length).also(decoded::readFully)
                    } else ByteArray(0)
                    require(decoded.available() == 0) { "بيانات اعتماد النسخ الاحتياطي تحتوي بيانات زائدة" }
                    return try {
                        Credentials(
                            ownerPin = String(pinBytes, Charsets.UTF_8),
                            recoveryKey = String(recoveryBytes, Charsets.UTF_8),
                            backupRecoveryCode = String(portableBytes, Charsets.US_ASCII),
                            backupName = String(nameBytes, Charsets.UTF_8)
                        )
                    } finally {
                        pinBytes.fill(0)
                        recoveryBytes.fill(0)
                        portableBytes.fill(0)
                        nameBytes.fill(0)
                        plain.fill(0)
                        encrypted.fill(0)
                        iv.fill(0)
                    }
                }
            } catch (error: Throwable) {
                plain.fill(0)
                encrypted.fill(0)
                iv.fill(0)
                throw error
            }
        }
    }

    /** Persist only after the actual backup document has been closed and size-verified. */
    fun addRecoveryIndexEntry(
        backupName: String,
        recoveryCode: String,
        backupType: String,
        createdAt: Long = System.currentTimeMillis()
    ): BackupRecoveryIndexEntry {
        val normalizedCode = recoveryCode.trim().uppercase()
        require(normalizedCode.matches(Regex("[0-9A-F]{64}"))) { "رمز الاستعادة المحمول غير صالح." }
        val entry = BackupRecoveryIndexEntry(
            id = UUID.randomUUID().toString(),
            backupName = backupName.ifBlank { "نسخة احتياطية" }.take(MAX_BACKUP_NAME_CHARS),
            recoveryCode = normalizedCode,
            backupType = backupType,
            createdAt = createdAt
        )
        val updated = (listRecoveryIndex() + entry).sortedByDescending { it.createdAt }
        writeRecoveryIndex(updated)
        return entry
    }

    fun listRecoveryIndex(): List<BackupRecoveryIndexEntry> {
        if (!recoveryIndexFile.isFile) return emptyList()
        require(recoveryIndexFile.length() in MIN_ENVELOPE_BYTES..MAX_INDEX_BYTES) {
            "فهرس رموز الاستعادة تالف أو تجاوز الحجم المسموح."
        }
        val plain = decryptLocalFile(recoveryIndexFile, INDEX_AAD)
        try {
            DataInputStream(ByteArrayInputStream(plain)).use { input ->
                val magic = input.readInt()
                require(magic == RECOVERY_INDEX_MAGIC) { "تنسيق فهرس رموز الاستعادة غير معروف." }
                val count = input.readInt()
                require(count in 0..MAX_INDEX_ENTRIES) { "عدد عناصر فهرس رموز الاستعادة غير صالح." }
                val entries = ArrayList<BackupRecoveryIndexEntry>(count)
                repeat(count) {
                    val id = input.readUTF()
                    require(isValidId(id)) { "معرّف عنصر فهرس الاستعادة غير صالح." }
                    val name = input.readUTF()
                    val code = input.readUTF()
                    require(code.matches(Regex("[0-9A-F]{64}"))) { "رمز استعادة محفوظ في الفهرس غير صالح." }
                    val type = input.readUTF()
                    val createdAt = input.readLong()
                    entries += BackupRecoveryIndexEntry(id, name, code, type, createdAt)
                }
                require(input.available() == 0) { "توجد بيانات زائدة في فهرس رموز الاستعادة." }
                return entries.sortedByDescending { it.createdAt }
            }
        } finally {
            plain.fill(0)
        }
    }

    fun deleteRecoveryIndexEntry(id: String) {
        if (!isValidId(id)) return
        writeRecoveryIndex(listRecoveryIndex().filterNot { it.id == id })
    }

    private fun writeRecoveryIndex(entries: List<BackupRecoveryIndexEntry>) {
        require(entries.size <= MAX_INDEX_ENTRIES) { "وصل فهرس رموز الاستعادة إلى الحد الأقصى." }
        val plainBuffer = ByteArrayOutputStream()
        DataOutputStream(plainBuffer).use { output ->
            output.writeInt(RECOVERY_INDEX_MAGIC)
            output.writeInt(entries.size)
            entries.forEach { entry ->
                output.writeUTF(entry.id)
                output.writeUTF(entry.backupName.take(MAX_BACKUP_NAME_CHARS))
                output.writeUTF(entry.recoveryCode)
                output.writeUTF(entry.backupType)
                output.writeLong(entry.createdAt)
            }
        }
        val plain = plainBuffer.toByteArray()
        try {
            val encrypted = encryptLocalBytes(plain, INDEX_AAD)
            val temporary = File(recoveryIndexFile.parentFile, recoveryIndexFile.name + ".part")
            try {
                FileOutputStream(temporary).use { output ->
                    output.write(encrypted)
                    output.fd.sync()
                }
                check(temporary.renameTo(recoveryIndexFile) || run {
                    recoveryIndexFile.delete()
                    temporary.renameTo(recoveryIndexFile)
                }) { "تعذر تحديث فهرس رموز الاستعادة المشفر." }
            } finally {
                encrypted.fill(0)
                temporary.delete()
            }
        } finally {
            plain.fill(0)
        }
    }

    private fun encryptLocalBytes(plain: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(plain)
        return ByteArray(1 + cipher.iv.size + encrypted.size).also { result ->
            result[0] = cipher.iv.size.toByte()
            System.arraycopy(cipher.iv, 0, result, 1, cipher.iv.size)
            System.arraycopy(encrypted, 0, result, 1 + cipher.iv.size, encrypted.size)
            encrypted.fill(0)
        }
    }

    private fun decryptLocalFile(file: File, aad: ByteArray): ByteArray {
        DataInputStream(FileInputStream(file)).use { input ->
            val ivLength = input.readUnsignedByte()
            require(ivLength == GCM_IV_BYTES) { "ترويسة فهرس الاستعادة تالفة." }
            val iv = ByteArray(ivLength)
            input.readFully(iv)
            val encrypted = input.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            return try {
                cipher.doFinal(encrypted)
            } finally {
                iv.fill(0)
                encrypted.fill(0)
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
        private const val SECRET_ENVELOPE_MAGIC = 0x44425332
        private const val RECOVERY_INDEX_MAGIC = 0x44425249
        private const val INDEX_AAD = "daleel-backup-recovery-index-v1".toByteArray(Charsets.US_ASCII)
        private const val PORTABLE_RECOVERY_CODE_CHARS = 64
        private const val MAX_BACKUP_NAME_CHARS = 240
        private const val MAX_BACKUP_NAME_BYTES = 1024
        private const val MAX_INDEX_ENTRIES = 1000
        private const val MAX_INDEX_BYTES = 2L * 1024L * 1024L
        private const val MIN_ENVELOPE_BYTES = 1L + GCM_IV_BYTES + GCM_TAG_BYTES
        private const val MAX_ENVELOPE_BYTES = 4096L
    }
}
