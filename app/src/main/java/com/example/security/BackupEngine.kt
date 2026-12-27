package com.example.security

import android.content.Context
import android.util.Base64

import androidx.room.withTransaction
import com.example.data.db.DaleelDatabase
import com.example.domain.importer.StorageSpace
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.data.db.entity.ExternalSqliteMappingEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.entity.InternalDirectoryPhoneEntity
import com.example.data.db.entity.InternalDirectoryNameEntity
import com.example.data.db.entity.InternalDirectoryNameOnlyEntity
import com.example.data.db.entity.InternalDirectoryOriginEntity
import com.example.data.db.entity.InternalDirectoryPhoneOriginEntity
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault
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
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.jce.provider.BouncyCastleProvider

@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val createdAt: Long,
    val sourcesCount: Long,
    val entriesCount: Long,
    val categoriesCount: Long,
    val exceptionsCount: Long,
    val payloadSha256Hex: String,
    val externalSqliteSourcesCount: Long = 0L,
    val externalSqliteMappingsCount: Long = 0L,
    val externalSqliteBytes: Long = 0L,
    val compactPhonesCount: Long = 0L,
    val compactNamesCount: Long = 0L,
    val compactNameOnlyCount: Long = 0L,
    val compactOriginsCount: Long = 0L,
    val compactPhoneOriginsCount: Long = 0L,
    val backupType: String = "DIRECTORY",
    val smsArchivesCount: Long = 0L,
    val smsArchiveFilesCount: Long = 0L,
    val smsMessagesCount: Long = 0L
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
data class BackupExternalSqliteSourceDto(
    val id: Long,
    val displayName: String,
    val contentHash: String,
    val fileSizeBytes: Long,
    val tableName: String,
    val nameColumn: String,
    val phoneColumn: String,
    val phoneColumnsJson: String,
    val encrypted: Boolean,
    val enabled: Boolean,
    val indexingState: String,
    val nameIndexState: String,
    val nameLastIndexedRowId: Long?,
    val nameLastIndexedKey: String?,
    val nameIndexingProgressDone: Long,
    val nameIndexingProgressTotal: Long,
    val nameIndexError: String?,
    val lastIndexedRowId: Long?,
    val lastIndexedKey: String?,
    val indexingProgressDone: Long,
    val indexingProgressTotal: Long,
    val sourceRowCount: Long,
    val nonEmptyNameCount: Long,
    val nonEmptyPhoneCount: Long,
    val statisticsState: String,
    val statisticsUpdatedAt: Long?,
    val lastError: String?,
    val createdAt: Long,
    val lastVerifiedAt: Long?
)

@Serializable
data class BackupExternalSqliteMappingDto(
    val id: Long,
    val sourceId: Long,
    val mappingKey: String,
    val joinMode: String,
    val namesTable: String,
    val nameColumn: String,
    val namesJoinKeyColumn: String?,
    val phonesTable: String?,
    val phoneColumnsJson: String,
    val phonesJoinKeyColumn: String?,
    val bridgeTable: String?,
    val bridgeToNamesColumn: String?,
    val bridgeToPhonesColumn: String?,
    val enabled: Boolean,
    val createdAt: Long
)

@Serializable
data class BackupExternalSqliteChunkDto(
    val sourceId: Long,
    val chunkIndex: Long,
    val dataBase64: String
)

data class StagedExternalSqliteSource(
    val metadata: BackupExternalSqliteSourceDto,
    val file: File
)

@Serializable
data class BackupCompactPhoneDto(val phoneKey: String, val rawPhone: String, val nationalDigits: String, val countryCode: String, val isValid: Boolean, val createdAt: Long)
@Serializable
data class BackupCompactNameDto(val id: Long, val phoneKey: String, val rawName: String, val normalizedName: String, val condensedName: String)
@Serializable
data class BackupCompactNameOnlyDto(val id: Long, val sourceId: Long, val rawName: String, val normalizedName: String, val condensedName: String)
@Serializable
data class BackupCompactOriginDto(val sourceId: Long, val nameId: Long)
@Serializable
data class BackupCompactPhoneOriginDto(val sourceId: Long, val phoneKey: String, val rawPhone: String)

@Serializable
data class BackupSmsArchiveDto(
    val id: Long,
    val name: String,
    val folderUri: String?,
    val ownerName: String?,
    val ownerPhone: String?,
    val createdAt: Long,
    val updatedAt: Long,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val collectionName: String? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val collectionId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val ownerPhoneAliases: String = "",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val isPeriodContainer: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val archiveYear: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val archiveMonth: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val archiveNote: String? = null
)
@Serializable
data class BackupSmsArchiveFileDto(val id: Long, val archiveId: Long, val fileName: String, val contentHash: String, val importedAt: Long, val totalRows: Long, val importedRows: Long, val excludedRows: Long, val invalidRows: Long, val reviewRows: Long, val status: String)
@Serializable
data class BackupSmsMessageDto(val id: Long, val archiveId: Long, val sourceFileId: Long, val sheetName: String, val rowNumber: Long, val senderRaw: String, val receiverRaw: String, val senderNormalized: String, val receiverNormalized: String, val body: String, val timestampMs: Long, val importDecision: String, val decisionReason: String, val importedAt: Long, val peerNameRaw: String, val messageIdRaw: String = "", val serviceCenterRaw: String = "", val senderNameRaw: String = "", val receiverNameRaw: String = "")

@Serializable
data class BackupPayload(
    val sources: List<BackupSourceDto>,
    val categories: List<BackupCategoryDto>,
    val entries: List<BackupEntryDto>,
    val exceptions: List<BackupExceptionDto>
)

data class BackupPreviewResult(
    val manifest: BackupManifest,
    /** Populated for legacy V1 backups. V2/V3 keep records in a private staged file. */
    val payload: BackupPayload,
    val stagedPayloadFile: String? = null,
    /** Ephemeral key for the encrypted, app-private verified staging file. */
    val stagedPayloadKey: ByteArray? = null,
    /** Exact-byte SQLite source files extracted into private staging during verification. */
    val stagedExternalSqliteSources: List<StagedExternalSqliteSource> = emptyList()
)

/**
 * Frames ciphertext into bounded chunks. close() writes a zero-length terminator
 * but deliberately does not close the enclosing backup document stream.
 */
private class ChunkedBackupOutputStream(
    private val destination: DataOutputStream,
    private val maxChunkBytes: Int
) : OutputStream() {
    private val buffer = ByteArray(maxChunkBytes)
    private var bufferedBytes = 0
    private var closed = false

    private fun flushChunk() {
        if (bufferedBytes == 0) return
        destination.writeInt(bufferedBytes)
        destination.write(buffer, 0, bufferedBytes)
        bufferedBytes = 0
    }

    override fun write(value: Int) {
        if (closed) throw IOException("Chunked backup payload is closed")
        if (bufferedBytes == buffer.size) flushChunk()
        buffer[bufferedBytes++] = value.toByte()
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (closed) throw IOException("Chunked backup payload is closed")
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException()
        }
        var sourceOffset = offset
        var remaining = length
        while (remaining > 0) {
            if (bufferedBytes == buffer.size) flushChunk()
            val copyLength = minOf(remaining, buffer.size - bufferedBytes)
            bytes.copyInto(buffer, bufferedBytes, sourceOffset, sourceOffset + copyLength)
            bufferedBytes += copyLength
            sourceOffset += copyLength
            remaining -= copyLength
        }
    }

    override fun flush() {
        if (closed) throw IOException("Chunked backup payload is closed")
        flushChunk()
        destination.flush()
    }

    override fun close() {
        if (closed) return
        flushChunk()
        destination.writeInt(0)
        destination.flush()
        closed = true
    }
}


/**
 * Writes the existing V6 external-SQLite JSON record without materializing a
 * Base64 String and a second JSON String for every 32 KiB source chunk.
 * The field order and Base64 alphabet/padding intentionally match
 * BackupExternalSqliteChunkDto serialization, keeping old readers compatible.
 */
private class ExternalSqliteChunkRecordWriter(
    private val writer: BufferedWriter,
    private val recordType: Char
) {
    private val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val encodedBuffer = CharArray(4096)
    private var encodedBufferSize = 0

    fun write(sourceId: Long, chunkIndex: Long, bytes: ByteArray, length: Int) {
        require(length in 0..bytes.size) { "حجم مقطع SQLite غير صالح" }
        writer.write(recordType.code)
        writer.write('\t'.code)
        writer.write("{\"sourceId\":")
        writer.write(sourceId.toString())
        writer.write(",\"chunkIndex\":")
        writer.write(chunkIndex.toString())
        writer.write(",\"dataBase64\":\"")
        writeBase64(bytes, length)
        writer.write("\"}")
        writer.newLine()
    }

    private fun writeBase64(bytes: ByteArray, length: Int) {
        var offset = 0
        while (offset + 2 < length) {
            val first = bytes[offset].toInt() and 0xff
            val second = bytes[offset + 1].toInt() and 0xff
            val third = bytes[offset + 2].toInt() and 0xff
            append(alphabet[first ushr 2])
            append(alphabet[((first and 0x03) shl 4) or (second ushr 4)])
            append(alphabet[((second and 0x0f) shl 2) or (third ushr 6)])
            append(alphabet[third and 0x3f])
            offset += 3
        }

        when (length - offset) {
            1 -> {
                val first = bytes[offset].toInt() and 0xff
                append(alphabet[first ushr 2])
                append(alphabet[(first and 0x03) shl 4])
                append('=')
                append('=')
            }
            2 -> {
                val first = bytes[offset].toInt() and 0xff
                val second = bytes[offset + 1].toInt() and 0xff
                append(alphabet[first ushr 2])
                append(alphabet[((first and 0x03) shl 4) or (second ushr 4)])
                append(alphabet[(second and 0x0f) shl 2])
                append('=')
            }
        }
        flushEncodedBuffer()
    }

    private fun append(value: Char) {
        encodedBuffer[encodedBufferSize++] = value
        if (encodedBufferSize == encodedBuffer.size) flushEncodedBuffer()
    }

    private fun flushEncodedBuffer() {
        if (encodedBufferSize == 0) return
        writer.write(encodedBuffer, 0, encodedBufferSize)
        encodedBufferSize = 0
    }
}

/** Reads V6 ciphertext chunks and stops before the trailing encrypted manifest. */
private class ChunkedBackupInputStream(
    private val source: DataInputStream,
    private val maxChunkBytes: Int
) : InputStream() {
    private var remainingInChunk = 0
    private var finished = false
    private val singleByte = ByteArray(1)

    override fun read(): Int {
        val count = read(singleByte, 0, 1)
        return if (count < 0) -1 else (singleByte[0].toInt() and 0xff)
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException()
        }
        if (length == 0) return 0
        if (finished) return -1
        if (remainingInChunk == 0) {
            val nextLength = try {
                source.readInt()
            } catch (error: IOException) {
                throw IOException("انتهت حمولة النسخة قبل علامة الإنهاء", error)
            }
            if (nextLength == 0) {
                finished = true
                return -1
            }
            if (nextLength !in 1..maxChunkBytes) {
                throw IOException("حجم مقطع مشفر غير صالح في النسخة الاحتياطية")
            }
            remainingInChunk = nextLength
        }
        val count = minOf(length, remainingInChunk)
        source.readFully(bytes, offset, count)
        remainingInChunk -= count
        return count
    }

    override fun close() {
        // The manifest footer is read from the same DataInputStream afterward.
    }
}

class BackupEngine(
    private val database: DaleelDatabase,
    private val userAccounts: UserAccountManager? = null,
    private val filesDir: File,
    private val deviceKeyProvider: (() -> ByteArray)? = null,
    private val appContext: Context? = null
) {
    private data class MultiAccessKeyMaterial(
        val manifestKey: ByteArray,
        val payloadKey: ByteArray,
        val ownerWrappedMasterKey: ByteArray,
        val deviceWrappedMasterKey: ByteArray,
        val portableRecoveryWrappedMasterKey: ByteArray?
    )
    private fun requireBackupExportPermission() {
        if (userAccounts != null && !userAccounts.isAllowed(OwnerPermission.BACKUP_EXPORT)) {
            throw SecurityException("إنشاء النسخ الاحتياطية متاح للمدير فقط")
        }
    }

    private fun requireBackupRestoreInspectionPermission() {
        if (userAccounts != null &&
            !userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE) &&
            !userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE_DIRECTORY) &&
            !userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES)
        ) {
            throw SecurityException("لا تملك صلاحية استيراد نسخة احتياطية")
        }
    }

    private fun requireStandardUserBackupContentsPermission(manifest: BackupManifest) {
        if (userAccounts?.currentRole() == AppUserRole.STANDARD &&
            manifest.backupType == BACKUP_TYPE_DIRECTORY &&
            manifest.externalSqliteSourcesCount > 0L
        ) {
            throw SecurityException(
                "استيراد المستخدم العادي يقتصر على الدليل الداخلي؛ لا يمكن استيراد أو استبدال قواعد SQLite الخارجية."
            )
        }
    }

    private fun requireBackupRestorePermission(backupType: String) {
        if (userAccounts == null) return
        val hasFullRestorePermission = userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE)
        val hasDirectoryRestorePermission = backupType == BACKUP_TYPE_DIRECTORY &&
            userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE_DIRECTORY)
        val hasSmsRestorePermission = backupType == BACKUP_TYPE_SMS &&
            userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES)
        if (!hasFullRestorePermission && !hasDirectoryRestorePermission && !hasSmsRestorePermission) {
            throw SecurityException(
                if (backupType == BACKUP_TYPE_SMS) {
                    "لا تملك صلاحية استيراد نسخة أرشيف SMS"
                } else {
                    "لا تملك صلاحية استعادة نسخة دليل الأرقام"
                }
            )
        }
    }

    private fun streamingAesGcmCipher(): Cipher =
        Cipher.getInstance(AES_GCM_TRANSFORMATION, BouncyCastleProvider())

    private val json = Json { ignoreUnknownKeys = true }
    private val rng = SecureRandom()

    /**
     * V3 serializes internal records and exact-byte SQLite attachments, then compresses and hashes the stream,
     * then encrypts it directly into a temporary ciphertext file. Plain contact data
     * never lands in an unencrypted temporary archive.
     */
    suspend fun createEncryptedBackup(
        outputStream: OutputStream,
        ownerPin: String,
        recoveryKey: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        onStage: (String) -> Unit = { },
        includeExternalSourceIds: Set<Long> = emptySet(),
        backupRecoveryCode: String = ""
    ): BackupManifest {
        requireBackupExportPermission()
        // A worker killed by Android may leave an unfinished encrypted payload behind.
        // A new unique export owns this staging slot, so discard orphaned export payloads first.
        cleanupStaleBackupTemps(removeAbandonedExportPayloads = true)
        val exportBatchSize = backupExportBatchSize()
        val salt = ByteArray(32).also(rng::nextBytes)
        val keyMaterial = createMultiAccessKeyMaterial(ownerPin, recoveryKey, backupRecoveryCode, salt)
        val manifestKey = keyMaterial.manifestKey
        val payloadKey = keyMaterial.payloadKey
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
            val allExternalSources = database.externalSqliteSourceDao().getAll()
            val selectedIds = includeExternalSourceIds.toSet()
            require(selectedIds.all { it > 0L }) { "توجد هوية غير صالحة لقاعدة SQLite المحددة." }
            val externalSources = allExternalSources.filter { it.id in selectedIds }
            require(externalSources.size == selectedIds.size) {
                "تغيرت قائمة قواعد SQLite المحددة أو أُزيلت قاعدة منها؛ أعد فتح شاشة النسخ وحدد القواعد مجدداً."
            }
            val externalMappingsBySource = externalSources.associate { source ->
                source.id to database.externalSqliteMappingDao().getForSource(source.id).map { it.toBackupDto() }
            }
            val totalExternalMappings = externalMappingsBySource.values.sumOf { it.size.toLong() }
            val totalExternalBytes = externalSources.fold(0L) { total, source ->
                Math.addExact(total, source.fileSizeBytes)
            }
            val maxEntryId = database.directoryDao().getMaxEntryIdSync()
            val totalEntries = database.directoryDao().getTotalEntriesCountSync()
            val compactDao = database.internalDirectoryDao()
            val compactPhonesTotal = compactDao.countPhones()
            val compactNamesTotal = compactDao.countNames()
            val compactNameOnlyTotal = compactDao.countNameOnly()
            val compactOriginsTotal = compactDao.countOrigins()
            val compactPhoneOriginsTotal = compactDao.countPhoneOrigins()
            val compactTotal = compactPhonesTotal + compactNamesTotal + compactNameOnlyTotal +
                compactOriginsTotal + compactPhoneOriginsTotal
            val totalProgressUnits = Math.addExact(
                Math.addExact(Math.addExact(totalEntries, totalExternalBytes), compactTotal),
                totalExternalMappings
            )
            var entriesCount = 0L
            var externalBytesWritten = 0L
            var externalMappingsWritten = 0L
            var compactPhonesWritten = 0L
            var compactNamesWritten = 0L
            var compactNameOnlyWritten = 0L
            var compactOriginsWritten = 0L
            var compactPhoneOriginsWritten = 0L
            var lastProgressReported = 0L
            // WorkManager progress updates are persisted. Throttle them so copying a
            // multi-gigabyte SQLite file does not enqueue one database write per 32 KiB chunk.
            // Keep memory checkpoints fresh while copying very large SQLite files.
            // A total/200 interval was ~39 MiB on the reported 7.7 GiB backup.
            val progressReportInterval = minOf(4L * 1024L * 1024L, maxOf(1L, totalProgressUnits / 200L))
            fun reportProgress(force: Boolean = false) {
                val done = entriesCount + externalBytesWritten + externalMappingsWritten +
                    compactPhonesWritten + compactNamesWritten + compactNameOnlyWritten +
                    compactOriginsWritten + compactPhoneOriginsWritten
                if (force || done == totalProgressUnits || done - lastProgressReported >= progressReportInterval) {
                    onProgress(done, totalProgressUnits)
                    lastProgressReported = done
                }
            }
            onStage("تهيئة تدفق النسخة الاحتياطية المشفرة")
            onProgress(0L, totalProgressUnits)
            val digest = MessageDigest.getInstance("SHA-256")
            val (dataOutput, writer) = openMultiAccessChunkedPayloadWriter(
                outputStream, salt, payloadIv, payloadKey, digest,
                keyMaterial.ownerWrappedMasterKey, keyMaterial.deviceWrappedMasterKey,
                keyMaterial.portableRecoveryWrappedMasterKey
            )
            writer.use { writer ->
                    val externalChunkWriter = ExternalSqliteChunkRecordWriter(writer, RECORD_EXTERNAL_CHUNK)
                    sources.forEach { writeRecord(writer, RECORD_SOURCE, json.encodeToString(it)) }
                    categories.forEach { writeRecord(writer, RECORD_CATEGORY, json.encodeToString(it)) }
                    exceptions.forEach { writeRecord(writer, RECORD_EXCEPTION, json.encodeToString(it)) }

                    externalSources.forEachIndexed { sourceIndex, source ->
                        currentCoroutineContext().ensureActive()
                        onStage("نسخ مرفق SQLite رقم ${sourceIndex + 1} من ${externalSources.size}")
                        val sourceFile = resolveExternalSqliteSourceFile(source)
                        writeRecord(
                            writer,
                            RECORD_EXTERNAL_SOURCE,
                            json.encodeToString(source.toBackupDto())
                        )
                        val digestForSource = MessageDigest.getInstance("SHA-256")
                        var copiedBytes = 0L
                        var chunkIndex = 0L
                        FileInputStream(sourceFile).use { input ->
                            val buffer = ByteArray(EXTERNAL_SQLITE_CHUNK_BYTES)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                digestForSource.update(buffer, 0, count)
                                externalChunkWriter.write(source.id, chunkIndex++, buffer, count)
                                copiedBytes += count
                                externalBytesWritten += count
                                reportProgress()
                            }
                        }
                        check(copiedBytes == source.fileSizeBytes) {
                            "حجم قاعدة SQLite الخارجية لا يطابق بياناتها المسجلة: ${source.displayName}"
                        }
                        check(digestForSource.digest().toHex().equals(source.contentHash, ignoreCase = true)) {
                            "بصمة قاعدة SQLite الخارجية لا تطابق محتوى الملف: ${source.displayName}"
                        }
                        externalMappingsBySource[source.id].orEmpty().forEach { mapping ->
                            writeRecord(writer, RECORD_EXTERNAL_MAPPING, json.encodeToString(mapping))
                            externalMappingsWritten++
                        }
                        reportProgress()
                    }
                    check(externalMappingsWritten == totalExternalMappings) {
                        "لم تُحفظ جميع إعدادات ربط قواعد SQLite الخارجية."
                    }
                    check(externalBytesWritten == totalExternalBytes) {
                        "لم تُقرأ جميع بايتات قواعد SQLite الخارجية أثناء إنشاء النسخة."
                    }

                    onStage("تصدير فهارس الأرقام والأسماء")
                    var afterPhoneKey = ""
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val page = compactDao.exportPhonesAfter(afterPhoneKey, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_COMPACT_PHONE, json.encodeToString(item.toBackupDto()))
                            afterPhoneKey = item.phoneKey
                            compactPhonesWritten++
                        }
                        reportProgress()
                        requireBackupExportPermission()
                    }
                    var afterNameId = 0L
                    while (true) {
                        val page = compactDao.exportNamesAfter(afterNameId, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_COMPACT_NAME, json.encodeToString(item.toBackupDto()))
                            afterNameId = item.id
                            compactNamesWritten++
                        }
                        reportProgress()
                        requireBackupExportPermission()
                    }
                    var afterNameOnlyId = 0L
                    while (true) {
                        val page = compactDao.exportNameOnlyAfter(afterNameOnlyId, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_COMPACT_NAME_ONLY, json.encodeToString(item.toBackupDto()))
                            afterNameOnlyId = item.id
                            compactNameOnlyWritten++
                        }
                        reportProgress()
                        requireBackupExportPermission()
                    }
                    var afterOriginSourceId = 0L
                    var afterOriginNameId = 0L
                    while (true) {
                        val page = compactDao.exportOriginsAfter(afterOriginSourceId, afterOriginNameId, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_COMPACT_ORIGIN, json.encodeToString(item.toBackupDto()))
                            afterOriginSourceId = item.sourceId
                            afterOriginNameId = item.nameId
                            compactOriginsWritten++
                        }
                        reportProgress()
                        requireBackupExportPermission()
                    }
                    var afterPhoneOriginSourceId = 0L
                    var afterPhoneOriginKey = ""
                    var afterPhoneOriginRaw = ""
                    while (true) {
                        val page = compactDao.exportPhoneOriginsAfter(
                            afterPhoneOriginSourceId, afterPhoneOriginKey, afterPhoneOriginRaw, exportBatchSize
                        )
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_COMPACT_PHONE_ORIGIN, json.encodeToString(item.toBackupDto()))
                            afterPhoneOriginSourceId = item.sourceId
                            afterPhoneOriginKey = item.phoneKey
                            afterPhoneOriginRaw = item.rawPhone
                            compactPhoneOriginsWritten++
                        }
                        reportProgress()
                        requireBackupExportPermission()
                    }

                    check(compactPhonesWritten == compactPhonesTotal &&
                        compactNamesWritten == compactNamesTotal &&
                        compactNameOnlyWritten == compactNameOnlyTotal &&
                        compactOriginsWritten == compactOriginsTotal &&
                        compactPhoneOriginsWritten == compactPhoneOriginsTotal) {
                        "تغيرت بيانات الدليل أثناء النسخ الاحتياطي؛ أعد المحاولة لضمان نسخة متسقة"
                    }

                    onStage("تصدير سجلات الدليل التفصيلية")
                    var afterId = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val page = database.directoryDao().getEntriesAfterId(
                            afterId = afterId, maxId = maxEntryId, limit = exportBatchSize
                        )
                        if (page.isEmpty()) break
                        for (entry in page) {
                            currentCoroutineContext().ensureActive()
                            writeRecord(writer, RECORD_ENTRY, json.encodeToString(entry.toBackupDto()))
                            entriesCount++
                            afterId = entry.id
                        }
                        reportProgress()
                        requireBackupExportPermission()
                    }
                    check(
                        entriesCount == totalEntries &&
                            database.directoryDao().getTotalEntriesCountSync() == totalEntries &&
                            database.directoryDao().getMaxEntryIdSync() == maxEntryId
                    ) {
                        "تغيرت السجلات أثناء النسخ الاحتياطي؛ أُلغيت العملية لمنع إنشاء نسخة غير مكتملة"
                    }
            }

            onStage("إنهاء ضغط وتشفير النسخة الاحتياطية")
            reportProgress(force = true)
            val manifest = BackupManifest(
                formatVersion = if (backupRecoveryCode.isBlank()) MULTI_ACCESS_FORMAT_VERSION else PORTABLE_FORMAT_VERSION,
                createdAt = System.currentTimeMillis(),
                sourcesCount = sources.size.toLong(),
                entriesCount = entriesCount,
                categoriesCount = categories.size.toLong(),
                exceptionsCount = exceptions.size.toLong(),
                payloadSha256Hex = digest.digest().toHex(),
                externalSqliteSourcesCount = externalSources.size.toLong(),
                externalSqliteMappingsCount = externalMappingsWritten,
                externalSqliteBytes = externalBytesWritten,
                compactPhonesCount = compactPhonesWritten,
                compactNamesCount = compactNamesWritten,
                compactNameOnlyCount = compactNameOnlyWritten,
                compactOriginsCount = compactOriginsWritten,
                compactPhoneOriginsCount = compactPhoneOriginsWritten
            )
            writeManifestFooter(dataOutput, manifestKey, manifest)
            return manifest
        } finally {
            manifestKey.fill(0)
            payloadKey.fill(0)
            keyMaterial.ownerWrappedMasterKey.fill(0)
            keyMaterial.deviceWrappedMasterKey.fill(0)
            keyMaterial.portableRecoveryWrappedMasterKey?.fill(0)
        }
    }

    /** Creates a standalone encrypted backup containing only the app's imported SMS archives. */
    suspend fun createEncryptedSmsArchiveBackup(
        outputStream: OutputStream,
        ownerPin: String,
        recoveryKey: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        backupRecoveryCode: String = ""
    ): BackupManifest {
        requireBackupExportPermission()
        // Remove a payload orphaned by a process death before staging the next export.
        cleanupStaleBackupTemps(removeAbandonedExportPayloads = true)
        val dao = database.smsArchiveDao()
        val exportBatchSize = backupExportBatchSize()
        val archivesTotal = dao.countArchives()
        val filesTotal = dao.countArchiveFiles()
        val messagesTotal = dao.countAllMessages()
        val total = archivesTotal + filesTotal + messagesTotal
        val salt = ByteArray(32).also(rng::nextBytes)
        val keyMaterial = createMultiAccessKeyMaterial(ownerPin, recoveryKey, backupRecoveryCode, salt)
        val manifestKey = keyMaterial.manifestKey
        val payloadKey = keyMaterial.payloadKey
        val payloadIv = ByteArray(GCM_IV_BYTES).also(rng::nextBytes)
        var archivesWritten = 0L
        var filesWritten = 0L
        var messagesWritten = 0L
        var lastProgressReported = 0L
        val progressReportInterval = maxOf(1L, total / 200L)
        fun reportSmsProgress(force: Boolean = false) {
            val done = archivesWritten + filesWritten + messagesWritten
            if (force || done == total || done - lastProgressReported >= progressReportInterval) {
                onProgress(done, total)
                lastProgressReported = done
            }
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val (dataOutput, writer) = openMultiAccessChunkedPayloadWriter(
                outputStream, salt, payloadIv, payloadKey, digest,
                keyMaterial.ownerWrappedMasterKey, keyMaterial.deviceWrappedMasterKey,
                keyMaterial.portableRecoveryWrappedMasterKey
            )
            onProgress(0L, total)
            writer.use { writer ->
                    var afterId = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val page = dao.exportArchivesAfter(afterId, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_SMS_ARCHIVE, json.encodeToString(item.toBackupDto()))
                            afterId = item.id
                            archivesWritten++
                        }
                        reportSmsProgress()
                        requireBackupExportPermission()
                    }
                    afterId = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val page = dao.exportFilesAfter(afterId, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_SMS_FILE, json.encodeToString(item.toBackupDto()))
                            afterId = item.id
                            filesWritten++
                        }
                        reportSmsProgress()
                        requireBackupExportPermission()
                    }
                    afterId = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val page = dao.exportMessagesAfter(afterId, exportBatchSize)
                        if (page.isEmpty()) break
                        page.forEach { item ->
                            writeRecord(writer, RECORD_SMS_MESSAGE, json.encodeToString(item.toBackupDto()))
                            afterId = item.id
                            messagesWritten++
                        }
                        reportSmsProgress()
                        requireBackupExportPermission()
                    }
            }
            check(archivesWritten == archivesTotal && filesWritten == filesTotal && messagesWritten == messagesTotal &&
                dao.countArchives() == archivesTotal && dao.countArchiveFiles() == filesTotal &&
                dao.countAllMessages() == messagesTotal) {
                "تغيرت أرشيفات الرسائل أثناء إنشاء النسخة؛ أعد المحاولة لضمان نسخة مكتملة"
            }
            reportSmsProgress(force = true)
            val manifest = BackupManifest(
                formatVersion = if (backupRecoveryCode.isBlank()) MULTI_ACCESS_FORMAT_VERSION else PORTABLE_FORMAT_VERSION,
                createdAt = System.currentTimeMillis(),
                sourcesCount = 0L,
                entriesCount = 0L,
                categoriesCount = 0L,
                exceptionsCount = 0L,
                payloadSha256Hex = digest.digest().toHex(),
                backupType = BACKUP_TYPE_SMS,
                smsArchivesCount = archivesWritten,
                smsArchiveFilesCount = filesWritten,
                smsMessagesCount = messagesWritten
            )
            writeManifestFooter(dataOutput, manifestKey, manifest)
            return manifest
        } finally {
            manifestKey.fill(0)
            payloadKey.fill(0)
            keyMaterial.ownerWrappedMasterKey.fill(0)
            keyMaterial.deviceWrappedMasterKey.fill(0)
            keyMaterial.portableRecoveryWrappedMasterKey?.fill(0)
        }
    }

    fun inspectAndVerifyBackup(
        inputStream: InputStream,
        ownerPin: String,
        recoveryKey: String,
        useDeviceCredential: Boolean = false,
        backupRecoveryCode: String? = null
    ): BackupPreviewResult {
        requireBackupRestoreInspectionPermission()
        cleanupStaleBackupTemps()
        DataInputStream(BufferedInputStream(inputStream, IO_BUFFER_SIZE)).use { dis ->
            val magic = ByteArray(MAGIC_HEADER.size)
            dis.readFully(magic)
            require(magic.contentEquals(MAGIC_HEADER)) {
                "الملف المختار ليس نسخة احتياطية صالحة لتطبيق دليل الأرقام"
            }
            val version = dis.readUnsignedByte()
            require(version in LEGACY_FORMAT_VERSION..FORMAT_VERSION) {
                "إصدار النسخة الاحتياطية غير مدعوم ($version)"
            }
            val salt = ByteArray(32)
            dis.readFully(salt)
            if (version == MULTI_ACCESS_FORMAT_VERSION || version == PORTABLE_FORMAT_VERSION) {
                val ownerWrappedMasterKey = readWrappedMasterKey(dis, "مفتاح المالك")
                val deviceWrappedMasterKey = readWrappedMasterKey(dis, "مفتاح الجهاز")
                val portableRecoveryWrappedMasterKey = if (version >= PORTABLE_FORMAT_VERSION) {
                    readWrappedMasterKey(dis, "مفتاح الاستعادة المحمول")
                } else null
                val payloadIv = ByteArray(GCM_IV_BYTES).also(dis::readFully)
                try {
                    val masterKey = try {
                        when {
                            !backupRecoveryCode.isNullOrBlank() -> {
                                if (version < PORTABLE_FORMAT_VERSION || portableRecoveryWrappedMasterKey == null) {
                                    throw SecurityException("هذه النسخة لا تحتوي على رمز استعادة محمول؛ يلزم استخدام الهاتف الذي أنشأها أو استعادة المالك.")
                                }
                                if (userAccounts != null && userAccounts.currentRole() != AppUserRole.STANDARD) {
                                    throw SecurityException("رمز الاستعادة المحمول مخصص لمسار استعادة المستخدم العادي.")
                                }
                                val portableWrappingKey = derivePortableRecoveryWrappingKey(backupRecoveryCode, salt)
                                try {
                                    SecurityManager.aesGcmDecrypt(portableWrappingKey, portableRecoveryWrappedMasterKey)
                                } finally {
                                    portableWrappingKey.fill(0)
                                }
                            }
                            useDeviceCredential -> {
                                if (userAccounts != null && userAccounts.currentRole() != AppUserRole.STANDARD) {
                                    throw SecurityException("تحقق من رمز حساب المستخدم العادي قبل استعادة النسخة.")
                                }
                                val localDeviceKey = deviceKeyProvider?.invoke()
                                    ?: throw SecurityException("لا يتوفر مفتاح التشفير المحلي لهذا الجهاز.")
                                try {
                                    SecurityManager.aesGcmDecrypt(localDeviceKey, deviceWrappedMasterKey)
                                } finally {
                                    localDeviceKey.fill(0)
                                }
                            }
                            else -> {
                                val ownerWrappingKey = deriveBackupOwnerWrappingKey(ownerPin, recoveryKey, salt)
                                try {
                                    SecurityManager.aesGcmDecrypt(ownerWrappingKey, ownerWrappedMasterKey)
                                } finally {
                                    ownerWrappingKey.fill(0)
                                }
                            }
                        }
                    } catch (error: Exception) {
                        if (error is SecurityException &&
                            (error.message?.contains("تحقق من رمز") == true ||
                             error.message?.contains("رمز الاستعادة المحمول") == true)) throw error
                        throw SecurityException(
                            when {
                                !backupRecoveryCode.isNullOrBlank() -> "رمز الاستعادة غير صحيح أو النسخة تالفة."
                                useDeviceCredential -> "تعذر فتح النسخة بمفتاح هذا الهاتف. إذا كانت النسخة من هاتف آخر، أدخل رمز الاستعادة المحمول من فهرس النسخ على الهاتف الأصلي؛ النسخ الأقدم قد لا تدعم الاستعادة بين الأجهزة."
                                else -> "فشل التحقق: رمز المالك أو مفتاح الاسترداد غير صحيح، أو النسخة تالفة."
                            }
                        )
                    }
                    val contentKeys = try {
                        require(masterKey.size == 32) { "مفتاح النسخة الاحتياطية غير صالح." }
                        deriveMultiAccessContentKeys(masterKey)
                    } finally {
                        masterKey.fill(0)
                    }
                    val (manifestKey, payloadKey) = contentKeys
                    try {
                        return inspectChunkedStreamingPayload(dis, manifestKey, payloadKey, payloadIv, version)
                    } finally {
                        manifestKey.fill(0)
                        payloadKey.fill(0)
                    }
                } finally {
                    ownerWrappedMasterKey.fill(0)
                    deviceWrappedMasterKey.fill(0)
                    portableRecoveryWrappedMasterKey?.fill(0)
                    payloadIv.fill(0)
                }
            }
            if (useDeviceCredential) {
                throw SecurityException("هذه نسخة احتياطية قديمة لا تحتوي على مفتاح الاستعادة المحلي. استخدم بيانات المالك أو اطلب نسخة أحدث من المالك.")
            }
            if (version == CHUNKED_FORMAT_VERSION) {
                val (manifestKey, payloadKey) = deriveBackupKeys(ownerPin, recoveryKey, salt)
                try {
                    return inspectChunkedStreamingPayload(dis, manifestKey, payloadKey)
                } finally {
                    manifestKey.fill(0)
                    payloadKey.fill(0)
                }
            }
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
            requireBackupRestorePermission(manifest.backupType)
            requireStandardUserBackupContentsPermission(manifest)

            return if (version == LEGACY_FORMAT_VERSION) {
                inspectLegacyPayload(dis, payloadKey, manifest)
            } else {
                inspectStreamingPayload(dis, payloadKey, manifest)
            }
        }
    }

    /**
     * V6 stores the manifest after a length-framed encrypted payload. Export can
     * therefore stream straight to the selected document without a second,
     * archive-sized temporary copy on the phone.
     */
    private fun inspectChunkedStreamingPayload(
        dis: DataInputStream,
        manifestKey: ByteArray,
        payloadKey: ByteArray,
        headerPayloadIv: ByteArray? = null,
        expectedFormatVersion: Int = CHUNKED_FORMAT_VERSION
    ): BackupPreviewResult {
        val payloadIv = headerPayloadIv ?: ByteArray(GCM_IV_BYTES).also(dis::readFully)
        val stagedFile = createTempBackupFile(".verified.enc")
        var stagedKey: ByteArray? = null
        try {
            val decryptedStage = decryptPayloadToEncryptedStage(
                input = ChunkedBackupInputStream(dis, IO_BUFFER_SIZE),
                payloadKey = payloadKey,
                payloadIv = payloadIv,
                destination = stagedFile,
                expectedHash = null
            )
            stagedKey = decryptedStage.first

            val encryptedManifestLength = dis.readInt()
            require(encryptedManifestLength in 16..MAX_MANIFEST_BYTES) {
                "بيان النسخة الاحتياطية غير صالح أو غير مكتمل"
            }
            val encryptedManifest = ByteArray(encryptedManifestLength)
            dis.readFully(encryptedManifest)
            require(dis.readInt() == MANIFEST_FOOTER_MAGIC) {
                "علامة نهاية النسخة الاحتياطية غير صحيحة؛ قد يكون الملف مبتوراً"
            }
            require(dis.read() == -1) { "توجد بيانات زائدة بعد نهاية النسخة الاحتياطية" }

            val manifest = try {
                val manifestJson = String(
                    SecurityManager.aesGcmDecrypt(manifestKey, encryptedManifest),
                    Charsets.UTF_8
                )
                json.decodeFromString<BackupManifest>(manifestJson)
            } catch (_: Exception) {
                throw SecurityException("فشل التحقق: رمز المالك أو مفتاح الاسترداد غير صحيح، أو بيان النسخة تالف")
            }
            require(manifest.formatVersion == expectedFormatVersion) {
                "إصدار بيان النسخة لا يطابق تنسيق الملف"
            }
            requireBackupRestorePermission(manifest.backupType)
            requireStandardUserBackupContentsPermission(manifest)
            require(decryptedStage.second.equals(manifest.payloadSha256Hex, ignoreCase = true)) {
                "فشل التحقق من بصمة SHA-256 لبيانات النسخة الاحتياطية"
            }

            val stagedExternalSources = validateStreamingPayload(stagedFile, stagedKey, manifest)
            return BackupPreviewResult(
                manifest = manifest,
                payload = BackupPayload(emptyList(), emptyList(), emptyList(), emptyList()),
                stagedPayloadFile = stagedFile.absolutePath,
                stagedPayloadKey = stagedKey,
                stagedExternalSqliteSources = stagedExternalSources
            )
        } catch (error: Throwable) {
            stagedKey?.fill(0)
            stagedFile.delete()
            throw error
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
            val decryptedStage = decryptPayloadToEncryptedStage(
                input = dis, payloadKey = payloadKey, payloadIv = payloadIv,
                destination = stagedFile, expectedHash = manifest.payloadSha256Hex
            )
            stagedKey = decryptedStage.first
            val stagedExternalSources = validateStreamingPayload(stagedFile, stagedKey, manifest)
            return BackupPreviewResult(
                manifest = manifest,
                payload = BackupPayload(emptyList(), emptyList(), emptyList(), emptyList()),
                stagedPayloadFile = stagedFile.absolutePath,
                stagedPayloadKey = stagedKey,
                stagedExternalSqliteSources = stagedExternalSources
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
        expectedHash: String?
    ): Pair<ByteArray, String> {
        val sourceCipher = streamingAesGcmCipher().apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(payloadKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, payloadIv))
        }
        val stageKey = ByteArray(32).also(rng::nextBytes)
        val stageIv = ByteArray(GCM_IV_BYTES).also(rng::nextBytes)
        val stageCipher = streamingAesGcmCipher().apply {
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
                val actualHash = digest.digest().toHex()
                if (expectedHash != null) {
                    require(actualHash.equals(expectedHash, ignoreCase = true)) {
                        "فشل التحقق من بصمة SHA-256 لبيانات النسخة"
                    }
                }
                stageOutput.close()
                return stageKey to actualHash
            }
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
        val cipher = streamingAesGcmCipher().apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(stageKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, stageIv))
        }
        val decrypted = CipherInputStream(fileInput, cipher)
        val gzip = GZIPInputStream(BufferedInputStream(decrypted, IO_BUFFER_SIZE), IO_BUFFER_SIZE)
        return BufferedReader(InputStreamReader(gzip, Charsets.UTF_8), IO_BUFFER_SIZE)
    }

    private fun validateStreamingPayload(
        file: File,
        stageKey: ByteArray,
        manifest: BackupManifest
    ): List<StagedExternalSqliteSource> {
        var sources = 0L
        var categories = 0L
        var entries = 0L
        var exceptions = 0L
        var compactPhones = 0L
        var compactNames = 0L
        var compactNameOnly = 0L
        var compactOrigins = 0L
        var compactPhoneOrigins = 0L
        var smsArchives = 0L
        var smsFiles = 0L
        var smsMessages = 0L
        var externalSourceCount = 0L
        var externalMappingCount = 0L
        var externalBytes = 0L
        val seenExternalMappingIds = HashSet<Long>()
        val stagedExternalSources = mutableListOf<StagedExternalSqliteSource>()
        val seenExternalIds = HashSet<Long>()
        var currentExternalMetadata: BackupExternalSqliteSourceDto? = null
        var currentExternalFile: File? = null
        var currentExternalOutput: FileOutputStream? = null
        var currentExternalDigest: MessageDigest? = null
        var currentExternalBytes = 0L
        var nextExternalChunkIndex = 0L

        fun finishExternalSource() {
            val metadata = currentExternalMetadata ?: return
            val output = currentExternalOutput
                ?: throw IllegalArgumentException("ملف SQLite داخل النسخة لا يحتوي على بيانات")
            val outputFile = currentExternalFile
                ?: throw IllegalArgumentException("ملف SQLite المرحلي غير محدد")
            output.fd.sync()
            output.close()
            currentExternalOutput = null
            require(currentExternalBytes == metadata.fileSizeBytes) {
                "حجم ملف SQLite المستعاد من النسخة لا يطابق البيان: ${metadata.displayName}"
            }
            val actualHash = currentExternalDigest?.digest()?.toHex().orEmpty()
            require(actualHash.equals(metadata.contentHash, ignoreCase = true)) {
                "فشلت بصمة SHA-256 لملف SQLite في النسخة: ${metadata.displayName}"
            }
            externalBytes = Math.addExact(externalBytes, currentExternalBytes)
            stagedExternalSources += StagedExternalSqliteSource(metadata, outputFile)
            currentExternalMetadata = null
            currentExternalFile = null
            currentExternalDigest = null
            currentExternalBytes = 0L
            nextExternalChunkIndex = 0L
        }

        try {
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
                        RECORD_EXTERNAL_SOURCE -> {
                            require(manifest.formatVersion >= EXTERNAL_SQLITE_FORMAT_VERSION) {
                                "إصدار النسخة لا يدعم مرفقات SQLite الخارجية"
                            }
                            finishExternalSource()
                            val metadata = json.decodeFromString<BackupExternalSqliteSourceDto>(recordJson)
                            require(metadata.fileSizeBytes >= MIN_EXTERNAL_SQLITE_FILE_BYTES) {
                                "حجم ملف SQLite الخارجي غير صالح في النسخة"
                            }
                            require(metadata.contentHash.matches(Regex("(?i)[0-9a-f]{64}"))) {
                                "بصمة ملف SQLite الخارجي غير صالحة"
                            }
                            require(metadata.displayName.isNotBlank() && seenExternalIds.add(metadata.id)) {
                                "بيانات مصدر SQLite الخارجي مكررة أو غير مكتملة"
                            }
                            val outputFile = createTempBackupFile(".external.db")
                            currentExternalOutput = FileOutputStream(outputFile)
                            currentExternalMetadata = metadata
                            currentExternalFile = outputFile
                            currentExternalDigest = MessageDigest.getInstance("SHA-256")
                            externalSourceCount++
                        }
                        RECORD_EXTERNAL_CHUNK -> {
                            require(manifest.formatVersion >= EXTERNAL_SQLITE_FORMAT_VERSION) {
                                "إصدار النسخة لا يدعم مرفقات SQLite الخارجية"
                            }
                            val metadata = currentExternalMetadata
                                ?: throw IllegalArgumentException("مقطع SQLite ظهر قبل بيانات مصدره")
                            val chunk = json.decodeFromString<BackupExternalSqliteChunkDto>(recordJson)
                            require(chunk.sourceId == metadata.id && chunk.chunkIndex == nextExternalChunkIndex) {
                                "ترتيب مقاطع ملف SQLite غير صالح"
                            }
                            val bytes = Base64.decode(chunk.dataBase64, Base64.NO_WRAP)
                            require(bytes.isNotEmpty() && bytes.size <= EXTERNAL_SQLITE_CHUNK_BYTES) {
                                "حجم مقطع SQLite غير صالح"
                            }
                            require(currentExternalBytes + bytes.size <= metadata.fileSizeBytes) {
                                "بيانات SQLite تتجاوز الحجم المعلن في النسخة"
                            }
                            currentExternalOutput?.write(bytes)
                                ?: throw IllegalArgumentException("تعذر إنشاء ملف SQLite المرحلي")
                            currentExternalDigest?.update(bytes)
                            currentExternalBytes += bytes.size
                            nextExternalChunkIndex++
                        }
                        else -> {
                            finishExternalSource()
                            when (line[0]) {
                                RECORD_EXTERNAL_MAPPING -> {
                                    require(manifest.formatVersion >= EXTERNAL_SQLITE_MAPPINGS_FORMAT_VERSION) {
                                        "إصدار النسخة لا يدعم إعدادات ربط قواعد SQLite الخارجية"
                                    }
                                    val mapping = json.decodeFromString<BackupExternalSqliteMappingDto>(recordJson)
                                    require(mapping.id > 0L && mapping.mappingKey.isNotBlank() &&
                                        mapping.namesTable.isNotBlank() && mapping.nameColumn.isNotBlank() &&
                                        seenExternalIds.contains(mapping.sourceId) && seenExternalMappingIds.add(mapping.id)) {
                                        "إعداد ربط SQLite مكرر أو غير مكتمل أو يشير إلى مصدر غير موجود"
                                    }
                                    externalMappingCount++
                                }
                                RECORD_SOURCE -> { json.decodeFromString<BackupSourceDto>(recordJson).let { }; sources++ }
                                RECORD_CATEGORY -> { json.decodeFromString<BackupCategoryDto>(recordJson).let { }; categories++ }
                                RECORD_ENTRY -> { json.decodeFromString<BackupEntryDto>(recordJson).let { }; entries++ }
                                RECORD_EXCEPTION -> { json.decodeFromString<BackupExceptionDto>(recordJson).let { }; exceptions++ }
                                RECORD_COMPACT_PHONE -> { json.decodeFromString<BackupCompactPhoneDto>(recordJson).let { }; compactPhones++ }
                                RECORD_COMPACT_NAME -> { json.decodeFromString<BackupCompactNameDto>(recordJson).let { }; compactNames++ }
                                RECORD_COMPACT_NAME_ONLY -> { json.decodeFromString<BackupCompactNameOnlyDto>(recordJson).let { }; compactNameOnly++ }
                                RECORD_COMPACT_ORIGIN -> { json.decodeFromString<BackupCompactOriginDto>(recordJson).let { }; compactOrigins++ }
                                RECORD_COMPACT_PHONE_ORIGIN -> { json.decodeFromString<BackupCompactPhoneOriginDto>(recordJson).let { }; compactPhoneOrigins++ }
                                RECORD_SMS_ARCHIVE -> { json.decodeFromString<BackupSmsArchiveDto>(recordJson).let { }; smsArchives++ }
                                RECORD_SMS_FILE -> { json.decodeFromString<BackupSmsArchiveFileDto>(recordJson).let { }; smsFiles++ }
                                RECORD_SMS_MESSAGE -> { json.decodeFromString<BackupSmsMessageDto>(recordJson).let { }; smsMessages++ }
                                else -> throw IllegalArgumentException("نوع سجل غير معروف في النسخة الاحتياطية")
                            }
                        }
                    }
                }
            }
            finishExternalSource()
            require(sources == manifest.sourcesCount) { "عدد المصادر لا يطابق بيان النسخة" }
            require(categories == manifest.categoriesCount) { "عدد التصنيفات لا يطابق بيان النسخة" }
            require(entries == manifest.entriesCount) { "عدد السجلات لا يطابق بيان النسخة" }
            require(exceptions == manifest.exceptionsCount) { "عدد الاستثناءات لا يطابق بيان النسخة" }
            require(compactPhones == manifest.compactPhonesCount) { "عدد أرقام الدليل لا يطابق بيان النسخة" }
            require(compactNames == manifest.compactNamesCount) { "عدد أسماء الدليل لا يطابق بيان النسخة" }
            require(compactNameOnly == manifest.compactNameOnlyCount) { "عدد الأسماء دون أرقام لا يطابق بيان النسخة" }
            require(compactOrigins == manifest.compactOriginsCount) { "عدد روابط مصادر الأسماء لا يطابق بيان النسخة" }
            require(compactPhoneOrigins == manifest.compactPhoneOriginsCount) { "عدد روابط مصادر الأرقام لا يطابق بيان النسخة" }
            require(smsArchives == manifest.smsArchivesCount) { "عدد أرشيفات الرسائل لا يطابق بيان النسخة" }
            require(smsFiles == manifest.smsArchiveFilesCount) { "عدد ملفات أرشيف الرسائل لا يطابق بيان النسخة" }
            require(smsMessages == manifest.smsMessagesCount) { "عدد رسائل الأرشيف لا يطابق بيان النسخة" }
            if (manifest.backupType == BACKUP_TYPE_SMS) {
                require(sources == 0L && categories == 0L && entries == 0L && exceptions == 0L &&
                    compactPhones == 0L && compactNames == 0L && compactNameOnly == 0L &&
                    compactOrigins == 0L && compactPhoneOrigins == 0L && externalSourceCount == 0L &&
                    externalMappingCount == 0L && externalBytes == 0L) { "نسخة الرسائل تحتوي على بيانات من نوع آخر" }
            } else {
                require(manifest.backupType == BACKUP_TYPE_DIRECTORY && smsArchives == 0L &&
                    smsFiles == 0L && smsMessages == 0L) { "نوع النسخة الاحتياطية غير متوافق مع محتواها" }
            }
            require(externalSourceCount == manifest.externalSqliteSourcesCount) {
                "عدد قواعد SQLite الخارجية لا يطابق بيان النسخة"
            }
            require(externalMappingCount == manifest.externalSqliteMappingsCount) {
                "عدد إعدادات ربط قواعد SQLite الخارجية لا يطابق بيان النسخة"
            }
            require(externalBytes == manifest.externalSqliteBytes) {
                "الحجم الإجمالي لقواعد SQLite الخارجية لا يطابق بيان النسخة"
            }
            return stagedExternalSources
        } catch (error: Throwable) {
            runCatching { currentExternalOutput?.close() }.fold(onSuccess = {}, onFailure = {})
            currentExternalFile?.delete()
            stagedExternalSources.forEach { it.file.delete() }
            throw error
        }
    }

    suspend fun restoreVerifiedBackup(preview: BackupPreviewResult) {
        requireBackupRestorePermission(preview.manifest.backupType)
        requireStandardUserBackupContentsPermission(preview.manifest)
        val stagedPath = preview.stagedPayloadFile
        if (stagedPath.isNullOrBlank()) restoreLegacyPayload(preview)
        else restoreStreamingPayload(preview, File(stagedPath))
    }

    private suspend fun restoreLegacyPayload(preview: BackupPreviewResult) {
        val payload = preview.payload
        database.withTransaction {
            requireBackupRestorePermission(preview.manifest.backupType)
            database.directoryDao().deleteAll()
            val compactDao = database.internalDirectoryDao()
            compactDao.deleteAllOrigins()
            compactDao.deleteAllPhoneOrigins()
            compactDao.deleteAllNameOnly()
            compactDao.deleteAllNames()
            compactDao.deleteAllPhones()
            database.importSourceDao().deleteAll()
            database.categoryDao().deleteAll()
            database.exceptionDao().deleteAll()

            val categoryIdMap = HashMap<Long, Long>()
            for (category in payload.categories) {
                requireBackupRestorePermission(preview.manifest.backupType)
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
                requireBackupRestorePermission(preview.manifest.backupType)
                sourceIdMap[source.id] = database.importSourceDao().insert(source.toEntity())
            }

            val restoredEntries = payload.entries.mapNotNull { entry ->
                val mappedSourceId = sourceIdMap[entry.sourceId] ?: return@mapNotNull null
                entry.toEntity(mappedSourceId, categoryIdMap[entry.categoryId])
            }
            restoredEntries.chunked(RESTORE_BATCH_SIZE).forEach { chunk ->
                requireBackupRestorePermission(preview.manifest.backupType)
                database.directoryDao().insertAll(chunk)
            }

            val restoredExceptions = payload.exceptions.map { it.toEntity() }
            if (restoredExceptions.isNotEmpty()) {
                requireBackupRestorePermission(preview.manifest.backupType)
                database.exceptionDao().insertAll(restoredExceptions)
            }
            requireBackupRestorePermission(preview.manifest.backupType)
        }
    }

    private suspend fun restoreStreamingSmsPayload(preview: BackupPreviewResult, file: File) {
        require(file.isFile) { "ملف استعادة أرشيف الرسائل غير موجود؛ أعد فحص النسخة" }
        val stageKey = preview.stagedPayloadKey
            ?: throw IllegalStateException("مفتاح ملف الاستعادة المؤقت غير متاح؛ أعد فحص النسخة")
        var archivesRestored = 0L
        var filesRestored = 0L
        var messagesRestored = 0L
        val dao = database.smsArchiveDao()
        database.withTransaction {
            requireBackupRestorePermission(BACKUP_TYPE_SMS)
            dao.deleteAllMessages()
            dao.deleteAllArchiveFiles()
            dao.deleteAllArchives()
            val archiveBatch = ArrayList<SmsArchiveEntity>(RESTORE_BATCH_SIZE)
            val fileBatch = ArrayList<SmsArchiveFileEntity>(RESTORE_BATCH_SIZE)
            val messageBatch = ArrayList<SmsMessageEntity>(RESTORE_BATCH_SIZE)
            openStagedPayloadReader(file, stageKey).use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    require(line.length <= MAX_BACKUP_RECORD_LINE_CHARS && line.length >= 3 && line[1] == '\t') {
                        "سطر غير صالح في نسخة أرشيف الرسائل"
                    }
                    val recordJson = line.substring(2)
                    when (line[0]) {
                        RECORD_SMS_ARCHIVE -> {
                            archiveBatch += json.decodeFromString<BackupSmsArchiveDto>(recordJson).toEntity()
                            if (archiveBatch.size >= RESTORE_BATCH_SIZE) {
                                dao.restoreArchives(archiveBatch.toList())
                                archivesRestored += archiveBatch.size
                                archiveBatch.clear()
                            }
                        }
                        RECORD_SMS_FILE -> {
                            // Flush the tail of archive metadata before inserting any child file rows.
                            // Without this, a 1..499-row remainder can still be pending while a full
                            // file batch reaches SQLite, violating sms_archive_files.archiveId.
                            if (archiveBatch.isNotEmpty()) {
                                dao.restoreArchives(archiveBatch.toList())
                                archivesRestored += archiveBatch.size
                                archiveBatch.clear()
                            }
                            fileBatch += json.decodeFromString<BackupSmsArchiveFileDto>(recordJson).toEntity()
                            if (fileBatch.size >= RESTORE_BATCH_SIZE) {
                                dao.restoreArchiveFiles(fileBatch.toList())
                                filesRestored += fileBatch.size
                                fileBatch.clear()
                            }
                        }
                        RECORD_SMS_MESSAGE -> {
                            // Flush any partial file batch before messages that reference those files.
                            if (fileBatch.isNotEmpty()) {
                                dao.restoreArchiveFiles(fileBatch.toList())
                                filesRestored += fileBatch.size
                                fileBatch.clear()
                            }
                            messageBatch += json.decodeFromString<BackupSmsMessageDto>(recordJson).toEntity()
                            if (messageBatch.size >= RESTORE_BATCH_SIZE) {
                                dao.restoreMessages(messageBatch.toList())
                                messagesRestored += messageBatch.size
                                messageBatch.clear()
                            }
                        }
                        else -> throw IllegalArgumentException("ملف النسخة ليس نسخة مستقلة لأرشيف الرسائل")
                    }
                }
            }
            if (archiveBatch.isNotEmpty()) {
                dao.restoreArchives(archiveBatch)
                archivesRestored += archiveBatch.size
            }
            if (fileBatch.isNotEmpty()) {
                dao.restoreArchiveFiles(fileBatch)
                filesRestored += fileBatch.size
            }
            if (messageBatch.isNotEmpty()) {
                dao.restoreMessages(messageBatch)
                messagesRestored += messageBatch.size
            }
            require(archivesRestored == preview.manifest.smsArchivesCount) { "عدد أرشيفات الرسائل المستعادة غير مكتمل" }
            require(filesRestored == preview.manifest.smsArchiveFilesCount) { "عدد ملفات الرسائل المستعادة غير مكتمل" }
            require(messagesRestored == preview.manifest.smsMessagesCount) { "عدد الرسائل المستعادة غير مكتمل" }
            // Old backups can contain classified month archives without an explicit year marker.
            // Add only missing year containers after exact record-count verification; never rewrite IDs.
            dao.ensureYearContainersForClassifiedArchives()
            // Archive overview queries no longer observe child message/file tables during imports.
            // Invalidate exactly once after the complete backup restore, without rewriting timestamps.
            dao.invalidateArchiveOverview()
            requireBackupRestorePermission(BACKUP_TYPE_SMS)
        }
        disposePreview(preview)
    }

    private suspend fun restoreStreamingPayload(preview: BackupPreviewResult, file: File) {
        if (preview.manifest.backupType == BACKUP_TYPE_SMS) {
            restoreStreamingSmsPayload(preview, file)
            return
        }
        require(file.isFile) { "ملف الاستعادة المرحلي غير موجود؛ أعد فحص النسخة الاحتياطية" }
        val stageKey = preview.stagedPayloadKey
            ?: throw IllegalStateException("مفتاح ملف الاستعادة المؤقت غير متاح؛ أعد فحص النسخة الاحتياطية")
        var entriesRestored = 0L
        var sourcesRestored = 0L
        var categoriesRestored = 0L
        var exceptionsRestored = 0L
        var compactPhonesRestored = 0L
        var compactNamesRestored = 0L
        var compactNameOnlyRestored = 0L
        var compactOriginsRestored = 0L
        var compactPhoneOriginsRestored = 0L
        var externalMappingsRestored = 0L
        val restoreExternalSources = preview.manifest.formatVersion >= EXTERNAL_SQLITE_FORMAT_VERSION &&
            preview.manifest.externalSqliteSourcesCount > 0L
        val externalSourceIdMap = HashMap<Long, Long>()
        var previousExternalSources: List<ExternalSqliteSourceEntity> = emptyList()
        val installedExternalFiles = mutableListOf<Pair<File, File>>()
        try {
            database.withTransaction {
            requireBackupRestorePermission(preview.manifest.backupType)
            database.directoryDao().deleteAll()
            val compactDao = database.internalDirectoryDao()
            // Remove compact child/link rows before their referenced sources and phone rows.
            // Restore uses ABORT inserts and preserves ids, so leaving prior rows here
            // would make restoring over an existing database fail or retain stale data.
            compactDao.deleteAllPhoneOrigins()
            compactDao.deleteAllOrigins()
            compactDao.deleteAllNameOnly()
            compactDao.deleteAllNames()
            compactDao.deleteAllPhones()
            database.importSourceDao().deleteAll()
            database.categoryDao().deleteAll()
            database.exceptionDao().deleteAll()
            if (restoreExternalSources) {
                val externalDao = database.externalSqliteSourceDao()
                val currentlyLinked = externalDao.getAll()
                val stagedMetadata = preview.stagedExternalSqliteSources.map { it.metadata }
                val matchedIds = linkedSetOf<Long>()
                stagedMetadata.forEach { staged ->
                    val sameHash = currentlyLinked.filter { it.contentHash.equals(staged.contentHash, ignoreCase = true) }
                    when {
                        sameHash.size == 1 -> matchedIds += sameHash.single().id
                        sameHash.isEmpty() -> {
                            val sameName = currentlyLinked.filter { it.displayName.equals(staged.displayName, ignoreCase = true) }
                            if (sameName.size == 1) matchedIds += sameName.single().id
                        }
                    }
                }
                previousExternalSources = currentlyLinked.filter { it.id in matchedIds }
                previousExternalSources.forEach { source ->
                    database.externalSqliteMappingDao().deleteForSource(source.id)
                    externalDao.deleteById(source.id)
                }
                val externalDirectory = File(filesDir, EXTERNAL_SQLITE_DIRECTORY)
                check(externalDirectory.exists() || externalDirectory.mkdirs()) {
                    "تعذر إنشاء مجلد قواعد SQLite المستعادة"
                }
                preview.stagedExternalSqliteSources.forEach { staged ->
                    requireBackupRestorePermission(preview.manifest.backupType)
                    check(staged.file.isFile && staged.file.length() == staged.metadata.fileSizeBytes) {
                        "ملف SQLite المرحلي غير مكتمل: ${staged.metadata.displayName}"
                    }
                    val destination = File(externalDirectory, "${UUID.randomUUID()}.db")
                    check(staged.file.renameTo(destination)) {
                        "تعذر تثبيت ملف SQLite المستعاد: ${staged.metadata.displayName}"
                    }
                    installedExternalFiles += destination to staged.file
                    val insertedId = externalDao.insert(staged.metadata.toEntity(destination.absolutePath))
                    check(insertedId >= 0L) {
                        "تعذر تسجيل قاعدة SQLite المستعادة: ${staged.metadata.displayName}"
                    }
                    externalSourceIdMap[staged.metadata.id] = insertedId
                }
            }
            val sourceIdMap = HashMap<Long, Long>()
            val categoryIdMap = HashMap<Long, Long>()
            val compactPhoneBatch = ArrayList<InternalDirectoryPhoneEntity>(RESTORE_BATCH_SIZE)
            val compactNameBatch = ArrayList<InternalDirectoryNameEntity>(RESTORE_BATCH_SIZE)
            val compactNameOnlyBatch = ArrayList<InternalDirectoryNameOnlyEntity>(RESTORE_BATCH_SIZE)
            val compactOriginBatch = ArrayList<InternalDirectoryOriginEntity>(RESTORE_BATCH_SIZE)
            val compactPhoneOriginBatch = ArrayList<InternalDirectoryPhoneOriginEntity>(RESTORE_BATCH_SIZE)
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
                                requireBackupRestorePermission(preview.manifest.backupType)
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
                                requireBackupRestorePermission(preview.manifest.backupType)
                                currentCoroutineContext().ensureActive()
                                database.exceptionDao().insertAll(exceptionBatch.toList())
                                exceptionsRestored += exceptionBatch.size
                                exceptionBatch.clear()
                            }
                        }
                        RECORD_COMPACT_PHONE -> {
                            compactPhoneBatch += json.decodeFromString<BackupCompactPhoneDto>(recordJson).toEntity()
                            if (compactPhoneBatch.size >= RESTORE_BATCH_SIZE) {
                                compactDao.restorePhones(compactPhoneBatch.toList())
                                compactPhonesRestored += compactPhoneBatch.size
                                compactPhoneBatch.clear()
                            }
                        }
                        RECORD_COMPACT_NAME -> {
                            // Phone rows are emitted before names, but the final phone batch may
                            // contain fewer than RESTORE_BATCH_SIZE rows. Publish that tail before
                            // inserting names that reference its phoneKey (SQLite FK error 787).
                            if (compactPhoneBatch.isNotEmpty()) {
                                compactDao.restorePhones(compactPhoneBatch)
                                compactPhonesRestored += compactPhoneBatch.size
                                compactPhoneBatch.clear()
                            }
                            compactNameBatch += json.decodeFromString<BackupCompactNameDto>(recordJson).toEntity()
                            if (compactNameBatch.size >= RESTORE_BATCH_SIZE) {
                                compactDao.restoreNames(compactNameBatch.toList())
                                compactNamesRestored += compactNameBatch.size
                                compactNameBatch.clear()
                            }
                        }
                        RECORD_COMPACT_NAME_ONLY -> {
                            // Flush the final name batch before later origin rows reference nameId.
                            if (compactNameBatch.isNotEmpty()) {
                                compactDao.restoreNames(compactNameBatch)
                                compactNamesRestored += compactNameBatch.size
                                compactNameBatch.clear()
                            }
                            val item = json.decodeFromString<BackupCompactNameOnlyDto>(recordJson)
                            val sourceId = sourceIdMap[item.sourceId]
                                ?: throw IllegalArgumentException("اسم دون رقم مرتبط بمصدر غير موجود")
                            compactNameOnlyBatch += item.toEntity(sourceId)
                            if (compactNameOnlyBatch.size >= RESTORE_BATCH_SIZE) {
                                compactDao.restoreNameOnly(compactNameOnlyBatch.toList())
                                compactNameOnlyRestored += compactNameOnlyBatch.size
                                compactNameOnlyBatch.clear()
                            }
                        }
                        RECORD_COMPACT_ORIGIN -> {
                            // The origin table has an FK to internal_directory_names.
                            if (compactNameBatch.isNotEmpty()) {
                                compactDao.restoreNames(compactNameBatch)
                                compactNamesRestored += compactNameBatch.size
                                compactNameBatch.clear()
                            }
                            val item = json.decodeFromString<BackupCompactOriginDto>(recordJson)
                            val sourceId = sourceIdMap[item.sourceId]
                                ?: throw IllegalArgumentException("رابط اسم مرتبط بمصدر غير موجود")
                            compactOriginBatch += InternalDirectoryOriginEntity(sourceId, item.nameId)
                            if (compactOriginBatch.size >= RESTORE_BATCH_SIZE) {
                                compactDao.restoreOrigins(compactOriginBatch.toList())
                                compactOriginsRestored += compactOriginBatch.size
                                compactOriginBatch.clear()
                            }
                        }
                        RECORD_COMPACT_PHONE_ORIGIN -> {
                            // Phone-origin rows reference internal_directory_phones.
                            if (compactPhoneBatch.isNotEmpty()) {
                                compactDao.restorePhones(compactPhoneBatch)
                                compactPhonesRestored += compactPhoneBatch.size
                                compactPhoneBatch.clear()
                            }
                            val item = json.decodeFromString<BackupCompactPhoneOriginDto>(recordJson)
                            val sourceId = sourceIdMap[item.sourceId]
                                ?: throw IllegalArgumentException("رابط رقم مرتبط بمصدر غير موجود")
                            compactPhoneOriginBatch += InternalDirectoryPhoneOriginEntity(sourceId, item.phoneKey, item.rawPhone)
                            if (compactPhoneOriginBatch.size >= RESTORE_BATCH_SIZE) {
                                compactDao.restorePhoneOrigins(compactPhoneOriginBatch.toList())
                                compactPhoneOriginsRestored += compactPhoneOriginBatch.size
                                compactPhoneOriginBatch.clear()
                            }
                        }
                        RECORD_EXTERNAL_SOURCE, RECORD_EXTERNAL_CHUNK -> Unit
                        RECORD_EXTERNAL_MAPPING -> {
                            require(restoreExternalSources) {
                                "تحتوي النسخة على إعدادات ربط SQLite دون مرفقات قواعدها"
                            }
                            val item = json.decodeFromString<BackupExternalSqliteMappingDto>(recordJson)
                            val mappedSourceId = externalSourceIdMap[item.sourceId]
                                ?: throw IllegalArgumentException("إعداد ربط يشير إلى قاعدة SQLite غير مستعادة")
                            database.externalSqliteMappingDao().put(item.toEntity(mappedSourceId))
                            externalMappingsRestored++
                        }
                        else -> throw IllegalArgumentException("نوع سجل غير معروف أثناء الاستعادة")
                    }
                }
            }
            if (compactPhoneBatch.isNotEmpty()) {
                compactDao.restorePhones(compactPhoneBatch)
                compactPhonesRestored += compactPhoneBatch.size
            }
            if (compactNameBatch.isNotEmpty()) {
                compactDao.restoreNames(compactNameBatch)
                compactNamesRestored += compactNameBatch.size
            }
            if (compactNameOnlyBatch.isNotEmpty()) {
                compactDao.restoreNameOnly(compactNameOnlyBatch)
                compactNameOnlyRestored += compactNameOnlyBatch.size
            }
            if (compactOriginBatch.isNotEmpty()) {
                compactDao.restoreOrigins(compactOriginBatch)
                compactOriginsRestored += compactOriginBatch.size
            }
            if (compactPhoneOriginBatch.isNotEmpty()) {
                compactDao.restorePhoneOrigins(compactPhoneOriginBatch)
                compactPhoneOriginsRestored += compactPhoneOriginBatch.size
            }
            if (entryBatch.isNotEmpty()) {
                requireBackupRestorePermission(preview.manifest.backupType)
                database.directoryDao().insertAll(entryBatch)
                entriesRestored += entryBatch.size
            }
            if (exceptionBatch.isNotEmpty()) {
                requireBackupRestorePermission(preview.manifest.backupType)
                database.exceptionDao().insertAll(exceptionBatch)
                exceptionsRestored += exceptionBatch.size
            }
            require(sourcesRestored == preview.manifest.sourcesCount) { "عدد المصادر المستعادة غير مكتمل" }
            require(categoriesRestored == preview.manifest.categoriesCount) { "عدد التصنيفات المستعادة غير مكتمل" }
            require(entriesRestored == preview.manifest.entriesCount) { "عدد السجلات المستعادة غير مكتمل" }
            require(exceptionsRestored == preview.manifest.exceptionsCount) { "عدد الاستثناءات المستعادة غير مكتمل" }
            require(compactPhonesRestored == preview.manifest.compactPhonesCount) { "لم تستعد جميع أرقام الدليل" }
            require(compactNamesRestored == preview.manifest.compactNamesCount) { "لم تستعد جميع أسماء الدليل" }
            require(compactNameOnlyRestored == preview.manifest.compactNameOnlyCount) { "لم تستعد جميع الأسماء دون أرقام" }
            require(compactOriginsRestored == preview.manifest.compactOriginsCount) { "لم تستعد جميع روابط مصادر الأسماء" }
            require(compactPhoneOriginsRestored == preview.manifest.compactPhoneOriginsCount) { "لم تستعد جميع روابط مصادر الأرقام" }
            require(externalMappingsRestored == preview.manifest.externalSqliteMappingsCount) {
                "لم تستعد جميع إعدادات ربط قواعد SQLite الخارجية"
            }
            requireBackupRestorePermission(preview.manifest.backupType)
            }
        } catch (error: Throwable) {
            // A failed database transaction must leave the verified preview usable
            // for a retry. Move each attached DB back to its private staging path.
            installedExternalFiles.forEach { (installed, stagedFile) ->
                runCatching {
                    if (installed.isFile && !installed.renameTo(stagedFile)) {
                        installed.copyTo(stagedFile, overwrite = true)
                        installed.delete()
                    }
                }.fold(onSuccess = {}, onFailure = {})
                deleteExternalSqliteArtifacts(installed.absolutePath)
            }
            throw error
        }
        if (restoreExternalSources) {
            previousExternalSources.forEach { deleteExternalSqliteArtifacts(it.filePath) }
        }
        disposePreview(preview)
    }

    fun disposePreview(preview: BackupPreviewResult?) {
        preview?.stagedPayloadFile?.let { path -> runCatching { File(path).delete() }.fold(onSuccess = {}, onFailure = {}) }
        preview?.stagedPayloadKey?.fill(0)
        preview?.stagedExternalSqliteSources?.forEach { staged ->
            runCatching { staged.file.delete() }.fold(onSuccess = {}, onFailure = {})
        }
    }

    private fun backupExportBatchSize(): Int {
        val heapLimitBytes = Runtime.getRuntime().maxMemory()
        return when {
            heapLimitBytes <= 256L * 1024L * 1024L -> 128
            heapLimitBytes <= 512L * 1024L * 1024L -> 256
            else -> 512
        }
    }

    private fun cleanupStaleBackupTemps(removeAbandonedExportPayloads: Boolean = false) {
        val now = System.currentTimeMillis()
        tempDirectory().listFiles { file -> file.isFile && file.name.startsWith(TEMP_PREFIX) }
            ?.forEach { file ->
                val isExportPayload = file.name.endsWith(".payload.enc") ||
                    file.name.endsWith(".sms.payload.enc")
                val abandonedExport = removeAbandonedExportPayloads && isExportPayload
                val expiredTemporary = now - file.lastModified() > STALE_TEMP_MAX_AGE_MS
                if (abandonedExport || expiredTemporary) file.delete()
            }
    }

    private fun createTempBackupFile(suffix: String): File {
        val root = tempDirectory()
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء مساحة مؤقتة آمنة للأرشفة" }
        check(root.canWrite()) { "لا توجد صلاحية كتابة في مساحة النسخ الاحتياطي الداخلية." }
        check(StorageSpace.availableBytes(appContext, root) >= MIN_BACKUP_WORKING_SPACE_BYTES) {
            "مساحة التخزين المتاحة غير كافية لبدء النسخ الاحتياطي. حرر مساحة لا تقل عن 16 ميغابايت ثم أعد المحاولة."
        }
        return try {
            File.createTempFile(TEMP_PREFIX, suffix, root)
        } catch (error: IOException) {
            throw IOException("تعذر إنشاء ملف النسخ الاحتياطي المؤقت داخل مساحة التطبيق: ${error.message}", error)
        }
    }

    private fun tempDirectory(): File {
        val path = database.openHelper.writableDatabase.path
        return path?.let(::File)?.parentFile?.takeIf { it.isDirectory }
            ?: File(System.getProperty("java.io.tmpdir") ?: ".").absoluteFile
    }

    private fun deriveBackupOwnerWrappingKey(
        ownerPin: String,
        recoveryKey: String,
        salt: ByteArray
    ): ByteArray {
        require(ownerPin.length >= SecurityManager.MIN_PIN_LENGTH && ownerPin.all(Char::isDigit)) {
            "رمز المالك غير صالح."
        }
        val normalizedRecoveryKey = SecurityManager.normalizeRecoveryKey(recoveryKey)
        val combinedSecret = "${ownerPin.trim()}:$normalizedRecoveryKey".toCharArray()
        return SecurityManager.deriveKey(combinedSecret, salt, iterations = 120_000)
    }

    private fun createMultiAccessKeyMaterial(
        ownerPin: String,
        recoveryKey: String,
        backupRecoveryCode: String,
        salt: ByteArray
    ): MultiAccessKeyMaterial {
        val masterKey = ByteArray(32).also(rng::nextBytes)
        val ownerWrappingKey = deriveBackupOwnerWrappingKey(ownerPin, recoveryKey, salt)
        var deviceKey: ByteArray? = null
        var portableRecoveryWrappingKey: ByteArray? = null
        return try {
            deviceKey = deviceKeyProvider?.invoke()
                ?: throw IllegalStateException("مفتاح التشفير المحلي غير متاح لإنشاء النسخة متعددة الصلاحيات.")
            if (backupRecoveryCode.isNotBlank()) {
                portableRecoveryWrappingKey = derivePortableRecoveryWrappingKey(backupRecoveryCode, salt)
            }
            val (manifestKey, payloadKey) = deriveMultiAccessContentKeys(masterKey)
            MultiAccessKeyMaterial(
                manifestKey = manifestKey,
                payloadKey = payloadKey,
                ownerWrappedMasterKey = SecurityManager.aesGcmEncrypt(ownerWrappingKey, masterKey),
                deviceWrappedMasterKey = SecurityManager.aesGcmEncrypt(deviceKey, masterKey),
                portableRecoveryWrappedMasterKey = portableRecoveryWrappingKey?.let {
                    SecurityManager.aesGcmEncrypt(it, masterKey)
                }
            )
        } finally {
            masterKey.fill(0)
            ownerWrappingKey.fill(0)
            deviceKey?.fill(0)
            portableRecoveryWrappingKey?.fill(0)
        }
    }

    private fun derivePortableRecoveryWrappingKey(code: String, salt: ByteArray): ByteArray {
        val normalized = code.trim().uppercase()
        require(normalized.matches(Regex("[0-9A-F]{64}"))) {
            "رمز الاستعادة يجب أن يتكون من 64 خانة سداسية عشرية."
        }
        val secretChars = normalized.toCharArray()
        return try {
            SecurityManager.deriveKey(secretChars, salt, iterations = PORTABLE_RECOVERY_KDF_ITERATIONS)
        } finally {
            secretChars.fill(Char.MIN_VALUE)
        }
    }

    private fun deriveMultiAccessContentKeys(masterKey: ByteArray): Pair<ByteArray, ByteArray> {
        require(masterKey.size == 32) { "مفتاح النسخة الاحتياطية غير صالح." }
        return SecurityManager.sha256(masterKey + "DALEEL_MANIFEST_KEY".toByteArray()) to
            SecurityManager.sha256(masterKey + "DALEEL_PAYLOAD_KEY".toByteArray())
    }

    private fun readWrappedMasterKey(dis: DataInputStream, label: String): ByteArray {
        val length = dis.readInt()
        require(length in 28..MAX_WRAPPED_KEY_BYTES) { "حقل $label غير صالح أو مبتور." }
        return ByteArray(length).also(dis::readFully)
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

    /**
     * Writes the V6 envelope header and streams authenticated ciphertext directly
     * to the destination. Closing the writer finalizes AES-GCM and ends payload
     * framing; the enclosing document stream remains open for the manifest footer.
     */
    private fun openChunkedPayloadWriter(
        outputStream: OutputStream,
        salt: ByteArray,
        payloadIv: ByteArray,
        payloadKey: ByteArray,
        digest: MessageDigest
    ): Pair<DataOutputStream, BufferedWriter> {
        val dataOutput = DataOutputStream(outputStream)
        dataOutput.write(MAGIC_HEADER)
        dataOutput.writeByte(CHUNKED_FORMAT_VERSION)
        dataOutput.write(salt)
        dataOutput.write(payloadIv)

        val chunkedOutput = ChunkedBackupOutputStream(dataOutput, IO_BUFFER_SIZE)
        val cipher = streamingAesGcmCipher().apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(payloadKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, payloadIv)
            )
        }
        val cipherOutput = CipherOutputStream(chunkedOutput, cipher)
        val digestOutput = DigestOutputStream(cipherOutput, digest)
        val gzipOutput = GZIPOutputStream(digestOutput, IO_BUFFER_SIZE)
        return dataOutput to BufferedWriter(
            OutputStreamWriter(gzipOutput, Charsets.UTF_8),
            IO_BUFFER_SIZE
        )
    }

    /**
     * V7 wraps a random data key for owner recovery and same-installation standard-user
     * restore. V8 adds a third wrapper derived from an independent portable recovery
     * code, allowing standard-user restore on a different handset. The payload remains
     * one bounded-memory authenticated stream in both versions.
     */
    private fun openMultiAccessChunkedPayloadWriter(
        outputStream: OutputStream,
        salt: ByteArray,
        payloadIv: ByteArray,
        payloadKey: ByteArray,
        digest: MessageDigest,
        ownerWrappedMasterKey: ByteArray,
        deviceWrappedMasterKey: ByteArray,
        portableRecoveryWrappedMasterKey: ByteArray? = null
    ): Pair<DataOutputStream, BufferedWriter> {
        val dataOutput = DataOutputStream(outputStream)
        dataOutput.write(MAGIC_HEADER)
        dataOutput.writeByte(if (portableRecoveryWrappedMasterKey == null) MULTI_ACCESS_FORMAT_VERSION else PORTABLE_FORMAT_VERSION)
        dataOutput.write(salt)
        writeWrappedMasterKey(dataOutput, ownerWrappedMasterKey)
        writeWrappedMasterKey(dataOutput, deviceWrappedMasterKey)
        portableRecoveryWrappedMasterKey?.let { writeWrappedMasterKey(dataOutput, it) }
        dataOutput.write(payloadIv)

        val chunkedOutput = ChunkedBackupOutputStream(dataOutput, IO_BUFFER_SIZE)
        val cipher = streamingAesGcmCipher().apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(payloadKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, payloadIv)
            )
        }
        val cipherOutput = CipherOutputStream(chunkedOutput, cipher)
        val digestOutput = DigestOutputStream(cipherOutput, digest)
        val gzipOutput = GZIPOutputStream(digestOutput, IO_BUFFER_SIZE)
        return dataOutput to BufferedWriter(
            OutputStreamWriter(gzipOutput, Charsets.UTF_8),
            IO_BUFFER_SIZE
        )
    }

    private fun writeWrappedMasterKey(output: DataOutputStream, wrapped: ByteArray) {
        require(wrapped.size in 28..MAX_WRAPPED_KEY_BYTES) { "مفتاح النسخة الملفوف غير صالح." }
        output.writeInt(wrapped.size)
        output.write(wrapped)
    }

    private fun writeManifestFooter(
        dataOutput: DataOutputStream,
        manifestKey: ByteArray,
        manifest: BackupManifest
    ) {
        val encryptedManifest = SecurityManager.aesGcmEncrypt(
            manifestKey,
            json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
        )
        require(encryptedManifest.size in 16..MAX_MANIFEST_BYTES) {
            "بيان النسخة الاحتياطية تجاوز الحجم المسموح"
        }
        dataOutput.writeInt(encryptedManifest.size)
        dataOutput.write(encryptedManifest)
        dataOutput.writeInt(MANIFEST_FOOTER_MAGIC)
        dataOutput.flush()
    }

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

    private fun ExternalSqliteMappingEntity.toBackupDto() = BackupExternalSqliteMappingDto(
        id, sourceId, mappingKey, joinMode, namesTable, nameColumn, namesJoinKeyColumn,
        phonesTable, phoneColumnsJson, phonesJoinKeyColumn, bridgeTable,
        bridgeToNamesColumn, bridgeToPhonesColumn, enabled, createdAt
    )

    private fun BackupExternalSqliteMappingDto.toEntity(mappedSourceId: Long) = ExternalSqliteMappingEntity(
        id = id,
        sourceId = mappedSourceId,
        mappingKey = mappingKey,
        joinMode = joinMode,
        namesTable = namesTable,
        nameColumn = nameColumn,
        namesJoinKeyColumn = namesJoinKeyColumn,
        phonesTable = phonesTable,
        phoneColumnsJson = phoneColumnsJson,
        phonesJoinKeyColumn = phonesJoinKeyColumn,
        bridgeTable = bridgeTable,
        bridgeToNamesColumn = bridgeToNamesColumn,
        bridgeToPhonesColumn = bridgeToPhonesColumn,
        enabled = enabled,
        createdAt = createdAt
    )

    private fun ExternalSqliteSourceEntity.toBackupDto() = BackupExternalSqliteSourceDto(
        id = id,
        displayName = displayName,
        contentHash = contentHash,
        fileSizeBytes = fileSizeBytes,
        tableName = tableName,
        nameColumn = nameColumn,
        phoneColumn = phoneColumn,
        phoneColumnsJson = phoneColumnsJson,
        encrypted = encrypted,
        enabled = enabled,
        indexingState = indexingState,
        nameIndexState = nameIndexState,
        nameLastIndexedRowId = nameLastIndexedRowId,
        nameLastIndexedKey = nameLastIndexedKey,
        nameIndexingProgressDone = nameIndexingProgressDone,
        nameIndexingProgressTotal = nameIndexingProgressTotal,
        nameIndexError = nameIndexError,
        lastIndexedRowId = lastIndexedRowId,
        lastIndexedKey = lastIndexedKey,
        indexingProgressDone = indexingProgressDone,
        indexingProgressTotal = indexingProgressTotal,
        sourceRowCount = sourceRowCount,
        nonEmptyNameCount = nonEmptyNameCount,
        nonEmptyPhoneCount = nonEmptyPhoneCount,
        statisticsState = statisticsState,
        statisticsUpdatedAt = statisticsUpdatedAt,
        lastError = lastError,
        createdAt = createdAt,
        lastVerifiedAt = lastVerifiedAt
    )

    private fun BackupExternalSqliteSourceDto.toEntity(filePath: String) = ExternalSqliteSourceEntity(
        id = id,
        displayName = displayName,
        filePath = filePath,
        contentHash = contentHash,
        fileSizeBytes = fileSizeBytes,
        tableName = tableName,
        nameColumn = nameColumn,
        phoneColumn = phoneColumn,
        phoneColumnsJson = phoneColumnsJson,
        encrypted = encrypted,
        enabled = enabled,
        indexingState = indexingState,
        nameIndexState = nameIndexState,
        nameLastIndexedRowId = nameLastIndexedRowId,
        nameLastIndexedKey = nameLastIndexedKey,
        nameIndexingProgressDone = nameIndexingProgressDone,
        nameIndexingProgressTotal = nameIndexingProgressTotal,
        nameIndexError = nameIndexError,
        lastIndexedRowId = lastIndexedRowId,
        lastIndexedKey = lastIndexedKey,
        indexingProgressDone = indexingProgressDone,
        indexingProgressTotal = indexingProgressTotal,
        sourceRowCount = sourceRowCount,
        nonEmptyNameCount = nonEmptyNameCount,
        nonEmptyPhoneCount = nonEmptyPhoneCount,
        statisticsState = statisticsState,
        statisticsUpdatedAt = statisticsUpdatedAt,
        lastError = lastError,
        createdAt = createdAt,
        lastVerifiedAt = lastVerifiedAt
    )

    private fun resolveExternalSqliteSourceFile(source: ExternalSqliteSourceEntity): File {
        val sourceRoot = File(filesDir, EXTERNAL_SQLITE_DIRECTORY).canonicalFile
        val sourceFile = File(source.filePath).canonicalFile
        require(sourceFile.parentFile == sourceRoot && sourceFile.isFile) {
            "ملف قاعدة SQLite الخارجية غير موجود داخل مساحة المصادر"
        }
        require(sourceFile.length() == source.fileSizeBytes) {
            "حجم ملف قاعدة SQLite الخارجية تغير منذ استيراده"
        }
        return sourceFile
    }

    private fun deleteExternalSqliteArtifacts(path: String) {
        runCatching {
            val root = File(filesDir, EXTERNAL_SQLITE_DIRECTORY).canonicalFile
            val file = File(path).canonicalFile
            if (file.parentFile == root) {
                listOf(
                    File(file.parentFile, file.name + "-wal"),
                    File(file.parentFile, file.name + "-shm"),
                    File(file.parentFile, file.name + "-journal"),
                    file
                ).forEach { it.delete() }
            }
        }.fold(onSuccess = {}, onFailure = {})
    }

    private fun SmsArchiveEntity.toBackupDto() = BackupSmsArchiveDto(
        id = id, name = name, folderUri = folderUri, ownerName = ownerName, ownerPhone = ownerPhone,
        createdAt = createdAt, updatedAt = updatedAt, collectionName = collectionName,
        collectionId = collectionId, ownerPhoneAliases = ownerPhoneAliases,
        isPeriodContainer = isPeriodContainer, archiveYear = archiveYear,
        archiveMonth = archiveMonth, archiveNote = archiveNote
    )
    private fun SmsArchiveFileEntity.toBackupDto() = BackupSmsArchiveFileDto(
        id, archiveId, fileName, contentHash, importedAt, totalRows, importedRows,
        excludedRows, invalidRows, reviewRows, status
    )
    private fun SmsMessageEntity.toBackupDto() = BackupSmsMessageDto(
        id, archiveId, sourceFileId, sheetName, rowNumber, senderRaw, receiverRaw,
        senderNormalized, receiverNormalized, body, timestampMs, importDecision,
        decisionReason, importedAt, peerNameRaw, messageIdRaw, serviceCenterRaw,
        senderNameRaw, receiverNameRaw
    )
    private fun BackupSmsArchiveDto.toEntity() = SmsArchiveEntity(
        id = id, name = name, folderUri = folderUri, ownerName = ownerName, ownerPhone = ownerPhone,
        createdAt = createdAt, updatedAt = updatedAt, collectionName = collectionName,
        collectionId = collectionId, ownerPhoneAliases = ownerPhoneAliases,
        isPeriodContainer = isPeriodContainer, archiveYear = archiveYear,
        archiveMonth = archiveMonth, archiveNote = archiveNote
    )
    private fun BackupSmsArchiveFileDto.toEntity() = SmsArchiveFileEntity(
        id, archiveId, fileName, contentHash, importedAt, totalRows, importedRows,
        excludedRows, invalidRows, reviewRows, status
    )
    private fun BackupSmsMessageDto.toEntity() = SmsMessageEntity(
        id, archiveId, sourceFileId, sheetName, rowNumber, senderRaw, receiverRaw,
        senderNormalized, receiverNormalized, body, timestampMs, importDecision,
        decisionReason, importedAt, peerNameRaw, messageIdRaw, serviceCenterRaw,
        senderNameRaw, receiverNameRaw
    )

    private fun InternalDirectoryPhoneEntity.toBackupDto() = BackupCompactPhoneDto(
        phoneKey, rawPhone, nationalDigits, countryCode, isValid, createdAt
    )
    private fun InternalDirectoryNameEntity.toBackupDto() = BackupCompactNameDto(
        id, phoneKey, rawName, normalizedName, condensedName
    )
    private fun InternalDirectoryNameOnlyEntity.toBackupDto() = BackupCompactNameOnlyDto(
        id, sourceId, rawName, normalizedName, condensedName
    )
    private fun InternalDirectoryOriginEntity.toBackupDto() = BackupCompactOriginDto(sourceId, nameId)
    private fun InternalDirectoryPhoneOriginEntity.toBackupDto() =
        BackupCompactPhoneOriginDto(sourceId, phoneKey, rawPhone)

    private fun BackupCompactPhoneDto.toEntity() = InternalDirectoryPhoneEntity(
        phoneKey, rawPhone, nationalDigits, countryCode, isValid, createdAt
    )
    private fun BackupCompactNameDto.toEntity() = InternalDirectoryNameEntity(
        id, phoneKey, rawName, normalizedName, condensedName
    )
    private fun BackupCompactNameOnlyDto.toEntity(mappedSourceId: Long) = InternalDirectoryNameOnlyEntity(
        id, mappedSourceId, rawName, normalizedName, condensedName
    )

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

        fun generateBackupRecoveryCode(): String =
            ByteArray(32).also(SecureRandom()::nextBytes)
                .joinToString(separator = "") { "%02X".format(it.toInt() and 0xff) }
        private const val LEGACY_FORMAT_VERSION = 1
        private const val CHUNKED_FORMAT_VERSION = 6
        private const val MULTI_ACCESS_FORMAT_VERSION = 7
        private const val PORTABLE_FORMAT_VERSION = 8
        private const val FORMAT_VERSION = PORTABLE_FORMAT_VERSION
        private const val PORTABLE_RECOVERY_KDF_ITERATIONS = 180_000
        private const val MAX_WRAPPED_KEY_BYTES = 1024
        private const val MANIFEST_FOOTER_MAGIC = 0x444C4636
        private const val EXTERNAL_SQLITE_FORMAT_VERSION = 3
        private const val EXTERNAL_SQLITE_MAPPINGS_FORMAT_VERSION = 5
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val IO_BUFFER_SIZE = 64 * 1024
        private const val EXTERNAL_SQLITE_CHUNK_BYTES = 32 * 1024
        private const val MIN_EXTERNAL_SQLITE_FILE_BYTES = 512L
        private const val EXTERNAL_SQLITE_DIRECTORY = "sqlite-sources"
        private const val RESTORE_BATCH_SIZE = 500
        private const val MAX_MANIFEST_BYTES = 5_000_000
        private const val LEGACY_MAX_ENCRYPTED_PAYLOAD_BYTES = 500_000_000
        private const val MAX_BACKUP_RECORD_LINE_CHARS = 10_000_000
        private const val TEMP_PREFIX = "daleel-backup-v2-"
        private const val STALE_TEMP_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MIN_BACKUP_WORKING_SPACE_BYTES = 16L * 1024L * 1024L
        private const val RECORD_SOURCE = 'S'
        private const val RECORD_CATEGORY = 'C'
        private const val RECORD_ENTRY = 'E'
        private const val RECORD_EXCEPTION = 'X'
        private const val RECORD_EXTERNAL_SOURCE = 'D'
        private const val RECORD_EXTERNAL_CHUNK = 'B'
        private const val RECORD_EXTERNAL_MAPPING = 'G'
        private const val RECORD_COMPACT_PHONE = 'P'
        private const val RECORD_COMPACT_NAME = 'N'
        private const val RECORD_COMPACT_NAME_ONLY = 'L'
        private const val RECORD_COMPACT_ORIGIN = 'O'
        private const val RECORD_COMPACT_PHONE_ORIGIN = 'Q'
        private const val RECORD_SMS_ARCHIVE = 'M'
        private const val RECORD_SMS_FILE = 'F'
        private const val RECORD_SMS_MESSAGE = 'T'
        private const val BACKUP_TYPE_DIRECTORY = "DIRECTORY"
        private const val BACKUP_TYPE_SMS = "SMS_ARCHIVES"
    }
}
