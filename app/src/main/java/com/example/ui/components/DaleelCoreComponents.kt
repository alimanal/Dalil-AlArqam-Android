package com.example.ui.components

import com.example.ui.theme.DaleelShapes
import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import com.example.ui.components.rememberKeyboardDismissActions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import com.example.ui.theme.DaleelControlSize
import com.example.ui.theme.DaleelCorners
import com.example.ui.theme.DaleelSpacing
import com.example.ui.theme.DaleelTheme
import com.example.ui.theme.ThemeMode

enum class DaleelCardVariant {
    Standard,
    Compact,
    Selected,
    Warning
}

enum class DaleelButtonVariant {
    Primary,
    Secondary,
    Danger
}

/**
 * Shared card primitive for consistent surfaces, spacing, and semantic states.
 */
@Composable
fun DaleelCard(
    modifier: Modifier = Modifier,
    variant: DaleelCardVariant = DaleelCardVariant.Standard,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = when (variant) {
        DaleelCardVariant.Standard, DaleelCardVariant.Compact -> colorScheme.surface
        DaleelCardVariant.Selected -> colorScheme.primaryContainer.copy(alpha = 0.62f)
        DaleelCardVariant.Warning -> colorScheme.errorContainer.copy(alpha = 0.26f)
    }
    // Keep card outlines subtle and consistent; semantic states only change the tint.
    val border = when (variant) {
        DaleelCardVariant.Selected -> BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.24f))
        DaleelCardVariant.Warning -> BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.24f))
        DaleelCardVariant.Standard, DaleelCardVariant.Compact ->
            BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.28f))
    }
    val innerPadding = if (variant == DaleelCardVariant.Compact) {
        DaleelSpacing.sm
    } else {
        DaleelSpacing.md
    }
    val cardModifier = modifier.testTag("daleel_card")
    val shape = MaterialTheme.shapes.large
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    val elevation = CardDefaults.cardElevation(
        defaultElevation = 0.dp,
        pressedElevation = 3.dp
    )

    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = cardModifier,
            shape = shape,
            colors = colors,
            border = border,
            elevation = elevation
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(innerPadding),
                content = content
            )
        }
    } else {
        Card(
            modifier = cardModifier,
            shape = shape,
            colors = colors,
            border = border,
            elevation = elevation
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(innerPadding),
                content = content
            )
        }
    }
}

/**
 * Primary, secondary, and destructive action button with a consistent touch height.
 */
@Composable
fun DaleelButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: DaleelButtonVariant = DaleelButtonVariant.Primary,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = when (variant) {
        DaleelButtonVariant.Primary -> colorScheme.primary
        DaleelButtonVariant.Secondary -> colorScheme.surface
        DaleelButtonVariant.Danger -> colorScheme.error
    }
    val contentColor = when (variant) {
        DaleelButtonVariant.Primary -> colorScheme.onPrimary
        DaleelButtonVariant.Secondary -> colorScheme.primary
        DaleelButtonVariant.Danger -> colorScheme.onError
    }
    val border = if (variant == DaleelButtonVariant.Secondary) {
        BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.52f))
    } else {
        null
    }

    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = DaleelControlSize.button)
            .testTag("daleel_button"),
        enabled = enabled && !loading,
        shape = RoundedCornerShape(DaleelCorners.md),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        border = border
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(DaleelSpacing.lg),
                color = contentColor,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(DaleelSpacing.lg)
                    )
                }
                Text(
                    text = text,
                    modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                    style = MaterialTheme.typography.labelLarge,
                    softWrap = true,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

/**
 * Outlined single-line input with an explicit 56dp field and separate error guidance.
 */
@Composable
fun DaleelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    leadingIcon: (@Composable () -> Unit)? = null,
    testTag: String = "daleel_text_field"
) {
    val hapticFeedback = LocalHapticFeedback.current
    LaunchedEffect(error) {
        if (!error.isNullOrBlank()) hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DaleelControlSize.input)
                .testTag(testTag),
            enabled = enabled,
            readOnly = readOnly,
            singleLine = true,
            label = { Text(label) },
            placeholder = placeholder?.let { hint -> { Text(hint) } },
            leadingIcon = leadingIcon,
            isError = error != null,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                imeAction = imeAction
            ),
            keyboardActions = rememberKeyboardDismissActions(),
            shape = DaleelShapes.large,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                errorBorderColor = MaterialTheme.colorScheme.error,
                focusedLabelColor = MaterialTheme.colorScheme.primary,
                errorLabelColor = MaterialTheme.colorScheme.error
            )
        )
        if (!error.isNullOrBlank()) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * Section title with optional supporting copy and a trailing action.
 */
@Composable
fun DaleelSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("daleel_section_header"),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(DaleelCorners.lg),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .heightIn(min = 32.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
            )
            Column(
                modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    softWrap = true
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        modifier = Modifier.fillMaxWidth().widthIn(min = 0.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = true
                    )
                }
            }
            if (action != null) action()
        }
    }
}

// Light and dark previews are provided for every core primitive.

@Preview(name = "DaleelCard — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelCardLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelCard(modifier = Modifier.padding(DaleelSpacing.md)) {
            Text("بطاقة دليل الأرقام", style = MaterialTheme.typography.titleMedium)
            Text("معاينة البطاقة الأساسية", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Preview(name = "DaleelCard — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelCardDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelCard(modifier = Modifier.padding(DaleelSpacing.md), variant = DaleelCardVariant.Selected) {
            Text("بطاقة محددة", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Preview(name = "DaleelButton — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelButtonLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelButton(
            text = "متابعة",
            onClick = {},
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelButton — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelButtonDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelButton(
            text = "حذف",
            onClick = {},
            modifier = Modifier.padding(DaleelSpacing.md),
            variant = DaleelButtonVariant.Danger
        )
    }
}

@Preview(name = "DaleelTextField — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelTextFieldLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelTextField(
            value = "",
            onValueChange = {},
            label = "الاسم",
            placeholder = "أدخل الاسم",
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelTextField — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelTextFieldDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelTextField(
            value = "أحمد",
            onValueChange = {},
            label = "الاسم",
            error = "يرجى التحقق من الاسم",
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelSectionHeader — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelSectionHeaderLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelSectionHeader(
            title = "قاعدة الأرقام",
            subtitle = "إدارة السجلات والمصادر",
            modifier = Modifier.padding(DaleelSpacing.md),
            action = { Text("عرض الكل", color = MaterialTheme.colorScheme.primary) }
        )
    }
}

@Preview(name = "DaleelSectionHeader — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelSectionHeaderDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelSectionHeader(
            title = "إحصائيات قاعدة البيانات",
            subtitle = "ملخص آخر تحديث",
            modifier = Modifier.padding(DaleelSpacing.md),
            action = { Text("التفاصيل", color = MaterialTheme.colorScheme.primary) }
        )
    }
}
