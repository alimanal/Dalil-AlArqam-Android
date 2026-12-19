package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.DaleelCorners
import com.example.ui.theme.DaleelControlSize
import com.example.ui.theme.DaleelSpacing
import com.example.ui.theme.DaleelTheme
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.technicalStyle

enum class DaleelBadgeVariant {
    Neutral,
    Success,
    Warning,
    Error,
    Info
}

enum class DaleelErrorSeverity {
    Info,
    Warning,
    Error,
    Fatal
}

/**
 * A compact, optionally expandable row for structured data and metadata.
 */
@Composable
fun DaleelDataRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    expanded: Boolean = false,
    expandedContent: @Composable (() -> Unit)? = null,
    emphasizedTitle: Boolean = false,
    emphasizedSubtitle: Boolean = false
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("daleel_data_row")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (subtitle.isNullOrBlank()) DaleelControlSize.button else DaleelControlSize.input)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            Column(
                modifier = Modifier.weight(1f).widthIn(min = 0.dp).animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
            ) {
                Text(
                    text = title,
                    style = if (emphasizedTitle) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                    fontWeight = if (emphasizedTitle) FontWeight.Bold else FontWeight.Normal,
                    letterSpacing = if (emphasizedTitle) 0.2.sp else 0.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    softWrap = true
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = if (emphasizedSubtitle) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
                        fontWeight = if (emphasizedSubtitle) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (emphasizedSubtitle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = true
                    )
                }
            }
            if (trailing != null) trailing()
        }
        AnimatedVisibility(visible = expanded && expandedContent != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = DaleelSpacing.md,
                        end = DaleelSpacing.md,
                        bottom = DaleelSpacing.sm
                    )
            ) {
                expandedContent?.invoke()
            }
        }
    }
}

/**
 * Semantic status badge. Its label always communicates the state independently of color.
 */
@Composable
fun DaleelBadge(
    text: String,
    modifier: Modifier = Modifier,
    variant: DaleelBadgeVariant = DaleelBadgeVariant.Neutral,
    icon: ImageVector? = null
) {
    val scheme = MaterialTheme.colorScheme
    val containerColor: Color
    val contentColor: Color
    when (variant) {
        DaleelBadgeVariant.Neutral -> {
            containerColor = scheme.surfaceVariant
            contentColor = scheme.onSurfaceVariant
        }
        DaleelBadgeVariant.Success -> {
            containerColor = scheme.tertiaryContainer
            contentColor = scheme.onTertiaryContainer
        }
        DaleelBadgeVariant.Warning -> {
            containerColor = scheme.secondaryContainer
            contentColor = scheme.onSecondaryContainer
        }
        DaleelBadgeVariant.Error -> {
            containerColor = scheme.errorContainer
            contentColor = scheme.onErrorContainer
        }
        DaleelBadgeVariant.Info -> {
            containerColor = scheme.primaryContainer
            contentColor = scheme.onPrimaryContainer
        }
    }

    Row(
        modifier = modifier
            .heightIn(min = DaleelSpacing.xl)
            .widthIn(max = 144.dp)
            .background(
                color = containerColor,
                shape = RoundedCornerShape(DaleelCorners.sm)
            )
            .padding(horizontal = DaleelSpacing.sm, vertical = DaleelSpacing.xxs)
            .testTag("daleel_badge"),
        horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(DaleelSpacing.md)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            softWrap = true
        )
    }
}

/**
 * Empty content guidance with an optional caller-provided action.
 * Supply DaleelButton(variant = Secondary) as the action for the standard treatment.
 */
@Composable
fun DaleelEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector = Icons.Outlined.Inbox,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(DaleelSpacing.xl)
            .testTag("daleel_empty_state"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(DaleelSpacing.xxxl)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        if (action != null) {
            Spacer(modifier = Modifier.height(DaleelSpacing.xxs))
            action()
        }
    }
}

/**
 * Progress feedback supporting both indeterminate and determinate work.
 */
@Composable
fun DaleelLoading(
    modifier: Modifier = Modifier,
    message: String? = null,
    progress: Float? = null,
    onCancel: (() -> Unit)? = null
) {
    val normalizedProgress = progress?.coerceIn(0f, 1f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(DaleelSpacing.md)
            .testTag("daleel_loading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
    ) {
        if (normalizedProgress == null) {
            CircularProgressIndicator(
                modifier = Modifier.size(DaleelSpacing.xl),
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!message.isNullOrBlank()) {
                    Text(
                        text = message,
                        modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        softWrap = true
                    )
                }
                Text(
                    text = "${(normalizedProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LinearProgressIndicator(
                progress = { normalizedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    // TODO: add dedicated token for the 4dp progress track height.
                    .height(DaleelSpacing.xxs),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
        if (normalizedProgress == null && !message.isNullOrBlank()) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        if (onCancel != null) {
            TextButton(onClick = onCancel) {
                Text("إلغاء", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * Severity-aware error surface with optional technical details and retry action.
 */
@Composable
fun DaleelError(
    message: String,
    modifier: Modifier = Modifier,
    details: String? = null,
    onRetry: (() -> Unit)? = null,
    severity: DaleelErrorSeverity = DaleelErrorSeverity.Error
) {
    val scheme = MaterialTheme.colorScheme
    val containerColor: Color
    val contentColor: Color
    val severityIcon: ImageVector
    when (severity) {
        DaleelErrorSeverity.Info -> {
            containerColor = scheme.primaryContainer
            contentColor = scheme.onPrimaryContainer
            severityIcon = Icons.Outlined.Info
        }
        DaleelErrorSeverity.Warning -> {
            containerColor = scheme.secondaryContainer
            contentColor = scheme.onSecondaryContainer
            severityIcon = Icons.Outlined.Warning
        }
        DaleelErrorSeverity.Error -> {
            containerColor = scheme.errorContainer
            contentColor = scheme.onErrorContainer
            severityIcon = Icons.Outlined.ErrorOutline
        }
        DaleelErrorSeverity.Fatal -> {
            containerColor = scheme.errorContainer
            contentColor = scheme.onErrorContainer
            severityIcon = Icons.Outlined.ReportProblem
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor, RoundedCornerShape(DaleelCorners.md))
            .padding(DaleelSpacing.md)
            .testTag("daleel_error"),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = severityIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(DaleelControlSize.standardIcon)
            )
            Text(
                text = message,
                modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = contentColor,
                softWrap = true
            )
        }
        if (!details.isNullOrBlank()) {
            Text(
                text = details,
                style = technicalStyle,
                color = scheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        scheme.surfaceVariant,
                        RoundedCornerShape(DaleelCorners.xs)
                    )
                    .padding(DaleelSpacing.sm)
            )
        }
        if (onRetry != null) {
            DaleelButton(
                text = "إعادة المحاولة",
                onClick = onRetry,
                variant = DaleelButtonVariant.Primary
            )
        }
    }
}

/**
 * Compact metric card with a clear value, label, and optional trend.
 */
@Composable
fun DaleelStatCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    trend: String? = null,
    trendPositive: Boolean = true,
    icon: ImageVector? = null
) {
    val trendColor = if (trendPositive) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.error
    }
    val displayValue = ArabicFormatters.formatMetricCount(value)
    val valueStyle = when {
        displayValue.length <= 6 -> MaterialTheme.typography.headlineSmall
        displayValue.length <= 10 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.labelLarge
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 104.dp)
            .padding(DaleelSpacing.md)
            .testTag("daleel_stat_card"),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = true
            )
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(DaleelControlSize.largeIcon)
                )
            }
        }
        Text(
            text = displayValue,
            modifier = Modifier.fillMaxWidth(),
            style = valueStyle.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            softWrap = true
        )
        if (!trend.isNullOrBlank()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (trendPositive) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward,
                    contentDescription = null,
                    tint = trendColor,
                    modifier = Modifier.size(DaleelSpacing.sm)
                )
                Text(
                    text = trend,
                    style = MaterialTheme.typography.labelSmall,
                    color = trendColor,
                    softWrap = true
                )
            }
        }
    }
}

// Light and dark previews for each of the six data components.

@Preview(name = "DaleelDataRow — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelDataRowLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelDataRow(
            title = "أحمد محمد",
            subtitle = "آخر تحديث: اليوم",
            trailing = { DaleelBadge("موثّق", variant = DaleelBadgeVariant.Success) },
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelDataRow — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelDataRowDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelDataRow(
            title = "رقم غير معروف",
            subtitle = "لا توجد بيانات إضافية",
            expanded = true,
            expandedContent = { Text("تفاصيل السجل", color = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelBadge — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelBadgeLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelBadge("تم الاستيراد", variant = DaleelBadgeVariant.Success, icon = Icons.Outlined.Info, modifier = Modifier.padding(DaleelSpacing.md))
    }
}

@Preview(name = "DaleelBadge — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelBadgeDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelBadge("تحذير", variant = DaleelBadgeVariant.Warning, icon = Icons.Outlined.Warning, modifier = Modifier.padding(DaleelSpacing.md))
    }
}

@Preview(name = "DaleelEmptyState — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelEmptyStateLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelEmptyState(
            title = "لا توجد سجلات",
            message = "ابدأ بإضافة مصدر بيانات إلى الأرشيف.",
            action = {
                DaleelButton("إضافة مصدر", onClick = {}, variant = DaleelButtonVariant.Secondary)
            }
        )
    }
}

@Preview(name = "DaleelEmptyState — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelEmptyStateDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelEmptyState(
            title = "لا توجد نتائج",
            message = "جرّب تغيير عبارة البحث."
        )
    }
}

@Preview(name = "DaleelLoading — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelLoadingLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelLoading(message = "جارٍ فهرسة البيانات", progress = 0.62f)
    }
}

@Preview(name = "DaleelLoading — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelLoadingDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelLoading(message = "جارٍ تحميل البيانات", onCancel = {})
    }
}

@Preview(name = "DaleelError — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelErrorLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelError(
            message = "تعذّر إكمال العملية",
            details = "SQLITE_BUSY: database is locked",
            onRetry = {},
            severity = DaleelErrorSeverity.Error
        )
    }
}

@Preview(name = "DaleelError — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelErrorDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelError(
            message = "تنبيه: مساحة التخزين منخفضة",
            severity = DaleelErrorSeverity.Warning
        )
    }
}

@Preview(name = "DaleelStatCard — Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun DaleelStatCardLightPreview() {
    DaleelTheme(themeMode = ThemeMode.LIGHT) {
        DaleelStatCard(
            label = "إجمالي الأرقام",
            value = "125,480",
            trend = "+8.4%",
            trendPositive = true,
            icon = Icons.Outlined.Inbox,
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}

@Preview(name = "DaleelStatCard — Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DaleelStatCardDarkPreview() {
    DaleelTheme(themeMode = ThemeMode.DARK) {
        DaleelStatCard(
            label = "مصادر البيانات",
            value = "24",
            trend = "-2.1%",
            trendPositive = false,
            icon = Icons.Outlined.Info,
            modifier = Modifier.padding(DaleelSpacing.md)
        )
    }
}
