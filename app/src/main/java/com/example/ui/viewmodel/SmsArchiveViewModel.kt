package com.example.ui.viewmodel

import androidx.core.content.edit
import android.app.Application
import android.util.Log
import android.net.Uri
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.data.db.dao.SmsArchiveOverview
import com.example.data.db.dao.SmsConversationSummary
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.data.db.dao.SmsMessageSearchHit
import com.example.data.db.dao.SmsArchiveFolderDeletionSummary
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import com.example.domain.importer.FolderSelectionKind
import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.importer.FolderOwnerGroupPreview
import com.example.domain.sms.SmsArchiveImportTask
import com.example.domain.sms.SmsArchiveFilenameParser
import com.example.domain.sms.SmsArchiveImportTaskJournal
import com.example.domain.sms.SmsArchivePeriod
import com.example.domain.sms.SmsFolderBatchRoute
import com.example.domain.sms.SmsArchiveImportWorker
import com.example.domain.sms.SmsImportFilter
import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsSheetImportMapping
import com.example.domain.sms.SmsStreamingReaderFactory
import com.example.domain.sms.SmsArchivePrecheck
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekInspection
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsSafStagingCopy
import com.example.security.OwnerPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.ArrayDeque
import java.util.UUID
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

enum class SmsColumnRole { SENDER, RECEIVER, SENDER_NAME, RECEIVER_NAME, PEER_PHONE, DIRECTION, PEER_NAME, BODY, DATE, TIME }

private class SmsArchiveAcceptedFileLimitException : Exception()
private class SmsArchiveStagingBudgetExceededException : Exception(
    "تجاوزت الدفعة مساحة التخزين المؤقت المسموح بها أو مساحة التخزين المتاحة."
)
private class SmsArchiveFileStagingTimeoutException(fileName: String) : Exception(
    "تجاوز نسخ الملف المرحلي مهلة 30 ثانية وتم تخطيه بأمان: $fileName"
)
private class SmsArchiveTemplateRejectedException(fileName: String, diagnostic: String) : Exception(
    "$fileName: $diagnostic"
)
private class SmsArchiveFileMetadataRejectedException(fileName: String, reason: String) : Exception(
    "$fileName: $reason"
)

@OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
internal suspend fun <T> withInputClosedOnCancellation(
    input: java.io.InputStream,
    block: suspend () -> T
): T {
    val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion(
        onCancelling = true,
        invokeImmediately = true
    ) { cause ->
        if (cause is CancellationException) {
            try {
                input.close()
            } catch (_: Exception) {
                // Cancellation is already active; closing is best-effort.
            }
        }
    }
    return try {
        block()
    } finally {
        cancellationHandle?.dispose()
    }
}

internal data class SmsArchiveProgressDisplay(
    val done: Long,
    val total: Long,
    val isFileCount: Boolean
)

/**
 * Batch progress is measured in completed files from the first WorkManager update.
 * Never start with processed rows and then switch units after the first file completes.
 */
internal fun resolveSmsArchiveProgressDisplay(
    batchIndex: Int,
    batchCount: Int,
    processedRows: Long,
    fallbackTotal: Long,
    fallbackIsFileCount: Boolean = false
): SmsArchiveProgressDisplay {
    return if (batchCount > 0 || fallbackIsFileCount) {
        val totalFiles = if (batchCount > 0) batchCount.toLong() else fallbackTotal.coerceAtLeast(0L)
        SmsArchiveProgressDisplay(
            done = batchIndex.toLong().coerceIn(0L, totalFiles),
            total = totalFiles,
            isFileCount = true
        )
    } else {
        SmsArchiveProgressDisplay(
            done = processedRows.coerceAtLeast(0L),
            total = fallbackTotal.coerceAtLeast(0L),
            isFileCount = false
        )
    }
}

internal class SmsArchiveStagingByteBudget(private val limitBytes: Long) {
    private val reservedBytes = AtomicLong(0L)

    fun tryReserve(bytes: Long): Boolean {
        if (bytes <= 0L) return true
        while (true) {
            val current = reservedBytes.get()
            if (bytes > limitBytes - current) return false
            if (reservedBytes.compareAndSet(current, current + bytes)) return true
        }
    }

    fun release(bytes: Long) {
        if (bytes > 0L) reservedBytes.addAndGet(-bytes)
    }
}

/**
 * Reserves an accepted-file slot before copying a positive template candidate.
 * This makes the 500-file cap exact even when several precheck workers finish together.
 */
internal class SmsArchiveAcceptedPreviewSlots(private val capacity: Int) {
    private val reservedSlots = AtomicInteger(0)

    init {
        require(capacity >= 0) { "Preview capacity cannot be negative." }
    }

    fun tryReserve(): Boolean {
        while (true) {
            val current = reservedSlots.get()
            if (current >= capacity) return false
            if (reservedSlots.compareAndSet(current, current + 1)) return true
        }
    }

    fun release() {
        while (true) {
            val current = reservedSlots.get()
            check(current > 0) { "No accepted preview slot is reserved." }
            if (reservedSlots.compareAndSet(current, current - 1)) return
        }
    }
}

data class SmsSheetMappingDraft(
    val sheetName: String,
    val headers: List<String>,
    val include: Boolean,
    val hasHeaderRow: Boolean,
    val headerRowNumber: Long,
    val senderColumn: Int?,
    val receiverColumn: Int?,
    val bodyColumn: Int?,
    val dateColumn: Int?,
    val timeColumn: Int?,
    val peerPhoneColumn: Int? = null,
    val directionColumn: Int? = null,
    val peerNameColumn: Int? = null,
    val receivedTimestampColumn: Int? = null,
    val sentTimestampColumn: Int? = null,
    val receivedTimeColumn: Int? = null,
    val sentTimeColumn: Int? = null,
    val messageIdColumn: Int? = null,
    val serviceCenterColumn: Int? = null,
    val requiresOwnerPhone: Boolean = false,
    val requiresOwnerPhoneForDirection: Boolean = false,
    val requiresOwnerPhoneForTimestampSelection: Boolean = requiresOwnerPhone,
    val senderNameColumn: Int? = null,
    val receiverNameColumn: Int? = null,
    val sheetEntryPath: String? = null
) {
    val isComplete: Boolean
        get() {
            val coreColumns = listOfNotNull(senderColumn, receiverColumn, senderNameColumn, receiverNameColumn, peerPhoneColumn, directionColumn, peerNameColumn, bodyColumn, dateColumn, timeColumn)
            val allColumns = coreColumns + listOfNotNull(messageIdColumn, serviceCenterColumn)
            return bodyColumn != null && dateColumn != null &&
                ((senderColumn != null && receiverColumn != null) || (peerPhoneColumn != null && directionColumn != null)) &&
                allColumns.distinct().size == allColumns.size
        }

    fun toSerializable(ownerPhone: String?, ownerName: String?): SmsSheetImportMapping? {
        if (!include || !isComplete) return null
        return SmsSheetImportMapping(
            sheetName = sheetName,
            senderColumn = senderColumn,
            receiverColumn = receiverColumn,
            senderNameColumn = senderNameColumn,
            receiverNameColumn = receiverNameColumn,
            bodyColumn = bodyColumn!!,
            dateColumn = dateColumn!!,
            timeColumn = timeColumn,
            peerPhoneColumn = peerPhoneColumn,
            directionColumn = directionColumn,
            peerNameColumn = peerNameColumn,
            ownerPhone = ownerPhone,
            ownerName = ownerName,
            hasHeaderRow = hasHeaderRow,
            receivedTimestampColumn = receivedTimestampColumn,
            sentTimestampColumn = sentTimestampColumn,
            receivedTimeColumn = receivedTimeColumn,
            sentTimeColumn = sentTimeColumn,
            messageIdColumn = messageIdColumn,
            serviceCenterColumn = serviceCenterColumn,
            ownerPhoneRequired = requiresOwnerPhone,
            headerRowNumber = headerRowNumber,
            sheetEntryPath = sheetEntryPath
        )
    }

    fun withColumn(role: SmsColumnRole, index: Int?): SmsSheetMappingDraft = when (role) {
        SmsColumnRole.SENDER -> copy(senderColumn = index)
        SmsColumnRole.RECEIVER -> copy(receiverColumn = index)
        SmsColumnRole.SENDER_NAME -> copy(senderNameColumn = index)
        SmsColumnRole.RECEIVER_NAME -> copy(receiverNameColumn = index)
        SmsColumnRole.PEER_PHONE -> copy(peerPhoneColumn = index)
        SmsColumnRole.DIRECTION -> copy(directionColumn = index)
        SmsColumnRole.PEER_NAME -> copy(peerNameColumn = index)
        SmsColumnRole.BODY -> copy(bodyColumn = index)
        SmsColumnRole.DATE -> copy(
            dateColumn = index,
            receivedTimestampColumn = null,
            sentTimestampColumn = null,
            receivedTimeColumn = null,
            sentTimeColumn = null,
            requiresOwnerPhoneForTimestampSelection = false,
            requiresOwnerPhone = requiresOwnerPhoneForDirection
        )
        SmsColumnRole.TIME -> copy(timeColumn = index)
    }
}

private const val MAX_SMS_FOLDER_SCAN_DIRECTORIES = 2_000
private const val MAX_SMS_FOLDER_SCAN_FILES = 2_000
private const val MAX_SMS_IMPORT_ACCEPTED_FILES = 500
private const val MAX_SMS_STAGED_FILE_BYTES = 4L * 1024L * 1024L * 1024L
private const val MAX_SMS_LEGACY_XLS_BYTES = 15L * 1024L * 1024L

internal fun isSmsFolderCandidateMetadataSupported(fileName: String, sizeBytes: Long): Boolean {
    if (SmsImportFilter.isExcludedFileName(fileName) ||
        SmsArchiveFilenameParser.isExcludedNonSmsFileName(fileName)
    ) return false
    val extension = fileName.substringAfterLast('.', "").lowercase()
    if (extension !in setOf("xlsx", "xlsm", "xls", "csv", "tsv")) return false
    if (sizeBytes < -1L || sizeBytes == 0L || sizeBytes > MAX_SMS_STAGED_FILE_BYTES) return false
    return extension != "xls" || sizeBytes < 0L || sizeBytes <= MAX_SMS_LEGACY_XLS_BYTES
}
private const val MAX_SMS_STAGED_BATCH_BYTES = 4L * 1024L * 1024L * 1024L
private const val MIN_SMS_STAGING_FREE_RESERVE_BYTES = 256L * 1024L * 1024L

/**
 * Converts the system-reported allocatable capacity into the bounded staging budget.
 * Keep the safety reserve: SQLCipher and the app still need working space while files stage.
 */
internal fun calculateSmsStagingBudgetLimitBytes(allocatableBytes: Long): Long =
    minOf(
        MAX_SMS_STAGED_BATCH_BYTES,
        (allocatableBytes.coerceAtLeast(0L) - MIN_SMS_STAGING_FREE_RESERVE_BYTES).coerceAtLeast(0L)
    )

private data class SmsFolderScanResult(
    val files: List<SmsFolderImportFile>,
    val issues: List<String>
)
private data class SmsDocumentMetadata(
    val displayName: String?,
    val sizeBytes: Long
)

data class SmsFolderImportFile(
    val uri: Uri,
    val folderSegments: List<String>,
    val fileName: String = "",
    val ownerNameOverride: String? = null,
    val ownerPhoneOverride: String? = null
)

data class SmsFolderBatchItemUi(
    val id: String,
    val displayName: String,
    val fileCount: Int,
    val targetYear: Int?,
    val targetMonth: Int?,
    val ownerLevel: Int,
    val personalArchive: Boolean
)

private data class SmsFolderBatchEntry(
    val id: String,
    val displayName: String,
    val pending: SmsPendingFolderImport,
    val route: SmsFolderBatchRoute,
    val ownerLevel: Int,
    val ownerGroups: List<FolderOwnerGroupPreview>
)

private data class SmsPendingFolderImport(
    val rootUri: Uri,
    val files: List<SmsFolderImportFile>,
    val ownerName: String?,
    val ownerPhone: String?,
    val ownerPhones: List<String> = listOfNotNull(ownerPhone),
    val existingArchiveId: Long?,
    val existingArchiveName: String?,
    val isCollection: Boolean = false,
    val collectionName: String? = null,
    val collectionId: String? = null,
    val scanIssues: List<String> = emptyList()
)

data class SmsArchiveImportPreview(
    val fileName: String,
    val stagedFilePath: String,
    val contentHash: String,
    val sheets: List<SmsSheetMappingDraft>,
    val ownerName: String? = null,
    val ownerPhone: String? = null,
    val ownerPhones: List<String> = listOfNotNull(ownerPhone),
    val ownerPhoneAliasesText: String = ownerPhones.filterNot { it == ownerPhone }.joinToString(" - "),
    val fallbackDisplayName: String = "",
    /** Non-null for a batch that routes each workbook to its own handset archive. */
    val collectionName: String? = null,
    val collectionId: String? = null,
    val ownerFolderKey: String? = null,
    val primaryPhoneFromFile: Boolean = false,
    val allowNameOnlyReuse: Boolean = true,
    val requiresOwnerName: Boolean = false,
    /** Root multi-file picks resolve each workbook to its own owner archive, not the prior queue item. */
    val resolveOwnerArchiveIndependently: Boolean = false,
    val archiveYear: Int? = null,
    val archiveMonth: Int? = null,
    val batchFolderNumber: Int? = null,
    val batchFolderCount: Int? = null
)

data class SmsArchiveUiState(
    val archives: List<SmsArchiveOverview> = emptyList(),
    val selectedArchiveId: Long? = null,
    val selectedArchiveName: String? = null,
    val selectedCollectionName: String? = null,
    val selectedCollectionId: String? = null,
    val pendingMatchingArchiveId: Long? = null,
    val pendingMatchingArchiveName: String? = null,
    val pendingCollectionFolderName: String? = null,
    val pendingCollectionFolderId: String? = null,
    val pendingFolderIsPersonalArchive: Boolean = false,
    val pendingFolderDisplayName: String? = null,
    val pendingFolderTargetCollectionName: String? = null,
    val pendingFolderOwnerLevel: Int = 0,
    val pendingFolderOwnerOverrides: Map<String, String> = emptyMap(),
    val pendingFolderOwnerGroups: List<FolderOwnerGroupPreview> = emptyList(),
    val selectedPendingFolderOwnerKey: String? = null,
    val selectedArchiveCollectionName: String? = null,
    val archiveOwnerName: String = "",
    val archiveOwnerPhone: String = "",
    val files: List<SmsArchiveFileEntity> = emptyList(),
    val excludeKnownCarriers: Boolean = true,
    val excludeAdvertisements: Boolean = true,
    val excludeMissedCallNotifications: Boolean = true,
    val allowedSendersText: String = "",
    val allowedPhrasesText: String = "",
    val preview: SmsArchiveImportPreview? = null,
    val queuedPreviews: List<SmsArchiveImportPreview> = emptyList(),
    /** One confirmation starts the remaining staged files after their shared mappings are applied. */
    val autoImportQueue: Boolean = false,
    val isInspectingFile: Boolean = false,
    val isImporting: Boolean = false,
    val importProgressDone: Long = 0,
    val importProgressTotal: Long = 0,
    /** True only when progressDone/progressTotal represent files in a durable batch queue. */
    val importProgressIsFileCount: Boolean = false,
    val importStage: String? = null,
    val importTelemetrySummary: String? = null,
    val searchPhone: String = "",
    val normalizedLookupPhone: String = "",
    val conversations: List<SmsConversationSummary> = emptyList(),
    val associationQuery: String = "",
    val associations: List<SmsArchiveAssociation> = emptyList(),
    val messageSearchQuery: String = "",
    val messageSearchResults: List<SmsMessageSearchHit> = emptyList(),
    val selectedMessageSearchHit: SmsMessageSearchHit? = null,
    val isSearchingMessageText: Boolean = false,
    val messageSearchStartDateMs: Long? = null,
    val messageSearchEndDateMs: Long? = null,
    val selectedAssociation: SmsArchiveAssociation? = null,
    val conversationNames: Map<String, List<String>> = emptyMap(),
    val selectedPeerPhone: String? = null,
    val selectedPeerNames: List<String> = emptyList(),
    val messages: List<SmsMessageEntity> = emptyList(),
    val isLoadingMoreMessages: Boolean = false,
    val hasMoreMessages: Boolean = false,
    val isSearching: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val skippedFileIssues: List<String> = emptyList(),
    val skippedFileCount: Int = 0,
    val importedFileCount: Int = 0,
    /** Non-null only when a durable batch exhausted retries and awaits explicit owner action. */
    val pausedImportBatchId: String? = null,
    val archiveBrowseLevel: Int = 0,
    val archiveBrowseYear: Int? = null,
    val archiveBrowseMonth: Int? = null,
    val targetArchiveYear: Int? = null,
    val targetArchiveMonth: Int? = null,
    val isFolderBatchPreparing: Boolean = false,
    val folderBatchItems: List<SmsFolderBatchItemUi> = emptyList(),
    val folderBatchUseCommonPeriod: Boolean = false,
    val folderBatchCommonYear: Int? = null,
    val folderBatchCommonMonth: Int? = null,
    val isArchiveManagementMode: Boolean = false,
    val selectedArchiveIds: Set<Long> = emptySet(),
    val pendingFolderDeletionSummary: SmsArchiveFolderDeletionSummary? = null
)

class SmsArchiveViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DaleelApplication
    private val repository = app.container.smsArchives
    private val userAccounts = app.container.userAccounts
    private val workManager = WorkManager.getInstance(app)
    private val journal = SmsArchiveImportTaskJournal(app)
    private val _state = MutableStateFlow(SmsArchiveUiState())
    val state: StateFlow<SmsArchiveUiState> = _state.asStateFlow()

    private var filesJob: Job? = null
    private var activeWorkLiveData: LiveData<WorkInfo?>? = null
    private var activeWorkObserver: Observer<WorkInfo?>? = null
    private var messageSearchJob: Job? = null
    private var associationJob: Job? = null
    private var pendingFolderImport: SmsPendingFolderImport? = null
    private val pendingFolderBatch = mutableListOf<SmsFolderBatchEntry>()
    private var clearArchiveScreenWhenIdle = false

    private val telemetryScanMs = AtomicLong(0L)
    private val telemetryPrecheckMs = AtomicLong(0L)
    private val telemetryLocalInspectMs = AtomicLong(0L)
    private val telemetryCopyMs = AtomicLong(0L)
    private val telemetryStageOpenMs = AtomicLong(0L)
    private val telemetryStageQueueWaitMs = AtomicLong(0L)
    private val telemetryPreviewMs = AtomicLong(0L)
    private val telemetryPreviewAcceptedFiles = AtomicInteger(0)
    private val telemetryPreviewCandidateFiles = AtomicInteger(0)
    private val telemetrySqlCipherMs = AtomicLong(-1L)
    private val telemetryWorkerMs = AtomicLong(-1L)
    private val telemetryArchiveTotalMs = AtomicLong(-1L)
    private val telemetryCurrentFile = AtomicReference<String?>(null)

    private fun resetSmsTelemetry() {
        telemetryScanMs.set(0L)
        telemetryPrecheckMs.set(0L)
        telemetryLocalInspectMs.set(0L)
        telemetryCopyMs.set(0L)
        telemetryStageOpenMs.set(0L)
        telemetryStageQueueWaitMs.set(0L)
        telemetryPreviewMs.set(0L)
        telemetryPreviewAcceptedFiles.set(0)
        telemetryPreviewCandidateFiles.set(0)
        telemetrySqlCipherMs.set(-1L)
        telemetryWorkerMs.set(-1L)
        telemetryArchiveTotalMs.set(-1L)
        telemetryCurrentFile.set(null)
        publishSmsTelemetry()
    }

    private fun publishSmsTelemetry(
        sqlCipherElapsedMs: Long? = null,
        workerElapsedMs: Long? = null,
        archiveTotalElapsedMs: Long? = null
    ) {
        sqlCipherElapsedMs?.takeIf { it >= 0L }?.let(telemetrySqlCipherMs::set)
        workerElapsedMs?.takeIf { it >= 0L }?.let(telemetryWorkerMs::set)
        archiveTotalElapsedMs?.takeIf { it >= 0L }?.let(telemetryArchiveTotalMs::set)
        val sql = telemetrySqlCipherMs.get().takeIf { it >= 0L }?.let { "${it}ms" } ?: "بانتظار الأرشفة"
        val worker = telemetryWorkerMs.get().takeIf { it >= 0L }?.let { "${it}ms" } ?: "—"
        val total = telemetryArchiveTotalMs.get().takeIf { it >= 0L }?.let { "${it}ms" } ?: "—"
        val currentFile = telemetryCurrentFile.get()?.let { " | الجاري تحليله: $it" }.orEmpty()
        val summary = "المسح ${telemetryScanMs.get()}ms | فحص metadata ${telemetryPrecheckMs.get()}ms | " +
            "الفحص المحلي ${telemetryLocalInspectMs.get()}ms | " +
            "فتح مصدر SAF ${telemetryStageOpenMs.get()}ms | " +
            "انتظار طابور النسخ ${telemetryStageQueueWaitMs.get()}ms | " +
            "زمن النسخ الفعلي ${telemetryCopyMs.get()}ms | " +
            "Preview ${telemetryPreviewMs.get()}ms (قُبل ${telemetryPreviewAcceptedFiles.get()} من ${telemetryPreviewCandidateFiles.get()} ملفاً) | SQLCipher $sql | Worker $worker | إجمالي الأرشفة $total$currentFile"
        _state.update { it.copy(importTelemetrySummary = summary) }
    }

    init {
        viewModelScope.launch {
            _state.collect { current ->
                if (
                    clearArchiveScreenWhenIdle &&
                    !current.isImporting &&
                    !current.isInspectingFile &&
                    current.importStage == null &&
                    !(current.autoImportQueue && current.preview != null)
                ) {
                    clearArchiveScreenWhenIdle = false
                    clearArchiveScreenStateOnExit()
                }
            }
        }
    }

    init {
        val filterPrefs = app.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE)
        _state.update {
            it.copy(
                excludeKnownCarriers = filterPrefs.getBoolean(KEY_EXCLUDE_CARRIERS, true),
                excludeAdvertisements = filterPrefs.getBoolean(KEY_EXCLUDE_ADVERTISEMENTS, true),
                excludeMissedCallNotifications = filterPrefs.getBoolean(KEY_EXCLUDE_MISSED_CALL_NOTICES, true),
                allowedSendersText = filterPrefs.getString(KEY_ALLOWED_SENDERS, "").orEmpty(),
                allowedPhrasesText = filterPrefs.getString(KEY_ALLOWED_PHRASES, "").orEmpty()
            )
        }
        viewModelScope.launch {
            repository.observeArchives().collect { archives ->
                _state.update { it.copy(archives = archives) }
            }
        }
        // Reattach the single durable batch worker after process recreation.
        viewModelScope.launch(Dispatchers.IO) {
            restoreSmsImportWork()
        }
    }

    fun moveArchiveToCollection(archiveId: Long, collectionName: String, collectionId: String) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.updateArchiveCollection(archiveId, collectionName, collectionId) }
                .onSuccess { _state.update { state -> if (state.selectedArchiveId == archiveId) state.copy(selectedArchiveCollectionName = collectionName, selectedCollectionName = collectionName, selectedCollectionId = collectionId, infoMessage = "تم ربط الأرشيف بالمسار «" + collectionName + "». ") else state.copy(infoMessage = "تم ربط الأرشيف بالمسار «" + collectionName + "». ") } }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر نقل الأرشيف إلى المسار.") } }
        }
    }

    fun detachArchiveFromCollection(archiveId: Long) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.updateArchiveCollection(archiveId, null, null) }
                .onSuccess {
                    _state.update { state ->
                        if (state.selectedArchiveId == archiveId) state.copy(
                            selectedArchiveCollectionName = null, selectedCollectionName = null, selectedCollectionId = null,
                            infoMessage = "تم فصل الأرشيف عن المسار الجماعي."
                        ) else state.copy(infoMessage = "تم فصل الأرشيف عن المسار الجماعي.")
                    }
                }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر فصل الأرشيف عن المسار.") } }
        }
    }
    fun renameArchive(archiveId: Long, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.renameArchive(archiveId, name) }
                .onSuccess { _state.update { it.copy(infoMessage = "تم تحديث اسم الأرشيف.") } }
                .onFailure { error ->
                    _state.update { it.copy(errorMessage = error.message ?: "تعذر إعادة تسمية الأرشيف.") }
                }
        }
    }

    fun selectArchive(archiveId: Long) {
        val currentState = _state.value
        if (currentState.isImporting || currentState.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال المهمة الحالية قبل الانتقال إلى أرشيف آخر.") }
            return
        }
        cleanupPendingPreviews(currentState)
        viewModelScope.launch(Dispatchers.IO) {
            val archive = repository.getArchive(archiveId) ?: return@launch
            _state.update {
                it.copy(
                    selectedArchiveId = archiveId,
                    selectedArchiveName = archive.name,
                    selectedArchiveCollectionName = archive.collectionName,
                    selectedCollectionName = archive.collectionName,
                    selectedCollectionId = archive.collectionId,
                    archiveOwnerName = archive.ownerName.orEmpty(),
                    archiveOwnerPhone = archive.ownerPhone.orEmpty(),
                    preview = null,
                    queuedPreviews = emptyList(),
                    isInspectingFile = false,
                    importProgressDone = 0,
                    importProgressTotal = 0,
                    importStage = null,
                    files = emptyList(),
                    conversations = emptyList(),
                    messages = emptyList(),
                    selectedPeerPhone = null,
                    errorMessage = null,
                    infoMessage = null
                )
            }
            filesJob?.cancel()
            filesJob = viewModelScope.launch {
                repository.observeFiles(archiveId).collect { files ->
                    _state.update { current ->
                        if (current.selectedArchiveId == archiveId) current.copy(files = files) else current
                    }
                }
            }
        }
    }

    /** Opens an existing named collection; later imports are attached to this same path. */
    fun selectCollection(collectionName: String, collectionId: String? = null) {
        val cleanName = collectionName.trim()
        if (cleanName.isBlank()) return
        val currentState = _state.value
        if (currentState.isImporting || currentState.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال المهمة الحالية قبل فتح مسار آخر.") }
            return
        }
        cleanupPendingPreviews(currentState)
        filesJob?.cancel()
        _state.update {
            it.copy(
                selectedArchiveId = null,
                selectedArchiveName = null,
                selectedArchiveCollectionName = cleanName,
                selectedCollectionName = cleanName,
                selectedCollectionId = collectionId,
                archiveOwnerName = "",
                archiveOwnerPhone = "",
                preview = null,
                queuedPreviews = emptyList(),
                isInspectingFile = false,
                isImporting = false,
                importProgressDone = 0,
                importProgressTotal = 0,
                importStage = null,
                files = emptyList(),
                conversations = emptyList(),
                messages = emptyList(),
                selectedPeerPhone = null,
                selectedPeerNames = emptyList(),
                errorMessage = null,
                infoMessage = null
            )
        }
    }

    fun createArchive(name: String) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            _state.update { it.copy(errorMessage = "إنشاء الأرشيف متاح للمالك فقط.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.createArchive(name) }
                .onSuccess { id ->
                    selectArchive(id)
                    _state.update { it.copy(infoMessage = "تم إنشاء أرشيف مستقل باسم ${name.trim()}") }
                }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر إنشاء الأرشيف.") } }
        }
    }


    fun createArchivePath(year: Int, month: Int?, note: String?) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            _state.update { it.copy(errorMessage = "إنشاء مسار الأرشيف متاح للمالك فقط.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.createArchivePath(year, month, note) }
                .onSuccess {
                    _state.update { state -> state.copy(
                        archiveBrowseLevel = 0,
                        archiveBrowseYear = null,
                        archiveBrowseMonth = null,
                        infoMessage = "تم إنشاء مسار ${SmsArchivePeriod.periodLabel(year, month)}."
                    ) }
                }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر إنشاء مسار الأرشيف.") } }
        }
    }

    fun assignArchivePeriod(archiveId: Long, year: Int?, month: Int?) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.updateArchivePeriod(archiveId, year, month) }
                .onSuccess { _state.update { it.copy(infoMessage = "تم تحديث تصنيف الأرشيف الزمني.") } }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر تحديث تصنيف الأرشيف.") } }
        }
    }

    fun setArchiveManagementMode(enabled: Boolean) {
        _state.update { current ->
            current.copy(
                isArchiveManagementMode = enabled,
                selectedArchiveIds = if (enabled) current.selectedArchiveIds else emptySet()
            )
        }
    }

    fun selectAllArchivesForManagement() {
        _state.update { current ->
            current.copy(
                isArchiveManagementMode = true,
                selectedArchiveIds = current.archives.asSequence()
                    .filterNot { it.isPeriodContainer }
                    .map { it.id }
                    .toSet()
            )
        }
    }

    fun clearArchiveManagementSelection() {
        _state.update { it.copy(selectedArchiveIds = emptySet()) }
    }

    /** A month row passes all its handset archive IDs; an individual archive passes a singleton. */
    fun toggleArchiveManagementSelection(archiveIds: List<Long>) {
        val ids = archiveIds.filter { id -> _state.value.archives.any { it.id == id && !it.isPeriodContainer } }.toSet()
        if (ids.isEmpty()) return
        _state.update { current ->
            val next = if (current.selectedArchiveIds.containsAll(ids)) {
                current.selectedArchiveIds - ids
            } else {
                current.selectedArchiveIds + ids
            }
            current.copy(isArchiveManagementMode = true, selectedArchiveIds = next)
        }
    }

    fun moveSelectedArchivesToYear(targetYear: Int) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        val ids = _state.value.selectedArchiveIds.toList()
        if (ids.isEmpty()) {
            _state.update { it.copy(errorMessage = "حدد الأشهر أو الأرشيفات المراد نقلها أولاً.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.moveArchivesToYear(ids, targetYear) }
                .onSuccess { moved ->
                    _state.update {
                        it.copy(
                            isArchiveManagementMode = false,
                            selectedArchiveIds = emptySet(),
                            infoMessage = "تم نقل $moved أرشيفاً إلى سنة $targetYear دون تغيير الرسائل أو الملفات المصدرية."
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(errorMessage = error.message ?: "تعذر نقل الأرشيفات المحددة.") }
                }
        }
    }

    fun renameArchiveFolder(year: Int, month: Int?, name: String) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.renameArchiveFolder(year, month, name) }
                .onSuccess { _state.update { it.copy(infoMessage = "تم تحديث اسم المجلد.") } }
                .onFailure { error ->
                    _state.update { it.copy(errorMessage = error.message ?: "تعذر إعادة تسمية المجلد.") }
                }
        }
    }

    fun moveArchiveMonthFolder(sourceYear: Int, month: Int, targetYear: Int?) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        if (_state.value.isImporting || _state.value.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال المهمة الحالية قبل نقل مجلد الأرشيف.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.moveArchiveMonthFolder(sourceYear, month, targetYear) }
                .onSuccess { moved ->
                    val destination = targetYear?.let { "سنة $it" } ?: "الجذر"
                    _state.update {
                        it.copy(
                            isArchiveManagementMode = false,
                            selectedArchiveIds = emptySet(),
                            infoMessage = "تم نقل مجلد ${SmsArchivePeriod.monthLabel(month)} مع $moved أرشيفات إلى $destination."
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(errorMessage = error.message ?: "تعذر نقل مجلد الأرشيف.") }
                }
        }
    }

    fun requestDeleteArchiveFolder(year: Int, month: Int?) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        if (_state.value.isImporting || _state.value.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال المهمة الحالية قبل حذف مجلد الأرشيف.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.getArchiveFolderDeletionSummary(year, month) }
                .onSuccess { summary ->
                    _state.update { it.copy(pendingFolderDeletionSummary = summary) }
                }
                .onFailure { error ->
                    _state.update { it.copy(errorMessage = error.message ?: "تعذر حساب محتويات المجلد.") }
                }
        }
    }

    fun dismissArchiveFolderDeletion() {
        _state.update { it.copy(pendingFolderDeletionSummary = null) }
    }

    fun deleteArchiveFolder() {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        val summary = _state.value.pendingFolderDeletionSummary ?: return
        val current = _state.value
        if (current.isImporting || current.isInspectingFile) {
            _state.update {
                it.copy(
                    pendingFolderDeletionSummary = null,
                    errorMessage = "تعذر حذف المجلد أثناء تجهيز ملف أو استيراده."
                )
            }
            return
        }
        val selectedArchiveIsInsideFolder = current.selectedArchiveId?.let { selectedId ->
            current.archives.any { archive ->
                archive.id == selectedId &&
                    archive.archiveYear == summary.year &&
                    (summary.month == null || archive.archiveMonth == summary.month)
            }
        } == true
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.deleteArchiveFolderRecursively(summary.year, summary.month)
            }.onSuccess { deleted ->
                if (selectedArchiveIsInsideFolder) filesJob?.cancel()
                _state.update { state ->
                    val nextBrowse = when {
                        summary.month == null && state.archiveBrowseLevel > 0 &&
                            state.archiveBrowseYear == summary.year -> 0
                        summary.month != null && state.archiveBrowseLevel == 2 &&
                            state.archiveBrowseYear == summary.year &&
                            state.archiveBrowseMonth == summary.month -> 1
                        else -> state.archiveBrowseLevel
                    }
                    state.copy(
                        pendingFolderDeletionSummary = null,
                        isArchiveManagementMode = false,
                        selectedArchiveIds = emptySet(),
                        archiveBrowseLevel = nextBrowse,
                        archiveBrowseYear = if (nextBrowse == 0) null else state.archiveBrowseYear,
                        archiveBrowseMonth = if (nextBrowse < 2) null else state.archiveBrowseMonth,
                        selectedArchiveId = if (selectedArchiveIsInsideFolder) null else state.selectedArchiveId,
                        selectedArchiveName = if (selectedArchiveIsInsideFolder) null else state.selectedArchiveName,
                        files = if (selectedArchiveIsInsideFolder) emptyList() else state.files,
                        conversations = if (selectedArchiveIsInsideFolder) emptyList() else state.conversations,
                        messages = if (selectedArchiveIsInsideFolder) emptyList() else state.messages,
                        selectedPeerPhone = if (selectedArchiveIsInsideFolder) null else state.selectedPeerPhone,
                        infoMessage = "تم حذف المجلد ومحتوياته: ${deleted.folderCount} مجلد، ${deleted.archiveCount} أرشيف، ${deleted.messageCount} رسالة."
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        pendingFolderDeletionSummary = null,
                        errorMessage = error.message ?: "تعذر حذف المجلد ومحتوياته."
                    )
                }
            }
        }
    }

    fun openArchiveYear(year: Int) {
        _state.update { it.copy(
            archiveBrowseLevel = 1,
            archiveBrowseYear = year,
            archiveBrowseMonth = null,
            targetArchiveYear = year,
            targetArchiveMonth = null,
            messageSearchQuery = "",
            messageSearchResults = emptyList(),
            selectedMessageSearchHit = null,
            isSearchingMessageText = false
        ) }
    }

    fun openArchiveMonth(year: Int, month: Int?) {
        _state.update { it.copy(
            archiveBrowseLevel = 2,
            archiveBrowseYear = year,
            archiveBrowseMonth = month,
            targetArchiveYear = year,
            targetArchiveMonth = month,
            messageSearchQuery = "",
            messageSearchResults = emptyList(),
            selectedMessageSearchHit = null,
            isSearchingMessageText = false
        ) }
    }

    fun backArchivePeriod() {
        _state.update { current ->
            when (current.archiveBrowseLevel) {
                2 -> current.copy(archiveBrowseLevel = 1, archiveBrowseMonth = null)
                1 -> current.copy(archiveBrowseLevel = 0, archiveBrowseYear = null, archiveBrowseMonth = null)
                else -> current
            }
        }
    }

    fun setTargetArchivePeriod(year: Int?, month: Int?) {
        _state.update { it.copy(targetArchiveYear = year, targetArchiveMonth = month) }
    }

    /** Starts a staging-only queue. The PIN is requested once, later, when the reviewed batch is committed. */
    fun beginFolderBatch(year: Int? = null, month: Int? = null) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        resetSmsTelemetry()
        if (_state.value.isImporting || _state.value.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال المهمة الحالية قبل تجهيز دفعة مجلدات جديدة.") }
            return
        }
        pendingFolderBatch.clear()
        _state.update { it.copy(
            isFolderBatchPreparing = true,
            folderBatchItems = emptyList(),
            folderBatchUseCommonPeriod = year != null,
            folderBatchCommonYear = year,
            folderBatchCommonMonth = month,
            targetArchiveYear = year,
            targetArchiveMonth = month,
            errorMessage = null,
            infoMessage = "أضف مجلداً واحداً أو عدة مجلدات، ثم راجع التوجيه قبل تجهيز الاستيراد."
        ) }
    }

    fun addFolderToBatch(uri: Uri) {
        if (!_state.value.isFolderBatchPreparing) beginFolderBatch()
        if (_state.value.isInspectingFile || _state.value.isImporting) return
        val uriKey = uri.toString()
        if (pendingFolderBatch.any { it.id == uriKey }) {
            _state.update { it.copy(errorMessage = "هذا المجلد موجود بالفعل في قائمة الدفعة.") }
            return
        }
        _state.update { it.copy(
            isInspectingFile = true,
            importStage = "فحص المجلد المضاف إلى الدفعة…",
            importProgressDone = 0,
            importProgressTotal = 0,
            errorMessage = null
        ) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val scan = findSmsFilesInTree(uri) { stage ->
                    _state.update { it.copy(importStage = stage) }
                }
                val rootDocumentId = DocumentsContract.getTreeDocumentId(uri)
                val rootName = scan.files.firstOrNull()?.folderSegments?.firstOrNull()
                    ?: queryDocumentName(uri, rootDocumentId)
                    ?: rootDocumentId.substringAfterLast(':').ifBlank { "تفريغات" }
                val childNames = scan.files.flatMap { it.folderSegments.drop(1) }.distinct()
                val selection = OwnerFolderNameResolver.analyzeSelection(rootName, childNames)
                val pending = if (selection.kind == FolderSelectionKind.PERSONAL_ARCHIVE) {
                    val owner = selection.owner
                    val existing = repository.findExistingArchiveForOwner(
                        owner.ownerName, owner.primaryPhone, owner.normalizedPhoneNumbers
                    )
                    SmsPendingFolderImport(
                        rootUri = uri,
                        files = scan.files,
                        ownerName = owner.ownerName,
                        ownerPhone = owner.primaryPhone,
                        ownerPhones = owner.normalizedPhoneNumbers,
                        existingArchiveId = existing?.id,
                        existingArchiveName = existing?.name,
                        scanIssues = scan.issues
                    )
                } else {
                    SmsPendingFolderImport(
                        rootUri = uri,
                        files = scan.files,
                        ownerName = rootName,
                        ownerPhone = null,
                        ownerPhones = emptyList(),
                        existingArchiveId = null,
                        existingArchiveName = null,
                        isCollection = true,
                        collectionName = rootName,
                        collectionId = uri.toString(),
                        scanIssues = scan.issues
                    )
                }
                val suggested = SmsArchivePeriod.suggestFromFolderName(rootName)
                val current = _state.value
                val useCommon = current.folderBatchUseCommonPeriod
                val route = SmsFolderBatchRoute(
                    id = uriKey,
                    folderName = rootName,
                    suggestedYear = suggested.year,
                    suggestedMonth = suggested.month,
                    targetYear = if (useCommon) current.folderBatchCommonYear else suggested.year,
                    targetMonth = if (useCommon) current.folderBatchCommonMonth else suggested.month
                )
                val groups = buildPendingFolderOwnerGroups(scan.files, level = 0)
                SmsFolderBatchEntry(
                    id = uriKey,
                    displayName = rootName,
                    pending = pending,
                    route = route,
                    ownerLevel = 0,
                    ownerGroups = groups
                )
            }.onSuccess { entry ->
                if (clearArchiveScreenWhenIdle) {
                    _state.update { it.copy(isInspectingFile = false, importStage = null) }
                    pendingFolderBatch.clear()
                    clearArchiveScreenWhenIdle = false
                    clearArchiveScreenStateOnExit()
                    return@onSuccess
                }
                if (entry.pending.files.isEmpty()) {
                    _state.update { it.copy(
                        isInspectingFile = false,
                        importStage = null,
                        errorMessage = "لم يُعثر على ملفات Excel قابلة للاستيراد داخل «${entry.displayName}»."
                    ) }
                    return@onSuccess
                }
                pendingFolderBatch += entry
                publishFolderBatch()
                _state.update { it.copy(
                    isInspectingFile = false,
                    importStage = null,
                    infoMessage = "أُضيف «${entry.displayName}» إلى الدفعة (${pendingFolderBatch.size} مجلد)."
                ) }
            }.onFailure { error ->
                _state.update { it.copy(isInspectingFile = false, importStage = null, errorMessage = error.message ?: "تعذر إضافة المجلد إلى الدفعة.") }
                if (clearArchiveScreenWhenIdle) {
                    pendingFolderBatch.clear()
                    clearArchiveScreenWhenIdle = false
                    clearArchiveScreenStateOnExit()
                }
            }
        }
    }

    private fun publishFolderBatch() {
        _state.update { current -> current.copy(folderBatchItems = pendingFolderBatch.map { entry ->
            SmsFolderBatchItemUi(
                id = entry.id,
                displayName = entry.displayName,
                fileCount = entry.pending.files.size,
                targetYear = entry.route.targetYear,
                targetMonth = entry.route.targetMonth,
                ownerLevel = entry.ownerLevel,
                personalArchive = !entry.pending.isCollection
            )
        }) }
    }

    fun updateFolderBatchRouting(useCommonPeriod: Boolean, year: Int?, month: Int?) {
        val currentRoutes = pendingFolderBatch.map { it.route }
        val routed = SmsArchivePeriod.applyFolderRouting(currentRoutes, useCommonPeriod, year, month)
            .associateBy { it.id }
        pendingFolderBatch.indices.forEach { index ->
            val entry = pendingFolderBatch[index]
            pendingFolderBatch[index] = entry.copy(route = routed[entry.id] ?: entry.route)
        }
        _state.update { it.copy(
            folderBatchUseCommonPeriod = useCommonPeriod,
            folderBatchCommonYear = year,
            folderBatchCommonMonth = month
        ) }
        publishFolderBatch()
    }

    fun updateFolderBatchPeriod(id: String, year: Int?, month: Int?) {
        val index = pendingFolderBatch.indexOfFirst { it.id == id }
        if (index < 0 || _state.value.folderBatchUseCommonPeriod) return
        val entry = pendingFolderBatch[index]
        pendingFolderBatch[index] = entry.copy(route = entry.route.copy(targetYear = year, targetMonth = month))
        publishFolderBatch()
    }

    fun updateFolderBatchOwnerLevel(id: String, level: Int) {
        if (level !in 0..2) return
        val index = pendingFolderBatch.indexOfFirst { it.id == id }
        if (index < 0) return
        val entry = pendingFolderBatch[index]
        pendingFolderBatch[index] = entry.copy(
            ownerLevel = level,
            ownerGroups = buildPendingFolderOwnerGroups(entry.pending.files, level)
        )
        publishFolderBatch()
    }

    fun removeFolderFromBatch(id: String) {
        pendingFolderBatch.removeAll { it.id == id }
        publishFolderBatch()
        if (pendingFolderBatch.isEmpty()) {
            _state.update { it.copy(infoMessage = "قائمة الدفعة فارغة؛ أضف مجلداً للمتابعة.") }
        }
    }

    fun cancelFolderBatch() {
        pendingFolderBatch.clear()
        _state.update { it.copy(
            isFolderBatchPreparing = false,
            folderBatchItems = emptyList(),
            folderBatchUseCommonPeriod = false,
            folderBatchCommonYear = null,
            folderBatchCommonMonth = null,
            importStage = null,
            infoMessage = "تم إلغاء تجهيز دفعة المجلدات."
        ) }
    }

    fun prepareFolderBatchImport() {
        val batch = pendingFolderBatch.toList()
        if (batch.isEmpty()) {
            _state.update { it.copy(errorMessage = "أضف مجلداً واحداً على الأقل قبل تجهيز الدفعة.") }
            return
        }
        val invalidRoute = batch.firstOrNull { entry ->
            val year = entry.route.targetYear
            val month = entry.route.targetMonth
            year == null || year !in 1900..2200 || (month != null && month !in 1..12)
        }
        if (invalidRoute != null) {
            _state.update {
                it.copy(errorMessage = "حدد سنة صحيحة بين 1900 و2200 وشهراً من 1 إلى 12 أو «بدون شهر» للمجلد «${invalidRoute.displayName}».")
            }
            return
        }
        val uris = ArrayList<Uri>()
        val folderSegments = LinkedHashMap<String, List<String>>()
        val ownerOverrides = LinkedHashMap<String, Pair<String?, String?>>()
        val collectionNames = LinkedHashMap<String, String?>()
        val collectionIds = LinkedHashMap<String, String?>()
        val targetPeriods = LinkedHashMap<String, Pair<Int?, Int?>>()
        val batchFolderNumbers = LinkedHashMap<String, Pair<Int, Int>>()
        val scanIssues = ArrayList<String>()
        batch.forEachIndexed { folderIndex, entry ->
            val prepared = preparePendingFolderOwnerSelection(
                entry.pending,
                entry.ownerLevel,
                entry.ownerGroups
            )
            val itemCollectionName = prepared.collectionName.takeIf { prepared.isCollection }
            val itemCollectionId = prepared.collectionId.takeIf { prepared.isCollection }
            prepared.files.forEach { file ->
                val key = file.uri.toString()
                uris += file.uri
                folderSegments[key] = file.folderSegments
                ownerOverrides[key] = file.ownerNameOverride to file.ownerPhoneOverride
                collectionNames[key] = itemCollectionName
                collectionIds[key] = itemCollectionId
                targetPeriods[key] = entry.route.targetYear to entry.route.targetMonth
                batchFolderNumbers[key] = (folderIndex + 1) to batch.size
            }
            scanIssues += prepared.scanIssues
        }
        pendingFolderBatch.clear()
        _state.update { it.copy(
            isFolderBatchPreparing = false,
            folderBatchItems = emptyList(),
            folderBatchUseCommonPeriod = false,
            folderBatchCommonYear = null,
            folderBatchCommonMonth = null,
            selectedArchiveId = null,
            selectedCollectionName = null,
            selectedCollectionId = null,
            archiveBrowseLevel = 0,
            archiveBrowseYear = null,
            archiveBrowseMonth = null
        ) }
        inspectImportsInternal(
            uris = uris.distinct(),
            archiveIdOverride = null,
            collectionName = null,
            folderSegmentsByUri = folderSegments,
            ownerOverridesByUri = ownerOverrides,
            preSkippedFileIssues = scanIssues,
            collectionNamesByUri = collectionNames,
            collectionIdsByUri = collectionIds,
            targetPeriodsByUri = targetPeriods,
            batchFolderNumbersByUri = batchFolderNumbers
        )
    }

    fun createArchiveFromFolder(uri: Uri) {
        resetSmsTelemetry()
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            _state.update { it.copy(errorMessage = "إنشاء الأرشيف متاح للمالك فقط.") }
            return
        }
        pendingFolderImport = null
        _state.update { it.copy(
            isInspectingFile = true,
            importProgressDone = 0,
            importProgressTotal = 0,
            importStage = "جاري فحص المجلد ومجلداته الفرعية…",
            errorMessage = null,
            infoMessage = null,
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null
        ) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val scan = findSmsFilesInTree(uri) { stage ->
                    _state.update { state -> state.copy(importStage = stage) }
                }
                val files = scan.files
                if (files.isEmpty()) {
                    return@runCatching SmsPendingFolderImport(
                        rootUri = uri, files = emptyList(), ownerName = null, ownerPhone = null,
                        ownerPhones = emptyList(), existingArchiveId = null, existingArchiveName = null,
                        scanIssues = scan.issues
                    )
                }
                val rootDocumentId = DocumentsContract.getTreeDocumentId(uri)
                val rootName = files.firstOrNull()?.folderSegments?.firstOrNull()
                    ?: queryDocumentName(uri, rootDocumentId)
                    ?: rootDocumentId.substringAfterLast(':').ifBlank { "تفريغات" }
                val childNames = files.flatMap { it.folderSegments.drop(1) }.distinct()
                val selection = OwnerFolderNameResolver.analyzeSelection(rootName, childNames)
                if (selection.kind == FolderSelectionKind.PERSONAL_ARCHIVE) {
                    val owner = selection.owner
                    val existing = repository.findExistingArchiveForOwner(owner.ownerName, owner.primaryPhone, owner.normalizedPhoneNumbers)
                    when {
                        existing != null && existing.folderUri != uri.toString() ->
                            SmsPendingFolderImport(uri, files, owner.ownerName, owner.primaryPhone, owner.normalizedPhoneNumbers, existing.id, existing.name, scanIssues = scan.issues)
                        existing != null ->
                            SmsPendingFolderImport(uri, files, owner.ownerName, owner.primaryPhone, owner.normalizedPhoneNumbers, existing.id, null, scanIssues = scan.issues)
                        else -> SmsPendingFolderImport(
                            uri, files, owner.ownerName, owner.primaryPhone, owner.normalizedPhoneNumbers, null, null,
                            scanIssues = scan.issues
                        )
                    }
                } else {
                    SmsPendingFolderImport(
                        rootUri = uri, files = files, ownerName = rootName, ownerPhone = null, ownerPhones = emptyList(),
                        existingArchiveId = null, existingArchiveName = null, isCollection = true,
                        collectionName = rootName, collectionId = uri.toString(), scanIssues = scan.issues
                    )
                }
            }.onSuccess { pending ->
                pendingFolderImport = pending
                if (pending.files.isEmpty()) {
                    pendingFolderImport = null
                    _state.update { it.copy(
                        isInspectingFile = false,
                        importStage = null,
                        importProgressDone = 0,
                        importProgressTotal = 0,
                        pendingCollectionFolderName = null,
                        pendingCollectionFolderId = null,
                        pendingFolderDisplayName = null,
                        pendingFolderTargetCollectionName = null,
                        pendingFolderOwnerGroups = emptyList(),
                        selectedPendingFolderOwnerKey = null,
                        infoMessage = if (pending.scanIssues.isEmpty()) {
                            "لم يُعثر على ملفات SMS مدعومة. تم تجاهل الصور والملفات غير المدعومة."
                        } else {
                            "لم يُعثر على ملفات SMS قابلة للمعالجة؛ تعذر فحص بعض المجلدات. راجع التفاصيل أدناه."
                        },
                        skippedFileIssues = pending.scanIssues
                    ) }
                } else {
                    val folderName = pending.collectionName
                        ?: pending.files.firstOrNull()?.folderSegments?.firstOrNull()
                        ?: pending.ownerName
                        ?: "تفريغات"
                    val groups = buildPendingFolderOwnerGroups(pending.files, level = 0)
                    _state.update { it.copy(
                        isInspectingFile = false,
                        importStage = null,
                        importProgressDone = 0,
                        importProgressTotal = 0,
                        selectedArchiveId = null,
                        selectedArchiveName = null,
                        selectedCollectionName = pending.collectionName,
                        selectedCollectionId = pending.collectionId,
                        pendingCollectionFolderName = folderName,
                        pendingCollectionFolderId = pending.collectionId ?: uri.toString(),
                        pendingFolderIsPersonalArchive = !pending.isCollection,
                        pendingFolderDisplayName = pending.files.firstOrNull()?.folderSegments?.firstOrNull() ?: folderName,
                        pendingFolderTargetCollectionName = pending.collectionName ?: folderName,
                        pendingFolderOwnerLevel = 0,
                        pendingFolderOwnerOverrides = emptyMap(),
                        pendingFolderOwnerGroups = groups,
                        selectedPendingFolderOwnerKey = groups.firstOrNull()?.key,
                        infoMessage = if (pending.scanIssues.isEmpty()) {
                            "راجع مستوى المجلد واسم كل أرشيف قبل اعتماد الاستيراد."
                        } else {
                            "راجع مستوى المجلد واسم كل أرشيف؛ تعذر فحص بعض المجلدات الفرعية وسيظهر سبب ذلك أدناه."
                        },
                        skippedFileIssues = pending.scanIssues
                    ) }
                }
            }.onFailure { error ->
                pendingFolderImport = null
                _state.update { it.copy(isInspectingFile = false, importStage = null, importProgressDone = 0, importProgressTotal = 0, errorMessage = error.message ?: "تعذر تحليل مجلد تفريغات SMS.") }
            }
        }
    }


    private fun buildPendingFolderOwnerGroups(
        files: List<SmsFolderImportFile>,
        level: Int,
        overrides: Map<String, String> = emptyMap()
    ): List<FolderOwnerGroupPreview> {
        return files.groupBy { file ->
            OwnerFolderNameResolver.resolveAtLevel(file.folderSegments, file.fileName, level).key
        }.map { (key, groupedFiles) ->
            val first = groupedFiles.first()
            val selection = OwnerFolderNameResolver.resolveAtLevel(first.folderSegments, first.fileName, level)
            FolderOwnerGroupPreview(
                key = key,
                folderName = selection.folderName,
                ownerName = overrides[key]?.trim()?.takeIf(String::isNotBlank) ?: selection.ownerName,
                fileCount = groupedFiles.size,
                contextLabel = (selection.folderSegments.ifEmpty { first.folderSegments + first.fileName })
                .joinToString(" / ")
            )
        }
    }

    fun setPendingFolderOwnerLevel(level: Int) {
        if (level !in 0..2 || pendingFolderImport == null) return
        val groups = buildPendingFolderOwnerGroups(
            pendingFolderImport!!.files,
            level,
            _state.value.pendingFolderOwnerOverrides
        )
        _state.update { it.copy(
            pendingFolderOwnerLevel = level,
            pendingFolderOwnerGroups = groups,
            selectedPendingFolderOwnerKey = groups.firstOrNull()?.key
        ) }
    }

    fun selectPendingFolderOwnerGroup(key: String) {
        _state.update { current ->
            current.copy(selectedPendingFolderOwnerKey = key.takeIf { candidate ->
                current.pendingFolderOwnerGroups.any { it.key == candidate }
            })
        }
    }

    fun updatePendingFolderOwnerGroup(key: String, ownerName: String) {
        val current = _state.value
        if (current.pendingFolderOwnerGroups.none { it.key == key }) return
        val overrides = current.pendingFolderOwnerOverrides + (key to ownerName)
        val groups = pendingFolderImport?.let { pending ->
            buildPendingFolderOwnerGroups(pending.files, current.pendingFolderOwnerLevel, overrides)
        } ?: current.pendingFolderOwnerGroups.map { group ->
            if (group.key == key) group.copy(ownerName = ownerName) else group
        }
        _state.update { it.copy(
            pendingFolderOwnerOverrides = overrides,
            pendingFolderOwnerGroups = groups
        ) }
    }

    private fun preparePendingFolderOwnerSelection(
        pending: SmsPendingFolderImport,
        level: Int,
        groups: List<FolderOwnerGroupPreview>
    ): SmsPendingFolderImport {
        val names = groups.associate { it.key to it.ownerName.trim().ifBlank { it.folderName } }
        val preparedFiles = pending.files.map { file ->
            val selection = OwnerFolderNameResolver.resolveAtLevel(file.folderSegments, file.fileName, level)
            val selectedName = names[selection.key] ?: selection.ownerName
            file.copy(
                folderSegments = selection.folderSegments,
                ownerNameOverride = selectedName,
                ownerPhoneOverride = selection.normalizedPhoneNumbers.firstOrNull()
            )
        }
        val firstSelection = pending.files.firstOrNull()?.let { file ->
            OwnerFolderNameResolver.resolveAtLevel(file.folderSegments, file.fileName, level)
        }
        val allPhones = pending.files.flatMap { file ->
            OwnerFolderNameResolver.resolveAtLevel(file.folderSegments, file.fileName, level).normalizedPhoneNumbers
        }.distinct()
        val firstName = firstSelection?.let { names[it.key] ?: it.ownerName }
        return pending.copy(
            files = preparedFiles,
            ownerName = if (pending.isCollection) pending.ownerName else firstName ?: pending.ownerName,
            ownerPhone = if (pending.isCollection) pending.ownerPhone else allPhones.firstOrNull() ?: pending.ownerPhone,
            ownerPhones = (pending.ownerPhones + allPhones).distinct()
        )
    }

    private suspend fun openPendingPersonalFolder(pending: SmsPendingFolderImport, archiveId: Long?) {
        if (archiveId == null || pending.files.isEmpty()) {
            _state.update { it.copy(errorMessage = "تعذر تحديد أرشيف صاحب الهاتف.") }
            return
        }
        repository.mergeArchiveOwnerPhoneAliases(archiveId, pending.ownerPhones)
        pendingFolderImport = null
        _state.update { it.copy(
            pendingMatchingArchiveId = null,
            pendingMatchingArchiveName = null,
            pendingFolderOwnerLevel = 0,
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null,
            isInspectingFile = false,
            importStage = null,
            importProgressDone = 0,
            importProgressTotal = 0
        ) }
        selectArchive(archiveId)
        inspectImportsInternal(
            uris = pending.files.map { it.uri },
            archiveIdOverride = archiveId,
            collectionName = null,
            folderSegmentsByUri = pending.files.associate { it.uri.toString() to it.folderSegments },
            ownerOverridesByUri = pending.files.associate { it.uri.toString() to (it.ownerNameOverride to it.ownerPhoneOverride) },
            preSkippedFileIssues = pending.scanIssues
        )
        _state.update { it.copy(infoMessage = "تم التعرف على مجلد شخصي مباشر؛ لن يُنشأ مسار جماعي مكرر باسمه.") }
    }

    fun attachPendingFolderToExistingArchive() {
        val pending = pendingFolderImport ?: return
        val archiveId = pending.existingArchiveId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { openPendingPersonalFolder(pending, archiveId) }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر إلحاق المجلد بالأرشيف الموجود.") } }
        }
    }

    fun createSeparateArchiveForPendingFolder() {
        val pending = pendingFolderImport ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.createArchive(
                    name = SmsArchiveFilenameParser.archiveDisplayName(pending.ownerName, pending.ownerPhone),
                    folderUri = pending.rootUri.toString(),
                    ownerName = pending.ownerName,
                    ownerPhone = pending.ownerPhone,
                    ownerPhoneAliases = pending.ownerPhones
                )
            }.onSuccess { archiveId ->
                openPendingPersonalFolder(pending, archiveId)
            }.onFailure { error ->
                _state.update { it.copy(errorMessage = error.message ?: "تعذر إنشاء أرشيف مستقل لهذا الهاتف.") }
            }
        }
    }

    fun dismissPendingFolderArchiveChoice() {
        pendingFolderImport = null
        _state.update { it.copy(
            pendingMatchingArchiveId = null,
            pendingMatchingArchiveName = null,
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null,
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerLevel = 0
        ) }
    }


    fun importPendingFolderAsNewCollection(collectionName: String) {
        val pending = pendingFolderImport ?: return
        val state = _state.value
        val level = state.pendingFolderOwnerLevel
        val prepared = preparePendingFolderOwnerSelection(pending, level, state.pendingFolderOwnerGroups)
        pendingFolderImport = prepared
        val selectedCollectionName = collectionName.trim().ifBlank {
            pending.collectionName ?: prepared.files.firstOrNull()?.folderSegments?.firstOrNull() ?: "تفريغات"
        }
        val selectedCollectionId = pending.collectionId ?: pending.rootUri.toString()
        _state.update { it.copy(
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null,
            pendingFolderOwnerLevel = 0
        ) }

        if (level == 0 && !pending.isCollection) {
            if (prepared.existingArchiveName != null && prepared.existingArchiveId != null) {
                _state.update { it.copy(
                    pendingMatchingArchiveId = prepared.existingArchiveId,
                    pendingMatchingArchiveName = prepared.existingArchiveName,
                    infoMessage = "عُثر على أرشيف سابق لهذا الهاتف. اختر إلحاق التفريغات به أو إنشاء أرشيف مستقل."
                ) }
                return
            }
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    prepared.existingArchiveId ?: repository.createArchive(
                        name = SmsArchiveFilenameParser.archiveDisplayName(prepared.ownerName, prepared.ownerPhone),
                        folderUri = prepared.rootUri.toString(),
                        ownerName = prepared.ownerName,
                        ownerPhone = prepared.ownerPhone,
                        ownerPhoneAliases = prepared.ownerPhones
                    )
                }.onSuccess { archiveId -> openPendingPersonalFolder(prepared, archiveId) }
                    .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر إنشاء أرشيف صاحب الهاتف.") } }
            }
        } else {
            openPendingCollectionFolder(prepared, selectedCollectionName, selectedCollectionId)
        }
    }

    fun attachPendingFolderToExistingCollection(collectionName: String, collectionId: String) {
        val pending = pendingFolderImport ?: return
        val state = _state.value
        val prepared = preparePendingFolderOwnerSelection(
            pending,
            state.pendingFolderOwnerLevel,
            state.pendingFolderOwnerGroups
        )
        openPendingCollectionFolder(prepared, collectionName, collectionId)
    }

    private fun openPendingCollectionFolder(pending: SmsPendingFolderImport, collectionName: String, collectionId: String) {
        pendingFolderImport = null
        _state.update { it.copy(
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null,
            pendingFolderOwnerLevel = 0,
            isInspectingFile = false,
            importStage = null,
            importProgressDone = 0,
            importProgressTotal = 0
        ) }
        inspectImportsInternal(
            uris = pending.files.map { it.uri }, archiveIdOverride = null, collectionName = collectionName,
            collectionId = collectionId,
            folderSegmentsByUri = pending.files.associate { it.uri.toString() to it.folderSegments },
            ownerOverridesByUri = pending.files.associate { it.uri.toString() to (it.ownerNameOverride to it.ownerPhoneOverride) },
            preSkippedFileIssues = pending.scanIssues
        )
        _state.update { it.copy(infoMessage = "تم اختيار المسار «" + collectionName + "»؛ سيظل كل صاحب هاتف في أرشيف مستقل.") }
    }

    fun dismissPendingCollectionFolderChoice() {
        pendingFolderImport = null
        _state.update { it.copy(
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null,
            pendingFolderOwnerLevel = 0
        ) }
    }

    fun inspectImportTree(uri: Uri) {
        resetSmsTelemetry()
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        val archiveId = _state.value.selectedArchiveId ?: run {
            _state.update { it.copy(errorMessage = "اختر أرشيفاً أولاً لإضافة محتويات المجلد إليه.") }
            return
        }
        _state.update { it.copy(isInspectingFile = true, importProgressDone = 0, importProgressTotal = 0, importStage = "جاري فحص المجلد ومجلداته الفرعية…", errorMessage = null, infoMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                findSmsFilesInTree(uri) { stage ->
                    _state.update { state -> state.copy(importStage = stage) }
                }
            }.onSuccess { scan ->
                val files = scan.files
                if (files.isEmpty()) _state.update {
                    it.copy(
                        isInspectingFile = false,
                        importStage = null,
                        errorMessage = if (scan.issues.isEmpty()) "لم يُعثر على ملفات SMS مدعومة في المجلد المحدد." else "لم يُعثر على ملفات SMS؛ تعذر فحص بعض المجلدات. راجع التفاصيل.",
                        skippedFileIssues = scan.issues
                    )
                }
                else {
                    _state.update { it.copy(isInspectingFile = false, importStage = null, importProgressDone = 0, importProgressTotal = 0) }
                    inspectImportsInternal(
                    uris = files.map { it.uri },
                    archiveIdOverride = archiveId,
                    collectionName = null,
                    folderSegmentsByUri = files.associate { it.uri.toString() to it.folderSegments },
                    preSkippedFileIssues = scan.issues,
                    displayNamesByUri = files.associate { it.uri.toString() to it.fileName }
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(isInspectingFile = false, importStage = null, errorMessage = error.message ?: "تعذر قراءة محتويات المجلد.") }
            }
        }
    }

    /** Scans a selected folder and lets the user confirm owner levels before adding it to a collection. */
    fun inspectCollectionImportTree(uri: Uri, collectionName: String, collectionId: String?) {
        resetSmsTelemetry()
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        val cleanName = collectionName.trim()
        if (cleanName.isBlank()) {
            _state.update { it.copy(errorMessage = "اسم مسار الأرشفة مطلوب.") }
            return
        }
        if (_state.value.isImporting || _state.value.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال المهمة الحالية قبل إضافة مجلد آخر.") }
            return
        }
        pendingFolderImport = null
        _state.update { it.copy(
            isInspectingFile = true,
            importProgressDone = 0,
            importProgressTotal = 0,
            importStage = "جاري فحص المجلد ومجلداته الفرعية…",
            errorMessage = null,
            infoMessage = null,
            pendingCollectionFolderName = null,
            pendingCollectionFolderId = null,
            pendingFolderDisplayName = null,
            pendingFolderTargetCollectionName = null,
            pendingFolderOwnerOverrides = emptyMap(),
            pendingFolderOwnerGroups = emptyList(),
            selectedPendingFolderOwnerKey = null,
            pendingFolderOwnerLevel = 0
        ) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                findSmsFilesInTree(uri) { stage ->
                    _state.update { state -> state.copy(importStage = stage) }
                }
            }.onSuccess { scan ->
                val files = scan.files
                if (files.isEmpty()) {
                    _state.update { it.copy(
                        isInspectingFile = false,
                        importStage = null,
                        errorMessage = if (scan.issues.isEmpty()) "لم يُعثر على ملفات SMS مدعومة في المجلد المحدد." else "لم يُعثر على ملفات SMS؛ تعذر فحص بعض المجلدات. راجع التفاصيل.",
                        skippedFileIssues = scan.issues
                    ) }
                } else {
                    val pending = SmsPendingFolderImport(
                        rootUri = uri,
                        files = files,
                        ownerName = null,
                        ownerPhone = null,
                        ownerPhones = emptyList(),
                        existingArchiveId = null,
                        existingArchiveName = null,
                        isCollection = true,
                        collectionName = cleanName,
                        collectionId = collectionId ?: uri.toString(),
                        scanIssues = scan.issues
                    )
                    pendingFolderImport = pending
                    val groups = buildPendingFolderOwnerGroups(files, level = 0)
                    val folderRootName = files.firstOrNull()?.folderSegments?.firstOrNull()
                        ?: queryDocumentName(uri, DocumentsContract.getTreeDocumentId(uri))
                        ?: "المجلد المحدد"
                    _state.update { it.copy(
                        isInspectingFile = false,
                        importStage = null,
                        importProgressDone = 0,
                        importProgressTotal = 0,
                        pendingCollectionFolderName = folderRootName,
                        pendingCollectionFolderId = pending.collectionId,
                        pendingFolderIsPersonalArchive = false,
                        pendingFolderDisplayName = folderRootName,
                        pendingFolderTargetCollectionName = cleanName,
                        pendingFolderOwnerLevel = 0,
                        pendingFolderOwnerOverrides = emptyMap(),
                        pendingFolderOwnerGroups = groups,
                        selectedPendingFolderOwnerKey = groups.firstOrNull()?.key,
                        infoMessage = if (scan.issues.isEmpty()) {
                            "راجع أسماء أصحاب التفريغات ومستوى المجلد قبل إلحاق الملفات بالمسار المحدد."
                        } else {
                            "راجع أسماء أصحاب التفريغات؛ تعذر فحص بعض المجلدات الفرعية. راجع التفاصيل أدناه."
                        },
                        skippedFileIssues = scan.issues
                    ) }
                }
            }.onFailure { error ->
                _state.update { it.copy(isInspectingFile = false, importStage = null, errorMessage = error.message ?: "تعذر قراءة محتويات المجلد.") }
            }
        }
    }

    private fun findSmsFilesInTree(
        treeUri: Uri,
        onProgress: (String) -> Unit = {}
    ): SmsFolderScanResult {
        val scanStartedNanos = System.nanoTime()
        val result = ArrayList<SmsFolderImportFile>()
        val issues = ArrayList<String>()
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootName = runCatching { queryDocumentName(treeUri, rootDocumentId) }.getOrNull()
            ?: rootDocumentId.substringAfter('/').substringAfterLast(':').ifBlank { "تفريغات" }
        val pending = ArrayDeque<Pair<String, List<String>>>()
        val visited = HashSet<String>()
        var directoryLimitReached = false
        var lastProgressUpdateAtMs = 0L
        fun emitScanProgress(stage: String, force: Boolean = false) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (force || now - lastProgressUpdateAtMs >= 250L) {
                lastProgressUpdateAtMs = now
                onProgress(stage)
            }
        }
        emitScanProgress("بدء مسح مجلد SMS…", force = true)
        pending.addLast(rootDocumentId to listOf(rootName))

        while (pending.isNotEmpty() && visited.size < MAX_SMS_FOLDER_SCAN_DIRECTORIES) {
            val (parentId, parentSegments) = pending.removeFirst()
            if (!visited.add(parentId)) continue
            if (visited.size == 1 || visited.size % 4 == 0) {
                emitScanProgress("فحص المجلدات: ${visited.size} مجلد — اكتُشف ${result.size} ملف مرشح…")
            }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val cursorResult = runCatching {
                app.contentResolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE
                    ),
                    null, null, null
                ) ?: throw IllegalStateException("لم يُرجع مزود الملفات قائمة بالمحتويات.")
            }
            val cursor = cursorResult.getOrNull()
            if (cursor == null) {
                val error = cursorResult.exceptionOrNull()
                if (error is CancellationException || error is Error) throw error
                issues += "تعذر فحص المجلد «${parentSegments.joinToString(" / ")}»: ${error?.message ?: "تعذر فتح قائمة الملفات"}"
                continue
            }

            try {
                cursor.use { current ->
                    val idIndex = current.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIndex = current.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIndex = current.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIndex = current.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    var itemIndex = 0
                    while (current.moveToNext()) {
                        itemIndex++
                        try {
                            val id = current.getString(idIndex) ?: throw IllegalArgumentException("مستند بلا معرّف.")
                            val name = current.getString(nameIndex).orEmpty().ifBlank { "ملف بلا اسم" }
                            val mime = current.getString(mimeIndex).orEmpty()
                            val sizeBytes = if (sizeIndex >= 0 && !current.isNull(sizeIndex)) current.getLong(sizeIndex) else -1L
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (visited.size + pending.size < MAX_SMS_FOLDER_SCAN_DIRECTORIES) {
                                    pending.addLast(id to (parentSegments + name))
                                } else {
                                    directoryLimitReached = true
                                }
                            } else if (
                                SmsImportFilter.isExcludedFileName(name) ||
                                SmsArchiveFilenameParser.isExcludedNonSmsFileName(name)
                            ) {
                                // Filename-only exclusions are silent and happen before file-content I/O.
                            } else if (SmsStreamingReaderFactory.isSupportedExtension(name)) {
                                if (!isSmsFolderCandidateMetadataSupported(name, sizeBytes)) {
                                    issues += "$name: تم تخطي الملف قبل فتحه بسبب حجم صفري أو غير منطقي أو تجاوز الحد الآمن."
                                } else if (SmsStreamingReaderFactory.shouldSkipLegacyXls(name, ByteArray(0), sizeBytes)) {
                                    issues += "$name: تم تخطي ملف XLS القديم وفق حد الحجم الآمن."
                                } else {
                                    if (result.size >= MAX_SMS_FOLDER_SCAN_FILES) {
                                        throw IllegalStateException(
                                            "تجاوز المجلد حد 2,000 ملف مرشح؛ اختر مجلداً فرعياً أصغر حتى لا تُستورد بيانات ناقصة."
                                        )
                                    }
                                    result += SmsFolderImportFile(
                                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                                        folderSegments = parentSegments,
                                        fileName = name
                                    )
                                    emitScanProgress("فحص المجلدات: ${visited.size} — اكتُشف ${result.size} ملف مرشح…")
                                }
                            }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            if (error is IllegalStateException && error.message.orEmpty().startsWith("تجاوز المجلد حد")) throw error
                            issues += "تعذر قراءة عنصر رقم $itemIndex داخل «${parentSegments.joinToString(" / ")}»: ${error.message ?: error.javaClass.simpleName}"
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is IllegalStateException && error.message.orEmpty().startsWith("تجاوز المجلد حد")) throw error
                issues += "تعذرت متابعة قراءة المجلد «${parentSegments.joinToString(" / ")}»: ${error.message ?: error.javaClass.simpleName}"
            }
        }

        if (pending.isNotEmpty() || directoryLimitReached) {
            throw IllegalStateException("تجاوز المجلد حد 2,000 مجلد فرعي؛ اختر مستوى أعمق حتى لا تُهمل ملفات بصمت.")
        }
        emitScanProgress("اكتمل مسح المجلدات: ${result.size} ملفاً مرشحاً.", force = true)
        telemetryScanMs.addAndGet((System.nanoTime() - scanStartedNanos) / 1_000_000L)
        publishSmsTelemetry()
        return SmsFolderScanResult(result, issues.distinct().take(100))
    }

    private fun queryDocumentName(treeUri: Uri, documentId: String): String? {
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return app.contentResolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.trim()?.takeIf(String::isNotBlank) else null
        }
    }

    fun deleteArchive(archiveId: Long) {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) return
        val currentState = _state.value
        if (currentState.isImporting && currentState.selectedArchiveId == archiveId) {
            _state.update { it.copy(errorMessage = "لا يمكن حذف الأرشيف أثناء استيراد ملفاته.") }
            return
        }
        if (currentState.selectedArchiveId == archiveId) cleanupPendingPreviews(currentState)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.deleteArchive(archiveId) }
                .onSuccess {
                    if (_state.value.selectedArchiveId == archiveId) {
                        filesJob?.cancel()
                        _state.update {
                            it.copy(
                                selectedArchiveId = null,
                                selectedArchiveName = null,
                                preview = null,
                                queuedPreviews = emptyList(),
                                isInspectingFile = false,
                                files = emptyList(),
                                conversations = emptyList(),
                                messages = emptyList(),
                                selectedPeerPhone = null
                            )
                        }
                    }
                    _state.update { it.copy(infoMessage = "تم حذف الأرشيف ورسائله وملفاته المسجلة.") }
                }
                .onFailure { error -> _state.update { it.copy(errorMessage = error.message ?: "تعذر حذف الأرشيف.") } }
        }
    }

    fun inspectImport(uri: Uri) = inspectImports(listOf(uri))

    fun inspectImports(uris: List<Uri>, archiveIdOverride: Long? = null) =
        inspectImportsInternal(uris, archiveIdOverride, collectionName = null)

    /** Stages several exports that will be archived separately under one named collection. */
    fun inspectCollectionImports(uris: List<Uri>, collectionName: String, collectionId: String? = null) =
        inspectImportsInternal(uris, archiveIdOverride = null, collectionName = collectionName.trim(), collectionId = collectionId ?: ("manual:" + collectionName.trim().lowercase()))

    private fun inspectImportsInternal(
        uris: List<Uri>,
        archiveIdOverride: Long?,
        collectionName: String?,
        collectionId: String? = null,
        folderSegmentsByUri: Map<String, List<String>> = emptyMap(),
        ownerOverridesByUri: Map<String, Pair<String?, String?>> = emptyMap(),
        preSkippedFileIssues: List<String> = emptyList(),
        collectionNamesByUri: Map<String, String?> = emptyMap(),
        collectionIdsByUri: Map<String, String?> = emptyMap(),
        targetPeriodsByUri: Map<String, Pair<Int?, Int?>> = emptyMap(),
        batchFolderNumbersByUri: Map<String, Pair<Int, Int>> = emptyMap(),
        displayNamesByUri: Map<String, String> = emptyMap()
    ) {
        if (_state.value.isImporting || _state.value.isInspectingFile) {
            _state.update { it.copy(errorMessage = "انتظر اكتمال الاستيراد الحالي قبل إضافة ملفات جديدة.") }
            return
        }
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            _state.update { it.copy(errorMessage = "استيراد أرشيف الرسائل متاح للمالك فقط.") }
            return
        }
        val archiveId = archiveIdOverride ?: _state.value.selectedArchiveId
        if (uris.isEmpty()) {
            _state.update { it.copy(errorMessage = "حدد ملف SMS واحداً على الأقل.") }
            return
        }
        if (folderSegmentsByUri.isEmpty() && preSkippedFileIssues.isEmpty()) resetSmsTelemetry()
        viewModelScope.launch {
            // Resolve only document metadata first. Excluded names never reach content
            // prechecks, openInputStream, staging, hashing, or the skipped-file counters.
            val discoveryStartedNanos = System.nanoTime()
            val indexedUris = SmsArchivePrecheck.mapOrderedWithLimit(
                items = uris.distinct().mapIndexed { index, uri -> IndexedValue(index, uri) },
                maxParallelism = 4,
                dispatcher = Dispatchers.IO
            ) { item ->
                val key = item.value.toString()
                val metadata = runCatching { queryDocumentMetadata(item.value) }
                    .getOrDefault(SmsDocumentMetadata(null, -1L))
                val displayName = displayNamesByUri[key]?.takeIf(String::isNotBlank)
                    ?: metadata.displayName?.takeIf(String::isNotBlank)
                    ?: item.value.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
                    ?: "ملف ${item.index + 1}"
                if (SmsImportFilter.isExcludedFileName(displayName)) {
                    null
                } else {
                    IndexedValue(item.index, Triple(item.value, displayName, metadata.sizeBytes))
                }
            }.filterNotNull()
            val discoveryElapsedMs = (System.nanoTime() - discoveryStartedNanos) / 1_000_000L
            telemetryScanMs.addAndGet(discoveryElapsedMs)
            publishSmsTelemetry()
            Log.i(
                "SmsArchiveImportMetrics",
                "phase=discovery inputFiles=${uris.size} eligibleFiles=${indexedUris.size} " +
                    "excludedByName=${(uris.distinct().size - indexedUris.size).coerceAtLeast(0)} elapsedMs=$discoveryElapsedMs"
            )

            cleanupPendingPreviews(_state.value)
            val stagedPreviews = ArrayList<SmsArchiveImportPreview>(minOf(indexedUris.size, MAX_SMS_IMPORT_ACCEPTED_FILES))
            _state.update {
                it.copy(
                    isInspectingFile = true,
                    selectedCollectionName = collectionName ?: it.selectedCollectionName,
                    selectedCollectionId = collectionId ?: it.selectedCollectionId,
                    errorMessage = null,
                    infoMessage = null,
                    preview = null,
                    queuedPreviews = emptyList(),
                    skippedFileIssues = preSkippedFileIssues.distinct().take(100),
                    skippedFileCount = 0,
                    importedFileCount = 0,
                    importProgressDone = 0,
                    importProgressTotal = 0
                )
            }
            try {
                if (indexedUris.isEmpty()) {
                    _state.update {
                        it.copy(
                            isInspectingFile = false,
                            importStage = null,
                            infoMessage = "لم يتم العثور على ملفات SMS قابلة للاستيراد.",
                            skippedFileIssues = preSkippedFileIssues.distinct().take(100),
                            skippedFileCount = 0
                        )
                    }
                    if (clearArchiveScreenWhenIdle) {
                        clearArchiveScreenWhenIdle = false
                        clearArchiveScreenStateOnExit()
                    }
                    return@launch
                }

                val skippedIssues = preSkippedFileIssues.toMutableList()
                var skippedFileCount = 0
                var acceptedLimitSkippedCount = 0
                var stagingBudgetSkippedCount = 0
                val acceptedPreviewSlots = SmsArchiveAcceptedPreviewSlots(MAX_SMS_IMPORT_ACCEPTED_FILES)
                // StorageManager includes cache space Android can reclaim for this app.
                // Use StatFs only as a compatibility fallback on API 24–25 or if the system
                // storage query is unavailable; never use File.usableSpace for allocation decisions.
                val allocatableStagingBytes = withContext(Dispatchers.IO) {
                    querySmsStagingAllocatableBytes()
                }
                val stagingByteBudget = SmsArchiveStagingByteBudget(
                    calculateSmsStagingBudgetLimitBytes(allocatableStagingBytes)
                )
                // ContentResolver / DocumentsProvider is deliberately limited to two
                // simultaneous stream copies. Preview parsing runs locally after the permit is released.
                val safStagingSemaphore = Semaphore(2)
                data class InspectionOutcome(
                    val displayName: String,
                    val attempt: Result<SmsArchiveImportPreview?>
                )

                val completedCount = AtomicInteger(0)
                val lastProgressUpdate = AtomicLong(android.os.SystemClock.elapsedRealtime())
                val fileNumberBySourceIndex = indexedUris.mapIndexed { position, item ->
                    item.index to (position + 1)
                }.toMap()
                val activeInspections = ConcurrentHashMap<Int, String>()
                val targetYearAtStart = _state.value.targetArchiveYear
                val targetMonthAtStart = _state.value.targetArchiveMonth
                val outcomes = SmsArchivePrecheck.mapOrderedWithLimit(
                    items = indexedUris,
                    maxParallelism = 4,
                    dispatcher = Dispatchers.IO
                ) { item ->
                    val uri = item.value.first
                    val displayName = item.value.second
                    val sourceSizeBytes = item.value.third
                    val fileNumber = fileNumberBySourceIndex[item.index] ?: (completedCount.get() + 1)
                    val key = uri.toString()
                    val perUriCollectionName = if (collectionNamesByUri.containsKey(key)) collectionNamesByUri[key] else collectionName
                    val perUriCollectionId = if (collectionIdsByUri.containsKey(key)) collectionIdsByUri[key] else collectionId
                    val hasExplicitTargetPeriod = targetPeriodsByUri.containsKey(key)
                    val targetPeriod = targetPeriodsByUri[key]

                    activeInspections[fileNumber] = displayName
                    fun activeLabel(): String? = activeInspections.entries.minByOrNull { it.key }?.let {
                        "جاري فحص الملف ${it.key} من ${indexedUris.size}: ${it.value}"
                    }
                    telemetryCurrentFile.set(activeLabel())
                    publishSmsTelemetry()
                    _state.update { state ->
                        state.copy(
                            importProgressDone = completedCount.get().toLong(),
                            importProgressTotal = indexedUris.size.toLong(),
                            importStage = activeLabel() ?: "جاري فحص الملف $fileNumber من ${indexedUris.size}: $displayName"
                        )
                    }

                    val attempt: Result<SmsArchiveImportPreview?> = try {
                        Result.success(
                            stageAndInspect(
                                uri,
                                archiveId,
                                perUriCollectionName,
                                folderSegmentsByUri[key],
                                perUriCollectionId,
                                ownerOverridesByUri[key],
                                if (hasExplicitTargetPeriod) targetPeriod?.first else targetYearAtStart,
                                if (hasExplicitTargetPeriod) targetPeriod?.second else targetMonthAtStart,
                                batchFolderNumbersByUri[key]?.first,
                                batchFolderNumbersByUri[key]?.second,
                                displayName,
                                acceptedPreviewSlots,
                                stagingByteBudget,
                                sourceSizeBytes,
                                safStagingSemaphore
                            )
                        )
                    } catch (timeout: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        Result.failure(SmsArchiveFileStagingTimeoutException(displayName))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Result.failure(error)
                    } finally {
                        activeInspections.remove(fileNumber)
                    }

                    val completed = completedCount.incrementAndGet()
                    val active = activeLabel()
                    telemetryCurrentFile.set(active)
                    publishSmsTelemetry()
                    val now = android.os.SystemClock.elapsedRealtime()
                    val previous = lastProgressUpdate.get()
                    val publishProgress = completed == indexedUris.size ||
                        (now - previous >= 150L && lastProgressUpdate.compareAndSet(previous, now))
                    if (publishProgress) {
                        _state.update { state ->
                            state.copy(
                                importProgressDone = completed.toLong(),
                                importProgressTotal = indexedUris.size.toLong(),
                                importStage = active ?: if (completed < indexedUris.size) {
                                    "جاري فحص الملفات المتبقية…"
                                } else {
                                    "اكتمل فحص $completed من ${indexedUris.size}: $displayName"
                                }
                            )
                        }
                    }
                    InspectionOutcome(displayName, attempt)
                }
                val fatalFailure = outcomes.asSequence()
                    .mapNotNull { it.attempt.exceptionOrNull() }
                    .firstOrNull { it is CancellationException || it is Error }
                if (fatalFailure != null) {
                    outcomes.mapNotNull { it.attempt.getOrNull() }
                        .filterNotNull()
                        .forEach { preview ->
                            runCatching { File(preview.stagedFilePath).delete() }
                                .fold(onSuccess = {}, onFailure = {})
                        }
                    throw fatalFailure
                }

                // mapOrderedWithLimit returns in source order regardless of completion order.
                outcomes.forEach { outcome ->
                    val failure = outcome.attempt.exceptionOrNull()
                    when {
                        failure != null -> {
                            skippedFileCount++
                            when (failure) {
                                is SmsArchiveAcceptedFileLimitException -> acceptedLimitSkippedCount++
                                is SmsArchiveStagingBudgetExceededException -> stagingBudgetSkippedCount++
                                is SmsArchiveTemplateRejectedException,
                                is SmsArchiveFileMetadataRejectedException ->
                                    skippedIssues += failure.message ?: outcome.displayName
                                else -> skippedIssues += "${outcome.displayName}: تعذر فتح الملف أو تحليله — ${failure.message ?: failure.javaClass.simpleName}"
                            }
                        }
                        outcome.attempt.getOrNull() != null ->
                            stagedPreviews.add(requireNotNull(outcome.attempt.getOrNull()))
                        else -> {
                            skippedFileCount++
                            skippedIssues += "${outcome.displayName}: لم يُعثر على ورقة SMS قابلة للقراءة أو التعيين."
                        }
                    }
                }
                telemetryPreviewAcceptedFiles.set(stagedPreviews.size)
                telemetryPreviewCandidateFiles.set(indexedUris.size)
                publishSmsTelemetry()
                if (acceptedLimitSkippedCount > 0) {
                    skippedIssues += "تم بلوغ حد 500 ملف SMS صالح؛ تم تخطي ${acceptedLimitSkippedCount} ملفات إضافية دون نسخها إلى التخزين المؤقت."
                }
                if (stagingBudgetSkippedCount > 0) {
                    skippedIssues += "تم تخطي ${stagingBudgetSkippedCount} ملفات لأن مساحة التخزين المتاحة لم تسمح بنسخها بأمان."
                }
                _state.update {
                    it.copy(
                        preview = stagedPreviews.firstOrNull(),
                        queuedPreviews = stagedPreviews.drop(1),
                        autoImportQueue = stagedPreviews.size > 1,
                        isInspectingFile = false,
                        skippedFileIssues = skippedIssues.distinct().take(100),
                        skippedFileCount = skippedFileCount,
                        infoMessage = buildString {
                            append("نتيجة فحص ملفات SMS: نجح ${stagedPreviews.size} ملفاً، وتم تخطي ${skippedFileCount} ملفاً من أصل ${indexedUris.size}. ")
                            if (preSkippedFileIssues.isNotEmpty()) {
                                append("تعذر فحص ${preSkippedFileIssues.size} مجلداً أو عنصراً أثناء مسح الشجرة. ")
                            }
                            if (stagedPreviews.isEmpty()) {
                                append("لم يتم العثور على ملفات SMS قابلة للاستيراد؛ راجع أسماء الملفات وأسباب التخطي أدناه.")
                            } else {
                                append(if (stagedPreviews.size == 1) "راجع تعيين الأعمدة قبل بدء الاستيراد."
                                    else "راجع التعيين؛ ستُعالج الملفات السليمة بالتتابع مع عزل هوية كل ملف. ")
                            }
                            val unknownIdentity = stagedPreviews.count { it.ownerName.isNullOrBlank() && it.ownerPhone.isNullOrBlank() }
                            val nameOnly = stagedPreviews.count { !it.ownerName.isNullOrBlank() && it.ownerPhone.isNullOrBlank() }
                            if (unknownIdentity > 0) append("تنبيه: تعذر استخراج اسم أو رقم صاحب الهاتف من اسم ${unknownIdentity} ملف؛ سيسمح بالاستيراد باسم الملف نفسه دون إسناد رقم. ")
                            if (nameOnly > 0) append("تم التعرف على اسم دون رقم في ${nameOnly} ملف؛ يمكن الاستيراد وربط الرسائل بالاسم فقط. ")
                        }
                    )
                }

                // A route exit during inspection must discard staged previews; no worker
                // owns them yet, even when the inspected batch was marked for auto-queue.
                if (clearArchiveScreenWhenIdle) {
                    clearArchiveScreenWhenIdle = false
                    clearArchiveScreenStateOnExit()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.IO) {
                    stagedPreviews.forEach { preview -> runCatching { File(preview.stagedFilePath).delete() }.fold(onSuccess = {}, onFailure = {}) }
                }
                _state.update { it.copy(isInspectingFile = false, errorMessage = error.message ?: "تعذر تحليل ملفات SMS المحددة.") }
            }
        }
    }

    private suspend fun stageAndInspect(
        uri: Uri,
        archiveId: Long?,
        collectionName: String? = null,
        ownerFolderSegments: List<String>? = null,
        collectionId: String? = null,
        ownerOverride: Pair<String?, String?>? = null,
        archiveYear: Int? = null,
        archiveMonth: Int? = null,
        batchFolderNumber: Int? = null,
        batchFolderCount: Int? = null,
        displayNameOverride: String? = null,
        acceptedPreviewSlots: SmsArchiveAcceptedPreviewSlots? = null,
        stagingByteBudget: SmsArchiveStagingByteBudget? = null,
        sourceSizeBytes: Long = -1L,
        stagingSemaphore: Semaphore
    ): SmsArchiveImportPreview? {
        val name = displayNameOverride ?: queryDisplayName(uri) ?: "sms-export"
        val fileStartedNanos = System.nanoTime()
        val metadataPrecheckStartedNanos = System.nanoTime()
        val maxBytes = if (name.endsWith(".xls", ignoreCase = true)) {
            MAX_SMS_LEGACY_XLS_BYTES
        } else {
            MAX_SMS_STAGED_FILE_BYTES
        }
        val metadataAccepted = isSmsFolderCandidateMetadataSupported(name, sourceSizeBytes)
        val metadataRejectionReason = when {
            SmsArchiveFilenameParser.isExcludedNonSmsFileName(name) ->
                "اسم الملف مستبعد مسبقاً من أرشيف SMS."
            !SmsStreamingReaderFactory.isSupportedExtension(name) ->
                "امتداد الملف غير مدعوم لأرشيف SMS."
            sourceSizeBytes == 0L ->
                "حجم الملف صفر بايت."
            sourceSizeBytes > maxBytes ->
                "حجم الملف المعلن ${sourceSizeBytes} بايت يتجاوز الحد ${maxBytes} بايت."
            else -> null
        }
        val precheckElapsedMs = (System.nanoTime() - metadataPrecheckStartedNanos) / 1_000_000L
        telemetryPrecheckMs.addAndGet(precheckElapsedMs)
        publishSmsTelemetry()
        if (!metadataAccepted) {
            throw SmsArchiveFileMetadataRejectedException(
                name,
                metadataRejectionReason ?: "فشل تحقق امتداد/حجم الملف."
            )
        }

        runCatching {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.fold(onSuccess = {}, onFailure = {})

        var stagedFile: File? = null
        var stagedHash: String? = null
        var retainedForWorker = false
        var reservedStagingBytes = 0L
        var acceptedSlotReserved = false
        var peekInspection: SmsTemplatePeekInspection? = null
        var stagingCopyElapsedMs = 0L
        var stagingOpenElapsedMs = 0L
        var stagingQueueWaitMs = 0L
        var localInspectionElapsedMs = 0L
        var previewElapsedMs = 0L
        var previewStartedNanos = 0L
        var previewInspectionMode = "not_started"
        var previewSampleRows = 0
        var previewFallbackDiagnostic: String? = null

        return try {
            val stagingDirectory = File(app.filesDir, "sms-archive-staging").apply { mkdirs() }
            val staged = File(stagingDirectory, UUID.randomUUID().toString() + "-" + safeFileName(name))
            stagedFile = staged

            // Metadata-only precheck above: no ZIP/XML reader receives a SAF stream.
            // Copy the URI exactly once, close it, then inspect the seekable local file.
            val stageResult = SmsSafStagingCopy.stageAndInspect(
                semaphore = stagingSemaphore,
                openInputStream = {
                    runInterruptible(Dispatchers.IO) {
                        app.contentResolver.openInputStream(uri)
                    }
                },
                destination = staged,
                maxBytes = maxBytes,
                openTimeoutMs = SmsSafStagingCopy.DEFAULT_OPEN_TIMEOUT_MS,
                copyTimeoutMs = SmsSafStagingCopy.DEFAULT_COPY_TIMEOUT_MS,
                reserveAdditionalBytes = { bytes ->
                    if (stagingByteBudget != null && !stagingByteBudget.tryReserve(bytes)) {
                        throw SmsArchiveStagingBudgetExceededException()
                    }
                    reservedStagingBytes += bytes
                },
                inspectStaged = { localFile ->
                    val inspectionStartedNanos = System.nanoTime()
                    try {
                        withTimeoutOrNull(3_000L) {
                            runInterruptible(Dispatchers.IO) {
                                SmsTemplatePeek.inspectWithSnapshot(name, localFile)
                            }
                        } ?: SmsTemplatePeekInspection(
                            result = SmsTemplatePeekResult.NO_MATCH,
                            rejectionReason = "تجاوز الفحص المحلي مهلة 3 ثوانٍ؛ تم تخطي الملف بأمان."
                        )
                    } finally {
                        localInspectionElapsedMs =
                            (System.nanoTime() - inspectionStartedNanos) / 1_000_000L
                    }
                }
            )
            val copyResult = stageResult.copy
            peekInspection = stageResult.inspection
            stagingCopyElapsedMs = copyResult.copyElapsedMs
            stagingOpenElapsedMs = copyResult.openElapsedMs
            stagingQueueWaitMs = copyResult.queueWaitMs
            stagedHash = copyResult.sha256
            telemetryLocalInspectMs.addAndGet(localInspectionElapsedMs)
            telemetryStageOpenMs.addAndGet(stagingOpenElapsedMs)
            telemetryStageQueueWaitMs.addAndGet(stagingQueueWaitMs)
            telemetryCopyMs.addAndGet(stagingCopyElapsedMs)
            publishSmsTelemetry()

            val hash = requireNotNull(stagedHash) { "تعذر حساب بصمة ملف SMS." }
            val fallbackDisplayName = SmsArchiveFilenameParser.fallbackDisplayName(name)
            val ownerSuggestion = if (ownerFolderSegments.isNullOrEmpty()) {
                SmsArchiveFilenameParser.parse(name)
            } else {
                SmsArchiveFilenameParser.mergeFolderIdentity(
                    name,
                    OwnerFolderNameResolver.resolveIdentity(ownerFolderSegments, name)
                )
            }
            val archive = archiveId?.let { repository.getArchive(it) }

            // The one content inspection now runs from the local seekable file and is
            // counted as part of Preview, never as a second SAF precheck pass.
            previewStartedNanos = System.nanoTime()

            if (peekInspection?.result == com.example.domain.sms.SmsTemplatePeekResult.NO_MATCH) {
                throw SmsArchiveTemplateRejectedException(
                    name,
                    requireNotNull(peekInspection).diagnosticSummary()
                )
            }

            if (acceptedPreviewSlots != null) {
                if (!acceptedPreviewSlots.tryReserve()) {
                    throw SmsArchiveAcceptedFileLimitException()
                }
                acceptedSlotReserved = true
            }

            val reusablePeekSample = SmsArchivePrecheck.matchedPreviewSample(peekInspection)
            previewInspectionMode = if (reusablePeekSample != null) {
                "staged_seekable_snapshot"
            } else {
                "strict_staged_reader_fallback"
            }

            val sampleData = reusablePeekSample ?: run {
                if (peekInspection?.result == com.example.domain.sms.SmsTemplatePeekResult.NO_MATCH) {
                    null
                } else {
                    SmsStreamingReaderFactory.open(staged, app.cacheDir, previewMode = true).use { reader ->
                        val sheets = reader.sheets()
                        if (sheets.isEmpty()) {
                            previewFallbackDiagnostic = "لم يُعثر على أوراق في workbook.xml."
                            return@use null
                        }
                        if (sheets.size > 8) {
                            previewFallbackDiagnostic = "عدد الأوراق " + sheets.size + " يتجاوز الحد الآمن 8."
                            return@use null
                        }

                        val inspectedSheets = sheets.map { sheet ->
                            val rows = reader.readSampleRows(sheet, 60)
                            val detection = SmsColumnDetector.detect(rows)
                            val headerRow = detection.headerRowNumber
                            val isSms = headerRow != null &&
                                headerRow <= 200L &&
                                SmsTemplatePeek.matchesStrictSmsTemplate(name, rows)
                            Triple(sheet, rows, isSms)
                        }
                        val smsSheets = inspectedSheets.filter { it.third }
                        val populatedNonSmsSheets = inspectedSheets.filter { !it.third && it.second.isNotEmpty() }
                        previewFallbackDiagnostic = inspectedSheets.joinToString(" | ") { item ->
                            val sheet = item.first
                            val rows = item.second
                            val detection = SmsColumnDetector.detect(rows)
                            val status = when {
                                item.third -> "SMS صالح"
                                rows.isEmpty() -> "فارغة"
                                else -> "غير مطابقة"
                            }
                            sheet.name + "[" + sheet.entryPath +
                                "; صفوف=" + rows.size +
                                "; أول ترويسة=" + (detection.headerRowNumber?.toString() ?: "غير موجودة") +
                                "; " + status + "]"
                        } + when {
                            smsSheets.size > 1 -> " — أكثر من ورقة SMS مطابقة."
                            smsSheets.isEmpty() -> " — لا توجد ورقة تطابق أحد قوالب SMS السبعة."
                            populatedNonSmsSheets.isNotEmpty() -> " — توجد أوراق إضافية غير فارغة لا تطابق SMS."
                            else -> ""
                        }
                        if (smsSheets.size != 1 || populatedNonSmsSheets.isNotEmpty()) {
                            return@use null
                        }
                        val matched = smsSheets.single()
                        Triple(
                            matched.first.name,
                            matched.first.entryPath.takeIf {
                                name.substringAfterLast('.', "").lowercase() in setOf("xlsx", "xlsm", "xls")
                            },
                            matched.second
                        )
                    }
                }
            }
            if (sampleData == null) {
                val detail = previewFallbackDiagnostic
                    ?: peekInspection?.diagnosticSummary()
                    ?: "لم تُنتج المعاينة المحلية أي ورقة قابلة للتعيين."
                throw SmsArchiveTemplateRejectedException(name, detail)
            }

            previewSampleRows = sampleData.third.size
            val sheetName = sampleData.first
            val sheetEntryPath = sampleData.second
            val sample = sampleData.third
            val classification = SheetContentClassifier.classifySmsSheet(
                sample.map { it.cells },
                fileName = name,
                sheetName = sheetName
            )
            if (classification.type != SheetContentType.SMS) {
                throw SmsArchiveTemplateRejectedException(
                    name,
                    "تعذر تصنيف عينة الورقة " + sheetName + " كقالب SMS. " +
                        (peekInspection?.diagnosticSummary() ?: "")
                )
            }
            val detected = SmsColumnDetector.detect(sample)
            val auto = detected.mapping ?: throw SmsArchiveTemplateRejectedException(
                name,
                "لم ينتج صف الترويسة في الورقة " + sheetName + " تعيين أعمدة صالحاً. " +
                    (peekInspection?.diagnosticSummary() ?: "")
            )
            val drafts = listOf(
                SmsSheetMappingDraft(
                    sheetName = sheetName,
                    sheetEntryPath = sheetEntryPath,
                    headers = detected.headers,
                    include = true,
                    hasHeaderRow = detected.hasHeaderRow,
                    headerRowNumber = detected.headerRowNumber ?: sample.firstOrNull()?.rowNumber ?: 1L,
                    senderColumn = auto.senderColumn,
                    receiverColumn = auto.receiverColumn,
                    senderNameColumn = auto.senderNameColumn,
                    receiverNameColumn = auto.receiverNameColumn,
                    bodyColumn = auto.bodyColumn,
                    dateColumn = auto.dateColumn,
                    timeColumn = auto.timeColumn,
                    peerPhoneColumn = auto.peerPhoneColumn,
                    directionColumn = auto.directionColumn,
                    peerNameColumn = auto.peerNameColumn,
                    receivedTimestampColumn = auto.receivedTimestampColumn,
                    sentTimestampColumn = auto.sentTimestampColumn,
                    receivedTimeColumn = auto.receivedTimeColumn,
                    sentTimeColumn = auto.sentTimeColumn,
                    messageIdColumn = detected.messageIdCandidates.firstOrNull(),
                    serviceCenterColumn = detected.serviceCenterCandidates.firstOrNull(),
                    requiresOwnerPhone = detected.requiresOwnerPhone,
                    requiresOwnerPhoneForDirection = detected.requiresOwnerPhoneForDirection,
                    requiresOwnerPhoneForTimestampSelection = detected.requiresOwnerPhoneForTimestampSelection
                )
            )
            previewElapsedMs = (System.nanoTime() - previewStartedNanos) / 1_000_000L
            val resolvedOwnerName = ownerOverride?.first?.trim()?.takeIf(String::isNotBlank)
                ?: ownerSuggestion.ownerName ?: archive?.ownerName ?: fallbackDisplayName
            val resolvedOwnerPhone = ownerOverride?.second?.takeIf(String::isNotBlank)
                ?: ownerSuggestion.ownerPhone ?: archive?.ownerPhone
            val ownerFolderKey = collectionName?.takeIf(String::isNotBlank)?.let {
                collectionId?.takeIf(String::isNotBlank)?.let { id ->
                    OwnerFolderNameResolver.identityFolderKey(ownerFolderSegments.orEmpty(), id)
                }
            }
            val preview = SmsArchiveImportPreview(
                fileName = name,
                stagedFilePath = staged.absolutePath,
                contentHash = hash,
                sheets = drafts,
                ownerName = resolvedOwnerName,
                ownerPhone = resolvedOwnerPhone,
                ownerPhones = (ownerSuggestion.ownerPhones + listOfNotNull(archive?.ownerPhone)).distinct(),
                fallbackDisplayName = fallbackDisplayName,
                collectionName = collectionName?.takeIf(String::isNotBlank),
                collectionId = collectionId?.takeIf(String::isNotBlank),
                ownerFolderKey = ownerFolderKey,
                primaryPhoneFromFile = ownerSuggestion.primaryPhoneFromFile && ownerSuggestion.ownerPhone != null,
                allowNameOnlyReuse = ownerFolderKey == null,
                requiresOwnerName = false,
                resolveOwnerArchiveIndependently = archiveId == null && collectionName.isNullOrBlank(),
                archiveYear = archiveYear,
                archiveMonth = archiveMonth,
                batchFolderNumber = batchFolderNumber,
                batchFolderCount = batchFolderCount
            )
            retainedForWorker = true
            preview
        } finally {
            if (previewStartedNanos != 0L) {
                if (previewElapsedMs == 0L) {
                    previewElapsedMs = (System.nanoTime() - previewStartedNanos) / 1_000_000L
                }
                telemetryPreviewMs.addAndGet(previewElapsedMs)
            }
            publishSmsTelemetry()
            Log.i(
                "SmsArchiveImportMetrics",
                "phase=file_inspection format=" + name.substringAfterLast('.', "").lowercase() + " " +
                    "providerOpenMs=" + stagingOpenElapsedMs + " providerQueueWaitMs=" + stagingQueueWaitMs + " " +
                    "metadataPrecheckMs=" + precheckElapsedMs + " localInspectMs=" + localInspectionElapsedMs + " " +
                    "stagingCopyMs=" + stagingCopyElapsedMs + " stagedBytes=" + (stagedFile?.length() ?: 0L) + " " +
                    "precheckResult=" + (peekInspection?.result?.name ?: "NONE") + " " +
                    "sheetDiagnostics=" + (peekInspection?.diagnosticSummary()?.take(1_000) ?: "—") + " " +
                    "previewMode=" + previewInspectionMode + " previewSampleRows=" + previewSampleRows + " " +
                    "previewMs=" + previewElapsedMs + " wallMs=" + ((System.nanoTime() - fileStartedNanos) / 1_000_000L)
            )
            if (!retainedForWorker) {
                val deleted = stagedFile?.delete() ?: true
                if (deleted) stagingByteBudget?.release(reservedStagingBytes)
                if (acceptedSlotReserved) acceptedPreviewSlots?.release()
            }
        }
    }

    fun updateOwnerIdentity(name: String, phone: String) {
        _state.update { current ->
            val perFileIdentity = current.preview?.collectionName != null ||
                current.preview?.resolveOwnerArchiveIndependently == true
            val preview = current.preview
            val changedPrimary = preview != null && phone.trim() != preview.ownerPhone.orEmpty()
            val normalizedPhone = PhoneNormalizer.normalize(phone, "YE")
                .takeIf { it.isValid }?.normalizedPhone
            val updatedPhones = when {
                preview == null -> emptyList()
                normalizedPhone != null -> (listOf(normalizedPhone) + preview.ownerPhones).distinct()
                else -> preview.ownerPhones
            }
            val updatedAliasText = when {
                preview == null -> ""
                normalizedPhone != null && changedPrimary ->
                    updatedPhones.filterNot { it == normalizedPhone }.joinToString(" - ")
                phone.isBlank() && changedPrimary ->
                    updatedPhones.joinToString(" - ")
                else -> preview.ownerPhoneAliasesText
            }
            current.copy(
                preview = preview?.copy(
                    ownerName = name,
                    ownerPhone = phone,
                    ownerPhones = updatedPhones,
                    ownerPhoneAliasesText = updatedAliasText,
                    primaryPhoneFromFile = if (changedPrimary) false else preview.primaryPhoneFromFile
                ),
                // In a multi-handset collection, a manual fix must never leak into other files.
                queuedPreviews = if (perFileIdentity) current.queuedPreviews else current.queuedPreviews.map { queued ->
                    queued.copy(
                        ownerName = queued.ownerName ?: name.takeIf(String::isNotBlank),
                        ownerPhone = queued.ownerPhone ?: phone.takeIf(String::isNotBlank)
                    )
                }
            )
        }
    }

    fun updateOwnerPhoneAliases(value: String) {
        _state.update { current ->
            val preview = current.preview ?: return@update current
            val primary = PhoneNormalizer.normalize(preview.ownerPhone.orEmpty(), "YE")
                .takeIf { it.isValid }?.normalizedPhone
            val aliases = value.split(Regex("""[,;،|\n]|\s*-\s*"""))
                .map(String::trim)
                .filter(String::isNotBlank)
                .mapNotNull { raw ->
                    PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone
                }
                .filterNot { it == primary }
                .distinct()
            current.copy(preview = preview.copy(
                ownerPhoneAliasesText = value,
                ownerPhones = (listOfNotNull(primary) + aliases).distinct()
            ))
        }
    }

    private fun smsTemplateKey(sheet: SmsSheetMappingDraft): String? {
        if (!sheet.hasHeaderRow || sheet.headers.isEmpty()) return null
        return sheet.headers.joinToString("|") {
            com.example.domain.normalization.ArabicNormalizer.normalize(it).replace(" ", "").trim()
        }
    }

    fun updateSheetColumn(sheetName: String, role: SmsColumnRole, index: Int?) {
        _state.update { current ->
            val sourcePreview = current.preview?.takeIf { preview -> preview.sheets.any { it.sheetName == sheetName } }
                ?: current.queuedPreviews.firstOrNull { preview -> preview.sheets.any { it.sheetName == sheetName } }
                ?: return@update current
            val source = sourcePreview.sheets.first { it.sheetName == sheetName }
            val sourcePath = sourcePreview.stagedFilePath
            val key = smsTemplateKey(source)
            fun apply(preview: SmsArchiveImportPreview) = preview.copy(sheets = preview.sheets.map { sheet ->
                val sameModel = key != null && smsTemplateKey(sheet) == key
                val sameSourceSheet = preview.stagedFilePath == sourcePath && sheet.sheetName == sheetName
                if (sameModel || sameSourceSheet) sheet.withColumn(role, index) else sheet
            })
            current.copy(preview = current.preview?.let(::apply), queuedPreviews = current.queuedPreviews.map(::apply))
        }
    }

    fun setSheetIncluded(sheetName: String, included: Boolean) {
        _state.update { current ->
            val sourcePreview = current.preview?.takeIf { preview -> preview.sheets.any { it.sheetName == sheetName } }
                ?: current.queuedPreviews.firstOrNull { preview -> preview.sheets.any { it.sheetName == sheetName } }
                ?: return@update current
            val source = sourcePreview.sheets.first { it.sheetName == sheetName }
            val sourcePath = sourcePreview.stagedFilePath
            val key = smsTemplateKey(source)
            fun apply(preview: SmsArchiveImportPreview) = preview.copy(sheets = preview.sheets.map { sheet ->
                val sameModel = key != null && smsTemplateKey(sheet) == key
                val sameSourceSheet = preview.stagedFilePath == sourcePath && sheet.sheetName == sheetName
                if (sameModel || sameSourceSheet) sheet.copy(include = included) else sheet
            })
            current.copy(preview = current.preview?.let(::apply), queuedPreviews = current.queuedPreviews.map(::apply))
        }
    }

    fun setExcludeKnownCarriers(value: Boolean) {
        _state.update { it.copy(excludeKnownCarriers = value) }
        app.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_EXCLUDE_CARRIERS, value) }
    }

    fun setExcludeAdvertisements(value: Boolean) {
        _state.update { it.copy(excludeAdvertisements = value) }
        app.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_EXCLUDE_ADVERTISEMENTS, value) }
    }

    fun setExcludeMissedCallNotifications(value: Boolean) {
        _state.update { it.copy(excludeMissedCallNotifications = value) }
        app.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_EXCLUDE_MISSED_CALL_NOTICES, value) }
    }

    fun setAllowedSendersText(value: String) {
        _state.update { it.copy(allowedSendersText = value) }
        app.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE)
            .edit { putString(KEY_ALLOWED_SENDERS, value) }
    }

    fun setAllowedPhrasesText(value: String) {
        _state.update { it.copy(allowedPhrasesText = value) }
        app.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE)
            .edit { putString(KEY_ALLOWED_PHRASES, value) }
    }

    private fun splitFilterList(value: String): List<String> =
        value.lines()
            .flatMap { line -> line.split(',', ';') }
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()

    fun selectQueuedPreview(index: Int) {
        val current = _state.value
        val active = current.preview ?: return
        if (index !in current.queuedPreviews.indices || current.isImporting) return
        val queued = current.queuedPreviews.toMutableList()
        val selected = queued[index]
        queued[index] = active
        _state.update { it.copy(preview = selected, queuedPreviews = queued) }
    }

    /** Remove a staged review item and its temporary file before a WorkManager task exists. */
    fun removePreviewFromQueue(stagedFilePath: String) {
        val current = _state.value
        if (current.isImporting || stagedFilePath.isBlank()) return
        val isActive = current.preview?.stagedFilePath == stagedFilePath
        val isQueued = current.queuedPreviews.any { it.stagedFilePath == stagedFilePath }
        if (!isActive && !isQueued) return
        val deleted = runCatching {
            val stagedFile = File(stagedFilePath)
            !stagedFile.exists() || stagedFile.delete()
        }.getOrDefault(false)
        if (!deleted) {
            _state.update { it.copy(errorMessage = "تعذر حذف الملف المؤقت؛ لم تتم إزالته من قائمة المراجعة.") }
            return
        }
        _state.update { latest ->
            if (latest.isImporting) latest
            else if (isActive) {
                val next = latest.queuedPreviews.firstOrNull()
                val remaining = latest.queuedPreviews.drop(1)
                latest.copy(
                    preview = next,
                    queuedPreviews = remaining,
                    autoImportQueue = remaining.isNotEmpty(),
                    infoMessage = if (next == null) "تم حذف الملف المؤقت وإفراغ قائمة المراجعة."
                        else "تم حذف الملف المؤقت والانتقال تلقائياً إلى الملف التالي."
                )
            } else {
                val remaining = latest.queuedPreviews.filterNot { it.stagedFilePath == stagedFilePath }
                latest.copy(
                    queuedPreviews = remaining,
                    autoImportQueue = latest.preview != null && remaining.isNotEmpty(),
                    infoMessage = "تم حذف الملف المؤقت من طابور المراجعة."
                )
            }
        }
    }

    private fun validatePreviewForImport(
        preview: SmsArchiveImportPreview,
        current: SmsArchiveUiState
    ): String? {
        if (preview.requiresOwnerName && preview.ownerName.isNullOrBlank()) {
            return "اسم صاحب التفريغ مطلوب للملف «${preview.fileName}»."
        }
        val aliasTokens = preview.ownerPhoneAliasesText
            .split(Regex("""[,;،|\n]|\s*-\s*"""))
            .map(String::trim)
            .filter(String::isNotBlank)
        if (aliasTokens.any { !PhoneNormalizer.normalize(it, "YE").isValid }) {
            return "يوجد رقم بديل غير صالح في الملف «${preview.fileName}»."
        }
        val ownerNormalized = PhoneNormalizer.normalize(preview.ownerPhone.orEmpty(), "YE")
        val importingIntoSelectedArchive = current.selectedArchiveId != null &&
            !preview.resolveOwnerArchiveIndependently &&
            preview.collectionName.isNullOrBlank()
        val existingOwnerNormalized = if (importingIntoSelectedArchive) {
            PhoneNormalizer.normalize(current.archiveOwnerPhone, "YE")
        } else null
        val verifiedPhones = preview.ownerPhones.mapNotNull { raw ->
            PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone
        }.toSet()
        if (
            existingOwnerNormalized?.isValid == true &&
            ownerNormalized.isValid &&
            existingOwnerNormalized.normalizedPhone != ownerNormalized.normalizedPhone &&
            existingOwnerNormalized.normalizedPhone !in verifiedPhones
        ) {
            return "رقم صاحب الهاتف في الملف «${preview.fileName}» يختلف عن رقم الأرشيف الحالي."
        }
        if (!preview.ownerPhone.isNullOrBlank() && !ownerNormalized.isValid) {
            return "رقم صاحب الهاتف غير صالح في الملف «${preview.fileName}»."
        }
        val included = preview.sheets.filter { it.include }
        if (included.isEmpty() || included.any { !it.isComplete }) {
            return "أكمل تعيين أعمدة الرسائل في الملف «${preview.fileName}» قبل الاستيراد."
        }
        return null
    }

    private suspend fun enqueueSmsBatchWork(
        batchId: String,
        archiveStartedAtEpochMs: Long = System.currentTimeMillis()
    ): UUID {
        val existing = workManager.getWorkInfosForUniqueWork(SMS_IMPORT_UNIQUE_WORK_NAME).get()
        if (existing.any { !it.state.isFinished }) {
            return requireNotNull(existing.first { !it.state.isFinished }.id)
        }
        val request = OneTimeWorkRequestBuilder<SmsArchiveImportWorker>()
            .setInputData(
                workDataOf(
                    SmsArchiveImportWorker.KEY_BATCH_ID to batchId,
                    SmsArchiveImportWorker.KEY_ARCHIVE_STARTED_AT_EPOCH_MS to archiveStartedAtEpochMs
                )
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(SmsArchiveImportWorker.TAG)
            .build()
        workManager.enqueueUniqueWork(
            SMS_IMPORT_UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        ).result.get()
        return request.id
    }

    private suspend fun restoreSmsImportWork() {
        val completeBatchIds = journal.getBatchIds().toSet()
        journal.getAllTasks()
            .filter { it.batchId != null && it.batchId !in completeBatchIds }
            .forEach { orphan ->
                runCatching { File(orphan.stagedFilePath).delete() }.fold(onSuccess = {}, onFailure = {})
                journal.delete(orphan.taskId)
            }
        val activeBatchTask = journal.getPendingBatchIds().firstOrNull()
            ?.let(journal::getBatch)
            ?.firstOrNull()
        val active = runCatching {
            workManager.getWorkInfosForUniqueWork(SMS_IMPORT_UNIQUE_WORK_NAME).get()
        }.getOrDefault(emptyList()).firstOrNull { !it.state.isFinished }
        if (active != null) {
            withContext(Dispatchers.Main.immediate) {
                val restoredBatchCount = active.progress.getInt(
                    SmsArchiveImportWorker.KEY_BATCH_COUNT,
                    activeBatchTask?.batchCount ?: 0
                )
                val restoredProgress = resolveSmsArchiveProgressDisplay(
                    batchIndex = active.progress.getInt(SmsArchiveImportWorker.KEY_BATCH_INDEX, 0),
                    batchCount = restoredBatchCount,
                    processedRows = active.progress.getLong(SmsArchiveImportWorker.KEY_TOTAL_ROWS, 0L),
                    fallbackTotal = 0L
                )
                _state.update {
                    it.copy(
                        selectedArchiveId = activeBatchTask?.archiveId ?: it.selectedArchiveId,
                        preview = null,
                        queuedPreviews = emptyList(),
                        autoImportQueue = false,
                        isImporting = true,
                        skippedFileIssues = emptyList(),
                        skippedFileCount = 0,
                        importProgressDone = restoredProgress.done,
                        importProgressTotal = restoredProgress.total,
                        importProgressIsFileCount = restoredProgress.isFileCount,
                        importStage = active.progress.getString(SmsArchiveImportWorker.KEY_STAGE)
                            ?: "تستمر معالجة دفعة رسائل SMS في الخلفية."
                    )
                }
                observeWork(active.id)
            }
            return
        }

        // Completed manifests are safe to retire only after WorkManager reports no active
        // worker for this unique chain; an interrupted final success remains recoverable.
        journal.deleteCompletedBatches()
        val pendingBatchId = journal.getPendingBatchIds().firstOrNull()
        if (pendingBatchId != null) {
            val pendingTasks = journal.getBatch(pendingBatchId)
            val workId = enqueueSmsBatchWork(pendingBatchId)
            val firstTask = pendingTasks.minByOrNull { it.batchIndex }
            withContext(Dispatchers.Main.immediate) {
                _state.update {
                    it.copy(
                        selectedArchiveId = firstTask?.archiveId ?: it.selectedArchiveId,
                        preview = null,
                        queuedPreviews = emptyList(),
                        autoImportQueue = false,
                        isImporting = true,
                        skippedFileIssues = emptyList(),
                        skippedFileCount = 0,
                        importStage = "استعادة دفعة SMS المحفوظة؛ ستستمر دون الحاجة إلى الشاشة."
                    )
                }
                observeWork(workId)
            }
            return
        }

        val pausedBatchId = journal.getPausedBatchIds().firstOrNull()
        if (pausedBatchId != null) {
            val paused = journal.getBatchManifest(pausedBatchId)
            withContext(Dispatchers.Main.immediate) {
                _state.update {
                    it.copy(
                        isImporting = false,
                        importStage = null,
                        pausedImportBatchId = pausedBatchId,
                        errorMessage = paused?.pausedFailure ?: "توقفت دفعة SMS مع الاحتفاظ بملفات الاستعادة؛ يلزم استئنافها يدوياً."
                    )
                }
            }
            return
        }

        // Compatibility: recover tasks written by the previous single-file worker.
        val legacyTask = journal.getAllTasks().firstOrNull { it.batchId == null } ?: return
        val legacyId = runCatching { UUID.fromString(legacyTask.taskId) }.getOrNull() ?: return
        val existing = runCatching { workManager.getWorkInfoById(legacyId).get() }.getOrNull()
        if (existing == null) {
            val request = OneTimeWorkRequestBuilder<SmsArchiveImportWorker>()
                .setId(legacyId)
                .setInputData(workDataOf(SmsArchiveImportWorker.KEY_TASK_ID to legacyTask.taskId))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(SmsArchiveImportWorker.TAG)
                .build()
            workManager.enqueueUniqueWork("sms-archive-${legacyTask.taskId}", ExistingWorkPolicy.KEEP, request)
        }
        withContext(Dispatchers.Main.immediate) {
            _state.update {
                it.copy(
                    selectedArchiveId = legacyTask.archiveId,
                    isImporting = true,
                    skippedFileIssues = emptyList(),
                    skippedFileCount = 0,
                    importStage = "استعادة متابعة استيراد رسائل SMS في الخلفية…"
                )
            }
            observeWork(legacyId)
        }
    }

    /** Explicitly requeues a paused batch while retaining its committed SQLCipher rows. */
    fun retryPausedSmsImport() {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            _state.update { it.copy(errorMessage = "استئناف استيراد الرسائل متاح للمالك فقط.") }
            return
        }
        if (_state.value.isImporting) return
        val pausedBatchId = _state.value.pausedImportBatchId
            ?: journal.getPausedBatchIds().firstOrNull()
            ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pendingTasks = journal.getBatch(pausedBatchId)
                if (pendingTasks.isEmpty()) {
                    throw IllegalStateException("لا توجد ملفات غير مكتملة في دفعة SMS المتوقفة.")
                }
                val resumed = journal.preparePausedBatchForRetry(pausedBatchId)
                val workId = try {
                    enqueueSmsBatchWork(pausedBatchId)
                } catch (enqueueError: Exception) {
                    // If WorkManager cannot accept the retry, keep the durable batch paused
                    // so app-start recovery never turns an enqueue error into an auto-retry loop.
                    try {
                        journal.pauseBatch(pausedBatchId, enqueueError.message ?: "تعذر جدولة إعادة المحاولة.")
                    } catch (pauseError: Exception) {
                        enqueueError.addSuppressed(pauseError)
                    }
                    throw enqueueError
                }
                val firstTask = pendingTasks.minByOrNull { it.batchIndex }
                withContext(Dispatchers.Main.immediate) {
                    _state.update {
                        it.copy(
                            selectedArchiveId = firstTask?.archiveId ?: it.selectedArchiveId,
                            pausedImportBatchId = null,
                            isImporting = true,
                            importProgressDone = 0L,
                            importProgressTotal = resumed.taskIds.size.toLong(),
                            importProgressIsFileCount = true,
                            importStage = "استؤنفت دفعة SMS من آخر صف محفوظ؛ لن تُعاد كتابة الرسائل المثبتة.",
                            errorMessage = null,
                            infoMessage = null
                        )
                    }
                    observeWork(workId)
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    _state.update {
                        it.copy(
                            isImporting = false,
                            pausedImportBatchId = pausedBatchId,
                            errorMessage = error.message ?: "تعذر استئناف دفعة SMS المتوقفة."
                        )
                    }
                }
            }
        }
    }

    fun startImport() {
        if (!userAccounts.isAllowed(OwnerPermission.IMPORT_DATA)) {
            _state.update {
                it.copy(
                    isImporting = false,
                    importStage = null,
                    errorMessage = "تنفيذ الاستيراد متاح للمالك فقط."
                )
            }
            return
        }
        val archiveStartedAtEpochMs = System.currentTimeMillis()
        val current = _state.value
        if (current.isImporting) return
        val previews = listOfNotNull(current.preview) + current.queuedPreviews
        if (previews.isEmpty()) {
            _state.update {
                it.copy(
                    isImporting = false,
                    importStage = null,
                    errorMessage = "حدد ملف SMS ثم راجع بيانات صاحب التفريغ قبل الاستيراد."
                )
            }
            return
        }
        val validationError = previews.firstNotNullOfOrNull { validatePreviewForImport(it, current) }
        if (validationError != null) {
            _state.update {
                it.copy(
                    isImporting = false,
                    importStage = null,
                    errorMessage = validationError
                )
            }
            return
        }

        // Hide preflight skip details at the instant the new import session starts.
        _state.update {
            it.copy(
                isImporting = true,
                skippedFileIssues = emptyList(),
                skippedFileCount = 0,
                importedFileCount = 0,
                importProgressDone = 0L,
                importProgressTotal = previews.size.toLong(),
                importProgressIsFileCount = true,
                importStage = "جارٍ تثبيت مهام دفعة الاستيراد في سجل المهام الخلفي…",
                errorMessage = null,
                infoMessage = null
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            var batchId: String? = null
            val preparedTasks = ArrayList<SmsArchiveImportTask>(previews.size)
            var duplicateCount = 0
            var firstArchiveId: Long? = null
            var firstArchiveName: String? = null
            try {
                val existingWork = workManager.getWorkInfosForUniqueWork(SMS_IMPORT_UNIQUE_WORK_NAME).get()
                if (existingWork.any { !it.state.isFinished }) {
                    throw IllegalStateException("توجد دفعة SMS أخرى قيد التنفيذ بالفعل.")
                }
                journal.deleteCompletedBatches()
                if (journal.getPendingBatchIds().isNotEmpty()) {
                    throw IllegalStateException(
                        "توجد دفعة SMS سابقة محفوظة لم تكتمل. أعد فتح شاشة أرشيف الرسائل لاستعادة الدفعة قبل بدء دفعة جديدة."
                    )
                }
                batchId = UUID.randomUUID().toString()
                previews.forEachIndexed { index, preview ->
                    val collectionName = preview.collectionName?.trim()?.takeIf(String::isNotBlank)
                    val collectionId = preview.collectionId?.trim()?.takeIf(String::isNotBlank)
                    val ownerNormalized = PhoneNormalizer.normalize(preview.ownerPhone.orEmpty(), "YE")
                    val phone = ownerNormalized.normalizedPhone.takeIf { ownerNormalized.isValid }
                    val importingIntoSelectedArchive = current.selectedArchiveId != null &&
                        !preview.resolveOwnerArchiveIndependently &&
                        collectionName == null

                    val archiveId = when {
                        collectionName != null -> repository.getOrCreateArchiveForCollection(
                            collectionName = collectionName,
                            ownerName = preview.ownerName,
                            ownerPhone = phone,
                            fallbackDisplayName = preview.fallbackDisplayName,
                            collectionId = collectionId,
                            ownerPhoneAliases = preview.ownerPhones,
                            ownerFolderKey = preview.ownerFolderKey,
                            primaryPhoneFromFile = preview.primaryPhoneFromFile,
                            allowNameOnlyReuse = preview.allowNameOnlyReuse,
                            archiveYear = preview.archiveYear,
                            archiveMonth = preview.archiveMonth
                        )
                        current.selectedArchiveId != null && !preview.resolveOwnerArchiveIndependently ->
                            current.selectedArchiveId
                        else -> {
                            val existing = if (preview.archiveYear != null) {
                                repository.findExistingArchiveForOwnerInPeriod(
                                    ownerName = preview.ownerName,
                                    ownerPhone = phone,
                                    ownerPhoneAliases = preview.ownerPhones,
                                    year = preview.archiveYear,
                                    month = preview.archiveMonth
                                )
                            } else {
                                repository.findExistingArchiveForOwner(
                                    preview.ownerName,
                                    phone,
                                    preview.ownerPhones
                                )
                            }
                            existing?.id ?: repository.createArchive(
                                name = SmsArchiveFilenameParser.archiveDisplayName(
                                    preview.ownerName,
                                    phone
                                ).takeUnless { preview.ownerName.isNullOrBlank() && phone.isNullOrBlank() }
                                    ?: preview.fallbackDisplayName,
                                ownerName = preview.ownerName,
                                ownerPhone = phone,
                                ownerPhoneAliases = preview.ownerPhones,
                                archiveYear = preview.archiveYear,
                                archiveMonth = preview.archiveMonth
                            )
                        }
                    }

                    if (repository.hasCompletedSourceFile(archiveId, preview.contentHash)) {
                        File(preview.stagedFilePath).delete()
                        duplicateCount++
                        _state.update {
                            it.copy(
                                importProgressDone = (index + 1).toLong(),
                                importStage = "تم التحقق من الملف ${index + 1} من ${previews.size}؛ سبق استيراده."
                            )
                        }
                        return@forEachIndexed
                    }

                    val archive = repository.getArchive(archiveId)
                        ?: throw IllegalStateException("تعذر العثور على أرشيف الهاتف المستهدف.")
                    repository.mergeArchiveOwnerPhoneAliases(archiveId, preview.ownerPhones)
                    if (preview.archiveYear != null) {
                        repository.updateArchivePeriod(archiveId, preview.archiveYear, preview.archiveMonth)
                    }
                    val persistedName = preview.ownerName?.trim()?.takeIf(String::isNotBlank)
                        ?: archive.ownerName?.takeIf(String::isNotBlank)
                        ?: current.archiveOwnerName.takeIf { importingIntoSelectedArchive && it.isNotBlank() }
                    val persistedPhone = phone
                        ?: archive.ownerPhone?.takeIf(String::isNotBlank)
                        ?: current.archiveOwnerPhone.takeIf { importingIntoSelectedArchive && it.isNotBlank() }
                    val mappings = preview.sheets.filter { it.include }.mapNotNull {
                        it.toSerializable(
                            persistedPhone,
                            persistedName ?: preview.fallbackDisplayName
                        )
                    }
                    repository.updateArchiveOwnerIdentity(archiveId, persistedName, persistedPhone)

                    val taskId = UUID.randomUUID().toString()
                    val task = SmsArchiveImportTask(
                        taskId = taskId,
                        archiveId = archiveId,
                        fileName = preview.fileName,
                        stagedFilePath = preview.stagedFilePath,
                        contentHash = preview.contentHash,
                        mappingsJson = Json.encodeToString(mappings),
                        excludeKnownCarriers = current.excludeKnownCarriers,
                        excludeAdvertisements = current.excludeAdvertisements,
                        excludeMissedCallNotifications = current.excludeMissedCallNotifications,
                        allowedSenders = splitFilterList(current.allowedSendersText),
                        allowedPhrases = splitFilterList(current.allowedPhrasesText),
                        batchId = batchId,
                        batchIndex = index + 1,
                        batchCount = previews.size,
                        batchFolderNumber = preview.batchFolderNumber,
                        batchFolderCount = preview.batchFolderCount
                    )
                    preparedTasks += task
                    if (firstArchiveId == null) {
                        firstArchiveId = archiveId
                        firstArchiveName = archive.name
                    }
                    withContext(Dispatchers.Main.immediate) {
                        _state.update {
                            it.copy(
                                selectedArchiveId = firstArchiveId,
                                selectedArchiveName = firstArchiveName,
                                importProgressDone = (index + 1).toLong(),
                                importStage = "تم تجهيز بيانات الملف ${index + 1} من ${previews.size} للدفعة الخلفية."
                            )
                        }
                    }
                }

                val preparedTaskCount = preparedTasks.size
                if (preparedTaskCount > 0) {
                    journal.saveBatch(preparedTasks)
                    withContext(Dispatchers.Main.immediate) {
                        _state.update {
                            it.copy(
                                importProgressDone = previews.size.toLong(),
                                importStage = "تم حفظ الدفعة كاملة في السجل الدائم؛ جارٍ إرسالها إلى WorkManager."
                            )
                        }
                    }
                }

                if (preparedTaskCount == 0) {
                    withContext(Dispatchers.Main.immediate) {
                        _state.update {
                            it.copy(
                                isImporting = false,
                                preview = null,
                                queuedPreviews = emptyList(),
                                autoImportQueue = false,
                                importProgressDone = 0L,
                                importProgressTotal = 0L,
                                importProgressIsFileCount = false,
                                importStage = null,
                                skippedFileIssues = emptyList(),
                                skippedFileCount = 0,
                                infoMessage = "لم تُجدول ملفات جديدة؛ كانت الملفات المحددة مستوردة مسبقاً ($duplicateCount ملفاً)."
                            )
                        }
                    }
                    return@launch
                }

                val activeWorkId = enqueueSmsBatchWork(requireNotNull(batchId), archiveStartedAtEpochMs)
                withContext(Dispatchers.Main.immediate) {
                    _state.update {
                        it.copy(
                            selectedArchiveId = firstArchiveId ?: it.selectedArchiveId,
                            selectedArchiveName = firstArchiveName ?: it.selectedArchiveName,
                            preview = null,
                            queuedPreviews = emptyList(),
                            autoImportQueue = false,
                            isImporting = true,
                            importProgressDone = 0L,
                            importProgressTotal = previews.size.toLong(),
                            importProgressIsFileCount = true,
                            skippedFileIssues = emptyList(),
                            skippedFileCount = 0,
                            importStage = "بدأت الدفعة الخلفية؛ يجري استيراد الملفات بالتتابع دون الاعتماد على الشاشة.",
                            errorMessage = null,
                            infoMessage = null
                        )
                    }
                    if (firstArchiveId != null && current.selectedArchiveId != firstArchiveId) {
                        filesJob?.cancel()
                        val observedArchiveId = requireNotNull(firstArchiveId)
                        filesJob = viewModelScope.launch {
                            repository.observeFiles(observedArchiveId).collect { list ->
                                _state.update { state ->
                                    if (state.selectedArchiveId == observedArchiveId) state.copy(files = list) else state
                                }
                            }
                        }
                    }
                    observeWork(activeWorkId)
                }
            } catch (error: Exception) {
                // If the atomic manifest was not published, discard partial journal records
                // but retain the user-selected staged files so the same preview can be retried.
                if (batchId != null && batchId !in journal.getBatchIds()) {
                    preparedTasks.forEach { task -> journal.delete(task.taskId) }
                }
                // A published manifest remains owned by WorkManager and is recovered on restart.
                withContext(Dispatchers.Main.immediate) {
                    _state.update {
                        it.copy(
                            isImporting = false,
                            importStage = null,
                            skippedFileIssues = emptyList(),
                            skippedFileCount = 0,
                            errorMessage = error.message ?: "تعذر جدولة دفعة استيراد الرسائل."
                        )
                    }
                }
            }
        }
    }

    private fun observeWork(id: UUID) {
        activeWorkLiveData?.let { live ->
            activeWorkObserver?.let(live::removeObserver)
        }
        val live = workManager.getWorkInfoByIdLiveData(id)
        val observer = Observer<WorkInfo?> { info ->
            if (info == null) return@Observer
            val processed = info.progress.getLong(SmsArchiveImportWorker.KEY_TOTAL_ROWS, 0L)
            val stage = info.progress.getString(SmsArchiveImportWorker.KEY_STAGE)
            val batchIndex = info.progress.getInt(SmsArchiveImportWorker.KEY_BATCH_INDEX, 0)
            val batchCount = info.progress.getInt(SmsArchiveImportWorker.KEY_BATCH_COUNT, 0)
            if (!info.state.isFinished) {
                _state.update { current ->
                    val progressDisplay = resolveSmsArchiveProgressDisplay(
                        batchIndex = batchIndex,
                        batchCount = batchCount,
                        processedRows = processed,
                        fallbackTotal = current.importProgressTotal,
                        fallbackIsFileCount = current.importProgressIsFileCount
                    )
                    current.copy(
                        isImporting = true,
                        importProgressDone = progressDisplay.done,
                        importProgressTotal = progressDisplay.total,
                        importProgressIsFileCount = progressDisplay.isFileCount,
                        importStage = stage ?: if (processed > 0L) "تمت معالجة $processed صفاً…" else current.importStage
                    )
                }
            }
            if (info.state.isFinished) {
                activeWorkObserver?.let(live::removeObserver)
                activeWorkLiveData = null
                activeWorkObserver = null
                when (info.state) {
                    WorkInfo.State.SUCCEEDED -> {
                        val output = info.outputData
                        val isLegacySkipped = output.getBoolean(SmsArchiveImportWorker.KEY_SKIP_FILE, false)
                        val isLegacyDuplicate = output.getBoolean(SmsArchiveImportWorker.KEY_DUPLICATE_SOURCE, false)
                        val importedCount = output.getInt(
                            SmsArchiveImportWorker.KEY_IMPORTED_FILES_COUNT,
                            if (isLegacySkipped || isLegacyDuplicate || output.getString(SmsArchiveImportWorker.KEY_FILE_NAME).isNullOrBlank()) 0 else 1
                        )
                        val skippedCount = output.getInt(SmsArchiveImportWorker.KEY_SKIPPED_FILES_COUNT, if (isLegacySkipped) 1 else 0)
                        val duplicateCount = output.getInt(SmsArchiveImportWorker.KEY_DUPLICATE_FILES_COUNT, if (isLegacyDuplicate) 1 else 0)
                        val duplicateRows = output.getLong(SmsArchiveImportWorker.KEY_DUPLICATE_ROWS, 0L)
                        val sqlCipherElapsedMs = output.getLong(SmsArchiveImportWorker.KEY_SQLCIPHER_MS, -1L)
                        val workerElapsedMs = output.getLong(SmsArchiveImportWorker.KEY_WORKER_MS, -1L)
                        val archiveTotalElapsedMs = output.getLong(SmsArchiveImportWorker.KEY_ARCHIVE_TOTAL_MS, -1L)
                        if (sqlCipherElapsedMs >= 0L || workerElapsedMs >= 0L || archiveTotalElapsedMs >= 0L) {
                            publishSmsTelemetry(sqlCipherElapsedMs, workerElapsedMs, archiveTotalElapsedMs)
                        }
                        val issues = output.getString(SmsArchiveImportWorker.KEY_SKIPPED_FILE_ISSUES)
                            ?.lines()?.filter(String::isNotBlank).orEmpty().ifEmpty {
                                if (isLegacySkipped) listOf(output.getString(SmsArchiveImportWorker.KEY_ERROR) ?: "تم تخطي ملف دون تفاصيل.")
                                else emptyList()
                            }
                        output.getString(SmsArchiveImportWorker.KEY_BATCH_ID)?.let { completedBatchId ->
                            viewModelScope.launch(Dispatchers.IO) {
                                journal.markBatchResultAcknowledged(completedBatchId)
                                journal.deleteBatch(completedBatchId)
                            }
                        }
                        _state.update {
                            it.copy(
                                isImporting = false,
                                preview = null,
                                queuedPreviews = emptyList(),
                                autoImportQueue = false,
                                importProgressDone = 0L,
                                importProgressTotal = 0L,
                                importProgressIsFileCount = false,
                                importStage = null,
                                importedFileCount = importedCount,
                                skippedFileCount = skippedCount,
                                skippedFileIssues = issues,
                                errorMessage = null,
                                infoMessage = buildString {
                                    append("اكتمل استيراد دفعة SMS: نجح $importedCount ملفاً")
                                    if (duplicateCount > 0) append("، وتجاوزنا $duplicateCount ملفاً مكرراً")
                                    if (duplicateRows > 0L) append("، وتجاوزنا $duplicateRows رسالة مكررة")
                                    if (skippedCount > 0) append("، وتم تخطي $skippedCount ملفاً مستبعداً؛ راجع تفاصيلها أدناه")
                                    append(".")
                                }
                            )
                        }
                    }
                    WorkInfo.State.FAILED -> {
                        val reason = info.outputData.getString(SmsArchiveImportWorker.KEY_ERROR)
                            ?: "فشلت دفعة استيراد رسائل SMS بعد محاولات الاستعادة."
                        val pausedBatchId = journal.getPausedBatchIds().firstOrNull()
                        _state.update {
                            it.copy(
                                isImporting = false,
                                importProgressDone = 0L,
                                importProgressTotal = 0L,
                                importProgressIsFileCount = false,
                                importStage = null,
                                pausedImportBatchId = pausedBatchId,
                                errorMessage = reason,
                                infoMessage = "توقفت الدفعة عند خطأ تشغيلي؛ حُفظت نقاط الاستعادة ويمكن إعادة المحاولة يدوياً."
                            )
                        }
                    }
                    WorkInfo.State.CANCELLED -> {
                        _state.update {
                            it.copy(
                                isImporting = false,
                                importProgressDone = 0L,
                                importProgressTotal = 0L,
                                importProgressIsFileCount = false,
                                importStage = null,
                                infoMessage = "أُلغي عامل استيراد رسائل SMS؛ لم يُلغَ تلقائياً عند مغادرة الشاشة."
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
        activeWorkLiveData = live
        activeWorkObserver = observer
        live.observeForever(observer)
    }

    fun searchMessagesAcrossArchives(value: String) {
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ARCHIVES)) {
            messageSearchJob?.cancel()
            _state.update {
                it.copy(messageSearchQuery = "", messageSearchResults = emptyList(),
                    selectedMessageSearchHit = null, isSearchingMessageText = false,
                    errorMessage = "البحث في نصوص جميع أرشيفات الرسائل متاح للمدير فقط.")
            }
            return
        }
        messageSearchJob?.cancel()
        val query = value.trim()
        _state.update {
            it.copy(messageSearchQuery = value, messageSearchResults = emptyList(),
                selectedMessageSearchHit = null, isSearchingMessageText = query.length >= 2,
                errorMessage = null, infoMessage = null)
        }
        if (query.length < 2) {
            _state.update { it.copy(isSearchingMessageText = false) }
            return
        }
        messageSearchJob = viewModelScope.launch {
            delay(300)
            try {
                val hits = withContext(Dispatchers.IO) { repository.searchMessagesAcrossArchives(query) }
                _state.update { current ->
                    if (current.messageSearchQuery.trim() != query) current
                    else current.copy(
                        messageSearchResults = hits,
                        isSearchingMessageText = false,
                        infoMessage = null
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(isSearchingMessageText = false,
                    errorMessage = error.message ?: "تعذر البحث في نصوص الرسائل.") }
            }
        }
    }

    fun openMessageSearchConversation(hit: SmsMessageSearchHit) {
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ARCHIVES)) return
        _state.update { it.copy(selectedMessageSearchHit = hit, messages = emptyList(),
            messageSearchStartDateMs = null, messageSearchEndDateMs = null,
            isLoadingMoreMessages = true, hasMoreMessages = false, errorMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.getMessagePairConversation(
                    hit.archiveId, hit.senderNormalized, hit.receiverNormalized,
                    limit = MESSAGE_PAGE_SIZE, offset = 0
                )
            }.onSuccess { page ->
                _state.update { current ->
                    if (current.selectedMessageSearchHit?.messageId != hit.messageId) current
                    else current.copy(messages = page, isLoadingMoreMessages = false,
                        hasMoreMessages = page.size >= MESSAGE_PAGE_SIZE)
                }
            }.onFailure { error ->
                _state.update { it.copy(isLoadingMoreMessages = false,
                    errorMessage = error.message ?: "تعذر فتح محادثة الرسالة.") }
            }
        }
    }

    /** Applies a calendar-day range to the complete message-pair conversation, including later pages. */
    fun filterMessageSearchConversationByDateRange(startDateMs: Long?, endDateMs: Long?) {
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ARCHIVES)) return
        val hit = _state.value.selectedMessageSearchHit ?: return
        if (startDateMs != null && endDateMs != null && endDateMs < startDateMs) return
        _state.update { current -> current.copy(
            messageSearchStartDateMs = startDateMs,
            messageSearchEndDateMs = endDateMs,
            messages = emptyList(),
            isLoadingMoreMessages = true,
            hasMoreMessages = false,
            errorMessage = null
        ) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val effectiveStart = startDateMs?.let(::localStartOfPickerDay)
                val effectiveEnd = (endDateMs ?: startDateMs)?.let(::localEndOfPickerDay)
                repository.getMessagePairConversation(
                    hit.archiveId, hit.senderNormalized, hit.receiverNormalized,
                    limit = MESSAGE_PAGE_SIZE, offset = 0,
                    startTimestampMs = effectiveStart, endTimestampMs = effectiveEnd
                )
            }.onSuccess { page ->
                _state.update { current ->
                    if (current.selectedMessageSearchHit?.messageId != hit.messageId ||
                        current.messageSearchStartDateMs != startDateMs || current.messageSearchEndDateMs != endDateMs) current
                    else current.copy(messages = page, isLoadingMoreMessages = false,
                        hasMoreMessages = page.size >= MESSAGE_PAGE_SIZE)
                }
            }.onFailure { error ->
                _state.update { current ->
                    if (current.selectedMessageSearchHit?.messageId != hit.messageId ||
                        current.messageSearchStartDateMs != startDateMs || current.messageSearchEndDateMs != endDateMs) current
                    else current.copy(isLoadingMoreMessages = false,
                        errorMessage = error.message ?: "تعذر تطبيق تصفية التاريخ على الرسائل.")
                }
            }
        }
    }
    fun loadMoreMessageSearchConversation() {
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ARCHIVES)) return
        val current = _state.value
        val hit = current.selectedMessageSearchHit ?: return
        if (current.isLoadingMoreMessages || !current.hasMoreMessages) return
        val offset = current.messages.size
        val requestedStartDate = current.messageSearchStartDateMs
        val requestedEndDate = current.messageSearchEndDateMs
        _state.update { it.copy(isLoadingMoreMessages = true) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.getMessagePairConversation(
                    hit.archiveId, hit.senderNormalized, hit.receiverNormalized,
                    limit = MESSAGE_PAGE_SIZE, offset = offset,
                    startTimestampMs = requestedStartDate?.let(::localStartOfPickerDay),
                    endTimestampMs = (requestedEndDate ?: requestedStartDate)?.let(::localEndOfPickerDay)
                )
            }.onSuccess { page ->
                _state.update { state ->
                    if (state.selectedMessageSearchHit?.messageId != hit.messageId ||
                        state.messageSearchStartDateMs != requestedStartDate || state.messageSearchEndDateMs != requestedEndDate) state
                    else state.copy(messages = state.messages + page,
                        isLoadingMoreMessages = false, hasMoreMessages = page.size >= MESSAGE_PAGE_SIZE)
                }
            }.onFailure { error ->
                _state.update { state ->
                    if (state.selectedMessageSearchHit?.messageId != hit.messageId ||
                        state.messageSearchStartDateMs != requestedStartDate || state.messageSearchEndDateMs != requestedEndDate) state
                    else state.copy(isLoadingMoreMessages = false,
                        errorMessage = error.message ?: "تعذر تحميل بقية المحادثة.")
                }
            }
        }
    }

    fun closeMessageSearchConversation() {
        _state.update { it.copy(selectedMessageSearchHit = null, messages = emptyList(),
            messageSearchStartDateMs = null, messageSearchEndDateMs = null,
            isLoadingMoreMessages = false, hasMoreMessages = false) }
    }

    /** Drop manager-only search state before another role enters the same process session. */
    fun clearOwnerOnlySearch() {
        messageSearchJob?.cancel()
        _state.update { current ->
            val wasTextSearchConversation = current.selectedMessageSearchHit != null
            current.copy(
                messageSearchQuery = "",
                messageSearchResults = emptyList(),
                selectedMessageSearchHit = null,
                isSearchingMessageText = false,
                messageSearchStartDateMs = null,
                messageSearchEndDateMs = null,
                messages = if (wasTextSearchConversation) emptyList() else current.messages,
                isLoadingMoreMessages = if (wasTextSearchConversation) false else current.isLoadingMoreMessages,
                hasMoreMessages = if (wasTextSearchConversation) false else current.hasMoreMessages
            )
        }
    }

    fun searchPhone(value: String) {
        val archiveId = _state.value.selectedArchiveId ?: return
        _state.update { it.copy(searchPhone = value, isSearching = true, errorMessage = null, messages = emptyList(), selectedPeerPhone = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.findConversations(archiveId, value) }
                .onSuccess { conversations ->
                    val normalized = PhoneNormalizer.normalize(value, "YE")
                    val names = conversations.associate { conversation ->
                        conversation.peerPhone to repository.namesForPhone(conversation.peerPhone)
                    }
                    _state.update {
                        it.copy(
                            conversations = conversations,
                            conversationNames = names,
                            normalizedLookupPhone = normalized.normalizedPhone,
                            isSearching = false,
                            infoMessage = if (conversations.isEmpty()) "لا توجد محادثات لهذا الرقم في هذا الأرشيف." else "تم العثور على ${conversations.size} محادثة."
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(isSearching = false, errorMessage = error.message ?: "تعذر البحث عن الرقم.") }
                }
        }
    }

    fun searchAssociationsAcrossArchives(value: String) {
        associationJob?.cancel()
        associationJob = null
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ASSOCIATIONS)) {
            _state.update { it.copy(associationQuery = "", associations = emptyList(), selectedAssociation = null,
                messages = emptyList(), isSearching = false, errorMessage = "لا تملك صلاحية البحث في ارتباطات أرقام SMS.") }
            return
        }
        val normalized = PhoneNormalizer.normalize(value, "YE")
        if (!normalized.isValid || normalized.normalizedPhone.isBlank()) {
            _state.update { it.copy(associationQuery = value, associations = emptyList(), selectedAssociation = null,
                messages = emptyList(), isSearching = false, errorMessage = "أدخل رقم هاتف صالحاً مثل 712345678 أو +967712345678.",
                infoMessage = null) }
            return
        }
        val lookupPhone = normalized.normalizedPhone
        _state.update {
            it.copy(associationQuery = lookupPhone, isSearching = true, errorMessage = null,
                infoMessage = null, associations = emptyList(), selectedAssociation = null, messages = emptyList())
        }
        associationJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.findAssociationsAcrossArchives(lookupPhone) }
                .onSuccess { found ->
                    _state.update {
                        it.copy(associations = found, isSearching = false,
                            infoMessage = if (found.isEmpty()) "لا توجد محادثات أو رسائل لهذا الرقم في أرشيفات SMS."
                                else "عُثر على ${found.size} ارتباطاً لهذا الرقم في الرسائل المرسلة أو المستقبلة.")
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(isSearching = false, errorMessage = error.message ?: "تعذر البحث عن ارتباطات الرقم.") }
                }
        }
    }

    fun openAssociationConversation(association: SmsArchiveAssociation) {
        openLinkedSmsConversation(association, _state.value.associationQuery)
    }

    /** Opens the matching archive/file conversation directly from a phone-search alert. */
    fun openLinkedSmsConversation(association: SmsArchiveAssociation, rawLookupPhone: String) {
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ASSOCIATIONS)) return
        val normalized = PhoneNormalizer.normalize(rawLookupPhone, "YE")
        if (!normalized.isValid || normalized.normalizedPhone.isBlank()) return
        associationJob?.cancel()
        val lookup = normalized.normalizedPhone
        _state.update {
            it.copy(
                associationQuery = lookup,
                associations = listOf(association),
                selectedAssociation = association,
                selectedPeerPhone = association.peerPhone,
                selectedPeerNames = emptyList(),
                messages = emptyList(),
                normalizedLookupPhone = lookup,
                isSearching = false,
                isLoadingMoreMessages = true,
                hasMoreMessages = false,
                errorMessage = null,
                infoMessage = null
            )
        }
        associationJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.getAssociationConversation(
                    association.archiveId,
                    association.sourceFileId,
                    lookup,
                    limit = MESSAGE_PAGE_SIZE,
                    offset = 0
                )
            }.onSuccess { messages ->
                _state.update { current ->
                    if (current.selectedAssociation != association || current.associationQuery != lookup) current
                    else current.copy(
                        messages = messages,
                        isLoadingMoreMessages = false,
                        hasMoreMessages = messages.size >= MESSAGE_PAGE_SIZE,
                        errorMessage = null
                    )
                }
            }.onFailure { error ->
                _state.update { current ->
                    if (current.selectedAssociation != association) current
                    else current.copy(
                        isLoadingMoreMessages = false,
                        errorMessage = error.message ?: "تعذر فتح المحادثة."
                    )
                }
            }
        }
    }

    fun loadMoreAssociationMessages() {
        if (!userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ASSOCIATIONS)) return
        val current = _state.value
        val association = current.selectedAssociation ?: return
        if (current.isLoadingMoreMessages || !current.hasMoreMessages) return
        val lookup = current.associationQuery
        val offset = current.messages.size
        _state.update { it.copy(isLoadingMoreMessages = true) }
        associationJob?.cancel()
        associationJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.getAssociationConversation(
                    association.archiveId, association.sourceFileId, lookup,
                    limit = MESSAGE_PAGE_SIZE, offset = offset
                )
            }.onSuccess { page ->
                _state.update { state ->
                    if (state.selectedAssociation != association) state
                    else state.copy(messages = state.messages + page,
                        isLoadingMoreMessages = false, hasMoreMessages = page.size >= MESSAGE_PAGE_SIZE)
                }
            }.onFailure { error ->
                _state.update { it.copy(isLoadingMoreMessages = false,
                    errorMessage = error.message ?: "تعذر تحميل بقية رسائل المحادثة.") }
            }
        }
    }

    fun closeAssociationConversation() {
        associationJob?.cancel()
        associationJob = null
        _state.update { it.copy(selectedAssociation = null, selectedPeerPhone = null,
            selectedPeerNames = emptyList(), messages = emptyList(), isLoadingMoreMessages = false,
            hasMoreMessages = false) }
    }

    fun clearAssociationSearch() {
        associationJob?.cancel()
        associationJob = null
        _state.update {
            it.copy(
                associationQuery = "",
                associations = emptyList(),
                selectedAssociation = null,
                selectedPeerPhone = null,
                selectedPeerNames = emptyList(),
                messages = if (it.selectedAssociation != null) emptyList() else it.messages,
                isSearching = false,
                isLoadingMoreMessages = false,
                hasMoreMessages = false,
                errorMessage = null,
                infoMessage = null
            )
        }
    }

    fun clearArchiveScreenStateOnExit() {
        val current = _state.value
        if (current.isImporting || current.isInspectingFile) {
            clearArchiveScreenWhenIdle = true
            return
        }
        clearSelectedArchive()
        pendingFolderBatch.clear()
        clearOwnerOnlySearch()
        clearAssociationSearch()
        pendingFolderImport = null
        clearArchiveScreenWhenIdle = false
        _state.update {
            it.copy(
                selectedCollectionName = null,
                selectedCollectionId = null,
                pendingMatchingArchiveId = null,
                pendingMatchingArchiveName = null,
                pendingCollectionFolderName = null,
                pendingCollectionFolderId = null,
                isFolderBatchPreparing = false,
                folderBatchItems = emptyList(),
                archiveBrowseLevel = 0,
                archiveBrowseYear = null,
                archiveBrowseMonth = null,
                isArchiveManagementMode = false,
                selectedArchiveIds = emptySet(),
                selectedArchiveCollectionName = null,
                selectedArchiveId = null,
                selectedArchiveName = null,
                archiveOwnerName = "",
                archiveOwnerPhone = "",
                associationQuery = "",
                associations = emptyList(),
                selectedAssociation = null,
                selectedMessageSearchHit = null,
                messageSearchQuery = "",
                messageSearchResults = emptyList(),
                searchPhone = "",
                normalizedLookupPhone = "",
                conversations = emptyList(),
                conversationNames = emptyMap(),
                messages = emptyList(),
                selectedPeerPhone = null,
                selectedPeerNames = emptyList(),
                errorMessage = null,
                infoMessage = null
            )
        }
    }

    fun openConversation(peerPhone: String) {
        val current = _state.value
        val archiveId = current.selectedArchiveId ?: return
        val lookup = current.searchPhone
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repository.getConversation(archiveId, lookup, peerPhone, limit = 1000, offset = 0)
            }.onSuccess { messages ->
                val names = repository.namesForPhone(peerPhone)
                _state.update {
                    it.copy(
                        selectedPeerPhone = peerPhone,
                        selectedPeerNames = names,
                        messages = messages,
                        isLoadingMoreMessages = false,
                        hasMoreMessages = messages.size >= MESSAGE_PAGE_SIZE,
                        errorMessage = null
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(errorMessage = error.message ?: "تعذر فتح المحادثة.") }
            }
        }
    }

    fun loadMoreConversationMessages() {
        val current = _state.value
        val archiveId = current.selectedArchiveId ?: return
        val peer = current.selectedPeerPhone ?: return
        if (current.isLoadingMoreMessages || !current.hasMoreMessages) return
        val lookup = current.searchPhone
        val offset = current.messages.size
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isLoadingMoreMessages = true) }
            runCatching {
                repository.getConversation(archiveId, lookup, peer, limit = MESSAGE_PAGE_SIZE, offset = offset)
            }.onSuccess { page ->
                _state.update { state ->
                    if (state.selectedPeerPhone != peer || state.selectedArchiveId != archiveId) state
                    else state.copy(
                        messages = state.messages + page,
                        isLoadingMoreMessages = false,
                        hasMoreMessages = page.size >= MESSAGE_PAGE_SIZE
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(isLoadingMoreMessages = false, errorMessage = error.message ?: "تعذر تحميل بقية الرسائل.") }
            }
        }
    }

    fun closeConversation() {
        _state.update { it.copy(selectedPeerPhone = null, selectedPeerNames = emptyList(), messages = emptyList()) }
    }

    fun clearMessages() {
        _state.update { it.copy(searchPhone = "", normalizedLookupPhone = "", conversations = emptyList(), messages = emptyList(), selectedPeerPhone = null) }
    }

    fun clearSelectedArchive() {
        val currentState = _state.value
        cleanupPendingPreviews(currentState)
        filesJob?.cancel()
        val returnToCollection = !currentState.selectedCollectionName.isNullOrBlank() &&
            (currentState.selectedArchiveId != null || currentState.preview != null)
        _state.update {
            it.copy(
                selectedArchiveId = null,
                selectedArchiveName = null,
                selectedArchiveCollectionName = if (returnToCollection) it.selectedCollectionName else null,
                selectedCollectionName = it.selectedCollectionName.takeIf { returnToCollection },
                archiveOwnerName = "",
                archiveOwnerPhone = "",
                preview = null,
                queuedPreviews = emptyList(),
                autoImportQueue = false,
                isInspectingFile = false,
                isImporting = false,
                importProgressDone = 0L,
                importProgressTotal = 0L,
                importProgressIsFileCount = false,
                importStage = null,
                isSearching = false,
                isLoadingMoreMessages = false,
                hasMoreMessages = false,
                files = emptyList(),
                conversations = emptyList(),
                conversationNames = emptyMap(),
                messages = emptyList(),
                selectedPeerPhone = null,
                selectedPeerNames = emptyList(),
                searchPhone = "",
                normalizedLookupPhone = "",
                errorMessage = null,
                infoMessage = null
            )
        }
    }

    private fun cleanupPendingPreviews(state: SmsArchiveUiState) {
        if (state.isImporting) return
        val durableTaskPaths = journal.getAllTasks().map { it.stagedFilePath }.toSet()
        (listOfNotNull(state.preview) + state.queuedPreviews)
            .asSequence()
            .map { it.stagedFilePath }
            .distinct()
            .filterNot { it in durableTaskPaths }
            .forEach { path -> runCatching { File(path).delete() }.fold(onSuccess = {}, onFailure = {}) }
    }

    private fun queryDocumentMetadata(uri: Uri): SmsDocumentMetadata =
        app.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) {
                SmsDocumentMetadata(null, -1L)
            } else {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                val displayName = nameIndex.takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getString)
                val sizeBytes = sizeIndex.takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getLong) ?: -1L
                SmsDocumentMetadata(displayName, sizeBytes)
            }
        } ?: SmsDocumentMetadata(null, -1L)

    private fun queryDisplayName(uri: Uri): String? =
        queryDocumentMetadata(uri).displayName

    /**
     * Returns the number of bytes the app can safely allocate in its private data volume.
     * API 26+ accounts for cache files Android may reclaim; API 24–25 retain a StatFs fallback.
     * This is a single preflight snapshot for the whole staged batch, not a per-row hot-path call.
     */
    private fun querySmsStagingAllocatableBytes(): Long {
        val directory = app.filesDir
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val storageManager = app.getSystemService(StorageManager::class.java)
            if (storageManager != null) {
                try {
                    return storageManager.getAllocatableBytes(storageManager.getUuidForPath(directory))
                } catch (_: Exception) {
                    // Fall through to a conservative filesystem snapshot if the framework query fails.
                }
            }
        }
        return StatFs(directory.absolutePath).availableBytes
    }

    private fun safeFileName(name: String): String =
        name.substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(100)

    override fun onCleared() {
        activeWorkLiveData?.let { live -> activeWorkObserver?.let(live::removeObserver) }
        filesJob?.cancel()
        messageSearchJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val SMS_IMPORT_UNIQUE_WORK_NAME = "sms_archive_import_batch"
        private const val MESSAGE_PAGE_SIZE = 1000
        private const val FILTER_PREFS = "sms_archive_filter_preferences"
        private const val KEY_EXCLUDE_CARRIERS = "exclude_carrier_messages"
        private const val KEY_EXCLUDE_ADVERTISEMENTS = "exclude_advertisements"
        private const val KEY_EXCLUDE_MISSED_CALL_NOTICES = "exclude_missed_call_notifications"
        private const val KEY_ALLOWED_SENDERS = "allowed_sender_ids"
        private const val KEY_ALLOWED_PHRASES = "allowed_message_phrases"
    }
}

/** DatePicker stores UTC-midnight dates; message timestamps use the device local time zone. */
private fun localStartOfPickerDay(utcMidnightMillis: Long): Long {
    val pickerDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMidnightMillis }
    return Calendar.getInstance().apply {
        clear()
        set(pickerDate.get(Calendar.YEAR), pickerDate.get(Calendar.MONTH), pickerDate.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
    }.timeInMillis
}

private fun localEndOfPickerDay(utcMidnightMillis: Long): Long {
    val pickerDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMidnightMillis }
    return Calendar.getInstance().apply {
        clear()
        set(pickerDate.get(Calendar.YEAR), pickerDate.get(Calendar.MONTH), pickerDate.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        add(Calendar.DAY_OF_MONTH, 1)
        add(Calendar.MILLISECOND, -1)
    }.timeInMillis
}
