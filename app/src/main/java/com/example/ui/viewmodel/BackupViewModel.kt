package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DaleelApplication
import com.example.security.BackupManifest
import com.example.security.BackupPreviewResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class BackupUiState(
    val isWorking: Boolean = false,
    val lastExportedManifest: BackupManifest? = null,
    val restorePreview: BackupPreviewResult? = null,
    val message: String? = null,
    val error: String? = null
)

class BackupViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as DaleelApplication
    private val backupEngine = app.container.backupEngine
    private val securityManager = app.container.securityManager
    private val userAccounts = app.container.userAccounts

    private val _uiState = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()

    fun exportEncryptedBackup(uri: Uri, ownerPin: String, recoveryKey: String) {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE)) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = BackupUiState(isWorking = true)
            try {
                if (!securityManager.verifyRecoveryKeyMatches(recoveryKey)) {
                    _uiState.value = BackupUiState(
                        error = "مفتاح الاسترداد المدخل لا يطابق مفتاح الاسترداد الخاص بهذا الدليل"
                    )
                    return@launch
                }
                val manifest = app.contentResolver.openOutputStream(uri)?.use { out ->
                    backupEngine.createEncryptedBackup(out, ownerPin, recoveryKey)
                } ?: throw IllegalStateException("تعذر الكتابة إلى المسار المحدد")

                _uiState.value = BackupUiState(
                    lastExportedManifest = manifest,
                    message = "تم إنشاء النسخة الاحتياطية المشفرة وحفظها بنجاح (${manifest.entriesCount} سجل)."
                )
            } catch (e: Exception) {
                _uiState.value = BackupUiState(error = "فشل إنشاء النسخة الاحتياطية: ${e.message}")
            }
        }
    }

    fun inspectBackupForRestore(uri: Uri, ownerPin: String, recoveryKey: String) {
        _uiState.value.restorePreview?.let(backupEngine::disposePreview)
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE)) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = BackupUiState(isWorking = true)
            try {
                val preview = app.contentResolver.openInputStream(uri)?.use { input ->
                    backupEngine.inspectAndVerifyBackup(input, ownerPin, recoveryKey)
                } ?: throw IllegalStateException("تعذر قراءة ملف النسخة الاحتياطية")

                _uiState.value = BackupUiState(
                    restorePreview = preview,
                    message = "تم التحقق من سلامة النسخة وتشفيرها بنجاح. راجع المحتويات قبل الاستبدال."
                )
            } catch (e: Exception) {
                _uiState.value = BackupUiState(error = e.message ?: "فشل التحقق من النسخة الاحتياطية")
            }
        }
    }

    fun confirmRestoreBackup() {
        if (!userAccounts.isAllowed(com.example.security.OwnerPermission.BACKUP_RESTORE)) return
        val preview = _uiState.value.restorePreview ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = _uiState.value.copy(isWorking = true, error = null)
            try {
                backupEngine.restoreVerifiedBackup(preview)
                backupEngine.disposePreview(preview)
                _uiState.value = BackupUiState(
                    message = "تمت استعادة النسخة الاحتياطية بنجاح (${preview.manifest.entriesCount} سجل)."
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
        _uiState.value = BackupUiState()
    }

    fun clearMessages() {
        _uiState.value = _uiState.value.copy(message = null, error = null)
    }
}
