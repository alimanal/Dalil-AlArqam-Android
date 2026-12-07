package com.example.security

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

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
        val destinationUri = Uri.parse(uriText)
        var deleteSecret = false

        return try {
            setForeground(getForegroundInfo())
            setProgress(workDataOf(KEY_STAGE to "جاري تجهيز النسخة الاحتياطية المشفرة..."))
            val credentials = secretStore.read(secretId)
            // Build and authenticate the complete archive privately before touching the
            // user-selected destination. A failed export must never leave a truncated 0-byte file.
            val stagedBackup = File.createTempFile(
                "daleel-backup-export-", ".tmp", applicationContext.cacheDir
            )
            try {
                val manifest = FileOutputStream(stagedBackup).use { output ->
                    app.container.backupEngine.createEncryptedBackup(
                        outputStream = output,
                        ownerPin = credentials.ownerPin,
                        recoveryKey = credentials.recoveryKey,
                        onProgress = { done, total ->
                            setProgressAsync(
                                workDataOf(
                                    KEY_PROGRESS_DONE to done,
                                    KEY_PROGRESS_TOTAL to total,
                                    KEY_STAGE to "جاري تصدير السجلات وتشفيرها..."
                                )
                            )
                        }
                    )
                }

                check(stagedBackup.isFile && stagedBackup.length() > MIN_VALID_BACKUP_BYTES) {
                    "اكتمل إنشاء الأرشيف لكن حجمه غير صالح؛ لم يتم استبدال الملف المحدد"
                }
                currentCoroutineContext().ensureActive()

                val copiedBytes = applicationContext.contentResolver.openOutputStream(destinationUri, "wt")
                    ?.use { output ->
                        FileInputStream(stagedBackup).use { input ->
                            input.copyTo(output, COPY_BUFFER_BYTES).also { output.flush() }
                        }
                    } ?: throw IllegalStateException("تعذر فتح الملف المحدد للكتابة")

                check(copiedBytes == stagedBackup.length()) {
                    "لم تكتمل كتابة النسخة الاحتياطية؛ حجم البيانات المنقولة غير مطابق"
                }
                currentCoroutineContext().ensureActive()
                deleteSecret = true
                Result.success(
                    workDataOf(
                        KEY_RESULT_ENTRIES to manifest.entriesCount,
                        KEY_RESULT_CREATED_AT to manifest.createdAt,
                        KEY_RESULT_BACKUP_BYTES to copiedBytes
                    )
                )
            } finally {
                stagedBackup.delete()
            }
        } catch (cancelled: CancellationException) {
            // Keep the encrypted credential envelope; WorkManager may reschedule after a stop.
            throw cancelled
        } catch (error: Exception) {
            if (runAttemptCount < MAX_RETRIES) {
                setProgress(workDataOf(KEY_STAGE to "تعذرت المتابعة مؤقتاً؛ ستتم إعادة المحاولة تلقائياً."))
                Result.retry()
            } else {
                deleteSecret = true
                // CreateDocument creates an empty document before WorkManager starts.
                // Remove that placeholder if the final attempt failed so users never keep a
                // misleading 0-byte "successful-looking" backup.
                runCatching { applicationContext.contentResolver.delete(destinationUri, null, null) }
                Result.failure(workDataOf(KEY_ERROR to (error.message ?: "فشل إنشاء النسخة الاحتياطية")))
            }
        } finally {
            if (deleteSecret) secretStore.delete(secretId)
        }
    }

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
        const val COPY_BUFFER_BYTES = 256 * 1024

        const val KEY_OUTPUT_URI = "backup_output_uri"
        const val KEY_SECRET_ID = "backup_credentials_secret_id"
        const val KEY_PROGRESS_DONE = "backup_progress_done"
        const val KEY_PROGRESS_TOTAL = "backup_progress_total"
        const val KEY_STAGE = "backup_stage"
        const val KEY_RESULT_ENTRIES = "backup_result_entries"
        const val KEY_RESULT_CREATED_AT = "backup_result_created_at"
        const val KEY_RESULT_BACKUP_BYTES = "backup_result_bytes"
        const val KEY_ERROR = "backup_error"
    }
}
