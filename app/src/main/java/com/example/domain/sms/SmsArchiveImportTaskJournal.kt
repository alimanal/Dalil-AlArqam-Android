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
    val receivedTimeColumn: Int? = null,
    val sentTimeColumn: Int? = null,
    val ownerPhoneRequired: Boolean = false,
    val messageIdColumn: Int? = null,
    val serviceCenterColumn: Int? = null,
    val senderNameColumn: Int? = null,
    val receiverNameColumn: Int? = null,
    /** Set only after strict precheck validated this one XLSX worksheet relationship. */
    val sheetEntryPath: String? = null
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
        receivedTimeColumn = receivedTimeColumn,
        sentTimeColumn = sentTimeColumn,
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
    val pausedFailure: String? = null
)

@Serializable
private data class SmsArchiveImportBatchProgress(
    val batchId: String,
    val totalRows: Long = 0L,
    val importedRows: Long = 0L,
    val duplicateRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L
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
    val attemptCount: Int = 0,
    val lastCommittedRowNumber: Long = 0L,
    val committedTotalRows: Long = 0L,
    val committedExcludedRows: Long = 0L,
    val committedInvalidRows: Long = 0L,
    val committedReviewRows: Long = 0L,
    val committedRowReasonCountsJson: String = "{}",
    val committedInsertedRows: Long = 0L,
    val committedDuplicateRows: Long = 0L
)

/** Persists larger import metadata outside WorkManager Data, whose serialized payload is limited. */
class SmsArchiveImportTaskJournal(context: Context) {
    private val directory = File(context.filesDir, "sms-archive-import-journal").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }
    private val manifestCache = HashMap<String, SmsArchiveImportBatchManifest>()
    private val completedIdCache = HashMap<String, MutableSet<String>>()
    private val progressCache = HashMap<String, SmsArchiveImportBatchProgress>()
    private val safeIdRegex = Regex("[A-Za-z0-9-]{1,80}")

    @Synchronized
    fun save(task: SmsArchiveImportTask) {
        require(safeIdRegex.matches(task.taskId)) { "معرّف مهمة الاستيراد غير صالح." }
        writeAtomic(
            File(directory, task.taskId + ".json"),
            json.encodeToString(task)
        )
    }

    fun get(taskId: String): SmsArchiveImportTask? {
        if (!safeIdRegex.matches(taskId)) return null
        val file = File(directory, taskId + ".json")
        if (!file.isFile) return null
        return runCatching {
            AtomicFile(file).openRead().use { input ->
                json.decodeFromString<SmsArchiveImportTask>(input.readBytes().toString(Charsets.UTF_8))
            }
        }.getOrNull()
    }

    /**
     * Persists every task first and atomically publishes one initial batch manifest.
     * Per-file completion checkpoints never rewrite this manifest.
     */
    @Synchronized
    fun saveBatch(tasks: List<SmsArchiveImportTask>) {
        require(tasks.isNotEmpty()) { "دفعة الاستيراد فارغة." }
        val batchId = requireNotNull(tasks.first().batchId) { "معرّف دفعة الاستيراد مطلوب." }
        require(safeIdRegex.matches(batchId)) { "معرّف دفعة الاستيراد غير صالح." }
        require(tasks.all { it.batchId == batchId }) { "يجب أن تتبع جميع المهام الدفعة نفسها." }
        require(tasks.map { it.taskId }.distinct().size == tasks.size) { "تحتوي الدفعة على معرّفات مهام مكررة." }
        tasks.forEach(::save)

        val resultDirectory = resultDirectory(batchId)
        resultDirectory.deleteRecursively()
        resultDirectory.mkdirs()
        completionLog(batchId).delete()
        AtomicFile(progressFile(batchId)).delete()
        progressCache.remove(batchId)
        val manifest = SmsArchiveImportBatchManifest(
            batchId = batchId,
            taskIds = tasks.sortedBy { it.batchIndex }.map { it.taskId }
        )
        saveManifest(manifest)
        manifestCache[batchId] = manifest
        completedIdCache[batchId] = HashSet()
    }

    /**
     * Rebuilds a non-final summary from immutable per-task result records once per Worker
     * instance. The append-only ID log is recovered from those records after a crash.
     */
    @Synchronized
    fun getBatchManifest(batchId: String): SmsArchiveImportBatchManifest? {
        if (!safeIdRegex.matches(batchId)) return null
        manifestCache[batchId]?.let { return it }
        val manifestFile = File(directory, batchId + ".batch.json")
        if (!manifestFile.isFile) return null
        val stored = runCatching {
            AtomicFile(manifestFile).openRead().use { input ->
                json.decodeFromString<SmsArchiveImportBatchManifest>(
                    input.readBytes().toString(Charsets.UTF_8)
                )
            }
        }.getOrNull()?.takeIf { it.batchId == batchId } ?: return null

        if (stored.isComplete) {
            manifestCache[batchId] = stored
            completedIdCache[batchId] = stored.completedTaskIds.toMutableSet()
            return stored
        }

        val allowedIds = stored.taskIds.toHashSet()
        val records = resultDirectory(batchId).listFiles { file ->
            file.isFile && file.name.endsWith(".result.json", ignoreCase = true)
        }.orEmpty().mapNotNull { file ->
            val taskId = file.name.removeSuffix(".result.json")
            if (taskId !in allowedIds) return@mapNotNull null
            val result = runCatching {
                AtomicFile(file).openRead().use { input ->
                    json.decodeFromString<SmsArchiveImportTaskResult>(input.readBytes().toString(Charsets.UTF_8))
                }
            }.getOrNull() ?: return@mapNotNull null
            taskId to result
        }.toMap()

        val loggedIds = completionLog(batchId).takeIf(File::isFile)
            ?.readLines(Charsets.UTF_8)?.filter { it in allowedIds }?.toSet().orEmpty()
        // A result file is written before its log line. Recover the narrow crash window.
        val missingLogIds = records.keys.filterNot(loggedIds::contains)
        if (missingLogIds.isNotEmpty()) appendCompletionIds(batchId, missingLogIds)

        val recoveredIds = ArrayList<String>(records.size)
        val recoveredIssues = ArrayList<String>()
        var importedFiles = stored.importedFiles
        var skippedFiles = stored.skippedFiles
        var duplicateFiles = stored.duplicateFiles
        var importedRows = stored.importedRows
        var duplicateRows = stored.duplicateRows
        var totalRows = stored.totalRows
        var excludedRows = stored.excludedRows
        var invalidRows = stored.invalidRows
        var reviewRows = stored.reviewRows
        var lastFileName = stored.lastFileName
        for (taskId in stored.taskIds) {
            val result = records[taskId] ?: continue
            recoveredIds += taskId
            importedFiles += result.importedFiles
            skippedFiles += result.skippedFiles
            duplicateFiles += result.duplicateFiles
            importedRows += result.importedRows
            duplicateRows += result.duplicateRows
            totalRows += result.totalRows
            excludedRows += result.excludedRows
            invalidRows += result.invalidRows
            reviewRows += result.reviewRows
            if (!result.skippedIssue.isNullOrBlank()) recoveredIssues += result.skippedIssue
            if (result.lastFileName.isNotBlank()) lastFileName = result.lastFileName
        }
        val rebuilt = stored.copy(
            completedTaskIds = recoveredIds,
            importedFiles = importedFiles,
            skippedFiles = skippedFiles,
            duplicateFiles = duplicateFiles,
            importedRows = importedRows,
            duplicateRows = duplicateRows,
            totalRows = totalRows,
            excludedRows = excludedRows,
            invalidRows = invalidRows,
            reviewRows = reviewRows,
            skippedIssues = recoveredIssues,
            lastFileName = lastFileName,
            isComplete = recoveredIds.size == stored.taskIds.size
        )
        manifestCache[batchId] = rebuilt
        completedIdCache[batchId] = recoveredIds.toHashSet()
        if (rebuilt.isComplete) saveManifest(rebuilt)
        return rebuilt
    }

    /**
     * Returns the durable batch completion high-water count without materializing the
     * completedTaskIds JSON list on every file checkpoint.
     */
    @Synchronized
    fun completedTaskCount(batchId: String): Int {
        if (getBatchManifest(batchId) == null) return 0
        return completedIdCache[batchId]?.size ?: 0
    }

    /** Last progress snapshot published by the previous/current Worker attempt. */
    @Synchronized
    internal fun getProgressHighWater(batchId: String): SmsArchiveProgressSnapshot {
        if (!safeIdRegex.matches(batchId) || getBatchManifest(batchId) == null) {
            return SmsArchiveProgressSnapshot()
        }
        val checkpoint = progressCache[batchId] ?: readProgressCheckpoint(batchId)
            ?.also { progressCache[batchId] = it }
        return checkpoint?.toSnapshot() ?: SmsArchiveProgressSnapshot()
    }

    /**
     * Persists only monotonically increasing counters in a sidecar checkpoint, independent
     * of the result manifest. This avoids double-counting task results during recovery.
     */
    @Synchronized
    internal fun updateProgressHighWater(
        batchId: String,
        candidate: SmsArchiveProgressSnapshot
    ): SmsArchiveProgressSnapshot {
        require(safeIdRegex.matches(batchId) && getBatchManifest(batchId) != null) {
            "سجل دفعة استيراد SMS غير موجود."
        }
        val current = progressCache[batchId]
            ?: readProgressCheckpoint(batchId)
            ?: SmsArchiveImportBatchProgress(batchId)
        val updated = current.copy(
            totalRows = maxOf(current.totalRows, candidate.totalRows),
            importedRows = maxOf(current.importedRows, candidate.importedRows),
            duplicateRows = maxOf(current.duplicateRows, candidate.duplicateRows),
            excludedRows = maxOf(current.excludedRows, candidate.excludedRows),
            invalidRows = maxOf(current.invalidRows, candidate.invalidRows),
            reviewRows = maxOf(current.reviewRows, candidate.reviewRows)
        )
        if (updated != current) {
            writeAtomic(progressFile(batchId), json.encodeToString(updated))
            progressCache[batchId] = updated
        }
        return updated.toSnapshot()
    }


    /**
     * Do not silently reset a previously published high-water mark when its atomic sidecar
     * is damaged or belongs to another batch. A visible progress rollback is worse than an
     * explicit retry/failure that preserves the diagnostic evidence.
     */
    private fun readProgressCheckpoint(batchId: String): SmsArchiveImportBatchProgress? {
        val file = progressFile(batchId)
        if (!file.isFile) return null
        val checkpoint = AtomicFile(file).openRead().use { input ->
            json.decodeFromString<SmsArchiveImportBatchProgress>(
                input.readBytes().toString(Charsets.UTF_8)
            )
        }
        require(checkpoint.batchId == batchId) {
            "ملف تقدم دفعة SMS لا يطابق معرّف الدفعة؛ رُفضت استعادة تقدم غير موثوق."
        }
        return checkpoint
    }

    private fun SmsArchiveImportBatchProgress.toSnapshot() = SmsArchiveProgressSnapshot(
        totalRows = totalRows,
        importedRows = importedRows,
        duplicateRows = duplicateRows,
        excludedRows = excludedRows,
        invalidRows = invalidRows,
        reviewRows = reviewRows
    )

    @Synchronized
    fun incrementAttemptCount(taskId: String): SmsArchiveImportTask? {
        val current = get(taskId) ?: return null
        val updated = current.copy(attemptCount = current.attemptCount + 1)
        save(updated)
        return updated
    }

    /**
     * O(1) completion checkpoint: persist one small result record and append one task ID.
     * The aggregate JSON manifest is written only once, after the final task completes.
     */
    @Synchronized
    fun recordTaskCompletion(
        batchId: String,
        taskId: String,
        result: SmsArchiveImportTaskResult
    ): SmsArchiveImportBatchManifest {
        val manifest = requireNotNull(getBatchManifest(batchId)) {
            "سجل دفعة استيراد SMS غير موجود."
        }
        require(taskId in manifest.taskIds) { "المهمة لا تنتمي إلى دفعة الاستيراد." }
        val completed = completedIdCache.getOrPut(batchId) { manifest.completedTaskIds.toMutableSet() }
        if (taskId in completed) return manifest

        val recordFile = File(resultDirectory(batchId), taskId + ".result.json")
        writeAtomic(recordFile, json.encodeToString(result))
        appendCompletionIds(batchId, listOf(taskId))

        completed += taskId

        // Keep the per-task hot path O(1): do not copy the completed-ID list for
        // every file. The append-only log and in-memory set are the checkpoint.
        // Materialize the completed IDs into JSON exactly once, for the final task.
        val skippedIssues = if (result.skippedIssue.isNullOrBlank()) {
            manifest.skippedIssues
        } else {
            val mutableIssues = manifest.skippedIssues as? MutableList<String>
                ?: manifest.skippedIssues.toMutableList()
            mutableIssues.add(result.skippedIssue)
            mutableIssues
        }
        val isComplete = completed.size == manifest.taskIds.size
        val updated = manifest.copy(
            completedTaskIds = if (isComplete) manifest.taskIds.filter { it in completed } else manifest.completedTaskIds,
            importedFiles = manifest.importedFiles + result.importedFiles,
            skippedFiles = manifest.skippedFiles + result.skippedFiles,
            duplicateFiles = manifest.duplicateFiles + result.duplicateFiles,
            importedRows = manifest.importedRows + result.importedRows,
            duplicateRows = manifest.duplicateRows + result.duplicateRows,
            totalRows = manifest.totalRows + result.totalRows,
            excludedRows = manifest.excludedRows + result.excludedRows,
            invalidRows = manifest.invalidRows + result.invalidRows,
            reviewRows = manifest.reviewRows + result.reviewRows,
            skippedIssues = skippedIssues,
            lastFileName = result.lastFileName.ifBlank { manifest.lastFileName },
            isComplete = isComplete
        )
        manifestCache[batchId] = updated
        if (isComplete) saveManifest(updated)
        return updated
    }

    private fun applyResult(
        manifest: SmsArchiveImportBatchManifest,
        taskId: String,
        result: SmsArchiveImportTaskResult
    ): SmsArchiveImportBatchManifest {
        if (taskId in manifest.completedTaskIds) return manifest
        val completed = manifest.completedTaskIds + taskId
        return manifest.copy(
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
            isComplete = completed.size == manifest.taskIds.size
        )
    }

    fun getPendingBatchIds(): List<String> =
        getBatchIds().filter { batchId ->
            val manifest = getBatchManifest(batchId)
            manifest?.resultAcknowledged != true && manifest?.pausedFailure == null
        }

    /**
     * Explicit retry keeps committed row checkpoints and counters but resets the retry
     * budget for unfinished tasks only. Completed task results remain untouched.
     */
    @Synchronized
    fun preparePausedBatchForRetry(batchId: String): SmsArchiveImportBatchManifest {
        val manifest = requireNotNull(getBatchManifest(batchId)) {
            "سجل دفعة استيراد SMS غير موجود."
        }
        require(manifest.pausedFailure != null) { "دفعة SMS ليست متوقفة لإعادة المحاولة." }
        manifest.taskIds.asSequence()
            .filterNot { it in manifest.completedTaskIds }
            .forEach { taskId ->
                get(taskId)?.let { task ->
                    if (task.attemptCount != 0) save(task.copy(attemptCount = 0))
                }
            }
        val resumed = manifest.copy(pausedFailure = null)
        saveManifest(resumed)
        manifestCache[batchId] = resumed
        return resumed
    }

    /** A failed batch is retained for explicit recovery and must not auto-loop on app startup. */
    @Synchronized
    fun pauseBatch(batchId: String, reason: String) {
        require(reason.isNotBlank()) { "سبب إيقاف دفعة SMS مطلوب." }
        val manifest = requireNotNull(getBatchManifest(batchId)) { "سجل دفعة استيراد SMS غير موجود." }
        val updated = manifest.copy(pausedFailure = reason.take(1_000))
        saveManifest(updated)
        manifestCache[batchId] = updated
    }

    fun getPausedBatchIds(): List<String> =
        getBatchIds().filter { getBatchManifest(it)?.pausedFailure != null }

    @Synchronized
    fun markBatchResultAcknowledged(batchId: String) {
        // This is a terminal, infrequent operation. Rebuild from the durable
        // per-task result records and append-only completion log instead of
        // trusting a potentially stale in-memory snapshot after worker recovery.
        manifestCache.remove(batchId)
        completedIdCache.remove(batchId)
        val manifest = getBatchManifest(batchId) ?: return
        if (!manifest.isComplete || manifest.resultAcknowledged) return
        val updated = manifest.copy(resultAcknowledged = true)
        saveManifest(updated)
        manifestCache[batchId] = updated
    }

    fun deleteCompletedBatches() {
        getBatchIds().forEach { batchId ->
            if (getBatchManifest(batchId)?.resultAcknowledged == true) deleteBatch(batchId)
        }
    }

    private fun saveManifest(manifest: SmsArchiveImportBatchManifest) {
        writeAtomic(
            File(directory, manifest.batchId + ".batch.json"),
            json.encodeToString(manifest)
        )
    }

    private fun writeAtomic(file: File, content: String) {
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(content.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) atomic.failWrite(stream)
            throw error
        }
    }

    private fun resultDirectory(batchId: String): File =
        File(directory, batchId + ".completed").apply { mkdirs() }

    private fun completionLog(batchId: String): File =
        File(directory, batchId + ".completed_ids.log")

    private fun progressFile(batchId: String): File =
        File(directory, batchId + ".progress.json")

    private fun appendCompletionIds(batchId: String, taskIds: List<String>) {
        if (taskIds.isEmpty()) return
        val file = completionLog(batchId)
        file.parentFile?.mkdirs()
        java.io.FileOutputStream(file, true).use { output ->
            taskIds.forEach { taskId ->
                output.write((taskId + "\n").toByteArray(Charsets.UTF_8))
            }
            output.fd.sync()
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
                    manifest.batchId.takeIf(safeIdRegex::matches)
                }.getOrNull()
            }
            .orEmpty()

    fun getAllTasks(): List<SmsArchiveImportTask> =
        directory.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".json", ignoreCase = true) &&
                !file.name.endsWith(".batch.json", ignoreCase = true) &&
                !file.name.endsWith(".progress.json", ignoreCase = true)
        }
            ?.mapNotNull { get(it.nameWithoutExtension) }
            .orEmpty()

    fun getBatch(batchId: String): List<SmsArchiveImportTask> {
        if (!safeIdRegex.matches(batchId)) return emptyList()
        val manifest = getBatchManifest(batchId) ?: return emptyList()
        return manifest.taskIds.mapNotNull(::get)
            .filter { it.batchId == batchId }
            .filterNot { it.taskId in manifest.completedTaskIds }
            .sortedBy { it.batchIndex }
    }

    @Synchronized
    fun deleteBatch(batchId: String) {
        if (!safeIdRegex.matches(batchId)) return
        AtomicFile(File(directory, batchId + ".batch.json")).delete()
        completionLog(batchId).delete()
        AtomicFile(progressFile(batchId)).delete()
        resultDirectory(batchId).deleteRecursively()
        manifestCache.remove(batchId)
        completedIdCache.remove(batchId)
        progressCache.remove(batchId)
    }

    fun delete(taskId: String) {
        if (!safeIdRegex.matches(taskId)) return
        AtomicFile(File(directory, taskId + ".json")).delete()
    }
}
