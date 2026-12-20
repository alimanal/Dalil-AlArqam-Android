package com.example.ui.viewmodel

import androidx.core.net.toUri
import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import com.example.DaleelApplication
import com.example.security.BackupManifest
import com.example.security.BackupPreviewResult
import com.example.security.BackupExportSecretStore
import com.example.security.BackupRecoveryIndexEntry
import com.example.security.BackupExportDiagnostics
import com.example.security.describeBackupWorkStopReason
import com.example.security.BackupExportWorker
import com.example.security.AppUserRole
import com.example.security.StandardPinResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit

data class BackupUiState(
    val isWorking: Boolean = false,
    val lastExportedManifest: BackupManifest? = null,
    val restorePreview: BackupPreviewResult? = null,
    val message: String? = null,
    val error: String? = null,
    val exportProgressDone: Long = 0L,
    val exportProgressTotal: Long = 0L,
    val exportStage: String? = null,
    val recoveryIndex: List<BackupRecoveryIndexEntry> = emptyList()
)

class BackupViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as DaleelApplication
    private val backupEngine = app.container.backupEngine
    private val securityManager = app.container.securityManager
    private val userAccounts = app.container.userAccounts
    private val workManager = WorkManager.getInstance(app)
    private val secretStore = BackupExportSecretStore(app)
    private val _uiState = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()
    private var activeExportWorkId: UUID? = null
    private var exportWorkLiveData: LiveData<WorkInfo?>? = null
    private var exportWorkObserver: Observer<WorkInfo?>? = null
    private var clearBackupScreenWhenIdle = false

    init {
        viewModelScope.launch {
            _uiState.collect { clearBackupScreenIfIdle() }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val savedIndex = if (userAccounts.currentRole() == AppUserRole.OWNER) {
                runCatching { secretStore.listRecoveryIndex() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            withContext(Dispatchers.Main.immediate) {
                _uiState.value = _uiState.value.copy(recoveryIndex = savedIndex)
            }
            val active = runCatching {
                val workInfos = workManager.getWorkInfosForUniqueWork(BackupExportWorker.UNIQUE_WORK_NAME).get()
                workInfos.firstOrNull { !it.state.isFinished }
                    ?: BackupExportDiagnostics(app).latestWorkId()
                        ?.let { workManager.getWorkInfoById(it).get() }
                        ?.takeIf { it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED }
            }.getOrNull()
            if (active != null) {
                withContext(Dispatchers.Main.immediate) {
                    activeExportWorkId = active.id
                    observeExportWork(active.id)
                }
            }
        }
    }

    fun clearScreenStateOnExit() {
        clearBackupScreenWhenIdle = true
        clearBackupScreenIfIdle()
    }

    private fun clearBackupScreenIfIdle() {
        if (!clearBackupScreenWhenIdle || _uiState.value.isWorking) return
        clearBackupScreenWhenIdle = false
        val current = _uiState.value
        backupEngine.disposePreview(current.restorePreview)
        _uiState.value = current.copy(
            lastExportedManifest = null,
            restorePreview = null,
            message = null,
            error = null,
            exportProgressDone = 0L,
            exportProgressTotal = 0L,
            exportStage = null
        )
    }

    private fun clearExportObservation() {
        val liveData = exportWorkLiveData
        val observer = exportWorkObserver
        if (liveData != null && observer != null) liveData.removeObserver(observer)
        exportWorkLiveData = null
        exportWorkObserver = null
    }

    private fun outputUriFromWorkInfo(info: WorkInfo): Uri? {
        val uriText = info.tags
            .firstOrNull { it.startsWith(BackupExportWorker.KEY_OUTPUT_URI_TAG_PREFIX) }
            ?.removePrefix(BackupExportWorker.KEY_OUTPUT_URI_TAG_PREFIX)
            ?: return null
        return runCatching { uriText.toUri() }.getOrNull()
    }

    private fun resolveBackupDisplayName(uri: Uri, fallback: String): String {
        return runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                } else null
            }
        }.getOrNull()?.takeIf(String::isNotBlank)?.take(240) ?: fallback.take(240)
    }

    private fun releaseExportUriPermission(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.fold(onSuccess = {}, onFailure = {})
        }
    }

    private fun deleteIncompleteExportDocument(info: WorkInfo) {
        val uri = outputUriFromWorkInfo(info) ?: return
        // CreateDocument creates the destination before WorkManager starts. Remove
        // it on terminal failure/cancellation so an empty or partial backup is not
        // left looking like a valid archive in the user's document picker.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.contentResolver.delete(uri, null, null) }
                .fold(onSuccess = {}, onFailure = {})
            runCatching {
                app.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.fold(onSuccess = {}, onFailure = {})
        }
    }

    private fun observeExportWork(workId: UUID) {
        clearExportObservation()
        val liveData = workManager.getWorkInfoByIdLiveData(workId)
        val observer = Observer<WorkInfo?> { info ->
            if (info == null) return@Observer
            val current = _uiState.value
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> {
                    outputUriFromWorkInfo(info)?.let(::releaseExportUriPermission)
                    val backupType = info.outputData.getString(BackupExportWorker.KEY_RESULT_BACKUP_TYPE) ?: "DIRECTORY"
                    val count = info.outputData.getLong(BackupExportWorker.KEY_RESULT_ENTRIES, 0L)
                    val compactPhones = info.outputData.getLong(BackupExportWorker.KEY_RESULT_COMPACT_PHONES, 0L)
                    val compactNames = info.outputData.getLong(BackupExportWorker.KEY_RESULT_COMPACT_NAMES, 0L)
                    val compactNameOnly = info.outputData.getLong(BackupExportWorker.KEY_RESULT_COMPACT_NAME_ONLY, 0L)
                    val smsArchives = info.outputData.getLong(BackupExportWorker.KEY_RESULT_SMS_ARCHIVES, 0L)
                    val smsFiles = info.outputData.getLong(BackupExportWorker.KEY_RESULT_SMS_FILES, 0L)
                    val smsMessages = info.outputData.getLong(BackupExportWorker.KEY_RESULT_SMS_MESSAGES, 0L)
                    val completedCount = if (backupType == "SMS_ARCHIVES") smsArchives + smsFiles + smsMessages else count
                    val bytes = info.outputData.getLong(BackupExportWorker.KEY_RESULT_BACKUP_BYTES, 0L)
                    val formattedSize = Formatter.formatShortFileSize(app, bytes)
                    val sqliteSources = info.outputData.getLong(BackupExportWorker.KEY_RESULT_SQLITE_SOURCES, 0L)
                    val sqliteBytes = info.outputData.getLong(BackupExportWorker.KEY_RESULT_SQLITE_BYTES, 0L)
                    val sqliteSummary = if (sqliteSources > 0L) {
                        "، و" + sqliteSources + " قاعدة SQLite مرفقة بحجم " + Formatter.formatShortFileSize(app, sqliteBytes)
                    } else {
                        "، دون قواعد SQLite خارجية"
                    }
                    _uiState.value = current.copy(
                        isWorking = false,
                        recoveryIndex = current.recoveryIndex,
                        message = if (backupType == "SMS_ARCHIVES") {
                            "تم إنشاء نسخة أرشيف الرسائل المشفرة بنجاح (" + smsArchives + " أرشيف، " +
                                smsFiles + " ملف، " + smsMessages + " رسالة، حجم الملف " + formattedSize + ")."
                        } else {
                            "تم إنشاء نسخة دليل الأرقام المشفرة وحفظها بنجاح (" + compactPhones + " رقم، " +
                                compactNames + " اسم مرتبط برقم، " + compactNameOnly + " اسم دون رقم، " + count + " سجل قديم" +
                                sqliteSummary + "، حجم الملف " + formattedSize + ")."
                        },
                        error = null,
                        exportProgressDone = completedCount,
                        exportProgressTotal = completedCount,
                        exportStage = "اكتمل التصدير"
                    )
                    activeExportWorkId = null
                    refreshRecoveryIndex()
                    clearExportObservation()
                }
                WorkInfo.State.FAILED -> {
                    deleteIncompleteExportDocument(info)
                    val savedDiagnostic = BackupExportDiagnostics(app).read(info.id)
                    val workerError = info.outputData.getString(BackupExportWorker.KEY_ERROR)
                        ?: info.progress.getString(BackupExportWorker.KEY_LAST_ERROR)
                        ?: savedDiagnostic?.error
                    val errorClass = info.outputData.getString(BackupExportWorker.KEY_ERROR_CLASS)
                        ?: info.progress.getString(BackupExportWorker.KEY_ERROR_CLASS)
                        ?: savedDiagnostic?.errorClass
                    val lastStage = info.progress.getString(BackupExportWorker.KEY_STAGE)
                        ?: savedDiagnostic?.stage
                        ?: current.exportStage
                        ?: "لم تسجل المهمة مرحلة تنفيذ"
                    val done = info.progress.getLong(BackupExportWorker.KEY_PROGRESS_DONE, savedDiagnostic?.done ?: 0L)
                    val total = info.progress.getLong(BackupExportWorker.KEY_PROGRESS_TOTAL, savedDiagnostic?.total ?: 0L)
                    // WorkManager 2.10 exposes getStopReason(), but use reflection so
                    // diagnostics remain safe on framework/API combinations that omit it.
                    val stopReason = runCatching {
                        info.javaClass.getMethod("getStopReason").invoke(info) as? Int
                    }.getOrNull()
                    val diagnostic = buildString {
                        when {
                            !workerError.isNullOrBlank() -> append(workerError)
                            savedDiagnostic?.state == "RUNNING" || savedDiagnostic?.state == "RETRY_PENDING" ->
                                append("انتهى عامل النسخ بحالة FAILED قبل حفظ نتيجة الفشل التفصيلية. بقي سجل التشخيص في حالة ")
                                    .append(savedDiagnostic.state).append("؛ قد يكون العامل قد تعطل خارج مسار معالجة الاستثناء.")
                            else -> append("فشل تصدير النسخة، لكن لم تتوفر رسالة خطأ محفوظة من العامل.")
                        }
                        append("\nعدد المحاولات: ").append(info.runAttemptCount)
                        append("\nمرحلة التنفيذ الأخيرة: ").append(lastStage)
                        if (total > 0L) append("\nآخر تقدم محفوظ: ").append(done).append(" من ").append(total)
                        if (errorClass != null) append("\nنوع الخطأ: ").append(errorClass)
                        savedDiagnostic?.state?.let { append("\nحالة سجل التشخيص: ").append(it) }
                        append("\nمعرّف مهمة النسخ: ").append(info.id)
                        append("\nحالة المهمة: ").append(info.state)
                        if (stopReason == null) {
                            append("\nتعذر الحصول على رمز الإيقاف من إصدار WorkManager الحالي.")
                        } else {
                            append("\n").append(describeBackupWorkStopReason(stopReason))
                        }
                    }
                    _uiState.value = current.copy(
                        isWorking = false,
                        error = diagnostic,
                        exportStage = null
                    )
                    activeExportWorkId = null
                    clearExportObservation()
                }
                WorkInfo.State.CANCELLED -> {
                    deleteIncompleteExportDocument(info)
                    val savedDiagnostic = BackupExportDiagnostics(app).read(info.id)
                    val stopReason = runCatching { info.javaClass.getMethod("getStopReason").invoke(info) as? Int }.getOrNull()
                    val detail = buildString {
                        val interruptedWithoutCallback = savedDiagnostic?.state == "RUNNING" || savedDiagnostic?.state == "RETRY_PENDING"
                        append(savedDiagnostic?.error ?: if (interruptedWithoutCallback) {
                            "انقطعت مهمة النسخ أثناء التنفيذ قبل أن تتمكن من تسجيل مسار الإنهاء؛ يرجح أن النظام أوقف العملية أو انقطعت الكتابة إلى موفر الملفات."
                        } else {
                            "تم إلغاء مهمة إنشاء النسخة الاحتياطية أو أوقفها النظام."
                        })
                        savedDiagnostic?.stage?.let { append("\\nآخر مرحلة محفوظة: ").append(it) }
                        if ((savedDiagnostic?.total ?: 0L) > 0L) append("\\nآخر تقدم محفوظ: ").append(savedDiagnostic?.done ?: 0L).append(" من ").append(savedDiagnostic?.total)
                        savedDiagnostic?.errorClass?.let { append("\\nنوع الخطأ المسجل: ").append(it) }
                        append("\\nحالة سجل التشخيص: ").append(savedDiagnostic?.state ?: "غير متاحة")
                        append("\\nرمز إيقاف Android/WorkManager: ").append(stopReason?.toString() ?: "غير متاح")
                    }
                    _uiState.value = current.copy(
                        isWorking = false,
                        error = detail,
                        exportStage = null
                    )
                    activeExportWorkId = null
                    clearExportObservation()
                }
                else -> {
                    _uiState.value = current.copy(
                        isWorking = true,
                        exportProgressDone = info.progress.getLong(BackupExportWorker.KEY_PROGRESS_DONE, 0L),
                        exportProgressTotal = info.progress.getLong(BackupExportWorker.KEY_PROGRESS_TOTAL, 0L),
                        exportStage = info.progress.getString(BackupExportWorker.KEY_STAGE)
                            ?: "تعمل مهمة النسخ الاحتياطي في الخلفية."
                    )
                }
            }
        }
        exportWorkLiveData = liveData
        exportWorkObserver = observer
        liveData.observeForever(observer)
    }

    fun updateSessionRole(isOwner: Boolean) {
        if (isOwner) {
            refreshRecoveryIndex()
        } else {
            backupEngine.disposePreview(_uiState.value.restorePreview)
            _uiState.value = _uiState.value.copy(
                recoveryIndex = emptyList(),
                restorePreview = null,
                isWorking = false,
                message = null,
                error = null,
                exportStage = null
            )
        }
    }

    private fun refreshRecoveryIndex() {
        viewModelScope.launch(Dispatchers.IO) {
            val entries = if (userAccounts.currentRole() == AppUserRole.OWNER) {
                runCatching { secretStore.listRecoveryIndex() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            withContext(Dispatchers.Main.immediate) {
                _uiState.value = _uiState.value.copy(recoveryIndex = entries)
            }
        }
    }

    override fun onCleared() {
        clearExportObservation()
        super.onCleared()
    }


    fun exportEncryptedBackup(
        uri: Uri,
        ownerPin: String,
        recoveryKey: String,
        backupType: String = "DIRECTORY",
        selectedExternalSourceIds: Set<Long> = emptySet(),
        backupRecoveryCode: String = "",
        backupName: String = ""
    ) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_EXPORT)) {
            runCatching { app.contentResolver.delete(uri, null, null) }.fold(onSuccess = {}, onFailure = {})
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var storedSecretId: String? = null
            var workWasEnqueued = false
            try {
                val existing = workManager.getWorkInfosForUniqueWork(
                    BackupExportWorker.UNIQUE_WORK_NAME
                ).get()
                if (existing.any { !it.state.isFinished }) {
                    // ACTION_CREATE_DOCUMENT has already created an empty placeholder.
                    runCatching { app.contentResolver.delete(uri, null, null) }.fold(onSuccess = {}, onFailure = {})
                    withContext(Dispatchers.Main.immediate) {
                        _uiState.value = _uiState.value.copy(
                            isWorking = true,
                            error = "توجد مهمة نسخ احتياطي قيد التنفيذ بالفعل. أُزيل ملف الحفظ الفارغ."
                        )
                    }
                    return@launch
                }
                if (!securityManager.verifyRecoveryKeyMatches(recoveryKey)) {
                    runCatching { app.contentResolver.delete(uri, null, null) }.fold(onSuccess = {}, onFailure = {})
                    withContext(Dispatchers.Main.immediate) {
                        _uiState.value = _uiState.value.copy(
                            isWorking = false,
                            error = "مفتاح الاسترداد المدخل لا يطابق مفتاح الاسترداد الخاص بهذا الدليل. أُزيل ملف الحفظ الفارغ."
                        )
                    }
                    return@launch
                }

                app.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                val actualBackupName = resolveBackupDisplayName(uri, backupName)
                val secretHandle = secretStore.store(
                    ownerPin = ownerPin,
                    recoveryKey = recoveryKey,
                    backupRecoveryCode = backupRecoveryCode,
                    backupName = actualBackupName
                )
                storedSecretId = secretHandle
                val request = OneTimeWorkRequestBuilder<BackupExportWorker>()
                    .setInputData(
                        workDataOf(
                            BackupExportWorker.KEY_OUTPUT_URI to uri.toString(),
                            BackupExportWorker.KEY_SECRET_ID to secretHandle,
                            BackupExportWorker.KEY_BACKUP_TYPE to backupType,
                            BackupExportWorker.KEY_SELECTED_EXTERNAL_SOURCE_IDS to
                                selectedExternalSourceIds.map(Long::toString).toTypedArray()
                        )
                    )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .addTag(BackupExportWorker.TAG)
                    // WorkInfo exposes tags after a task is cancelled, unlike request inputData.
                    .addTag(BackupExportWorker.KEY_OUTPUT_URI_TAG_PREFIX + uri.toString())
                    .build()
                workManager.enqueueUniqueWork(
                    BackupExportWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    request
                ).result.get()
                workWasEnqueued = true

                storedSecretId = null
                withContext(Dispatchers.Main.immediate) {
                    activeExportWorkId = request.id
                    _uiState.value = _uiState.value.copy(
                        isWorking = true,
                        error = null,
                        exportStage = "تمت جدولة النسخ الاحتياطي؛ سيستمر حتى عند مغادرة الصفحة."
                    )
                    observeExportWork(request.id)
                }
            } catch (cancelled: CancellationException) {
                secretStore.delete(storedSecretId)
                if (!workWasEnqueued) {
                    runCatching { app.contentResolver.delete(uri, null, null) }.fold(onSuccess = {}, onFailure = {})
                    runCatching {
                        app.contentResolver.releasePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    }.fold(onSuccess = {}, onFailure = {})
                }
                throw cancelled
            } catch (e: Exception) {
                secretStore.delete(storedSecretId)
                if (!workWasEnqueued) {
                    runCatching { app.contentResolver.delete(uri, null, null) }.fold(onSuccess = {}, onFailure = {})
                    runCatching {
                        app.contentResolver.releasePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    }.fold(onSuccess = {}, onFailure = {})
                }
                withContext(Dispatchers.Main.immediate) {
                    _uiState.value = _uiState.value.copy(
                        isWorking = false,
                        error = "تعذر بدء النسخ الاحتياطي: ${e.message}",
                        exportStage = null
                    )
                }
            }
        }
    }

    fun inspectBackupForRestore(
        uri: Uri,
        ownerPin: String,
        recoveryKey: String,
        standardPin: String? = null,
        standardRecoveryCode: String? = null
    ) {
        _uiState.value.restorePreview?.let(backupEngine::disposePreview)
        val isStandardUser = userAccounts.currentRole() == AppUserRole.STANDARD
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE) &&
            !userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE_DIRECTORY) &&
            !userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES)
        ) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = _uiState.value.copy(
                isWorking = true,
                restorePreview = null,
                error = null,
                message = null
            )
            try {
                if (isStandardUser) {
                    when (val pinResult = userAccounts.verifyStandardPin(standardPin.orEmpty())) {
                        StandardPinResult.Success -> Unit
                        StandardPinResult.NotConfigured -> throw SecurityException("حساب المستخدم العادي غير مُعد على هذا الجهاز.")
                        StandardPinResult.WrongPin -> throw SecurityException("رمز حساب المستخدم العادي غير صحيح.")
                        is StandardPinResult.LockedOut ->
                            throw SecurityException("تم إيقاف المحاولة مؤقتاً؛ حاول بعد ${pinResult.remainingSeconds} ثانية.")
                    }
                }
                val preview = app.contentResolver.openInputStream(uri)?.use { input ->
                    backupEngine.inspectAndVerifyBackup(
                        input, ownerPin, recoveryKey,
                        useDeviceCredential = isStandardUser && standardRecoveryCode.isNullOrBlank(),
                        backupRecoveryCode = standardRecoveryCode?.takeIf(String::isNotBlank)
                    )
                } ?: throw IllegalStateException("تعذر قراءة ملف النسخة الاحتياطية")

                _uiState.value = _uiState.value.copy(
                    isWorking = false,
                    restorePreview = preview,
                    message = "تم التحقق من سلامة النسخة وتشفيرها بنجاح. راجع المحتويات قبل الاستبدال.",
                    error = null
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isWorking = false,
                    restorePreview = null,
                    error = e.message ?: "فشل التحقق من النسخة الاحتياطية"
                )
            }
        }
    }

    fun confirmRestoreBackup() {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE) &&
            !userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE_DIRECTORY) &&
            !userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES)
        ) return
        val preview = _uiState.value.restorePreview ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = _uiState.value.copy(isWorking = true, error = null)
            try {
                backupEngine.restoreVerifiedBackup(preview)
                backupEngine.disposePreview(preview)
                val sqliteCount = preview.manifest.externalSqliteSourcesCount
                val sqliteSummary = if (sqliteCount > 0L) {
                    "، و" + sqliteCount + " قاعدة SQLite خارجية بحجم " + Formatter.formatShortFileSize(app, preview.manifest.externalSqliteBytes)
                } else {
                    "، دون قواعد SQLite خارجية"
                }
                val restoredMessage = if (preview.manifest.backupType == "SMS_ARCHIVES") {
                    "تمت استعادة أرشيفات الرسائل فقط بنجاح (" + preview.manifest.smsArchivesCount +
                        " أرشيف، " + preview.manifest.smsArchiveFilesCount + " ملف، " +
                        preview.manifest.smsMessagesCount + " رسالة). لم تتغير بيانات دليل الأرقام."
                } else {
                    "تمت استعادة نسخة دليل الأرقام بنجاح (" + preview.manifest.entriesCount +
                        " سجل، " + preview.manifest.compactPhonesCount + " رقم، " +
                        preview.manifest.compactNamesCount + " اسم" + sqliteSummary + ")."
                }
                _uiState.value = _uiState.value.copy(
                    isWorking = false,
                    restorePreview = null,
                    message = restoredMessage,
                    error = null
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isWorking = false,
                    error = "تعذرت الاستعادة: ${e.message}"
                )
            }
        }
    }

    fun cancelRestorePreview() {
        backupEngine.disposePreview(_uiState.value.restorePreview)
        _uiState.value = _uiState.value.copy(
            isWorking = false,
            restorePreview = null,
            message = null,
            error = null,
            exportStage = null
        )
    }

    fun clearMessages() {
        _uiState.value = _uiState.value.copy(message = null, error = null)
    }
}
