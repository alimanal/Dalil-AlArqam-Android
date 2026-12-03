package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.security.PinVerificationResult
import com.example.security.StandardPinResult

@Composable
fun UserLoginScreen(
    standardUserConfigured: Boolean,
    onOwnerLogin: (String) -> PinVerificationResult,
    onStandardLogin: (String) -> StandardPinResult
) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("دليل الأرقام", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "أدخل رمز الحساب. رمز المدير هو نفسه رمز المالك المستخدم لحماية قاعدة البيانات.",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(20.dp))
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        if (it.length <= 32 && it.all(Char::isDigit)) {
                            pin = it
                            error = null
                        }
                    },
                    label = { Text("رمز الدخول") },
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    enabled = pin.length >= 6,
                    onClick = {
                        error = when (val result = onOwnerLogin(pin)) {
                            PinVerificationResult.Success -> null
                            is PinVerificationResult.WrongPin -> "رمز المدير غير صحيح. المحاولات المتبقية: ${result.remainingAttempts}"
                            is PinVerificationResult.LockedOut -> "تم إيقاف المحاولة مؤقتاً. حاول بعد ${result.remainingSeconds} ثانية."
                            PinVerificationResult.NotConfigured -> "لم يتم إعداد رمز المالك بعد."
                        }
                        if (error != null) pin = ""
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("دخول المدير") }
                Button(
                    enabled = pin.length == 4 && standardUserConfigured,
                    onClick = {
                        error = when (val result = onStandardLogin(pin)) {
                            StandardPinResult.Success -> null
                            StandardPinResult.NotConfigured -> "لم يُنشئ المدير حساب المستخدم العادي بعد."
                            StandardPinResult.WrongPin -> "رمز المستخدم العادي غير صحيح."
                            is StandardPinResult.LockedOut -> "تم إيقاف المحاولة مؤقتاً. حاول بعد ${result.remainingSeconds} ثانية."
                        }
                        if (error != null) pin = ""
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("دخول المستخدم") }
                if (!standardUserConfigured) {
                    Text(
                        "حساب المستخدم العادي غير مُعدّ حالياً. يمكن للمدير إنشاؤه من إعدادات الحساب.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}
