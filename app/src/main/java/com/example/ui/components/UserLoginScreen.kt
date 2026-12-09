package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.security.AppUserRole
import com.example.security.InstallationCodeVerifier
import com.example.security.OwnerInstallationActivationResult
import com.example.security.PinVerificationResult
import com.example.security.StandardPinResult

/**
 * One password field for first-install access. The supplied code determines the role;
 * the UI never exposes an owner/standard role selector.
 */
@Composable
fun InstallationAccessScreen(
    onActivate: (String) -> OwnerInstallationActivationResult
) {
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .background(
                        brush = Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary
                            )
                        ),
                        shape = MaterialTheme.shapes.extraLarge
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(44.dp)
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Text(
                    "دليل الأرقام",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    "بوابتك الآمنة إلى دليل جهات الاتصال",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "أدخل كلمة المرور للمتابعة إلى التطبيق.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        "تسجيل الدخول",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            val normalized = InstallationCodeVerifier.normalizeDigits(it)
                            if (normalized.length <= 4) {
                                password = normalized
                                error = null
                            }
                        },
                        label = { Text("كلمة المرور") },
                        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("installation_password_input")
                    )
                    Button(
                        enabled = password.length == 4,
                        onClick = {
                            error = null
                            when (val result = onActivate(password)) {
                                is OwnerInstallationActivationResult.Activated -> password = ""
                                OwnerInstallationActivationResult.InvalidCode -> {
                                    error = "كلمة المرور غير صحيحة."
                                    password = ""
                                }
                                is OwnerInstallationActivationResult.Failed -> {
                                    error = result.message
                                    password = ""
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("installation_login_button")
                    ) {
                        Text("دخول")
                    }
                    error?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}


/**
 * Login screen shown after signing out. The selected role is explicit so a standard user's
 * PIN is never tested against (or counted as a failure for) the owner's PIN vault.
 */
@Composable
fun SessionLoginScreen(
    isOwnerConfigured: Boolean,
    isStandardUserConfigured: Boolean,
    onOwnerLogin: (String) -> PinVerificationResult,
    onStandardUserLogin: (String) -> StandardPinResult
) {
    var selectedRole by remember(isOwnerConfigured, isStandardUserConfigured) {
        mutableStateOf(if (isOwnerConfigured) AppUserRole.OWNER else AppUserRole.STANDARD)
    }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val ownerSelected = selectedRole == AppUserRole.OWNER
    val canLogin = if (ownerSelected) isOwnerConfigured else isStandardUserConfigured

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .background(
                        brush = Brush.linearGradient(
                            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                        ),
                        shape = MaterialTheme.shapes.extraLarge
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(44.dp)
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("دليل الأرقام", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("تسجيل الدخول", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text(
                    "اختر الحساب الذي تريد الدخول به ثم أدخل رمزه.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("نوع الحساب", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (isOwnerConfigured && isStandardUserConfigured) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilterChip(
                                selected = ownerSelected,
                                onClick = { selectedRole = AppUserRole.OWNER; password = ""; error = null },
                                label = { Text("المدير") }
                            )
                            FilterChip(
                                selected = !ownerSelected,
                                onClick = { selectedRole = AppUserRole.STANDARD; password = ""; error = null },
                                label = { Text("المستخدم العادي") }
                            )
                        }
                    } else {
                        Text(
                            if (isOwnerConfigured) "حساب المدير" else "حساب المستخدم العادي",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            val normalized = InstallationCodeVerifier.normalizeDigits(it)
                            if (normalized.length <= 64 && normalized.all(Char::isDigit)) {
                                password = normalized
                                error = null
                            }
                        },
                        label = { Text(if (ownerSelected) "رمز المدير" else "رمز المستخدم العادي") },
                        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("session_login_password_input")
                    )
                    Button(
                        enabled = canLogin && if (ownerSelected) password.length >= 4 else password.length == 4,
                        onClick = {
                            error = null
                            if (ownerSelected) {
                                when (val result = onOwnerLogin(password)) {
                                    PinVerificationResult.Success -> password = ""
                                    is PinVerificationResult.WrongPin -> {
                                        error = "رمز المدير غير صحيح. المحاولات المتبقية: ${result.remainingAttempts}."
                                        password = ""
                                    }
                                    is PinVerificationResult.LockedOut -> {
                                        error = "تم إيقاف محاولات الدخول مؤقتاً لمدة ${result.remainingSeconds} ثانية."
                                        password = ""
                                    }
                                    PinVerificationResult.NotConfigured -> error = "حساب المدير غير مهيأ."
                                }
                            } else {
                                when (val result = onStandardUserLogin(password)) {
                                    StandardPinResult.Success -> password = ""
                                    StandardPinResult.WrongPin -> {
                                        error = "رمز المستخدم العادي غير صحيح."
                                        password = ""
                                    }
                                    StandardPinResult.NotConfigured -> error = "حساب المستخدم العادي غير مهيأ."
                                    is StandardPinResult.LockedOut -> {
                                        error = "تم إيقاف محاولات الدخول مؤقتاً لمدة ${result.remainingSeconds} ثانية."
                                        password = ""
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("session_login_button")
                    ) {
                        Text("دخول")
                    }
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
