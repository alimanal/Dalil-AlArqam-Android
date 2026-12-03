package com.example.domain.importer

import android.content.ContentResolver
import android.net.Uri
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import java.io.File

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
            // stage() already computes SHA-256 while streaming; do not reread a huge DB.
            val hash = staged.sha256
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
                indexingState = if (indexes.any { it.columns.firstOrNull() == phoneColumn }) "READY" else "INDEX_REQUIRED",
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


    /**
     * Searches one registered source only when the selected phone column has a usable
     * leading B-tree index. The engine also verifies EXPLAIN QUERY PLAN before reading rows.
     */
    suspend fun searchPage(
        sourceId: Long,
        query: String,
        mode: SqliteSourceSearchEngine.MatchMode = SqliteSourceSearchEngine.MatchMode.EXACT,
        afterRowId: Long? = null,
        pageSize: Int = 100,
        passphrase: String? = null
    ): SqliteSourceSearchEngine.SourceLookupPage {
        val source = dao.getById(sourceId) ?: throw IllegalArgumentException("مصدر قاعدة البيانات غير موجود.")
        require(source.enabled) { "مصدر قاعدة البيانات معطّل." }
        require(!source.encrypted || !passphrase.isNullOrEmpty()) { "هذه القاعدة مشفرة وتتطلب كلمة المرور." }
        val file = File(source.filePath)
        require(file.isFile && file.canRead()) { "ملف قاعدة البيانات المسجل غير موجود؛ أعد تحديده." }
        val indexes = SqliteSourceSearchEngine.inspectIndexes(file, source.tableName, passphrase)
        val indexed = indexes.any { it.columns.firstOrNull() == source.phoneColumn }
        if (!indexed) {
            dao.updateIndexingState(sourceId, "INDEX_REQUIRED", source.lastIndexedRowId, "No usable leading index on phone column")
            throw IllegalStateException("لا يوجد فهرس مناسب لعمود الرقم. لن يتم إجراء بحث بطيء يفحص جميع السجلات.")
        }
        val page = SqliteSourceSearchEngine.searchPage(
            file = file, tableName = source.tableName, nameColumn = source.nameColumn,
            valueColumn = source.phoneColumn, queryText = query, mode = mode,
            afterRowId = afterRowId, pageSize = pageSize, passphrase = passphrase, requireIndex = true
        )
        return page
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

}
