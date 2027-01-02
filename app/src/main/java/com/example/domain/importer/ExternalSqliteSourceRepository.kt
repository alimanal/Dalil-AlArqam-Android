package com.example.domain.importer

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase as FrameworkSQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import androidx.work.Data
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import android.net.Uri
import org.json.JSONArray
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.data.db.entity.ExternalSqliteMappingEntity
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.ArabicNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Owns the durable registry of external SQLite files. It stores metadata only;
 * source records remain untouched in their own database file.
 */
class ExternalSqliteSourceRepository(
    contentResolver: ContentResolver,
    private val database: DaleelDatabase,
    private val appContext: Context,
    private val filesDir: File
) {
    // Instrumentation seam: allows deterministic cancellation while a sidecar batch is uncommitted.
    internal var phoneIndexRowObserver: (() -> Unit)? = null
    internal var nameIndexRowObserver: (() -> Unit)? = null
    private val store = SqliteSourceFileStore(contentResolver, filesDir, appContext)
    private val dao get() = database.externalSqliteSourceDao()
    private val mappingDao get() = database.externalSqliteMappingDao()
    private val unlockedPassphrases = ConcurrentHashMap<Long, String>()
    private val credentialStore = ExternalSqliteCredentialStore(appContext)
    private val sidecarKeyStore by lazy {
        ExternalSqliteSidecarKeyStore(File(filesDir, "sqlite-source-index-keys"))
    }

    data class Registration(
        val source: ExternalSqliteSourceEntity,
        val indexes: List<SqliteSourceSearchEngine.SourceIndexInfo>,
        val alreadyRegistered: Boolean,
        val backgroundCredentialSaved: Boolean = false
    )

    suspend fun register(
        uri: Uri,
        displayName: String,
        tableName: String,
        nameColumn: String,
        phoneColumn: String,
        passphrase: String? = null,
        rememberPassphraseForBackground: Boolean = false,
        phoneColumns: List<String> = listOf(phoneColumn)
    ): Registration {
        val staged = store.stage(uri)
        return registerStagedFile(
            stagedFile = staged.file,
            contentHash = staged.sha256,
            sizeBytes = staged.sizeBytes,
            displayName = displayName,
            tableName = tableName,
            nameColumn = nameColumn,
            phoneColumn = phoneColumn,
            phoneColumns = phoneColumns,
            passphrase = passphrase,
            rememberPassphraseForBackground = rememberPassphraseForBackground
        )
    }

    /**
     * Registers an already staged file without copying it again. The caller transfers ownership
     * of this app-private SQLite file to the registry on success.
     */
    suspend fun registerStagedFile(
        stagedFile: File,
        contentHash: String,
        sizeBytes: Long,
        displayName: String,
        tableName: String,
        nameColumn: String,
        phoneColumn: String,
        phoneColumns: List<String> = listOf(phoneColumn),
        passphrase: String? = null,
        rememberPassphraseForBackground: Boolean = false,
        validatePhoneColumnsInSourceTable: Boolean = true,
        persistLegacySingleTableMapping: Boolean = true
    ): Registration {
        val selectedPhoneColumns = phoneColumns.filter { it.isNotBlank() }.distinct()
        require(selectedPhoneColumns.none(SqliteDbImporter::isForbiddenPhoneColumnName)) {
            "لا يجوز استخدام id أو أي عمود ينتهي بـ _id كرقم هاتف."
        }
        require(tableName.isNotBlank() && nameColumn.isNotBlank() && selectedPhoneColumns.isNotEmpty()) {
            "يجب تحديد الجدول وعمود الاسم وعمود رقم واحد على الأقل."
        }
        require(stagedFile.isFile && stagedFile.canRead()) { "نسخة قاعدة البيانات المجهزة غير موجودة." }
        try {
            val indexes = SqliteSourceSearchEngine.inspectIndexes(stagedFile, tableName, passphrase)
            val schema = SqliteSourceSearchEngine.inspectTableColumns(stagedFile, tableName, passphrase)
            require(nameColumn in schema && (!validatePhoneColumnsInSourceTable || selectedPhoneColumns.all { it in schema })) {
                "أحد الأعمدة المحددة غير موجود في جدول قاعدة البيانات."
            }
            // Use the same native-index detector as mapping validation and query planning.
            // INTEGER PRIMARY KEY aliases rowid and is searchable without a separate index_list row.
            val sourcePhoneColumnsIndexed = !validatePhoneColumnsInSourceTable || selectedPhoneColumns.all { selected ->
                SqliteSourceSearchEngine.hasLeadingIndex(stagedFile, tableName, selected, passphrase)
            }
            val existing = dao.findByContentHash(contentHash)
            if (existing != null) {
                store.delete(stagedFile)
                val updated = existing.copy(
                    tableName = tableName,
                    nameColumn = nameColumn,
                    phoneColumn = selectedPhoneColumns.first(),
                    phoneColumnsJson = JSONArray(selectedPhoneColumns).toString(),
                    indexingState = if (sourcePhoneColumnsIndexed) "READY" else "INDEX_REQUIRED",
                    lastVerifiedAt = System.currentTimeMillis()
                )
                dao.update(updated)
                if (persistLegacySingleTableMapping) persistLegacyMapping(updated)
                if (!passphrase.isNullOrEmpty()) unlockedPassphrases[existing.id] = passphrase
                val credentialSaved = updateBackgroundCredential(existing.id, passphrase, rememberPassphraseForBackground)
                return Registration(updated, indexes, true, credentialSaved)
            }
            val source = ExternalSqliteSourceEntity(
                displayName = displayName,
                filePath = stagedFile.absolutePath,
                contentHash = contentHash,
                fileSizeBytes = sizeBytes,
                tableName = tableName,
                nameColumn = nameColumn,
                phoneColumn = selectedPhoneColumns.first(),
                phoneColumnsJson = JSONArray(selectedPhoneColumns).toString(),
                encrypted = !passphrase.isNullOrEmpty(),
                indexingState = if (sourcePhoneColumnsIndexed) "READY" else "INDEX_REQUIRED",
                lastVerifiedAt = System.currentTimeMillis()
            )
            val id = dao.insert(source)
            if (id < 0L) {
                store.delete(stagedFile)
                val duplicate = dao.findByContentHash(contentHash)
                    ?: throw IllegalStateException("تعذر تسجيل قاعدة البيانات.")
                val updated = duplicate.copy(
                    tableName = tableName,
                    nameColumn = nameColumn,
                    phoneColumn = selectedPhoneColumns.first(),
                    phoneColumnsJson = JSONArray(selectedPhoneColumns).toString(),
                    indexingState = if (sourcePhoneColumnsIndexed) "READY" else "INDEX_REQUIRED",
                    lastVerifiedAt = System.currentTimeMillis()
                )
                dao.update(updated)
                if (persistLegacySingleTableMapping) persistLegacyMapping(updated)
                if (!passphrase.isNullOrEmpty()) unlockedPassphrases[duplicate.id] = passphrase
                val credentialSaved = updateBackgroundCredential(duplicate.id, passphrase, rememberPassphraseForBackground)
                return Registration(updated, indexes, true, credentialSaved)
            }
            val registeredSource = source.copy(id = id)
            if (persistLegacySingleTableMapping) persistLegacyMapping(registeredSource)
            if (!passphrase.isNullOrEmpty()) unlockedPassphrases[id] = passphrase
            val credentialSaved = updateBackgroundCredential(id, passphrase, rememberPassphraseForBackground)

            return Registration(registeredSource, indexes, false, credentialSaved)
        } catch (error: Throwable) {
            // Do not replace the source inspection/registration exception with a cleanup exception.
            runCatching {
                check(store.delete(stagedFile)) { "تعذر حذف النسخة المرحلية بعد فشل التسجيل." }
            }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }


    /**
     * Registers a complete multi-table source for the relational explorer only.
     *
     * No contact mapping, phone/name index, sidecar, or row import is created. Empty legacy
     * mapping columns are an explicit marker that makes every phone-lookup path skip this source;
     * the relational explorer still reads the original file in OPEN_READONLY mode.
     */
    suspend fun registerExplorerOnlyStagedFile(
        stagedFile: File,
        contentHash: String,
        sizeBytes: Long,
        displayName: String,
        passphrase: String? = null,
        rememberPassphraseForBackground: Boolean = false
    ): Registration {
        require(stagedFile.isFile && stagedFile.canRead()) {
            "نسخة قاعدة البيانات المجهزة غير موجودة أو غير قابلة للقراءة."
        }
        try {
            val existing = dao.findByContentHash(contentHash)
            if (existing != null) {
                store.delete(stagedFile)
                if (!passphrase.isNullOrEmpty()) unlockedPassphrases[existing.id] = passphrase
                val credentialSaved = updateBackgroundCredential(
                    existing.id, passphrase, rememberPassphraseForBackground
                )
                return Registration(existing, emptyList(), true, credentialSaved)
            }

            val source = ExternalSqliteSourceEntity(
                displayName = displayName,
                filePath = stagedFile.absolutePath,
                contentHash = contentHash,
                fileSizeBytes = sizeBytes,
                tableName = ALL_TABLES_READ_ONLY_MARKER,
                nameColumn = "",
                phoneColumn = "",
                phoneColumnsJson = "[]",
                encrypted = !passphrase.isNullOrEmpty(),
                indexingState = "NOT_REQUIRED",
                nameIndexState = "NOT_REQUIRED",
                statisticsState = "NOT_REQUIRED",
                lastVerifiedAt = System.currentTimeMillis()
            )
            val id = dao.insert(source)
            if (id < 0L) {
                store.delete(stagedFile)
                val duplicate = dao.findByContentHash(contentHash)
                    ?: throw IllegalStateException("تعذر تسجيل قاعدة البيانات للاستكشاف الشامل.")
                if (!passphrase.isNullOrEmpty()) unlockedPassphrases[duplicate.id] = passphrase
                val credentialSaved = updateBackgroundCredential(
                    duplicate.id, passphrase, rememberPassphraseForBackground
                )
                return Registration(duplicate, emptyList(), true, credentialSaved)
            }

            if (!passphrase.isNullOrEmpty()) unlockedPassphrases[id] = passphrase
            val credentialSaved = updateBackgroundCredential(id, passphrase, rememberPassphraseForBackground)
            return Registration(source.copy(id = id), emptyList(), false, credentialSaved)
        } catch (error: Throwable) {
            runCatching {
                if (stagedFile.exists()) check(store.delete(stagedFile)) {
                    "تعذر حذف النسخة المرحلية بعد فشل تسجيل المصدر الشامل."
                }
            }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    /**
     * Persists one logical mapping without copying or modifying the external SQLite file.
     * The source remains a single physical file; mappings are small Room metadata rows.
     */
    suspend fun saveMappingConfig(sourceId: Long, config: SqliteMappingConfig): Long {
        val source = dao.getById(sourceId)
            ?: throw IllegalArgumentException("مصدر قاعدة البيانات غير موجود.")
        val passphrase = unlockedPassphrases[sourceId]
        require(!source.encrypted || !passphrase.isNullOrEmpty()) {
            "افتح قاعدة البيانات المشفرة قبل تعديل الربط."
        }
        val file = File(source.filePath)
        require(file.isFile && file.canRead()) { "ملف قاعدة البيانات المسجل غير موجود." }
        require(config.nameColumn.isNotBlank() && config.namesTable.isNotBlank()) {
            "حدد جدول الأسماء وعمود الاسم."
        }
        require(config.phoneColumns.none(SqliteDbImporter::isForbiddenPhoneColumnName)) {
            "لا يجوز استخدام id أو أي عمود ينتهي بـ _id كرقم هاتف."
        }
        val namesColumns = SqliteSourceSearchEngine.inspectTableColumns(file, config.namesTable, passphrase)
        require(config.nameColumn in namesColumns) { "عمود الاسم غير موجود في جدول الأسماء." }

        val phoneTable = if (config.joinMode == SqliteJoinMode.SINGLE_TABLE) {
            config.namesTable
        } else {
            config.phonesTable?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("حدد جدول الأرقام.")
        }
        val phoneSchema = if (phoneTable == config.namesTable) namesColumns
            else SqliteSourceSearchEngine.inspectTableColumns(file, phoneTable, passphrase)
        require(config.phoneColumns.isNotEmpty() && config.phoneColumns.all { it in phoneSchema }) {
            "يجب تحديد عمود رقم واحد على الأقل من جدول الأرقام."
        }

        // Validate the source's own B-tree indexes before accepting a mapping. No index
        // is ever created here: unsupported mappings are rejected rather than full-scanned.
        config.phoneColumns.forEach { column ->
            require(SqliteSourceSearchEngine.hasLeadingIndex(file, phoneTable, column, passphrase)) {
                "عمود الرقم $column لا يملك فهرساً أصلياً مناسباً؛ لن ننشئ فهرساً مساعداً أو نفحص الجدول كاملاً."
            }
        }
        // A native name index is optional for registration. Its absence disables
        // name-prefix search only; it must not block exact phone lookup through the
        // selected phone column's original index. No source index is ever created.
        when (config.joinMode) {
            SqliteJoinMode.SINGLE_TABLE -> Unit
            SqliteJoinMode.ONE_TO_MANY -> {
                val namesKey = config.namesJoinKeyColumn
                    ?: throw IllegalArgumentException("حدد مفتاح الربط في جدول الأسماء.")
                val phonesKey = config.phonesJoinKeyColumn
                    ?: throw IllegalArgumentException("حدد مفتاح الربط في جدول الأرقام.")
                require(namesKey in namesColumns && phonesKey in phoneSchema) {
                    "أحد أعمدة الربط غير موجود."
                }
                require(SqliteSourceSearchEngine.hasLeadingIndex(file, config.namesTable, namesKey, passphrase)) {
                    "مفتاح الربط في جدول الأسماء لا يملك فهرساً أصلياً."
                }
                require(SqliteSourceSearchEngine.hasLeadingIndex(file, phoneTable, phonesKey, passphrase)) {
                    "مفتاح الربط في جدول الأرقام لا يملك فهرساً أصلياً."
                }
            }
            SqliteJoinMode.MANY_TO_MANY -> {
                val namesKey = config.namesJoinKeyColumn
                    ?: throw IllegalArgumentException("حدد مفتاح جدول الأسماء.")
                val phonesKey = config.phonesJoinKeyColumn
                    ?: throw IllegalArgumentException("حدد مفتاح جدول الأرقام.")
                val bridge = config.bridgeTable?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("حدد جدول الربط الوسيط.")
                val bridgeSchema = SqliteSourceSearchEngine.inspectTableColumns(file, bridge, passphrase)
                require(namesKey in namesColumns && phonesKey in phoneSchema) {
                    "أحد أعمدة الربط في الجداول الأساسية غير موجود."
                }
                val bridgeNamesKey = config.bridgeToNamesColumn
                    ?: throw IllegalArgumentException("حدد عمود الربط بجدول الأسماء.")
                val bridgePhonesKey = config.bridgeToPhonesColumn
                    ?: throw IllegalArgumentException("حدد عمود الربط بجدول الأرقام.")
                require(bridgeNamesKey in bridgeSchema && bridgePhonesKey in bridgeSchema) {
                    "أعمدة الربط الوسيط غير موجودة."
                }
                require(SqliteSourceSearchEngine.hasLeadingIndex(file, bridge, bridgeNamesKey, passphrase)) {
                    "عمود الربط الوسيط بالأسماء لا يملك فهرساً أصلياً."
                }
                require(SqliteSourceSearchEngine.hasLeadingIndex(file, bridge, bridgePhonesKey, passphrase)) {
                    "عمود الربط الوسيط بالأرقام لا يملك فهرساً أصلياً."
                }
                require(SqliteSourceSearchEngine.hasLeadingIndex(file, config.namesTable, namesKey, passphrase)) {
                    "مفتاح جدول الأسماء لا يملك فهرساً أصلياً."
                }
                require(SqliteSourceSearchEngine.hasLeadingIndex(file, phoneTable, phonesKey, passphrase)) {
                    "مفتاح جدول الأرقام لا يملك فهرساً أصلياً."
                }
            }
        }

        val canonical = listOf(
            config.joinMode.name, config.namesTable, config.nameColumn,
            config.namesJoinKeyColumn.orEmpty(), phoneTable,
            config.phoneColumns.joinToString("\u001f"), config.phonesJoinKeyColumn.orEmpty(),
            config.bridgeTable.orEmpty(), config.bridgeToNamesColumn.orEmpty(),
            config.bridgeToPhonesColumn.orEmpty()
        ).joinToString("\u001e")
        val key = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        return mappingDao.replaceLegacyMapping(
            ExternalSqliteMappingEntity(
                sourceId = sourceId,
                mappingKey = key,
                joinMode = config.joinMode.name,
                namesTable = config.namesTable,
                nameColumn = config.nameColumn,
                namesJoinKeyColumn = config.namesJoinKeyColumn,
                phonesTable = if (config.joinMode == SqliteJoinMode.SINGLE_TABLE) null else phoneTable,
                phoneColumnsJson = JSONArray(config.phoneColumns).toString(),
                phonesJoinKeyColumn = config.phonesJoinKeyColumn,
                bridgeTable = config.bridgeTable,
                bridgeToNamesColumn = config.bridgeToNamesColumn,
                bridgeToPhonesColumn = config.bridgeToPhonesColumn
            )
        )
    }

    suspend fun getMappingConfigs(sourceId: Long): List<SqliteMappingConfig> {
        // v13 legacy sources stored their original single phone column separately.
        // Keep migration SQL independent of JSON1 and avoid manually escaping arbitrary
        // SQLite identifiers into JSON; an empty legacy mapping resolves from this source row.
        val legacyPhoneColumns = dao.getById(sourceId)?.let(::selectedPhoneColumns).orEmpty()
        return mappingDao.getEnabledForSource(sourceId).mapNotNull { mapping ->
            val mode = runCatching { SqliteJoinMode.valueOf(mapping.joinMode) }.getOrNull()
                ?: return@mapNotNull null
            val storedPhoneColumns = runCatching {
                val json = JSONArray(mapping.phoneColumnsJson)
                (0 until json.length()).mapNotNull { index ->
                    json.optString(index).takeIf { it.isNotBlank() }
                }.distinct()
            }.getOrDefault(emptyList())
            // Defend against mappings saved by older versions that could contain id/_id.
            val phoneColumns = storedPhoneColumns.ifEmpty {
                if (mode == SqliteJoinMode.SINGLE_TABLE) legacyPhoneColumns else emptyList()
            }.filterNot(SqliteDbImporter::isForbiddenPhoneColumnName)
            if (phoneColumns.isEmpty()) return@mapNotNull null
            SqliteMappingConfig(
                joinMode = mode,
                namesTable = mapping.namesTable,
                nameColumn = mapping.nameColumn,
                namesJoinKeyColumn = mapping.namesJoinKeyColumn,
                phonesTable = mapping.phonesTable,
                phoneColumns = phoneColumns,
                phonesJoinKeyColumn = mapping.phonesJoinKeyColumn,
                bridgeTable = mapping.bridgeTable,
                bridgeToNamesColumn = mapping.bridgeToNamesColumn,
                bridgeToPhonesColumn = mapping.bridgeToPhonesColumn
            )
        }
    }

    suspend fun removeMapping(sourceId: Long, mappingId: Long) {
        mappingDao.delete(sourceId, mappingId)
    }

    private suspend fun persistLegacyMapping(source: ExternalSqliteSourceEntity) {
        val phoneColumns = selectedPhoneColumns(source)
        val canonical = listOf(
            "SINGLE_TABLE", source.tableName, source.nameColumn,
            phoneColumns.joinToString("\u001f")
        ).joinToString("\u001e")
        val key = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        mappingDao.replaceLegacyMapping(
            ExternalSqliteMappingEntity(
                sourceId = source.id,
                mappingKey = key,
                joinMode = SqliteJoinMode.SINGLE_TABLE.name,
                namesTable = source.tableName,
                nameColumn = source.nameColumn,
                phoneColumnsJson = JSONArray(phoneColumns).toString()
            )
        )
    }

    /**
     * Uses legacy source columns only for databases registered before logical mappings existed.
     * An existing but disabled mapping must never silently reactivate the legacy table mapping.
     */
    private suspend fun effectiveMappingConfigs(source: ExternalSqliteSourceEntity): List<SqliteMappingConfig> {
        if (mappingDao.getForSource(source.id).isNotEmpty()) return getMappingConfigs(source.id)
        if (source.phoneColumn.isBlank()) return emptyList()
        return listOf(
            SqliteMappingConfig(
                joinMode = SqliteJoinMode.SINGLE_TABLE,
                namesTable = source.tableName,
                nameColumn = source.nameColumn,
                phoneColumns = selectedPhoneColumns(source)
            )
        )
    }

    /** Returns selected phone columns, retaining compatibility with pre-v13 source rows. */
    private fun selectedPhoneColumns(source: ExternalSqliteSourceEntity): List<String> {
        val decoded = runCatching {
            val json = JSONArray(source.phoneColumnsJson)
            (0 until json.length()).mapNotNull { index ->
                json.optString(index).takeIf { it.isNotBlank() }
            }.distinct()
        }.getOrDefault(emptyList())
        if (source.phoneColumn.isBlank()) return emptyList()
        return decoded.ifEmpty { listOf(source.phoneColumn) }
            .filterNot(SqliteDbImporter::isForbiddenPhoneColumnName)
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
        require(source.phoneColumn.isNotBlank()) {
            "هذا المصدر مربوط للاستكشاف الشامل للقراءة فقط؛ افتحه من مستعرض قواعد SQLite."
        }
        val selectedColumn = selectedPhoneColumns(source).firstOrNull { column ->
            SqliteSourceSearchEngine.hasLeadingIndex(file, source.tableName, column, passphrase)
        }
        if (selectedColumn == null) {
            dao.updateIndexingState(sourceId, "INDEX_REQUIRED", source.lastIndexedRowId, source.lastIndexedKey, "No usable leading index on selected phone columns")
            throw IllegalStateException("لا يوجد فهرس أصلي مناسب لأي عمود رقم محدد. لن يتم إجراء بحث بطيء يفحص جميع السجلات.")
        }
        val page = SqliteSourceSearchEngine.searchPage(
            file = file, tableName = source.tableName, nameColumn = source.nameColumn,
            valueColumn = selectedColumn, queryText = query, mode = mode,
            afterRowId = afterRowId, pageSize = pageSize, passphrase = passphrase, requireIndex = true
        )
        return page
    }
    data class CallerNameMatch(
        val name: String,
        val occurrences: Long,
        val sourceName: String
    )

    data class ExternalPhoneMatch(
        val name: String,
        val phone: String,
        val occurrences: Long,
        val sourceName: String
    )

    data class ExternalNameMatch(
        val name: String,
        val phone: String,
        val sourceName: String
    )

    data class ComprehensiveSearchMatch(
        val sourceId: Long,
        val sourceName: String,
        val indexed: ExternalSqliteExplorerRepository.IndexedRecordDetails
    )

    data class ComprehensiveSearchResult(
        val matches: List<ComprehensiveSearchMatch>,
        val coverageWarnings: List<String>
    )

    data class ExplorerRecordSnapshot(
        val source: ExternalSqliteSourceEntity,
        val schema: ExternalSqliteExplorerRepository.Schema,
        val details: ExternalSqliteExplorerRepository.RecordDetails
    )

    /**
     * Search enabled external sources by exact phone variants through original native indexes only.
     */
    /**
     * Searches enabled external sources by exact phone variants using only native source indexes.
     * No auxiliary database, sidecar, background index job, or full-table scan is permitted.
     */
    suspend fun searchEnabledPhone(
        queries: List<String>,
        limit: Int = 100
    ): List<ExternalPhoneMatch> {
        require(limit in 1..500)
        val distinctQueries = queries.filter { it.isNotBlank() }.distinct()
        if (distinctQueries.isEmpty()) return emptyList()
        val matches = mutableListOf<ExternalPhoneMatch>()

        dao.getEnabled().forEach sourceLoop@{ source ->
            currentCoroutineContext().ensureActive()
            val passphrase = unlockedPassphrases[source.id]
            if (source.encrypted && passphrase.isNullOrEmpty()) return@sourceLoop
            val sourceFile = File(source.filePath)
            if (!sourceFile.isFile || !sourceFile.canRead()) return@sourceLoop
            val mappings = effectiveMappingConfigs(source)
            for (mapping in mappings) {
                for (column in mapping.phoneColumns) {
                    for (query in distinctQueries) {
                        currentCoroutineContext().ensureActive()
                        if (matches.size >= limit) break
                        try {
                            val rows = SqliteSourceSearchEngine.exactMappingNameFrequencies(
                                file = sourceFile,
                                config = mapping,
                                phoneColumn = column,
                                queryText = query,
                                limit = limit - matches.size,
                                passphrase = passphrase
                            )
                            rows.forEach { row ->
                                matches += ExternalPhoneMatch(
                                    name = row.name.ifBlank { "بدون اسم" },
                                    phone = query,
                                    occurrences = row.occurrences,
                                    sourceName = source.displayName
                                )
                            }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            // A mapping without the required native indexes is unsupported;
                            // do not fall back to scanning it or block other valid mappings.
                        }
                    }
                    if (matches.size >= limit) break
                }
                if (matches.size >= limit) break
            }
        }
        return matches.distinctBy { "${it.sourceName}|${it.phone}|${it.name}" }.take(limit)
    }

    /**
     * Searches name prefixes only when the configured name column has a leading SQLite index.
     * Unindexed external tables are skipped rather than scanned on every search.
     */
    /**
     * Searches name prefixes only through a native leading index in the original source.
     * Unindexed columns are skipped; the source is never scanned or copied to a sidecar.
     */
    suspend fun searchEnabledName(query: String, limit: Int = 100): List<ExternalNameMatch> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || ArabicNormalizer.normalize(trimmed).isEmpty()) return emptyList()
        require(limit in 1..250)
        val matches = mutableListOf<ExternalNameMatch>()
        dao.getEnabled().forEach sourceLoop@{ source ->
            currentCoroutineContext().ensureActive()
            val passphrase = unlockedPassphrases[source.id]
            if (source.encrypted && passphrase.isNullOrEmpty()) return@sourceLoop
            val sourceFile = File(source.filePath)
            if (!sourceFile.isFile || !sourceFile.canRead()) return@sourceLoop
            val mappings = effectiveMappingConfigs(source)
            for (mapping in mappings) {
                for (column in mapping.phoneColumns) {
                    currentCoroutineContext().ensureActive()
                    if (matches.size >= limit) break
                    try {
                        val page = SqliteSourceSearchEngine.searchMappingNamePrefixValues(
                            file = sourceFile,
                            config = mapping,
                            phoneColumn = column,
                            queryText = trimmed,
                            limit = (limit - matches.size).coerceIn(1, 500),
                            passphrase = passphrase
                        )
                        page.rows.forEach { row ->
                            matches += ExternalNameMatch(
                                name = row.name.ifBlank { "بدون اسم" },
                                phone = row.value,
                                sourceName = source.displayName
                            )
                        }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        // An unindexed mapping is unsupported; never scan it or block other mappings.
                    }
                }
                if (matches.size >= limit) break
            }
        }
        return matches.distinctBy { "${it.sourceName}|${it.name}|${it.phone}" }.take(limit)
    }

    /** Returns exact, index-backed name aggregates from all enabled, unlocked sources. */
    suspend fun lookupEnabledExactPhone(queries: List<String>): List<CallerNameMatch> {
        val distinctQueries = queries.filter { it.isNotBlank() }.distinct()
        if (distinctQueries.isEmpty()) return emptyList()
        val matches = mutableListOf<CallerNameMatch>()
        dao.getEnabled().forEach sourceLoop@{ source ->
            currentCoroutineContext().ensureActive()
            val passphrase = unlockedPassphrases[source.id]
            if (source.encrypted && passphrase.isNullOrEmpty()) return@sourceLoop
            val sourceFile = File(source.filePath)
            if (!sourceFile.isFile || !sourceFile.canRead()) return@sourceLoop
            val mappings = effectiveMappingConfigs(source)
            for (mapping in mappings) {
                for (column in mapping.phoneColumns) {
                    for (query in distinctQueries) {
                        currentCoroutineContext().ensureActive()
                        try {
                            val rows = SqliteSourceSearchEngine.exactMappingNameFrequencies(
                                file = sourceFile,
                                config = mapping,
                                phoneColumn = column,
                                queryText = query,
                                limit = 10_000,
                                passphrase = passphrase
                            )
                            rows.forEach { row ->
                                matches += CallerNameMatch(row.name, row.occurrences, source.displayName)
                            }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            // Never scan an unindexed mapping; continue with the remaining mappings.
                        }
                    }
                }
            }
        }
        return matches.distinctBy { "${it.sourceName}|${it.name}" }
    }

    /**
     * Searches only full relational sources registered with the read-only marker.
     * All candidates are found via original leading indexes and then expanded through
     * indexed relationship keys; an unindexed column is never scanned as a fallback.
     */
    suspend fun searchEnabledRelationalRecords(
        queries: List<String>,
        isPhoneQuery: Boolean,
        exactOnly: Boolean = false,
        limit: Int = 24
    ): ComprehensiveSearchResult = withContext(Dispatchers.IO) {
        require(limit in 1..100)
        val distinctQueries = queries.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinctQueries.isEmpty()) return@withContext ComprehensiveSearchResult(emptyList(), emptyList())

        val result = mutableListOf<ComprehensiveSearchMatch>()
        val coverageWarnings = mutableListOf<String>()
        val mode = if (isPhoneQuery) {
            ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_PHONE
        } else {
            ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_NAME
        }
        val additionalModes = linkedSetOf(
            ExternalSqliteExplorerRepository.SearchMode.IMEI_SERIAL,
            ExternalSqliteExplorerRepository.SearchMode.IMSI_SIM,
            ExternalSqliteExplorerRepository.SearchMode.CARD_NUMBER,
            ExternalSqliteExplorerRepository.SearchMode.SEARCH_TEXT,
            ExternalSqliteExplorerRepository.SearchMode.DEVICE_DATA
        )
        dao.getEnabled().forEach { source ->
            currentCoroutineContext().ensureActive()
            val remaining = limit - result.size
            if (remaining <= 0) return@forEach
            if (source.tableName != ALL_TABLES_READ_ONLY_MARKER) return@forEach

            val file = File(source.filePath)
            if (!file.isFile || !file.canRead()) {
                coverageWarnings += "${source.displayName} • لم يُفحص المصدر: الملف غير موجود أو غير قابل للقراءة."
                return@forEach
            }
            val passphrase = resolveReadOnlyPassphrase(source)
            if (source.encrypted && passphrase.isNullOrEmpty()) {
                coverageWarnings += "${source.displayName} • لم يُفحص المصدر: قاعدة البيانات مشفرة ولم تُفتح."
                return@forEach
            }

            try {
                val schema = ExternalSqliteExplorerRepository.inspect(source, passphrase)
                val unavailableSearchColumns = ExternalSqliteExplorerRepository.unindexedSearchColumns(
                    schema,
                    setOf(mode) + additionalModes
                )
                unavailableSearchColumns.forEach { column ->
                    coverageWarnings += "${source.displayName} • حقل لم يشمله البحث لغياب الفهرس الأصلي: $column"
                }
                val indexed = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
                    source = source,
                    schema = schema,
                    queries = distinctQueries,
                    passphrase = passphrase,
                    limit = remaining.coerceAtMost(100),
                    detailLimit = remaining.coerceAtMost(8),
                    maxRelatedRecords = 120,
                    mode = mode,
                    exactOnly = exactOnly,
                    additionalModes = additionalModes
                )
                indexed.forEach { match ->
                    result += ComprehensiveSearchMatch(
                        sourceId = source.id,
                        sourceName = source.displayName,
                        indexed = match.copy(
                            details = match.details.copy(
                                unavailableSearchColumns = unavailableSearchColumns
                            )
                        )
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                coverageWarnings += "${source.displayName} • تعذر فحص المصدر: ${error.message ?: error.javaClass.simpleName}"
                // Never degrade to a table scan.
            }
        }

        ComprehensiveSearchResult(
            matches = result.distinctBy {
                "${it.sourceId}|${it.indexed.hit.table}|${it.indexed.hit.rowId}"
            }.take(limit),
            coverageWarnings = coverageWarnings.distinct().take(120)
        )
    }

    /**
     * Loads a selected result without exposing its SQLCipher passphrase to the UI. The
     * credential remains in the repository's memory/Keystore boundary.
     */
    suspend fun loadExplorerRecord(
        sourceId: Long,
        table: String,
        rowId: Long
    ): ExplorerRecordSnapshot = withContext(Dispatchers.IO) {
        val source = dao.getById(sourceId)
            ?: throw IllegalArgumentException("مصدر قاعدة البيانات غير موجود.")
        require(source.enabled) { "قاعدة البيانات الخارجية معطّلة." }
        require(source.tableName == ALL_TABLES_READ_ONLY_MARKER) {
            "هذا المصدر ليس قاعدة شاملة مرتبطة."
        }
        val file = File(source.filePath)
        require(file.isFile && file.canRead()) { "ملف قاعدة البيانات الخارجية غير موجود أو غير قابل للقراءة." }
        val passphrase = resolveReadOnlyPassphrase(source)
        if (source.encrypted && passphrase.isNullOrEmpty()) {
            throw ExternalSqliteCredentialRequiredException("قاعدة البيانات مشفرة ومقفلة. افتحها من إدارة المصادر أولاً.")
        }
        val schema = ExternalSqliteExplorerRepository.inspect(source, passphrase)
        val details = ExternalSqliteExplorerRepository.details(source, schema, table, rowId, passphrase)
        ExplorerRecordSnapshot(source, schema, details)
    }

    private fun resolveReadOnlyPassphrase(source: ExternalSqliteSourceEntity): String? {
        unlockedPassphrases[source.id]?.let { return it }
        if (!source.encrypted) return null
        return runCatching { credentialStore.read(source.id) }
            .getOrNull()
            ?.also { unlockedPassphrases[source.id] = it }
    }

    /**
     * The remember option is authoritative: opting out also removes a credential saved earlier.
     * This prevents a stale Keystore-encrypted passphrase from silently surviving re-registration.
     */
    private fun updateBackgroundCredential(
        sourceId: Long,
        passphrase: String?,
        remember: Boolean
    ): Boolean = runCatching {
        if (remember && !passphrase.isNullOrEmpty()) {
            credentialStore.store(sourceId, passphrase)
            true
        } else {
            credentialStore.delete(sourceId)
            false
        }
    }.getOrDefault(false)

    /**
     * Re-opens an encrypted source after process restart. The passphrase is validated against
     * the actual database and kept in memory only; it is never written to Room or preferences.
     */
    suspend fun unlockSource(id: Long, passphrase: String) {
        require(passphrase.isNotEmpty()) { "كلمة المرور فارغة." }
        val source = dao.getById(id) ?: throw IllegalArgumentException("مصدر قاعدة البيانات غير موجود.")
        require(source.encrypted) { "قاعدة البيانات هذه غير مشفرة ولا تحتاج إلى كلمة مرور." }
        val file = File(source.filePath)
        require(file.isFile && file.canRead()) { "ملف قاعدة البيانات المسجل غير موجود؛ أعد ربطه." }
        // Opening the database schema validates SQLCipher authentication. Validate every
        // configured mapping against its own names/phones tables, not the legacy source row.
        unlockedPassphrases[id] = passphrase
        try {
            val mappings = effectiveMappingConfigs(source)
            if (mappings.isEmpty() && source.phoneColumn.isBlank()) {
                ExternalSqliteExplorerRepository.inspect(source, passphrase)
                dao.updateIndexingState(id, "NOT_REQUIRED", source.lastIndexedRowId, source.lastIndexedKey, null)
                dao.updateNameIndexState(id, "NOT_REQUIRED", source.nameLastIndexedRowId, source.nameLastIndexedKey, null)
                return
            }
            require(mappings.isNotEmpty()) { "لا توجد جداول ربط مفعّلة لهذه القاعدة." }
            mappings.forEach { mapping ->
                val namesColumns = SqliteSourceSearchEngine.inspectTableColumns(
                    file, mapping.namesTable, passphrase
                )
                require(mapping.nameColumn in namesColumns) {
                    "عمود الاسم المسجل غير موجود في جدول ${mapping.namesTable}."
                }
                val phoneTable = mapping.phonesTable ?: mapping.namesTable
                val phoneColumns = SqliteSourceSearchEngine.inspectTableColumns(
                    file, phoneTable, passphrase
                )
                require(mapping.phoneColumns.all { it in phoneColumns }) {
                    "أحد أعمدة الأرقام المسجلة غير موجود في جدول $phoneTable."
                }
            }
            prepareSource(id)
        } catch (error: Throwable) {
            unlockedPassphrases.remove(id)
            throw error
        }
        // Statistics are refreshed separately; no sidecar index is built.

    }

    fun lockSource(id: Long) {
        unlockedPassphrases.remove(id)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)

    /**
     * Stops the source's index worker before unlinking any SQLite files. The registry row is
     * retained until every source/sidecar/WAL file has been removed successfully, so a failed
     * cleanup remains visible and can be retried instead of silently leaking storage.
     */
    suspend fun remove(id: Long) = withContext(Dispatchers.IO) {
        val source = dao.getById(id) ?: return@withContext
        val workManager = WorkManager.getInstance(appContext)
        val uniqueWorkName = indexWorkName(id)

        workManager.cancelUniqueWork(uniqueWorkName).result.get(30, TimeUnit.SECONDS)
        val waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (true) {
            currentCoroutineContext().ensureActive()
            val infos = workManager.getWorkInfosForUniqueWork(uniqueWorkName)
                .get(10, TimeUnit.SECONDS)
            if (infos.isEmpty() || infos.all { it.state.isFinished }) break
            check(System.nanoTime() < waitDeadline) {
                "تعذر إيقاف فهرسة قاعدة البيانات بأمان؛ لم تُحذف الملفات، حاول الحذف مجدداً."
            }
            Thread.sleep(150)
        }

        unlockedPassphrases.remove(id)
        val sourceFile = File(source.filePath)
        if (sourceFile.exists()) {
            check(store.delete(sourceFile)) {
                "تعذر حذف ملف قاعدة البيانات الأصلي؛ بقي المصدر مسجلاً لتتمكن من إعادة المحاولة."
            }
        }
        deleteAuxiliarySidecar(auxiliaryIndexFile(id))
        deleteAuxiliarySidecar(nameAuxiliaryIndexFile(id))
        sidecarKeyStore.deleteKey("$id-phone")
        sidecarKeyStore.deleteKey("$id-names")
        credentialStore.delete(id)
        dao.deleteById(id)
    }

    private fun indexWorkName(sourceId: Long): String = "external-sqlite-index-$sourceId"

    /**
     * Recovers registered sources left in the initial PENDING state by older app builds.
     * It validates native indexes without scanning, then calculates one-time exact statistics
     * only for sources that have never completed that aggregate.
     */
    suspend fun refreshPendingSources() = withContext(Dispatchers.IO) {
        dao.getAll().forEach { source ->
            currentCoroutineContext().ensureActive()
            if (!File(source.filePath).isFile) return@forEach
            val needsPreparation = source.indexingState == "NOT_REQUIRED" ||
                source.nameIndexState == "PENDING"
            val needsStatistics = source.statisticsState == "PENDING" ||
                source.statisticsState == "CALCULATING"
            if (!needsPreparation && !needsStatistics) return@forEach
            runCatching {
                if (needsPreparation) prepareSource(source.id)
                if (needsStatistics) refreshSourceStatistics(source.id)
            }.fold(onSuccess = {}, onFailure = {})
        }
    }

    /** Calculates cached source counts asynchronously while keeping the source read-only. */
    suspend fun refreshSourceStatistics(sourceId: Long) {
        val source = dao.getById(sourceId) ?: throw IllegalArgumentException("مصدر قاعدة البيانات غير موجود.")
        val passphrase = unlockedPassphrases[sourceId]
        val mappings = effectiveMappingConfigs(source)
        if (mappings.isEmpty() && source.phoneColumn.isBlank()) {
            dao.updateStatistics(
                sourceId, source.sourceRowCount, source.nonEmptyNameCount, source.nonEmptyPhoneCount,
                "NOT_REQUIRED", System.currentTimeMillis()
            )
            return
        }
        if (mappings.size != 1 || mappings.single().joinMode != SqliteJoinMode.SINGLE_TABLE ||
            mappings.single().phoneColumns.isEmpty()
        ) {
            // These cached counters describe one physical table. Do not publish misleading
            // counts for multi-table joins or run an unbounded aggregation over huge sources.
            dao.updateStatistics(
                sourceId,
                source.sourceRowCount,
                source.nonEmptyNameCount,
                source.nonEmptyPhoneCount,
                "MAPPING_STATS_UNAVAILABLE",
                System.currentTimeMillis()
            )
            return
        }
        try {
            // Make the in-progress state explicit so a registered source cannot remain
            // indefinitely labelled PENDING while an aggregate is running.
            dao.updateStatistics(
                sourceId,
                source.sourceRowCount,
                source.nonEmptyNameCount,
                source.nonEmptyPhoneCount,
                "CALCULATING",
                source.statisticsUpdatedAt
            )
            val mapping = mappings.firstOrNull()
                ?: throw IllegalStateException("لا يوجد ربط مفعّل لحساب إحصاءات المصدر.")
            val stats = SqliteSourceSearchEngine.readSourceStatistics(
                File(source.filePath), mapping.namesTable, mapping.nameColumn, mapping.phoneColumns, passphrase
            )
            dao.updateStatistics(sourceId, stats.rowCount, stats.nonEmptyNameCount, stats.nonEmptyPhoneCount, "READY", System.currentTimeMillis())
        } catch (error: Exception) {
            dao.updateStatistics(sourceId, source.sourceRowCount, source.nonEmptyNameCount, source.nonEmptyPhoneCount, "FAILED", source.statisticsUpdatedAt)
            throw error
        }
    }

    /**
     * Validates native indexes and source statistics only.
     * No scan, copy, sidecar, or auxiliary index is created for an external database.
     */
    suspend fun prepareSource(sourceId: Long) {
        val source = dao.getById(sourceId)
            ?: throw IllegalArgumentException("مصدر قاعدة البيانات غير موجود.")
        if (source.encrypted && unlockedPassphrases[sourceId].isNullOrEmpty()) {
            val savedPassphrase = runCatching { credentialStore.read(sourceId) }.getOrNull()
            if (!savedPassphrase.isNullOrEmpty()) unlockedPassphrases[sourceId] = savedPassphrase
        }
        val passphrase = unlockedPassphrases[sourceId]
        if (source.encrypted && passphrase.isNullOrEmpty()) {
            val message = "قاعدة البيانات مشفرة ومقفلة. افتحها مجدداً."
            dao.updateIndexingState(sourceId, "LOCKED_NEEDS_UNLOCK",
                source.lastIndexedRowId, source.lastIndexedKey, message)
            dao.updateNameIndexState(sourceId, "LOCKED_NEEDS_UNLOCK",
                source.nameLastIndexedRowId, source.nameLastIndexedKey, message)
            throw ExternalSqliteCredentialRequiredException(message)
        }

        val file = File(source.filePath)
        require(file.isFile && file.canRead()) { "ملف قاعدة البيانات المسجل غير موجود." }
        val mappings = effectiveMappingConfigs(source)
        if (mappings.isEmpty() && source.phoneColumn.isBlank()) {
            ExternalSqliteExplorerRepository.inspect(source, passphrase)
            dao.updateIndexingState(sourceId, "NOT_REQUIRED", source.lastIndexedRowId, source.lastIndexedKey, null)
            dao.updateNameIndexState(sourceId, "NOT_REQUIRED", source.nameLastIndexedRowId, source.nameLastIndexedKey, null)
            return
        }
        val hasPhoneIndex = mappings.any { mapping ->
            val phoneTable = mapping.phonesTable ?: mapping.namesTable
            mapping.phoneColumns.isNotEmpty() && mapping.phoneColumns.all { column ->
                SqliteSourceSearchEngine.hasLeadingIndex(file, phoneTable, column, passphrase)
            }
        }
        val hasNameIndex = mappings.any { mapping ->
            SqliteSourceSearchEngine.hasLeadingIndex(
                file, mapping.namesTable, mapping.nameColumn, passphrase
            )
        }

        dao.updateIndexingState(
            sourceId,
            if (hasPhoneIndex) "READY" else "INDEX_REQUIRED",
            source.lastIndexedRowId,
            source.lastIndexedKey,
            if (hasPhoneIndex) null else "No enabled mapping has usable native indexes on every selected phone column"
        )
        dao.updateNameIndexState(
            sourceId,
            if (hasNameIndex) "NATIVE_READY" else "NO_NATIVE_INDEX",
            source.nameLastIndexedRowId,
            source.nameLastIndexedKey,
            if (hasNameIndex) null else "No enabled mapping has a usable native name index"
        )
    }


    private fun migrateLegacySidecar(file: File, sourceId: Long, purpose: String) {
        val keyId = "$sourceId-$purpose"
        // Detect and remove an old plaintext sidecar before trying to unwrap any stale key.
        if (file.isFile && ExternalSqliteSidecarKeyStore.isPlaintextSqlite(file)) {
            deleteAuxiliarySidecar(file)
            sidecarKeyStore.deleteKey(keyId)
            return
        }
        val journalArtifacts = listOf(
            File(file.parentFile, file.name + "-wal"),
            File(file.parentFile, file.name + "-shm"),
            File(file.parentFile, file.name + "-journal")
        )
        if (!file.exists() && journalArtifacts.any { it.exists() }) {
            deleteAuxiliarySidecar(file)
            sidecarKeyStore.deleteKey(keyId)
            return
        }
        val key = sidecarKeyStore.getKeyOrNull(keyId)
        if (file.exists() && key == null) {
            throw IllegalStateException(
                "ملف فهرس مشفر موجود لكن مفتاحه غير متاح؛ لن نحذفه تلقائياً."
            )
        }
    }

    private fun ensureSidecarKey(sourceId: Long, purpose: String, file: File): ByteArray {
        require(purpose == "phone" || purpose == "names")
        migrateLegacySidecar(file, sourceId, purpose)
        System.loadLibrary("sqlcipher")
        return sidecarKeyStore.getOrCreateKey("$sourceId-$purpose")
    }

    private fun readSidecarKey(file: File): ByteArray? {
        val sourceId = file.name.substringBefore('-').substringBefore('.').toLongOrNull() ?: return null
        val purpose = if (file.name.endsWith("-names.sqlite")) "names" else "phone"
        return runCatching { sidecarKeyStore.getKeyOrNull("$sourceId-$purpose") }.getOrNull()
    }

    private fun openSidecarDatabase(file: File, readOnly: Boolean): CipherSQLiteDatabase {
        val key = readSidecarKey(file)
            ?: throw IllegalStateException("مفتاح الفهرس المشفر غير متاح؛ أعد بناء الفهرس.")
        System.loadLibrary("sqlcipher")
        return if (readOnly) {
            CipherSQLiteDatabase.openDatabase(
                file.absolutePath, key, null,
                CipherSQLiteDatabase.OPEN_READONLY or CipherSQLiteDatabase.NO_LOCALIZED_COLLATORS, null
            )
        } else {
            CipherSQLiteDatabase.openOrCreateDatabase(file, key, null, null)
        }
    }

    private fun nameSidecarHasSchema(file: File): Boolean = runCatching {
        openSidecarDatabase(file, readOnly = true).use { db ->
            val schemaVersion = db.rawQuery(
                "SELECT schema_version FROM index_meta WHERE id = 1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(name_row_index)", null).use { cursor ->
                while (cursor.moveToNext()) columns += cursor.getString(1)
            }
            val required = setOf("source_rowid", "normalized_name", "condensed_name", "source_key")
            val tokenColumns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(name_token_index)", null).use { cursor ->
                while (cursor.moveToNext()) tokenColumns += cursor.getString(1)
            }
            val trigramColumns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(name_token_trigram)", null).use { cursor ->
                while (cursor.moveToNext()) trigramColumns += cursor.getString(1)
            }
            val dictionaryColumns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(name_token_dictionary)", null).use { cursor ->
                while (cursor.moveToNext()) dictionaryColumns += cursor.getString(1)
            }
            val hasStateTable = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'index_state' LIMIT 1", null
            ).use { it.moveToFirst() }
            schemaVersion == NAME_AUXILIARY_INDEX_SCHEMA_VERSION && columns.containsAll(required) &&
                tokenColumns.containsAll(setOf("token", "source_rowid", "source_key")) &&
                trigramColumns.containsAll(setOf("trigram", "token")) &&
                dictionaryColumns.contains("token") && hasStateTable
        }
    }.getOrDefault(false)

    /**
     * A structurally valid name sidecar may be incomplete while a worker is paused. Do not
     * delete it during resume; require both final B-trees only before exposing search results.
     */
    private fun nameSidecarHasLookupIndexes(file: File): Boolean = runCatching {
        openSidecarDatabase(file, readOnly = true).use { db ->
            val names = mutableSetOf<String>()
            db.rawQuery("PRAGMA index_list(name_row_index)", null).use { cursor ->
                val index = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) names += cursor.getString(index)
            }
            val tokenPrimaryKey = mutableMapOf<String, Int>()
            db.rawQuery("PRAGMA table_info(name_token_index)", null).use { cursor ->
                val columnName = cursor.getColumnIndexOrThrow("name")
                val primaryKeyOrder = cursor.getColumnIndexOrThrow("pk")
                while (cursor.moveToNext()) {
                    tokenPrimaryKey[cursor.getString(columnName)] = cursor.getInt(primaryKeyOrder)
                }
            }
            val trigramPrimaryKey = mutableMapOf<String, Int>()
            db.rawQuery("PRAGMA table_info(name_token_trigram)", null).use { cursor ->
                val columnName = cursor.getColumnIndexOrThrow("name")
                val primaryKeyOrder = cursor.getColumnIndexOrThrow("pk")
                while (cursor.moveToNext()) {
                    trigramPrimaryKey[cursor.getString(columnName)] = cursor.getInt(primaryKeyOrder)
                }
            }
            names.containsAll(setOf("idx_name_normalized_rowid", "idx_name_condensed_rowid")) &&
                tokenPrimaryKey["token"] == 1 && tokenPrimaryKey["source_rowid"] == 2 &&
                trigramPrimaryKey["trigram"] == 1 && trigramPrimaryKey["token"] == 2 &&
                hasUniqueTokenDictionaryIndex(db)
        }
    }.getOrDefault(false)

    private fun deleteAuxiliarySidecar(file: File) {
        // SQLite WAL databases may leave journal files after an interrupted worker. Remove
        // the database and every journal variant, and verify each unlink rather than ignoring
        // File.delete() failures.
        val artifacts = listOf(
            file,
            File(file.parentFile, file.name + "-wal"),
            File(file.parentFile, file.name + "-shm"),
            File(file.parentFile, file.name + "-journal")
        )
        artifacts.forEach { artifact ->
            check(!artifact.exists() || artifact.delete()) {
                "تعذر تحرير ملف الفهرس ${artifact.name}؛ أُبقي سجل القاعدة لإعادة المحاولة."
            }
        }
        check(artifacts.none { it.exists() }) {
            "ما زالت بعض ملفات الفهرس المساعد موجودة بعد محاولة الحذف."
        }
    }

    private fun configureAuxiliaryIndexWriter(indexDb: CipherSQLiteDatabase) {
        // The sidecar is a rebuildable cache. WAL + NORMAL keeps transactions atomic while
        // avoiding a full synchronous flush for every 20k-row checkpoint.
        listOf(
            "PRAGMA journal_mode=WAL",
            "PRAGMA synchronous=NORMAL",
            "PRAGMA cache_size=-32768",
            "PRAGMA temp_store=MEMORY"
        ).forEach { pragma ->
            indexDb.rawQuery(pragma, null).use { cursor ->
                cursor.moveToFirst()
            }
        }
    }

    private fun ensureAuxiliaryIndexSpace(directory: File, batch: List<SqliteSourceSearchEngine.IndexBuildRow>) {
        var estimatedBatchBytes = 0L
        for (row in batch) {
            // UTF-16 code units * 4 is a conservative UTF-8 upper bound without allocating byte arrays.
            val phoneBytes = (row.phoneValue?.length?.toLong() ?: 0L) * 4L
            val nameBytes = (row.nameValue?.length?.toLong() ?: 0L) * 4L
            val keyBytes = row.sourceKey.length.toLong() * 4L
            val rowBytes = phoneBytes + nameBytes + keyBytes + 160L
            estimatedBatchBytes = if (estimatedBatchBytes > Long.MAX_VALUE - rowBytes) {
                Long.MAX_VALUE
            } else {
                estimatedBatchBytes + rowBytes
            }
        }
        val requiredBytes = if (estimatedBatchBytes > Long.MAX_VALUE - MIN_FREE_SPACE_AFTER_INDEX_BYTES) {
            Long.MAX_VALUE
        } else {
            MIN_FREE_SPACE_AFTER_INDEX_BYTES + estimatedBatchBytes
        }
        val availableBytes = StorageSpace.availableBytes(appContext, directory)
        check(availableBytes >= requiredBytes) {
            "المساحة المتاحة غير كافية لمواصلة بناء فهرس قاعدة البيانات. " +
                "المتاح: ${formatBytes(availableBytes)}، والمطلوب إبقاؤه احتياطياً: " +
                "${formatBytes(requiredBytes)}. حُفظ تقدم الفهرسة ويمكن استكمالها بعد توفير مساحة."
        }
    }

    private fun sidecarHasSourceKey(file: File): Boolean = runCatching {
        openSidecarDatabase(file, readOnly = true).use { db ->
            var hasPhone = false
            var hasSourceKey = false
            var sourceRowIdIsPrimaryKey = false
            db.rawQuery("PRAGMA table_info(phone_row_index)", null).use { cursor ->
                while (cursor.moveToNext()) {
                    when (cursor.getString(1)) {
                        "phone" -> hasPhone = true
                        "source_key" -> hasSourceKey = true
                        "source_rowid" -> sourceRowIdIsPrimaryKey = cursor.getInt(5) == 1
                    }
                }
            }
            val createSql = db.rawQuery(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='phone_row_index' LIMIT 1",
                null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
            val schemaVersion = db.rawQuery(
                "SELECT schema_version FROM index_meta WHERE id = 1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }
            hasPhone && hasSourceKey && sourceRowIdIsPrimaryKey &&
                schemaVersion == AUXILIARY_INDEX_SCHEMA_VERSION &&
                !createSql.contains("WITHOUT ROWID", ignoreCase = true)
        }
    }.getOrDefault(false)

    /** The final phone lookup B-tree is separate from the schema check to preserve resume. */
    private fun sidecarHasLookupIndex(file: File): Boolean = runCatching {
        openSidecarDatabase(file, readOnly = true).use { db ->
            db.rawQuery("PRAGMA index_list(phone_row_index)", null).use { cursor ->
                val index = cursor.getColumnIndex("name")
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(index) == "idx_phone_row_index_phone_rowid") found = true
                }
                found
            }
        }
    }.getOrDefault(false)

    private fun formatBytes(bytes: Long): String =
        String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    private fun auxiliaryIndexFile(sourceId: Long): File =
        File(File(filesDir, "sqlite-source-index"), "$sourceId.sqlite")

    private fun nameAuxiliaryIndexFile(sourceId: Long): File =
        File(File(filesDir, "sqlite-source-index"), "$sourceId-names.sqlite")

    fun observeAll() = dao.observeAll()
    suspend fun enabledSources() = dao.getEnabled()

    companion object {
        const val ALL_TABLES_READ_ONLY_MARKER = "__ALL_TABLES_READ_ONLY__"

        internal fun checkpointForExistingIndex(sidecarExists: Boolean, savedCheckpoint: Long?): Long? =
            if (sidecarExists) savedCheckpoint else null

        /** Build normalized name postings only when a search requested them or a partial build exists. */
        internal fun shouldBuildNameAuxiliaryIndex(
            hasReadySidecar: Boolean,
            hasStructuralSidecar: Boolean,
            state: String
        ): Boolean = !hasReadySidecar && (
            hasStructuralSidecar || state in setOf("REQUESTED", "BUILDING", "FAILED", "READY")
        )

        /**
         * The dictionary is queried by exact token before fuzzy expansion. A non-unique or
         * composite index is not equivalent to the required UNIQUE(token) constraint.
         */
        internal fun hasUniqueTokenDictionaryIndex(db: CipherSQLiteDatabase): Boolean {
            db.rawQuery("PRAGMA index_list(name_token_dictionary)", null).use { indexes ->
                val nameColumn = indexes.getColumnIndexOrThrow("name")
                val uniqueColumn = indexes.getColumnIndexOrThrow("unique")
                while (indexes.moveToNext()) {
                    if (indexes.getInt(uniqueColumn) != 1) continue
                    val indexName = indexes.getString(nameColumn)
                    val escapedName = indexName.replace("'", "''")
                    var indexedTokenOnly = false
                    db.rawQuery("PRAGMA index_info('$escapedName')", null).use { columns ->
                        val columnName = columns.getColumnIndexOrThrow("name")
                        val sequence = columns.getColumnIndexOrThrow("seqno")
                        var count = 0
                        while (columns.moveToNext()) {
                            count++
                            if (columns.getInt(sequence) != 0 || columns.getString(columnName) != "token") {
                                count = -100
                                break
                            }
                        }
                        indexedTokenOnly = count == 1
                    }
                    if (indexedTokenOnly) return true
                }
            }
            return false
        }


        internal fun hasUniqueTokenDictionaryIndex(db: FrameworkSQLiteDatabase): Boolean {
            db.rawQuery("PRAGMA index_list(name_token_dictionary)", null).use { indexes ->
                val nameColumn = indexes.getColumnIndexOrThrow("name")
                val uniqueColumn = indexes.getColumnIndexOrThrow("unique")
                while (indexes.moveToNext()) {
                    if (indexes.getInt(uniqueColumn) != 1) continue
                    val indexName = indexes.getString(nameColumn)
                    val escapedName = indexName.replace("'", "''")
                    var indexedTokenOnly = false
                    db.rawQuery("PRAGMA index_info('$escapedName')", null).use { columns ->
                        val columnName = columns.getColumnIndexOrThrow("name")
                        val sequence = columns.getColumnIndexOrThrow("seqno")
                        var count = 0
                        while (columns.moveToNext()) {
                            count++
                            if (columns.getInt(sequence) != 0 || columns.getString(columnName) != "token") {
                                count = -100
                                break
                            }
                        }
                        indexedTokenOnly = count == 1
                    }
                    if (indexedTokenOnly) return true
                }
            }
            return false
        }

        private const val AUXILIARY_INDEX_BATCH_SIZE = 20_000
        private const val AUXILIARY_INDEX_SCHEMA_VERSION = 3
        private const val NAME_AUXILIARY_INDEX_SCHEMA_VERSION = 3
        private const val MIN_FREE_SPACE_AFTER_INDEX_BYTES = 128L * 1024L * 1024L
    }
}
