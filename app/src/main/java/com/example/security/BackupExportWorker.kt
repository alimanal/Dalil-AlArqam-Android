package com.example.security

import android.net.Uri
import androidx.core.net.toUri
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.OutputStream

/**
 * Lazily opens the selected document on the first write and forwards bytes
 * directly to its file descriptor. It never retains archive data in memory.
 */
internal class DeferredCountingOutputStream(
    private val openDestination: () -> OutputStream
) : OutputStream() {
    private var destination: OutputStream? = null
    private var closed: Boolean = false
    var bytesWritten: Long = 0L
        private set

    private fun target(): OutputStream {
        if (closed) throw IOException("Backup output stream is closed")
        return destination ?: openDestination().also { destination = it }
    }

    override fun write(value: Int) {
        target().write(value)
        bytesWritten++
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        target().write(buffer, offset, length)
        bytesWritten += length.toLong()
    }

    override fun flush() {
        if (closed) throw IOException("Backup output stream is closed")
        destination?.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        destination?.close()
    }
}

/**
 * Runs backup export as foreground work so a large archive can finish while the
 * user navigates away or the Activity is recreated. Credentials are loaded by ID
 * from the Android-Keystore encrypted store, never from WorkManager Data.
 */
class BackupExportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val uriText = inputData.getString(KEY_OUTPUT_URI)
            ?: return Result.failure(workDataOf(KEY_ERROR to "مسار حفظ النسخة غير محدد"))
        val secretId = inputData.getString(KEY_SECRET_ID)
            ?: return Result.failure(workDataOf(KEY_ERROR to "بيانات الاعتماد المشفرة غير محددة"))
        val app = applicationContext as? DaleelApplication
            ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق"))
        val secretStore = BackupExportSecretStore(applicationContext)
        val destinationUri = uriText.toUri()
        var deleteSecret = false
        var releaseDestinationPermission = false
        val diagnostics = BackupExportDiagnostics(applicationContext)

        // Keep the last failed-attempt details until this attempt succeeds or records
        // a newer failure. A process crash during retry must not erase the useful cause.
        val previousDiagnostic = runCatching { diagnostics.read(id) }.getOrNull()
        val retainedError = previousDiagnostic?.error
        val retainedErrorClass = previousDiagnostic?.errorClass
        val retainedDone = previousDiagnostic?.done ?: 0L
        val retainedTotal = previousDiagnostic?.total ?: 0L

        var lastProgressPersistedAt = 0L
        var lastPersistedStage = ""
        var lastProgressDone = retainedDone
        var lastProgressTotal = retainedTotal
        var lastProgressStage = "بدأ عامل النسخ الاحتياطي"
        val runtime = Runtime.getRuntime()
        var lastHeapUsedBytes = runtime.totalMemory() - runtime.freeMemory()
        var lastHeapMaxBytes = runtime.maxMemory()

        recordDiagnosticSafely(
            diagnostics, "RUNNING", "بدأ عامل النسخ الاحتياطي؛ تجهيز الخدمة الأمامية",
            retainedDone, retainedTotal, retainedError, retainedErrorClass
        )
        return try {
            setForeground(getForegroundInfo())
            val preparingStage = "جاري تجهيز النسخة الاحتياطية المشفرة..."
            recordDiagnosticSafely(
                diagnostics, "RUNNING", preparingStage,
                retainedDone, retainedTotal, retainedError, retainedErrorClass
            )
            setProgress(workDataOf(KEY_STAGE to preparingStage))
            val credentials = secretStore.read(secretId)
            val backupRecoveryCode = credentials.backupRecoveryCode
                .takeIf { it.length >= BackupRecoveryCode.MIN_LENGTH }
                ?: BackupRecoveryCode.generate()

            val destination = DeferredCountingOutputStream {
                val descriptor = applicationContext.contentResolver.openFileDescriptor(destinationUri, "wt")
                    ?: throw IllegalStateException("تعذر فتح واصف الملف المحدد للكتابة")
                ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
            }
            val backupType = inputData.getString(KEY_BACKUP_TYPE) ?: "DIRECTORY"
            val selectedExternalSourceIds = inputData.getStringArray(KEY_SELECTED_EXTERNAL_SOURCE_IDS)
                .orEmpty()
                .mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0L } }
                .toSet()
            require(backupType != "SMS_ARCHIVES" || selectedExternalSourceIds.isEmpty()) {
                "نسخة SMS لا تقبل مرفقات قواعد SQLite الخارجية."
            }
            val manifest = destination.use { output ->
                val defaultStage = if (backupType == "SMS_ARCHIVES") {
                    "جاري تصدير أرشيفات الرسائل وتشفيرها..."
                } else {
                    "جاري تصدير دليل الأرقام وتشفيرها..."
                }
                var currentStage = defaultStage
                fun persistProgress(done: Long, total: Long, force: Boolean = false) {
                    lastProgressDone = done.coerceAtLeast(0L)
                    lastProgressTotal = total.coerceAtLeast(0L)
                    lastProgressStage = currentStage
                    lastHeapUsedBytes = runtime.totalMemory() - runtime.freeMemory()
                    lastHeapMaxBytes = runtime.maxMemory()
                    val now = SystemClock.elapsedRealtime()
                    val shouldPersist = force || currentStage != lastPersistedStage ||
                        now - lastProgressPersistedAt >= DIAGNOSTIC_PROGRESS_INTERVAL_MS || done >= total
                    if (shouldPersist) {
                        val data = workDataOf(
                            KEY_PROGRESS_DONE to lastProgressDone,
                            KEY_PROGRESS_TOTAL to lastProgressTotal,
                            KEY_STAGE to currentStage
                        )
                        runCatching { setProgressAsync(data) }
                        recordDiagnosticSafely(
                            diagnostics, "RUNNING", currentStage, lastProgressDone, lastProgressTotal,
                            retainedError, retainedErrorClass
                        )
                        lastProgressPersistedAt = now
                        lastPersistedStage = currentStage
                    }
                }
                val progress: (Long, Long) -> Unit = { done, total -> persistProgress(done, total) }
                val stage: (String) -> Unit = { value ->
                    currentStage = value.take(180)
                    persistProgress(lastProgressDone, lastProgressTotal, force = true)
                }
                persistProgress(lastProgressDone, lastProgressTotal, force = true)
                if (backupType == "SMS_ARCHIVES") {
                    app.container.backupEngine.createEncryptedSmsArchiveBackup(
                        output,
                        credentials.ownerPin,
                        credentials.recoveryKey,
                        backupRecoveryCode = backupRecoveryCode,
                        onProgress = progress
                    )
                } else {
                    app.container.backupEngine.createEncryptedBackup(
                        outputStream = output,
                        ownerPin = credentials.ownerPin,
                        recoveryKey = credentials.recoveryKey,
                        backupRecoveryCode = backupRecoveryCode,
                        onProgress = progress,
                        onStage = stage,
                        includeExternalSourceIds = selectedExternalSourceIds
                    )
                }
            }

            check(destination.bytesWritten > MIN_VALID_BACKUP_BYTES) {
                "لم تُكتب بيانات النسخة الاحتياطية؛ حجم الملف الناتج غير صالح"
            }
            val persistedSize = readPersistedDocumentSize(destinationUri)
            check(persistedSize == null || persistedSize == destination.bytesWritten) {
                "الحجم المحفوظ في موفر الملفات لا يطابق البيانات المكتوبة؛ أُعيدت محاولة التصدير."
            }
            currentCoroutineContext().ensureActive()
            BackupRecoveryIndexStore(applicationContext).add(
                displayName = backupDisplayName(destinationUri),
                backupType = manifest.backupType,
                createdAt = manifest.createdAt,
                recoveryCode = backupRecoveryCode
            )
            recordDiagnosticSafely(diagnostics, "SUCCEEDED", "اكتمل إغلاق الملف والتحقق من الحجم المحفوظ", destination.bytesWritten, destination.bytesWritten)
            deleteSecret = true
            releaseDestinationPermission = true
            Result.success(
                workDataOf(
                    KEY_RESULT_ENTRIES to manifest.entriesCount,
                    KEY_RESULT_COMPACT_PHONES to manifest.compactPhonesCount,
                    KEY_RESULT_COMPACT_NAMES to manifest.compactNamesCount,
                    KEY_RESULT_COMPACT_NAME_ONLY to manifest.compactNameOnlyCount,
                    KEY_RESULT_CREATED_AT to manifest.createdAt,
                    KEY_RESULT_BACKUP_BYTES to destination.bytesWritten,
                    KEY_RESULT_SQLITE_SOURCES to manifest.externalSqliteSourcesCount,
                    KEY_RESULT_SQLITE_BYTES to manifest.externalSqliteBytes,
                    KEY_RESULT_SMS_ARCHIVES to manifest.smsArchivesCount,
                    KEY_RESULT_SMS_FILES to manifest.smsArchiveFilesCount,
                    KEY_RESULT_SMS_MESSAGES to manifest.smsMessagesCount,
                    KEY_RESULT_BACKUP_TYPE to manifest.backupType
                )
            )
        } catch (cancelled: CancellationException) {
            recordDiagnosticSafely(diagnostics, "STOPPED_OR_CANCELLED", "أوقف Android أو ألغيت المهمة أثناء التنفيذ؛ آخر نقطة محفوظة قبل التوقف", error = cancelled.message ?: "CancellationException", errorClass = cancelled.javaClass.name)
            // Keep the encrypted credential envelope; WorkManager may reschedule after a stop.
            throw cancelled
        } catch (fatal: VirtualMachineError) {
            // Fatal VM errors (especially OOM) are rethrown so Android/WorkManager
            // cannot mistake a damaged process for a successful export. Persist the
            // cause first because WorkManager otherwise records FAILED without outputData.
            val fatalDescription = try {
                describeFatalBackupWorkerError(fatal, lastHeapUsedBytes, lastHeapMaxBytes)
            } catch (_: Throwable) {
                "حدث خطأ حرج في ذاكرة أو آلة تشغيل التطبيق أثناء تصدير النسخة الاحتياطية."
            }
            try {
                diagnostics.record(
                    id,
                    if (fatal is OutOfMemoryError) "FATAL_OUT_OF_MEMORY" else "FATAL_VM_ERROR",
                    lastProgressStage,
                    lastProgressDone,
                    lastProgressTotal,
                    fatalDescription,
                    fatal.javaClass.name
                )
            } catch (diagnosticFailure: Throwable) {
                // Never replace the original fatal error with a second failure while
                // attempting to persist diagnostics under memory pressure.
                if (diagnosticFailure is ThreadDeath) throw diagnosticFailure
            }
            throw fatal
        } catch (error: Throwable) {
            // WorkManager otherwise converts uncaught non-Exception failures into an
            // empty FAILED WorkInfo, hiding the actual cause from the owner.
            if (error is VirtualMachineError || error is ThreadDeath) throw error
            val diagnostic = describeFailure(error)
            Log.e(TAG, "Encrypted backup failed on attempt ${runAttemptCount + 1}", error)
            val retryable = error !is LinkageError && isRetryableFailure(error, diagnostic)
            if (retryable && runAttemptCount < MAX_RETRIES) {
                // Persist the original exception before returning. Progress is only a UI
                // hint and must never be allowed to replace the failure that triggered retry.
                recordDiagnosticSafely(
                    diagnostics, "RETRY_PENDING", "تعذر إكمال الكتابة؛ سيعيد WorkManager المحاولة",
                    error = diagnostic, errorClass = error.javaClass.name
                )
                Result.retry()
            } else {
                recordDiagnosticSafely(
                    diagnostics, "FAILED", "فشل نهائي أثناء إنشاء النسخة أو الكتابة إلى موفر الملفات",
                    error = diagnostic, errorClass = error.javaClass.name
                )
                deleteSecret = true
                releaseDestinationPermission = true
                // CreateDocument creates the destination before WorkManager starts.
                // Remove that placeholder if the final attempt failed.
                runCatching { applicationContext.contentResolver.delete(destinationUri, null, null) }
                Result.failure(workDataOf(
                    KEY_ERROR to diagnostic,
                    KEY_LAST_ERROR to diagnostic,
                    KEY_ERROR_CLASS to error.javaClass.name
                ))
            }
        } finally {
            if (releaseDestinationPermission) {
                runCatching {
                    applicationContext.contentResolver.releasePersistableUriPermission(
                        destinationUri,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
            }
            if (deleteSecret) runCatching { secretStore.delete(secretId) }
                .onFailure { Log.w(TAG, "Could not remove the completed export credential envelope", it) }
        }
    }

    // CoroutineWorker finalizes onStopped(); cancellation is journaled in doWork's catch.
    // If Android kills the process outright, the durable RUNNING journal is reconciled
    // with WorkManager's terminal WorkInfo by BackupViewModel after the next launch.

    /**
     * Diagnostics are best-effort: a journal I/O failure must never mask the
     * original export exception or turn a successful backup into a failed one.
     */
    private fun recordDiagnosticSafely(
        diagnostics: BackupExportDiagnostics,
        state: String,
        stage: String,
        done: Long = 0L,
        total: Long = 0L,
        error: String? = null,
        errorClass: String? = null
    ) {
        try {
            if (!diagnostics.record(id, state, stage, done, total, error, errorClass)) {
                Log.e(TAG, "Backup diagnostic journal commit returned false (workId=$id, state=$state)")
            }
        } catch (journalError: Exception) {
            Log.e(TAG, "Could not persist backup diagnostic (workId=$id, state=$state)", journalError)
        }
    }

    private fun describeFailure(error: Throwable): String {
        val messages = generateSequence(error) { it.cause }
            .take(6)
            .mapNotNull { it.message?.trim()?.takeIf(String::isNotBlank) }
            .distinct()
            .toList()
        return messages.joinToString(" ← ").take(1200)
            .ifBlank { error.javaClass.simpleName.ifBlank { "خطأ غير معروف" } }
    }

    private fun isRetryableFailure(error: Throwable, diagnostic: String): Boolean {
        val text = diagnostic.lowercase()
        val permanentFailure = listOf(
            "no space left", "enospc", "disk full", "database or disk is full",
            "permission denied", "eacces", "file not found", "not found",
            "sha-256", "بصمة", "لا يطابق", "غير موجود", "تغيرت بيانات", "تغير حجم"
        ).any(text::contains)
        if (permanentFailure) return false
        return error !is SecurityException &&
            error !is IllegalArgumentException &&
            error !is IllegalStateException
    }

    private fun backupDisplayName(uri: Uri): String {
        val displayName = applicationContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            } else null
        }
        return displayName?.takeIf(String::isNotBlank)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: "نسخة احتياطية ${System.currentTimeMillis()}"
    }

    private fun readPersistedDocumentSize(uri: Uri): Long? = runCatching {
        applicationContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIndex >= 0 && cursor.moveToFirst() && !cursor.isNull(sizeIndex)) {
                cursor.getLong(sizeIndex).takeIf { it >= 0L }
            } else {
                null
            }
        }
    }.getOrNull()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText("جاري إنشاء النسخة الاحتياطية المشفرة...")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "مهام النسخ الاحتياطي",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "daleel_backup_export_singleton"
        const val TAG = "daleel_backup_export"
        const val CHANNEL_ID = "daleel_backup_export"
        const val NOTIFICATION_ID = 2003
        const val MAX_RETRIES = 2
        const val MIN_VALID_BACKUP_BYTES = 64L
        const val DIAGNOSTIC_PROGRESS_INTERVAL_MS = 1_000L

        const val KEY_OUTPUT_URI = "backup_output_uri"
        const val KEY_OUTPUT_URI_TAG_PREFIX = "backup_output_uri:"
        const val KEY_SECRET_ID = "backup_credentials_secret_id"
        const val KEY_BACKUP_TYPE = "backup_type"
        const val KEY_SELECTED_EXTERNAL_SOURCE_IDS = "backup_selected_external_source_ids"
        const val KEY_PROGRESS_DONE = "backup_progress_done"
        const val KEY_PROGRESS_TOTAL = "backup_progress_total"
        const val KEY_STAGE = "backup_stage"
        const val KEY_LAST_ERROR = "backup_last_error"
        const val KEY_ERROR_CLASS = "backup_error_class"
        const val KEY_RESULT_ENTRIES = "backup_result_entries"
        const val KEY_RESULT_COMPACT_PHONES = "backup_result_compact_phones"
        const val KEY_RESULT_COMPACT_NAMES = "backup_result_compact_names"
        const val KEY_RESULT_COMPACT_NAME_ONLY = "backup_result_compact_name_only"
        const val KEY_RESULT_CREATED_AT = "backup_result_created_at"
        const val KEY_RESULT_BACKUP_BYTES = "backup_result_bytes"
        const val KEY_RESULT_SQLITE_SOURCES = "backup_result_sqlite_sources"
        const val KEY_RESULT_SQLITE_BYTES = "backup_result_sqlite_bytes"
        const val KEY_RESULT_SMS_ARCHIVES = "backup_result_sms_archives"
        const val KEY_RESULT_SMS_FILES = "backup_result_sms_files"
        const val KEY_RESULT_SMS_MESSAGES = "backup_result_sms_messages"
        const val KEY_RESULT_BACKUP_TYPE = "backup_result_type"
        const val KEY_ERROR = "backup_error"
    }
}
