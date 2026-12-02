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
import androidx.compose.material.icons.filled.Person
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
    var ownerPin by remember { mutableStateOf("") }
    var standardPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("دليل الأرقام", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("اختر نوع الحساب وسجّل الدخول", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(20.dp))
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("المدير", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = ownerPin,
                    onValueChange = { if (it.all(Char::isDigit)) ownerPin = it },
                    label = { Text("رمز المالك") },
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    enabled = ownerPin.length >= 6,
                    onClick = {
                        error = when (val result = onOwnerLogin(ownerPin)) {
                            is PinVerificationResult.Success -> null
                            is PinVerificationResult.WrongPin -> "رمز المدير غير صحيح. المحاولات المتبقية: ${result.remainingAttempts}"
                            is PinVerificationResult.LockedOut -> "تم إيقاف المحاولة مؤقتاً لمدة ${result.remainingSeconds} ثانية."
                            is PinVerificationResult.NotConfigured -> "لم يتم إعداد رمز المدير بعد."
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("دخول المدير") }
            }
        }
        if (standardUserConfigured) {
            Spacer(Modifier.height(14.dp))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("المستخدم العادي", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = standardPin,
                        onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) standardPin = it },
                        label = { Text("رمز المستخدم (4 أرقام)") },
                        leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = standardPin.length == 4,
                        onClick = {
                            error = when (val result = onStandardLogin(standardPin)) {
                                is StandardPinResult.Success -> null
                                is StandardPinResult.WrongPin -> "رمز المستخدم غير صحيح."
                                is StandardPinResult.LockedOut -> "تم إيقاف المحاولة مؤقتاً لمدة ${result.remainingSeconds} ثانية."
                                is StandardPinResult.NotConfigured -> "حساب المستخدم غير مهيأ."
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("دخول المستخدم") }
                }
            }
        }
        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
    }
}
