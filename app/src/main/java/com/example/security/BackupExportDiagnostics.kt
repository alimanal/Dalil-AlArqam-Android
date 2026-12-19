package com.example.security

import android.content.Context
import android.annotation.SuppressLint
import androidx.work.WorkInfo
import java.util.UUID

data class BackupExportDiagnostic(
    val workId: UUID, val state: String, val stage: String,
    val done: Long, val total: Long, val error: String?,
    val errorClass: String?, val updatedAt: Long
)

internal fun describeBackupWorkStopReason(stopReason: Int): String = when (stopReason) {
    WorkInfo.STOP_REASON_NOT_STOPPED ->
        "رمز -256 يعني أن WorkManager لا يسجل إيقاف العامل؛ وليس سبباً لفشل التصدير."
    WorkInfo.STOP_REASON_UNKNOWN ->
        "WorkManager لا يعرف سبب الإيقاف؛ راجع سجل العامل المرتبط بمعرّف المهمة."
    else -> "رمز إيقاف Android/WorkManager: $stopReason"
}

internal fun describeFatalBackupWorkerError(
    error: VirtualMachineError,
    heapUsedBytes: Long,
    heapMaxBytes: Long
): String {
    val reason = if (error is OutOfMemoryError) {
        "نفدت ذاكرة التطبيق أثناء تصدير النسخة الاحتياطية (OutOfMemoryError)."
    } else {
        "حدث خطأ حرج في آلة تشغيل التطبيق أثناء تصدير النسخة الاحتياطية."
    }
    val detail = error.message?.takeIf { it.isNotBlank() }?.take(320)
        ?.let { "تفاصيل الخطأ: $it." }
    val origin = error.stackTrace.firstOrNull()?.let {
        "موضع الخطأ: ${it.className}.${it.methodName}:${it.lineNumber}."
    }
    val memory = if (heapMaxBytes > 0L) {
        val mebibyte = 1024L * 1024L
        val used = heapUsedBytes.coerceAtLeast(0L) / mebibyte
        val maximum = heapMaxBytes / mebibyte
        "آخر قياس لذاكرة Java: $used من $maximum ميغابايت."
    } else {
        null
    }
    return listOfNotNull(reason, detail, origin, memory).joinToString(" ")
}

/** Durable, non-secret journal. WorkManager progress alone can be lost on abrupt OS stops. */
class BackupExportDiagnostics(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    @SuppressLint("UseKtx") // Synchronous commit result is returned to preserve durable-journal failure reporting.
    @Synchronized
    fun record(workId: UUID, state: String, stage: String, done: Long = 0L, total: Long = 0L, error: String? = null, errorClass: String? = null): Boolean =
        preferences.edit()
            .putString(KEY_WORK_ID, workId.toString())
            .putString(KEY_STATE, state)
            .putString(KEY_STAGE, stage.take(500))
            .putLong(KEY_DONE, done.coerceAtLeast(0L))
            .putLong(KEY_TOTAL, total.coerceAtLeast(0L))
            .putString(KEY_ERROR, error?.take(1_500))
            .putString(KEY_ERROR_CLASS, errorClass?.take(250))
            .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            .commit()

    @Synchronized
    fun latestWorkId(): UUID? = preferences.getString(KEY_WORK_ID, null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    @Synchronized
    fun read(workId: UUID): BackupExportDiagnostic? {
        if (preferences.getString(KEY_WORK_ID, null) != workId.toString()) return null
        return BackupExportDiagnostic(
            workId,
            preferences.getString(KEY_STATE, "UNKNOWN") ?: "UNKNOWN",
            preferences.getString(KEY_STAGE, "لم تسجل مرحلة تنفيذ") ?: "لم تسجل مرحلة تنفيذ",
            preferences.getLong(KEY_DONE, 0L), preferences.getLong(KEY_TOTAL, 0L),
            preferences.getString(KEY_ERROR, null), preferences.getString(KEY_ERROR_CLASS, null),
            preferences.getLong(KEY_UPDATED_AT, 0L)
        )
    }

    companion object {
        private const val PREFERENCES = "backup_export_diagnostics_v1"
        private const val KEY_WORK_ID = "work_id"
        private const val KEY_STATE = "state"
        private const val KEY_STAGE = "stage"
        private const val KEY_DONE = "done"
        private const val KEY_TOTAL = "total"
        private const val KEY_ERROR = "error"
        private const val KEY_ERROR_CLASS = "error_class"
        private const val KEY_UPDATED_AT = "updated_at"
    }
}
