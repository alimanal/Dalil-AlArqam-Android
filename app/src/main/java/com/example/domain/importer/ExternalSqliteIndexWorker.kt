package com.example.domain.importer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.R
import kotlinx.coroutines.CancellationException

/** Runs the sidecar index build off the UI and call-screening threads. */
class ExternalSqliteIndexWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sourceId = inputData.getLong(KEY_SOURCE_ID, -1L)
        if (sourceId <= 0L) return Result.failure()
        return try {
            setForeground(getForegroundInfo())
            setProgress(workDataOf(KEY_STAGE to "جارٍ فحص قاعدة المصدر وإعداد فهرس البحث..."))
            val app = applicationContext as? DaleelApplication
                ?: return Result.failure(workDataOf(KEY_ERROR to "تعذر تهيئة التطبيق"))
            app.container.externalSqliteSources.prepareSource(sourceId)
            Result.success(workDataOf(KEY_STAGE to "اكتمل إعداد فهرس البحث"))
        } catch (error: ExternalSqliteCredentialRequiredException) {
            setProgress(workDataOf(KEY_STAGE to error.message.orEmpty()))
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: "يلزم فتح قاعدة البيانات المشفرة مجدداً.")))
        } catch (error: CancellationException) {
            // WorkManager may stop this worker because of system limits. The sidecar builder
            // persists checkpoints; allow WorkManager to reschedule rather than deleting it.
            throw error
        } catch (error: Exception) {
            if (runAttemptCount < MAX_RETRIES) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(KEY_ERROR to (error.message ?: "فشل بناء الفهرس المساعد"))
                )
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText("جارٍ إعداد فهرس البحث لقاعدة البيانات الخارجية...")
            .setOngoing(true)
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
                        applicationContext.getString(R.string.import_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    companion object {
        const val KEY_SOURCE_ID = "external_sqlite_source_id"
        const val KEY_STAGE = "external_sqlite_index_stage"
        const val KEY_ERROR = "error"
        const val TAG = "external_sqlite_auxiliary_index"
        const val CHANNEL_ID = "external_sqlite_index_channel"
        const val NOTIFICATION_ID = 2002
        const val MAX_RETRIES = 2
    }
}
