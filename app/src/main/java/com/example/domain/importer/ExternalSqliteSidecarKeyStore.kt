package com.example.domain.importer

import com.example.security.AndroidKeystoreSealer
import com.example.security.MasterKeySealer
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom

/**
 * Stores one random SQLCipher key per external-source sidecar.
 *
 * Only the Keystore-sealed envelope is persisted. The raw key is returned to the caller
 * for the lifetime of the database connection and must never be written to Room or logs.
 */
class ExternalSqliteSidecarKeyStore(
    private val directory: File,
    private val sealer: MasterKeySealer = AndroidKeystoreSealer(KEY_ALIAS),
    private val random: SecureRandom = SecureRandom()
) {
    init {
        check(directory.isDirectory || directory.mkdirs()) {
            "تعذر إنشاء مجلد مفاتيح فهارس قواعد البيانات."
        }
    }

    @Synchronized
    fun getOrCreateKey(keyId: String): ByteArray {
        require(keyId.matches(Regex("[0-9]+-(phone|names)")))
        val file = keyFile(keyId)
        if (file.isFile) return readKey(file)

        val rawKey = ByteArray(KEY_BYTES).also(random::nextBytes)
        val sealed = sealer.seal(rawKey)
        val temporary = File(directory, "${file.name}.part")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(sealed)
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) {
                // A concurrently-created key wins; never replace it with a different key.
                if (file.isFile) return readKey(file)
                throw IllegalStateException("تعذر حفظ مفتاح فهرس قاعدة البيانات.")
            }
            return rawKey
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    @Synchronized
    fun getKeyOrNull(keyId: String): ByteArray? {
        require(keyId.matches(Regex("[0-9]+-(phone|names)")))
        val file = keyFile(keyId)
        return if (file.isFile) readKey(file) else null
    }

    @Synchronized
    fun deleteKey(keyId: String) {
        require(keyId.matches(Regex("[0-9]+-(phone|names)")))
        val file = keyFile(keyId)
        if (file.exists()) check(file.delete()) { "تعذر حذف مفتاح فهرس قاعدة البيانات." }
        File(directory, "${file.name}.part").delete()
    }

    private fun readKey(file: File): ByteArray {
        val sealed = file.readBytes()
        val key = sealer.unseal(sealed)
        require(key.size == KEY_BYTES) { "طول مفتاح فهرس قاعدة البيانات غير صالح." }
        return key
    }

    private fun keyFile(keyId: String) = File(directory, "$keyId.key")

    companion object {
        private const val KEY_BYTES = 32
        private const val KEY_ALIAS = "daleel_external_sqlite_sidecars_v1"

        /** SQLite's public 16-byte magic header identifies legacy plaintext sidecars. */
        fun isPlaintextSqlite(file: File): Boolean {
            if (!file.isFile || file.length() < SQLITE_MAGIC.size) return false
            val header = ByteArray(SQLITE_MAGIC.size)
            file.inputStream().use { if (it.read(header) != header.size) return false }
            return header.contentEquals(SQLITE_MAGIC)
        }

        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
