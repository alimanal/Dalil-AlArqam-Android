package com.example.domain.importer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase as FrameworkSQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import java.io.File

/**
 * Read-only, bounded-page lookup against an external SQLite source.
 *
 * This class deliberately does not copy source rows into Room and never requests a total
 * row count. The caller keeps the source file and mapping metadata; each request reads
 * only one page. Rowid keyset paging avoids the increasingly expensive LIMIT/OFFSET pattern.
 *
 * The first implementation supports ordinary rowid tables. WITHOUT ROWID tables are
 * detected and rejected explicitly until a stable composite-key pager is selected.
 */
object SqliteSourceSearchEngine {

    enum class MatchMode { EXACT, PREFIX }

    data class SourceIndexInfo(
        val name: String,
        val isUnique: Boolean,
        val columns: List<String>,
        val origin: String
    )

    data class SourceLookupRow(
        val rowId: Long,
        val name: String,
        val value: String
    )

    data class SourceLookupPage(
        val rows: List<SourceLookupRow>,
        /** Pass this value as afterRowId to fetch the next page. Null means no next page. */
        val nextAfterRowId: Long?,
        val queryPlan: List<String>,
        val usesIndex: Boolean
    )

    private data class Reader(
        val query: (String, Array<String>?) -> Cursor,
        val close: () -> Unit
    ) : AutoCloseable {
        override fun close() = close.invoke()
    }

    /**
     * Reads only SQLite schema metadata. No COUNT(*) and no source-table scan are performed.
     */
    fun inspectIndexes(
        file: File,
        tableName: String,
        passphrase: String? = null
    ): List<SourceIndexInfo> = withReader(file, passphrase) { reader ->
        val table = quoteIdentifier(tableName)
        val result = mutableListOf<SourceIndexInfo>()
        reader.query("PRAGMA index_list($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            val uniqueIndex = cursor.getColumnIndex("unique")
            val originIndex = cursor.getColumnIndex("origin")
            while (cursor.moveToNext()) {
                val indexName = cursor.getString(nameIndex) ?: continue
                val columns = mutableListOf<String>()
                reader.query("PRAGMA index_info(${quoteIdentifier(indexName)})", null).use { indexCursor ->
                    val columnIndex = indexCursor.getColumnIndex("name")
                    while (indexCursor.moveToNext()) {
                        indexCursor.getString(columnIndex)?.let(columns::add)
                    }
                }
                result += SourceIndexInfo(
                    name = indexName,
                    isUnique = uniqueIndex >= 0 && cursor.getInt(uniqueIndex) != 0,
                    columns = columns,
                    origin = if (originIndex >= 0) cursor.getString(originIndex).orEmpty() else ""
                )
            }
        }
        result
    }

    /**
     * Searches one mapped text column and returns a bounded page.
     *
     * EXACT uses equality; PREFIX uses an escaped prefix LIKE. The caller can inspect
     * usesIndex/queryPlan and decide whether to build an auxiliary index before broad search.
     */
    fun searchPage(
        file: File,
        tableName: String,
        nameColumn: String,
        valueColumn: String,
        queryText: String,
        mode: MatchMode,
        afterRowId: Long? = null,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        passphrase: String? = null
    ): SourceLookupPage {
        require(queryText.isNotEmpty()) { "نص البحث فارغ" }
        require(pageSize in 1..MAX_PAGE_SIZE) { "حجم صفحة البحث يجب أن يكون بين 1 و $MAX_PAGE_SIZE" }

        return withReader(file, passphrase) { reader ->
            ensureRowIdTable(reader, tableName)
            val table = quoteIdentifier(tableName)
            val name = quoteIdentifier(nameColumn)
            val value = quoteIdentifier(valueColumn)
            val predicate = when (mode) {
                MatchMode.EXACT -> "$value = ?"
                MatchMode.PREFIX -> "$value LIKE ? ESCAPE '\\'"
            }
            val matchValue = when (mode) {
                MatchMode.EXACT -> queryText
                MatchMode.PREFIX -> escapeLike(queryText) + "%"
            }
            val where = if (afterRowId == null) predicate else "$predicate AND rowid > ?"
            val args = if (afterRowId == null) {
                arrayOf(matchValue)
            } else {
                arrayOf(matchValue, afterRowId.toString())
            }
            val sql = """
                SELECT rowid, $name, $value
                FROM $table
                WHERE $where
                ORDER BY rowid
                LIMIT $pageSize
            """.trimIndent()
            val plan = explain(reader, sql, args)
            val rows = mutableListOf<SourceLookupRow>()
            reader.query(sql, args).use { cursor ->
                val rowIdIndex = cursor.getColumnIndexOrThrow("rowid")
                while (cursor.moveToNext()) {
                    rows += SourceLookupRow(
                        rowId = cursor.getLong(rowIdIndex),
                        name = cursor.getString(1).orEmpty(),
                        value = cursor.getString(2).orEmpty()
                    )
                }
            }
            val hasMore = rows.size == pageSize
            SourceLookupPage(
                rows = rows,
                nextAfterRowId = if (hasMore) rows.lastOrNull()?.rowId else null,
                queryPlan = plan,
                usesIndex = plan.any { it.contains("USING INDEX", ignoreCase = true) ||
                    it.contains("USING COVERING INDEX", ignoreCase = true) }
            )
        }
    }

    private fun ensureRowIdTable(reader: Reader, tableName: String) {
        val sql = reader.query(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
            arrayOf(tableName)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
        }
        require(sql.isNotEmpty()) { "جدول المصدر غير موجود: $tableName" }
        require(!sql.contains("WITHOUT ROWID", ignoreCase = true)) {
            "هذا الجدول يستخدم WITHOUT ROWID؛ يلزم اختيار مفتاح أساسي مركب للتصفح الآمن."
        }
    }

    private fun explain(reader: Reader, sql: String, args: Array<String>): List<String> {
        val result = mutableListOf<String>()
        reader.query("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
            val detailIndex = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                result += cursor.getString(detailIndex).orEmpty()
            }
        }
        return result
    }

    private inline fun <T> withReader(
        file: File,
        passphrase: String?,
        block: (Reader) -> T
    ): T {
        require(file.isFile && file.canRead()) { "ملف قاعدة المصدر غير موجود أو غير قابل للقراءة." }
        val plaintext = isPlaintextSqlite(file)
        val reader = if (plaintext && passphrase.isNullOrEmpty()) {
            val db = FrameworkSQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                FrameworkSQLiteDatabase.OPEN_READONLY or FrameworkSQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            Reader({ sql, args -> db.rawQuery(sql, args) }, { db.close() })
        } else {
            require(!passphrase.isNullOrEmpty()) { "قاعدة البيانات مشفرة؛ أدخل كلمة المرور." }
            System.loadLibrary("sqlcipher")
            val db = CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase,
                null,
                CipherSQLiteDatabase.OPEN_READONLY,
                null
            )
            Reader({ sql, args -> db.rawQuery(sql, args) }, { db.close() })
        }
        return reader.use(block)
    }

    private fun isPlaintextSqlite(file: File): Boolean {
        if (file.length() < 100L) return false
        val header = ByteArray(16)
        file.inputStream().use { if (it.read(header) != 16) return false }
        return header.contentEquals(SQLITE_MAGIC)
    }

    private fun escapeLike(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun quoteIdentifier(value: String): String =
        "\"" + value.replace("\"", "\"\"") + "\""

    private const val DEFAULT_PAGE_SIZE = 100
    private const val MAX_PAGE_SIZE = 500
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
}
