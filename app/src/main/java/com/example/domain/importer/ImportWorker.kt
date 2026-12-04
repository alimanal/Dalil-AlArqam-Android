package com.example.domain.importer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DaleelApplication
import com.example.R
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

class ImportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val tempFilePath = inputData.getString(KEY_TEMP_FILE_PATH) ?: return Result.failure()
        val fileName = inputData.getString(KEY_FILE_NAME) ?: return Result.failure()
        val uriHash = inputData.getString(KEY_URI_HASH) ?: ""
        val sourceTypeName = inputData.getString(KEY_SOURCE_TYPE) ?: return Result.failure()
        val defaultRegion = inputData.getString(KEY_DEFAULT_REGION) ?: "YE"
        val mappingsJson = inputData.getString(KEY_MAPPINGS_JSON)

        val file = File(tempFilePath)
        if (!file.exists()) return Result.failure(workDataOf(KEY_ERROR to "الملف المؤقت غير موجود"))

        val sourceType = runCatching { ImportSourceType.valueOf(sourceTypeName) }.getOrNull()
            ?: return Result.failure(workDataOf(KEY_ERROR to "نوع ملف غير مدعوم"))

        val app = applicationContext as DaleelApplication
        val engine = app.container.importEngine
        // Promote the operation before parsing so it can continue when the UI is backgrounded.
        setForeground(getForegroundInfo())
        var deleteStagedFile = true
        return try {
            val sheets = SpreadsheetImporter.parseFile(file, sourceType)
            currentCoroutineContext().ensureActive()
            val mappings = if (!mappingsJson.isNullOrBlank()) {
                Json.decodeFromString<List<SerializableSheetMapping>>(mappingsJson).map {
                    SheetColumnMapping(
                        sheetOrTableName = it.sheetOrTableName,
                        include = it.include,
                        hasHeaderRow = it.hasHeaderRow,
                        nameColumnIndex = it.nameColumnIndex,
                        phoneColumnIndices = it.phoneColumnIndices
                    )
                }
            } else {
                sheets.map {
                    SheetColumnMapping(
                        sheetOrTableName = it.name,
                        include = true,
                        hasHeaderRow = it.hasHeaderRow,
                        nameColumnIndex = it.detectedNameColumn,
                        phoneColumnIndices = it.detectedPhoneColumns
                    )
                }
            }

            val candidates = engine.extractCandidatesFromSheets(sheets, mappings)
            currentCoroutineContext().ensureActive()
            val (_, entities) = engine.buildPreview(
                fileName = fileName,
                fileUriHash = uriHash,
                sourceType = sourceType,
                sheetOrTableCount = sheets.size,
                candidates = candidates,
                defaultRegion = defaultRegion
            )

            currentCoroutineContext().ensureActive()
            val contentHash = ImportEngine.sha256(file)
            currentCoroutineContext().ensureActive()
            val result = engine.commitImportTransaction(
                fileName = fileName,
                fileUriHash = uriHash,
                contentHash = contentHash,
                sourceType = sourceType,
                sheetOrTableCount = sheets.size,
                preparedEntries = entities,
                onProgress = { done, total ->
                    setProgressAsync(workDataOf(KEY_PROGRESS_DONE to done, KEY_PROGRESS_TOTAL to total))
                }
            )

            Result.success(
                workDataOf(
                    KEY_RESULT_COUNT to result.insertedCount,
                    KEY_RESULT_SOURCE_ID to result.sourceId
                )
            )
        } catch (cancelled: CancellationException) {
            // WorkManager also cancels a running worker when the OS stops its foreground
            // execution (process pressure, time limits, or constraints). Keep the staged
            // input so a scheduler can safely enqueue/resume the same import later.
            // Explicit user cancellation must clean this file through the task owner only
            // after WorkManager confirms the work reached the CANCELLED terminal state.
            deleteStagedFile = false
            throw cancelled
        } catch (e: Exception) {
            // Preserve the staged input for WorkManager retries. A terminal failure is
            // reported only after the bounded retry budget has been exhausted.
            if (runAttemptCount < MAX_RETRIES) {
                deleteStagedFile = false
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR to (e.message ?: "فشل الاستيراد")))
            }
        } finally {
            if (deleteStagedFile) file.delete()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText("جاري استيراد البيانات إلى القاعدة المشفرة...")
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        applicationContext.getString(R.string.import_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    @kotlinx.serialization.Serializable
    data class SerializableSheetMapping(
        val sheetOrTableName: String,
        val include: Boolean,
        val hasHeaderRow: Boolean,
        val nameColumnIndex: Int?,
        val phoneColumnIndices: List<Int>
    )

    companion object {
        const val CHANNEL_ID = "daleel_import_channel"
        const val NOTIFICATION_ID = 2001
        const val MAX_RETRIES = 2

        const val KEY_TEMP_FILE_PATH = "temp_file_path"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_URI_HASH = "uri_hash"
        const val KEY_SOURCE_TYPE = "source_type"
        const val KEY_DEFAULT_REGION = "default_region"
        const val KEY_MAPPINGS_JSON = "mappings_json"

        const val KEY_PROGRESS_DONE = "progress_done"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_RESULT_COUNT = "result_count"
        const val KEY_RESULT_SOURCE_ID = "result_source_id"
        const val KEY_ERROR = "error"

        fun encodeMappings(mappings: List<SheetColumnMapping>): String {
            return Json.encodeToString(
                mappings.map {
                    SerializableSheetMapping(
                        it.sheetOrTableName,
                        it.include,
                        it.hasHeaderRow,
                        it.nameColumnIndex,
                        it.phoneColumnIndices
                    )
                }
            )
        }
    }
}
