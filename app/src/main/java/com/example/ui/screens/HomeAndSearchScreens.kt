package com.example.ui.screens
import com.example.ui.components.rememberKeyboardDismissActions

import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Call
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
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.caller.CallerPermissionsStatus
import com.example.data.db.model.DatabaseStats
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenLineType
import com.example.domain.search.ExternalPhoneSearchResult
import com.example.domain.search.GroupedPhoneResult
import com.example.domain.search.SearchResponse
import com.example.domain.search.SearchResultItem
import com.example.data.db.model.InternalDirectorySearchHit
import com.example.ui.components.ArabicFormatters
import com.example.ui.components.DaleelBadge
import com.example.ui.components.DaleelTimestamp
import com.example.ui.components.DaleelDataRow
import com.example.ui.components.DaleelEmptyState
import com.example.ui.components.DaleelLoading
import com.example.ui.components.DaleelBadgeVariant
import com.example.ui.components.DaleelButton
import com.example.ui.components.DaleelButtonVariant
import com.example.ui.components.DaleelCard
import com.example.ui.components.DaleelCardVariant
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.components.DaleelLazyListScrollbar
import com.example.ui.components.DaleelTextField
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.YemenOperatorLogo
import com.example.ui.navigation.AppRoute
import com.example.ui.theme.DaleelCorners
import com.example.ui.theme.DaleelSpacing

@Composable
fun HomeDashboardScreen(
    stats: DatabaseStats,
    callerStatus: CallerPermissionsStatus,
    onNavigate: (AppRoute) -> Unit,
    @Suppress("UNUSED_PARAMETER") onManualLock: () -> Unit = {},
    isOwner: Boolean = false
) {
    var showAllStats by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("home_dashboard_list"),
        contentPadding = PaddingValues(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.md)
    ) {
        // Dashboard identity and search entry are one cohesive hero section.
        item {
            Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.lg)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                    ) {
                        Text(
                            text = "دليل الأرقام",
                            // TODO: Add displayLarge token for 32sp.
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "مركز إدارة الدليل والاتصالات",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DaleelBadge(
                        text = if (isOwner) "مدير" else "مستخدم عادي",
                        variant = if (isOwner) DaleelBadgeVariant.Info else DaleelBadgeVariant.Neutral
                    )
                }

                DaleelCard(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(DaleelCorners.xl)),
                    variant = DaleelCardVariant.Selected
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.md)
                    ) {
                        DaleelTextField(
                            value = "",
                            onValueChange = {},
                            label = "البحث السريع",
                            placeholder = "ابحث بالاسم أو الرقم",
                            readOnly = true,
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        awaitFirstDown(pass = PointerEventPass.Initial)
                                        val upEvent = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                                        if (upEvent != null) {
                                            onNavigate(AppRoute.Search)
                                        }
                                    }
                                },
                            testTag = "home_search_entry"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
                            DaleelButton(
                                text = "بحث بالاسم",
                                onClick = { onNavigate(AppRoute.SearchByName) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("home_search_by_name"),
                                variant = DaleelButtonVariant.Secondary,
                                icon = Icons.Filled.People
                            )
                            DaleelButton(
                                text = "بحث بالرقم",
                                onClick = { onNavigate(AppRoute.SearchByPhone) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("home_search_by_phone"),
                                variant = DaleelButtonVariant.Secondary,
                                icon = Icons.Filled.Phone
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(DaleelCorners.xl)
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    horizontal = DaleelSpacing.sm,
                                    vertical = DaleelSpacing.xs
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                            ) {
                                Icon(
                                    Icons.Filled.CloudOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(DaleelSpacing.sm)
                                )
                                Text(
                                    text = "يعمل دون إنترنت • بياناتك تبقى على جهازك",
                                    modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    softWrap = true
                                )
                            }
                        }
                            }
                        }
                    }
                }

        // Keep the two messaging destinations together in one quiet, compact surface.
        item {
            DaleelCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .testTag("home_sms_association_search")
                            .clickable { onNavigate(AppRoute.SmsAssociationSearch) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                    ) {
                        Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(DaleelSpacing.xl))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
                            Text("البحث في ارتباطات الأرقام", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("الوصول إلى الأرقام المرتبطة برسائل SMS", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (isOwner) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .testTag("home_sms_archive")
                                .clickable { onNavigate(AppRoute.SmsArchives) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
                            Icon(Icons.Filled.Sms, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(DaleelSpacing.xl))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
                                Text("أرشيف الرسائل", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text("استعراض المحادثات المستوردة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Filled.FolderOpen, contentDescription = "فتح الأرشيف", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        if (isOwner) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (callerStatus.hasCallScreeningRole) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f) else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(DaleelCorners.xl)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
                            Icon(Icons.Filled.Phone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(DaleelSpacing.xl))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
                                Text(
                                    if (callerStatus.hasCallScreeningRole) "كاشف المتصل جاهز" else "إعداد كاشف المتصل",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (callerStatus.hasCallScreeningRole) {
                                        "التعرّف على المكالمات مفعّل • النافذة العائمة ${if (callerStatus.hasOverlayPermission) "مفعّلة" else "تحتاج إذناً"}"
                                    } else {
                                        "فعّل دور كشف المكالمات من إعدادات الجهاز."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DaleelBadge(
                                text = if (callerStatus.hasCallScreeningRole) "نشط" else "متوقف",
                                variant = if (callerStatus.hasCallScreeningRole) DaleelBadgeVariant.Success else DaleelBadgeVariant.Warning
                            )
                        }
                        DaleelButton(
                            text = "إعدادات كاشف المتصل",
                            onClick = { onNavigate(AppRoute.SecuritySettings) },
                            variant = DaleelButtonVariant.Secondary,
                            icon = Icons.Filled.Badge,
                            modifier = Modifier.fillMaxWidth().padding(top = DaleelSpacing.sm)
                        )
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier.animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
                DaleelSectionHeader(
                    title = "نظرة عامة على الدليل",
                    subtitle = "إحصاءات الدليل الداخلي والقواعد الخارجية",
                    action = {
                        androidx.compose.material3.TextButton(onClick = { showAllStats = !showAllStats }) {
                            Text(if (showAllStats) "عرض أقل" else "كل الإحصائيات")
                        }
                    }
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                    Box(modifier = Modifier.weight(1f).testTag("home_internal_number_total")) {
                        DashboardStatTile(
                            label = "إجمالي الأرقام",
                            value = stats.totalDistinctNumbers.toString(),
                            icon = Icons.Filled.Phone,
                            modifier = Modifier.fillMaxWidth(),
                            supportingText = "يمني ${stats.yemeniNumbersCount} • دولي ${stats.internationalNumbersCount}"
                        )
                    }
                    Box(modifier = Modifier.weight(1f).testTag("home_sources_count")) {
                        DashboardStatTile(
                            label = "مصادر البيانات",
                            value = (stats.importedFilesCount + stats.importedDatabasesCount + stats.externalSqliteSourcesCount).toString(),
                            icon = Icons.Filled.Dataset,
                            modifier = Modifier.fillMaxWidth(),
                            supportingText = "ملفات وقواعد داخلية وخارجية",
                            onClick = { onNavigate(AppRoute.ManageSources) }
                        )
                    }
                }

                val externalSubtitle = when {
                    stats.externalSqliteSourcesCount == 0 -> "لا توجد قواعد خارجية مرتبطة"
                    else -> buildString {
                        append("${stats.externalSqliteSourcesCount} قاعدة مرتبطة")
                        if (stats.externalSqliteStatisticsPendingCount > 0) append(" • ${stats.externalSqliteStatisticsPendingCount} بانتظار الحساب")
                        if (stats.externalSqliteStatisticsUnavailableCount > 0) append(" • إحصاء ${stats.externalSqliteStatisticsUnavailableCount} غير متاح")
                        if (stats.externalSqliteStatisticsPendingCount > 0 || stats.externalSqliteStatisticsUnavailableCount > 0) {
                            append(" • العداد يشمل المصادر التي اكتملت إحصاءاتها فقط")
                        } else {
                            append(" • الأعداد تشمل التكرارات من القواعد المفعّلة")
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                    Box(
                        modifier = Modifier.weight(1f).testTag("dashboard_external_sqlite_phone_count")
                            .clickable { onNavigate(AppRoute.ManageSources) }
                    ) {
                        DashboardStatTile(
                            label = "أرقام القواعد الخارجية",
                            value = stats.externalSqlitePhoneCellsCount.toString(),
                            icon = Icons.Filled.Dataset,
                            modifier = Modifier.fillMaxWidth(),
                            supportingText = externalSubtitle,
                            onClick = { onNavigate(AppRoute.ManageSources) }
                        )
                    }
                    DashboardStatTile(
                        label = "إجمالي السجلات",
                        value = stats.totalRecords.toString(),
                        icon = Icons.Filled.Storage,
                        modifier = Modifier.weight(1f),
                        supportingText = "كل سجلات الدليل"
                    )
                }

                if (showAllStats) {
                    Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                            DashboardStatTile("الأسماء", stats.totalDistinctNames.toString(), Icons.Filled.People, Modifier.weight(1f))
                            DashboardStatTile(
                                "السجلات المكررة", stats.duplicateRecordsCount.toString(), Icons.Filled.ContentCopy,
                                Modifier.weight(1f),
                                onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(2)) }) else null
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                            DashboardStatTile(
                                "أرقام بأكثر من اسم", stats.numbersWithMultipleNames.toString(), Icons.Filled.Badge,
                                Modifier.weight(1f),
                                onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(3)) }) else null
                            )
                            DashboardStatTile(
                                "أسماء بأكثر من رقم", stats.namesWithMultipleNumbers.toString(), Icons.Filled.Call,
                                Modifier.weight(1f),
                                onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(4)) }) else null
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                            DashboardStatTile("أرقام يمنية", stats.yemeniNumbersCount.toString(), Icons.Filled.Phone, Modifier.weight(1f))
                            DashboardStatTile("أرقام دولية", stats.internationalNumbersCount.toString(), Icons.Filled.Public, Modifier.weight(1f))
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                            DashboardStatTile(
                                "ملفات مستوردة", stats.importedFilesCount.toString(), Icons.Filled.Description,
                                Modifier.weight(1f),
                                onClick = if (isOwner) ({ onNavigate(AppRoute.ManageSources) }) else null
                            )
                            DashboardStatTile(
                                "قواعد بيانات", stats.importedDatabasesCount.toString(), Icons.Filled.Dataset,
                                Modifier.weight(1f),
                                onClick = if (isOwner) ({ onNavigate(AppRoute.ManageSources) }) else null
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                            DashboardStatTile(
                                "أرقام غير صالحة", stats.invalidNumbersCount.toString(), Icons.Filled.ErrorOutline,
                                Modifier.weight(1f),
                                onClick = if (isOwner) ({ onNavigate(AppRoute.InvalidNumbers) }) else null
                            )
                            DashboardStatTile(
                                "حجم التخزين", ArabicFormatters.formatBytes(stats.databaseSizeBytes),
                                Icons.Filled.Storage, Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        stats.lastImportTimestamp?.let { lastImportTimestamp ->
            item {
                DaleelCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)) {
                        DaleelDataRow(title = "آخر عملية استيراد", subtitle = "وقت آخر استيراد مسجل")
                        DaleelTimestamp(
                            utcIso = java.time.Instant.ofEpochMilli(lastImportTimestamp).toString(),
                            showLocal = true,
                            copyable = false
                        )
                    }
                }
            }
        }

        if (isOwner) {
            item {
                DaleelSectionHeader(
                    title = "إدارة الدليل",
                    subtitle = "أدوات استيراد البيانات وتنظيمها"
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    DashboardActionCard("استيراد Excel", "ملفات الجداول", Icons.Filled.TableChart, Modifier.weight(1f)) { onNavigate(AppRoute.ImportSpreadsheet) }
                    DashboardActionCard("استيراد SQLite", "قواعد البيانات", Icons.Filled.Dataset, Modifier.weight(1f)) { onNavigate(AppRoute.ImportDatabase) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    DashboardActionCard("إدارة السجلات", "عرض وتصنيف البيانات", Icons.Filled.Storage, Modifier.weight(1f)) { onNavigate(AppRoute.ManageDatabase(0)) }
                    DashboardActionCard("المصادر", "الملفات المستوردة", Icons.Filled.FolderOpen, Modifier.weight(1f)) { onNavigate(AppRoute.ManageSources) }
                }
            }
        } else {
            item {
                DaleelSectionHeader(
                    title = "إضافة مصدر خارجي",
                    subtitle = "اربط قاعدة SQLite للبحث دون نقل سجلاتها إلى الدليل الداخلي."
                )
            }
            item {
                DashboardActionCard(
                    "ربط قاعدة SQLite",
                    "إضافة قاعدة خارجية للبحث",
                    Icons.Filled.Dataset,
                    Modifier.fillMaxWidth().testTag("home_external_sqlite_link")
                ) { onNavigate(AppRoute.ImportDatabase) }
            }
        }
    }
}

@Composable
private fun DashboardStatTile(
    label: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    onClick: (() -> Unit)? = null
) {
    val displayValue = ArabicFormatters.formatMetricCount(value)
    val valueStyle = when {
        displayValue.length <= 6 -> MaterialTheme.typography.headlineSmall
        displayValue.length <= 10 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.labelLarge
    }

    DaleelCard(
        modifier = modifier,
        variant = DaleelCardVariant.Standard,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 112.dp),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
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
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(DaleelCorners.md)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(DaleelSpacing.xs)
                            .size(DaleelSpacing.lg)
                    )
                }
            }
            Text(
                text = displayValue,
                modifier = Modifier.fillMaxWidth(),
                style = valueStyle,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                softWrap = true
            )
            supportingText?.let {
                Text(
                    text = it,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = true
                )
            }
        }
    }
}

@Composable
private fun HomeShortcutCard(
    title: String,
    description: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.heightIn(min = 94.dp),
        shape = RoundedCornerShape(17.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(11.dp)) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(10.dp).size(21.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DashboardMetricCard(
    title: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    supportingText: String? = null
) {
    Card(
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(8.dp).size(18.dp))
            }
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            supportingText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DashboardActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    DaleelCard(
        modifier = modifier,
        variant = DaleelCardVariant.Standard,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(DaleelCorners.md)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .padding(DaleelSpacing.sm)
                        .size(DaleelSpacing.lg)
                )
            }
            Column(
                modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    softWrap = true
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = true
                )
            }
        }
    }
}

@Composable
private fun TextButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick) { content() }
}

enum class SearchScreenMode { NAME, PHONE }

@Composable
fun SearchModeChooserScreen(
    onNavigate: (AppRoute) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize()
            .testTag("search_mode_chooser")
            .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
        contentPadding = PaddingValues(bottom = DaleelSpacing.md),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.md)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)) {
                Text(
                    text = "اختر طريقة البحث",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "حدد نوع البيانات التي تريد مطابقتها داخل الدليل والمصادر المرتبطة.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            DaleelCard(
                modifier = Modifier.fillMaxWidth().testTag("search_mode_name_card"),
                onClick = { onNavigate(AppRoute.SearchByName) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.md)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(DaleelCorners.lg)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.People,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(DaleelSpacing.md).size(26.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                    ) {
                        Text(
                            text = "البحث بالاسم",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "ابحث بالاسم كاملاً أو بجزء منه، واعرض كل الأرقام والأسماء المطابقة.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item {
            DaleelCard(
                modifier = Modifier.fillMaxWidth().testTag("search_mode_phone_card"),
                onClick = { onNavigate(AppRoute.SearchByPhone) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.md)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(DaleelCorners.lg)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Phone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(DaleelSpacing.md).size(26.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                    ) {
                        Text(
                            text = "البحث بالرقم",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "طابق الرقم بأي تنسيق معروف، مع التعرف على بادئة شركة الاتصالات عند توفرها.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(DaleelCorners.md)
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = DaleelSpacing.md,
                        vertical = DaleelSpacing.sm
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "تُنفّذ عمليات البحث محلياً على قواعد البيانات المتاحة على جهازك.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun SearchScreen(
    query: String,
    response: SearchResponse?,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onInspectPhone: (normalizedPhone: String, nationalDigits: String) -> Unit,
    onNavigateToImport: (() -> Unit)?,
    onNavigate: (AppRoute) -> Unit,
    mode: SearchScreenMode
) {
    var groupedMode by rememberSaveable { mutableStateOf(true) }
    val detectedNetwork = remember(query) {
        if (PhoneNormalizer.looksLikePhoneQuery(query)) {
            YemenOperatorDetector.detectPrefix(query).takeIf { it.lineType != YemenLineType.UNKNOWN }
        } else null
    }
    val resultListState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = resultListState,
        modifier = Modifier.fillMaxSize().testTag("search_screen")
            .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
        contentPadding = PaddingValues(bottom = DaleelSpacing.md),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
    ) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
        DaleelCard(
            modifier = Modifier.fillMaxWidth().testTag("search_header_card"),
            variant = DaleelCardVariant.Selected
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
                Icon(Icons.Filled.Search, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(DaleelSpacing.xl))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                ) {
                    Text(
                        if (mode == SearchScreenMode.NAME) "البحث بالاسم" else "البحث بالرقم",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (mode == SearchScreenMode.NAME) {
                            "اعثر على الاسم كاملاً أو بجزء منه"
                        } else {
                            "طابق الرقم مهما اختلف تنسيقه"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        DaleelCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
                DaleelButton(
                    text = "الاسم",
                    onClick = {
                        if (mode != SearchScreenMode.NAME) {
                            onQueryChange("")
                            onNavigate(AppRoute.SearchByName)
                        }
                    },
                    modifier = Modifier.weight(1f)
                        .semantics { selected = (mode == SearchScreenMode.NAME) }
                        .testTag("search_tab_name"),
                    variant = if (mode == SearchScreenMode.NAME) DaleelButtonVariant.Primary else DaleelButtonVariant.Secondary,
                    icon = Icons.Filled.People
                )
                DaleelButton(
                    text = "الرقم",
                    onClick = {
                        if (mode != SearchScreenMode.PHONE) {
                            onQueryChange("")
                            onNavigate(AppRoute.SearchByPhone)
                        }
                    },
                    modifier = Modifier.weight(1f)
                        .semantics { selected = (mode == SearchScreenMode.PHONE) }
                        .testTag("search_tab_phone"),
                    variant = if (mode == SearchScreenMode.PHONE) DaleelButtonVariant.Primary else DaleelButtonVariant.Secondary,
                    icon = Icons.Filled.Phone
                )
            }
        }

        DaleelCard(modifier = Modifier.fillMaxWidth().testTag("search_input_card")) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
            ) {
                DaleelTextField(
                    value = query,
                    onValueChange = { value ->
                        val allowed = when (mode) {
                            SearchScreenMode.NAME -> value.isBlank() || !PhoneNormalizer.looksLikePhoneQuery(value)
                            SearchScreenMode.PHONE -> value.isBlank() || value.all {
                                it.isDigit() || it in "+()- ./٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹"
                            }
                        }
                        if (allowed) onQueryChange(value)
                    },
                    label = if (mode == SearchScreenMode.NAME) "اكتب الاسم" else "اكتب رقم الهاتف",
                    placeholder = if (mode == SearchScreenMode.NAME) "مثال: محمد علي" else "مثال: 0777 123 456",
                    keyboardType = if (mode == SearchScreenMode.PHONE)
                        androidx.compose.ui.text.input.KeyboardType.Phone
                    else androidx.compose.ui.text.input.KeyboardType.Text,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                    leadingIcon = {
                        if (detectedNetwork != null) {
                            YemenOperatorLogo(operator = detectedNetwork.operator)
                        } else {
                            Icon(Icons.Filled.Search, contentDescription = null)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    testTag = "search_query_input"
                )
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.testTag("search_clear_button")
                    ) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البحث")
                    }
                }
            }
            Text(
                "المسافات والشرطات والأقواس لا تؤثر في البحث.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (detectedNetwork != null) {
            DaleelCard(modifier = Modifier.fillMaxWidth(), variant = DaleelCardVariant.Compact) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                ) {
                    YemenOperatorLogo(detectedNetwork.operator)
                    Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
                        Text(detectedNetwork.operator.arabicName, fontWeight = FontWeight.Bold)
                        Text(
                            when (detectedNetwork.lineType) {
                                YemenLineType.MOBILE -> "محمول • ${operatorEvidenceLabel(detectedNetwork.evidence)}"
                                YemenLineType.FIXED_LANDLINE -> "هاتف ثابت • ${operatorEvidenceLabel(detectedNetwork.evidence)}"
                                YemenLineType.FIXED_WIRELESS_4G -> "ثابت لاسلكي • ${operatorEvidenceLabel(detectedNetwork.evidence)}"
                                YemenLineType.SATELLITE -> "اتصالات فضائية • ${operatorEvidenceLabel(detectedNetwork.evidence)}"
                                YemenLineType.UNKNOWN -> ""
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
        ) {
            DaleelButton(
                text = "تجميع حسب الرقم",
                onClick = { groupedMode = true },
                modifier = Modifier.weight(1f).testTag("search_grouped_chip"),
                variant = if (groupedMode) DaleelButtonVariant.Primary else DaleelButtonVariant.Secondary
            )
            DaleelButton(
                text = "كل السجلات",
                onClick = { groupedMode = false },
                modifier = Modifier.weight(1f).testTag("search_individual_chip"),
                variant = if (!groupedMode) DaleelButtonVariant.Primary else DaleelButtonVariant.Secondary
            )
        }

        if (isSearching) DaleelLoading(modifier = Modifier.fillMaxWidth(), message = "جارٍ البحث…")

            }
        }

        if (response == null) {
            item {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                DaleelEmptyState(
                    title = "بحث محلي ذكي",
                    message = if (mode == SearchScreenMode.NAME) {
                        "اكتب الاسم كاملاً أو جزءاً منه للبحث في الأسماء."
                    } else {
                        "أدخل رقم الهاتف بأي تنسيق؛ ستتم مطابقة صيغ الأرقام المعروفة."
                    },
                    icon = Icons.Filled.Search,
                    action = onNavigateToImport?.let { action ->
                        { DaleelButton(text = "استيراد ملفات للبحث", onClick = action, variant = DaleelButtonVariant.Secondary) }
                    }
                )
                }
            }
        } else {
            val count = (if (groupedMode) response.groupedByPhone.size else response.individualResults.size) +
                response.externalPhoneResults.size + response.externalNameResults.size +
                response.internalDirectoryResults.size
            item {
                Box(modifier = Modifier.fillMaxWidth().testTag("search_results_list")) {
                    DaleelSectionHeader(
                        title = "نتائج البحث",
                        subtitle = "${count} نتيجة • زمن التنفيذ ${response.elapsedMillis} مللي ثانية"
                    )
                }
            }
            if (count == 0) {
                item {
                    DaleelEmptyState(
                        title = "لا توجد نتائج مطابقة",
                        message = "جرّب كتابة جزء أقصر من الاسم أو الرقم، وتأكد من عدم وجود خطأ إملائي.",
                        icon = Icons.Filled.Search
                    )
                }
            } else {
                    var nextResultNumber = 1
                    if (response.internalDirectoryResults.isNotEmpty()) {
                        item { DaleelSectionHeader(title = "نتائج الدليل الداخلي المضغوط") }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += response.internalDirectoryResults.size
                        itemsIndexed(response.internalDirectoryResults, key = { index, hit -> "internal|$index|${hit.phoneKey}|${hit.rawName}" }) { index, hit ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f)) {
                            DaleelDataRow(
                                title = hit.rawName.ifBlank { "بدون اسم" },
                                subtitle = hit.rawPhone.ifBlank { "لا يوجد رقم" },
                                trailing = { DaleelBadge(text = "داخلي", variant = DaleelBadgeVariant.Info) },
                                onClick = {
                                    if (hit.phoneKey.isNotBlank() || hit.nationalDigits.isNotBlank())
                                        onInspectPhone(hit.phoneKey, hit.nationalDigits)
                                }
                            )
                            if (hit.sourceNames.isNotBlank()) Text("المصدر: ${hit.sourceNames}",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (response.externalNameResults.isNotEmpty()) {
                        item { DaleelSectionHeader(title = "نتائج الأسماء من قواعد SQLite الخارجية") }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += response.externalNameResults.size
                        itemsIndexed(response.externalNameResults, key = { index, match -> "name|$index|${match.sourceName}|${match.phone}|${match.name}" }) { index, match ->
                            val normalized = PhoneNormalizer.normalize(match.phone)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f)) {
                            DaleelDataRow(
                                title = match.name.ifBlank { "بدون اسم" },
                                subtitle = match.phone.ifBlank { "لا يوجد رقم" },
                                trailing = { DaleelBadge(text = "خارجي", variant = DaleelBadgeVariant.Neutral) },
                                onClick = { if (match.phone.isNotBlank()) onInspectPhone(normalized.normalizedPhone, normalized.nationalDigits) }
                            )
                            Text("المصدر: ${match.sourceName}", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (response.externalPhoneResults.isNotEmpty()) {
                        item { DaleelSectionHeader(title = "نتائج من قواعد SQLite الخارجية") }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += response.externalPhoneResults.size
                        itemsIndexed(response.externalPhoneResults, key = { index, match -> "phone|$index|${match.sourceName}|${match.phone}|${match.name}" }) { index, match ->
                            val normalized = PhoneNormalizer.normalize(match.phone)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f)) {
                            DaleelDataRow(
                                title = match.name.ifBlank { "بدون اسم" },
                                subtitle = match.phone,
                                trailing = { DaleelBadge(text = "خارجي", variant = DaleelBadgeVariant.Neutral) },
                                onClick = { if (match.phone.isNotBlank()) onInspectPhone(normalized.normalizedPhone, normalized.nationalDigits) }
                            )
                            Text("المصدر: ${match.sourceName} • مرات الظهور: ${match.occurrences}",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (groupedMode) {
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += response.groupedByPhone.size
                        itemsIndexed(response.groupedByPhone, key = { index, group -> "${index}:${group.normalizedPhone}" }) { index, group ->
                            DaleelCard(modifier = Modifier.fillMaxWidth(), onClick = {
                                val nat = group.entries.firstOrNull()?.entry?.nationalDigits.orEmpty()
                                onInspectPhone(group.normalizedPhone, nat)
                            }) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                DaleelDataRow(
                                    title = group.primaryName.ifBlank { "بدون اسم" },
                                    subtitle = group.displayPhone,
                                    trailing = { DaleelBadge(text = "${group.entries.size} سجل", variant = DaleelBadgeVariant.Info) }
                                )
                                if (group.namesByFrequency.size > 1) {
                                    Text("جميع الأسماء المرتبطة (${group.namesByFrequency.size})",
                                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    group.namesByFrequency.forEach { nf ->
                                        DaleelDataRow(
                                            title = nf.rawName.ifBlank { "بدون اسم" },
                                            subtitle = nf.sourcesSummary,
                                            trailing = { DaleelBadge(text = "${nf.occurrenceCount}×", variant = DaleelBadgeVariant.Neutral) }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val resultStartNumber = nextResultNumber
                        itemsIndexed(response.individualResults, key = { index, item -> "${index}:${item.details.entry.id}" }) { index, item ->
                            val e = item.details.entry
                            DaleelCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (e.normalizedPhone.isNotBlank() || e.nationalDigits.isNotBlank())
                                        onInspectPhone(e.normalizedPhone, e.nationalDigits)
                                }
                            ) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                DaleelDataRow(
                                    title = e.rawName.ifBlank { "بدون اسم" },
                                    subtitle = if (e.hasPhone) e.rawPhone else "سجل باسم فقط • لا يوجد رقم هاتف",
                                    trailing = { DaleelBadge(text = item.matchLabel, variant = DaleelBadgeVariant.Info) }
                                )
                                Text("${item.details.sourceFileName} • ${e.sheetOrTableName} • صف ${e.rowNumber}",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
            }
        }
    }
    DaleelLazyListScrollbar(
        listState = resultListState,
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 2.dp)
    )
    }
}

@Composable
private fun InternalDirectorySearchCard(hit: InternalDirectorySearchHit, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                Icon(Icons.Filled.People, null, tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(11.dp).size(22.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(hit.rawName.ifBlank { "بدون اسم" }, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                if (hit.rawPhone.isNotBlank()) {
                    Text(hit.rawPhone, style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    YemenOperatorLogoForNumber(hit.rawPhone)
                }
                if (hit.sourceNames.isNotBlank()) Text("المصدر: ${hit.sourceNames}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun ExternalNameSearchCard(
    match: com.example.domain.search.ExternalNameSearchResult,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        enabled = match.phone.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                Icon(Icons.Filled.People, null, tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(12.dp).size(23.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(match.name.ifBlank { "بدون اسم" }, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                if (match.phone.isNotBlank()) {
                    Text(match.phone, style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    YemenOperatorLogoForNumber(match.phone)
                }
                Text("المصدر: ${match.sourceName}  •  مطابقة بداية الاسم",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ExternalPhoneSearchCard(match: ExternalPhoneSearchResult, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        enabled = match.phone.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
                Icon(Icons.Filled.Phone, null, tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(11.dp).size(22.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(match.name.ifBlank { "بدون اسم" }, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                Text(match.phone, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                YemenOperatorLogoForNumber(match.phone)
                Text("المصدر: ${match.sourceName}  •  مرات الظهور: ${match.occurrences}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun GroupedPhoneCard(group: GroupedPhoneResult, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = MaterialTheme.shapes.extraLarge) {
        Column(modifier = Modifier.fillMaxWidth().padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("الاسم الأبرز", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(group.primaryName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                    Text("${group.entries.size} سجل", modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontWeight = FontWeight.Bold)
                }
            }
            Surface(modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f),
                shape = MaterialTheme.shapes.large) {
                Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(group.displayPhone, style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Text(ArabicNormalizer.formatCountryNameArabic(group.countryCode),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    YemenOperatorLogoForNumber(group.displayPhone)
                    Icon(Icons.Filled.Phone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                }
            }
            if (group.namesByFrequency.size > 1) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("الأسماء المرتبطة", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("${group.namesByFrequency.size} اسم", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    group.namesByFrequency.forEachIndexed { index, nf ->
                        Surface(modifier = Modifier.fillMaxWidth(),
                            color = if (index == 0) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f),
                            shape = MaterialTheme.shapes.large) {
                            Row(modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                                    Text("${index + 1}", modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(nf.rawName.ifBlank { "بدون اسم" }, style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold)
                                    if (nf.sourcesSummary.isNotBlank()) Text(nf.sourcesSummary,
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
                                    Text("${nf.occurrenceCount}×", modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            } else {
                val first = group.entries.firstOrNull()
                if (first != null) Text("المصدر: ${first.sourceFileName} • ${first.entry.sheetOrTableName} • الصف ${first.entry.rowNumber}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("اضغط لعرض تفاصيل الرقم والسجلات المرتبطة",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun IndividualSearchCard(item: SearchResultItem, onClick: () -> Unit) {
    val d = item.details
    val e = d.entry
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        shape = MaterialTheme.shapes.extraLarge) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                Icon(if (e.hasPhone) Icons.Filled.Phone else Icons.Filled.People, null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(11.dp).size(22.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(e.rawName.ifBlank { "بدون اسم" }, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
                        Text(item.matchLabel, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
                if (e.hasPhone) {
                    Text(if (e.isValidPhone) PhoneNormalizer.cleanForDisplay(e.rawPhone).ifBlank { e.normalizedPhone }
                        else "${PhoneNormalizer.cleanForDisplay(e.rawPhone)} — غير صالح",
                        style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                        color = if (e.isValidPhone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    YemenOperatorLogoForNumber(e.rawPhone.ifBlank { e.normalizedPhone })
                } else Text("سجل باسم فقط • لا يوجد رقم هاتف", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary)
                Text("${d.sourceFileName}  •  ${e.sheetOrTableName}  •  صف ${e.rowNumber}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.categoryName?.let { Text("التصنيف: $it", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary) }
            }
        }
    }
}

@Composable
internal fun YemenOperatorLogoForNumber(rawNumber: String) {
    val identity = remember(rawNumber) {
        YemenOperatorDetector.detect(rawNumber)
            .takeIf { it.lineType != YemenLineType.UNKNOWN }
    } ?: return

    Row(
        modifier = Modifier.testTag("operator_logo_for_number"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        YemenOperatorLogo(identity.operator)
        Text(
            text = "${identity.operator.arabicName} • ${when (identity.lineType) {
                YemenLineType.MOBILE -> "محمول"
                YemenLineType.FIXED_LANDLINE -> "هاتف ثابت"
                YemenLineType.FIXED_WIRELESS_4G -> "ثابت لاسلكي"
                YemenLineType.SATELLITE -> "اتصالات فضائية"
                YemenLineType.UNKNOWN -> ""
            }} • حسب البادئة",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun operatorEvidenceLabel(evidence: com.example.domain.normalization.YemenPrefixEvidence): String =
    when (evidence) {
        com.example.domain.normalization.YemenPrefixEvidence.ITU_NNP_2026 -> "حسب البادئة • خطة ITU 2026"
        com.example.domain.normalization.YemenPrefixEvidence.ITU_E164_SHARED_CODE -> "رمز دولي مشترك • سجل ITU E.164"
        com.example.domain.normalization.YemenPrefixEvidence.OPERATOR_ANNOUNCEMENT -> "حسب البادئة • إعلان الشركة"
        com.example.domain.normalization.YemenPrefixEvidence.LOCAL_REPORT -> "حسب البادئة • معلومة محلية أولية"
        com.example.domain.normalization.YemenPrefixEvidence.UNKNOWN -> "حسب البادئة • غير موثق رسمياً"
    }
