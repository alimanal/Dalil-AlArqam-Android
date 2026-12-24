package com.example.domain.sms

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class SmsSheetImportMapping(
    val sheetName: String,
    val senderColumn: Int? = null,
    val receiverColumn: Int? = null,
    val bodyColumn: Int,
    val dateColumn: Int,
    val timeColumn: Int? = null,
    val peerPhoneColumn: Int? = null,
    val directionColumn: Int? = null,
    val peerNameColumn: Int? = null,
    val ownerPhone: String? = null,
    val ownerName: String? = null,
    val hasHeaderRow: Boolean = false,
    val headerRowNumber: Long = 1L,
    val receivedTimestampColumn: Int? = null,
    val sentTimestampColumn: Int? = null,
    val ownerPhoneRequired: Boolean = false,
    val messageIdColumn: Int? = null,
    val serviceCenterColumn: Int? = null,
    val senderNameColumn: Int? = null,
    val receiverNameColumn: Int? = null
) {
    fun toDomain(): SmsColumnMapping = SmsColumnMapping(
        senderColumn = senderColumn,
        receiverColumn = receiverColumn,
        senderNameColumn = senderNameColumn,
        receiverNameColumn = receiverNameColumn,
        bodyColumn = bodyColumn,
        dateColumn = dateColumn,
        timeColumn = timeColumn,
        peerPhoneColumn = peerPhoneColumn,
        directionColumn = directionColumn,
        peerNameColumn = peerNameColumn,
        ownerPhone = ownerPhone,
        ownerName = ownerName,
        receivedTimestampColumn = receivedTimestampColumn,
        sentTimestampColumn = sentTimestampColumn,
        ownerPhoneRequired = ownerPhoneRequired,
        messageIdColumn = messageIdColumn,
        serviceCenterColumn = serviceCenterColumn
    )
}

@Serializable
data class SmsArchiveImportBatchManifest(
    val batchId: String,
    val taskIds: List<String>,
    val completedTaskIds: List<String> = emptyList(),
    val importedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val duplicateFiles: Int = 0,
    val importedRows: Long = 0L,
    val totalRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L,
    val skippedIssues: List<String> = emptyList(),
    val lastFileName: String = "",
    val isComplete: Boolean = false,
    val resultAcknowledged: Boolean = false,
    val duplicateRows: Long = 0L,
    // Persisted high-water marks keep WorkManager progress monotonic across retries/process death.
    val progressCompletedFiles: Int = 0,
    val progressTotalRows: Long = 0L,
    val progressImportedRows: Long = 0L,
    val progressDuplicateRows: Long = 0L,
    val progressExcludedRows: Long = 0L,
    val progressInvalidRows: Long = 0L,
    val progressReviewRows: Long = 0L
)

@Serializable
data class SmsArchiveImportTaskResult(
    val importedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val duplicateFiles: Int = 0,
    val importedRows: Long = 0L,
    val totalRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L,
    val skippedIssue: String? = null,
    val lastFileName: String = "",
    val duplicateRows: Long = 0L
)

@Serializable
data class SmsArchiveImportTask(
    val taskId: String,
    val archiveId: Long,
    val fileName: String,
    val stagedFilePath: String,
    val contentHash: String,
    val mappingsJson: String,
    val excludeKnownCarriers: Boolean = true,
    val excludeAdvertisements: Boolean = true,
    val excludeMissedCallNotifications: Boolean = true,
    val allowedSenders: List<String> = emptyList(),
    val allowedPhrases: List<String> = emptyList(),
    val sourceFileId: Long? = null,
    val batchId: String? = null,
    val batchIndex: Int = 1,
    val batchCount: Int = 1,
    val batchFolderNumber: Int? = null,
    val batchFolderCount: Int? = null,
    val attemptCount: Int = 0
)

/** Persists larger import metadata outside WorkManager Data, whose serialized payload is limited. */
class SmsArchiveImportTaskJournal(context: Context) {
    private val directory = File(context.filesDir, "sms-archive-import-journal").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    fun save(task: SmsArchiveImportTask) {
        require(task.taskId.matches(Regex("[A-Za-z0-9-]{1,80}"))) { "معرّف مهمة الاستيراد غير صالح." }
        val atomic = AtomicFile(File(directory, "${task.taskId}.json"))
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(json.encodeToString(task).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) atomic.failWrite(stream)
            throw error
        }
    }

    fun get(taskId: String): SmsArchiveImportTask? {
        if (!taskId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return null
        val file = File(directory, "${taskId}.json")
        if (!file.isFile) return null
        return runCatching {
            val atomic = AtomicFile(file)
            atomic.openRead().use { input ->
                json.decodeFromString<SmsArchiveImportTask>(input.readBytes().toString(Charsets.UTF_8))
            }
        }.getOrNull()
    }

    /**
     * Persists every task first and then atomically publishes the batch manifest.
     * A process death before the manifest commit leaves no runnable partial batch.
     */
    fun saveBatch(tasks: List<SmsArchiveImportTask>) {
        require(tasks.isNotEmpty()) { "دفعة الاستيراد فارغة." }
        val batchId = requireNotNull(tasks.first().batchId) { "معرّف دفعة الاستيراد مطلوب." }
        require(batchId.matches(Regex("[A-Za-z0-9-]{1,80}"))) { "معرّف دفعة الاستيراد غير صالح." }
        require(tasks.all { it.batchId == batchId }) { "يجب أن تتبع جميع المهام الدفعة نفسها." }
        require(tasks.map { it.taskId }.distinct().size == tasks.size) { "تحتوي الدفعة على معرّفات مهام مكررة." }
        tasks.forEach(::save)

        val manifest = SmsArchiveImportBatchManifest(
            batchId = batchId,
            taskIds = tasks.sortedBy { it.batchIndex }.map { it.taskId }
        )
        saveManifest(manifest)
    }

    fun getBatchManifest(batchId: String): SmsArchiveImportBatchManifest? {
        if (!batchId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return null
        val manifestFile = File(directory, "$batchId.batch.json")
        if (!manifestFile.isFile) return null
        return runCatching {
            AtomicFile(manifestFile).openRead().use { input ->
                json.decodeFromString<SmsArchiveImportBatchManifest>(
                    input.readBytes().toString(Charsets.UTF_8)
                )
            }
        }.getOrNull()?.takeIf { it.batchId == batchId }
    }

    fun incrementAttemptCount(taskId: String): SmsArchiveImportTask? {
        val current = get(taskId) ?: return null
        val updated = current.copy(attemptCount = current.attemptCount + 1)
        save(updated)
        return updated
    }

    /**
     * Atomically checkpoints a completed task and all cumulative batch counters.
     * Replaying this operation for the same task is idempotent.
     */
    fun recordTaskCompletion(
        batchId: String,
        taskId: String,
        result: SmsArchiveImportTaskResult
    ): SmsArchiveImportBatchManifest {
        val manifest = requireNotNull(getBatchManifest(batchId)) {
            "سجل دفعة استيراد SMS غير موجود."
        }
        require(taskId in manifest.taskIds) { "المهمة لا تنتمي إلى دفعة الاستيراد." }
        if (taskId in manifest.completedTaskIds) return manifest

        val completed = (manifest.completedTaskIds + taskId).distinct()
        val updated = manifest.copy(
            completedTaskIds = completed,
            importedFiles = manifest.importedFiles + result.importedFiles,
            skippedFiles = manifest.skippedFiles + result.skippedFiles,
            duplicateFiles = manifest.duplicateFiles + result.duplicateFiles,
            importedRows = manifest.importedRows + result.importedRows,
            duplicateRows = manifest.duplicateRows + result.duplicateRows,
            totalRows = manifest.totalRows + result.totalRows,
            excludedRows = manifest.excludedRows + result.excludedRows,
            invalidRows = manifest.invalidRows + result.invalidRows,
            reviewRows = manifest.reviewRows + result.reviewRows,
            skippedIssues = if (result.skippedIssue.isNullOrBlank()) {
                manifest.skippedIssues
            } else {
                manifest.skippedIssues + result.skippedIssue
            },
            lastFileName = result.lastFileName.ifBlank { manifest.lastFileName },
            isComplete = completed.size == manifest.taskIds.size,
            progressCompletedFiles = maxOf(manifest.progressCompletedFiles, completed.size),
            progressTotalRows = maxOf(manifest.progressTotalRows, manifest.totalRows + result.totalRows),
            progressImportedRows = maxOf(manifest.progressImportedRows, manifest.importedRows + result.importedRows),
            progressDuplicateRows = maxOf(manifest.progressDuplicateRows, manifest.duplicateRows + result.duplicateRows),
            progressExcludedRows = maxOf(manifest.progressExcludedRows, manifest.excludedRows + result.excludedRows),
            progressInvalidRows = maxOf(manifest.progressInvalidRows, manifest.invalidRows + result.invalidRows),
            progressReviewRows = maxOf(manifest.progressReviewRows, manifest.reviewRows + result.reviewRows)
        )
        saveManifest(updated)
        return updated
    }

    /**
     * Stores a monotonic progress watermark separately from durable completion statistics.
     * A retry may rescan an unfinished file, but the externally visible progress must never
     * fall back to that file's earlier row count.
     */
    internal fun recordProgressWatermark(
        batchId: String,
        snapshot: SmsArchiveProgressSnapshot
    ): SmsArchiveImportBatchManifest {
        val manifest = requireNotNull(getBatchManifest(batchId)) {
            "سجل دفعة استيراد SMS غير موجود."
        }
        val updated = manifest.copy(
            progressCompletedFiles = maxOf(
                manifest.progressCompletedFiles,
                snapshot.completedFiles
            ).coerceAtMost(manifest.taskIds.size),
            progressTotalRows = maxOf(manifest.progressTotalRows, snapshot.totalRows),
            progressImportedRows = maxOf(manifest.progressImportedRows, snapshot.importedRows),
            progressDuplicateRows = maxOf(manifest.progressDuplicateRows, snapshot.duplicateRows),
            progressExcludedRows = maxOf(manifest.progressExcludedRows, snapshot.excludedRows),
            progressInvalidRows = maxOf(manifest.progressInvalidRows, snapshot.invalidRows),
            progressReviewRows = maxOf(manifest.progressReviewRows, snapshot.reviewRows)
        )
        if (updated != manifest) saveManifest(updated)
        return updated
    }

    /**
     * A completed manifest remains recoverable until the UI observes WorkManager SUCCEEDED.
     * This covers process death after the final checkpoint but before Result.success is stored.
     */
    fun getPendingBatchIds(): List<String> =
        getBatchIds().filter { batchId -> getBatchManifest(batchId)?.resultAcknowledged != true }

    fun markBatchResultAcknowledged(batchId: String) {
        val manifest = getBatchManifest(batchId) ?: return
        if (!manifest.isComplete || manifest.resultAcknowledged) return
        saveManifest(manifest.copy(resultAcknowledged = true))
    }

    fun deleteCompletedBatches() {
        getBatchIds().forEach { batchId ->
            if (getBatchManifest(batchId)?.resultAcknowledged == true) deleteBatch(batchId)
        }
    }

    private fun saveManifest(manifest: SmsArchiveImportBatchManifest) {
        val atomic = AtomicFile(File(directory, "${manifest.batchId}.batch.json"))
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(json.encodeToString(manifest).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) atomic.failWrite(stream)
            throw error
        }
    }

    fun getBatchIds(): List<String> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".batch.json", ignoreCase = true) }
            ?.mapNotNull { file ->
                runCatching {
                    val manifest = AtomicFile(file).openRead().use { input ->
                        json.decodeFromString<SmsArchiveImportBatchManifest>(
                            input.readBytes().toString(Charsets.UTF_8)
                        )
                    }
                    manifest.batchId.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,80}")) }
                }.getOrNull()
            }
            .orEmpty()

    fun getAllTasks(): List<SmsArchiveImportTask> =
        directory.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".json", ignoreCase = true) &&
                !file.name.endsWith(".batch.json", ignoreCase = true)
        }
            ?.mapNotNull { get(it.nameWithoutExtension) }
            .orEmpty()

    fun getBatch(batchId: String): List<SmsArchiveImportTask> {
        if (!batchId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return emptyList()
        val manifestFile = File(directory, "$batchId.batch.json")
        if (!manifestFile.isFile) return emptyList()
        val manifest = runCatching {
            AtomicFile(manifestFile).openRead().use { input ->
                json.decodeFromString<SmsArchiveImportBatchManifest>(
                    input.readBytes().toString(Charsets.UTF_8)
                )
            }
        }.getOrNull() ?: return emptyList()
        if (manifest.batchId != batchId) return emptyList()
        return manifest.taskIds.mapNotNull(::get)
            .filter { it.batchId == batchId }
            .sortedBy { it.batchIndex }
    }

    fun deleteBatch(batchId: String) {
        if (!batchId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return
        AtomicFile(File(directory, "$batchId.batch.json")).delete()
    }

    fun delete(taskId: String) {
        if (!taskId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return
        AtomicFile(File(directory, "${taskId}.json")).delete()
    }
}
