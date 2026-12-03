package com.example.domain.importer

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.DaleelApplication

/** Runs the sidecar index build off the UI and call-screening threads. */
class ExternalSqliteIndexWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sourceId = inputData.getLong(KEY_SOURCE_ID, -1L)
        if (sourceId <= 0L) return Result.failure()
        return try {
            val app = applicationContext as? DaleelApplication
                ?: return Result.failure()
            app.container.externalSqliteSources.buildAuxiliaryIndex(sourceId)
            Result.success()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(
                androidx.work.workDataOf("error" to (error.message ?: "فشل بناء الفهرس المساعد"))
            )
        }
    }

    companion object {
        const val KEY_SOURCE_ID = "external_sqlite_source_id"
        const val TAG = "external_sqlite_auxiliary_index"
    }
}
