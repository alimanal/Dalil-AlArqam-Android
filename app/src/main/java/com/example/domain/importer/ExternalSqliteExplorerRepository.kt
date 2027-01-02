package com.example.domain.importer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase as FrameworkSQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only explorer for registered external SQLite/SQLCipher files. It never writes to
 * the source and never maps source rows into the application's Room database.
 */
object ExternalSqliteExplorerRepository {
    private val schemaCache = ConcurrentHashMap<String, Schema>()

    data class RecordTarget(val sourceId: Long, val table: String, val rowId: Long)

    enum class SearchMode(val title: String) {
        ALL("شامل • جميع الجداول"),
        PHONE("رقم الهاتف"),
        NAME("الاسم"),
        IMEI_SERIAL("IMEI / Serial"),
        IMSI_SIM("IMSI / SIM"),
        CARD_NUMBER("رقم البطاقة"),
        SEARCH_TEXT("نص البحث"),
        DEVICE_DATA("بيانات الجهاز الإضافية"),
        COMPREHENSIVE_PHONE("رقم • كل السجلات المرتبطة"),
        COMPREHENSIVE_NAME("اسم • كل السجلات المرتبطة");

        fun includes(tableName: String, columnName: String): Boolean {
            val table = tableName.lowercase(Locale.ROOT)
            val column = columnName.lowercase(Locale.ROOT)
            return when (this) {
                ALL -> true
                PHONE -> when (table) {
                    "companys_numbers" -> column in setOf("number", "sim_numbers", "sim_number")
                    "contacts_nambers", "contacts_nambers2" -> column == "phones"
                    "nambers_logs" -> column == "search_field"
                    "sources_data" -> column == "number"
                    else -> false
                }
                NAME -> when (table) {
                    "companys_numbers" -> column in setOf("names", "name")
                    "contacts_nambers", "contacts_nambers2" -> column == "name"
                    "sources_data" -> column == "name"
                    "sources" -> column == "source"
                    "rowdata" -> column == "phone_accounts"
                    else -> false
                }
                IMEI_SERIAL -> when (table) {
                    "companys_numbers" -> column == "imei_number"
                    "rowdata" -> column in setOf("phone_serial", "sim_imei")
                    "contacts_nambers", "contacts_nambers2" ->
                        column in setOf("sim_imei", "phone_serial")
                    "nambers_logs", "search_logs" ->
                        column in setOf("sim_imei", "phone_serial")
                    else -> false
                }
                IMSI_SIM -> when (table) {
                    "companys_numbers" -> column in setOf("imsi_number", "sim_numbers", "sim_number")
                    "rowdata" -> column == "sim"
                    "contacts_nambers", "contacts_nambers2" ->
                        column in setOf("imsi", "sim")
                    "nambers_logs", "search_logs" -> column in setOf("imsi", "sim")
                    else -> false
                }
                CARD_NUMBER -> table == "companys_numbers" && column == "card_number"
                SEARCH_TEXT -> table == "search_logs" && column == "search_field"
                DEVICE_DATA -> when (table) {
                    "rowdata" -> column in setOf("phone_more_data_row", "created_at")
                    "contacts_nambers", "contacts_nambers2" -> column == "created_at"
                    "nambers_logs", "search_logs" -> column == "created_at"
                    "companys_numbers" -> column in setOf(
                        "card_type", "activation_date", "activation_address", "activation_state"
                    )
                    "sources_data" -> column in setOf("date", "note")
                    else -> false
                }
                COMPREHENSIVE_PHONE -> when (table) {
                    "companys_numbers" -> column in setOf("number", "sim_numbers", "sim_number")
                    "contacts_nambers", "contacts_nambers2" -> column == "phones"
                    "nambers_logs", "search_logs" -> column == "search_field"
                    "rowdata" -> column == "phone_accounts"
                    "sources_data" -> column == "number"
                    else -> false
                }
                COMPREHENSIVE_NAME -> when (table) {
                    "companys_numbers" -> column in setOf("names", "name")
                    "contacts_nambers", "contacts_nambers2" -> column == "name"
                    "rowdata" -> column == "phone_accounts"
                    "sources_data" -> column == "name"
                    "sources" -> column == "source"
                    else -> false
                }
            }
        }
    }

    data class ColumnInfo(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val primaryKeyOrder: Int
    )

    data class IndexInfo(
        val name: String,
        val unique: Boolean,
        val columns: List<String>,
        val origin: String,
        val partial: Boolean
    )

    data class TableInfo(
        val name: String,
        val estimatedRows: Long?,
        val rowIdColumn: String?,
        val columns: List<ColumnInfo>,
        val indexedColumns: Set<String>,
        val indexes: List<IndexInfo> = emptyList()
    ) {
        val hasRowId: Boolean get() = rowIdColumn != null
    }

    data class Relationship(
        val childTable: String,
        val childColumn: String,
        val parentTable: String,
        val parentColumn: String,
        val inferred: Boolean
    )

    data class Schema(
        val tables: List<TableInfo>,
        val relationships: List<Relationship>
    )

    data class Record(
        val table: String,
        val rowId: Long,
        val fields: List<Pair<String, String?>>
    )

    data class SearchHit(
        val table: String,
        val rowId: Long,
        val column: String,
        val value: String?
    )

    data class TablePage(
        val rows: List<Record>,
        val nextRowId: Long?,
        val hasMore: Boolean
    )

    data class RelatedSection(
        val title: String,
        val table: String,
        val relationship: Relationship,
        val records: List<Record>
    )

    data class RecordDetails(
        val record: Record,
        val related: List<RelatedSection>,
        /** Relations not expanded because the original source has no usable lookup index. */
        val unavailableRelations: List<String> = emptyList(),
        /** Searchable columns omitted because they have no original leading index. */
        val unavailableSearchColumns: List<String> = emptyList()
    )

    data class IndexedRecordDetails(
        val hit: SearchHit,
        val details: RecordDetails
    )

    private class ReadOnlyHandle(
        val query: (String, Array<String>?) -> Cursor,
        val close: () -> Unit
    )

    /**
     * Reads only SQLite schema pages from a bounded archive prefix. No row-count estimation,
     * sample-row query, table scan, or write is performed by this method.
     */
    fun inspectSchemaPrefix(file: File): Schema {
        require(file.isFile && file.length() >= 100L) {
            "بادئة قاعدة SQLite غير موجودة أو أقصر من الترويسة."
        }
        val db = try {
            FrameworkSQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                FrameworkSQLiteDatabase.OPEN_READONLY or
                    FrameworkSQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        } catch (error: Exception) {
            throw IllegalArgumentException(
                "تعذر فتح صفحات مخطط SQLite ضمن البادئة المحدودة: ${error.message}",
                error
            )
        }
        return db.use { database ->
            val definitions = mutableListOf<Pair<String, String>>()
            database.rawQuery(
                "SELECT name, COALESCE(sql, '') FROM sqlite_master " +
                    "WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                    "AND name NOT IN ('android_metadata', 'room_master_table') ORDER BY name",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    definitions += cursor.getString(0) to cursor.getString(1)
                }
            }
            val tables = definitions.map { (tableName, createSql) ->
                val columns = mutableListOf<ColumnInfo>()
                database.rawQuery("PRAGMA table_info(${quote(tableName)})", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        columns += ColumnInfo(
                            name = cursor.getString(cursor.getColumnIndexOrThrow("name")),
                            type = cursor.getString(cursor.getColumnIndexOrThrow("type")).orEmpty(),
                            notNull = cursor.getInt(cursor.getColumnIndexOrThrow("notnull")) != 0,
                            primaryKeyOrder = cursor.getInt(cursor.getColumnIndexOrThrow("pk"))
                        )
                    }
                }
                val indexes = mutableListOf<IndexInfo>()
                val indexedColumns = linkedSetOf<String>()
                columns.filter { it.primaryKeyOrder > 0 }
                    .minByOrNull { it.primaryKeyOrder }?.let { indexedColumns += it.name }
                database.rawQuery("PRAGMA index_list(${quote(tableName)})", null).use { cursor ->
                    val nameColumn = cursor.getColumnIndexOrThrow("name")
                    val uniqueColumn = cursor.getColumnIndexOrThrow("unique")
                    val originColumn = cursor.getColumnIndex("origin")
                    val partialColumn = cursor.getColumnIndex("partial")
                    while (cursor.moveToNext()) {
                        val indexName = cursor.getString(nameColumn)
                        val isPartialIndex = partialColumn >= 0 && cursor.getInt(partialColumn) != 0
                        val indexColumns = mutableListOf<String>()
                        database.rawQuery("PRAGMA index_info(${quote(indexName)})", null).use { indexCursor ->
                            val columnName = indexCursor.getColumnIndexOrThrow("name")
                            val sequence = indexCursor.getColumnIndexOrThrow("seqno")
                            while (indexCursor.moveToNext()) {
                                val value = if (indexCursor.isNull(columnName)) {
                                    "<expression>"
                                } else {
                                    indexCursor.getString(columnName)
                                }
                                indexColumns += value
                                if (!isPartialIndex && indexCursor.getInt(sequence) == 0 && value != "<expression>") {
                                    indexedColumns += value
                                }
                            }
                        }
                        indexes += IndexInfo(
                            name = indexName,
                            unique = cursor.getInt(uniqueColumn) != 0,
                            columns = indexColumns,
                            origin = if (originColumn >= 0) cursor.getString(originColumn).orEmpty() else "",
                            partial = partialColumn >= 0 && cursor.getInt(partialColumn) != 0
                        )
                    }
                }
                val rowIdColumn = if (createSql.contains("WITHOUT ROWID", ignoreCase = true)) {
                    null
                } else {
                    listOf("rowid", "_rowid_", "oid").firstOrNull { candidate ->
                        columns.none { it.name.equals(candidate, ignoreCase = true) }
                    }
                }
                TableInfo(
                    name = tableName,
                    estimatedRows = null,
                    rowIdColumn = rowIdColumn,
                    columns = columns,
                    indexedColumns = indexedColumns,
                    indexes = indexes
                )
            }
            val tableByName = tables.associateBy { it.name }
            val relationships = linkedSetOf<Relationship>()
            for (table in tables) {
                database.rawQuery("PRAGMA foreign_key_list(${quote(table.name)})", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val parent = cursor.getString(cursor.getColumnIndexOrThrow("table"))
                        val childColumn = cursor.getString(cursor.getColumnIndexOrThrow("from"))
                        val targetColumn = cursor.getString(cursor.getColumnIndexOrThrow("to")).orEmpty()
                        val sequence = cursor.getInt(cursor.getColumnIndexOrThrow("seq"))
                        val parentInfo = tableByName[parent] ?: continue
                        val resolvedTarget = targetColumn.ifBlank {
                            parentInfo.columns.filter { it.primaryKeyOrder > 0 }
                                .sortedBy { it.primaryKeyOrder }
                                .getOrNull(sequence)?.name.orEmpty()
                        }
                        if (childColumn.isNotBlank() && resolvedTarget.isNotBlank()) {
                            relationships += Relationship(
                                childTable = table.name,
                                childColumn = childColumn,
                                parentTable = parent,
                                parentColumn = resolvedTarget,
                                inferred = false
                            )
                        }
                    }
                }
            }
            Schema(tables, withKnownLogRelationships(tables, relationships))
        }
    }

    suspend fun inspect(source: ExternalSqliteSourceEntity, passphrase: String? = null): Schema =
        withContext(Dispatchers.IO) {
            val cacheKey = "${source.contentHash}|${source.encrypted}"
            schemaCache[cacheKey]?.let { return@withContext it }
            // Registered source content is immutable; cache metadata, never source records.
            val inspected = withHandle(source, passphrase) { db ->
                val tableDefinitions = mutableListOf<Pair<String, String>>()
                db.query(
                    "SELECT name, COALESCE(sql, '') FROM sqlite_master " +
                        "WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                    "AND name NOT IN ('android_metadata', 'room_master_table') ORDER BY name",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        tableDefinitions += cursor.getString(0) to cursor.getString(1)
                    }
                }

                val tables = tableDefinitions.map { (tableName, createSql) ->
                    val columns = mutableListOf<ColumnInfo>()
                    db.query("PRAGMA table_info(${quote(tableName)})", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            columns += ColumnInfo(
                                name = cursor.getString(cursor.getColumnIndexOrThrow("name")),
                                type = cursor.getString(cursor.getColumnIndexOrThrow("type")).orEmpty(),
                                notNull = cursor.getInt(cursor.getColumnIndexOrThrow("notnull")) != 0,
                                primaryKeyOrder = cursor.getInt(cursor.getColumnIndexOrThrow("pk"))
                            )
                        }
                    }
                    val indexed = linkedSetOf<String>()
                    // The first primary-key column is the only guaranteed leading lookup key.
                    columns.filter { it.primaryKeyOrder > 0 }
                        .minByOrNull { it.primaryKeyOrder }?.let { indexed += it.name }
                    db.query("PRAGMA index_list(${quote(tableName)})", null).use { indexes ->
                        val partialColumn = indexes.getColumnIndex("partial")
                        while (indexes.moveToNext()) {
                            val indexName = indexes.getString(indexes.getColumnIndexOrThrow("name"))
                            val isPartialIndex = partialColumn >= 0 && indexes.getInt(partialColumn) != 0
                            db.query("PRAGMA index_info(${quote(indexName)})", null).use { indexColumns ->
                                while (indexColumns.moveToNext()) {
                                    val sequenceIndex = indexColumns.getColumnIndex("seqno")
                                    val nameIndex = indexColumns.getColumnIndex("name")
                                    // A composite index only guarantees an indexed lookup on its
                                    // leading column; do not advertise later columns as fast paths.
                                    if (!isPartialIndex &&
                                        sequenceIndex >= 0 && indexColumns.getInt(sequenceIndex) == 0 &&
                                        nameIndex >= 0 && !indexColumns.isNull(nameIndex)
                                    ) {
                                        indexed += indexColumns.getString(nameIndex)
                                    }
                                }
                            }
                        }
                    }
                    val rowIdColumn = if (createSql.contains("WITHOUT ROWID", ignoreCase = true)) {
                        null
                    } else {
                        listOf("rowid", "_rowid_", "oid").firstOrNull { candidate ->
                            columns.none { it.name.equals(candidate, ignoreCase = true) }
                        }
                    }
                    TableInfo(
                        name = tableName,
                        estimatedRows = estimateRows(db, tableName, rowIdColumn),
                        rowIdColumn = rowIdColumn,
                        columns = columns,
                        indexedColumns = indexed
                    )
                }

                val tableByName = tables.associateBy { it.name }
                val relationships = linkedSetOf<Relationship>()
                for (table in tables) {
                    db.query("PRAGMA foreign_key_list(${quote(table.name)})", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            val parent = cursor.getString(cursor.getColumnIndexOrThrow("table"))
                            val childColumn = cursor.getString(cursor.getColumnIndexOrThrow("from"))
                            val targetColumn = cursor.getString(cursor.getColumnIndexOrThrow("to"))
                                .orEmpty()
                            val sequence = cursor.getInt(cursor.getColumnIndexOrThrow("seq"))
                            val parentInfo = tableByName[parent] ?: continue
                            val resolvedTarget = targetColumn.ifBlank {
                                parentInfo.columns.filter { it.primaryKeyOrder > 0 }
                                    .sortedBy { it.primaryKeyOrder }
                                    .getOrNull(sequence)?.name.orEmpty()
                            }
                            if (childColumn.isNotBlank() && resolvedTarget.isNotBlank()) {
                                relationships += Relationship(
                                    childTable = table.name,
                                    childColumn = childColumn,
                                    parentTable = parent,
                                    parentColumn = resolvedTarget,
                                    inferred = false
                                )
                            }
                        }
                    }
                }

                // Discover conventional *_id relationships only when the referenced key is
                // unambiguous and the child lookup column is indexed. No table names are assumed.
                for (child in tables) {
                    for (column in child.columns) {
                        if (column.primaryKeyOrder > 0 || !column.name.endsWith("_id", true)) continue
                        if (relationships.any { it.childTable == child.name && it.childColumn == column.name }) continue
                        val expectedParent = column.name.removeSuffix("_id").lowercase(Locale.ROOT)
                        fun singular(name: String): String {
                            val normalized = name.lowercase(Locale.ROOT)
                            return when {
                                normalized == "people" -> "person"
                                normalized.endsWith("ies") && normalized.length > 3 -> normalized.dropLast(3) + "y"
                                normalized.endsWith("s") && normalized.length > 1 -> normalized.dropLast(1)
                                else -> normalized
                            }
                        }
                        val candidates = tables.mapNotNull { parent ->
                            if (parent.name == child.name) return@mapNotNull null
                            val matchingPk = parent.columns.firstOrNull {
                                it.primaryKeyOrder > 0 && (
                                    it.name.equals(column.name, true) ||
                                        (it.name.equals("id", true) &&
                                            (parent.name.equals(expectedParent, true) ||
                                                singular(parent.name) == expectedParent ||
                                                singular(parent.name).startsWith(expectedParent + "_")))
                                )
                            }
                            matchingPk?.let { parent to it }
                        }
                        if (candidates.size == 1) {
                            val (parent, target) = candidates.single()
                            relationships += Relationship(child.name, column.name, parent.name, target.name, true)
                        }
                    }
                }
                Schema(tables, withKnownLogRelationships(tables, relationships))
            }
            schemaCache.putIfAbsent(cacheKey, inspected) ?: inspected
        }

    suspend fun firstPage(
        source: ExternalSqliteSourceEntity,
        table: String,
        passphrase: String? = null
    ): TablePage = page(source, table, Long.MIN_VALUE, passphrase)

    suspend fun nextPage(
        source: ExternalSqliteSourceEntity,
        table: String,
        afterRowId: Long,
        passphrase: String? = null
    ): TablePage = page(source, table, afterRowId, passphrase)

    private suspend fun page(
        source: ExternalSqliteSourceEntity,
        table: String,
        afterRowId: Long,
        passphrase: String?
    ): TablePage = withContext(Dispatchers.IO) {
        withHandle(source, passphrase) { db ->
            val rowIdColumn = resolveRowIdColumn(db, table)
                ?: throw IllegalArgumentException("هذا الجدول لا يملك ROWID قابلاً للوصول؛ لا يمكن استخدام Keyset Pagination.")
            val rowId = quote(rowIdColumn)
            val sql = "SELECT $rowId AS __daleel_rowid, * FROM ${quote(table)} " +
                "WHERE $rowId > ? ORDER BY $rowId LIMIT $PAGE_SIZE"
            val rows = queryRecords(db, sql, arrayOf(afterRowId.toString()), table)
            TablePage(
                rows = rows,
                nextRowId = rows.lastOrNull()?.rowId,
                hasMore = rows.size == PAGE_SIZE
            )
        }
    }

    /**
     * Performs an index-only exact/prefix lookup. A BINARY range is used instead of LIKE
     * so SQLite can keep the predicate sargable on the source's original leading index.
     */
    suspend fun searchIndexed(
        source: ExternalSqliteSourceEntity,
        schema: Schema,
        query: String,
        passphrase: String? = null,
        limit: Int = SEARCH_LIMIT,
        mode: SearchMode = SearchMode.ALL,
        exactOnly: Boolean = false
    ): List<SearchHit> = withContext(Dispatchers.IO) {
        val term = query.trim()
        if (term.isEmpty()) return@withContext emptyList()
        withHandle(source, passphrase) { db ->
            searchIndexedWithHandle(db, schema, term, limit, mode, exactOnly)
        }
    }

    /**
     * Search and load the matching row plus all indexed relationships in one read-only
     * database session. Results are deduplicated by table/row before relationship expansion.
     */
    suspend fun searchIndexedDetails(
        source: ExternalSqliteSourceEntity,
        schema: Schema,
        query: String,
        passphrase: String? = null,
        limit: Int = SEARCH_LIMIT,
        detailLimit: Int = 12,
        mode: SearchMode = SearchMode.ALL,
        exactOnly: Boolean = false
    ): List<IndexedRecordDetails> = withContext(Dispatchers.IO) {
        val term = query.trim()
        if (term.isEmpty() || limit <= 0 || detailLimit <= 0) return@withContext emptyList()
        withHandle(source, passphrase) { db ->
            searchIndexedWithHandle(db, schema, term, limit, mode, exactOnly)
                .distinctBy { it.table to it.rowId }
                .take(detailLimit)
                .mapNotNull { hit ->
                    runCatching {
                        IndexedRecordDetails(
                            hit = hit,
                            details = detailsWithHandle(db, schema, hit.table, hit.rowId)
                        )
                    }.getOrNull()
                }
        }
    }

    /**
     * Batch variant for main search: one read-only connection per source for every phone
     * normalization variant, then bounded record expansion through leading native indexes.
     */
    suspend fun searchIndexedDetailsBatch(
        source: ExternalSqliteSourceEntity,
        schema: Schema,
        queries: List<String>,
        passphrase: String? = null,
        limit: Int = SEARCH_LIMIT,
        detailLimit: Int = 8,
        maxRelatedRecords: Int = 120,
        mode: SearchMode = SearchMode.ALL,
        exactOnly: Boolean = false,
        additionalModes: Set<SearchMode> = emptySet()
    ): List<IndexedRecordDetails> = withContext(Dispatchers.IO) {
        require(limit in 1..500)
        require(detailLimit in 1..24)
        require(maxRelatedRecords in 1..MAX_RELATED_RECORDS)
        val terms = queries.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (terms.isEmpty()) return@withContext emptyList()
        withHandle(source, passphrase) { db ->
            val hits = mutableListOf<SearchHit>()
            val seenRecords = linkedSetOf<Pair<String, Long>>()
            val searchModes = (listOf(mode) + additionalModes).distinct()
            for (term in terms) {
                if (hits.size >= limit) break
                // Query each requested indexed field family in the same read-only session.
                // Interleave candidates so a popular phone column cannot consume the whole
                // result budget before IMEI/IMSI/SIM/card/device fields are considered.
                val candidatesByMode = searchModes.map { candidateMode ->
                    searchIndexedWithHandle(
                        db = db,
                        schema = schema,
                        term = term,
                        limit = limit,
                        mode = candidateMode,
                        exactOnly = exactOnly
                    )
                }
                val maximumCandidates = candidatesByMode.maxOfOrNull { it.size } ?: 0
                for (candidateIndex in 0 until maximumCandidates) {
                    candidatesByMode.forEach { candidates ->
                        if (hits.size < limit && candidateIndex < candidates.size) {
                            val candidate = candidates[candidateIndex]
                            if (seenRecords.add(candidate.table to candidate.rowId)) {
                                hits += candidate
                            }
                        }
                    }
                    if (hits.size >= limit) break
                }
            }
            hits.take(detailLimit)
                .mapNotNull { hit ->
                    runCatching {
                        IndexedRecordDetails(
                            hit = hit,
                            details = detailsWithHandle(
                                db = db,
                                schema = schema,
                                table = hit.table,
                                rowId = hit.rowId,
                                maxRelatedRecords = maxRelatedRecords
                            )
                        )
                    }.getOrNull()
                }
        }
    }

    /**
     * Exposes the planner output for tests and diagnostics. Callers can prove that a given
     * lookup uses an original SEARCH/INDEX plan before enabling that column for fast search.
     */
    suspend fun explainIndexedLookup(
        source: ExternalSqliteSourceEntity,
        schema: Schema,
        table: String,
        column: String,
        query: String,
        passphrase: String? = null,
        exactOnly: Boolean = false
    ): List<String> = withContext(Dispatchers.IO) {
        val tableInfo = schema.tables.firstOrNull { it.name == table }
            ?: throw IllegalArgumentException("الجدول غير موجود في مخطط المصدر.")
        require(column in tableInfo.indexedColumns) {
            "العمود المحدد لا يملك فهرساً أصلياً صالحاً للبحث."
        }
        val rowId = tableInfo.rowIdColumn
            ?: throw IllegalArgumentException("لا يمكن تحديد ROWID للجدول المحدد.")
        withHandle(source, passphrase) { db ->
            val predicate = if (exactOnly) {
                "${quote(column)} = ?"
            } else {
                "${quote(column)} >= ? AND ${quote(column)} < ?"
            }
            val args = if (exactOnly) {
                arrayOf(query)
            } else {
                arrayOf(query, prefixUpperBound(query))
            }
            val result = mutableListOf<String>()
            db.query(
                "EXPLAIN QUERY PLAN SELECT ${quote(rowId)}, ${quote(column)} " +
                    "FROM ${quote(table)} WHERE $predicate LIMIT 20",
                args
            ).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) result += cursor.getString(detailIndex).orEmpty()
            }
            result
        }
    }

    private fun searchIndexedWithHandle(
        db: ReadOnlyHandle,
        schema: Schema,
        term: String,
        limit: Int,
        mode: SearchMode,
        exactOnly: Boolean
    ): List<SearchHit> {
        require(limit in 1..500)
        val hits = mutableListOf<SearchHit>()
        val prefixEnd = prefixUpperBound(term)
        for (table in schema.tables) {
            if (!table.hasRowId) continue
            for (column in table.indexedColumns) {
                if (hits.size >= limit) break
                if (!mode.includes(table.name, column)) continue
                val rowIdColumn = table.rowIdColumn ?: continue
                val predicate = if (exactOnly) {
                    "${quote(column)} = ?"
                } else {
                    "${quote(column)} >= ? AND ${quote(column)} < ?"
                }
                val arguments = if (exactOnly) {
                    arrayOf(term, (limit - hits.size).toString())
                } else {
                    arrayOf(term, prefixEnd, (limit - hits.size).toString())
                }
                val sql = "SELECT ${quote(rowIdColumn)}, ${quote(column)} FROM ${quote(table.name)} " +
                    "WHERE $predicate LIMIT ?"
                try {
                    db.query(sql, arguments).use { cursor ->
                        while (cursor.moveToNext() && hits.size < limit) {
                            hits += SearchHit(
                                table = table.name,
                                rowId = cursor.getLong(0),
                                column = column,
                                value = if (cursor.isNull(1)) null else cursor.getString(1)
                            )
                        }
                    }
                } catch (_: Exception) {
                    // Missing/incompatible native indexes are skipped; no unindexed fallback exists.
                }
            }
            if (hits.size >= limit) break
        }
        return hits
    }

    /**
     * Lists columns in the requested search modes that cannot be queried by the indexed-only
     * engine. This makes a zero-result search distinguishable from a complete table scan.
     */
    fun unindexedSearchColumns(schema: Schema, modes: Set<SearchMode>): List<String> =
        schema.tables.flatMap { table ->
            table.columns.asSequence()
                .filter { column ->
                    modes.any { mode -> mode.includes(table.name, column.name) } &&
                        (!table.hasRowId || table.indexedColumns.none {
                            it.equals(column.name, ignoreCase = true)
                        })
                }
                .map { column -> "${table.name}.${column.name}" }
                .toList()
        }.distinct().sorted()

    private fun prefixUpperBound(prefix: String): String = prefix + '\uFFFF'

    suspend fun details(
        source: ExternalSqliteSourceEntity,
        schema: Schema,
        table: String,
        rowId: Long,
        passphrase: String? = null
    ): RecordDetails = withContext(Dispatchers.IO) {
        withHandle(source, passphrase) { db ->
            detailsWithHandle(db, schema, table, rowId)
        }
    }

    private fun detailsWithHandle(
        db: ReadOnlyHandle,
        schema: Schema,
        table: String,
        rowId: Long,
        maxRelatedRecords: Int = MAX_RELATED_RECORDS
    ): RecordDetails {
        val selectedTable = schema.tables.firstOrNull { it.name == table }
            ?: throw IllegalArgumentException("الجدول المحدد غير موجود في مخطط المصدر.")
        val rowIdColumn = selectedTable.rowIdColumn
            ?: throw IllegalArgumentException("هذا الجدول لا يملك ROWID قابلاً للوصول.")
        val row = queryRecords(
            db,
            "SELECT ${quote(rowIdColumn)} AS __daleel_rowid, * FROM ${quote(table)} " +
                "WHERE ${quote(rowIdColumn)} = ? LIMIT 1",
            arrayOf(rowId.toString()),
            table
        ).firstOrNull() ?: throw IllegalArgumentException("السجل المحدد لم يعد موجوداً في المصدر.")
        val sections = linkedMapOf<String, MutableList<Record>>()
        val queue = ArrayDeque<Pair<Record, Int>>()
        val visited = mutableSetOf<Pair<String, Long>>()
        queue.addLast(row to 0)
        visited.add(table to rowId)
        var relatedCount = 0
        val unavailableRelations = linkedSetOf<String>()

        while (queue.isNotEmpty() && relatedCount < maxRelatedRecords) {
            val (current, depth) = queue.removeFirst()
            if (depth >= MAX_RELATED_DEPTH) continue
            val fieldMap = current.fields.toMap()

            for (relation in schema.relationships) {
                val relatedTable: String
                val lookupColumn: String
                val lookupValue: String?
                val heading: String
                when (current.table) {
                    relation.childTable -> {
                        relatedTable = relation.parentTable
                        lookupColumn = relation.parentColumn
                        lookupValue = fieldMap[relation.childColumn]
                        heading = "${relation.childTable}.${relation.childColumn} → ${relation.parentTable}.${relation.parentColumn}"
                    }
                    relation.parentTable -> {
                        relatedTable = relation.childTable
                        lookupColumn = relation.childColumn
                        lookupValue = fieldMap[relation.parentColumn]
                        heading = "${relation.parentTable}.${relation.parentColumn} ← ${relation.childTable}.${relation.childColumn}"
                    }
                    else -> continue
                }
                if (lookupValue.isNullOrEmpty()) continue
                val relatedInfo = schema.tables.firstOrNull { it.name == relatedTable } ?: continue
                // Never fan out through an unindexed relation: that would turn one record
                // tap into a full scan of a multi-gigabyte external table. Surface the reason
                // instead of silently presenting the relationship graph as complete.
                val relatedRowIdColumn = relatedInfo.rowIdColumn
                if (relatedRowIdColumn == null) {
                    unavailableRelations += "$heading — تعذر الوصول: الجدول المرتبط لا يتيح ROWID."
                    continue
                }
                val indexedLookup = lookupColumn in relatedInfo.indexedColumns
                // Every relationship hop requires an original leading index. No table scans.
                if (!indexedLookup) {
                    unavailableRelations +=
                        "$heading — لم يُنفّذ الربط لأن $relatedTable.$lookupColumn بلا فهرس أصلي."
                    continue
                }
                val key = "$heading • ${current.table}#${current.rowId}"
                val remaining = (maxRelatedRecords - relatedCount).coerceAtLeast(0)
                if (remaining == 0) break
                val records = queryRecords(
                    db,
                    "SELECT ${quote(relatedRowIdColumn)} AS __daleel_rowid, * FROM ${quote(relatedTable)} " +
                        "WHERE ${quote(lookupColumn)} = ? ORDER BY ${quote(relatedRowIdColumn)} " +
                        "LIMIT ${minOf(RELATED_LIMIT, remaining)}",
                    arrayOf(lookupValue),
                    relatedTable
                )
                if (records.isEmpty()) {
                    unavailableRelations +=
                        "$heading — لم يُعثر على سجل مرتبط لقيمة مفتاح الربط في الجدول الأب/المرتبط."
                    continue
                }
                sections.getOrPut(key) { mutableListOf() }.addAll(records)
                for (record in records) {
                    if (visited.add(record.table to record.rowId)) {
                        queue.addLast(record to depth + 1)
                    }
                }
                relatedCount += records.size
            }
        }
        val relatedSections = sections.map { (key, records) ->
            val relationship = schema.relationships.firstOrNull { rel ->
                key.contains("${rel.childTable}.${rel.childColumn}") ||
                    key.contains("${rel.parentTable}.${rel.parentColumn}")
            } ?: schema.relationships.first()
            RelatedSection(
                title = key,
                table = records.firstOrNull()?.table.orEmpty(),
                relationship = relationship,
                records = records.distinctBy { it.table to it.rowId }
            )
        }
        return RecordDetails(row, relatedSections, unavailableRelations.toList())
    }

    private fun queryRecords(
        db: ReadOnlyHandle,
        sql: String,
        arguments: Array<String>?,
        table: String
    ): List<Record> = db.query(sql, arguments).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val fields = mutableListOf<Pair<String, String?>>()
                for (index in 1 until cursor.columnCount) {
                    fields += cursor.getColumnName(index) to
                        if (cursor.isNull(index)) null else cursor.getString(index)
                }
                add(Record(table, cursor.getLong(0), fields))
            }
        }
    }

    private fun resolveRowIdColumn(db: ReadOnlyHandle, table: String): String? {
        val definition = runCatching {
            db.query(
                "SELECT COALESCE(sql, '') FROM sqlite_master WHERE type='table' AND name = ? LIMIT 1",
                arrayOf(table)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
        }.getOrDefault("")
        if (definition.contains("WITHOUT ROWID", ignoreCase = true)) return null
        val columns = mutableSetOf<String>()
        db.query("PRAGMA table_info(${quote(table)})", null).use { cursor ->
            while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name")).lowercase(Locale.ROOT)
        }
        return listOf("rowid", "_rowid_", "oid").firstOrNull { it !in columns }
    }

    private fun estimateRows(db: ReadOnlyHandle, table: String, rowIdColumn: String?): Long? {
        if (rowIdColumn != null) {
            try {
                db.query("SELECT MAX(${quote(rowIdColumn)}) FROM ${quote(table)}", null).use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0).coerceAtLeast(0L)
                    if (cursor.moveToFirst()) return 0L
                }
            } catch (_: Exception) {
                // Fall back to sqlite_stat1 when the source does not support the rowid estimate.
            }
        }
        return runCatching {
            db.query("SELECT stat FROM sqlite_stat1 WHERE tbl = ? LIMIT 1", arrayOf(table)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).substringBefore(' ').toLongOrNull() else null
            }
        }.getOrNull()
    }

    private suspend fun <T> withHandle(
        source: ExternalSqliteSourceEntity,
        passphrase: String?,
        block: (ReadOnlyHandle) -> T
    ): T {
        val file = File(source.filePath)
        require(file.isFile && file.canRead()) { "ملف قاعدة البيانات الخارجية غير موجود أو غير قابل للقراءة." }
        val handle = if (source.encrypted) {
            require(!passphrase.isNullOrEmpty()) { "أدخل كلمة مرور قاعدة البيانات المشفرة لفتح المستعرض." }
            System.loadLibrary("sqlcipher")
            val db = CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase.toByteArray(Charsets.UTF_8),
                null,
                CipherSQLiteDatabase.OPEN_READONLY or CipherSQLiteDatabase.NO_LOCALIZED_COLLATORS,
                null
            )
            db.rawQuery("PRAGMA query_only=ON", null).use { }
            ReadOnlyHandle({ sql, args -> db.rawQuery(sql, args) }, { db.close() })
        } else {
            val db = FrameworkSQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                FrameworkSQLiteDatabase.OPEN_READONLY or FrameworkSQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            db.rawQuery("PRAGMA query_only=ON", null).use { }
            ReadOnlyHandle({ sql, args -> db.rawQuery(sql, args) }, { db.close() })
        }
        return try {
            block(handle)
        } finally {
            handle.close()
        }
    }

    /**
     * Explicitly link the non-standard keys found in real logsdb exports. Links are
     * registered only when the source schema contains both named tables and columns.
     */
    private fun withKnownLogRelationships(
        tables: List<TableInfo>,
        discovered: Set<Relationship>
    ): List<Relationship> {
        val result = discovered.toMutableList()
        fun findTable(name: String): TableInfo? =
            tables.firstOrNull { it.name.equals(name, ignoreCase = true) }
        fun add(childName: String, childColumnName: String, parentName: String, parentColumnName: String) {
            val child = findTable(childName) ?: return
            val parent = findTable(parentName) ?: return
            val childColumn = child.columns.firstOrNull { it.name.equals(childColumnName, true) } ?: return
            val parentColumn = parent.columns.firstOrNull { it.name.equals(parentColumnName, true) } ?: return
            if (result.none {
                    it.childTable.equals(child.name, true) &&
                        it.childColumn.equals(childColumn.name, true) &&
                        it.parentTable.equals(parent.name, true) &&
                        it.parentColumn.equals(parentColumn.name, true)
                }) {
                result += Relationship(
                    childTable = child.name,
                    childColumn = childColumn.name,
                    parentTable = parent.name,
                    parentColumn = parentColumn.name,
                    inferred = true
                )
            }
        }
        add("contacts_nambers", "row_data_id", "rowdata", "id")
        add("contacts_nambers2", "row_data_id", "rowdata", "id")
        add("nambers_logs", "row_data_id", "rowdata", "id")
        add("search_logs", "row_data_id", "rowdata", "id")
        add("sources_data", "rource_code", "sources", "source_code")
        return result
    }

    private fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""

    const val PAGE_SIZE = 100
    const val SEARCH_LIMIT = 100
    const val RELATED_LIMIT = 100
    const val MAX_RELATED_RECORDS = 500
    const val MAX_RELATED_DEPTH = 3
}
