package com.example.domain.importer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase as FrameworkSQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import java.security.SecureRandom
import java.io.File
import com.example.domain.normalization.ArabicNormalizer

/** Bounded, read-only lookup against an external SQLite source. */
object SqliteSourceSearchEngine {
    enum class MatchMode { EXACT, PREFIX }
    data class SourceIndexInfo(val name: String, val isUnique: Boolean, val columns: List<String>, val origin: String)
    data class SourceLookupRow(val rowId: Long, val name: String, val value: String)
    data class SourceLookupPage(
        val rows: List<SourceLookupRow>,
        val nextAfterRowId: Long?,
        val queryPlan: List<String>,
        val usesIndex: Boolean
    )
    internal data class Reader(val query: (String, Array<String>?) -> Cursor, val close: () -> Unit) : AutoCloseable {
        override fun close() = close.invoke()
    }

    /** Reads table schema only; it never scans table records. */
    fun inspectTableColumns(file: File, tableName: String, passphrase: String? = null): Set<String> =
        withReader(file, passphrase) { reader ->
            val columns = linkedSetOf<String>()
            reader.query("PRAGMA table_info(${quoteIdentifier(tableName)})", null).use { cursor ->
                val index = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) columns += cursor.getString(index)
            }
            require(columns.isNotEmpty()) { "جدول المصدر غير موجود: $tableName" }
            columns
        }

    data class SourceStatistics(val rowCount: Long, val nonEmptyNameCount: Long, val nonEmptyPhoneCount: Long)

    /** Counts source rows and populated name/phone cells without modifying the source. */
    fun readSourceStatistics(
        file: File,
        tableName: String,
        nameColumn: String,
        phoneColumn: String,
        passphrase: String? = null
    ): SourceStatistics = readSourceStatistics(file, tableName, nameColumn, listOf(phoneColumn), passphrase)

    /**
     * Counts every populated cell across the selected phone columns. A row containing two
     * numbers contributes two, matching the multi-phone-column search mapping.
     */
    fun readSourceStatistics(
        file: File,
        tableName: String,
        nameColumn: String,
        phoneColumns: List<String>,
        passphrase: String? = null
    ): SourceStatistics {
        val distinctPhoneColumns = phoneColumns.distinct()
        require(distinctPhoneColumns.isNotEmpty()) { "يجب تحديد عمود رقم واحد على الأقل." }
        return withReader(file, passphrase) { reader ->
            val table = quoteIdentifier(tableName)
            val name = quoteIdentifier(nameColumn)
            val phoneCounts = distinctPhoneColumns.joinToString(" + ") { column ->
                val phone = quoteIdentifier(column)
                "COALESCE(SUM(CASE WHEN $phone IS NOT NULL AND TRIM(CAST($phone AS TEXT)) <> '' THEN 1 ELSE 0 END), 0)"
            }
            val sql = "SELECT COUNT(*), " +
                "COALESCE(SUM(CASE WHEN $name IS NOT NULL AND TRIM(CAST($name AS TEXT)) <> '' THEN 1 ELSE 0 END), 0), " +
                "$phoneCounts FROM $table"
            reader.query(sql, null).use { cursor ->
                check(cursor.moveToFirst()) { "تعذر قراءة إحصاءات قاعدة البيانات." }
                SourceStatistics(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2))
            }
        }
    }

    fun inspectIndexes(file: File, tableName: String, passphrase: String? = null): List<SourceIndexInfo> =
        withReader(file, passphrase) { reader ->
            val result = mutableListOf<SourceIndexInfo>()
            reader.query("PRAGMA index_list(${quoteIdentifier(tableName)})", null).use { cursor ->
                val ni = cursor.getColumnIndex("name")
                val ui = cursor.getColumnIndex("unique")
                val oi = cursor.getColumnIndex("origin")
                val pi = cursor.getColumnIndex("partial")
                while (cursor.moveToNext()) {
                    // Partial indexes are not general-purpose lookup indexes unless the
                    // query proves their WHERE predicate. This engine deliberately does not.
                    if (pi >= 0 && cursor.getInt(pi) != 0) continue
                    val indexName = cursor.getString(ni) ?: continue
                    val columns = mutableListOf<String>()
                    var expressionIndex = false
                    reader.query("PRAGMA index_info(${quoteIdentifier(indexName)})", null).use { c ->
                        val ci = c.getColumnIndex("name")
                        while (c.moveToNext()) {
                            val column = c.getString(ci)
                            if (column == null) expressionIndex = true else columns += column
                        }
                    }
                    if (expressionIndex || columns.isEmpty()) continue
                    result += SourceIndexInfo(indexName, ui >= 0 && cursor.getInt(ui) != 0, columns,
                        if (oi >= 0) cursor.getString(oi).orEmpty() else "")
                }
            }
            result
        }

    data class IndexBuildRow(
        val rowId: Long,
        val phoneValue: String?,
        val nameValue: String?,
        /** Opaque, lossless-enough textual primary-key token used for resumable sidecar scans. */
        val sourceKey: String
    )

    private data class SourceKeySpec(
        val rowIdExpression: String?,
        val primaryKeyColumns: List<String>,
        val primaryKeyTypes: List<String>
    ) {
        val usesRowId: Boolean get() = rowIdExpression != null
    }

    /**
     * Bounded keyset scanner. It supports ordinary rowid tables and WITHOUT ROWID tables
     * with one or more TEXT/INTEGER/REAL/NUMERIC primary-key columns. BLOB keys are rejected
     * explicitly because a textual cursor token cannot preserve their byte representation.
     */
    class IndexBuildScanner internal constructor(
        private val reader: Reader,
        tableName: String,
        valueColumn: String,
        nameColumn: String? = null
    ) : AutoCloseable {
        private val spec = SqliteSourceSearchEngine.resolveSourceKeySpec(reader, tableName)
        private val table = SqliteSourceSearchEngine.quoteIdentifier(tableName)
        private val value = SqliteSourceSearchEngine.quoteIdentifier(valueColumn)
        private val name = SqliteSourceSearchEngine.quoteIdentifier(nameColumn ?: valueColumn)
        /**
         * Progress needs only COUNT(*), so name-sidecar builds avoid an extra aggregate scan.
         * Phone indexing may request the detailed statistics separately; keep that work lazy.
         */
        private val sourceStatisticsLazy = lazy {
            reader.query(
                "SELECT COUNT(*), " +
                    "COALESCE(SUM(CASE WHEN $name IS NOT NULL AND TRIM(CAST($name AS TEXT)) <> '' THEN 1 ELSE 0 END), 0), " +
                    "COALESCE(SUM(CASE WHEN $value IS NOT NULL AND TRIM(CAST($value AS TEXT)) <> '' THEN 1 ELSE 0 END), 0) " +
                    "FROM $table",
                null
            ).use { cursor ->
                check(cursor.moveToFirst()) { "تعذر قراءة إحصاءات قاعدة البيانات." }
                SourceStatistics(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2))
            }
        }
        val sourceStatistics: SourceStatistics get() = sourceStatisticsLazy.value
        val totalRows: Long
            get() = if (sourceStatisticsLazy.isInitialized()) {
                sourceStatisticsLazy.value.rowCount
            } else {
                reader.query("SELECT COUNT(*) FROM $table", null).use { cursor ->
                    check(cursor.moveToFirst()) { "تعذر قراءة إجمالي صفوف قاعدة البيانات." }
                    cursor.getLong(0)
                }
            }

        fun nextPage(
            afterRowId: Long?,
            pageSize: Int = 1000,
            afterSourceKey: String? = null
        ): List<IndexBuildRow> {
            require(pageSize in 1..50_000)
            val rows = ArrayList<IndexBuildRow>(pageSize)
            if (spec.usesRowId) {
                val rowId = spec.rowIdExpression!!
                val where = if (afterRowId == null) "" else " WHERE $rowId > ?"
                val args = if (afterRowId == null) null else arrayOf(afterRowId.toString())
                val sql = "SELECT $rowId AS __daleel_rowid, $name, $value FROM $table$where ORDER BY $rowId LIMIT $pageSize"
                reader.query(sql, args).use { cursor ->
                    val rowIndex = cursor.getColumnIndexOrThrow("__daleel_rowid")
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(rowIndex)
                        rows += IndexBuildRow(id, if (cursor.isNull(2)) null else cursor.getString(2), if (cursor.isNull(1)) null else cursor.getString(1), "r:$id")
                    }
                }
                return rows
            }

            val columns = spec.primaryKeyColumns.map(SqliteSourceSearchEngine::quoteIdentifier)
            val afterValues = afterSourceKey?.let(SqliteSourceSearchEngine::decodeSourceKey)
            require(afterValues == null || afterValues.size == columns.size) {
                "نقطة استئناف المفتاح الأساسي لا تطابق مخطط الجدول."
            }
            val where = if (afterValues == null) "" else
                " WHERE " + SqliteSourceSearchEngine.keysetPredicate(columns)
            val args = afterValues?.let { SqliteSourceSearchEngine.keysetArguments(it) }
            val projection = (columns + name + value).joinToString(", ")
            val sql = "SELECT $projection FROM $table$where ORDER BY ${columns.joinToString(", ")} LIMIT $pageSize"
            reader.query(sql, args).use { cursor ->
                var sequence = afterRowId ?: 0L
                while (cursor.moveToNext()) {
                    val keyValues = columns.indices.map { index ->
                        if (cursor.isNull(index)) "" else cursor.getString(index).orEmpty()
                    }
                    sequence++
                    rows += IndexBuildRow(
                        sequence,
                        if (cursor.isNull(columns.size + 1)) null else cursor.getString(columns.size + 1),
                        if (cursor.isNull(columns.size)) null else cursor.getString(columns.size),
                        SqliteSourceSearchEngine.encodeSourceKey(keyValues)
                    )
                }
            }
            return rows
        }

        override fun close() = reader.close()
    }

    /** Opens the read-only source once and keeps the connection for the complete scan. */
    fun openIndexBuildScanner(
        file: File,
        tableName: String,
        valueColumn: String,
        passphrase: String? = null,
        nameColumn: String? = null
    ): IndexBuildScanner {
        val reader = openReader(file, passphrase)
        return try {
            IndexBuildScanner(reader, tableName, valueColumn, nameColumn)
        } catch (error: Throwable) {
            reader.close()
            throw error
        }
    }

    fun readIndexBuildPage(
        file: File,
        tableName: String,
        valueColumn: String,
        afterRowId: Long?,
        pageSize: Int = 1000,
        passphrase: String? = null,
        afterSourceKey: String? = null
    ): List<IndexBuildRow> = openIndexBuildScanner(file, tableName, valueColumn, passphrase).use {
        it.nextPage(afterRowId, pageSize, afterSourceKey)
    }

    data class SourceValueMatch(val name: String, val value: String)
    data class SourceValueSearchResult(
        val rows: List<SourceValueMatch>,
        val queryPlan: List<String>,
        val usesIndex: Boolean
    )

    /**
     * Bounded indexed prefix lookup that does not assume a rowid exists.
     * This supports WITHOUT ROWID sources while refusing an accidental full-table scan.
     */
    fun searchPrefixValues(
        file: File,
        tableName: String,
        matchColumn: String,
        nameColumn: String,
        valueColumn: String,
        queryText: String,
        limit: Int = 100,
        expectedIndexNames: Set<String>,
        passphrase: String? = null
    ): SourceValueSearchResult {
        require(queryText.isNotEmpty()) { "نص البحث فارغ" }
        require(limit in 1..500) { "حد البحث يجب أن يكون بين 1 و 500" }
        val upper = prefixUpperBound(queryText)
            ?: throw IllegalArgumentException("تعذر إنشاء حد أعلى لبادئة البحث.")
        return withReader(file, passphrase) { reader ->
            val table = quoteIdentifier(tableName)
            val match = quoteIdentifier(matchColumn)
            val name = quoteIdentifier(nameColumn)
            val value = quoteIdentifier(valueColumn)
            val sql = "SELECT $name, $value FROM $table " +
                "WHERE $match >= ? AND $match < ? ORDER BY $match COLLATE BINARY LIMIT $limit"
            val args = arrayOf(queryText, upper)
            val plan = explain(reader, sql, args)
            require(expectedIndexNames.isNotEmpty()) {
                "لم يُحدد أي فهرس معروف لعمود الاسم؛ أُوقف البحث الآمن."
            }
            val usesExpectedIndex = plan.any { detail ->
                expectedIndexNames.any { indexName ->
                    val escaped = Regex.escape(indexName)
                    Regex("""\bUSING\s+(?:COVERING\s+)?INDEX\s+$escaped(?:\s|$)""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(detail)
                }
            }
            require(usesExpectedIndex) {
                "أُوقف البحث الآمن لأن SQLite لم يستخدم فهرساً معروفاً يبدأ بعمود الاسم؛ لن يتم فحص الجدول كاملاً."
            }
            val rows = ArrayList<SourceValueMatch>(minOf(limit, 256))
            reader.query(sql, args).use { cursor ->
                while (cursor.moveToNext()) {
                    rows += SourceValueMatch(
                        if (cursor.isNull(0)) "" else cursor.getString(0).orEmpty(),
                        if (cursor.isNull(1)) "" else cursor.getString(1).orEmpty()
                    )
                }
            }
            SourceValueSearchResult(rows, plan, usesExpectedIndex)
        }
    }


    /**
     * Resolves normalized Arabic name prefixes through a separate, indexed sidecar.
     * Only source row references and normalized keys live in the sidecar; original names and
     * phone values are fetched from the read-only source in bounded key batches.
     */
    fun searchNamesUsingAuxiliaryIndex(
        file: File,
        sidecarFile: File,
        sidecarPassphrase: ByteArray,
        tableName: String,
        nameColumn: String,
        valueColumn: String,
        queryText: String,
        limit: Int = 100,
        passphrase: String? = null
    ): SourceValueSearchResult {
        require(limit in 1..500) { "حد البحث يجب أن يكون بين 1 و 500" }
        require(sidecarFile.isFile && sidecarFile.canRead()) { "فهرس الأسماء المساعد غير موجود." }
        System.loadLibrary("sqlcipher")
        val normalizedQuery = ArabicNormalizer.normalize(queryText)
        if (normalizedQuery.isEmpty()) return SourceValueSearchResult(emptyList(), emptyList(), true)
        val condensedQuery = ArabicNormalizer.condense(normalizedQuery)
        val queryTokens = normalizedQuery.split(' ').filter { it.isNotBlank() }.distinct()
        // Multi-token queries must use the intersection path exclusively. Mixing prefix
        // candidates into that result would incorrectly admit names containing only one term.
        val prefixes = if (queryTokens.size > 1) emptyList() else buildList {
            add("normalized_name" to normalizedQuery)
            if (condensedQuery.isNotEmpty() && condensedQuery != normalizedQuery) {
                add("condensed_name" to condensedQuery)
            }
        }
        val candidateKeys = linkedMapOf<Long, String>()
        val queryPlans = mutableListOf<String>()
        CipherSQLiteDatabase.openDatabase(
            sidecarFile.absolutePath, sidecarPassphrase, null,
            CipherSQLiteDatabase.OPEN_READONLY or CipherSQLiteDatabase.NO_LOCALIZED_COLLATORS, null
        ).use { indexDb ->
            prefixes.forEach { (column, prefix) ->
                val upper = prefixUpperBound(prefix)
                    ?: throw IllegalArgumentException("تعذر إنشاء حد أعلى لبادئة الاسم.")
                val indexName = if (column == "normalized_name") {
                    "idx_name_normalized_rowid"
                } else {
                    "idx_name_condensed_rowid"
                }
                val sql = "SELECT source_rowid, source_key FROM name_row_index " +
                    "WHERE $column >= ? AND $column < ? " +
                    "ORDER BY $column COLLATE BINARY, source_rowid LIMIT $limit"
                val args = arrayOf(prefix, upper)
                val plan = mutableListOf<String>()
                indexDb.rawQuery("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
                    val detail = cursor.getColumnIndex("detail")
                    while (cursor.moveToNext()) plan += cursor.getString(detail).orEmpty()
                }
                val usesExpectedIndex = plan.any { detail ->
                    Regex(
                        """\bUSING\s+(?:COVERING\s+)?INDEX\s+${Regex.escape(indexName)}(?:\s|$)""",
                        RegexOption.IGNORE_CASE
                    ).containsMatchIn(detail)
                }
                require(usesExpectedIndex) {
                    "أُوقف البحث لأن فهرس الأسماء المساعد لم يستخدم فهرسه المتوقع؛ لن يتم فحصه كاملاً."
                }
                queryPlans += plan
                indexDb.rawQuery(sql, args).use { cursor ->
                    while (cursor.moveToNext() && candidateKeys.size < limit) {
                        candidateKeys.putIfAbsent(cursor.getLong(0), cursor.getString(1))
                    }
                }
                if (candidateKeys.size >= limit) return@forEach
            }
        }

        // Build a small set of typo-tolerant token variants from the trigram B-tree.
        // Candidate generation is bounded and never scans the token dictionary or source DB.
        val tokenVariants = linkedMapOf<String, List<String>>()
        if (queryTokens.isNotEmpty()) {
            CipherSQLiteDatabase.openDatabase(
                sidecarFile.absolutePath, sidecarPassphrase, null,
                CipherSQLiteDatabase.OPEN_READONLY or CipherSQLiteDatabase.NO_LOCALIZED_COLLATORS, null
            ).use { indexDb ->
                val hasTrigramIndex = indexDb.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='name_token_trigram' LIMIT 1",
                    null
                ).use { it.moveToFirst() }
                queryTokens.forEach { queryToken ->
                    val variants = linkedSetOf(queryToken)
                    // Do not broaden a correctly spelled token into nearby words.
                    // Fuzzy expansion is only a fallback when the exact token is absent.
                    val hasExactToken = indexDb.rawQuery(
                        "SELECT 1 FROM name_token_dictionary WHERE token = ? LIMIT 1",
                        arrayOf(queryToken)
                    ).use { it.moveToFirst() }
                    if (queryTokens.size > 1 && !hasExactToken &&
                        queryToken.length >= 3 && hasTrigramIndex) {
                        val trigrams = ArabicNormalizer.characterTrigrams(queryToken).toList()
                        if (trigrams.isNotEmpty()) {
                            val placeholders = trigrams.joinToString(",") { "?" }
                            val candidateSql =
                                "SELECT token, COUNT(*) AS overlap FROM name_token_trigram " +
                                    "WHERE trigram IN ($placeholders) GROUP BY token " +
                                    "HAVING COUNT(*) >= 1 ORDER BY overlap DESC, token LIMIT 64"
                            val candidateArgs = trigrams.toTypedArray()
                            val plan = mutableListOf<String>()
                            indexDb.rawQuery("EXPLAIN QUERY PLAN $candidateSql", candidateArgs).use { cursor ->
                                val detail = cursor.getColumnIndex("detail")
                                while (cursor.moveToNext()) plan += cursor.getString(detail).orEmpty()
                            }
                            val usesTrigramIndex = plan.any { detail ->
                                detail.contains("SEARCH name_token_trigram USING PRIMARY KEY", ignoreCase = true) ||
                                    detail.contains("USING PRIMARY KEY (trigram=?", ignoreCase = true)
                            }
                            require(usesTrigramIndex) {
                                "أُوقف البحث التقريبي لأن فهرس الثلاثيات لم يستخدم مفتاحه الأساسي."
                            }
                            queryPlans += plan
                            val ranked = mutableListOf<Pair<String, Double>>()
                            indexDb.rawQuery(candidateSql, candidateArgs).use { cursor ->
                                while (cursor.moveToNext()) {
                                    val candidate = cursor.getString(0).orEmpty()
                                    val maxLengthDelta = if (queryToken.length <= 5) 1 else 2
                                    if (kotlin.math.abs(candidate.length - queryToken.length) > maxLengthDelta) continue
                                    val trigramScore = ArabicNormalizer.trigramSimilarity(queryToken, candidate)
                                    val editScore = ArabicNormalizer.levenshteinSimilarity(queryToken, candidate)
                                    if (trigramScore >= 0.30 && editScore >= 0.66) {
                                        ranked += candidate to (trigramScore * 0.55 + editScore * 0.45)
                                    }
                                }
                            }
                            ranked.sortedByDescending { it.second }.take(8).forEach { variants += it.first }
                        }
                    }
                    tokenVariants[queryToken] = variants.toList()
                }
            }
        }

        // Intersect per-query-token postings. Each query term may match its exact/prefix
        // token or one of at most eight high-confidence trigram-derived typo candidates.
        if (queryTokens.isNotEmpty() && candidateKeys.size < limit) {
            val unionParts = mutableListOf<String>()
            val tokenArgsList = mutableListOf<String>()
            queryTokens.forEachIndexed { index, queryToken ->
                tokenVariants[queryToken].orEmpty().forEach { variant ->
                    val upper = prefixUpperBound(variant)
                        ?: throw IllegalArgumentException("تعذر إنشاء حد أعلى لكلمة البحث.")
                    unionParts +=
                        "SELECT source_rowid, source_key, $index AS query_token FROM name_token_index " +
                            "WHERE token >= ? AND token < ?"
                    tokenArgsList += variant
                    tokenArgsList += upper
                }
            }
            val unionSql = unionParts.joinToString(" UNION ALL ")
            val tokenArgs = tokenArgsList.toTypedArray()
            val tokenSql = "SELECT source_rowid, source_key FROM ($unionSql) " +
                "GROUP BY source_rowid, source_key " +
                "HAVING COUNT(DISTINCT query_token) = ${queryTokens.size} " +
                "ORDER BY source_rowid LIMIT $limit"
            CipherSQLiteDatabase.openDatabase(
                sidecarFile.absolutePath, sidecarPassphrase, null,
                CipherSQLiteDatabase.OPEN_READONLY or CipherSQLiteDatabase.NO_LOCALIZED_COLLATORS, null
            ).use { indexDb ->
                val plan = mutableListOf<String>()
                indexDb.rawQuery("EXPLAIN QUERY PLAN $tokenSql", tokenArgs).use { cursor ->
                    val detail = cursor.getColumnIndex("detail")
                    while (cursor.moveToNext()) plan += cursor.getString(detail).orEmpty()
                }
                val usesTokenIndex = plan.any { detail ->
                    detail.contains("SEARCH name_token_index USING PRIMARY KEY", ignoreCase = true) ||
                        Regex(
                            """\bUSING\s+(?:COVERING\s+)?INDEX\s+idx_name_token_rowid(?:\s|$)""",
                            RegexOption.IGNORE_CASE
                        ).containsMatchIn(detail)
                }
                require(usesTokenIndex) {
                    "أُوقف البحث لأن فهرس الكلمات المساعد لم يستخدم فهرسه المتوقع."
                }
                queryPlans += plan
                indexDb.rawQuery(tokenSql, tokenArgs).use { cursor ->
                    while (cursor.moveToNext() && candidateKeys.size < limit) {
                        candidateKeys.putIfAbsent(cursor.getLong(0), cursor.getString(1))
                    }
                }
            }
        }
        if (candidateKeys.isEmpty()) return SourceValueSearchResult(emptyList(), queryPlans, true)

        return withReader(file, passphrase) { reader ->
            val keySpec = resolveSourceKeySpec(reader, tableName)
            val table = quoteIdentifier(tableName)
            val name = quoteIdentifier(nameColumn)
            val value = quoteIdentifier(valueColumn)
            val keyColumns = if (keySpec.usesRowId) {
                listOf(keySpec.rowIdExpression!!)
            } else {
                keySpec.primaryKeyColumns.map(::quoteIdentifier)
            }
            val valuesByKey = HashMap<String, SourceValueMatch>(candidateKeys.size)
            val maxKeysPerQuery = if (keySpec.usesRowId) 900 else minOf(64, maxOf(1, 900 / keyColumns.size))
            candidateKeys.entries.toList().chunked(maxKeysPerQuery).forEach { chunk ->
                if (keySpec.usesRowId) {
                    val ids = chunk.map { decodeSourceKey(it.value).single() }
                    val placeholders = ids.joinToString(",") { "?" }
                    val expression = keyColumns.single()
                    reader.query(
                        "SELECT $expression, $name, $value FROM $table WHERE $expression IN ($placeholders)",
                        ids.toTypedArray()
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            val sourceKey = "r:${cursor.getString(0).orEmpty()}"
                            valuesByKey[sourceKey] = SourceValueMatch(
                                if (cursor.isNull(1)) "" else cursor.getString(1).orEmpty(),
                                if (cursor.isNull(2)) "" else cursor.getString(2).orEmpty()
                            )
                        }
                    }
                } else {
                    val predicates = ArrayList<String>(chunk.size)
                    val args = ArrayList<String>(chunk.size * keyColumns.size)
                    chunk.forEach { (_, encodedKey) ->
                        val keyValues = decodeSourceKey(encodedKey)
                        require(keyValues.size == keyColumns.size) {
                            "مفتاح فهرس الأسماء لا يطابق مخطط المصدر؛ أعد بناء الفهرس."
                        }
                        predicates += "(" + keyColumns.joinToString(" AND ") { "$it = ?" } + ")"
                        args.addAll(keyValues)
                    }
                    val projection = keyColumns.joinToString(", ") + ", $name, $value"
                    reader.query(
                        "SELECT $projection FROM $table WHERE ${predicates.joinToString(" OR ")}",
                        args.toTypedArray()
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            val keyValues = keyColumns.indices.map { index ->
                                if (cursor.isNull(index)) "" else cursor.getString(index).orEmpty()
                            }
                            valuesByKey[encodeSourceKey(keyValues)] = SourceValueMatch(
                                if (cursor.isNull(keyColumns.size)) "" else cursor.getString(keyColumns.size).orEmpty(),
                                if (cursor.isNull(keyColumns.size + 1)) "" else cursor.getString(keyColumns.size + 1).orEmpty()
                            )
                        }
                    }
                }
            }
            val rows = candidateKeys.values.mapNotNull(valuesByKey::get).take(limit)
            SourceValueSearchResult(rows, queryPlans, true)
        }
    }

    data class SourceNameFrequency(val name: String, val occurrences: Long)

    /**
     * Exact lookup for logical multi-table mappings. Every participating join edge must have
     * a native leading B-tree index in the source database. INDEXED BY plus EXPLAIN checks
     * prevents SQLite from silently falling back to a table scan or an automatic index.
     */
    fun exactMappingNameFrequencies(
        file: File,
        config: SqliteMappingConfig,
        phoneColumn: String,
        queryText: String,
        limit: Int = 100,
        passphrase: String? = null
    ): List<SourceNameFrequency> {
        require(queryText.isNotEmpty())
        require(limit > 0)
        require(phoneColumn in config.phoneColumns)
        if (config.joinMode == SqliteJoinMode.SINGLE_TABLE) {
            return exactNameFrequencies(
                file, config.namesTable, config.nameColumn, phoneColumn,
                queryText, limit, passphrase, requireIndex = true
            )
        }
        return withReader(file, passphrase) { reader ->
            val namesTable = quoteIdentifier(config.namesTable)
            val nameColumn = quoteIdentifier(config.nameColumn)
            val phonesTableName = config.phonesTable
                ?: throw IllegalArgumentException("جدول الأرقام غير محدد.")
            val phonesTable = quoteIdentifier(phonesTableName)
            val phone = quoteIdentifier(phoneColumn)
            val phoneIndexHint = indexHint(reader, phonesTableName, phoneColumn)
            val namesKey = config.namesJoinKeyColumn
                ?: throw IllegalArgumentException("مفتاح ربط الأسماء غير محدد.")
            val phonesKey = config.phonesJoinKeyColumn
                ?: throw IllegalArgumentException("مفتاح ربط الأرقام غير محدد.")
            val namesKeyIndexHint = indexHint(reader, config.namesTable, namesKey)
            val phonesKeyColumn = quoteIdentifier(phonesKey)

            val fromAndJoins = when (config.joinMode) {
                SqliteJoinMode.SINGLE_TABLE -> error("handled above")
                SqliteJoinMode.ONE_TO_MANY -> {
                    "FROM $phonesTable AS p$phoneIndexHint " +
                    "JOIN $namesTable AS n$namesKeyIndexHint " +
                    "ON p.$phonesKeyColumn = n.${quoteIdentifier(namesKey)}"
                }
                SqliteJoinMode.MANY_TO_MANY -> {
                    val bridgeName = config.bridgeTable
                        ?: throw IllegalArgumentException("جدول الربط الوسيط غير محدد.")
                    val bridgeNames = config.bridgeToNamesColumn
                        ?: throw IllegalArgumentException("عمود ربط الأسماء في الجدول الوسيط غير محدد.")
                    val bridgePhones = config.bridgeToPhonesColumn
                        ?: throw IllegalArgumentException("عمود ربط الأرقام في الجدول الوسيط غير محدد.")
                    val bridgePhoneIndexHint = indexHint(reader, bridgeName, bridgePhones)
                    // Phone lookup starts from the bridge phone-key index, then probes
                    // the names table through its own indexed join key.
                    val bridge = quoteIdentifier(bridgeName)
                    val bridgePhoneCol = quoteIdentifier(bridgePhones)
                    val bridgeNameCol = quoteIdentifier(bridgeNames)
                    "FROM $phonesTable AS p$phoneIndexHint " +
                    "JOIN $bridge AS b$bridgePhoneIndexHint " +
                    "ON p.$phonesKeyColumn = b.$bridgePhoneCol " +
                    "JOIN $namesTable AS n$namesKeyIndexHint " +
                    "ON b.$bridgeNameCol = n.${quoteIdentifier(namesKey)}"
                }
            }
            val sql = """
                SELECT CAST(n.$nameColumn AS TEXT) AS __daleel_name, COUNT(*) AS __daleel_count
                $fromAndJoins
                WHERE p.$phone = ?
                GROUP BY n.$nameColumn
                ORDER BY __daleel_count DESC, __daleel_name COLLATE BINARY
                LIMIT $limit
            """.trimIndent()
            val plan = explain(reader, sql, arrayOf(queryText))
            val requiredAliases = if (config.joinMode == SqliteJoinMode.ONE_TO_MANY) {
                setOf("p", "n")
            } else {
                setOf("p", "b", "n")
            }
            requiredAliases.forEach { alias ->
                require(plan.any { detail ->
                    Regex("""\bSEARCH\s+$alias\s+USING\s+(?:(?:COVERING\s+)?INDEX|INTEGER PRIMARY KEY)\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(detail)
                }) {
                    "أوقف البحث لأن SQLite لم يستخدم فهرساً أصلياً في مسار الربط ($alias)؛ لن يتم فحص جدول كامل."
                }
            }
            val rows = mutableListOf<SourceNameFrequency>()
            reader.query(sql, arrayOf(queryText)).use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("__daleel_name")
                val countIndex = cursor.getColumnIndexOrThrow("__daleel_count")
                while (cursor.moveToNext()) {
                    rows += SourceNameFrequency(cursor.getString(nameIndex).orEmpty(), cursor.getLong(countIndex))
                }
            }
            rows
        }
    }

    /**
     * Indexed prefix search over logical mappings. The name index drives the lookup;
     * every join key is also required to have a native leading index.
     */
    fun searchMappingNamePrefixValues(
        file: File,
        config: SqliteMappingConfig,
        phoneColumn: String,
        queryText: String,
        limit: Int = 100,
        passphrase: String? = null
    ): SourceValueSearchResult {
        require(queryText.isNotEmpty())
        require(limit in 1..500)
        require(phoneColumn in config.phoneColumns)
        if (config.joinMode == SqliteJoinMode.SINGLE_TABLE) {
            val indexes = inspectIndexes(file, config.namesTable, passphrase)
                .filter { it.columns.firstOrNull().equals(config.nameColumn, true) }
                .map { it.name }.toSet()
            return searchPrefixValues(
                file, config.namesTable, config.nameColumn, config.nameColumn,
                phoneColumn, queryText, limit, indexes, passphrase
            )
        }
        val upper = prefixUpperBound(queryText)
            ?: throw IllegalArgumentException("تعذر إنشاء حد أعلى لبادئة البحث.")
        return withReader(file, passphrase) { reader ->
            val namesTable = quoteIdentifier(config.namesTable)
            val nameColumn = quoteIdentifier(config.nameColumn)
            val nameIndexHint = indexHint(reader, config.namesTable, config.nameColumn)
            val namesKey = config.namesJoinKeyColumn
                ?: throw IllegalArgumentException("مفتاح ربط الأسماء غير محدد.")
            val phonesTableName = config.phonesTable
                ?: throw IllegalArgumentException("جدول الأرقام غير محدد.")
            val phonesTable = quoteIdentifier(phonesTableName)
            val phonesKey = config.phonesJoinKeyColumn
                ?: throw IllegalArgumentException("مفتاح ربط الأرقام غير محدد.")
            val phonesKeyIndexHint = indexHint(reader, phonesTableName, phonesKey)
            val phone = quoteIdentifier(phoneColumn)
            val namesKeyColumn = quoteIdentifier(namesKey)
            val fromAndJoins = when (config.joinMode) {
                SqliteJoinMode.SINGLE_TABLE -> error("handled above")
                SqliteJoinMode.ONE_TO_MANY ->
                    "FROM $namesTable AS n$nameIndexHint " +
                    "JOIN $phonesTable AS p$phonesKeyIndexHint " +
                    "ON n.$namesKeyColumn = p.${quoteIdentifier(phonesKey)}"
                SqliteJoinMode.MANY_TO_MANY -> {
                    val bridgeName = config.bridgeTable
                        ?: throw IllegalArgumentException("جدول الربط الوسيط غير محدد.")
                    val bridgeNames = config.bridgeToNamesColumn
                        ?: throw IllegalArgumentException("عمود ربط الأسماء غير محدد.")
                    val bridgePhones = config.bridgeToPhonesColumn
                        ?: throw IllegalArgumentException("عمود ربط الأرقام غير محدد.")
                    val bridgeNameIndexHint = indexHint(reader, bridgeName, bridgeNames)
                    val bridge = quoteIdentifier(bridgeName)
                    val bridgeNameColumn = quoteIdentifier(bridgeNames)
                    val bridgePhoneColumn = quoteIdentifier(bridgePhones)
                    "FROM $namesTable AS n$nameIndexHint " +
                    "JOIN $bridge AS b$bridgeNameIndexHint " +
                    "ON n.$namesKeyColumn = b.$bridgeNameColumn " +
                    "JOIN $phonesTable AS p$phonesKeyIndexHint " +
                    "ON b.$bridgePhoneColumn = p.${quoteIdentifier(phonesKey)}"
                }
            }
            val sql = """
                SELECT CAST(n.$nameColumn AS TEXT) AS __daleel_name, CAST(p.$phone AS TEXT) AS __daleel_phone
                $fromAndJoins
                WHERE n.$nameColumn >= ? AND n.$nameColumn < ?
                ORDER BY n.$nameColumn COLLATE BINARY
                LIMIT $limit
            """.trimIndent()
            val args = arrayOf(queryText, upper)
            val plan = explain(reader, sql, args)
            val aliases = if (config.joinMode == SqliteJoinMode.ONE_TO_MANY) setOf("n", "p")
                else setOf("n", "b", "p")
            aliases.forEach { alias ->
                require(plan.any { detail ->
                    Regex("""\bSEARCH\s+$alias\s+USING\s+(?:(?:COVERING\s+)?INDEX|INTEGER PRIMARY KEY)\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(detail)
                }) {
                    "أوقف البحث لأن SQLite لم يستخدم فهرساً أصلياً في مسار الاسم والربط ($alias)."
                }
            }
            val rows = mutableListOf<SourceValueMatch>()
            reader.query(sql, args).use { cursor ->
                while (cursor.moveToNext()) rows += SourceValueMatch(
                    cursor.getString(0).orEmpty(), cursor.getString(1).orEmpty()
                )
            }
            SourceValueSearchResult(rows, plan, true)
        }
    }

    fun hasLeadingIndex(
        file: File,
        tableName: String,
        columnName: String,
        passphrase: String? = null
    ): Boolean = withReader(file, passphrase) { reader ->
        findLeadingIndex(reader, tableName, columnName) != null ||
            isIntegerPrimaryKey(reader, tableName, columnName)
    }

    private fun indexHint(reader: Reader, tableName: String, columnName: String): String {
        val index = findLeadingIndex(reader, tableName, columnName)
        if (index != null) return " INDEXED BY ${quoteIdentifier(index)}"
        if (isIntegerPrimaryKey(reader, tableName, columnName)) return ""
        throw IllegalStateException("لا يوجد فهرس أصلي مناسب للعمود $columnName.")
    }

    /**
     * Only a single-column INTEGER PRIMARY KEY on a rowid table aliases rowid.
     * Composite primary keys and WITHOUT ROWID tables must use their real indexes.
     */
    private fun isIntegerPrimaryKey(reader: Reader, tableName: String, columnName: String): Boolean {
        val createSql = reader.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
            arrayOf(tableName)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
        if (createSql.isEmpty() || createSql.contains("WITHOUT ROWID", ignoreCase = true)) return false

        val primaryKeyColumns = mutableListOf<Pair<String, Int>>()
        var targetType = ""
        reader.query("PRAGMA table_info(${quoteIdentifier(tableName)})", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val pkIndex = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIndex)
                val pkOrder = cursor.getInt(pkIndex)
                if (pkOrder > 0) primaryKeyColumns += name to pkOrder
                if (name.equals(columnName, ignoreCase = true)) {
                    targetType = cursor.getString(typeIndex).orEmpty().trim()
                }
            }
        }
        return primaryKeyColumns.size == 1 &&
            primaryKeyColumns.single().first.equals(columnName, ignoreCase = true) &&
            targetType.equals("INTEGER", ignoreCase = true)
    }

    /**
     * Partial indexes are deliberately excluded: their WHERE predicate is unknown here,
     * so they cannot guarantee coverage for arbitrary caller-ID searches.
     * Expression indexes are also excluded because index_info reports a null column name.
     */
    private fun findLeadingIndex(reader: Reader, tableName: String, columnName: String): String? {
        val indexes = mutableListOf<String>()
        reader.query("PRAGMA index_list(${quoteIdentifier(tableName)})", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val partialIndex = cursor.getColumnIndex("partial")
            while (cursor.moveToNext()) {
                val indexName = cursor.getString(nameIndex) ?: continue
                if (partialIndex >= 0 && cursor.getInt(partialIndex) != 0) continue
                reader.query("PRAGMA index_info(${quoteIdentifier(indexName)})", null).use { info ->
                    if (info.moveToFirst() &&
                        info.getString(info.getColumnIndexOrThrow("name"))?.equals(columnName, ignoreCase = true) == true
                    ) indexes += indexName
                }
            }
        }
        return indexes.firstOrNull()
    }

    /**
     * Exact caller-ID aggregation. SQLite uses the phone-column index to isolate matching
     * rows and aggregates names in the source DB, so duplicate rows are not copied to memory.
     * Works for WITHOUT ROWID tables as well.
     */
    fun exactNameFrequencies(
        file: File,
        tableName: String,
        nameColumn: String,
        valueColumn: String,
        queryText: String,
        limit: Int = 100,
        passphrase: String? = null,
        requireIndex: Boolean = true
    ): List<SourceNameFrequency> {
        require(queryText.isNotEmpty()) { "نص البحث فارغ" }
        require(limit > 0) { "حد التجميع يجب أن يكون موجباً" }
        return withReader(file, passphrase) { reader ->
            val table = quoteIdentifier(tableName)
            val name = quoteIdentifier(nameColumn)
            val value = quoteIdentifier(valueColumn)
            val sql = """
                SELECT CAST($name AS TEXT) AS __daleel_name, COUNT(*) AS __daleel_count
                FROM $table
                WHERE $value = ?
                GROUP BY $name
                ORDER BY __daleel_count DESC, __daleel_name COLLATE BINARY
                LIMIT $limit
            """.trimIndent()
            val args = arrayOf(queryText)
            val plan = explain(reader, sql, args)
            // INTEGER PRIMARY KEY aliases rowid and appears in EXPLAIN as
            // "USING INTEGER PRIMARY KEY", not "USING INDEX". Accept that native B-tree
            // access path, but never accept AUTOMATIC INDEX or a table scan.
            val usesIndex = plan.any {
                Regex(
                    """\bUSING\s+(?:(?:COVERING\s+)?INDEX|INTEGER PRIMARY KEY)\b""",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(it)
            }
            require(!requireIndex || usesIndex) {
                "أُوقف البحث الآمن لأن SQLite لم يختر فهرساً لعمود الرقم؛ لن يتم فحص الجدول كاملاً."
            }
            val rows = mutableListOf<SourceNameFrequency>()
            reader.query(sql, args).use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("__daleel_name")
                val countIndex = cursor.getColumnIndexOrThrow("__daleel_count")
                while (cursor.moveToNext()) {
                    rows += SourceNameFrequency(
                        cursor.getString(nameIndex).orEmpty(),
                        cursor.getLong(countIndex)
                    )
                }
            }
            rows
        }
    }

    /**
     * Resolves phone keys from the sidecar rowid index and fetches names from the untouched
     * source database in bounded batches. No source rows or names are copied into the sidecar.
     */
    fun exactNameFrequenciesUsingAuxiliaryIndex(
        file: File,
        sidecarFile: File,
        sidecarPassphrase: ByteArray,
        tableName: String,
        nameColumn: String,
        queryText: String,
        limit: Int = 100,
        passphrase: String? = null
    ): List<SourceNameFrequency> {
        require(queryText.isNotEmpty())
        require(limit > 0)
        require(sidecarFile.isFile && sidecarFile.canRead()) { "الفهرس المساعد غير موجود." }
        val lookupKey = queryText.trim()
        val aggregationFile = File.createTempFile(
            "daleel-name-aggregation-", ".sqlite", sidecarFile.parentFile
        )
        val aggregationKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        System.loadLibrary("sqlcipher")
        try {
            return withReader(file, passphrase) { reader ->
                val keySpec = resolveSourceKeySpec(reader, tableName)
                val table = quoteIdentifier(tableName)
                val name = quoteIdentifier(nameColumn)
                val keyColumns = if (keySpec.usesRowId) {
                    listOf(keySpec.rowIdExpression!!)
                } else {
                    keySpec.primaryKeyColumns.map(::quoteIdentifier)
                }
                val result = mutableListOf<SourceNameFrequency>()
                CipherSQLiteDatabase.openOrCreateDatabase(aggregationFile, aggregationKey, null, null).use { aggregationDb ->
                    aggregationDb.execSQL(
                        "CREATE TABLE name_counts (name TEXT PRIMARY KEY, occurrences INTEGER NOT NULL) WITHOUT ROWID"
                    )
                    CipherSQLiteDatabase.openDatabase(
                        sidecarFile.absolutePath, sidecarPassphrase, null,
                        CipherSQLiteDatabase.OPEN_READONLY or CipherSQLiteDatabase.NO_LOCALIZED_COLLATORS, null
                    ).use { indexDb ->
                        val plan = mutableListOf<String>()
                        // Validate the exact first-page query, not a different keyset page.
                        // The sidecar primary key begins with phone, so SQLite must seek by it.
                        val firstPageSql =
                            "SELECT source_rowid, source_key FROM phone_row_index " +
                                "WHERE phone = ? ORDER BY source_rowid LIMIT $AUX_LOOKUP_BATCH"
                        indexDb.rawQuery(
                            "EXPLAIN QUERY PLAN $firstPageSql",
                            arrayOf(lookupKey)
                        ).use { cursor ->
                            val detail = cursor.getColumnIndex("detail")
                            while (cursor.moveToNext()) plan += cursor.getString(detail).orEmpty()
                        }
                        val usesPhoneKeyIndex = plan.any { detail ->
                            Regex(
                                """\bUSING\s+(?:COVERING\s+)?(?:PRIMARY KEY|INDEX)\b""",
                                RegexOption.IGNORE_CASE
                            ).containsMatchIn(detail)
                        }
                        require(usesPhoneKeyIndex) {
                            "الفهرس المساعد لا يستخدم مفتاح بحث مفهرساً في الصفحة الأولى؛ أُوقف البحث."
                        }
                        var after: Long? = null
                        while (true) {
                            val keys = ArrayList<Pair<Long, String>>(AUX_LOOKUP_BATCH)
                            val pageSql = if (after == null) {
                                "SELECT source_rowid, source_key FROM phone_row_index " +
                                    "WHERE phone = ? ORDER BY source_rowid LIMIT $AUX_LOOKUP_BATCH"
                            } else {
                                "SELECT source_rowid, source_key FROM phone_row_index " +
                                    "WHERE phone = ? AND source_rowid > ? ORDER BY source_rowid LIMIT $AUX_LOOKUP_BATCH"
                            }
                            val pageArgs = if (after == null) arrayOf(lookupKey) else arrayOf(lookupKey, after.toString())
                            indexDb.rawQuery(pageSql, pageArgs).use { cursor ->
                                while (cursor.moveToNext()) keys += cursor.getLong(0) to cursor.getString(1)
                            }
                            if (keys.isEmpty()) break

                            val maxKeysPerQuery = if (keySpec.usesRowId) 900 else minOf(64, maxOf(1, 900 / keyColumns.size))
                            keys.chunked(maxKeysPerQuery).forEach { chunk ->
                                val localCounts = HashMap<String, Long>(chunk.size)
                                if (keySpec.usesRowId) {
                                    val ids = chunk.map { decodeSourceKey(it.second).single() }
                                    val placeholders = ids.joinToString(",") { "?" }
                                    reader.query(
                                        "SELECT $name FROM $table WHERE ${keyColumns.single()} IN ($placeholders)",
                                        ids.toTypedArray()
                                    ).use { cursor ->
                                        while (cursor.moveToNext()) {
                                            val value = if (cursor.isNull(0)) "" else cursor.getString(0).orEmpty()
                                            localCounts[value] = (localCounts[value] ?: 0L) + 1L
                                        }
                                    }
                                } else {
                                    val predicates = ArrayList<String>(chunk.size)
                                    val args = ArrayList<String>(chunk.size * keyColumns.size)
                                    chunk.forEach { (_, encodedKey) ->
                                        val values = decodeSourceKey(encodedKey)
                                        require(values.size == keyColumns.size) {
                                            "مفتاح الفهرس المساعد لا يطابق مخطط المصدر؛ أعد بناء الفهرس."
                                        }
                                        predicates += "(" + keyColumns.joinToString(" AND ") { "$it = ?" } + ")"
                                        args.addAll(values)
                                    }
                                    reader.query(
                                        "SELECT $name FROM $table WHERE ${predicates.joinToString(" OR ")}",
                                        args.toTypedArray()
                                    ).use { cursor ->
                                        while (cursor.moveToNext()) {
                                            val value = if (cursor.isNull(0)) "" else cursor.getString(0).orEmpty()
                                            localCounts[value] = (localCounts[value] ?: 0L) + 1L
                                        }
                                    }
                                }

                                // Aggregate each bounded source batch into a disk-backed table.
                                // This prevents millions of distinct names from accumulating in RAM.
                                aggregationDb.beginTransaction()
                                try {
                                    localCounts.forEach { (value, occurrences) ->
                                        aggregationDb.execSQL(
                                            "INSERT OR IGNORE INTO name_counts(name, occurrences) VALUES (?, 0)",
                                            arrayOf<Any>(value)
                                        )
                                        aggregationDb.execSQL(
                                            "UPDATE name_counts SET occurrences = occurrences + ? WHERE name = ?",
                                            arrayOf<Any>(occurrences, value)
                                        )
                                    }
                                    aggregationDb.setTransactionSuccessful()
                                } finally {
                                    aggregationDb.endTransaction()
                                }
                            }
                            after = keys.last().first
                            if (keys.size < AUX_LOOKUP_BATCH) break
                        }
                    }
                    aggregationDb.rawQuery(
                        "SELECT name, occurrences FROM name_counts " +
                            "ORDER BY occurrences DESC, name COLLATE BINARY LIMIT $limit",
                        null
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            result += SourceNameFrequency(cursor.getString(0).orEmpty(), cursor.getLong(1))
                        }
                    }
                }
                result
            }
        } finally {
            aggregationFile.delete()
            File(aggregationFile.parentFile, aggregationFile.name + "-wal").delete()
            File(aggregationFile.parentFile, aggregationFile.name + "-shm").delete()
            File(aggregationFile.parentFile, aggregationFile.name + "-journal").delete()
            aggregationKey.fill(0)
        }
    }

    /**
     * Prefix matching uses a binary range rather than LIKE, allowing ordinary B-tree indexes
     * to serve the predicate. A look-ahead row makes the continuation token exact.
     */
    fun searchPage(
        file: File, tableName: String, nameColumn: String, valueColumn: String, queryText: String,
        mode: MatchMode, afterRowId: Long? = null, pageSize: Int = DEFAULT_PAGE_SIZE,
        passphrase: String? = null, requireIndex: Boolean = true, matchColumn: String = valueColumn
    ): SourceLookupPage {
        require(queryText.isNotEmpty()) { "نص البحث فارغ" }
        require(pageSize in 1..MAX_PAGE_SIZE) { "حجم صفحة البحث يجب أن يكون بين 1 و $MAX_PAGE_SIZE" }
        return withReader(file, passphrase) { reader ->
            val rowId = resolveRowIdAlias(reader, tableName)
            val table = quoteIdentifier(tableName)
            val name = quoteIdentifier(nameColumn)
            val value = quoteIdentifier(valueColumn)
            val match = quoteIdentifier(matchColumn)
            val (predicate, matchArgs) = when (mode) {
                MatchMode.EXACT -> "$match = ?" to arrayOf(queryText)
                MatchMode.PREFIX -> {
                    val upper = prefixUpperBound(queryText)
                        ?: throw IllegalArgumentException("تعذر إنشاء حد أعلى لبادئة البحث.")
                    "($match >= ? AND $match < ?)" to arrayOf(queryText, upper)
                }
            }
            val where = if (afterRowId == null) predicate else "$predicate AND $rowId > ?"
            val args = if (afterRowId == null) matchArgs else matchArgs + afterRowId.toString()
            val sql = """
                SELECT $rowId AS __daleel_rowid, $name, $value
                FROM $table WHERE $where ORDER BY $rowId LIMIT ${pageSize + 1}
            """.trimIndent()
            val plan = explain(reader, sql, args)
            // INTEGER PRIMARY KEY is SQLite's native rowid B-tree lookup.
            val usesIndex = plan.any {
                it.contains("USING INDEX", true) ||
                    it.contains("USING COVERING INDEX", true) ||
                    Regex("""\bUSING\s+INTEGER PRIMARY KEY\b""", RegexOption.IGNORE_CASE).containsMatchIn(it)
            }
            require(!requireIndex || usesIndex) {
                "أُوقف البحث الآمن لأن SQLite لم يختر فهرساً لهذا الاستعلام؛ لن يتم فحص الجدول كاملاً."
            }
            val found = mutableListOf<SourceLookupRow>()
            reader.query(sql, args).use { cursor ->
                val ri = cursor.getColumnIndexOrThrow("__daleel_rowid")
                while (cursor.moveToNext()) found += SourceLookupRow(
                    cursor.getLong(ri), cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty()
                )
            }
            val more = found.size > pageSize
            val rows = found.take(pageSize)
            SourceLookupPage(rows, if (more) rows.lastOrNull()?.rowId else null, plan, usesIndex)
        }
    }

    private fun resolveSourceKeySpec(reader: Reader, tableName: String): SourceKeySpec {
        val createSql = reader.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
            arrayOf(tableName)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
        require(createSql.isNotEmpty()) { "جدول المصدر غير موجود: $tableName" }
        val columns = mutableSetOf<String>()
        val primaryKeys = mutableListOf<Triple<Int, String, String>>()
        reader.query("PRAGMA table_info(${quoteIdentifier(tableName)})", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val pkIndex = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIndex)
                columns += name.lowercase()
                if (cursor.getInt(pkIndex) > 0) {
                    primaryKeys += Triple(cursor.getInt(pkIndex), name, cursor.getString(typeIndex).orEmpty())
                }
            }
        }
        if (!createSql.contains("WITHOUT ROWID", true)) {
            val alias = listOf("rowid", "_rowid_", "oid").firstOrNull { it !in columns }
            if (alias != null) return SourceKeySpec(quoteIdentifier(alias), emptyList(), emptyList())
            val integerPk = primaryKeys.singleOrNull()?.takeIf { it.third.trim().equals("INTEGER", true) }
            if (integerPk != null) return SourceKeySpec(quoteIdentifier(integerPk.second), emptyList(), emptyList())
            throw IllegalArgumentException(
                "تعذر تحديد معرّف ثابت للصف: أعمدة rowid محجوبة ولا يوجد مفتاح INTEGER أحادي."
            )
        }
        val ordered = primaryKeys.sortedBy { it.first }
        require(ordered.isNotEmpty()) { "جدول WITHOUT ROWID لا يحتوي على مفتاح أساسي صالح." }
        require(ordered.none { column ->
            val type = column.third.trim().uppercase()
            // SQLite affinity rules: empty declarations (or BLOB without a higher-priority
            // affinity token) have BLOB affinity and cannot be represented safely as text.
            type.isEmpty() || (
                type.contains("BLOB") &&
                    !type.contains("INT") &&
                    !type.contains("CHAR") && !type.contains("CLOB") && !type.contains("TEXT") &&
                    !type.contains("REAL") && !type.contains("FLOA") && !type.contains("DOUB")
                )
        }) {
            "الفهرسة المساعدة لا تدعم مفاتيح BLOB أو المفاتيح بلا نوع معلن حاليًا؛ لم تُعدّل قاعدة المصدر."
        }
        return SourceKeySpec(null, ordered.map { it.second }, ordered.map { it.third })
    }

    private fun encodeSourceKey(values: List<String>): String =
        org.json.JSONArray(values).toString()

    private fun decodeSourceKey(value: String): List<String> {
        if (value.startsWith("r:")) return listOf(value.removePrefix("r:"))
        val array = org.json.JSONArray(value)
        return List(array.length()) { index -> array.getString(index) }
    }

    private fun keysetPredicate(columns: List<String>): String =
        "(${columns.joinToString(", ")}) > (${columns.joinToString(", ") { "?" }})"

    private fun keysetArguments(values: List<String>): Array<String> = values.toTypedArray()

    private fun resolveRowIdAlias(reader: Reader, tableName: String): String {
        val sql = reader.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name=? LIMIT 1", arrayOf(tableName)
        ).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
        require(sql.isNotEmpty()) { "جدول المصدر غير موجود: $tableName" }
        val columns = mutableSetOf<String>()
        val primaryKeyColumns = mutableListOf<Triple<Int, String, String>>()
        reader.query("PRAGMA table_info(${quoteIdentifier(tableName)})", null).use { c ->
            val nameIndex = c.getColumnIndexOrThrow("name")
            val typeIndex = c.getColumnIndexOrThrow("type")
            val primaryKeyIndex = c.getColumnIndexOrThrow("pk")
            while (c.moveToNext()) {
                val columnName = c.getString(nameIndex)
                columns += columnName.lowercase()
                if (c.getInt(primaryKeyIndex) > 0) {
                    primaryKeyColumns += Triple(c.getInt(primaryKeyIndex), columnName, c.getString(typeIndex).orEmpty())
                }
            }
        }
        if (sql.contains("WITHOUT ROWID", true)) {
            val orderedPrimaryKey = primaryKeyColumns.sortedBy { it.first }
            require(orderedPrimaryKey.size == 1 && orderedPrimaryKey.single().third.trim().equals("INTEGER", true)) {
                "جدول WITHOUT ROWID لا يملك مفتاحاً أساسياً صحيحاً أحادياً؛ يلزم دعم المفتاح المركب أو النصي قبل فهرسته مساعداً."
            }
            return quoteIdentifier(orderedPrimaryKey.single().second)
        }
        return listOf("rowid", "_rowid_", "oid").firstOrNull { it !in columns }?.let(::quoteIdentifier)
            ?: primaryKeyColumns.singleOrNull()
                ?.takeIf { it.third.trim().equals("INTEGER", true) }
                ?.second
                ?.let(::quoteIdentifier)
            ?: throw IllegalArgumentException("أسماء أعمدة الجدول تحجب جميع معرّفات rowid ولا يوجد مفتاح INTEGER أحادي يمكن استخدامه؛ يلزم اختيار مصدر آخر أو دعم مفتاح مخصص.")
    }

    private fun prefixUpperBound(prefix: String): String? {
        val points = prefix.codePoints().toArray()
        for (i in points.lastIndex downTo 0) {
            if (points[i] < Character.MAX_CODE_POINT) {
                val upper = StringBuilder()
                for (j in 0 until i) upper.appendCodePoint(points[j])
                upper.appendCodePoint(points[i] + 1)
                return upper.toString()
            }
        }
        return null
    }

    private fun explain(reader: Reader, sql: String, args: Array<String>): List<String> {
        val result = mutableListOf<String>()
        reader.query("EXPLAIN QUERY PLAN $sql", args).use { c ->
            val di = c.getColumnIndex("detail")
            while (c.moveToNext()) result += c.getString(di).orEmpty()
        }
        return result
    }

    private fun openReader(file: File, passphrase: String?): Reader {
        require(file.isFile && file.canRead()) { "ملف قاعدة المصدر غير موجود أو غير قابل للقراءة." }
        val plaintext = isPlaintextSqlite(file)
        return if (plaintext && passphrase.isNullOrEmpty()) {
            val db = FrameworkSQLiteDatabase.openDatabase(file.absolutePath, null,
                FrameworkSQLiteDatabase.OPEN_READONLY or FrameworkSQLiteDatabase.NO_LOCALIZED_COLLATORS)
            Reader({ sql, args -> db.rawQuery(sql, args) }, { db.close() })
        } else {
            require(!passphrase.isNullOrEmpty()) { "قاعدة البيانات مشفرة؛ أدخل كلمة المرور." }
            System.loadLibrary("sqlcipher")
            val db = CipherSQLiteDatabase.openDatabase(file.absolutePath, passphrase, null,
                CipherSQLiteDatabase.OPEN_READONLY, null)
            Reader({ sql, args -> db.rawQuery(sql, args) }, { db.close() })
        }
    }

    private inline fun <T> withReader(file: File, passphrase: String?, block: (Reader) -> T): T =
        openReader(file, passphrase).use(block)

    private fun isPlaintextSqlite(file: File): Boolean {
        if (file.length() < 100L) return false
        val header = ByteArray(16)
        file.inputStream().use { if (it.read(header) != 16) return false }
        return header.contentEquals(SQLITE_MAGIC)
    }
    private fun quoteIdentifier(value: String) = "\"" + value.replace("\"", "\"\"") + "\""
    private const val DEFAULT_PAGE_SIZE = 100
    private const val MAX_PAGE_SIZE = 500
    private const val AUX_LOOKUP_BATCH = 400
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
}
