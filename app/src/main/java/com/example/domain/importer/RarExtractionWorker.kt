package com.example.domain.importer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Durable foreground extraction for large SAF RAR sources. The only bytes kept in the
 * Android process heap are the bounded 1 MiB native read/write and hash buffers.
 */
class RarExtractionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val uriText = inputData.getString(KEY_URI)
            ?: return Result.failure(errorData("رابط ملف RAR غير موجود."))
        val uri = uriText.toUri()
        val expectedSize = inputData.getLong(KEY_EXPECTED_SIZE, -1L)
        ensureNotificationChannel()
        setForeground(foregroundInfo("بدء استخراج قاعدة البيانات من RAR", 0L, 0L))

        return try {
            val app = applicationContext
            val store = SqliteSourceFileStore(app.contentResolver, app.filesDir, app)
            var lastUpdate = 0L
            val staged = store.stage(uri, expectedSizeBytes = expectedSize) { extracted ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastUpdate >= NOTIFICATION_INTERVAL_MS) {
                    lastUpdate = now
                    val label = "استخراج قاعدة البيانات: ${formatBytes(extracted)} مستخرجة"
                    // SAF archive length is the compressed size, not the uncompressed DB size.
                    // Show extracted GiB and an indeterminate bar until the native header supplies
                    // a trustworthy expanded length; never display a misleading percentage.
                    val info = foregroundInfo(label, extracted, 0L)
                    (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                        .notify(NOTIFICATION_ID, info.notification)
                    setProgressAsync(
                        Data.Builder()
                            .putLong(KEY_PROGRESS_BYTES, extracted)
                            .putLong(KEY_EXPECTED_SIZE, expectedSize)
                            .putString(KEY_STAGE, label)
                            .build()
                    )
                }
            }
            Result.success(
                Data.Builder()
                    .putString(KEY_RESULT_PATH, staged.file.absolutePath)
                    .putString(KEY_RESULT_URI, staged.originalUri)
                    .putLong(KEY_RESULT_SIZE, staged.sizeBytes)
                    .putString(KEY_RESULT_SHA256, staged.sha256)
                    .build()
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(errorData(
                when (error) {
                    is OutOfMemoryError -> "تعذرت متابعة فك ضغط RAR بسبب نفاد ذاكرة النظام. لم تُعتمد قاعدة جزئية."
                    else -> error.message ?: "حدث خطأ غير معروف أثناء استخراج RAR."
                }
            ))
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "استخراج قواعد البيانات", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun foregroundInfo(message: String, done: Long, total: Long): ForegroundInfo {
        val notification: Notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("دليل الأرقام")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(
                100,
                if (total > 0L) ((done.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100) else 0,
                total <= 0L
            )
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // The typed foreground-service overload and DATA_SYNC constant were added in API 29.
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            // Keep API 24–28 compatible with the original two-argument constructor.
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun errorData(message: String) =
        Data.Builder().putString(KEY_ERROR, message).build()

    private fun formatBytes(value: Long): String {
        val gb = value.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) String.format(Locale.US, "%.2f GB", gb)
        else String.format(Locale.US, "%.1f MB", value / (1024.0 * 1024.0))
    }

    companion object {
        const val KEY_URI = "rar_uri"
        const val KEY_EXPECTED_SIZE = "rar_expected_size"
        const val KEY_PROGRESS_BYTES = "rar_progress_bytes"
        const val KEY_STAGE = "rar_stage"
        const val KEY_RESULT_PATH = "rar_result_path"
        const val KEY_RESULT_URI = "rar_result_uri"
        const val KEY_RESULT_SIZE = "rar_result_size"
        const val KEY_RESULT_SHA256 = "rar_result_sha256"
        const val KEY_ERROR = "rar_error"
        const val TAG = "large-rar-extraction"
        private const val CHANNEL_ID = "large_rar_extraction"
        private const val NOTIFICATION_ID = 7142
        private const val NOTIFICATION_INTERVAL_MS = 500L
    }
}
