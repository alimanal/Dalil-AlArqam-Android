package com.example.security

import androidx.room.withTransaction
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val createdAt: Long,
    val sourcesCount: Long,
    val entriesCount: Long,
    val categoriesCount: Long,
    val exceptionsCount: Long,
    val payloadSha256Hex: String
)

@Serializable
data class BackupSourceDto(
    val id: Long,
    val fileName: String,
    val fileUriHash: String,
    val contentHash: String,
    val sourceType: String,
    val sheetOrTableCount: Int,
    val totalRecordsImported: Int,
    val validPhoneCount: Int,
    val invalidPhoneCount: Int,
    val nameOnlyCount: Int,
    val importedAt: Long,
    val lastReimportedAt: Long?
)

@Serializable
data class BackupCategoryDto(
    val id: Long,
    val name: String,
    val colorHex: String,
    val iconName: String,
    val isDefault: Boolean,
    val createdAt: Long
)

@Serializable
data class BackupEntryDto(
    val id: Long,
    val sourceId: Long,
    val rawName: String,
    val normalizedName: String,
    val condensedName: String,
    val rawPhone: String,
    val normalizedPhone: String,
    val nationalDigits: String,
    val countryCode: String,
    val isYemeni: Boolean,
    val isInternational: Boolean,
    val isValidPhone: Boolean,
    val hasPhone: Boolean,
    val phoneValidationReason: String,
    val sheetOrTableName: String,
    val rowNumber: Int,
    val sourceColumnName: String,
    val categoryId: Long?,
    val recordFingerprint: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class BackupExceptionDto(
    val id: Long,
    val rawPhone: String,
    val normalizedPhone: String,
    val label: String,
    val suppressCallerPopup: Boolean,
    val createdAt: Long
)

@Serializable
data class BackupPayload(
    val sources: List<BackupSourceDto>,
    val categories: List<BackupCategoryDto>,
    val entries: List<BackupEntryDto>,
    val exceptions: List<BackupExceptionDto>
)

data class BackupPreviewResult(
    val manifest: BackupManifest,
    /** Populated for legacy V1 backups. V2 keeps records in a private staged file. */
    val payload: BackupPayload,
    val stagedPayloadFile: String? = null,
    /** Ephemeral key for the encrypted, app-private verified staging file. */
    val stagedPayloadKey: ByteArray? = null
)

class BackupEngine(
    private val database: DaleelDatabase,
    private val userAccounts: UserAccountManager? = null
) {
    private fun requireBackupExportPermission() {
        if (userAccounts != null && !userAccounts.isAllowed(OwnerPermission.BACKUP_EXPORT)) {
            throw SecurityException("إنشاء النسخ الاحتياطية متاح للمدير فقط")
        }
    }

    private fun requireBackupRestorePermission() {
        if (userAccounts != null && !userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE)) {
            throw SecurityException("لا تملك صلاحية استعادة النسخ الاحتياطية")
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val rng = SecureRandom()

    /**
     * V2 serializes one record per line, compresses and hashes the compressed stream,
     * then encrypts it directly into a temporary ciphertext file. Plain contact data
     * never lands in an unencrypted temporary archive.
     */
    suspend fun createEncryptedBackup(
        outputStream: OutputStream,
        ownerPin: String,
        recoveryKey: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): BackupManifest {
        requireBackupExportPermission()
        cleanupStaleBackupTemps()
        val encryptedPayloadFile = createTempBackupFile(".payload.enc")
        val salt = ByteArray(32).also(rng::nextBytes)
        val (manifestKey, payloadKey) = deriveBackupKeys(ownerPin, recoveryKey, salt)
        val payloadIv = ByteArray(GCM_IV_BYTES).also(rng::nextBytes)
        try {
            val sources = database.importSourceDao().getAllSync().map {
                BackupSourceDto(
                    id = it.id, fileName = it.fileName, fileUriHash = it.fileUriHash,
                    contentHash = it.contentHash, sourceType = it.sourceType,
                    sheetOrTableCount = it.sheetOrTableCount,
                    totalRecordsImported = it.totalRecordsImported,
                    validPhoneCount = it.validPhoneCount,
                    invalidPhoneCount = it.invalidPhoneCount,
                    nameOnlyCount = it.nameOnlyCount,
                    importedAt = it.importedAt, lastReimportedAt = it.lastReimportedAt
                )
            }
            val categories = database.categoryDao().getAllSync().map {
                BackupCategoryDto(it.id, it.name, it.colorHex, it.iconName, it.isDefault, it.createdAt)
            }
            val exceptions = database.exceptionDao().getAllSync().map {
                BackupExceptionDto(
                    it.id, it.rawPhone, it.normalizedPhone, it.label,
                    it.suppressCallerPopup, it.createdAt
                )
            }
            val maxEntryId = database.directoryDao().getMaxEntryIdSync()
            val totalEntries = database.directoryDao().getTotalEntriesCountSync()
            var entriesCount = 0L
            onProgress(0L, totalEntries)
            val digest = MessageDigest.getInstance("SHA-256")
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION).apply {
                init(
                    Cipher.ENCRYPT_MODE,
                    SecretKeySpec(payloadKey, "AES"),
                    GCMParameterSpec(GCM_TAG_BITS, payloadIv)
                )
            }

            FileOutputStream(encryptedPayloadFile).use { fileOutput ->
                val cipherOutput = CipherOutputStream(BufferedOutputStream(fileOutput, IO_BUFFER_SIZE), cipher)
                val digestOutput = DigestOutputStream(cipherOutput, digest)
                val gzipOutput = GZIPOutputStream(digestOutput, IO_BUFFER_SIZE)
                BufferedWriter(OutputStreamWriter(gzipOutput, Charsets.UTF_8), IO_BUFFER_SIZE).use { writer ->
                    sources.forEach { writeRecord(writer, RECORD_SOURCE, json.encodeToString(it)) }
                    categories.forEach { writeRecord(writer, RECORD_CATEGORY, json.encodeToString(it)) }
                    exceptions.forEach { writeRecord(writer, RECORD_EXCEPTION, json.encodeToString(it)) }

                    var afterId = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val page = database.directoryDao().getEntriesAfterId(
                            afterId = afterId, maxId = maxEntryId, limit = BACKUP_ENTRY_BATCH_SIZE
                        )
                        if (page.isEmpty()) break
                        for (entry in page) {
                            currentCoroutineContext().ensureActive()
                            writeRecord(writer, RECORD_ENTRY, json.encodeToString(entry.toBackupDto()))
                            entriesCount++
                            afterId = entry.id
                        }
                        onProgress(entriesCount, totalEntries)
                        requireBackupExportPermission()
                    }
                }
            }

            val manifest = BackupManifest(
                formatVersion = FORMAT_VERSION,
                createdAt = System.currentTimeMillis(),
                sourcesCount = sources.size.toLong(),
                entriesCount = entriesCount,
                categoriesCount = categories.size.toLong(),
                exceptionsCount = exceptions.size.toLong(),
                payloadSha256Hex = digest.digest().toHex()
            )
            val encryptedManifest = SecurityManager.aesGcmEncrypt(
                manifestKey, json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
            )
            val dataOutput = DataOutputStream(outputStream)
            dataOutput.write(MAGIC_HEADER)
            dataOutput.writeByte(FORMAT_VERSION)
            dataOutput.write(salt)
            dataOutput.writeInt(encryptedManifest.size)
            dataOutput.write(encryptedManifest)
            dataOutput.write(payloadIv)
            FileInputStream(encryptedPayloadFile).use { it.copyTo(dataOutput, IO_BUFFER_SIZE) }
            dataOutput.flush()
            return manifest
        } finally {
            encryptedPayloadFile.delete()
            manifestKey.fill(0)
            payloadKey.fill(0)
        }
    }

    fun inspectAndVerifyBackup(
        inputStream: InputStream,
        ownerPin: String,
        recoveryKey: String
    ): BackupPreviewResult {
        requireBackupRestorePermission()
        cleanupStaleBackupTemps()
        DataInputStream(BufferedInputStream(inputStream, IO_BUFFER_SIZE)).use { dis ->
            val magic = ByteArray(MAGIC_HEADER.size)
            dis.readFully(magic)
            require(magic.contentEquals(MAGIC_HEADER)) {
                "الملف المختار ليس نسخة احتياطية صالحة لتطبيق دليل الأرقام"
            }
            val version = dis.readUnsignedByte()
            require(version == LEGACY_FORMAT_VERSION || version == FORMAT_VERSION) {
                "إصدار النسخة الاحتياطية غير مدعوم ($version)"
            }
            val salt = ByteArray(32)
            dis.readFully(salt)
            val encryptedManifestLength = dis.readInt()
            require(encryptedManifestLength in 16..MAX_MANIFEST_BYTES) { "ترويسة النسخة غير صالحة" }
            val encryptedManifest = ByteArray(encryptedManifestLength)
            dis.readFully(encryptedManifest)

            val (manifestKey, payloadKey) = deriveBackupKeys(ownerPin, recoveryKey, salt)
            val manifest = try {
                val manifestJson = String(
                    SecurityManager.aesGcmDecrypt(manifestKey, encryptedManifest),
                    Charsets.UTF_8
                )
                json.decodeFromString<BackupManifest>(manifestJson)
            } catch (_: Exception) {
                throw SecurityException("فشل التحقق: رمز المالك أو مفتاح الاسترداد غير صحيح، أو النسخة تالفة")
            }
            require(manifest.formatVersion == version) { "إصدار بيان النسخة لا يطابق تنسيق الملف" }

            return if (version == LEGACY_FORMAT_VERSION) {
                inspectLegacyPayload(dis, payloadKey, manifest)
            } else {
                inspectStreamingPayload(dis, payloadKey, manifest)
            }
        }
    }

    private fun inspectLegacyPayload(
        dis: DataInputStream,
        payloadKey: ByteArray,
        manifest: BackupManifest
    ): BackupPreviewResult {
        val encryptedPayloadLength = dis.readInt()
        require(encryptedPayloadLength in 16..LEGACY_MAX_ENCRYPTED_PAYLOAD_BYTES) {
            "حجم بيانات النسخة القديمة غير صالح"
        }
        val encryptedPayload = ByteArray(encryptedPayloadLength)
        dis.readFully(encryptedPayload)
        val compressedPayload = try {
            SecurityManager.aesGcmDecrypt(payloadKey, encryptedPayload)
        } catch (_: Exception) {
            throw SecurityException("فشل فك تشفير محتوى النسخة الاحتياطية")
        }
        require(sha256(compressedPayload) == manifest.payloadSha256Hex) {
            "فشل التحقق من سلامة النسخة الاحتياطية (تعارض بصمة SHA-256)"
        }
        val payloadJson = String(gzipDecompress(compressedPayload), Charsets.UTF_8)
        val payload = json.decodeFromString<BackupPayload>(payloadJson)
        validateLegacyCounts(manifest, payload)
        return BackupPreviewResult(manifest, payload)
    }

    private fun inspectStreamingPayload(
        dis: DataInputStream,
        payloadKey: ByteArray,
        manifest: BackupManifest
    ): BackupPreviewResult {
        val payloadIv = ByteArray(GCM_IV_BYTES)
        dis.readFully(payloadIv)
        val stagedFile = createTempBackupFile(".verified.enc")
        var stagedKey: ByteArray? = null
        try {
            stagedKey = decryptPayloadToEncryptedStage(
                input = dis, payloadKey = payloadKey, payloadIv = payloadIv,
                destination = stagedFile, expectedHash = manifest.payloadSha256Hex
            )
            validateStreamingPayload(stagedFile, stagedKey, manifest)
            return BackupPreviewResult(
                manifest = manifest,
                payload = BackupPayload(emptyList(), emptyList(), emptyList(), emptyList()),
                stagedPayloadFile = stagedFile.absolutePath,
                stagedPayloadKey = stagedKey
            )
        } catch (error: Throwable) {
            stagedKey?.fill(0)
            stagedFile.delete()
            throw error
        } finally {
            payloadKey.fill(0)
        }
    }

    /**
     * Authenticates the backup while re-encrypting compressed bytes under an ephemeral key.
     * The staged file contains only IV+ciphertext+GCM tag, never plaintext contact data.
     */
    private fun decryptPayloadToEncryptedStage(
        input: InputStream,
        payloadKey: ByteArray,
        payloadIv: ByteArray,
        destination: File,
        expectedHash: String
    ): ByteArray {
        val sourceCipher = Cipher.getInstance(AES_GCM_TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(payloadKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, payloadIv))
        }
        val stageKey = ByteArray(32).also(rng::nextBytes)
        val stageIv = ByteArray(GCM_IV_BYTES).also(rng::nextBytes)
        val stageCipher = Cipher.getInstance(AES_GCM_TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(stageKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, stageIv))
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_SIZE)
        try {
            FileOutputStream(destination).use { fileOutput ->
                fileOutput.write(stageIv)
                val stageOutput = CipherOutputStream(
                    BufferedOutputStream(fileOutput, IO_BUFFER_SIZE), stageCipher
                )
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    val compressed = sourceCipher.update(buffer, 0, read)
                    if (compressed != null && compressed.isNotEmpty()) {
                        digest.update(compressed)
                        stageOutput.write(compressed)
                    }
                }
                val finalCompressed = try {
                    sourceCipher.doFinal()
                } catch (_: Exception) {
                    throw SecurityException("فشل التحقق من مصادقة AES-GCM؛ النسخة تالفة أو تم تعديلها")
                }
                if (finalCompressed.isNotEmpty()) {
                    digest.update(finalCompressed)
                    stageOutput.write(finalCompressed)
                }
                require(digest.digest().toHex() == expectedHash) {
                    "فشل التحقق من بصمة SHA-256 لبيانات النسخة"
                }
                stageOutput.close()
            }
            return stageKey
        } catch (error: Throwable) {
            stageKey.fill(0)
            destination.delete()
            throw error
        }
    }

    private fun openStagedPayloadReader(file: File, stageKey: ByteArray): BufferedReader {
        val fileInput = BufferedInputStream(FileInputStream(file), IO_BUFFER_SIZE)
        val stageIv = ByteArray(GCM_IV_BYTES)
        var offset = 0
        while (offset < stageIv.size) {
            val read = fileInput.read(stageIv, offset, stageIv.size - offset)
            if (read < 0) throw IllegalArgumentException("ملف الأرشيف المرحلي غير مكتمل")
            if (read == 0) continue
            offset += read
        }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(stageKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, stageIv))
        }
        val decrypted = CipherInputStream(fileInput, cipher)
        val gzip = GZIPInputStream(BufferedInputStream(decrypted, IO_BUFFER_SIZE), IO_BUFFER_SIZE)
        return BufferedReader(InputStreamReader(gzip, Charsets.UTF_8), IO_BUFFER_SIZE)
    }

    private fun validateStreamingPayload(file: File, stageKey: ByteArray, manifest: BackupManifest) {
        var sources = 0L
        var categories = 0L
        var entries = 0L
        var exceptions = 0L
        openStagedPayloadReader(file, stageKey).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                require(line.length <= MAX_BACKUP_RECORD_LINE_CHARS) {
                    "يوجد سجل أكبر من الحجم المسموح في النسخة الاحتياطية"
                }
                require(line.length >= 3 && line[1] == '\t') {
                    "سطر بيانات غير صالح في النسخة الاحتياطية"
                }
                val recordJson = line.substring(2)
                when (line[0]) {
                    RECORD_SOURCE -> { json.decodeFromString<BackupSourceDto>(recordJson); sources++ }
                    RECORD_CATEGORY -> { json.decodeFromString<BackupCategoryDto>(recordJson); categories++ }
                    RECORD_ENTRY -> { json.decodeFromString<BackupEntryDto>(recordJson); entries++ }
                    RECORD_EXCEPTION -> { json.decodeFromString<BackupExceptionDto>(recordJson); exceptions++ }
                    else -> throw IllegalArgumentException("نوع سجل غير معروف في النسخة الاحتياطية")
                }
            }
        }
        require(sources == manifest.sourcesCount) { "عدد المصادر لا يطابق بيان النسخة" }
        require(categories == manifest.categoriesCount) { "عدد التصنيفات لا يطابق بيان النسخة" }
        require(entries == manifest.entriesCount) { "عدد السجلات لا يطابق بيان النسخة" }
        require(exceptions == manifest.exceptionsCount) { "عدد الاستثناءات لا يطابق بيان النسخة" }
    }

    suspend fun restoreVerifiedBackup(preview: BackupPreviewResult) {
        requireBackupRestorePermission()
        val stagedPath = preview.stagedPayloadFile
        if (stagedPath.isNullOrBlank()) restoreLegacyPayload(preview)
        else restoreStreamingPayload(preview, File(stagedPath))
    }

    private suspend fun restoreLegacyPayload(preview: BackupPreviewResult) {
        val payload = preview.payload
        database.withTransaction {
            requireBackupRestorePermission()
            database.directoryDao().deleteAll()
            database.importSourceDao().deleteAll()
            database.categoryDao().deleteAll()
            database.exceptionDao().deleteAll()

            val categoryIdMap = HashMap<Long, Long>()
            for (category in payload.categories) {
                requireBackupRestorePermission()
                val newId = database.categoryDao().insert(
                    CategoryEntity(
                        name = category.name,
                        colorHex = category.colorHex,
                        iconName = category.iconName,
                        isDefault = category.isDefault,
                        createdAt = category.createdAt
                    )
                )
                categoryIdMap[category.id] = newId
            }

            val sourceIdMap = HashMap<Long, Long>()
            for (source in payload.sources) {
                requireBackupRestorePermission()
                sourceIdMap[source.id] = database.importSourceDao().insert(source.toEntity())
            }

            val restoredEntries = payload.entries.mapNotNull { entry ->
                val mappedSourceId = sourceIdMap[entry.sourceId] ?: return@mapNotNull null
                entry.toEntity(mappedSourceId, categoryIdMap[entry.categoryId])
            }
            restoredEntries.chunked(RESTORE_BATCH_SIZE).forEach { chunk ->
                requireBackupRestorePermission()
                database.directoryDao().insertAll(chunk)
            }

            val restoredExceptions = payload.exceptions.map { it.toEntity() }
            if (restoredExceptions.isNotEmpty()) {
                requireBackupRestorePermission()
                database.exceptionDao().insertAll(restoredExceptions)
            }
            requireBackupRestorePermission()
        }
    }

    private suspend fun restoreStreamingPayload(preview: BackupPreviewResult, file: File) {
        require(file.isFile) { "ملف الاستعادة المرحلي غير موجود؛ أعد فحص النسخة الاحتياطية" }
        val stageKey = preview.stagedPayloadKey
            ?: throw IllegalStateException("مفتاح ملف الاستعادة المؤقت غير متاح؛ أعد فحص النسخة الاحتياطية")
        var entriesRestored = 0L
        var sourcesRestored = 0L
        var categoriesRestored = 0L
        var exceptionsRestored = 0L
        database.withTransaction {
            requireBackupRestorePermission()
            database.directoryDao().deleteAll()
            database.importSourceDao().deleteAll()
            database.categoryDao().deleteAll()
            database.exceptionDao().deleteAll()
            val sourceIdMap = HashMap<Long, Long>()
            val categoryIdMap = HashMap<Long, Long>()
            val entryBatch = ArrayList<DirectoryEntryEntity>(RESTORE_BATCH_SIZE)
            val exceptionBatch = ArrayList<ExceptionNumberEntity>(RESTORE_BATCH_SIZE)
            openStagedPayloadReader(file, stageKey).use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    require(line.length <= MAX_BACKUP_RECORD_LINE_CHARS && line.length >= 3 && line[1] == '\t') {
                        "سطر بيانات غير صالح أثناء الاستعادة"
                    }
                    val recordJson = line.substring(2)
                    when (line[0]) {
                        RECORD_SOURCE -> {
                            val source = json.decodeFromString<BackupSourceDto>(recordJson)
                            sourceIdMap[source.id] = database.importSourceDao().insert(source.toEntity())
                            sourcesRestored++
                        }
                        RECORD_CATEGORY -> {
                            val category = json.decodeFromString<BackupCategoryDto>(recordJson)
                            categoryIdMap[category.id] = database.categoryDao().insert(
                                CategoryEntity(
                                    name = category.name, colorHex = category.colorHex,
                                    iconName = category.iconName, isDefault = category.isDefault,
                                    createdAt = category.createdAt
                                )
                            )
                            categoriesRestored++
                        }
                        RECORD_ENTRY -> {
                            val entry = json.decodeFromString<BackupEntryDto>(recordJson)
                            val sourceId = sourceIdMap[entry.sourceId]
                                ?: throw IllegalArgumentException("سجل مرتبط بمصدر غير موجود في النسخة")
                            entryBatch += entry.toEntity(sourceId, categoryIdMap[entry.categoryId])
                            if (entryBatch.size >= RESTORE_BATCH_SIZE) {
                                requireBackupRestorePermission()
                                currentCoroutineContext().ensureActive()
                                database.directoryDao().insertAll(entryBatch.toList())
                                entriesRestored += entryBatch.size
                                entryBatch.clear()
                            }
                        }
                        RECORD_EXCEPTION -> {
                            val item = json.decodeFromString<BackupExceptionDto>(recordJson)
                            exceptionBatch += item.toEntity()
                            if (exceptionBatch.size >= RESTORE_BATCH_SIZE) {
                                requireBackupRestorePermission()
                                currentCoroutineContext().ensureActive()
                                database.exceptionDao().insertAll(exceptionBatch.toList())
                                exceptionsRestored += exceptionBatch.size
                                exceptionBatch.clear()
                            }
                        }
                        else -> throw IllegalArgumentException("نوع سجل غير معروف أثناء الاستعادة")
                    }
                }
            }
            if (entryBatch.isNotEmpty()) {
                requireBackupRestorePermission()
                database.directoryDao().insertAll(entryBatch)
                entriesRestored += entryBatch.size
            }
            if (exceptionBatch.isNotEmpty()) {
                requireBackupRestorePermission()
                database.exceptionDao().insertAll(exceptionBatch)
                exceptionsRestored += exceptionBatch.size
            }
            require(sourcesRestored == preview.manifest.sourcesCount) { "عدد المصادر المستعادة غير مكتمل" }
            require(categoriesRestored == preview.manifest.categoriesCount) { "عدد التصنيفات المستعادة غير مكتمل" }
            require(entriesRestored == preview.manifest.entriesCount) { "عدد السجلات المستعادة غير مكتمل" }
            require(exceptionsRestored == preview.manifest.exceptionsCount) { "عدد الاستثناءات المستعادة غير مكتمل" }
            requireBackupRestorePermission()
        }
        disposePreview(preview)
    }

    fun disposePreview(preview: BackupPreviewResult?) {
        preview?.stagedPayloadFile?.let { path -> runCatching { File(path).delete() } }
        preview?.stagedPayloadKey?.fill(0)
    }

    private fun cleanupStaleBackupTemps() {
        val now = System.currentTimeMillis()
        tempDirectory().listFiles { file -> file.isFile && file.name.startsWith(TEMP_PREFIX) }
            ?.forEach { if (now - it.lastModified() > STALE_TEMP_MAX_AGE_MS) it.delete() }
    }

    private fun createTempBackupFile(suffix: String): File {
        val root = tempDirectory()
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء مساحة مؤقتة آمنة للأرشفة" }
        return File.createTempFile(TEMP_PREFIX, suffix, root)
    }

    private fun tempDirectory(): File {
        val path = database.openHelper.writableDatabase.path
        return File(path).parentFile?.takeIf { it.isDirectory }
            ?: File(System.getProperty("java.io.tmpdir") ?: ".").absoluteFile
    }

    private fun deriveBackupKeys(
        ownerPin: String,
        recoveryKey: String,
        salt: ByteArray
    ): Pair<ByteArray, ByteArray> {
        val normalizedRecoveryKey = SecurityManager.normalizeRecoveryKey(recoveryKey)
        val combinedSecret = "${ownerPin.trim()}:$normalizedRecoveryKey".toCharArray()
        val master = SecurityManager.deriveKey(combinedSecret, salt, iterations = 120_000)
        val manifestKey = SecurityManager.sha256(master + "DALEEL_MANIFEST_KEY".toByteArray())
        val payloadKey = SecurityManager.sha256(master + "DALEEL_PAYLOAD_KEY".toByteArray())
        master.fill(0)
        return manifestKey to payloadKey
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(IO_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun ByteArray.toHex(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun gzipDecompress(compressed: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }

    private fun writeRecord(writer: BufferedWriter, kind: Char, jsonRecord: String) {
        writer.write(kind.code)
        writer.write('\t'.code)
        writer.write(jsonRecord)
        writer.newLine()
    }

    private fun validateLegacyCounts(manifest: BackupManifest, payload: BackupPayload) {
        require(payload.sources.size.toLong() == manifest.sourcesCount) { "عدد المصادر لا يطابق بيان النسخة" }
        require(payload.categories.size.toLong() == manifest.categoriesCount) { "عدد التصنيفات لا يطابق بيان النسخة" }
        require(payload.entries.size.toLong() == manifest.entriesCount) { "عدد السجلات لا يطابق بيان النسخة" }
        require(payload.exceptions.size.toLong() == manifest.exceptionsCount) { "عدد الاستثناءات لا يطابق بيان النسخة" }
    }

    private fun DirectoryEntryEntity.toBackupDto() = BackupEntryDto(
        id, sourceId, rawName, normalizedName, condensedName, rawPhone, normalizedPhone,
        nationalDigits, countryCode, isYemeni, isInternational, isValidPhone, hasPhone,
        phoneValidationReason, sheetOrTableName, rowNumber, sourceColumnName, categoryId,
        recordFingerprint, createdAt, updatedAt
    )

    private fun BackupSourceDto.toEntity() = ImportSourceEntity(
        fileName = fileName,
        fileUriHash = fileUriHash,
        contentHash = contentHash,
        sourceType = sourceType,
        sheetOrTableCount = sheetOrTableCount,
        totalRecordsImported = totalRecordsImported,
        validPhoneCount = validPhoneCount,
        invalidPhoneCount = invalidPhoneCount,
        nameOnlyCount = nameOnlyCount,
        importedAt = importedAt,
        lastReimportedAt = lastReimportedAt
    )

    private fun BackupEntryDto.toEntity(mappedSourceId: Long, mappedCategoryId: Long?) = DirectoryEntryEntity(
        sourceId = mappedSourceId,
        rawName = rawName,
        normalizedName = normalizedName,
        condensedName = condensedName,
        rawPhone = rawPhone,
        normalizedPhone = normalizedPhone,
        nationalDigits = nationalDigits,
        countryCode = countryCode,
        isYemeni = isYemeni,
        isInternational = isInternational,
        isValidPhone = isValidPhone,
        hasPhone = hasPhone,
        phoneValidationReason = phoneValidationReason,
        sheetOrTableName = sheetOrTableName,
        rowNumber = rowNumber,
        sourceColumnName = sourceColumnName,
        categoryId = mappedCategoryId,
        recordFingerprint = recordFingerprint,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun BackupExceptionDto.toEntity() = ExceptionNumberEntity(
        rawPhone = rawPhone,
        normalizedPhone = normalizedPhone,
        label = label,
        suppressCallerPopup = suppressCallerPopup,
        createdAt = createdAt
    )

    companion object {
        private val MAGIC_HEADER = "DALEELBK1".toByteArray(Charsets.US_ASCII)
        private const val LEGACY_FORMAT_VERSION = 1
        private const val FORMAT_VERSION = 2
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val IO_BUFFER_SIZE = 128 * 1024
        private const val BACKUP_ENTRY_BATCH_SIZE = 1000
        private const val RESTORE_BATCH_SIZE = 500
        private const val MAX_MANIFEST_BYTES = 5_000_000
        private const val LEGACY_MAX_ENCRYPTED_PAYLOAD_BYTES = 500_000_000
        private const val MAX_BACKUP_RECORD_LINE_CHARS = 10_000_000
        private const val TEMP_PREFIX = "daleel-backup-v2-"
        private const val STALE_TEMP_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val RECORD_SOURCE = 'S'
        private const val RECORD_CATEGORY = 'C'
        private const val RECORD_ENTRY = 'E'
        private const val RECORD_EXCEPTION = 'X'
    }
}
