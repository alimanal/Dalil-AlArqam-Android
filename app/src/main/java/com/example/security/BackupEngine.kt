package com.example.security

import androidx.room.withTransaction
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val createdAt: Long,
    val sourcesCount: Int,
    val entriesCount: Int,
    val categoriesCount: Int,
    val exceptionsCount: Int,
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
    val payload: BackupPayload
)

class BackupEngine(
    private val database: DaleelDatabase,
    private val userAccounts: UserAccountManager? = null
) {
    private fun requireBackupPermission() {
        if (userAccounts != null && !userAccounts.isAllowed(OwnerPermission.BACKUP_RESTORE)) {
            throw SecurityException("النسخ الاحتياطي والاستعادة متاحان للمدير فقط")
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val rng = SecureRandom()

    suspend fun createEncryptedBackup(
        outputStream: OutputStream,
        ownerPin: String,
        recoveryKey: String
    ): BackupManifest {
        requireBackupPermission()
        val sources = database.importSourceDao().getAllSync().map {
            BackupSourceDto(
                id = it.id,
                fileName = it.fileName,
                fileUriHash = it.fileUriHash,
                contentHash = it.contentHash,
                sourceType = it.sourceType,
                sheetOrTableCount = it.sheetOrTableCount,
                totalRecordsImported = it.totalRecordsImported,
                validPhoneCount = it.validPhoneCount,
                invalidPhoneCount = it.invalidPhoneCount,
                nameOnlyCount = it.nameOnlyCount,
                importedAt = it.importedAt,
                lastReimportedAt = it.lastReimportedAt
            )
        }
        val categories = database.categoryDao().getAllSync().map {
            BackupCategoryDto(
                id = it.id,
                name = it.name,
                colorHex = it.colorHex,
                iconName = it.iconName,
                isDefault = it.isDefault,
                createdAt = it.createdAt
            )
        }
        val entries = database.directoryDao().getAllEntriesSync().map {
            BackupEntryDto(
                id = it.id,
                sourceId = it.sourceId,
                rawName = it.rawName,
                normalizedName = it.normalizedName,
                condensedName = it.condensedName,
                rawPhone = it.rawPhone,
                normalizedPhone = it.normalizedPhone,
                nationalDigits = it.nationalDigits,
                countryCode = it.countryCode,
                isYemeni = it.isYemeni,
                isInternational = it.isInternational,
                isValidPhone = it.isValidPhone,
                hasPhone = it.hasPhone,
                phoneValidationReason = it.phoneValidationReason,
                sheetOrTableName = it.sheetOrTableName,
                rowNumber = it.rowNumber,
                sourceColumnName = it.sourceColumnName,
                categoryId = it.categoryId,
                recordFingerprint = it.recordFingerprint,
                createdAt = it.createdAt,
                updatedAt = it.updatedAt
            )
        }
        val exceptions = database.exceptionDao().getAllSync().map {
            BackupExceptionDto(
                id = it.id,
                rawPhone = it.rawPhone,
                normalizedPhone = it.normalizedPhone,
                label = it.label,
                suppressCallerPopup = it.suppressCallerPopup,
                createdAt = it.createdAt
            )
        }

        val payload = BackupPayload(sources, categories, entries, exceptions)
        val payloadBytes = gzipCompress(json.encodeToString(payload).toByteArray(Charsets.UTF_8))
        val payloadSha = SecurityManager.sha256(payloadBytes).joinToString("") { "%02x".format(it) }

        val manifest = BackupManifest(
            createdAt = System.currentTimeMillis(),
            sourcesCount = sources.size,
            entriesCount = entries.size,
            categoriesCount = categories.size,
            exceptionsCount = exceptions.size,
            payloadSha256Hex = payloadSha
        )
        val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

        val salt = ByteArray(32).also { rng.nextBytes(it) }
        val (manifestKey, payloadKey) = deriveBackupKeys(ownerPin, recoveryKey, salt)

        val encManifest = SecurityManager.aesGcmEncrypt(manifestKey, manifestBytes)
        val encPayload = SecurityManager.aesGcmEncrypt(payloadKey, payloadBytes)

        DataOutputStream(outputStream).use { dos ->
            dos.write(MAGIC_HEADER)
            dos.writeByte(FORMAT_VERSION)
            dos.write(salt)
            dos.writeInt(encManifest.size)
            dos.write(encManifest)
            dos.writeInt(encPayload.size)
            dos.write(encPayload)
            dos.flush()
        }
        return manifest
    }

    fun inspectAndVerifyBackup(
        inputStream: InputStream,
        ownerPin: String,
        recoveryKey: String
    ): BackupPreviewResult {
        DataInputStream(inputStream).use { dis ->
            val magic = ByteArray(MAGIC_HEADER.size)
            dis.readFully(magic)
            require(magic.contentEquals(MAGIC_HEADER)) {
                "الملف المختار ليس نسخة احتياطية صالحة لتطبيق دليل الأرقام"
            }
            val version = dis.readByte().toInt()
            require(version == FORMAT_VERSION) {
                "إصدار النسخة الاحتياطية غير مدعوم ($version)"
            }
            val salt = ByteArray(32)
            dis.readFully(salt)

            val encManifestLen = dis.readInt()
            require(encManifestLen in 16..5_000_000) { "ترويسة النسخة غير صالحة" }
            val encManifest = ByteArray(encManifestLen)
            dis.readFully(encManifest)

            val encPayloadLen = dis.readInt()
            require(encPayloadLen in 16..500_000_000) { "حجم بيانات النسخة غير صالح" }
            val encPayload = ByteArray(encPayloadLen)
            dis.readFully(encPayload)

            val (manifestKey, payloadKey) = deriveBackupKeys(ownerPin, recoveryKey, salt)

            val manifestJson = try {
                String(SecurityManager.aesGcmDecrypt(manifestKey, encManifest), Charsets.UTF_8)
            } catch (_: Exception) {
                throw SecurityException("فشل التحقق: رمز المالك أو مفتاح الاسترداد غير صحيح، أو النسخة تالفة")
            }
            val manifest = json.decodeFromString<BackupManifest>(manifestJson)

            val compressedPayload = try {
                SecurityManager.aesGcmDecrypt(payloadKey, encPayload)
            } catch (_: Exception) {
                throw SecurityException("فشل فك تشفير محتوى النسخة الاحتياطية")
            }

            val actualSha = SecurityManager.sha256(compressedPayload).joinToString("") { "%02x".format(it) }
            require(actualSha == manifest.payloadSha256Hex) {
                "فشل التحقق من سلامة النسخة الاحتياطية (تعارض بصمة SHA-256)"
            }

            val payloadJson = String(gzipDecompress(compressedPayload), Charsets.UTF_8)
            val payload = json.decodeFromString<BackupPayload>(payloadJson)
            return BackupPreviewResult(manifest = manifest, payload = payload)
        }
    }

    suspend fun restoreVerifiedBackup(preview: BackupPreviewResult) {
        requireBackupPermission()
        val payload = preview.payload
        database.withTransaction {
            requireBackupPermission()
            database.directoryDao().deleteAll()
            database.importSourceDao().deleteAll()
            database.categoryDao().deleteAll()
            database.exceptionDao().deleteAll()

            val catIdMap = HashMap<Long, Long>()
            for (c in payload.categories) {
                requireBackupPermission()
                val newId = database.categoryDao().insert(
                    CategoryEntity(
                        name = c.name,
                        colorHex = c.colorHex,
                        iconName = c.iconName,
                        isDefault = c.isDefault,
                        createdAt = c.createdAt
                    )
                )
                catIdMap[c.id] = newId
            }

            val sourceIdMap = HashMap<Long, Long>()
            for (s in payload.sources) {
                requireBackupPermission()
                val newId = database.importSourceDao().insert(
                    ImportSourceEntity(
                        fileName = s.fileName,
                        fileUriHash = s.fileUriHash,
                        contentHash = s.contentHash,
                        sourceType = s.sourceType,
                        sheetOrTableCount = s.sheetOrTableCount,
                        totalRecordsImported = s.totalRecordsImported,
                        validPhoneCount = s.validPhoneCount,
                        invalidPhoneCount = s.invalidPhoneCount,
                        nameOnlyCount = s.nameOnlyCount,
                        importedAt = s.importedAt,
                        lastReimportedAt = s.lastReimportedAt
                    )
                )
                sourceIdMap[s.id] = newId
            }

            val restoredEntries = payload.entries.mapNotNull { e ->
                val mappedSourceId = sourceIdMap[e.sourceId] ?: return@mapNotNull null
                DirectoryEntryEntity(
                    sourceId = mappedSourceId,
                    rawName = e.rawName,
                    normalizedName = e.normalizedName,
                    condensedName = e.condensedName,
                    rawPhone = e.rawPhone,
                    normalizedPhone = e.normalizedPhone,
                    nationalDigits = e.nationalDigits,
                    countryCode = e.countryCode,
                    isYemeni = e.isYemeni,
                    isInternational = e.isInternational,
                    isValidPhone = e.isValidPhone,
                    hasPhone = e.hasPhone,
                    phoneValidationReason = e.phoneValidationReason,
                    sheetOrTableName = e.sheetOrTableName,
                    rowNumber = e.rowNumber,
                    sourceColumnName = e.sourceColumnName,
                    categoryId = e.categoryId?.let { catIdMap[it] },
                    recordFingerprint = e.recordFingerprint,
                    createdAt = e.createdAt,
                    updatedAt = e.updatedAt
                )
            }
            restoredEntries.chunked(500).forEach { chunk ->
                requireBackupPermission()
                database.directoryDao().insertAll(chunk)
            }

            val restoredExceptions = payload.exceptions.map { ex ->
                ExceptionNumberEntity(
                    rawPhone = ex.rawPhone,
                    normalizedPhone = ex.normalizedPhone,
                    label = ex.label,
                    suppressCallerPopup = ex.suppressCallerPopup,
                    createdAt = ex.createdAt
                )
            }
            if (restoredExceptions.isNotEmpty()) {
                requireBackupPermission()
                database.exceptionDao().insertAll(restoredExceptions)
            }
            requireBackupPermission()
        }
    }

    private fun deriveBackupKeys(
        ownerPin: String,
        recoveryKey: String,
        salt: ByteArray
    ): Pair<ByteArray, ByteArray> {
        val normRec = SecurityManager.normalizeRecoveryKey(recoveryKey)
        val combinedSecret = "${ownerPin.trim()}:$normRec".toCharArray()
        val master = SecurityManager.deriveKey(combinedSecret, salt, iterations = 120_000)
        val manifestKey = SecurityManager.sha256(master + "DALEEL_MANIFEST_KEY".toByteArray())
        val payloadKey = SecurityManager.sha256(master + "DALEEL_PAYLOAD_KEY".toByteArray())
        return manifestKey to payloadKey
    }

    private fun gzipCompress(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    private fun gzipDecompress(compressed: ByteArray): ByteArray {
        return GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
    }

    companion object {
        private val MAGIC_HEADER = "DALEELBK1".toByteArray(Charsets.US_ASCII)
        private const val FORMAT_VERSION = 1
    }
}
