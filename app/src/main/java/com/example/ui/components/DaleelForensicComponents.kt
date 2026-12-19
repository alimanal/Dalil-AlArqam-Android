package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import android.content.ClipData
import kotlinx.coroutines.launch
import androidx.compose.ui.tooling.preview.Preview
import com.example.ui.theme.DaleelCorners
import com.example.ui.theme.DaleelControlSize
import com.example.ui.theme.DaleelSpacing
import com.example.ui.theme.DaleelTheme
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.technicalStyle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class DaleelConfirmSeverity {
    Normal,
    Warning,
    Destructive
}

/**
 * Displays a complete SHA-256 digest with selectable text, copy action, and verification state.
 */
@Composable
fun DaleelEvidenceHash(
    hash: String,
    modifier: Modifier = Modifier,
    label: String = "SHA-256",
    verified: Boolean? = null
) {
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("daleel_evidence_hash"),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant
            )
            when (verified) {
                true -> DaleelBadge(
                    text = "موثّق",
                    variant = DaleelBadgeVariant.Success,
                    icon = Icons.Filled.CheckCircle
                )
                false -> DaleelBadge(
                    text = "غير متطابق",
                    variant = DaleelBadgeVariant.Error,
                    icon = Icons.Filled.Error
                )
                null -> Unit
            }
            IconButton(
                onClick = { clipboardScope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("SHA-256", hash))) } },
                modifier = Modifier.size(DaleelControlSize.iconButton)
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "نسخ البصمة",
                    tint = scheme.onSurfaceVariant
                )
            }
        }
        SelectionContainer {
            Text(
                text = hash,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = DaleelSpacing.xxs),
                style = technicalStyle,
                color = scheme.onSurface,
                softWrap = false
            )
        }
    }
}

/**
 * Shows the source UTC timestamp and its device-local representation.
 * Copy always writes the original ISO-8601 value, not the formatted local value.
 */
@Composable
fun DaleelTimestamp(
    utcIso: String,
    modifier: Modifier = Modifier,
    showLocal: Boolean = true,
    copyable: Boolean = true
) {
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()
    val instant = remember(utcIso) { Instant.parse(utcIso) }
    val localFormatter = remember {
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.ROOT)
    }
    val localValue = remember(instant) {
        instant.atZone(ZoneId.systemDefault()).format(localFormatter)
    }
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("daleel_timestamp"),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
            ) {
                Text(
                    text = "UTC",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                Text(
                    text = utcIso,
                    style = technicalStyle,
                    color = scheme.onSurface
                )
            }
            if (copyable) {
                IconButton(
                    onClick = { clipboardScope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("UTC timestamp", utcIso))) } },
                    modifier = Modifier.size(DaleelControlSize.iconButton)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "نسخ الطابع الزمني",
                        tint = scheme.onSurfaceVariant
                    )
                }
            }
        }
        if (showLocal) {
            Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
                Text(
                    text = "التوقيت المحلي",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                Text(
                    text = localValue,
                    style = technicalStyle,
                    color = scheme.onSurface
                )
            }
        }
    }
}

/**
 * Confirmation dialog with a semantic icon and action treatment for each severity.
 */
@Composable
fun DaleelConfirmDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmText: String = "تأكيد",
    dismissText: String = "إلغاء",
    severity: DaleelConfirmSeverity = DaleelConfirmSeverity.Normal
) {
    val scheme = MaterialTheme.colorScheme
    val severityIcon = when (severity) {
        DaleelConfirmSeverity.Normal -> Icons.Outlined.Info
        DaleelConfirmSeverity.Warning -> Icons.Outlined.Warning
        DaleelConfirmSeverity.Destructive -> Icons.Filled.DeleteForever
    }
    val severityTint = when (severity) {
        DaleelConfirmSeverity.Normal -> scheme.primary
        DaleelConfirmSeverity.Warning -> scheme.secondary
        DaleelConfirmSeverity.Destructive -> scheme.error
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("daleel_confirm_dialog"),
        icon = {
            Icon(
                imageVector = severityIcon,
                contentDescription = null,
                modifier = Modifier.size(DaleelControlSize.largeIcon),
                tint = severityTint
            )
        },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = scheme.onSurface
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
        },
        confirmButton = {
            when (severity) {
                DaleelConfirmSeverity.Normal -> DaleelButton(
                    text = confirmText,
                    onClick = onConfirm,
                    variant = DaleelButtonVariant.Primary
                )
                DaleelConfirmSeverity.Warning -> Button(
                    onClick = onConfirm,
                    modifier = Modifier.height(DaleelControlSize.button),
                    shape = RoundedCornerShape(DaleelCorners.md),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.secondary,
                        contentColor = scheme.onSecondary
                    )
                ) {
                    Text(confirmText, style = MaterialTheme.typography.labelLarge)
                }
                DaleelConfirmSeverity.Destructive -> DaleelButton(
                    text = confirmText,
                    onClick = onConfirm,
                    variant = DaleelButtonVariant.Danger
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = dismissText,
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant
                )
            }
        },
        shape = RoundedCornerShape(DaleelCorners.lg),
        containerColor = scheme.surface
    )
}

// Light and dark previews are provided for all forensic components.

@Preview(name = "DaleelEvidenceHash — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelEvidenceHashLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelEvidenceHash(
            hash = "a3f5c8d1e7b9a2f4c6d8e0b1a3f5c7d9e1b2a4f6c8d0e2b4a6f8c1d3e5b7a9c0",
            verified = true,
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelEvidenceHash — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelEvidenceHashDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelEvidenceHash(
            hash = "b4e6d8f0a2c5e7b9d1f3a5c8e0b2d4f6a8c1e3b5d7f9a0c2e4b6d8f1a3c5e7b9",
            verified = false,
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelTimestamp — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelTimestampLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelTimestamp(
            utcIso = "2026-12-10T07:30:00Z",
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelTimestamp — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelTimestampDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelTimestamp(
            utcIso = "2026-12-10T07:30:00Z",
            showLocal = false,
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelConfirmDialog — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelConfirmDialogLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelConfirmDialog(
            title = "حذف مصدر البيانات؟",
            message = "سيتم حذف المصدر وسجلاته المرتبطة. لا يمكن التراجع عن هذه العملية.",
            onConfirm = {},
            onDismiss = {},
            severity = DaleelConfirmSeverity.Destructive
        )
    }
}

@Preview(name = "DaleelConfirmDialog — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelConfirmDialogDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelConfirmDialog(
            title = "متابعة العملية؟",
            message = "تحتاج هذه العملية إلى تأكيد قبل المتابعة.",
            onConfirm = {},
            onDismiss = {},
            severity = DaleelConfirmSeverity.Warning
        )
    }
}
