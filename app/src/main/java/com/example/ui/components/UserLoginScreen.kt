package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.security.InstallationCodeVerifier
import com.example.security.OwnerInstallationActivationResult

@Composable
fun InstallationAccessScreen(
    pendingRecoveryKey: String?,
    onOwnerActivate: (String) -> OwnerInstallationActivationResult,
    onStandardActivate: (String) -> Boolean,
    onRecoveryKeyAcknowledged: () -> Unit
) {
    val context = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var recoveryKey by remember(pendingRecoveryKey) { mutableStateOf(pendingRecoveryKey) }
    var acknowledged by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Filled.Shield,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.height(56.dp)
        )
        Text(
            "دليل الأرقام",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))

        if (recoveryKey != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "احفظ مفتاح استرداد قاعدة البيانات",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        "هذا المفتاح يُعرض مرة واحدة فقط. احتفظ به خارج الهاتف لاستعادة النسخ الاحتياطية أو التعامل مع فقدان بيانات الاعتماد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        recoveryKey.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("Daleel recovery key", recoveryKey))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null)
                        Text("نسخ مفتاح الاسترداد")
                    }
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = acknowledged,
                            onCheckedChange = { acknowledged = it }
                        )
                        Text(
                            "حفظت مفتاح الاسترداد خارج الهاتف",
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    Button(
                        enabled = acknowledged,
                        onClick = {
                            onRecoveryKeyAcknowledged()
                            recoveryKey = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("المتابعة إلى التطبيق")
                    }
                }
            }
        } else {
            Text(
                "أدخل رمز التفعيل المحدد مسبقاً لنوع الحساب. لا تحتاج إلى إنشاء رمز جديد عند تثبيت التطبيق.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = {
                            val normalized = InstallationCodeVerifier.normalizeDigits(it)
                            if (normalized.length <= 4) {
                                pin = normalized
                                error = null
                            }
                        },
                        label = { Text("رمز التفعيل") },
                        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = pin.length == 4,
                        onClick = {
                            error = null
                            when (val result = onOwnerActivate(pin)) {
                                is OwnerInstallationActivationResult.Activated -> {
                                    pin = ""
                                    recoveryKey = result.recoveryKey
                                }
                                OwnerInstallationActivationResult.InvalidCode -> {
                                    error = "رمز تفعيل المدير غير صحيح."
                                    pin = ""
                                }
                                is OwnerInstallationActivationResult.Failed -> {
                                    error = result.message
                                    pin = ""
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("الدخول كمدير")
                    }
                    OutlinedButton(
                        enabled = pin.length == 4,
                        onClick = {
                            if (onStandardActivate(pin)) {
                                pin = ""
                                error = null
                            } else {
                                error = "رمز تفعيل المستخدم العادي غير صحيح أو تعذر حفظ الحساب."
                                pin = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("الدخول كمستخدم عادي")
                    }
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
