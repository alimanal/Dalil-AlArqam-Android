package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.input.ImeAction

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.model.CategoryWithCount
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.NameFrequency
import com.example.security.PinVerificationResult
import com.example.security.SecurityManager
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild
import com.example.ui.theme.DaleelElevation
import com.example.ui.theme.DaleelShapes
import com.example.ui.theme.DaleelSpacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ArabicFormatters {
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 بايت"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.2f ميجابايت", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.1f كيلوبايت", kb)
            else -> "$bytes بايت"
        }
    }

    fun formatMetricCount(value: String): String {
        if (value.length <= 6 || !value.all { it.isDigit() }) return value
        return value.reversed().chunked(3).joinToString(" ").reversed()
    }

    fun formatTimestamp(epochMs: Long?): String {
        if (epochMs == null || epochMs <= 0L) return "لا توجد عمليات استيراد بعد"
        val fmt = SimpleDateFormat("yyyy/MM/dd - hh:mm a", Locale("ar"))
        return fmt.format(Date(epochMs))
    }
}

@Composable
fun FirstRunSecuritySetupScreen(
    onSetupPin: (String) -> String,
    onCompleted: () -> Unit
) {
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var generatedRecoveryKey by remember { mutableStateOf<String?>(null) }
    var acknowledgedSavedOutside by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.widthIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.tertiary
                                )
                            ),
                            shape = MaterialTheme.shapes.large
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(38.dp)
                    )
                }

                Text(
                    text = "تأمين دليل الأرقام",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "تُشفَّر قاعدة البيانات محلياً عبر SQLCipher و Android Keystore دون اتصال بالإنترنت. أنشئ رمز المالك (4 أرقام) لحماية الإعدادات والاستيراد والنسخ الاحتياطي.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (generatedRecoveryKey == null) {
                    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                shape = DaleelShapes.large,
                                value = pin,
                                onValueChange = { if (it.all(Char::isDigit)) pin = it },
                                label = { Text("رمز المالك (4 أرقام)") },
                                isError = errorMsg != null && pin.length < SecurityManager.MIN_PIN_LENGTH,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showPin = !showPin }) {
                                        Icon(
                                            imageVector = if (showPin) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = "إظهار أو إخفاء الرمز"
                                        )
                                    }
                                },
                                keyboardActions = rememberKeyboardDismissActions(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_pin_input")
                            )

                            OutlinedTextField(
                                shape = DaleelShapes.large,
                                value = confirmPin,
                                onValueChange = { if (it.all(Char::isDigit)) confirmPin = it },
                                label = { Text("تأكيد رمز المالك") },
                                isError = errorMsg != null && pin != confirmPin,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardActions = rememberKeyboardDismissActions(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_confirm_pin_input")
                            )

                            errorMsg?.let {
                                Text(
                                    text = it,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }

                            Button(
                                onClick = {
                                    when {
                                        pin.length < SecurityManager.MIN_PIN_LENGTH -> {
                                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                            errorMsg = "يجب أن لا يقل رمز المالك عن ${SecurityManager.MIN_PIN_LENGTH} أرقام"
                                        }
                                        pin != confirmPin -> {
                                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                            errorMsg = "الرمزان غير متطابقين"
                                        }
                                        else -> {
                                            errorMsg = null
                                            generatedRecoveryKey = onSetupPin(pin)
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_create_pin_button")
                            ) {
                                Text("إنشاء رمز المالك وتوليد مفتاح الاسترداد")
                            }
                        }
                    }
                } else {
                    val recKey = generatedRecoveryKey!!
                    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = "مفتاح الاسترداد (يُعرض مرة واحدة فقط)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            Text(
                                text = "احفظ هذا المفتاح في مكان آمن خارج الهاتف (ورقياً أو في مدير كلمات مرور خارجي). لن يمكن عرضه مجدداً، وستحتاجه مع رمز المالك لاستعادة النسخ الاحتياطية على هاتف آخر أو إعادة تعيين الرمز.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = recKey,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("recovery_key_display")
                                    )
                                    IconButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("Recovery Key", recKey))
                                        }
                                    ) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = "نسخ مفتاح الاسترداد")
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Checkbox(
                                    checked = acknowledgedSavedOutside,
                                    onCheckedChange = { acknowledgedSavedOutside = it },
                                    modifier = Modifier.testTag("ack_recovery_checkbox")
                                )
                                Text(
                                    text = "أؤكد أنني حفظت مفتاح الاسترداد خارج الهاتف.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }

                            Button(
                                enabled = acknowledgedSavedOutside,
                                onClick = onCompleted,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_finish_button")
                            ) {
                                Text("المتابعة إلى دليل الأرقام")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ManualLockScreen(
    onVerifyPin: (String) -> PinVerificationResult,
    onResetPinWithRecovery: (String, String) -> Boolean
) {
    var pin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showRecoveryReset by remember { mutableStateOf(false) }
    var recKey by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    val hapticFeedback = LocalHapticFeedback.current

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp)
                )
                Text(
                    text = "التطبيق مقفل يدوياً",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "أدخل رمز المالك لفتح واجهة دليل الأرقام.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!showRecoveryReset) {
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = pin,
                        onValueChange = { if (it.all(Char::isDigit)) pin = it },
                        label = { Text("رمز المالك") },
                        isError = errorMsg != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_lock_pin_input")
                    )

                    errorMsg?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    Button(
                        onClick = {
                            when (val res = onVerifyPin(pin)) {
                                is PinVerificationResult.Success -> {
                                    pin = ""
                                    errorMsg = null
                                }
                                is PinVerificationResult.WrongPin -> {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    errorMsg = "رمز غير صحيح. المحاولات المتبقية: ${res.remainingAttempts}"
                                }
                                is PinVerificationResult.LockedOut -> {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    errorMsg = "تم القفل مؤقتاً بعد 5 محاولات خاطئة. حاول بعد ${res.remainingSeconds} ثانية."
                                }
                                is PinVerificationResult.NotConfigured -> Unit
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_lock_unlock_button")
                    ) {
                        Text("فتح القفل")
                    }

                    TextButton(onClick = { showRecoveryReset = true; errorMsg = null }) {
                        Text("نسيت الرمز؟ إعادة التعيين بمفتاح الاسترداد")
                    }
                } else {
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = recKey,
                        onValueChange = { recKey = it },
                        label = { Text("مفتاح الاسترداد") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = newPin,
                        onValueChange = { if (it.all(Char::isDigit)) newPin = it },
                        label = { Text("رمز مالك جديد (4 أرقام)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    errorMsg?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = {
                            if (newPin.length < SecurityManager.MIN_PIN_LENGTH) {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                errorMsg = "الرمز الجديد يجب أن يكون 4 أرقام"
                            } else if (onResetPinWithRecovery(recKey, newPin)) {
                                errorMsg = null
                                showRecoveryReset = false
                            } else {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                errorMsg = "مفتاح الاسترداد غير صحيح"
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("إعادة تعيين الرمز وفتح القفل")
                    }
                    TextButton(onClick = { showRecoveryReset = false; errorMsg = null }) {
                        Text("رجوع")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinGateDialog(
    title: String,
    subtitle: String = "أدخل رمز المالك للمتابعة",
    onDismiss: () -> Unit,
    onVerifyPin: (String) -> PinVerificationResult,
    onVerified: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val hapticFeedback = LocalHapticFeedback.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(shape = DaleelShapes.large, value = pin, onValueChange = { if (it.all(Char::isDigit)) { pin = it; if (errorMsg != null) errorMsg = null } },
                label = { Text("رمز المالك (4 أرقام)") }, isError = errorMsg != null, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                visualTransformation = PasswordVisualTransformation(), keyboardActions = rememberKeyboardDismissActions(),
                modifier = Modifier.fillMaxWidth().testTag("pin_gate_input"))
            errorMsg?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                Button(onClick = {
                    when (val result = onVerifyPin(pin)) {
                        is PinVerificationResult.Success -> onVerified(pin)
                        is PinVerificationResult.WrongPin -> { hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress); errorMsg = "رمز خاطئ. المتبقي: ${result.remainingAttempts} محاولات" }
                        is PinVerificationResult.LockedOut -> { hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress); errorMsg = "تم قفل الإدارة مؤقتاً لمدة ${result.remainingSeconds} ثانية." }
                        is PinVerificationResult.NotConfigured -> { hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress); errorMsg = "لم يتم تهيئة رمز المالك بعد" }
                    }
                }, modifier = Modifier.weight(1f).testTag("pin_gate_confirm")) { Text("تأكيد") }
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneDetailsBottomSheet(
    names: List<NameFrequency>,
    entries: List<DirectoryEntryWithDetails>,
    onDismiss: () -> Unit,
    onEditEntry: (DirectoryEntryEntity) -> Unit,
    canEdit: Boolean = true
) {
    val first = entries.firstOrNull()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = first?.entry?.rawPhone?.ifBlank { first.entry.normalizedPhone } ?: "تفاصيل الرقم",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            if (first != null && first.entry.normalizedPhone.isNotBlank()) {
                Text(
                    text = "الصيغة الموحدة: ${first.entry.normalizedPhone} • إجمالي النسخ: ${entries.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(names) { idx, nf ->
                    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${idx + 1}. ${nf.rawName.ifBlank { "بدون اسم" }}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "المصادر: ${nf.sourcesSummary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = "${nf.occurrenceCount}×",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }

                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "النسخ المستقلة ومصادرها (${entries.size}):",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                items(entries) { item ->
                    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.entry.rawName.ifBlank { "بدون اسم" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "المصدر: ${item.sourceFileName} | ${item.entry.sheetOrTableName} | صف ${item.entry.rowNumber}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (canEdit) {
                                TextButton(onClick = { onEditEntry(item.entry) }) {
                                    Text("تعديل")
                                }
                            }
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("إغلاق")
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntryEditorDialog(
    title: String,
    initialName: String,
    initialPhone: String,
    initialCategoryId: Long?,
    categories: List<CategoryWithCount>,
    onDismiss: () -> Unit,
    onSave: (name: String, phone: String, categoryId: Long?) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var phone by remember { mutableStateOf(initialPhone) }
    var selectedCatId by remember { mutableStateOf(initialCategoryId) }
    var expanded by remember { mutableStateOf(false) }
    val selectedCatName = categories.firstOrNull { it.id == selectedCatId }?.name ?: "بدون تصنيف"
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedTextField(shape = DaleelShapes.large, value = name, onValueChange = { name = it }, label = { Text("الاسم") }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = rememberKeyboardDismissActions(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(shape = DaleelShapes.large, value = phone, onValueChange = { phone = it }, label = { Text("رقم الهاتف (اختياري للسجلات بدون رقم)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done), keyboardActions = rememberKeyboardDismissActions(), modifier = Modifier.fillMaxWidth())
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(shape = DaleelShapes.large, value = selectedCatName, onValueChange = {}, readOnly = true, label = { Text("التصنيف") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = rememberKeyboardDismissActions(), modifier = Modifier.menuAnchor().fillMaxWidth())
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(text = { Text("بدون تصنيف") }, onClick = { selectedCatId = null; expanded = false })
                    categories.forEach { cat -> DropdownMenuItem(text = { Text(cat.name) }, onClick = { selectedCatId = cat.id; expanded = false }) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                Button(enabled = name.isNotBlank() || phone.isNotBlank(), onClick = { onSave(name, phone, selectedCatId) }, modifier = Modifier.weight(1f)) { Text("حفظ") }
            }
        }
    }
}
/** Standard thin outline shared by data and navigation cards. */
@Composable
fun DaleelCardBorder(): BorderStroke = BorderStroke(
    width = 0.5.dp,
    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
)

/** Animated loading placeholder for search results and directory records. */
@Composable
fun ShimmerSearchCard(
    modifier: Modifier = Modifier,
    lineCount: Int = 3
) {
    val transition = rememberInfiniteTransition(label = "search-card-shimmer")
    val shimmerOffset by transition.animateFloat(
        initialValue = -360f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "search-card-shimmer-offset"
    )
    val shimmerBrush = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f),
            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f)
        ),
        start = Offset(shimmerOffset, 0f),
        end = Offset(shimmerOffset + 320f, 0f)
    )

    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        modifier = modifier.testTag("shimmer_search_card"),
        
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.md),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            Box(
                Modifier.fillMaxWidth(0.42f).height(14.dp)
                    .clip(RoundedCornerShape(DaleelSpacing.xxs)).background(shimmerBrush)
            )
            repeat(lineCount.coerceIn(1, 5)) { index ->
                Box(
                    Modifier.fillMaxWidth(if (index == lineCount - 1) 0.62f else 0.88f)
                        .height(11.dp)
                        .clip(RoundedCornerShape(DaleelSpacing.xxs))
                        .background(shimmerBrush)
                )
            }
        }
    }
}

/**
 * Reusable glass surface with a subtle vertical highlight.
 *
 * When [hazeState] is supplied, the content behind this card must use
 * Modifier.haze(state) with the same state to provide the live blur.
 * Without a state, the component keeps a translucent surface fallback.
 */
@Composable
fun GlassmorphicCard(
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val hazeStyle = HazeStyle(
        backgroundColor = Color.Transparent,
        tints = listOf(
            HazeTint.Color(surfaceColor.copy(alpha = 0.82f))
        ),
        blurRadius = 20.dp,
        noiseFactor = 0.05f
    )
    val glassEffect = hazeState?.let { state ->
        Modifier.hazeChild(state = state, style = hazeStyle)
    } ?: Modifier.background(surfaceColor.copy(alpha = 0.88f))

    Box(
        modifier = modifier
            .clip(shape)
            .then(glassEffect)
            .border(
                width = 1.5.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.88f),
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.74f),
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
                    )
                ),
                shape = shape
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DaleelSpacing.md),
            content = content
        )
    }
}

@Composable
fun StatMetricCard(
    title: String,
    value: String,
    icon: ImageVector,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val displayValue = ArabicFormatters.formatMetricCount(value)
    val valueStyle = when {
        displayValue.length <= 6 -> MaterialTheme.typography.headlineSmall
        displayValue.length <= 10 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.titleMedium
    }

    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = modifier,
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DaleelSpacing.md),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    text = displayValue,
                    modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                    style = valueStyle,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    softWrap = true
                )
            }
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = true
            )
        }
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Card(
        shape = DaleelShapes.large,
        border = DaleelCardBorder(),
        modifier = Modifier.fillMaxWidth(),
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)),
        elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.flat)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DaleelSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}
