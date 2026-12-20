package com.example.ui.screens

import com.example.ui.theme.DaleelShapes
import com.example.ui.components.rememberKeyboardDismissActions
import androidx.compose.ui.text.input.ImeAction

import androidx.core.net.toUri
import android.content.ClipboardManager
import android.content.ClipData
import android.Manifest
import android.text.format.Formatter
import android.content.Intent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.caller.CallCapabilitiesHelper
import com.example.caller.CallerNotificationHelper
import com.example.caller.CallerOverlayManager
import com.example.caller.CallerPermissionsStatus
import com.example.data.db.model.CallerLookupResult
import com.example.data.preferences.UserPreferencesState
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.security.PinVerificationResult
import com.example.security.SecurityManager
import com.example.security.BackupEngine
import com.example.ui.components.ArabicFormatters
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.theme.ThemeMode
import com.example.ui.viewmodel.BackupUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BackupRestoreScreen(
    state: BackupUiState,
    isOwner: Boolean,
    canRestoreDirectory: Boolean = false,
    canRestoreSmsArchives: Boolean = false,
    externalSqliteSources: List<ExternalSqliteSourceEntity> = emptyList(),
    onVerifyPin: (String) -> PinVerificationResult,
    onExportBackup: (Uri, String, String, String, Set<Long>, String) -> Unit,
    onExportSmsBackup: (Uri, String, String, String, String) -> Unit,
    onInspectBackup: (Uri, String, String, String?, String?) -> Unit,
    onConfirmRestore: () -> Unit,
    onCancelRestore: () -> Unit
) {
    var ownerPin by remember { mutableStateOf("") }
    var recoveryKey by remember { mutableStateOf("") }
    var standardPin by remember { mutableStateOf("") }
    var standardRecoveryCode by remember { mutableStateOf("") }
    var backupRecoveryCode by remember { mutableStateOf("") }
    var pendingBackupName by remember { mutableStateOf("") }
    var includeExternalDatabases by remember { mutableStateOf(false) }
    var selectedExternalDatabaseIds by remember { mutableStateOf(emptyList<Long>()) }
    var authError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun clearCredentialFields() {
        ownerPin = ""
        recoveryKey = ""
        standardPin = ""
        standardRecoveryCode = ""
        backupRecoveryCode = ""
        pendingBackupName = ""
        includeExternalDatabases = false
        selectedExternalDatabaseIds = emptyList()
        authError = null
    }

    DisposableEffect(Unit) {
        onDispose { clearCredentialFields() }
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            onExportBackup(uri, ownerPin, recoveryKey, backupRecoveryCode, selectedExternalDatabaseIds.toSet(), pendingBackupName)
        }
        clearCredentialFields()
    }

    val createSmsBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            onExportSmsBackup(uri, ownerPin, recoveryKey, backupRecoveryCode, pendingBackupName)
        }
        clearCredentialFields()
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onInspectBackup(
                uri, ownerPin, recoveryKey,
                if (isOwner) null else standardPin,
                if (isOwner) null else standardRecoveryCode
            )
        }
        clearCredentialFields()
    }

    fun validateCredentials(requireExternalSourceSelection: Boolean = false): Boolean {
        if (isOwner) {
            if (ownerPin.length < SecurityManager.MIN_PIN_LENGTH || recoveryKey.isBlank()) {
                authError = "أدخل رمز المالك المستخدم عند إنشاء النسخة ومفتاح الاسترداد أولاً"
                return false
            }
            if (requireExternalSourceSelection && includeExternalDatabases && selectedExternalDatabaseIds.isEmpty()) {
                authError = "حدد قاعدة SQLite خارجية واحدة على الأقل، أو اختر الدليل الداخلي فقط."
                return false
            }
        } else if (standardPin.length != 4 || !standardPin.all(Char::isDigit)) {
            authError = "أدخل رمز حساب المستخدم العادي المكوّن من أربعة أرقام."
            return false
        }
        return true
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("backup_restore_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            DaleelSectionHeader(
                title = "النسخ الاحتياطي والاستعادة",
                subtitle = "إدارة النسخ المشفرة وحماية بيانات الدليل"
            )
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Backup, contentDescription = null)
                        Text("النسخ الاحتياطي المشفر والاستعادة", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = if (isOwner) {
                            "يمكن للمدير إنشاء نسخة مشفرة بـ AES-256-GCM أو استعادة نسخة سابقة باستخدام رمز المالك ومفتاح الاسترداد."
                        } else if (canRestoreDirectory && canRestoreSmsArchives) {
                            "يؤكد المستخدم العادي هويته برمز حسابه على الهاتف الحالي، ويستخدم رمز الاستعادة المحمول عند نقل النسخة إلى هاتف آخر؛ ولا يحتاج إلى رمز المالك أو مفتاح استرداده. تبقى قواعد SQLite الخارجية واستعراض الأرشيف وصلاحيات التعديل خارج نطاق حسابه."
                        } else if (canRestoreSmsArchives) {
                            "يؤكد المستخدم العادي هويته برمز حسابه على الهاتف الحالي، ويستخدم رمز الاستعادة المحمول عند استيراد نسخة SMS على هاتف آخر؛ ولا يحتاج إلى رمز المالك أو مفتاح استرداده. ولا تمنحه هذه الصلاحية استعراض قائمة الأرشيف أو إدارته."
                        } else if (canRestoreDirectory) {
                            "يمكن للمستخدم العادي استيراد نسخة الدليل الداخلي بعد تأكيد هويته برمز حسابه على الهاتف الحالي، ويستخدم رمز الاستعادة المحمول عند نقل النسخة إلى هاتف آخر؛ ولا يحتاج إلى رمز المالك أو مفتاح استرداده. ولا تشمل الصلاحية قواعد SQLite الخارجية أو تعديل بيانات الدليل."
                        } else {
                            "استيراد النسخ الاحتياطية غير متاح لهذا الحساب."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("تنبيه مهم لأجهزة Samsung وAndroid", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "لضمان استمرار النسخ الكبير في الخلفية، افتح معلومات التطبيق ثم البطارية واجعل الاستخدام (غير مقيّد / Unrestricted). وفي أجهزة Samsung أضف التطبيق أيضاً إلى: العناية بالجهاز ← البطارية ← حدود استخدام الخلفية ← التطبيقات التي لا تدخل في وضع السكون. لا تغلق التطبيق بالقوة أثناء النسخ.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData("package:${context.packageName}".toUri()))
                        }.fold(onSuccess = {}, onFailure = {})
                    }, modifier = Modifier.fillMaxWidth()) { Text("فتح معلومات التطبيق وإعدادات البطارية") }
                }
            }
        }

        if (state.isWorking) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(state.exportStage ?: "تجري معالجة النسخة الاحتياطية في الخلفية...")
                    if (state.exportProgressTotal > 0L) {
                        val progress = (state.exportProgressDone.toFloat() / state.exportProgressTotal.toFloat()).coerceIn(0f, 1f)
                        Text("تقدم التصدير: ${(progress * 100).toInt()}%")
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        state.error?.let { err ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(err, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }

        state.message?.let { msg ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Text(msg, modifier = Modifier.padding(14.dp))
                }
            }
        }

        if (isOwner || canRestoreDirectory || canRestoreSmsArchives) {
            item {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (isOwner) "بيانات المصادقة للنسخ أو الاستعادة" else "تأكيد هوية المستخدم العادي للاستيراد",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (isOwner) {
                            OutlinedTextField(
                                shape = DaleelShapes.large,
                                value = ownerPin,
                                onValueChange = { if (it.all(Char::isDigit)) ownerPin = it },
                                label = { Text("رمز المالك (4 أرقام أو أكثر)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                keyboardActions = rememberKeyboardDismissActions(),
                                modifier = Modifier.fillMaxWidth().testTag("backup_pin_input")
                            )
                            OutlinedTextField(
                                shape = DaleelShapes.large,
                                value = recoveryKey,
                                onValueChange = { recoveryKey = it },
                                label = { Text("مفتاح الاسترداد") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = rememberKeyboardDismissActions(),
                                modifier = Modifier.fillMaxWidth().testTag("backup_recovery_input")
                            )
                        } else {
                            Text(
                                "أدخل رمز حسابك العادي للتحقق من صلاحيتك على هذا الهاتف، ثم أدخل رمز الاستعادة المحمول الذي يظهر في فهرس النسخ على الهاتف الذي أنشأ النسخة. رمز الدخول وحده لا يفتح النسخة على هاتف آخر.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                shape = DaleelShapes.large,
                                value = standardPin,
                                onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) standardPin = it },
                                label = { Text("رمز حساب المستخدم العادي") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                keyboardActions = rememberKeyboardDismissActions(),
                                modifier = Modifier.fillMaxWidth().testTag("backup_standard_pin_input")
                            )
                            OutlinedTextField(
                                shape = DaleelShapes.large,
                                value = standardRecoveryCode,
                                onValueChange = { standardRecoveryCode = it.filterNot(Char::isWhitespace).uppercase().take(64) },
                                label = { Text("رمز استعادة النسخة (64 خانة)") },
                                supportingText = { Text("اتركه فارغاً للاستعادة على الهاتف الأصلي الذي أنشأ النسخة (V7 أو V8). استعادة نسخة على هاتف آخر تتطلب هذا الرمز.") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                keyboardActions = rememberKeyboardDismissActions(),
                                modifier = Modifier.fillMaxWidth().testTag("backup_portable_recovery_input")
                            )
                        }
                        if (isOwner) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("ما الذي تريد تضمينه في نسخة الدليل؟", fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = !includeExternalDatabases,
                                        onClick = { includeExternalDatabases = false; selectedExternalDatabaseIds = emptyList() },
                                        label = { Text("الدليل الداخلي فقط") }
                                    )
                                    FilterChip(
                                        selected = includeExternalDatabases,
                                        onClick = { includeExternalDatabases = true },
                                        label = { Text("الداخلي + قواعد خارجية") }
                                    )
                                }
                                if (includeExternalDatabases) {
                                    Text("حدد قواعد SQLite المربوطة التي تريد إرفاقها. لن تُضاف أي قاعدة دون تحديدها.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (externalSqliteSources.isEmpty()) {
                                        Text("لا توجد قواعد SQLite خارجية مربوطة حالياً.", style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        externalSqliteSources.forEach { source ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Checkbox(
                                                    checked = source.id in selectedExternalDatabaseIds,
                                                    onCheckedChange = { checked ->
                                                        selectedExternalDatabaseIds = if (checked) {
                                                            (selectedExternalDatabaseIds + source.id).distinct()
                                                        } else {
                                                            selectedExternalDatabaseIds - source.id
                                                        }
                                                    }
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(source.displayName, style = MaterialTheme.typography.bodyMedium)
                                                    Text(
                                                        Formatter.formatShortFileSize(context, source.fileSizeBytes),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        authError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("auth_error_text"))
                        }
                        if (isOwner) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (validateCredentials(requireExternalSourceSelection = true)) {
                                            when (val res = onVerifyPin(ownerPin)) {
                                                is PinVerificationResult.Success -> {
                                                    authError = null
                                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                                    pendingBackupName = "daleel_directory_backup_$stamp.daleelbak"
                                                    backupRecoveryCode = BackupEngine.generateBackupRecoveryCode()
                                                    createBackupLauncher.launch(pendingBackupName)
                                                }
                                                is PinVerificationResult.WrongPin -> authError = "رمز المالك غير صحيح. المتبقي: ${res.remainingAttempts}"
                                                is PinVerificationResult.LockedOut -> authError = "مقفل مؤقتاً لمدة ${res.remainingSeconds} ثانية"
                                                is PinVerificationResult.NotConfigured -> authError = "يرجى إعداد رمز المالك أولاً"
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f).testTag("export_backup_button")
                                ) {
                                    Icon(Icons.Filled.Backup, contentDescription = null)
                                    Spacer(Modifier.size(6.dp))
                                    Text("نسخ دليل الأرقام")
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (validateCredentials()) {
                                            when (val res = onVerifyPin(ownerPin)) {
                                                is PinVerificationResult.Success -> {
                                                    authError = null
                                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                                    pendingBackupName = "daleel_sms_archives_$stamp.daleelbak"
                                                    backupRecoveryCode = BackupEngine.generateBackupRecoveryCode()
                                                    createSmsBackupLauncher.launch(pendingBackupName)
                                                }
                                                is PinVerificationResult.WrongPin -> authError = "رمز المالك غير صحيح. المتبقي: ${res.remainingAttempts}"
                                                is PinVerificationResult.LockedOut -> authError = "مقفل مؤقتاً لمدة ${res.remainingSeconds} ثانية"
                                                is PinVerificationResult.NotConfigured -> authError = "يرجى إعداد رمز المالك أولاً"
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f).testTag("export_sms_backup_button")
                                ) {
                                    Icon(Icons.Filled.Backup, contentDescription = null)
                                    Spacer(Modifier.size(6.dp))
                                    Text("نسخ أرشيف SMS")
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (validateCredentials()) {
                                    authError = null
                                    openBackupLauncher.launch(arrayOf("*/*"))
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("restore_backup_button")
                        ) {
                            Icon(Icons.Filled.Restore, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text(
                                when {
                                    isOwner -> "استعادة نسخة"
                                    canRestoreDirectory && canRestoreSmsArchives -> "استيراد نسخة الدليل أو أرشيف SMS"
                                    canRestoreSmsArchives -> "استيراد نسخة أرشيف SMS"
                                    else -> "استيراد نسخة الدليل"
                                }
                            )
                        }
                    }
                }
            }
        } else {
            item {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Text(
                        "لا تتوفر صلاحية استيراد النسخ الاحتياطية لهذا الحساب.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        if (isOwner && state.recoveryIndex.isNotEmpty()) {
            item {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("فهرس النسخ الاحتياطية ورموز الاستعادة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "احتفظ برمز كل نسخة خارج الهاتف أيضاً. الفهرس مشفر ومحفوظ محلياً، ولا ينتقل تلقائياً إلى هاتف آخر.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        state.recoveryIndex.forEachIndexed { index, entry ->
                            if (index > 0) HorizontalDivider()
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.backupName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    (if (entry.backupType == "SMS_ARCHIVES") "نسخة أرشيف SMS" else "نسخة دليل الأرقام") +
                                        " • " + ArabicFormatters.formatTimestamp(entry.createdAt),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                SelectionContainer {
                                    Text(
                                        entry.recoveryCode,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.fillMaxWidth().testTag("backup_recovery_code_${entry.id}")
                                    )
                                }
                                OutlinedButton(
                                    onClick = { clipboardManager.setPrimaryClip(ClipData.newPlainText("رمز استعادة النسخة", entry.recoveryCode)) },
                                    modifier = Modifier.fillMaxWidth().testTag("backup_copy_recovery_code_${entry.id}")
                                ) {
                                    Text("نسخ رمز الاستعادة")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isOwner || canRestoreDirectory || canRestoreSmsArchives) state.restorePreview?.let { preview ->
            val m = preview.manifest
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null)
                            Text("معاينة النسخة الاحتياطية (تم التحقق من السلامة)", fontWeight = FontWeight.Bold)
                        }
                        HorizontalDivider()
                        Text("تاريخ الإنشاء: ${ArabicFormatters.formatTimestamp(m.createdAt)}")
                        if (m.backupType == "SMS_ARCHIVES") {
                            Text("نوع النسخة: أرشيفات الرسائل فقط")
                            Text("عدد الأرشيفات: ${m.smsArchivesCount}")
                            Text("عدد ملفات التفريغ: ${m.smsArchiveFilesCount}")
                            Text("عدد الرسائل المحفوظة: ${m.smsMessagesCount}")
                        } else {
                            Text("نوع النسخة: دليل الأرقام")
                            Text("عدد السجلات: ${m.entriesCount}")
                            Text("عدد الأرقام المضغوطة: ${m.compactPhonesCount}")
                            Text("عدد الأسماء المرتبطة بأرقام: ${m.compactNamesCount}")
                            Text("عدد الأسماء دون أرقام: ${m.compactNameOnlyCount}")
                            Text("عدد روابط مصادر الأسماء: ${m.compactOriginsCount}")
                            Text("عدد روابط مصادر الأرقام: ${m.compactPhoneOriginsCount}")
                        }
                        if (m.backupType == "DIRECTORY") {
                            Text("عدد المصادر: ${m.sourcesCount}")
                            Text("عدد التصنيفات: ${m.categoriesCount}")
                            Text("عدد الاستثناءات: ${m.exceptionsCount}")
                            Text("قواعد SQLite الخارجية المرفقة: ${m.externalSqliteSourcesCount}")
                            Text("إعدادات ربط قواعد SQLite المحفوظة: ${m.externalSqliteMappingsCount}")
                            Text("الحجم الإجمالي لقواعد SQLite: ${Formatter.formatShortFileSize(context, m.externalSqliteBytes)}")
                        }
                        Text("بصمة SHA-256: ${m.payloadSha256Hex.take(16)}...", style = MaterialTheme.typography.labelSmall)

                        Text(
                            text = if (m.backupType == "SMS_ARCHIVES") {
                                "تحذير: ستُستبدل أرشيفات الرسائل الحالية بمحتوى هذه النسخة فقط، ولن تتغير قاعدة دليل الأرقام."
                            } else {
                                "تحذير: ستُستبدل بيانات الدليل بمحتوى هذه النسخة. أما قواعد SQLite الخارجية فلن يُستبدل منها إلا ما يحمل الاسم أو البصمة المطابقة للمرفقات المحددة في النسخة، وتُحفظ بقية القواعد."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = onConfirmRestore,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("تأكيد الاستعادة")
                            }
                            OutlinedButton(onClick = onCancelRestore, modifier = Modifier.weight(1f)) {
                                Text("إلغاء")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SecuritySettingsScreen(
    prefs: UserPreferencesState,
    callerStatus: CallerPermissionsStatus,
    testLookupResult: CallerLookupResult?,
    standardUserConfigured: Boolean,
    onConfigureStandardUserPin: (String, String) -> Boolean,
    onRefreshCallerStatus: () -> Unit,
    onChangePin: (String, String) -> PinVerificationResult,
    onResetPinWithRecovery: (String, String) -> Boolean,
    onThemeModeChange: (ThemeMode) -> Unit,
    onRegionChange: (String) -> Unit,
    onCallerIdToggle: (Boolean) -> Unit,
    onOverlayToggle: (Boolean) -> Unit,
    onLockScreenToggle: (Boolean) -> Unit,
    onSuppressExemptToggle: (Boolean) -> Unit,
    onTestCallerLookup: (String) -> Unit,
    onShowRecoveryKey: () -> String?
) {
    val context = LocalContext.current

    val roleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { onRefreshCallerStatus() }

    val overlayLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { onRefreshCallerStatus() }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { onRefreshCallerStatus() }

    val phoneStateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { onRefreshCallerStatus() }

    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var pinChangeMsg by remember { mutableStateOf<String?>(null) }

    var recKeyInput by remember { mutableStateOf("") }
    var recNewPin by remember { mutableStateOf("") }
    var recMsg by remember { mutableStateOf<String?>(null) }

    var testPhone by remember { mutableStateOf("") }
    var standardPin by remember { mutableStateOf("") }
    var standardPinConfirm by remember { mutableStateOf("") }
    var standardUserMsg by remember { mutableStateOf<String?>(null) }
    var shownRecoveryKey by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("security_settings_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            DaleelSectionHeader(
                title = "الأمان والإعدادات",
                subtitle = "إدارة الحماية والصلاحيات والمظهر وخيارات المستخدم"
            )
        }

        // Caller ID & Official Android Permissions
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Phone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("إعدادات كشف المتصل والصلاحيات الرسمية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }

                    SettingSwitchRow(
                        title = "تفعيل كشف هوية المتصل",
                        subtitle = "يبحث في القاعدة المشفرة عند المكالمات الواردة والصادرة",
                        checked = prefs.callerIdEnabled,
                        onCheckedChange = onCallerIdToggle
                    )
                    Text(
                        "ملاحظة Android: لا يرسل النظام إلى خدمة كشف المكالمات الأرقام المحفوظة في جهات اتصال الهاتف إلا عند منح إذن READ_CONTACTS. التطبيق لا يطلب هذا الإذن حالياً، لذلك قد لا تظهر هوية بعض جهات الاتصال.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SettingSwitchRow(
                        title = "النافذة العائمة للمكالمات",
                        subtitle = "تعرض الاسم الأساسي وتوسع لعرض جميع الأسماء البديلة (تتطلب إذن الظهور فوق التطبيقات)",
                        checked = prefs.floatingOverlayEnabled,
                        onCheckedChange = onOverlayToggle
                    )
                    SettingSwitchRow(
                        title = "إظهار المعلومات على شاشة القفل",
                        subtitle = "يستخدم إشعارات شاشة القفل العامة عند التفعيل مع احترام خصوصية الجهاز",
                        checked = prefs.showOnLockScreen,
                        onCheckedChange = onLockScreenToggle
                    )
                    SettingSwitchRow(
                        title = "تجاهل الأرقام في قائمة الاستثناءات",
                        subtitle = "عدم إظهار نافذة أو تنبيه للأرقام المستثناة",
                        checked = prefs.suppressExemptedNumbers,
                        onCheckedChange = onSuppressExemptToggle
                    )

                    HorizontalDivider()

                    // 1. CallScreening Role
                    PermissionActionRow(
                        title = "دور فحص المكالمات (CallScreeningService)",
                        reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            "اختر دليل الأرقام كتطبيق فحص المكالمات. سيبقى تطبيق الهاتف الافتراضي كما هو."
                        } else {
                            "على Android 7–9 لا توجد واجهة RoleManager موحّدة. افتح إعدادات التطبيقات الافتراضية أو إعدادات تطبيق الهاتف وابحث عن خيار فحص/معرّف المتصل إن كان النظام يتيحه؛ بعض إصدارات الشركات لا توفر اختياراً لتطبيق خارجي."
                        },
                        granted = callerStatus.hasCallScreeningRole,
                        actionLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "اختيار التطبيق" else "إعدادات التطبيقات الافتراضية",
                        onAction = {
                            roleLauncher.launch(CallCapabilitiesHelper.createSelectionIntent(context))
                        }
                    )
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !callerStatus.hasCallScreeningRole) {
                        Text(
                            "تنبيه: فتح صفحة الإعدادات لا يفعّل الخدمة وحده. إذا لم يظهر خيار دليل الأرقام في نظام الهاتف، فهذا قيد من إصدار النظام/الشركة المصنّعة ولا يمكن للتطبيق تجاوزه برمجياً.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    // 2. Overlay Permission
                    PermissionActionRow(
                        title = "إذن النافذة العائمة (SYSTEM_ALERT_WINDOW)",
                        reason = "مطلوب لعرض بطاقة المتصل العائمة فوق تطبيق الهاتف أثناء المكالمة (عند فتح القفل).",
                        granted = callerStatus.hasOverlayPermission,
                        actionLabel = "فتح الإعداد",
                        onAction = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                "package:${context.packageName}".toUri()
                            )
                            overlayLauncher.launch(intent)
                        }
                    )

                    // 3. Notification Permission
                    PermissionActionRow(
                        title = "إذن الإشعارات (POST_NOTIFICATIONS)",
                        reason = "مطلوب لعرض تنبيه هوية المتصل وإظهار المعلومات على شاشة القفل عند تفعيلها.",
                        granted = callerStatus.hasNotificationPermission,
                        actionLabel = "طلب الإذن",
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    )

                    // 4. Read Phone State (SIM label + auto dismiss)
                    PermissionActionRow(
                        title = "إذن حالة الهاتف وشريحتي SIM (READ_PHONE_STATE)",
                        reason = "اختياري: لعرض اسم شريحة SIM المستخدمة وإغلاق النافذة العائمة تلقائياً فور انتهاء المكالمة.",
                        granted = callerStatus.hasReadPhoneStatePermission,
                        actionLabel = "طلب الإذن",
                        onAction = {
                            phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                        }
                    )
                }
            }
        }

        // Live Caller Lookup Test
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DaleelSectionHeader(title = "اختبار كشف الرقم من القاعدة المحلية")
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = testPhone,
                        onValueChange = { testPhone = it },
                        label = { Text("أدخل رقم هاتف للاختبار (مثلاً 777123456)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            enabled = testPhone.isNotBlank(),
                            onClick = { onTestCallerLookup(testPhone) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("فحص الرقم")
                        }
                        if (testLookupResult != null && callerStatus.hasOverlayPermission) {
                            OutlinedButton(
                                onClick = {
                                    CallerOverlayManager.showOverlay(context, testLookupResult, isOutgoing = false)
                                    CallerNotificationHelper.showCallerNotification(
                                        context,
                                        testLookupResult,
                                        isOutgoing = false,
                                        showOnLockScreen = prefs.showOnLockScreen
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("معاينة النافذة")
                            }
                        }
                    }

                    testLookupResult?.let { res ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = res.primaryName ?: "غير موجود في قاعدة البيانات",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text("الرقم الموحد: ${res.normalizedNumber}")
                                if (res.isExempted) {
                                    Text("هذا الرقم ضمن قائمة الاستثناءات.", color = MaterialTheme.colorScheme.error)
                                } else if (res.namesByFrequency.isNotEmpty()) {
                                    Text("جميع الأسماء المرتبطة (${res.namesByFrequency.size}):", fontWeight = FontWeight.SemiBold)
                                    res.namesByFrequency.forEachIndexed { i, nf ->
                                        Text("${i + 1}. ${nf.rawName} (${nf.occurrenceCount}×)", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Theme & Default Country
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DaleelSectionHeader(title = "المظهر والدولة الافتراضية")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = prefs.themeMode == ThemeMode.SYSTEM,
                            onClick = { onThemeModeChange(ThemeMode.SYSTEM) },
                            label = { Text("تلقائي (النظام)") }
                        )
                        FilterChip(
                            selected = prefs.themeMode == ThemeMode.LIGHT,
                            onClick = { onThemeModeChange(ThemeMode.LIGHT) },
                            label = { Text("فاتح") }
                        )
                        FilterChip(
                            selected = prefs.themeMode == ThemeMode.DARK,
                            onClick = { onThemeModeChange(ThemeMode.DARK) },
                            label = { Text("داكن") }
                        )
                    }
                    Text("الدولة الافتراضية لتوحيد الأرقام المحلية:", style = MaterialTheme.typography.labelLarge)
                    val regions = listOf("YE" to "اليمن (+967)", "SA" to "السعودية (+966)", "AE" to "الإمارات (+971)", "EG" to "مصر (+20)", "OM" to "عُمان (+968)", "US" to "دولي (+1)")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        regions.forEach { (code, label) ->
                            FilterChip(
                                selected = prefs.defaultRegionCode == code,
                                onClick = { onRegionChange(code) },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }
        }

        // Standard account PIN
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DaleelSectionHeader(title = "حساب المستخدم العادي")
                    Text(
                        if (standardUserConfigured) "يمكنك تحديث رمز المستخدم العادي دون تغيير رمز المدير."
                        else "أنشئ رمزاً مستقلاً من أربعة أرقام ليتمكن المستخدم العادي من البحث واستخدام كشف المتصل فقط.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = standardPin,
                        onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) standardPin = it },
                        label = { Text("رمز المستخدم (4 أرقام)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = standardPinConfirm,
                        onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) standardPinConfirm = it },
                        label = { Text("تأكيد الرمز") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    standardUserMsg?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Button(
                        enabled = standardPin.length == 4 && standardPinConfirm.length == 4,
                        onClick = {
                            standardUserMsg = when {
                                standardPin != standardPinConfirm -> "الرمزان غير متطابقين."
                                onConfigureStandardUserPin(standardPin, standardPinConfirm) -> {
                                    standardPin = ""
                                    standardPinConfirm = ""
                                    "تم حفظ رمز المستخدم العادي بأمان."
                                }
                                else -> "تعذر حفظ الرمز. تأكد من أنك داخل بحساب المدير."
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (standardUserConfigured) "تحديث رمز المستخدم" else "إنشاء حساب المستخدم")
                    }
                }
            }
        }

        // Change Owner PIN
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DaleelSectionHeader(title = "تغيير رمز المالك")
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = currentPin,
                        onValueChange = { if (it.all(Char::isDigit)) currentPin = it },
                        label = { Text("الرمز الحالي") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = newPin,
                        onValueChange = { if (it.all(Char::isDigit)) newPin = it },
                        label = { Text("الرمز الجديد (4 أرقام)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    pinChangeMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    Button(
                        onClick = {
                            if (newPin.length < SecurityManager.MIN_PIN_LENGTH) {
                                pinChangeMsg = "الرمز الجديد يجب أن يكون 4 أرقام"
                            } else {
                                pinChangeMsg = when (val res = onChangePin(currentPin, newPin)) {
                                    is PinVerificationResult.Success -> {
                                        currentPin = ""
                                        newPin = ""
                                        "تم تغيير رمز المالك بنجاح"
                                    }
                                    is PinVerificationResult.WrongPin -> "الرمز الحالي خطأ. المتبقي: ${res.remainingAttempts}"
                                    is PinVerificationResult.LockedOut -> "تم القفل مؤقتاً لمدة ${res.remainingSeconds} ثانية"
                                    is PinVerificationResult.NotConfigured -> "غير مهيأ"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("تحديث رمز المالك")
                    }
                }
            }
        }

        // Reset PIN with Recovery Key
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DaleelSectionHeader(title = "إعادة تعيين الرمز بمفتاح الاسترداد")
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = recKeyInput,
                        onValueChange = { recKeyInput = it },
                        label = { Text("مفتاح الاسترداد") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = recNewPin,
                        onValueChange = { if (it.all(Char::isDigit)) recNewPin = it },
                        label = { Text("رمز مالك جديد (4 أرقام)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    recMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    OutlinedButton(
                        onClick = {
                            if (recNewPin.length < SecurityManager.MIN_PIN_LENGTH) {
                                recMsg = "الرمز الجديد يجب أن يكون 4 أرقام"
                            } else if (onResetPinWithRecovery(recKeyInput, recNewPin)) {
                                recKeyInput = ""
                                recNewPin = ""
                                recMsg = "تمت إعادة تعيين رمز المالك بنجاح"
                            } else {
                                recMsg = "مفتاح الاسترداد غير صحيح"
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("إعادة تعيين الرمز")
                    }
                }
            }
        }

        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DaleelSectionHeader(title = "مفتاح الاسترداد")
                    Text(
                        "لا يظهر مفتاح الاسترداد تلقائياً عند تسجيل الدخول. يمكنك عرضه هنا عند الحاجة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = { shownRecoveryKey = onShowRecoveryKey() ?: "" },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("عرض مفتاح الاسترداد") }
                    shownRecoveryKey?.let { key ->
                        Text(
                            text = key.ifBlank { "لا يوجد مفتاح محفوظ للعرض." },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = { shownRecoveryKey = null },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("إخفاء المفتاح") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun PermissionActionRow(
    title: String,
    reason: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = if (granted) "الحالة: مفعّل ✓" else "الحالة: غير مفعّل",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
            if (!granted) {
                OutlinedButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
        Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun AppInfoScreen() {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("app_info_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            DaleelSectionHeader(
                title = "عن التطبيق",
                subtitle = "معلومات الإصدار والخصوصية والصلاحيات"
            )
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Shield, contentDescription = null)
                        Text("دليل الأرقام — الإصدار 1.0.0", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Text("معرف الحزمة: com.aistudio.daleel.alarqam", style = MaterialTheme.typography.bodySmall)
                    Text("التطبيق محلي 100% ومصمم للعمل دون أي اتصال بالإنترنت أو خوادم سحابية.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        item {
            InfoSectionCard(
                icon = Icons.Filled.CloudOff,
                title = "الخصوصية والتشفير الفعلي",
                bullets = listOf(
                    "لا يحتوي التطبيق على صلاحية INTERNET إطلاقاً في ملف AndroidManifest.xml.",
                    "لا يقرأ جهات اتصال الهاتف تلقائياً، ولا يحتفظ بسجل مكالمات أو سجل تغييرات إداري.",
                    "قاعدة البيانات مشفرة فعلياً على القرص باستخدام SQLCipher AES-256، ومفتاح التشفير محمي داخل Android Keystore.",
                    "النسخ الاحتياطية مشفرة بـ AES-256-GCM بمفتاح مشتق من رمز المالك + مفتاح الاسترداد (PBKDF2 120,000 دورة) مع تحقق SHA-256."
                )
            )
        }

        item {
            InfoSectionCard(
                icon = Icons.Filled.Security,
                title = "شرح الصلاحيات المطلوبة",
                bullets = listOf(
                    "دور فحص المكالمات (ROLE_CALL_SCREENING): واجهة Android الرسمية للتعرف على المكالمات الواردة والصادرة دون استبدال تطبيق الهاتف الأصلي.",
                    "الظهور فوق التطبيقات (SYSTEM_ALERT_WINDOW): اختيارية، لعرض النافذة العائمة القابلة للسحب والتوسيع أثناء المكالمة.",
                    "الإشعارات (POST_NOTIFICATIONS): اختيارية، لعرض تنبيه باسم المتصل والأسماء البديلة وإظهارها على شاشة القفل عند رغبة المالك.",
                    "حالة الهاتف (READ_PHONE_STATE): اختيارية، لقراءة اسم شريحة SIM (شريحة 1 / شريحة 2) وإغلاق النافذة العائمة عند انتهاء المكالمة.",
                    "اختيار الملفات: يتم عبر Storage Access Framework دون طلب أذونات الوصول الكامل للتخزين."
                )
            )
        }

        item(key = "app_info_android_restrictions") {
            var showAndroidRestrictions by rememberSaveable { mutableStateOf(false) }
            val restrictionBullets = listOf(
                "خدمة CallScreeningService وحدها لا تعرض واجهة عائمة؛ بل توفر حدث المكالمة فقط، بينما تتطلب النافذة العائمة إذن SYSTEM_ALERT_WINDOW أو إشعاراً عالي الأولوية.",
                "للمكالمات الصادرة: تدعم Android 10 (API 29) وما فوق استدعاء CallScreeningService عند الاتصال الصادر (DIRECTION_OUTGOING)، بينما قد تقيد بعض الشركات المصنعة أو مكالمات VoWiFi بعض الحالات.",
                "على شاشة القفل: يمنع Android 8+ النوافذ العائمة فوق شاشة القفل لتطبيقات غير الهاتف الافتراضي، لذا نعتمد على إشعارات VISIBILITY_PUBLIC وشاشة CallerLockScreenActivity عند تفعيل خيار شاشة القفل.",
                "على أجهزة Samsung (One UI مثل Galaxy S24 Ultra): يُنصح باستثناء التطبيق من وضع السكون العميق (Battery Unrestricted) لضمان استجابة فورية في الخلفية."
            )
            Card(
                modifier = Modifier.fillMaxWidth().animateContentSize(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { showAndroidRestrictions = !showAndroidRestrictions }
                            .testTag("app_info_android_restrictions_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        DaleelSectionHeader(
                            title = "قيود نظام Android والشركات المصنعة (بكل شفافية)",
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            if (showAndroidRestrictions) "إخفاء" else "عرض التفاصيل",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    AnimatedVisibility(visible = showAndroidRestrictions) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            restrictionBullets.forEach { line ->
                                Text("• $line", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoSectionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    bullets: List<String>
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            DaleelSectionHeader(
                title = title,
                modifier = Modifier.weight(1f)
            )
        }
        Card(
            shape = MaterialTheme.shapes.extraLarge,
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                bullets.forEach { line ->
                    Text("• $line", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
