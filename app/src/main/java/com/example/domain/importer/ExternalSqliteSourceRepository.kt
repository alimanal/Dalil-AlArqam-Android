package com.example.domain.importer

import android.content.ContentResolver
import android.net.Uri
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import java.io.File
import java.security.MessageDigest

/**
 * Owns the durable registry of external SQLite files. It stores metadata only;
 * source records remain untouched in their own database file.
 */
class ExternalSqliteSourceRepository(
    contentResolver: ContentResolver,
    private val database: DaleelDatabase,
    filesDir: File
) {
    private val store = SqliteSourceFileStore(contentResolver, filesDir)
    private val dao get() = database.externalSqliteSourceDao()

    data class Registration(
        val source: ExternalSqliteSourceEntity,
        val indexes: List<SqliteSourceSearchEngine.SourceIndexInfo>,
        val alreadyRegistered: Boolean
    )

    suspend fun register(
        uri: Uri,
        displayName: String,
        tableName: String,
        nameColumn: String,
        phoneColumn: String,
        passphrase: String? = null
    ): Registration {
        require(tableName.isNotBlank() && nameColumn.isNotBlank() && phoneColumn.isNotBlank()) {
            "يجب تحديد الجدول وعمودي الاسم والرقم."
        }
        val staged = store.stage(uri)
        try {
            val indexes = SqliteSourceSearchEngine.inspectIndexes(staged.file, tableName, passphrase)
            // Verify the selected columns exist without scanning source rows.
            val schema = SqliteSourceSearchEngine.inspectTableColumns(staged.file, tableName, passphrase)
            require(nameColumn in schema && phoneColumn in schema) {
                "أحد الأعمدة المحددة غير موجود في جدول قاعدة البيانات."
            }
            val hash = sha256(staged.file)
            val existing = dao.findByContentHash(hash)
            if (existing != null) {
                store.delete(staged.file)
                return Registration(existing, indexes, true)
            }
            val source = ExternalSqliteSourceEntity(
                displayName = displayName,
                filePath = staged.file.absolutePath,
                contentHash = hash,
                fileSizeBytes = staged.sizeBytes,
                tableName = tableName,
                nameColumn = nameColumn,
                phoneColumn = phoneColumn,
                encrypted = !passphrase.isNullOrEmpty(),
                indexingState = if (indexes.any { phoneColumn in it.columns }) "READY" else "INDEX_REQUIRED",
                lastVerifiedAt = System.currentTimeMillis()
            )
            val id = dao.insert(source)
            if (id < 0L) {
                store.delete(staged.file)
                val duplicate = dao.findByContentHash(hash)
                    ?: throw IllegalStateException("تعذر تسجيل قاعدة البيانات.")
                return Registration(duplicate, indexes, true)
            }
            return Registration(source.copy(id = id), indexes, false)
        } catch (error: Throwable) {
            store.delete(staged.file)
            throw error
        }
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)

    suspend fun remove(id: Long) {
        val source = dao.getById(id) ?: return
        dao.deleteById(id)
        val file = File(source.filePath)
        if (file.exists()) store.delete(file)
    }

    fun observeAll() = dao.observeAll()
    suspend fun enabledSources() = dao.getEnabled()

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
