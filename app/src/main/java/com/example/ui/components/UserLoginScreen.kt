package com.example.ui.components
import androidx.compose.ui.text.input.ImeAction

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.security.AppUserRole
import com.example.security.InstallationCodeVerifier
import com.example.security.OwnerInstallationActivationResult
import com.example.security.PinCheckResult
import com.example.security.PinVerificationResult
import com.example.security.SessionPinLoginResult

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
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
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


private fun PinCheckResult.toDebugLabel(): String = when (this) {
    PinCheckResult.Match -> "Match"
    PinCheckResult.NoMatch -> "NoMatch"
    PinCheckResult.NotConfigured -> "NotConfigured"
    is PinCheckResult.LockedOut -> "LockedOut(${remainingSeconds}s)"
}

/** A single PIN field routes to the matching local role without showing account names. */
@Composable
fun SessionLoginScreen(onLogin: (String) -> SessionPinLoginResult) {
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var debugChecks by remember { mutableStateOf<String?>(null) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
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
                modifier = Modifier.size(84.dp).background(
                    brush = Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)),
                    shape = MaterialTheme.shapes.extraLarge
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.VerifiedUser, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(44.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("دليل الأرقام", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("تسجيل الدخول", style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text("أدخل رمز الدخول للمتابعة.", style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            val normalized = InstallationCodeVerifier.normalizeDigits(it)
                            if (normalized.length <= 64 && normalized.all(Char::isDigit)) {
                                password = normalized
                                error = null
                                debugChecks = null
                            }
                        },
                        label = { Text("رمز الدخول") },
                        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardActions = rememberKeyboardDismissActions(),
                        modifier = Modifier.fillMaxWidth().testTag("session_login_password_input")
                    )
                    Button(
                        enabled = password.length >= 4,
                        onClick = {
                            error = null
                            when (val result = onLogin(password)) {
                                SessionPinLoginResult.Success -> {
                                    password = ""
                                    debugChecks = null
                                }
                                is SessionPinLoginResult.WrongPin -> {
                                    error = "رمز الدخول غير صحيح."
                                    debugChecks = "ديبغ: owner=${result.ownerCheck.toDebugLabel()} std=${result.standardCheck.toDebugLabel()}"
                                    password = ""
                                }
                                is SessionPinLoginResult.NotConfigured -> {
                                    error = "لا يوجد حساب مهيأ لهذا الرمز."
                                    debugChecks = "ديبغ: owner=${result.ownerCheck.toDebugLabel()} std=${result.standardCheck.toDebugLabel()}"
                                }
                                is SessionPinLoginResult.LockedOut -> {
                                    error = "تم إيقاف محاولات الدخول مؤقتاً لمدة ${result.remainingSeconds} ثانية."
                                    debugChecks = "ديبغ: owner=${result.ownerCheck.toDebugLabel()} std=${result.standardCheck.toDebugLabel()}"
                                    password = ""
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("session_login_button")
                    ) { Text("دخول") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (com.example.BuildConfig.DEBUG && error != null && debugChecks != null) {
                        Text(
                            text = debugChecks!!,
                            fontSize = 10.sp,
                            color = Color.Gray
                        )
                    }
                }
            }
        }
    }
}
