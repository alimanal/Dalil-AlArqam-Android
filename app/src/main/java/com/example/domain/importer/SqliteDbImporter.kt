package com.example.domain.importer

import android.database.sqlite.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

class SqliteDbInspectionException(message: String, val isPossiblyEncrypted: Boolean = false) :
    Exception(message)

object SqliteDbImporter {

    private const val ROW_PROGRESS_INTERVAL = 10_000L

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private val LOGS_DB_REQUIRED_TABLES = setOf(
        "companys_numbers", "contacts_nambers", "contacts_nambers2", "nambers_logs",
        "search_logs", "rowdata", "sources_data", "sources"
    )

    /** Identifier columns are never valid phone columns, even when their values look numeric. */
    fun isForbiddenPhoneColumnName(columnName: String): Boolean {
        val normalized = columnName.trim().lowercase(java.util.Locale.ROOT)
        return normalized == "id" || normalized.endsWith("_id")
    }

    fun isLogsDbLayout(tables: List<SqliteTableInfo>): Boolean {
        val names = tables.map { it.name.lowercase(java.util.Locale.ROOT) }.toSet()
        return names.containsAll(LOGS_DB_REQUIRED_TABLES)
    }

    /** Multi-table databases are opened in the read-only relational explorer, never flattened. */
    fun shouldUseComprehensiveReadOnlyLink(tables: List<SqliteTableInfo>): Boolean =
        tables.size > 3 || isLogsDbLayout(tables)

    fun isPlaintextSqliteFile(file: File): Boolean {
        if (!file.exists() || file.length() < 100) return false
        val header = ByteArray(16)
        file.inputStream().use { input ->
            if (input.read(header) < 16) return false
        }
        return header.contentEquals(SQLITE_MAGIC)
    }

    fun inspectDatabase(file: File, passphrase: String? = null): List<SqliteTableInfo> {
        if (!file.exists() || file.length() < 16) {
            throw SqliteDbInspectionException("الملف المختار ليس قاعدة بيانات صالحة أو أنه فارغ.")
        }

        val isPlaintext = isPlaintextSqliteFile(file)
        if (!isPlaintext && passphrase.isNullOrEmpty()) {
            throw SqliteDbInspectionException(
                "قاعدة البيانات مشفرة أو لا تطابق ترويسة SQLite القياسية. أدخل مفتاح فك التشفير إن وجد.",
                isPossiblyEncrypted = true
            )
        }

        return if (isPlaintext && passphrase.isNullOrEmpty()) {
            inspectWithFrameworkSqlite(file)
        } else {
            inspectWithSqlCipher(file, passphrase.orEmpty())
        }
    }

    private fun inspectWithFrameworkSqlite(file: File): List<SqliteTableInfo> {
        val db = try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        } catch (e: Exception) {
            throw SqliteDbInspectionException("تعذر فتح قاعدة البيانات للقراءة فقط: ${e.message}")
        }

        return db.use { database ->
            val tableDescriptors = mutableListOf<Pair<String, Boolean>>()
            database.rawQuery(
                """
                SELECT name, type, sql FROM sqlite_master
                WHERE type IN ('table', 'view')
                  AND name NOT LIKE 'sqlite_%'
                  AND name NOT LIKE 'android_%'
                  AND name NOT LIKE 'room_%'
                ORDER BY name
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)
                    val isTable = cursor.getString(1) == "table"
                    val createSql = cursor.getString(2).orEmpty()
                    val supportsRowId = isTable && !createSql.contains("WITHOUT ROWID", ignoreCase = true)
                    tableDescriptors.add(name to supportsRowId)
                }
            }

            tableDescriptors.map { (tableName, supportsRowId) ->
                val quotedTable = quoteIdentifier(tableName)
                val cols = mutableListOf<SqliteColumnInfo>()
                database.rawQuery("PRAGMA table_info($quotedTable)", null).use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    val typeIdx = c.getColumnIndex("type")
                    val pkIdx = c.getColumnIndex("pk")
                    while (c.moveToNext()) {
                        cols.add(
                            SqliteColumnInfo(
                                name = c.getString(nameIdx),
                                type = c.getString(typeIdx).orEmpty(),
                                isPrimaryKey = c.getInt(pkIdx) > 0,
                                primaryKeyPosition = c.getInt(pkIdx)
                            )
                        )
                    }
                }

                val fks = mutableListOf<SqliteForeignKeyInfo>()
                database.rawQuery("PRAGMA foreign_key_list($quotedTable)", null).use { c ->
                    val tableIdx = c.getColumnIndex("table")
                    val fromIdx = c.getColumnIndex("from")
                    val toIdx = c.getColumnIndex("to")
                    while (c.moveToNext()) {
                        fks.add(
                            SqliteForeignKeyInfo(
                                fromColumn = c.getString(fromIdx).orEmpty(),
                                targetTable = c.getString(tableIdx).orEmpty(),
                                toColumn = c.getString(toIdx).orEmpty()
                            )
                        )
                    }
                }

                // Counting each row before import forces a full scan; leave it unknown for fast inspection.
                val rowCount = -1

                val samples = mutableListOf<List<String>>()
                if (cols.isNotEmpty()) {
                    database.rawQuery("SELECT * FROM $quotedTable LIMIT 15", null).use { c ->
                        while (c.moveToNext()) {
                            samples.add((0 until cols.size).map { idx -> safeCursorStringForSchemaInspection(c, idx) })
                        }
                    }
                }

                val (suggestedName, suggestedPhones) = detectTableColumns(cols, fks, samples)
                SqliteTableInfo(
                    name = tableName,
                    columns = cols,
                    foreignKeys = fks,
                    rowCount = rowCount,
                    sampleRows = samples,
                    suggestedNameCol = suggestedName,
                    suggestedPhoneCols = suggestedPhones,
                    supportsRowId = supportsRowId
                )
            }
        }
    }

    private fun inspectWithSqlCipher(file: File, passphrase: String): List<SqliteTableInfo> {
        System.loadLibrary("sqlcipher")
        val db = try {
            CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase,
                null,
                CipherSQLiteDatabase.OPEN_READONLY,
                null
            )
        } catch (e: Exception) {
            throw SqliteDbInspectionException(
                "فشل فك تشفير قاعدة البيانات بالمفتاح المدخل: ${e.message}",
                isPossiblyEncrypted = true
            )
        }

        return db.use { database ->
            val tableDescriptors = mutableListOf<Pair<String, Boolean>>()
            database.rawQuery(
                """
                SELECT name, type, sql FROM sqlite_master
                WHERE type IN ('table', 'view')
                  AND name NOT LIKE 'sqlite_%'
                  AND name NOT LIKE 'android_%'
                  AND name NOT LIKE 'room_%'
                ORDER BY name
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)
                    val isTable = cursor.getString(1) == "table"
                    val createSql = cursor.getString(2).orEmpty()
                    val supportsRowId = isTable && !createSql.contains("WITHOUT ROWID", ignoreCase = true)
                    tableDescriptors.add(name to supportsRowId)
                }
            }

            tableDescriptors.map { (tableName, supportsRowId) ->
                val quotedTable = quoteIdentifier(tableName)
                val cols = mutableListOf<SqliteColumnInfo>()
                database.rawQuery("PRAGMA table_info($quotedTable)", null).use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    val typeIdx = c.getColumnIndex("type")
                    val pkIdx = c.getColumnIndex("pk")
                    while (c.moveToNext()) {
                        cols.add(
                            SqliteColumnInfo(
                                name = c.getString(nameIdx),
                                type = c.getString(typeIdx).orEmpty(),
                                isPrimaryKey = c.getInt(pkIdx) > 0,
                                primaryKeyPosition = c.getInt(pkIdx)
                            )
                        )
                    }
                }

                val fks = mutableListOf<SqliteForeignKeyInfo>()
                database.rawQuery("PRAGMA foreign_key_list($quotedTable)", null).use { c ->
                    val tableIdx = c.getColumnIndex("table")
                    val fromIdx = c.getColumnIndex("from")
                    val toIdx = c.getColumnIndex("to")
                    while (c.moveToNext()) {
                        fks.add(
                            SqliteForeignKeyInfo(
                                fromColumn = c.getString(fromIdx).orEmpty(),
                                targetTable = c.getString(tableIdx).orEmpty(),
                                toColumn = c.getString(toIdx).orEmpty()
                            )
                        )
                    }
                }

                // Counting each row before import forces a full scan; leave it unknown for fast inspection.
                val rowCount = -1

                val samples = mutableListOf<List<String>>()
                if (cols.isNotEmpty()) {
                    database.rawQuery("SELECT * FROM $quotedTable LIMIT 15", null).use { c ->
                        while (c.moveToNext()) {
                            samples.add((0 until cols.size).map { idx -> safeCursorStringForSchemaInspection(c, idx) })
                        }
                    }
                }

                val (suggestedName, suggestedPhones) = detectTableColumns(cols, fks, samples)
                SqliteTableInfo(
                    name = tableName,
                    columns = cols,
                    foreignKeys = fks,
                    rowCount = rowCount,
                    sampleRows = samples,
                    suggestedNameCol = suggestedName,
                    suggestedPhoneCols = suggestedPhones,
                    supportsRowId = supportsRowId
                )
            }
        }
    }

    fun autoSuggestMapping(tables: List<SqliteTableInfo>): SqliteMappingConfig? {
        if (tables.isEmpty()) return null

        fun safePhones(table: SqliteTableInfo): List<String> =
            table.suggestedPhoneCols.filterNot(::isForbiddenPhoneColumnName)

        val nameTable = tables.firstOrNull { it.suggestedNameCol != null }
        val phoneTable = tables.firstOrNull { safePhones(it).isNotEmpty() && it.name != nameTable?.name }

        // 1. Check Many-to-Many bridge table (has >= 2 FKs pointing to a name table and a phone table)
        if (nameTable != null && phoneTable != null) {
            val bridge = tables.firstOrNull { t ->
                t.foreignKeys.any { it.targetTable == nameTable.name } &&
                    t.foreignKeys.any { it.targetTable == phoneTable.name }
            }
            if (bridge != null) {
                val fkToName = bridge.foreignKeys.first { it.targetTable == nameTable.name }
                val fkToPhone = bridge.foreignKeys.first { it.targetTable == phoneTable.name }
                return SqliteMappingConfig(
                    joinMode = SqliteJoinMode.MANY_TO_MANY,
                    namesTable = nameTable.name,
                    nameColumn = nameTable.suggestedNameCol!!,
                    namesJoinKeyColumn = fkToName.toColumn,
                    phonesTable = phoneTable.name,
                    phoneColumns = safePhones(phoneTable),
                    phonesJoinKeyColumn = fkToPhone.toColumn,
                    bridgeTable = bridge.name,
                    bridgeToNamesColumn = fkToName.fromColumn,
                    bridgeToPhonesColumn = fkToPhone.fromColumn
                )
            }

            // 2. Check 1-to-Many FK from phoneTable -> nameTable
            val fkPhoneToName = phoneTable.foreignKeys.firstOrNull { it.targetTable == nameTable.name }
            if (fkPhoneToName != null) {
                return SqliteMappingConfig(
                    joinMode = SqliteJoinMode.ONE_TO_MANY,
                    namesTable = nameTable.name,
                    nameColumn = nameTable.suggestedNameCol!!,
                    namesJoinKeyColumn = fkPhoneToName.toColumn,
                    phonesTable = phoneTable.name,
                    phoneColumns = phoneTable.suggestedPhoneCols,
                    phonesJoinKeyColumn = fkPhoneToName.fromColumn
                )
            }
        }

        // 3. Check single table containing both name & phone columns (excluding pure bridge tables)
        val combinedTable = tables.firstOrNull {
            it.suggestedNameCol != null && safePhones(it).isNotEmpty() && it.foreignKeys.size < 2
        }
        if (combinedTable != null) {
            return SqliteMappingConfig(
                joinMode = SqliteJoinMode.SINGLE_TABLE,
                namesTable = combinedTable.name,
                nameColumn = combinedTable.suggestedNameCol!!,
                phonesTable = combinedTable.name,
                phoneColumns = safePhones(combinedTable)
            )
        }

        return null
    }

    /** Counts rows returned by the selected mapping query without retaining them in memory. */
    fun countSourceRows(
        file: File,
        tables: List<SqliteTableInfo>,
        config: SqliteMappingConfig,
        passphrase: String? = null
    ): Long {
        val validTables = tables.associateBy { it.name }
        val selectQuery = buildValidatedSelectQuery(validTables, config)
        val countQuery = "SELECT COUNT(*) FROM ($selectQuery) AS __daleel_counted_rows"
        return if (isPlaintextSqliteFile(file) && passphrase.isNullOrEmpty()) {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
                db.rawQuery(countQuery, null).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            }
        } else {
            System.loadLibrary("sqlcipher")
            CipherSQLiteDatabase.openDatabase(file.absolutePath, passphrase.orEmpty(), null, CipherSQLiteDatabase.OPEN_READONLY, null).use { db ->
                db.rawQuery(countQuery, null).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            }
        }
    }

    /**
     * Returns an immediate approximate row count without walking the complete source table.
     * MAX(rowid) uses the table B-tree edge for ordinary rowid tables; sqlite_stat1 is a
     * fallback for WITHOUT ROWID sources and schemas with no accessible rowid alias.
     */
    fun estimateSourceRows(
        file: File,
        tables: List<SqliteTableInfo>,
        config: SqliteMappingConfig,
        passphrase: String? = null
    ): Long {
        val tableInfo = tables.firstOrNull { it.name == config.namesTable } ?: return -1L
        val quotedTable = quoteIdentifier(tableInfo.name)
        val declaredColumns = tableInfo.columns.map { it.name.lowercase() }.toSet()
        val rowIdAlias = if (tableInfo.supportsRowId) {
            listOf("rowid", "_rowid_", "oid").firstOrNull { it !in declaredColumns }
                ?: tableInfo.columns.singleOrNull {
                    it.isPrimaryKey && it.type.trim().equals("INTEGER", ignoreCase = true)
                }?.name
        } else null
        val isPlaintext = isPlaintextSqliteFile(file) && passphrase.isNullOrEmpty()

        fun queryEstimate(query: (String, Array<String>?) -> android.database.Cursor): Long {
            if (rowIdAlias != null && config.joinMode == SqliteJoinMode.SINGLE_TABLE) {
                val expression = quoteIdentifier(rowIdAlias)
                query("SELECT COALESCE(MAX($expression), 0) FROM $quotedTable", null).use { cursor ->
                    if (cursor.moveToFirst()) return cursor.getLong(0).coerceAtLeast(0L)
                }
            }
            // sqlite_stat1 stores an approximate table cardinality in the first token.
            val stat = runCatching {
                query(
                    "SELECT stat FROM sqlite_stat1 WHERE tbl = ? ORDER BY CASE WHEN idx IS NULL THEN 0 ELSE 1 END LIMIT 1",
                    arrayOf(tableInfo.name)
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
            return stat?.substringBefore(' ')?.toLongOrNull()?.coerceAtLeast(0L) ?: -1L
        }

        return runCatching {
            if (isPlaintext) {
                SQLiteDatabase.openDatabase(
                    file.absolutePath, null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                ).use { db -> queryEstimate { sql, args -> db.rawQuery(sql, args) } }
            } else {
                require(!passphrase.isNullOrEmpty()) { "قاعدة البيانات مشفرة؛ أدخل كلمة المرور." }
                System.loadLibrary("sqlcipher")
                CipherSQLiteDatabase.openDatabase(
                    file.absolutePath, passphrase, null, CipherSQLiteDatabase.OPEN_READONLY, null
                ).use { db -> queryEstimate { sql, args -> db.rawQuery(sql, args) } }
            }
        }.getOrDefault(-1L)
    }

    /**
     * Streams source rows in bounded batches. It never materializes the whole source database
     * as a List, which is essential for multi-gigabyte databases. maxSourceRows is used by the
     * lightweight external-source preview and deliberately stops after a bounded sample.
     */
    suspend fun forEachCandidateBatch(
        file: File,
        tables: List<SqliteTableInfo>,
        config: SqliteMappingConfig,
        passphrase: String? = null,
        batchSize: Int = 500,
        maxSourceRows: Int? = null,
        onRowsScanned: (Long) -> Unit = {},
        startAfterSourceRows: Long = 0L,
        startAfterSourceKey: Long? = null,
        startAfterSourceCursorToken: String? = null,
        onBatchScannedRows: (Long) -> Unit = {},
        onBatchSourceKey: (Long?) -> Unit = {},
        onBatchSourceCursorToken: (String?) -> Unit = {},
        onBatch: suspend (List<ParsedContactCandidate>) -> Unit
    ): Int {
        require(batchSize in 1..5000) { "حجم الدفعة غير صالح" }
        require(maxSourceRows == null || maxSourceRows in 1..10_000) { "حد المعاينة غير صالح" }
        require(maxSourceRows == null || (
            startAfterSourceRows == 0L && startAfterSourceKey == null &&
                startAfterSourceCursorToken.isNullOrBlank()
        )) { "المعاينة المحدودة لا تدعم الاستئناف" }
        require(startAfterSourceRows >= 0L) { "موضع الاستئناف غير صالح" }
        val validTables = tables.associateBy { it.name }
        val namesTableInfo = validTables[config.namesTable]
            ?: throw IllegalArgumentException("جدول الأسماء غير موجود في قاعدة المصدر")
        require(namesTableInfo.columns.any { it.name == config.nameColumn }) {
            "عمود الاسم غير صالح"
        }
        val baseSelectQuery = buildValidatedSelectQuery(validTables, config)
        // SINGLE_TABLE uses its rowid; ONE_TO_MANY uses the parent/child rowid tuple.
        // Other join shapes and WITHOUT ROWID sources retain the deterministic OFFSET fallback.
        val keysetExpression = if (
            config.joinMode == SqliteJoinMode.SINGLE_TABLE && namesTableInfo.supportsRowId
        ) stableOrder("n", namesTableInfo) else null
        val withoutRowIdPrimaryKeys = if (
            config.joinMode == SqliteJoinMode.SINGLE_TABLE && !namesTableInfo.supportsRowId
        ) namesTableInfo.columns.filter { it.isPrimaryKey }.sortedBy { it.primaryKeyPosition } else emptyList()
        val withoutRowIdKeyExpressions = withoutRowIdPrimaryKeys.map {
            "n.${quoteIdentifier(it.name)}"
        }
        val decodedWithoutRowIdCursor = if (withoutRowIdPrimaryKeys.isNotEmpty()) {
            SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                startAfterSourceCursorToken,
                withoutRowIdPrimaryKeys.size
            )
        } else null
        val useWithoutRowIdKeyset = withoutRowIdPrimaryKeys.isNotEmpty() &&
            (startAfterSourceRows == 0L || decodedWithoutRowIdCursor != null)
        val oneToManyWithoutRowIdPhoneInfo = if (config.joinMode == SqliteJoinMode.ONE_TO_MANY) {
            validTables[config.phonesTable]?.takeIf { !it.supportsRowId }
        } else null
        val withoutRowIdJoinedParentKeys = if (
            oneToManyWithoutRowIdPhoneInfo != null && !namesTableInfo.supportsRowId
        ) namesTableInfo.columns.filter { it.isPrimaryKey }.sortedBy { it.primaryKeyPosition } else emptyList()
        val withoutRowIdJoinedChildKeys = if (
            oneToManyWithoutRowIdPhoneInfo != null && !namesTableInfo.supportsRowId
        ) oneToManyWithoutRowIdPhoneInfo.columns.filter { it.isPrimaryKey }.sortedBy { it.primaryKeyPosition } else emptyList()
        val withoutRowIdJoinedParentExpressions = withoutRowIdJoinedParentKeys.map {
            "n.${quoteIdentifier(it.name)}"
        }
        val withoutRowIdJoinedChildExpressions = withoutRowIdJoinedChildKeys.map {
            "p.${quoteIdentifier(it.name)}"
        }
        val withoutRowIdJoinedCursorSize = withoutRowIdJoinedParentKeys.size +
            1 + withoutRowIdJoinedChildKeys.size
        val decodedWithoutRowIdJoinedCursor = if (
            withoutRowIdJoinedParentKeys.isNotEmpty() && withoutRowIdJoinedChildKeys.isNotEmpty()
        ) SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
            startAfterSourceCursorToken,
            withoutRowIdJoinedCursorSize
        ) else null
        val useWithoutRowIdJoinedKeyset =
            withoutRowIdJoinedParentKeys.isNotEmpty() &&
                withoutRowIdJoinedChildKeys.isNotEmpty() &&
                (startAfterSourceRows == 0L || decodedWithoutRowIdJoinedCursor != null)
        val oneToManyPhoneInfo = if (config.joinMode == SqliteJoinMode.ONE_TO_MANY) {
            validTables[config.phonesTable]?.takeIf { it.supportsRowId }
        } else null
        val joinedParentKey = if (oneToManyPhoneInfo != null && namesTableInfo.supportsRowId)
            stableOrder("n", namesTableInfo) else null
        val joinedChildKey = if (joinedParentKey != null)
            stableOrder("p", oneToManyPhoneInfo!!) else null
        val decodedJoinedCursor = if (joinedParentKey != null)
            SqliteRowIdCursorToken.decode(startAfterSourceCursorToken) else null
        val useJoinedKeyset = joinedParentKey != null &&
            (startAfterSourceRows == 0L || decodedJoinedCursor?.size == 2)
        val manyToManyBridgeInfo = if (config.joinMode == SqliteJoinMode.MANY_TO_MANY) {
            validTables[config.bridgeTable]?.takeIf { it.supportsRowId }
        } else null
        val manyToManyPhoneInfo = if (config.joinMode == SqliteJoinMode.MANY_TO_MANY) {
            validTables[config.phonesTable]?.takeIf { it.supportsRowId }
        } else null
        val manyParentKey = if (
            manyToManyBridgeInfo != null && manyToManyPhoneInfo != null && namesTableInfo.supportsRowId
        ) stableOrder("n", namesTableInfo) else null
        val manyBridgeKey = if (manyParentKey != null)
            stableOrder("b", manyToManyBridgeInfo!!) else null
        val manyPhoneKey = if (manyParentKey != null)
            stableOrder("p", manyToManyPhoneInfo!!) else null
        val decodedManyCursor = if (manyParentKey != null)
            SqliteRowIdCursorToken.decode(startAfterSourceCursorToken) else null
        val useManyToManyKeyset = manyParentKey != null &&
            (startAfterSourceRows == 0L || decodedManyCursor?.size == 3)
        val manyToManyWithoutRowIdBridgeInfo = if (config.joinMode == SqliteJoinMode.MANY_TO_MANY) {
            validTables[config.bridgeTable]?.takeIf { !it.supportsRowId }
        } else null
        val manyToManyWithoutRowIdPhoneInfo = if (config.joinMode == SqliteJoinMode.MANY_TO_MANY) {
            validTables[config.phonesTable]?.takeIf { !it.supportsRowId }
        } else null
        val manyWithoutRowIdParentKeys = if (
            manyToManyWithoutRowIdBridgeInfo != null &&
            manyToManyWithoutRowIdPhoneInfo != null && !namesTableInfo.supportsRowId
        ) namesTableInfo.columns.filter { it.isPrimaryKey }.sortedBy { it.primaryKeyPosition } else emptyList()
        val manyWithoutRowIdBridgeKeys = if (manyWithoutRowIdParentKeys.isNotEmpty()) {
            manyToManyWithoutRowIdBridgeInfo!!.columns.filter { it.isPrimaryKey }
                .sortedBy { it.primaryKeyPosition }
        } else emptyList()
        val manyWithoutRowIdPhoneKeys = if (manyWithoutRowIdParentKeys.isNotEmpty()) {
            manyToManyWithoutRowIdPhoneInfo!!.columns.filter { it.isPrimaryKey }
                .sortedBy { it.primaryKeyPosition }
        } else emptyList()
        val manyWithoutRowIdParentExpressions = manyWithoutRowIdParentKeys.map {
            "n.${quoteIdentifier(it.name)}"
        }
        val manyWithoutRowIdBridgeExpressions = manyWithoutRowIdBridgeKeys.map {
            "b.${quoteIdentifier(it.name)}"
        }
        val manyWithoutRowIdPhoneExpressions = manyWithoutRowIdPhoneKeys.map {
            "p.${quoteIdentifier(it.name)}"
        }
        val manyWithoutRowIdBridgeRank = manyWithoutRowIdBridgeExpressions.firstOrNull()
            ?.let { "CASE WHEN $it IS NULL THEN 0 ELSE 1 END" }
        val manyWithoutRowIdPhoneRank = manyWithoutRowIdPhoneExpressions.firstOrNull()
            ?.let { "CASE WHEN $it IS NULL THEN 0 ELSE 1 END" }
        val manyWithoutRowIdCursorExpressions = if (
            manyWithoutRowIdParentExpressions.isNotEmpty() &&
            manyWithoutRowIdBridgeExpressions.isNotEmpty() &&
            manyWithoutRowIdPhoneExpressions.isNotEmpty()
        ) manyWithoutRowIdParentExpressions +
            manyWithoutRowIdBridgeRank!! + manyWithoutRowIdBridgeExpressions +
            manyWithoutRowIdPhoneRank!! + manyWithoutRowIdPhoneExpressions else emptyList()
        val decodedManyWithoutRowIdCursor = if (manyWithoutRowIdCursorExpressions.isNotEmpty()) {
            SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                startAfterSourceCursorToken,
                manyWithoutRowIdCursorExpressions.size
            )
        } else null
        val useManyToManyWithoutRowIdKeyset = manyWithoutRowIdCursorExpressions.isNotEmpty() &&
            (startAfterSourceRows == 0L || decodedManyWithoutRowIdCursor != null)
        val manyMixedBridgeInfo = if (config.joinMode == SqliteJoinMode.MANY_TO_MANY) {
            validTables[config.bridgeTable]
        } else null
        val manyMixedPhoneInfo = if (config.joinMode == SqliteJoinMode.MANY_TO_MANY) {
            validTables[config.phonesTable]
        } else null
        val manyMixedStorageShape = config.joinMode == SqliteJoinMode.MANY_TO_MANY &&
            listOf(namesTableInfo.supportsRowId, manyMixedBridgeInfo?.supportsRowId == true,
                manyMixedPhoneInfo?.supportsRowId == true).distinct().size > 1
        fun orderedKeyExpressions(alias: String, table: SqliteTableInfo): List<String> =
            if (table.supportsRowId) listOf(stableOrder(alias, table))
            else table.columns.filter { it.isPrimaryKey }
                .sortedBy { it.primaryKeyPosition }
                .map { "$alias.${quoteIdentifier(it.name)}" }
        val manyMixedParentExpressions = if (manyMixedStorageShape)
            orderedKeyExpressions("n", namesTableInfo) else emptyList()
        val manyMixedBridgeExpressions = if (manyMixedStorageShape)
            orderedKeyExpressions("b", manyMixedBridgeInfo!!) else emptyList()
        val manyMixedPhoneExpressions = if (manyMixedStorageShape)
            orderedKeyExpressions("p", manyMixedPhoneInfo!!) else emptyList()
        val manyMixedBridgeRank = manyMixedBridgeExpressions.firstOrNull()
            ?.let { "CASE WHEN $it IS NULL THEN 0 ELSE 1 END" }
        val manyMixedPhoneRank = manyMixedPhoneExpressions.firstOrNull()
            ?.let { "CASE WHEN $it IS NULL THEN 0 ELSE 1 END" }
        val manyMixedCursorExpressions = if (manyMixedStorageShape &&
            manyMixedParentExpressions.isNotEmpty() &&
            manyMixedBridgeExpressions.isNotEmpty() &&
            manyMixedPhoneExpressions.isNotEmpty()
        ) manyMixedParentExpressions + manyMixedBridgeRank!! + manyMixedBridgeExpressions +
            manyMixedPhoneRank!! + manyMixedPhoneExpressions else emptyList()
        val decodedManyMixedCursor = if (manyMixedCursorExpressions.isNotEmpty()) {
            SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                startAfterSourceCursorToken, manyMixedCursorExpressions.size
            )
        } else null
        val useManyMixedKeyset = manyMixedCursorExpressions.isNotEmpty() &&
            (startAfterSourceRows == 0L || decodedManyMixedCursor != null)
        val oneToManyMixedPhoneInfo = if (config.joinMode == SqliteJoinMode.ONE_TO_MANY) {
            validTables[config.phonesTable]
        } else null
        val oneToManyMixedStorageShape = config.joinMode == SqliteJoinMode.ONE_TO_MANY &&
            oneToManyMixedPhoneInfo != null &&
            namesTableInfo.supportsRowId != oneToManyMixedPhoneInfo.supportsRowId
        val oneToManyMixedParentExpressions = if (oneToManyMixedStorageShape)
            orderedKeyExpressions("n", namesTableInfo) else emptyList()
        val oneToManyMixedChildExpressions = if (oneToManyMixedStorageShape)
            orderedKeyExpressions("p", oneToManyMixedPhoneInfo) else emptyList()
        val oneToManyMixedChildRank = oneToManyMixedChildExpressions.firstOrNull()
            ?.let { "CASE WHEN $it IS NULL THEN 0 ELSE 1 END" }
        val oneToManyMixedCursorExpressions = if (
            oneToManyMixedParentExpressions.isNotEmpty() &&
            oneToManyMixedChildExpressions.isNotEmpty()
        ) oneToManyMixedParentExpressions + oneToManyMixedChildRank!! +
            oneToManyMixedChildExpressions else emptyList()
        val decodedOneToManyMixedCursor = if (oneToManyMixedCursorExpressions.isNotEmpty()) {
            SqlitePrimaryKeyCursorToken.decodeSqlLiterals(
                startAfterSourceCursorToken, oneToManyMixedCursorExpressions.size
            )
        } else null
        val useOneToManyMixedKeyset = oneToManyMixedCursorExpressions.isNotEmpty() &&
            (startAfterSourceRows == 0L || decodedOneToManyMixedCursor != null)
        // Old checkpoints without a cursor preserve their OFFSET resume semantics.
        val useKeyset = keysetExpression != null &&
            (startAfterSourceRows == 0L || startAfterSourceKey != null)
        val selectQuery: String
        val queryArgs: Array<String>?
        if (useOneToManyMixedKeyset) {
            val baseProjection = buildString {
                append("n.").append(quoteIdentifier(config.nameColumn))
                config.phoneColumns.forEach { column -> append(", p.").append(quoteIdentifier(column)) }
            }
            val cursorProjection = oneToManyMixedCursorExpressions.mapIndexed { index, expression ->
                "$expression AS __daleel_mixed_1m_cursor_$index"
            }.joinToString(", ")
            val where = decodedOneToManyMixedCursor?.let { values ->
                val terms = oneToManyMixedCursorExpressions.indices.mapNotNull { index ->
                    val current = values[index] ?: return@mapNotNull null
                    val equalPrefix = (0 until index).joinToString(" AND ") { prior ->
                        val priorValue = values[prior]
                        if (priorValue == null) "${oneToManyMixedCursorExpressions[prior]} IS NULL"
                        else "${oneToManyMixedCursorExpressions[prior]} = $priorValue"
                    }
                    val greater = "${oneToManyMixedCursorExpressions[index]} > $current"
                    if (equalPrefix.isEmpty()) "($greater)" else "($equalPrefix AND $greater)"
                }
                " WHERE " + terms.joinToString(" OR ")
            }.orEmpty()
            selectQuery = "SELECT $baseProjection, $cursorProjection " +
                "FROM ${quoteIdentifier(namesTableInfo.name)} n " +
                "LEFT JOIN ${quoteIdentifier(oneToManyMixedPhoneInfo!!.name)} p ON " +
                "n.${quoteIdentifier(config.namesJoinKeyColumn!!)} = p.${quoteIdentifier(config.phonesJoinKeyColumn!!)}" +
                where + " ORDER BY " + oneToManyMixedCursorExpressions.joinToString(", ")
            queryArgs = null
        } else if (useManyMixedKeyset) {
            val baseProjection = buildString {
                append("n.").append(quoteIdentifier(config.nameColumn))
                config.phoneColumns.forEach { column -> append(", p.").append(quoteIdentifier(column)) }
            }
            val cursorProjection = manyMixedCursorExpressions.mapIndexed { index, expression ->
                "$expression AS __daleel_mixed_m2m_cursor_$index"
            }.joinToString(", ")
            val where = decodedManyMixedCursor?.let { values ->
                val terms = manyMixedCursorExpressions.indices.mapNotNull { index ->
                    val current = values[index] ?: return@mapNotNull null
                    val equalPrefix = (0 until index).joinToString(" AND ") { prior ->
                        val priorValue = values[prior]
                        if (priorValue == null) "${manyMixedCursorExpressions[prior]} IS NULL"
                        else "${manyMixedCursorExpressions[prior]} = $priorValue"
                    }
                    val greater = "${manyMixedCursorExpressions[index]} > $current"
                    if (equalPrefix.isEmpty()) "($greater)" else "($equalPrefix AND $greater)"
                }
                " WHERE " + terms.joinToString(" OR ")
            }.orEmpty()
            selectQuery = "SELECT $baseProjection, $cursorProjection " +
                "FROM ${quoteIdentifier(namesTableInfo.name)} n " +
                "LEFT JOIN ${quoteIdentifier(manyMixedBridgeInfo!!.name)} b ON " +
                "n.${quoteIdentifier(config.namesJoinKeyColumn!!)} = b.${quoteIdentifier(config.bridgeToNamesColumn!!)} " +
                "LEFT JOIN ${quoteIdentifier(manyMixedPhoneInfo!!.name)} p ON " +
                "b.${quoteIdentifier(config.bridgeToPhonesColumn!!)} = p.${quoteIdentifier(config.phonesJoinKeyColumn!!)}" +
                where + " ORDER BY " + manyMixedCursorExpressions.joinToString(", ")
            queryArgs = null
        } else if (useManyToManyWithoutRowIdKeyset) {
            val baseProjection = buildString {
                append("n.").append(quoteIdentifier(config.nameColumn))
                config.phoneColumns.forEach { column ->
                    append(", p.").append(quoteIdentifier(column))
                }
            }
            val cursorProjection = manyWithoutRowIdCursorExpressions.mapIndexed { index, expression ->
                "$expression AS __daleel_m2m_pk_cursor_$index"
            }.joinToString(", ")
            val where = decodedManyWithoutRowIdCursor?.let { values ->
                val terms = manyWithoutRowIdCursorExpressions.indices.mapNotNull { index ->
                    val current = values[index] ?: return@mapNotNull null
                    val equalPrefix = (0 until index).joinToString(" AND ") { prior ->
                        val priorValue = values[prior]
                        if (priorValue == null) "${manyWithoutRowIdCursorExpressions[prior]} IS NULL"
                        else "${manyWithoutRowIdCursorExpressions[prior]} = $priorValue"
                    }
                    val greater = "${manyWithoutRowIdCursorExpressions[index]} > $current"
                    if (equalPrefix.isEmpty()) "($greater)" else "($equalPrefix AND $greater)"
                }
                " WHERE " + terms.joinToString(" OR ")
            }.orEmpty()
            selectQuery = "SELECT $baseProjection, $cursorProjection " +
                "FROM ${quoteIdentifier(namesTableInfo.name)} n " +
                "LEFT JOIN ${quoteIdentifier(manyToManyWithoutRowIdBridgeInfo!!.name)} b ON " +
                "n.${quoteIdentifier(config.namesJoinKeyColumn!!)} = b.${quoteIdentifier(config.bridgeToNamesColumn!!)} " +
                "LEFT JOIN ${quoteIdentifier(manyToManyWithoutRowIdPhoneInfo!!.name)} p ON " +
                "b.${quoteIdentifier(config.bridgeToPhonesColumn!!)} = p.${quoteIdentifier(config.phonesJoinKeyColumn!!)}" +
                where + " ORDER BY " + manyWithoutRowIdCursorExpressions.joinToString(", ")
            queryArgs = null
        } else if (useManyToManyKeyset) {
            val baseProjection = buildString {
                append("n.").append(quoteIdentifier(config.nameColumn))
                config.phoneColumns.forEach { column ->
                    append(", p.").append(quoteIdentifier(column))
                }
            }
            val parentKey = manyParentKey
            val bridgeKey = manyBridgeKey
            val phoneKey = manyPhoneKey
            val bridgeRank = "CASE WHEN $bridgeKey IS NULL THEN 0 ELSE 1 END"
            val phoneRank = "CASE WHEN $phoneKey IS NULL THEN 0 ELSE 1 END"
            val where = if (decodedManyCursor != null) {
                " WHERE ($parentKey > ?) OR ($parentKey = ? AND (" +
                    "$bridgeRank > ? OR ($bridgeRank = ? AND $bridgeKey > ?) OR " +
                    "($bridgeRank = ? AND $bridgeKey IS ? AND (" +
                    "$phoneRank > ? OR ($phoneRank = ? AND $phoneKey > ?)))))"
            } else ""
            val args = decodedManyCursor?.let { values ->
                val parent = values[0] ?: throw IllegalArgumentException("مفتاح الأب في نقطة الاستئناف مفقود")
                val bridge = values[1]
                val phone = values[2]
                val bridgeRankValue = if (bridge == null) "0" else "1"
                val phoneRankValue = if (phone == null) "0" else "1"
                arrayOf(
                    parent.toString(), parent.toString(),
                    bridgeRankValue, bridgeRankValue, bridge?.toString() ?: "",
                    bridgeRankValue, bridge?.toString() ?: "",
                    phoneRankValue, phoneRankValue, phone?.toString() ?: ""
                )
            }
            selectQuery = "SELECT $baseProjection, $parentKey AS __daleel_parent_cursor, " +
                "$bridgeKey AS __daleel_bridge_cursor, $phoneKey AS __daleel_phone_cursor " +
                "FROM ${quoteIdentifier(namesTableInfo.name)} n " +
                "LEFT JOIN ${quoteIdentifier(manyToManyBridgeInfo!!.name)} b ON " +
                "n.${quoteIdentifier(config.namesJoinKeyColumn!!)} = b.${quoteIdentifier(config.bridgeToNamesColumn!!)} " +
                "LEFT JOIN ${quoteIdentifier(manyToManyPhoneInfo!!.name)} p ON " +
                "b.${quoteIdentifier(config.bridgeToPhonesColumn!!)} = p.${quoteIdentifier(config.phonesJoinKeyColumn!!)}" +
                where + " ORDER BY $parentKey, $bridgeRank, $bridgeKey, $phoneRank, $phoneKey"
            queryArgs = args
        } else if (useJoinedKeyset) {
            val baseProjection = buildString {
                append("n.").append(quoteIdentifier(config.nameColumn))
                config.phoneColumns.forEach { column ->
                    append(", p.").append(quoteIdentifier(column))
                }
            }
            val parentKey = joinedParentKey
            val childKey = joinedChildKey
            val rank = "CASE WHEN $childKey IS NULL THEN 0 ELSE 1 END"
            val where = if (decodedJoinedCursor != null) {
                " WHERE ($parentKey > ?) OR ($parentKey = ? AND ($rank > ? OR ($rank = ? AND $childKey > ?)))"
            } else ""
            val args = decodedJoinedCursor?.let { values ->
                val parent = values[0] ?: throw IllegalArgumentException("مفتاح الأب في نقطة الاستئناف مفقود")
                val child = values[1]
                val childRank = if (child == null) "0" else "1"
                arrayOf(parent.toString(), parent.toString(), childRank, childRank, child?.toString() ?: "")
            }
            selectQuery = "SELECT $baseProjection, $parentKey AS __daleel_parent_cursor, " +
                "$childKey AS __daleel_child_cursor FROM ${quoteIdentifier(namesTableInfo.name)} n " +
                "LEFT JOIN ${quoteIdentifier(oneToManyPhoneInfo!!.name)} p ON " +
                "n.${quoteIdentifier(config.namesJoinKeyColumn!!)} = p.${quoteIdentifier(config.phonesJoinKeyColumn!!)}" +
                where + " ORDER BY $parentKey, $rank, $childKey"
            queryArgs = args
        } else if (useWithoutRowIdJoinedKeyset) {
            val phoneColumnsSql = config.phoneColumns.joinToString(", ") {
                "p.${quoteIdentifier(it)}"
            }
            val baseProjection = "n.${quoteIdentifier(config.nameColumn)}, $phoneColumnsSql"
            val childRank = "CASE WHEN ${withoutRowIdJoinedChildExpressions.first()} IS NULL THEN 0 ELSE 1 END"
            val keyExpressions = withoutRowIdJoinedParentExpressions + childRank +
                withoutRowIdJoinedChildExpressions
            val cursorProjection = keyExpressions.mapIndexed { index, expression ->
                "$expression AS __daleel_join_pk_cursor_$index"
            }.joinToString(", ")
            val where = decodedWithoutRowIdJoinedCursor?.let { values ->
                val terms = keyExpressions.indices.mapNotNull { index ->
                    val current = values[index] ?: return@mapNotNull null
                    val equalPrefix = (0 until index).joinToString(" AND ") { prior ->
                        val priorValue = values[prior]
                        if (priorValue == null) "${keyExpressions[prior]} IS NULL"
                        else "${keyExpressions[prior]} = $priorValue"
                    }
                    val greater = "${keyExpressions[index]} > $current"
                    if (equalPrefix.isEmpty()) "($greater)" else "($equalPrefix AND $greater)"
                }
                " WHERE " + terms.joinToString(" OR ")
            }.orEmpty()
            selectQuery = "SELECT $baseProjection, $cursorProjection " +
                "FROM ${quoteIdentifier(namesTableInfo.name)} n " +
                "LEFT JOIN ${quoteIdentifier(oneToManyWithoutRowIdPhoneInfo!!.name)} p ON " +
                "n.${quoteIdentifier(config.namesJoinKeyColumn!!)} = p.${quoteIdentifier(config.phonesJoinKeyColumn!!)}" +
                where + " ORDER BY " + keyExpressions.joinToString(", ")
            queryArgs = null
        } else if (useWithoutRowIdKeyset) {
            val phoneColumnsSql = config.phoneColumns.joinToString(", ") {
                "n.${quoteIdentifier(it)}"
            }
            val selectList = if (phoneColumnsSql.isEmpty()) {
                "n.${quoteIdentifier(config.nameColumn)}"
            } else {
                "n.${quoteIdentifier(config.nameColumn)}, $phoneColumnsSql"
            }
            val keyExpressions = withoutRowIdKeyExpressions
            val cursorProjection = keyExpressions.mapIndexed { index, expression ->
                "$expression AS __daleel_pk_cursor_$index"
            }.joinToString(", ")
            val where = decodedWithoutRowIdCursor?.let { values ->
                val terms = keyExpressions.indices.map { index ->
                    val equalPrefix = (0 until index).joinToString(" AND ") { prior ->
                        "${keyExpressions[prior]} = ${values[prior]}"
                    }
                    val greater = "${keyExpressions[index]} > ${values[index]}"
                    if (equalPrefix.isEmpty()) "($greater)" else "($equalPrefix AND $greater)"
                }
                " WHERE " + terms.joinToString(" OR ")
            }.orEmpty()
            selectQuery = "SELECT $selectList, $cursorProjection " +
                "FROM ${quoteIdentifier(namesTableInfo.name)} n" + where +
                " ORDER BY " + keyExpressions.joinToString(", ")
            queryArgs = null
        } else if (useKeyset) {
            val phoneColumnsSql = config.phoneColumns.joinToString(", ") {
                "n.${quoteIdentifier(it)}"
            }
            val selectList = if (phoneColumnsSql.isEmpty()) {
                "n.${quoteIdentifier(config.nameColumn)}"
            } else {
                "n.${quoteIdentifier(config.nameColumn)}, $phoneColumnsSql"
            }
            val fromClause = "FROM ${quoteIdentifier(namesTableInfo.name)} n"
            val keyExpression = keysetExpression
            val projection = "$selectList, $keyExpression AS __daleel_source_cursor"
            selectQuery = if (startAfterSourceKey != null) {
                "SELECT $projection $fromClause WHERE $keyExpression > ? ORDER BY $keyExpression"
            } else {
                "SELECT $projection $fromClause ORDER BY $keyExpression"
            }
            queryArgs = startAfterSourceKey?.let { arrayOf(it.toString()) }
        } else {
            selectQuery = if (startAfterSourceRows > 0L) {
                "$baseSelectQuery LIMIT -1 OFFSET $startAfterSourceRows"
            } else baseSelectQuery
            queryArgs = null
        }
        // All bounded-preview calls start at the beginning, so every query shape can use
        // one SQL LIMIT without OFFSET or a second query over the source.
        val effectiveSelectQuery = if (maxSourceRows != null) {
            "$selectQuery LIMIT $maxSourceRows"
        } else {
            selectQuery
        }
        val phoneCount = config.phoneColumns.size
        val isPlaintext = isPlaintextSqliteFile(file)
        var processed = 0

        suspend fun streamCursor(cursor: android.database.Cursor) {
            var rowIndex = (startAfterSourceRows + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            var scannedRows = startAfterSourceRows
            var rowsSinceResume = 0L
            // Transfer ownership of each bounded batch to the consumer instead of copying
            // its backing contents with toList(). The producer allocates the next batch before
            // suspending, so the consumer can safely retain the delivered list.
            var batch = ArrayList<ParsedContactCandidate>(batchSize)
            var lastSourceKey: Long? = startAfterSourceKey
            var lastSourceCursorToken: String? = if (useJoinedKeyset || useManyToManyKeyset || useWithoutRowIdKeyset || useWithoutRowIdJoinedKeyset || useManyToManyWithoutRowIdKeyset || useManyMixedKeyset || useOneToManyMixedKeyset) startAfterSourceCursorToken else null
            suspend fun flushBatch() {
                val ready = batch
                batch = ArrayList(batchSize)
                processed += ready.size
                onBatchScannedRows(scannedRows)
                onBatchSourceKey(lastSourceKey)
                onBatchSourceCursorToken(lastSourceCursorToken)
                onBatch(ready)
            }
            onRowsScanned(scannedRows)
            while (cursor.moveToNext()) {
                if ((rowsSinceResume and 0x7f) == 0L) coroutineContext.ensureActive()
                if (useKeyset) lastSourceKey = cursor.getLong(cursor.columnCount - 1)
                if (useOneToManyMixedKeyset) {
                    val firstIndex = cursor.columnCount - oneToManyMixedCursorExpressions.size
                    val indices = (firstIndex until cursor.columnCount).toList()
                    lastSourceCursorToken = SqlitePrimaryKeyCursorToken.encode(cursor, indices)
                }
                if (useManyMixedKeyset) {
                    val firstIndex = cursor.columnCount - manyMixedCursorExpressions.size
                    val indices = (firstIndex until cursor.columnCount).toList()
                    lastSourceCursorToken = SqlitePrimaryKeyCursorToken.encode(cursor, indices)
                }
                if (useManyToManyWithoutRowIdKeyset) {
                    val firstIndex = cursor.columnCount - manyWithoutRowIdCursorExpressions.size
                    val indices = (firstIndex until cursor.columnCount).toList()
                    lastSourceCursorToken = SqlitePrimaryKeyCursorToken.encode(cursor, indices)
                }
                if (useWithoutRowIdJoinedKeyset) {
                    val firstIndex = cursor.columnCount - withoutRowIdJoinedCursorSize
                    val indices = (firstIndex until cursor.columnCount).toList()
                    lastSourceCursorToken = SqlitePrimaryKeyCursorToken.encode(cursor, indices)
                } else if (useWithoutRowIdKeyset) {
                    val firstIndex = cursor.columnCount - withoutRowIdPrimaryKeys.size
                    val indices = (firstIndex until cursor.columnCount).toList()
                    lastSourceCursorToken = SqlitePrimaryKeyCursorToken.encode(cursor, indices)
                }
                if (useManyToManyKeyset) {
                    val parentIndex = cursor.columnCount - 3
                    val bridgeIndex = cursor.columnCount - 2
                    val phoneIndex = cursor.columnCount - 1
                    val parentKey = cursor.getLong(parentIndex)
                    val bridgeKey = if (cursor.isNull(bridgeIndex)) null else cursor.getLong(bridgeIndex)
                    val phoneKey = if (cursor.isNull(phoneIndex)) null else cursor.getLong(phoneIndex)
                    lastSourceCursorToken = SqliteRowIdCursorToken.encode(listOf(parentKey, bridgeKey, phoneKey))
                } else if (useJoinedKeyset) {
                    val parentIndex = cursor.columnCount - 2
                    val childIndex = cursor.columnCount - 1
                    val parentKey = cursor.getLong(parentIndex)
                    val childKey = if (cursor.isNull(childIndex)) null else cursor.getLong(childIndex)
                    lastSourceCursorToken = SqliteRowIdCursorToken.encode(listOf(parentKey, childKey))
                }
                // Keep the database's mapped values byte-for-byte at the text-value level:
                // no trim, digit conversion, whitespace folding, or Arabic normalization here.
                val rawName = safeCursorString(cursor, 0)
                var emittedPhone = false
                for (phoneIndex in 0 until phoneCount) {
                    val rawPhone = safeCursorString(cursor, 1 + phoneIndex)
                    if (rawPhone.isNotBlank()) {
                        batch.add(
                            ParsedContactCandidate(
                                rawName = rawName,
                                rawPhone = rawPhone,
                                sheetOrTableName = config.phonesTable ?: config.namesTable,
                                rowNumber = rowIndex,
                                sourceColumnName = config.phoneColumns[phoneIndex]
                            )
                        )
                        emittedPhone = true
                    }
                }
                if (!emittedPhone && rawName.isNotBlank()) {
                    batch.add(
                        ParsedContactCandidate(
                            rawName = rawName,
                            rawPhone = "",
                            sheetOrTableName = config.namesTable,
                            rowNumber = rowIndex,
                            sourceColumnName = config.nameColumn
                        )
                    )
                }
                if (rowIndex < Int.MAX_VALUE) rowIndex++
                scannedRows++
                rowsSinceResume++
                if (scannedRows % ROW_PROGRESS_INTERVAL == 0L) {
                    onRowsScanned(scannedRows)
                    flushBatch() // checkpoint even when a long block contains no usable candidates
                } else if (batch.size >= batchSize) {
                    flushBatch()
                }
            }
            flushBatch() // commits the final partial batch and final source-row offset
            onRowsScanned(scannedRows)
        }

        if (isPlaintext && passphrase.isNullOrEmpty()) {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                db.rawQuery(effectiveSelectQuery, queryArgs).use { cursor ->
                    streamCursor(cursor)
                }
            }
        } else {
            System.loadLibrary("sqlcipher")
            CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase.orEmpty(),
                null,
                CipherSQLiteDatabase.OPEN_READONLY,
                null
            ).use { db ->
                db.rawQuery(selectQuery, queryArgs).use { cursor ->
                    streamCursor(cursor)
                }
            }
        }
        return processed
    }

    fun extractCandidates(
        file: File,
        tables: List<SqliteTableInfo>,
        config: SqliteMappingConfig,
        passphrase: String? = null
    ): List<ParsedContactCandidate> {
        val validTables = tables.associateBy { it.name }
        val namesTableInfo = validTables[config.namesTable]
            ?: throw IllegalArgumentException("جدول الأسماء غير موجود في قاعدة المصدر")
        require(namesTableInfo.columns.any { it.name == config.nameColumn }) {
            "عمود الاسم غير صالح"
        }

        val selectQuery = buildValidatedSelectQuery(validTables, config)
        val phoneCount = config.phoneColumns.size
        val results = ArrayList<ParsedContactCandidate>()

        val isPlaintext = isPlaintextSqliteFile(file)
        if (isPlaintext && passphrase.isNullOrEmpty()) {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                db.rawQuery(selectQuery, null).use { cursor ->
                    collectCursorRows(cursor, config, phoneCount, results)
                }
            }
        } else {
            System.loadLibrary("sqlcipher")
            CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase.orEmpty(),
                null,
                CipherSQLiteDatabase.OPEN_READONLY,
                null
            ).use { db ->
                db.rawQuery(selectQuery, null).use { cursor ->
                    collectCursorRows(cursor, config, phoneCount, results)
                }
            }
        }
        return results
    }

    private fun collectCursorRows(
        cursor: android.database.Cursor,
        config: SqliteMappingConfig,
        phoneCount: Int,
        out: MutableList<ParsedContactCandidate>
    ) {
        var rowIndex = 1
        while (cursor.moveToNext()) {
            val rawName = safeCursorString(cursor, 0)
            var emittedPhone = false
            for (phoneIndex in 0 until phoneCount) {
                val rawPhone = safeCursorString(cursor, 1 + phoneIndex)
                if (rawPhone.isNotBlank()) {
                    out.add(
                        ParsedContactCandidate(
                            rawName = rawName,
                            rawPhone = rawPhone,
                            sheetOrTableName = config.phonesTable ?: config.namesTable,
                            rowNumber = rowIndex,
                            sourceColumnName = config.phoneColumns[phoneIndex]
                        )
                    )
                    emittedPhone = true
                }
            }
            if (!emittedPhone && rawName.isNotBlank()) {
                out.add(
                    ParsedContactCandidate(
                        rawName = rawName,
                        rawPhone = "",
                        sheetOrTableName = config.namesTable,
                        rowNumber = rowIndex,
                        sourceColumnName = config.nameColumn
                    )
                )
            }
            rowIndex++
        }
    }

    /**
     * Produces a total order without forcing avoidable global sorts.
     *
     * For ordinary rowid tables, the hidden rowid (or its INTEGER PRIMARY KEY alias)
     * is already unique and is the table's natural B-tree order. Ordering by declared
     * non-unique/composite columns before rowid can force SQLite to build a temporary
     * sort over millions of rows, so it is deliberately not used here.
     *
     * WITHOUT ROWID tables are stored by their declared PRIMARY KEY. Preserve the
     * exact PK ordinal reported by PRAGMA table_info rather than physical column order;
     * this lets SQLite follow the table's primary B-tree order.
     */
    private fun stableOrder(alias: String, table: SqliteTableInfo): String {
        val primaryKeys = table.columns
            .filter { it.isPrimaryKey }
            .sortedBy { it.primaryKeyPosition }

        if (!table.supportsRowId) {
            require(primaryKeys.isNotEmpty()) {
                "تعذر ضمان ترتيب ثابت لجدول '${table.name}'؛ لا يوجد مفتاح أساسي صالح للاستئناف."
            }
            return primaryKeys.joinToString(", ") {
                "$alias.${quoteIdentifier(it.name)}"
            }
        }

        val declaredNames = table.columns.map { it.name.lowercase() }.toSet()
        val accessibleRowIdAlias = listOf("rowid", "_rowid_", "oid")
            .firstOrNull { it !in declaredNames }

        if (accessibleRowIdAlias != null) {
            return "$alias.${quoteIdentifier(accessibleRowIdAlias)}"
        }

        // A single INTEGER PRIMARY KEY is itself a unique rowid alias even if the
        // table also declares columns named rowid, _rowid_, and oid.
        val integerPrimaryKey = primaryKeys.singleOrNull()
            ?.takeIf { it.type.trim().equals("INTEGER", ignoreCase = true) }
        if (integerPrimaryKey != null) {
            return "$alias.${quoteIdentifier(integerPrimaryKey.name)}"
        }

        throw IllegalArgumentException(
            "تعذر ضمان ترتيب ثابت لجدول '${table.name}'؛ أعمدة rowid و_rowid_ وoid محجوبة " +
                "ولا يوجد مفتاح أساسي أحادي من نوع INTEGER. لا يمكن استئناف الاستيراد بأمان."
        )
    }

    private fun buildValidatedSelectQuery(
        validTables: Map<String, SqliteTableInfo>,
        config: SqliteMappingConfig
    ): String {
        val namesTable = validTables[config.namesTable]!!
        requireColumn(namesTable, config.nameColumn)
        require(config.phoneColumns.none(::isForbiddenPhoneColumnName)) {
            "لا يجوز استخدام id أو أي عمود ينتهي بـ _id كرقم هاتف."
        }

        return when (config.joinMode) {
            SqliteJoinMode.SINGLE_TABLE -> {
                config.phoneColumns.forEach { requireColumn(namesTable, it) }
                val phoneColsSql = config.phoneColumns.joinToString(", ") {
                    "n.${quoteIdentifier(it)}"
                }
                val selectList = if (phoneColsSql.isEmpty()) {
                    "n.${quoteIdentifier(config.nameColumn)}"
                } else {
                    "n.${quoteIdentifier(config.nameColumn)}, $phoneColsSql"
                }
                "SELECT $selectList FROM ${quoteIdentifier(namesTable.name)} n ORDER BY ${stableOrder("n", namesTable)}"
            }

            SqliteJoinMode.ONE_TO_MANY -> {
                val phonesTable = validTables[config.phonesTable]
                    ?: throw IllegalArgumentException("جدول الأرقام غير محدد")
                val nKey = config.namesJoinKeyColumn ?: throw IllegalArgumentException("مفتاح الربط للأسماء مطلوب")
                val pKey = config.phonesJoinKeyColumn ?: throw IllegalArgumentException("مفتاح الربط للأرقام مطلوب")
                requireColumn(namesTable, nKey)
                requireColumn(phonesTable, pKey)
                config.phoneColumns.forEach { requireColumn(phonesTable, it) }
                val phoneColsSql = config.phoneColumns.joinToString(", ") {
                    "p.${quoteIdentifier(it)}"
                }
                """
                SELECT n.${quoteIdentifier(config.nameColumn)}, $phoneColsSql
                FROM ${quoteIdentifier(namesTable.name)} n
                LEFT JOIN ${quoteIdentifier(phonesTable.name)} p
                  ON n.${quoteIdentifier(nKey)} = p.${quoteIdentifier(pKey)}
                ORDER BY ${stableOrder("n", namesTable)}, ${stableOrder("p", phonesTable)}
                """.trimIndent()
            }

            SqliteJoinMode.MANY_TO_MANY -> {
                val phonesTable = validTables[config.phonesTable]
                    ?: throw IllegalArgumentException("جدول الأرقام غير محدد")
                val bridgeTable = validTables[config.bridgeTable]
                    ?: throw IllegalArgumentException("الجدول الوسيط غير محدد")
                val nKey = config.namesJoinKeyColumn ?: throw IllegalArgumentException("مفتاح الربط للأسماء مطلوب")
                val pKey = config.phonesJoinKeyColumn ?: throw IllegalArgumentException("مفتاح الربط للأرقام مطلوب")
                val bName = config.bridgeToNamesColumn ?: throw IllegalArgumentException("عمود الربط مع الأسماء مطلوب")
                val bPhone = config.bridgeToPhonesColumn ?: throw IllegalArgumentException("عمود الربط مع الأرقام مطلوب")

                requireColumn(namesTable, nKey)
                requireColumn(phonesTable, pKey)
                requireColumn(bridgeTable, bName)
                requireColumn(bridgeTable, bPhone)
                config.phoneColumns.forEach { requireColumn(phonesTable, it) }

                val phoneColsSql = config.phoneColumns.joinToString(", ") {
                    "p.${quoteIdentifier(it)}"
                }
                """
                SELECT n.${quoteIdentifier(config.nameColumn)}, $phoneColsSql
                FROM ${quoteIdentifier(namesTable.name)} n
                LEFT JOIN ${quoteIdentifier(bridgeTable.name)} b
                  ON n.${quoteIdentifier(nKey)} = b.${quoteIdentifier(bName)}
                LEFT JOIN ${quoteIdentifier(phonesTable.name)} p
                  ON b.${quoteIdentifier(bPhone)} = p.${quoteIdentifier(pKey)}
                ORDER BY ${stableOrder("n", namesTable)}, ${stableOrder("b", bridgeTable)}, ${stableOrder("p", phonesTable)}
                """.trimIndent()
            }
        }
    }

    private fun requireColumn(table: SqliteTableInfo, column: String) {
        require(table.columns.any { it.name == column }) {
            "العمود '$column' غير موجود في الجدول '${table.name}'"
        }
    }

    private fun detectTableColumns(
        cols: List<SqliteColumnInfo>,
        fks: List<SqliteForeignKeyInfo>,
        samples: List<List<String>>
    ): Pair<String?, List<String>> {
        val fkColumns = fks.map { it.fromColumn }.toSet()
        val phoneCols = mutableListOf<String>()
        var bestNameCol: String? = null
        var bestNameScore = -1.0

        cols.forEachIndexed { idx, col ->
            val lowerCol = col.name.lowercase()
            val isJoinIdCol = col.isPrimaryKey ||
                col.name in fkColumns ||
                lowerCol == "id" ||
                lowerCol.endsWith("_id")
            if (isJoinIdCol) return@forEachIndexed

            val values = samples.mapNotNull { it.getOrNull(idx)?.takeIf { v -> v.isNotBlank() } }
            val phoneRatio = if (values.isNotEmpty()) {
                values.count { ColumnDetector.looksLikePhoneValue(it) }.toDouble() / values.size
            } else 0.0

            val isPhoneByName = ColumnDetector.isPhoneColumnName(col.name)
            if (isPhoneByName || phoneRatio >= 0.5) {
                phoneCols.add(col.name)
            } else {
                var score = if (ColumnDetector.isNameColumnName(col.name)) 5.0 else 0.0
                if (values.isNotEmpty()) {
                    val textRatio = values.count { v -> v.any { it.isLetter() } }.toDouble() / values.size
                    score += textRatio * 3.0
                }
                if (score > bestNameScore && score >= 2.0) {
                    bestNameScore = score
                    bestNameCol = col.name
                }
            }
        }
        return bestNameCol to phoneCols
    }

    private fun quoteIdentifier(identifier: String): String {
        return "\"" + identifier.replace("\"", "\"\"") + "\""
    }

    /**
     * Schema inspection is only for column discovery and sample display. It must not fail
     * because an unrelated column stores arbitrary binary BLOB data. The selected data path
     * below remains strict and rejects BLOB values that cannot safely be decoded as text.
     */
    private fun safeCursorStringForSchemaInspection(
        cursor: android.database.Cursor,
        index: Int
    ): String {
        if (cursor.getType(index) != android.database.Cursor.FIELD_TYPE_BLOB) {
            return safeCursorString(cursor, index)
        }
        return runCatching {
            decodeTextBlob(cursor.getBlob(index), cursor.getColumnName(index))
        }.getOrDefault("")
    }

    private fun safeCursorString(cursor: android.database.Cursor, index: Int): String {
        return when (cursor.getType(index)) {
            android.database.Cursor.FIELD_TYPE_NULL -> ""
            // Cursor.getString preserves SQLite's textual rendering of INTEGER/REAL values
            // (including a stored REAL such as 2.0); do not silently coerce it to 2.
            android.database.Cursor.FIELD_TYPE_BLOB ->
                decodeTextBlob(cursor.getBlob(index), cursor.getColumnName(index))
            else -> cursor.getString(index).orEmpty()
        }
    }

    /**
     * Some legacy contact databases store text columns with SQLite's BLOB storage class.
     * Decode recognized UTF encodings strictly. Arbitrary binary data must fail explicitly;
     * silently replacing a phone/name with an empty string would lose source information.
     */
    private fun decodeTextBlob(bytes: ByteArray, columnName: String): String {
        if (bytes.isEmpty()) return ""
        val charset: java.nio.charset.Charset
        val offset: Int
        when {
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() -> {
                charset = StandardCharsets.UTF_8
                offset = 3
            }
            bytes.size >= 2 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() -> {
                charset = StandardCharsets.UTF_16LE
                offset = 2
            }
            bytes.size >= 2 &&
                bytes[0] == 0xFE.toByte() &&
                bytes[1] == 0xFF.toByte() -> {
                charset = StandardCharsets.UTF_16BE
                offset = 2
            }
            else -> {
                charset = StandardCharsets.UTF_8
                offset = 0
            }
        }

        return try {
            val decoded = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
                .toString()
            require('\u0000' !in decoded) {
                "contains embedded NUL characters"
            }
            decoded
        } catch (error: Exception) {
            throw SqliteDbInspectionException(
                "عمود '$columnName' يحتوي قيمة BLOB ليست نص UTF-8 أو UTF-16 صالحًا؛ " +
                    "أوقفنا الاستيراد لتجنب فقد الاسم أو الرقم.",
                false
            )
        }
    }
}
