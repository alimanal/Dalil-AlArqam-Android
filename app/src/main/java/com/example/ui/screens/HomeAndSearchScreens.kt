package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dataset
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.caller.CallerPermissionsStatus
import com.example.data.db.model.DatabaseStats
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.search.GroupedPhoneResult
import com.example.domain.search.SearchResponse
import com.example.domain.search.SearchResultItem
import com.example.ui.components.ArabicFormatters
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatMetricCard
import com.example.ui.navigation.AppRoute

@Composable
fun HomeDashboardScreen(
    stats: DatabaseStats,
    callerStatus: CallerPermissionsStatus,
    onNavigate: (AppRoute) -> Unit,
    onManualLock: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary
                            )
                        ),
                        shape = MaterialTheme.shapes.large
                    )
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "دليل الأرقام المحلي",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Text(
                                text = "قاعدة بيانات مشفرة بالكامل دون إنترنت",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f)
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.16f),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Filled.CloudOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "محلي 100%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { onNavigate(AppRoute.Search) },
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondary,
                                contentColor = MaterialTheme.colorScheme.onSecondary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_search_btn")
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("بحث سريع")
                        }
                        OutlinedButton(
                            onClick = onManualLock,
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("home_manual_lock_btn")
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("قفل يدوي")
                        }
                    }
                }
            }
        }

        // Caller ID Readiness Banner
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (callerStatus.hasCallScreeningRole) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (callerStatus.hasCallScreeningRole) {
                                "كشف هوية المتصل مفعّل (CallScreeningService)"
                            } else {
                                "تفعيل كشف هوية المتصل أثناء المكالمات"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (callerStatus.hasCallScreeningRole) {
                                "النافذة العائمة: ${if (callerStatus.hasOverlayPermission) "مفعلة" else "غير مفعلة"} • الإشعارات: ${if (callerStatus.hasNotificationPermission) "مفعلة" else "غير مفعلة"}"
                            } else {
                                "امنح التطبيق دور فحص المكالمات الرسمي دون استبدال تطبيق الهاتف الأصلي."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    TextButton(onClick = { onNavigate(AppRoute.SecuritySettings) }) {
                        Text("الإعداد")
                    }
                }
            }
        }

        item {
            Text(
                text = "لوحة الإحصائيات الفعلية",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }

        // Complete 13-metric real database statistics grid
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatMetricCard(
                        title = "إجمالي السجلات",
                        value = stats.totalRecords.toString(),
                        icon = Icons.Filled.Storage,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.ManageDatabase(0)) }
                    )
                    StatMetricCard(
                        title = "إجمالي الأسماء",
                        value = stats.totalDistinctNames.toString(),
                        icon = Icons.Filled.People,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatMetricCard(
                        title = "إجمالي الأرقام الفريدة",
                        value = stats.totalDistinctNumbers.toString(),
                        icon = Icons.Filled.Phone,
                        modifier = Modifier.weight(1f)
                    )
                    StatMetricCard(
                        title = "أرقام بأكثر من اسم",
                        value = stats.numbersWithMultipleNames.toString(),
                        icon = Icons.Filled.Badge,
                        accentColor = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.ManageDatabase(3)) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatMetricCard(
                        title = "أسماء بأكثر من رقم",
                        value = stats.namesWithMultipleNumbers.toString(),
                        icon = Icons.Filled.Call,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.ManageDatabase(4)) }
                    )
                    StatMetricCard(
                        title = "الأرقام اليمنية",
                        value = stats.yemeniNumbersCount.toString(),
                        icon = Icons.Filled.Phone,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatMetricCard(
                        title = "الأرقام الدولية",
                        value = stats.internationalNumbersCount.toString(),
                        icon = Icons.Filled.Public,
                        modifier = Modifier.weight(1f)
                    )
                    StatMetricCard(
                        title = "السجلات المكررة",
                        value = stats.duplicateRecordsCount.toString(),
                        icon = Icons.Filled.ContentCopy,
                        accentColor = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.ManageDatabase(2)) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatMetricCard(
                        title = "الملفات المستوردة",
                        value = stats.importedFilesCount.toString(),
                        icon = Icons.Filled.Description,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.ManageSources) }
                    )
                    StatMetricCard(
                        title = "قواعد البيانات المستوردة",
                        value = stats.importedDatabasesCount.toString(),
                        icon = Icons.Filled.Dataset,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.ManageSources) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatMetricCard(
                        title = "الأرقام غير الصالحة",
                        value = stats.invalidNumbersCount.toString(),
                        icon = Icons.Filled.ErrorOutline,
                        accentColor = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(AppRoute.InvalidNumbers) }
                    )
                    StatMetricCard(
                        title = "مساحة قاعدة البيانات",
                        value = ArabicFormatters.formatBytes(stats.databaseSizeBytes),
                        icon = Icons.Filled.Storage,
                        modifier = Modifier.weight(1f)
                    )
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text("تاريخ آخر عملية استيراد", style = MaterialTheme.typography.labelMedium)
                            Text(
                                text = ArabicFormatters.formatTimestamp(stats.lastImportTimestamp),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "أقسام التطبيق",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }

        // Quick directory shortcuts to all 12 sections
        val shortcuts: List<Triple<String, ImageVector, AppRoute>> = listOf(
            Triple("استيراد Excel / CSV / VCF", Icons.Filled.TableChart, AppRoute.ImportSpreadsheet),
            Triple("استيراد قواعد بيانات DB", Icons.Filled.Dataset, AppRoute.ImportDatabase),
            Triple("إدارة قاعدة البيانات", Icons.Filled.Storage, AppRoute.ManageDatabase(0)),
            Triple("إدارة الملفات المستوردة", Icons.Filled.FolderOpen, AppRoute.ManageSources),
            Triple("قائمة الأرقام غير الصالحة", Icons.Filled.ErrorOutline, AppRoute.InvalidNumbers),
            Triple("قائمة الاستثناءات", Icons.Filled.Block, AppRoute.Exceptions),
            Triple("إدارة التصنيفات", Icons.Filled.Category, AppRoute.Categories),
            Triple("النسخ الاحتياطي والاستعادة", Icons.Filled.Restore, AppRoute.BackupRestore),
            Triple("إعدادات الأمان والمالك", Icons.Filled.Security, AppRoute.SecuritySettings),
            Triple("معلومات التطبيق والقيود", Icons.Filled.Info, AppRoute.AppInfo)
        )

        items(shortcuts.chunked(2)) { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                pair.forEach { (label, icon, route) ->
                    Card(
                        onClick = { onNavigate(route) },
                        modifier = Modifier.weight(1f),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TextButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick) { content() }
}

@Composable
fun SearchScreen(
    query: String,
    response: SearchResponse?,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onInspectPhone: (normalizedPhone: String, nationalDigits: String) -> Unit,
    onNavigateToImport: () -> Unit
) {
    var groupedMode by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("ابحث بالاسم (كامل/جزئي/تقريبي) أو الرقم") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البحث")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("search_query_input")
        )

        if (isSearching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = groupedMode,
                onClick = { groupedMode = true },
                label = { Text("عرض مجمّع حسب الرقم") },
                modifier = Modifier.testTag("search_grouped_chip")
            )
            FilterChip(
                selected = !groupedMode,
                onClick = { groupedMode = false },
                label = { Text("جميع النسخ المستقلة") },
                modifier = Modifier.testTag("search_individual_chip")
            )
        }

        if (response == null) {
            EmptyStateCard(
                icon = Icons.Filled.Search,
                title = "محرك البحث المحلي الذكي",
                subtitle = "يدعم البحث برقم الهاتف كاملاً أو جزئياً، وتطبيع اللغة العربية (أ/إ/آ، ؤ/ئ، التشكيل، عبدالرحمن/عبد الرحمن) والبحث التقريبي، مع إظهار كافة الأسماء المرتبطة بالرقم.",
                actionLabel = "استيراد ملفات للبحث",
                onAction = onNavigateToImport
            )
        } else {
            val count = if (groupedMode) response.groupedByPhone.size else response.individualResults.size
            Text(
                text = "النتائج: $count • الزمن: ${response.elapsedMillis} مللي ثانية",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (count == 0) {
                EmptyStateCard(
                    icon = Icons.Filled.Search,
                    title = "لا توجد نتائج مطابقة",
                    subtitle = "جرّب البحث بجزء من الرقم أو بجزء من الاسم."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (groupedMode) {
                        items(response.groupedByPhone, key = { it.normalizedPhone }) { group ->
                            GroupedPhoneCard(
                                group = group,
                                onClick = {
                                    val nat = group.entries.firstOrNull()?.entry?.nationalDigits.orEmpty()
                                    onInspectPhone(group.normalizedPhone, nat)
                                }
                            )
                        }
                    } else {
                        items(response.individualResults, key = { it.details.entry.id }) { item ->
                            IndividualSearchCard(
                                item = item,
                                onClick = {
                                    val e = item.details.entry
                                    if (e.normalizedPhone.isNotBlank() || e.nationalDigits.isNotBlank()) {
                                        onInspectPhone(e.normalizedPhone, e.nationalDigits)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupedPhoneCard(
    group: GroupedPhoneResult,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = group.primaryName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                AssistChip(
                    onClick = onClick,
                    label = { Text("${group.entries.size} نسخة") }
                )
            }

            Text(
                text = "${group.normalizedPhone} (${ArabicNormalizer.formatCountryNameArabic(group.countryCode)})",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )

            if (group.namesByFrequency.size > 1) {
                Text(
                    text = "جميع الأسماء المرتبطة (${group.namesByFrequency.size}):",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                group.namesByFrequency.take(5).forEach { nf ->
                    Text(
                        text = "• ${nf.rawName} (${nf.occurrenceCount}×) — ${nf.sourcesSummary}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (group.namesByFrequency.size > 5) {
                    Text(
                        text = "اضغط لعرض +${group.namesByFrequency.size - 5} أسماء أخرى...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            } else {
                val first = group.entries.first()
                Text(
                    text = "المصدر: ${first.sourceFileName} • ${first.entry.sheetOrTableName} • صف ${first.entry.rowNumber}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun IndividualSearchCard(
    item: SearchResultItem,
    onClick: () -> Unit
) {
    val d = item.details
    val e = d.entry
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = e.rawName.ifBlank { "بدون اسم" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.extraSmall
                ) {
                    Text(
                        text = item.matchLabel,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }

            if (e.hasPhone) {
                Text(
                    text = if (e.isValidPhone) "${e.rawPhone}  (${e.normalizedPhone})" else "${e.rawPhone} — غير صالح",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (e.isValidPhone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    text = "سجل باسم فقط (بدون رقم)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Text(
                text = "المصدر: ${d.sourceFileName} | ${e.sheetOrTableName} | صف ${e.rowNumber} | عمود: ${e.sourceColumnName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            d.categoryName?.let {
                Text(
                    text = "التصنيف: $it",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}
