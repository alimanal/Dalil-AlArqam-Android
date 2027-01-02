package com.example.ui.screens
import com.example.ui.components.rememberKeyboardDismissActions

import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.chrisbanes.haze.HazeState
import com.example.caller.CallerPermissionsStatus
import com.example.data.db.model.DatabaseStats
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenLineType
import com.example.domain.normalization.YemenOperator
import com.example.domain.search.ExternalPhoneSearchResult
import com.example.domain.search.ExternalRelationalSearchResult
import com.example.domain.search.GroupedPhoneResult
import com.example.domain.search.SearchResponse
import com.example.domain.search.SearchResultItem
import com.example.domain.importer.ExternalSqliteStructuredFieldParser
import com.example.data.db.model.InternalDirectorySearchHit
import com.example.ui.components.ArabicFormatters
import com.example.ui.components.DaleelBadge
import com.example.ui.components.DaleelTimestamp
import com.example.ui.components.DaleelDataRow
import com.example.ui.components.DaleelEmptyState
import com.example.ui.components.ShimmerSearchCard
import com.example.ui.components.daleelCardBorder
import com.example.ui.components.DaleelBadgeVariant
import com.example.ui.components.DaleelButton
import com.example.ui.components.DaleelButtonVariant
import com.example.ui.components.DaleelCard
import com.example.ui.components.DaleelCardVariant
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.components.GlassmorphicCard
import com.example.ui.components.DaleelLazyGridScrollbar
import com.example.ui.components.DaleelTextField
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.YemenOperatorLogo
import com.example.ui.navigation.AppRoute
import com.example.ui.theme.DaleelCorners
import com.example.ui.theme.DaleelShapes
import com.example.ui.theme.DaleelSpacing

@Composable
fun HomeDashboardScreen(
    stats: DatabaseStats,
    callerStatus: CallerPermissionsStatus,
    onNavigate: (AppRoute) -> Unit,
    @Suppress("UNUSED_PARAMETER") onManualLock: () -> Unit = {},
    isOwner: Boolean = false,
    onQuickSearch: (String) -> Unit = { onNavigate(AppRoute.Search) },
    onCarrierFilterSelected: (SearchCarrierFilter) -> Unit = { onNavigate(AppRoute.SearchByPhone) }
) {
    var dashboardQuery by rememberSaveable { mutableStateOf("") }
    var showAllStats by remember { mutableStateOf(false) }
    var showHomeCarrierFilters by rememberSaveable { mutableStateOf(false) }
    val dashboardHazeState = remember { HazeState() }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 280.dp),
        modifier = Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surfaceContainerLowest, MaterialTheme.colorScheme.background)))
            .testTag("home_dashboard_list"),
        contentPadding = PaddingValues(start = DaleelSpacing.md, top = DaleelSpacing.md, end = DaleelSpacing.md, bottom = 104.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "home_dashboard_scroll_header", span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .padding(vertical = DaleelSpacing.sm)
                    .testTag("home_dashboard_scroll_header"),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "بحث سريع",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    DaleelBadge(
                        text = if (isOwner) "مدير" else "مستخدم عادي",
                        variant = if (isOwner) DaleelBadgeVariant.Info else DaleelBadgeVariant.Neutral
                    )
                }
                DaleelCard(
                    modifier = Modifier.fillMaxWidth().testTag("home_dashboard_search_panel")
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
                        ) {
                            DaleelTextField(
                                value = dashboardQuery,
                                onValueChange = { dashboardQuery = it },
                                label = "البحث السريع",
                                placeholder = "اسم أو رقم",
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                modifier = Modifier.fillMaxWidth(),
                                imeAction = ImeAction.Search,
                                testTag = "home_search_entry"
                            )
                            DaleelButton(
                                text = "بحث",
                                onClick = { onQuickSearch(dashboardQuery.trim()) },
                                modifier = Modifier.align(Alignment.End).testTag("home_search_submit"),
                                icon = Icons.Filled.Search
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
                            DaleelButton(
                                text = "بحث بالاسم",
                                onClick = { onNavigate(AppRoute.SearchByName) },
                                modifier = Modifier.weight(1f).testTag("home_search_by_name"),
                                variant = DaleelButtonVariant.Secondary,
                                icon = Icons.Filled.People
                            )
                            DaleelButton(
                                text = "بحث بالرقم",
                                onClick = { onNavigate(AppRoute.SearchByPhone) },
                                modifier = Modifier.weight(1f).testTag("home_search_by_phone"),
                                variant = DaleelButtonVariant.Secondary,
                                icon = Icons.Filled.Phone
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            androidx.compose.material3.TextButton(
                                onClick = { showHomeCarrierFilters = !showHomeCarrierFilters },
                                modifier = Modifier.testTag("home_carrier_filters_toggle")
                            ) {
                                Text(if (showHomeCarrierFilters) "إخفاء شركات الاتصالات" else "شركات الاتصالات")
                            }
                        }
                        if (showHomeCarrierFilters) {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth().testTag("home_carrier_filters"),
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs),
                                contentPadding = PaddingValues(vertical = DaleelSpacing.xxs)
                            ) {
                                lazyListItems(SearchCarrierFilter.entries, key = { it.name }) { filter ->
                                    FilterChip(
                                        selected = false,
                                        onClick = { onCarrierFilterSelected(filter) },
                                        label = { SearchCarrierFilterLabel(filter) },
                                        modifier = Modifier.testTag("home_carrier_filter_" + filter.testTag)
                                    )
                                }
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

        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(modifier = Modifier.animateContentSize()) {
                DaleelSectionHeader(
                    title = "نظرة عامة على الدليل",
                    subtitle = "إحصاءات الدليل الداخلي والقواعد الخارجية",
                    action = {
                        androidx.compose.material3.TextButton(
                            onClick = { showAllStats = !showAllStats },
                            modifier = Modifier.testTag("home_dashboard_toggle_stats")
                        ) {
                            Text(if (showAllStats) "عرض أقل" else "كل الإحصائيات")
                        }
                    }
                )
            }
        }
        item {
            DashboardStatTile("إجمالي الأرقام", stats.totalDistinctNumbers.toString(), Icons.Filled.Phone,
                Modifier.fillMaxWidth().testTag("home_internal_number_total"),
                supportingText = "يمني ${stats.yemeniNumbersCount} • دولي ${stats.internationalNumbersCount}", hazeState = dashboardHazeState)
        }
        item {
            DashboardStatTile("مصادر البيانات",
                (stats.importedFilesCount + stats.importedDatabasesCount + stats.externalSqliteSourcesCount).toString(),
                Icons.Filled.Dataset, Modifier.fillMaxWidth().testTag("home_sources_count"),
                supportingText = "ملفات وقواعد داخلية وخارجية",
                onClick = { onNavigate(AppRoute.ManageSources) }, hazeState = dashboardHazeState)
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
        item {
            DashboardStatTile("أرقام القواعد الخارجية", stats.externalSqlitePhoneCellsCount.toString(),
                Icons.Filled.Dataset, Modifier.fillMaxWidth().testTag("dashboard_external_sqlite_phone_count"),
                supportingText = externalSubtitle, onClick = { onNavigate(AppRoute.ManageSources) }, hazeState = dashboardHazeState)
        }
        item {
            DashboardStatTile("إجمالي السجلات", stats.totalRecords.toString(), Icons.Filled.Storage,
                Modifier.fillMaxWidth(), supportingText = "كل سجلات الدليل", hazeState = dashboardHazeState)
        }
        if (showAllStats) {
            item { DashboardStatTile("الأسماء", stats.totalDistinctNames.toString(), Icons.Filled.People, Modifier.fillMaxWidth(), hazeState = dashboardHazeState) }
            item { DashboardStatTile("السجلات المكررة", stats.duplicateRecordsCount.toString(), Icons.Filled.ContentCopy,
                Modifier.fillMaxWidth(), onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(2)) }) else null, hazeState = dashboardHazeState) }
            item { DashboardStatTile("أرقام بأكثر من اسم", stats.numbersWithMultipleNames.toString(), Icons.Filled.Badge,
                Modifier.fillMaxWidth(), onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(3)) }) else null, hazeState = dashboardHazeState) }
            item { DashboardStatTile("أسماء بأكثر من رقم", stats.namesWithMultipleNumbers.toString(), Icons.Filled.Call,
                Modifier.fillMaxWidth(), onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(4)) }) else null, hazeState = dashboardHazeState) }
            item { DashboardStatTile("أرقام يمنية", stats.yemeniNumbersCount.toString(), Icons.Filled.Phone, Modifier.fillMaxWidth(), hazeState = dashboardHazeState) }
            item { DashboardStatTile("أرقام دولية", stats.internationalNumbersCount.toString(), Icons.Filled.Public, Modifier.fillMaxWidth(), hazeState = dashboardHazeState) }
            item { DashboardStatTile("ملفات مستوردة", stats.importedFilesCount.toString(), Icons.Filled.Description,
                Modifier.fillMaxWidth(), onClick = if (isOwner) ({ onNavigate(AppRoute.ManageSources) }) else null, hazeState = dashboardHazeState) }
            item { DashboardStatTile("قواعد بيانات", stats.importedDatabasesCount.toString(), Icons.Filled.Dataset,
                Modifier.fillMaxWidth(), onClick = if (isOwner) ({ onNavigate(AppRoute.ManageSources) }) else null, hazeState = dashboardHazeState) }
            item { DashboardStatTile("أرقام غير صالحة", stats.invalidNumbersCount.toString(), Icons.Filled.ErrorOutline,
                Modifier.fillMaxWidth(), onClick = if (isOwner) ({ onNavigate(AppRoute.InvalidNumbers) }) else null, hazeState = dashboardHazeState) }
            item { DashboardStatTile("حجم التخزين", ArabicFormatters.formatBytes(stats.databaseSizeBytes),
                Icons.Filled.Storage, Modifier.fillMaxWidth(), hazeState = dashboardHazeState) }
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
            item(span = { GridItemSpan(maxLineSpan) }) {
                DaleelSectionHeader(
                    title = "إدارة الدليل",
                    subtitle = "أدوات استيراد البيانات وتنظيمها"
                )
            }
            item { DashboardActionCard("استيراد Excel", "ملفات الجداول", Icons.Filled.TableChart, Modifier.fillMaxWidth()) { onNavigate(AppRoute.ImportSpreadsheet) } }
            item { DashboardActionCard("استيراد SQLite", "قواعد البيانات", Icons.Filled.Dataset, Modifier.fillMaxWidth()) { onNavigate(AppRoute.ImportDatabase) } }
            item { DashboardActionCard("إدارة السجلات", "عرض وتصنيف البيانات", Icons.Filled.Storage, Modifier.fillMaxWidth()) { onNavigate(AppRoute.ManageDatabase(0)) } }
            item { DashboardActionCard("المصادر", "الملفات المستوردة", Icons.Filled.FolderOpen, Modifier.fillMaxWidth()) { onNavigate(AppRoute.ManageSources) } }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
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
    onClick: (() -> Unit)? = null,
    hazeState: HazeState? = null
) {
    val displayValue = ArabicFormatters.formatMetricCount(value)
    val valueStyle = when {
        displayValue.length <= 6 -> MaterialTheme.typography.headlineSmall
        displayValue.length <= 10 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.labelLarge
    }

    GlassmorphicCard(
        modifier = modifier
            .animateContentSize()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        hazeState = hazeState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 112.dp)
                .testTag("dashboard_glass_stat_${label}"),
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
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    shape = androidx.compose.foundation.shape.CircleShape
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(DaleelSpacing.sm)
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
    GlassmorphicCard(
        modifier = modifier.heightIn(min = 94.dp).clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = modifier,
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.md),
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

enum class SearchCarrierFilter(val label: String, val testTag: String) {
    ALL("الكل", "all"),
    YEMEN_MOBILE("يمن موبايل", "yemen_mobile"),
    SABAFON("سبأفون", "sabafon"),
    YOU("YOU", "you"),
    Y_TELECOM("واي", "y_telecom"),
    LANDLINE("أرضي", "landline")
}

private fun SearchCarrierFilter.operatorLogo(): YemenOperator? = when (this) {
    SearchCarrierFilter.YEMEN_MOBILE -> YemenOperator.YEMEN_MOBILE
    SearchCarrierFilter.SABAFON -> YemenOperator.SABAFON
    SearchCarrierFilter.YOU -> YemenOperator.YOU
    SearchCarrierFilter.Y_TELECOM -> YemenOperator.Y_TELECOM
    SearchCarrierFilter.ALL, SearchCarrierFilter.LANDLINE -> null
}

@Composable
private fun SearchCarrierFilterLabel(filter: SearchCarrierFilter) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        filter.operatorLogo()?.let { operator ->
            YemenOperatorLogo(operator, modifier = Modifier.size(width = 30.dp, height = 22.dp))
        }
        Text(filter.label)
    }
}

private data class SearchQuickAction(
    val name: String,
    val phone: String,
    val source: String
)

private fun matchesCarrierFilter(rawPhone: String, filter: SearchCarrierFilter): Boolean {
    if (filter == SearchCarrierFilter.ALL) return true
    val identity = YemenOperatorDetector.detect(rawPhone)
    return when (filter) {
        SearchCarrierFilter.ALL -> true
        SearchCarrierFilter.YEMEN_MOBILE -> identity.operator == com.example.domain.normalization.YemenOperator.YEMEN_MOBILE
        SearchCarrierFilter.SABAFON -> identity.operator == com.example.domain.normalization.YemenOperator.SABAFON
        SearchCarrierFilter.YOU -> identity.operator == com.example.domain.normalization.YemenOperator.YOU
        SearchCarrierFilter.Y_TELECOM -> identity.operator == com.example.domain.normalization.YemenOperator.Y_TELECOM
        SearchCarrierFilter.LANDLINE -> identity.lineType == YemenLineType.FIXED_LANDLINE
    }
}

@Composable
private fun SearchResultMoreButton(
    name: String,
    phone: String,
    source: String,
    onClick: (SearchQuickAction) -> Unit
) {
    if (phone.isNotBlank()) {
        androidx.compose.material3.IconButton(
            onClick = { onClick(SearchQuickAction(name.ifBlank { "بدون اسم" }, phone, source)) },
            modifier = Modifier.testTag("search_result_more")
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = "خيارات النتيجة")
        }
    }
}

enum class SearchScreenMode { NAME, PHONE }

@Composable
fun SearchModeChooserScreen(
    onNavigate: (AppRoute) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 280.dp),
        modifier = Modifier.fillMaxSize()
            .testTag("search_mode_chooser")
            .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
        contentPadding = PaddingValues(bottom = 104.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    query: String,
    response: SearchResponse?,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onInspectPhone: (normalizedPhone: String, nationalDigits: String) -> Unit,
    onNavigateToImport: (() -> Unit)?,
    onNavigate: (AppRoute) -> Unit,
    mode: SearchScreenMode,
    initialCarrierFilter: SearchCarrierFilter = SearchCarrierFilter.ALL,
    onReversePhoneLookup: (String) -> Unit = {},
    smsPhoneLink: SmsArchiveAssociation? = null,
    onOpenSmsPhoneLink: (SmsArchiveAssociation, String) -> Unit = { _, _ -> },
    onOpenExternalRecord: (Long, String, Long) -> Unit = { _, _, _ -> }
) {
    var groupedMode by rememberSaveable { mutableStateOf(true) }
    var showSearchOptions by rememberSaveable { mutableStateOf(false) }
    var selectedCarrierFilter by rememberSaveable { mutableStateOf(initialCarrierFilter) }
    LaunchedEffect(initialCarrierFilter) { selectedCarrierFilter = initialCarrierFilter }
    var quickActionTarget by remember { mutableStateOf<SearchQuickAction?>(null) }
    var selectedExternalDetails by remember { mutableStateOf<ExternalRelationalSearchResult?>(null) }
    val context = LocalContext.current
    val detectedNetwork = remember(query) {
        if (PhoneNormalizer.looksLikePhoneQuery(query)) {
            YemenOperatorDetector.detectPrefix(query).takeIf { it.lineType != YemenLineType.UNKNOWN }
        } else null
    }
    val resultGridState = rememberLazyGridState()
    val filteredInternalResults = response?.internalDirectoryResults.orEmpty()
        .filter { matchesCarrierFilter(it.rawPhone, selectedCarrierFilter) }
    val filteredExternalRelationalResults = response?.externalRelationalResults.orEmpty()
        .filter { match ->
            if (selectedCarrierFilter == SearchCarrierFilter.ALL) {
                true
            } else {
                val records = listOf(match.details.record) + match.details.related.flatMap { it.records }
                records.any { record ->
                    record.fields.any { (column, value) ->
                        column in setOf("number", "phones", "sim_numbers", "search_field") &&
                            !value.isNullOrBlank() &&
                            matchesCarrierFilter(value, selectedCarrierFilter)
                    }
                }
            }
        }
    val filteredExternalNameResults = response?.externalNameResults.orEmpty()
        .filter { matchesCarrierFilter(it.phone, selectedCarrierFilter) }
    val filteredExternalPhoneResults = response?.externalPhoneResults.orEmpty()
        .filter { matchesCarrierFilter(it.phone, selectedCarrierFilter) }
    val filteredGroupedResults = response?.groupedByPhone.orEmpty()
        .filter { matchesCarrierFilter(it.displayPhone, selectedCarrierFilter) }
    val filteredIndividualResults = response?.individualResults.orEmpty()
        .filter { matchesCarrierFilter(it.details.entry.rawPhone, selectedCarrierFilter) }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(
                    MaterialTheme.colorScheme.surfaceContainerLowest,
                    MaterialTheme.colorScheme.background
                )
            )
        )
    ) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 280.dp),
        state = resultGridState,
        modifier = Modifier.fillMaxSize()
            .testTag("search_screen")
            .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
        contentPadding = PaddingValues(bottom = 104.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "search_scroll_header", span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .padding(vertical = DaleelSpacing.xs)
                    .testTag("search_scroll_header"),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("search_header_card"),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
            ) {
                FilterChip(
                    selected = mode == SearchScreenMode.NAME,
                    onClick = {
                        if (mode != SearchScreenMode.NAME) {
                            onQueryChange("")
                            onNavigate(AppRoute.SearchByName)
                        }
                    },
                    label = { Text("بحث بالاسم") },
                    modifier = Modifier.weight(1f)
                        .semantics { selected = (mode == SearchScreenMode.NAME) }
                        .testTag("search_tab_name")
                )
                FilterChip(
                    selected = mode == SearchScreenMode.PHONE,
                    onClick = {
                        if (mode != SearchScreenMode.PHONE) {
                            onQueryChange("")
                            onNavigate(AppRoute.SearchByPhone)
                        }
                    },
                    label = { Text("بحث بالرقم") },
                    modifier = Modifier.weight(1f)
                        .semantics { selected = (mode == SearchScreenMode.PHONE) }
                        .testTag("search_tab_phone")
                )
            }
        }

        androidx.compose.material3.Surface(
            modifier = Modifier.fillMaxWidth().testTag("search_input_card"),
            shape = RoundedCornerShape(DaleelCorners.lg),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(
                1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.58f)
            ),
            shadowElevation = 0.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
            ) {
                OutlinedTextField(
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
                    modifier = Modifier.weight(1f).testTag("search_query_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(DaleelCorners.md),
                    label = { Text(if (mode == SearchScreenMode.NAME) "اكتب الاسم" else "اكتب رقم الهاتف") },
                    placeholder = { Text(if (mode == SearchScreenMode.NAME) "مثال: محمد علي" else "مثال: 0777 123 456") },
                    leadingIcon = {
                        if (detectedNetwork != null) YemenOperatorLogo(operator = detectedNetwork.operator)
                        else Icon(Icons.Filled.Search, contentDescription = null)
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (mode == SearchScreenMode.PHONE) KeyboardType.Phone else KeyboardType.Text,
                        imeAction = ImeAction.Search
                    ),
                    keyboardActions = rememberKeyboardDismissActions(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    )
                )
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }, modifier = Modifier.testTag("search_clear_button")) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البحث")
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = mode == SearchScreenMode.PHONE && smsPhoneLink != null && query.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth()
                    .animateContentSize()
                    .testTag("sms_phone_link_alert"),
                shape = RoundedCornerShape(DaleelCorners.lg),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.74f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.78f)
                ),
                shadowElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiaryContainer
                    ) {
                        Icon(
                            Icons.Filled.Sms,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(9.dp).size(21.dp)
                        )
                    }
                    Text(
                        "وُجد ارتباط لهذا الرقم في أرشيف الرسائل",
                        modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        softWrap = true
                    )
                    androidx.compose.material3.TextButton(
                        onClick = { smsPhoneLink?.let { onOpenSmsPhoneLink(it, query) } },
                        modifier = Modifier.testTag("sms_phone_link_open")
                    ) {
                        Text("عرض المحادثة", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.TextButton(onClick = { showSearchOptions = !showSearchOptions },
                modifier = Modifier.testTag("search_options_toggle")) {
                Text(if (showSearchOptions) "إخفاء خيارات البحث" else "خيارات البحث والشركات")
            }
        }
        if (showSearchOptions) {
            LazyRow(modifier = Modifier.fillMaxWidth().testTag("search_carrier_filters"),
                horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 2.dp)) {
                lazyListItems(SearchCarrierFilter.entries, key = { it.name }) { filter ->
                    FilterChip(selected = selectedCarrierFilter == filter, onClick = { selectedCarrierFilter = filter },
                        label = { SearchCarrierFilterLabel(filter) },
                        modifier = Modifier.testTag("search_filter_${filter.testTag}"))
                }
            }
            if (detectedNetwork != null) {
                val lineTypeLabel = when (detectedNetwork.lineType) {
                    YemenLineType.MOBILE -> "محمول"
                    YemenLineType.FIXED_LANDLINE -> "هاتف ثابت"
                    YemenLineType.FIXED_WIRELESS_4G -> "ثابت لاسلكي"
                    YemenLineType.SATELLITE -> "اتصالات فضائية"
                    YemenLineType.UNKNOWN -> "نوع غير محدد"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_detected_carrier_summary")
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                ) {
                    YemenOperatorLogo(
                        operator = detectedNetwork.operator,
                        modifier = Modifier.size(width = 36.dp, height = 26.dp)
                    )
                    Text(
                        "${detectedNetwork.operator.arabicName} • $lineTypeLabel",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)) {
                DaleelButton(text = "تجميع حسب الرقم", onClick = { groupedMode = true },
                    modifier = Modifier.weight(1f).testTag("search_grouped_chip"),
                    variant = if (groupedMode) DaleelButtonVariant.Primary else DaleelButtonVariant.Secondary)
                DaleelButton(text = "كل السجلات", onClick = { groupedMode = false },
                    modifier = Modifier.weight(1f).testTag("search_individual_chip"),
                    variant = if (!groupedMode) DaleelButtonVariant.Primary else DaleelButtonVariant.Secondary)
            }
        }
            }
        }
        if (isSearching) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                    ShimmerSearchCard(modifier = Modifier.fillMaxWidth())
                    ShimmerSearchCard(modifier = Modifier.fillMaxWidth(), lineCount = 2)
                }
            }
        }
        if (response == null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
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
            val count = (if (groupedMode) filteredGroupedResults.size else filteredIndividualResults.size) +
                filteredExternalPhoneResults.size + filteredExternalNameResults.size +
                filteredInternalResults.size + filteredExternalRelationalResults.size
            item(key = "result_count_header", span = { GridItemSpan(maxLineSpan) }) {
                Box(modifier = Modifier.fillMaxWidth().testTag("search_results_list")) {
                    DaleelSectionHeader(
                        title = "نتائج البحث",
                        subtitle = "${count} نتيجة • زمن التنفيذ ${response.elapsedMillis} مللي ثانية"
                    )
                }
            }
            if (count == 0) {
                item(key = "empty_results_card", span = { GridItemSpan(maxLineSpan) }) {
                    DaleelEmptyState(
                        title = "لا توجد نتائج مطابقة",
                        message = "جرّب كتابة جزء أقصر من الاسم أو الرقم، وتأكد من عدم وجود خطأ إملائي.",
                        icon = Icons.Filled.Search
                    )
                }
            } else {
                    var nextResultNumber = 1
                    if (filteredExternalRelationalResults.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            DaleelSectionHeader(title = "البيانات المرتبطة من قواعد SQLite")
                        }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += filteredExternalRelationalResults.size
                        itemsIndexed(
                            filteredExternalRelationalResults,
                            key = { index, match ->
                                "relational|${match.sourceId}|${match.hit.table}|${match.hit.rowId}|$index"
                            },
                            span = { _, _ -> GridItemSpan(maxLineSpan) }
                        ) { index, match ->
                            Card(
                                modifier = Modifier.fillMaxWidth().testTag(
                                    "search_relational_result_card_${match.sourceId}_${match.details.record.table}_${match.details.record.rowId}"
                                ),
                                shape = DaleelShapes.large,
                                border = daleelCardBorder(),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f)
                                ),
                                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "${resultStartNumber + index}.",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(Modifier.width(DaleelSpacing.xs))
                                        Text(
                                            match.details.record.table,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f)
                                        )
                                        DaleelBadge(text = "SQLite", variant = DaleelBadgeVariant.Neutral)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.xs),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        DaleelBadge(text = "المصدر الخارجي", variant = DaleelBadgeVariant.Success)
                                        Text(
                                            match.sourceName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    ExternalRelationalFieldRow(
                                        column = match.hit.column,
                                        value = match.hit.value,
                                        testTag = "search_external_hit_value"
                                    )
                                    val allRecords = listOf(match.details.record) + match.details.related.flatMap { it.records }
                                    val priorityFields = allRecords.flatMap { it.fields }
                                        .filter { (column, value) ->
                                            value?.isNotBlank() == true && column.lowercase() in setOf(
                                                "activation_state", "activation_address", "card_number", "card_type",
                                                "source", "phone_accounts", "imei_number", "imsi_number"
                                            )
                                        }
                                        .distinctBy { it.first.lowercase() to it.second }
                                        .take(5)
                                    val previewFields = priorityFields.ifEmpty {
                                        match.details.record.fields.filter { !it.second.isNullOrBlank() }.take(3)
                                    }
                                    previewFields.forEach { (column, value) ->
                                        ExternalRelationalFieldRow(column, value)
                                    }
                                    OutlinedButton(
                                        onClick = { selectedExternalDetails = match },
                                        modifier = Modifier.fillMaxWidth().testTag(
                                            "search_external_details_${match.sourceId}_${match.details.record.table}_${match.details.record.rowId}"
                                        )
                                    ) {
                                        Text("عرض التفاصيل")
                                    }
                                }
                            }
                        }
                    }
                    if (filteredInternalResults.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { DaleelSectionHeader(title = "نتائج الدليل الداخلي المضغوط") }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += filteredInternalResults.size
                        itemsIndexed(filteredInternalResults, key = { index, hit -> "internal|$index|${hit.phoneKey}|${hit.rawName}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, hit ->
                            Row(Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(DaleelCorners.lg))
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f),
                                    RoundedCornerShape(DaleelCorners.lg)
                                )
                                .padding(DaleelSpacing.sm), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f)) {
                            DaleelDataRow(
                                title = hit.rawName.ifBlank { "بدون اسم" },
                                subtitle = hit.rawPhone.ifBlank { "لا يوجد رقم" },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        DaleelBadge(text = "داخلي", variant = DaleelBadgeVariant.Info)
                                        SearchResultMoreButton(hit.rawName, hit.rawPhone, "الدليل الداخلي") { quickActionTarget = it }
                                    }
                                },
                                emphasizedTitle = true,
                                emphasizedSubtitle = true,
                                onClick = {
                                    if (hit.rawPhone.isNotBlank()) {
                                        quickActionTarget = SearchQuickAction(
                                            hit.rawName.ifBlank { "بدون اسم" },
                                            hit.rawPhone,
                                            "الدليل الداخلي"
                                        )
                                    }
                                }
                            )
                            if (hit.sourceNames.isNotBlank()) Text("المصدر: ${hit.sourceNames}",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (filteredExternalNameResults.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { DaleelSectionHeader(title = "نتائج الأسماء من قواعد SQLite الخارجية") }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += filteredExternalNameResults.size
                        itemsIndexed(filteredExternalNameResults, key = { index, match -> "name|$index|${match.sourceName}|${match.phone}|${match.name}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, match ->
                            val normalized = PhoneNormalizer.normalize(match.phone)
                            Row(Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(DaleelCorners.lg))
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f),
                                    RoundedCornerShape(DaleelCorners.lg)
                                )
                                .padding(DaleelSpacing.sm), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f)) {
                            DaleelDataRow(
                                title = match.name.ifBlank { "بدون اسم" },
                                subtitle = match.phone.ifBlank { "لا يوجد رقم" },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        DaleelBadge(text = "خارجي", variant = DaleelBadgeVariant.Neutral)
                                        SearchResultMoreButton(match.name, match.phone, match.sourceName) { quickActionTarget = it }
                                    }
                                },
                                emphasizedTitle = true,
                                emphasizedSubtitle = true,
                                onClick = {
                                    if (match.phone.isNotBlank()) quickActionTarget = SearchQuickAction(
                                        match.name.ifBlank { "بدون اسم" }, match.phone, match.sourceName
                                    )
                                }
                            )
                            Text("المصدر: ${match.sourceName}", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (filteredExternalPhoneResults.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { DaleelSectionHeader(title = "نتائج من قواعد SQLite الخارجية") }
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += filteredExternalPhoneResults.size
                        itemsIndexed(filteredExternalPhoneResults, key = { index, match -> "phone|$index|${match.sourceName}|${match.phone}|${match.name}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, match ->
                            val normalized = PhoneNormalizer.normalize(match.phone)
                            Row(Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(DaleelCorners.lg))
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f),
                                    RoundedCornerShape(DaleelCorners.lg)
                                )
                                .padding(DaleelSpacing.sm), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f)) {
                            DaleelDataRow(
                                title = match.name.ifBlank { "بدون اسم" },
                                subtitle = match.phone,
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        DaleelBadge(text = "خارجي", variant = DaleelBadgeVariant.Neutral)
                                        SearchResultMoreButton(match.name, match.phone, match.sourceName) { quickActionTarget = it }
                                    }
                                },
                                emphasizedTitle = true,
                                emphasizedSubtitle = true,
                                onClick = {
                                    if (match.phone.isNotBlank()) quickActionTarget = SearchQuickAction(
                                        match.name.ifBlank { "بدون اسم" }, match.phone, match.sourceName
                                    )
                                }
                            )
                            Text("المصدر: ${match.sourceName} • مرات الظهور: ${match.occurrences}",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (groupedMode) {
                        val resultStartNumber = nextResultNumber
                        nextResultNumber += filteredGroupedResults.size
                        itemsIndexed(filteredGroupedResults, key = { index, group -> "${index}:${group.normalizedPhone}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, group ->
                            DaleelCard(modifier = Modifier.fillMaxWidth(), onClick = {
                                quickActionTarget = SearchQuickAction(
                                    group.primaryName.ifBlank { "بدون اسم" },
                                    group.displayPhone,
                                    "نتيجة مجمعة"
                                )
                            }) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                DaleelDataRow(
                                    title = group.primaryName.ifBlank { "بدون اسم" },
                                    subtitle = group.displayPhone,
                                    trailing = { DaleelBadge(text = "${group.entries.size} سجل", variant = DaleelBadgeVariant.Info) },
                                    emphasizedTitle = true,
                                    emphasizedSubtitle = true
                                )
                                SearchResultMoreButton(group.primaryName, group.displayPhone, "نتيجة مجمعة") {
                                    quickActionTarget = it
                                }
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
                        itemsIndexed(filteredIndividualResults, key = { index, item -> "${index}:${item.details.entry.id}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, item ->
                            val e = item.details.entry
                            DaleelCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (e.hasPhone) {
                                        quickActionTarget = SearchQuickAction(
                                            e.rawName.ifBlank { "بدون اسم" },
                                            e.rawPhone.ifBlank { e.normalizedPhone },
                                            item.details.sourceFileName
                                        )
                                    }
                                }
                            ) {
                                Text("${resultStartNumber + index}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Spacer(Modifier.weight(1f))
                                    if (e.hasPhone) SearchResultMoreButton(e.rawName, e.rawPhone, item.details.sourceFileName) {
                                        quickActionTarget = it
                                    }
                                }
                                DaleelDataRow(
                                    title = e.rawName.ifBlank { "بدون اسم" },
                                    subtitle = if (e.hasPhone) e.rawPhone else "سجل باسم فقط • لا يوجد رقم هاتف",
                                    trailing = { DaleelBadge(text = item.matchLabel, variant = DaleelBadgeVariant.Info) },
                                    emphasizedTitle = true,
                                    emphasizedSubtitle = true
                                )
                                Text("${item.details.sourceFileName} • ${e.sheetOrTableName} • صف ${e.rowNumber}",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
            }
        }
    }

            DaleelLazyGridScrollbar(
        gridState = resultGridState,
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 2.dp)
    )
        selectedExternalDetails?.let { match ->
            ExternalRelationalDetailsDialog(
                match = match,
                onDismiss = { selectedExternalDetails = null },
                onOpenRecord = {
                    selectedExternalDetails = null
                    onOpenExternalRecord(match.sourceId, match.details.record.table, match.details.record.rowId)
                }
            )
        }
    }

    quickActionTarget?.let { action ->
        ModalBottomSheet(
            onDismissRequest = { quickActionTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(action.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(action.phone, style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                YemenOperatorLogoForNumber(action.phone)
                Text("المصدر: ${action.source}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_DIAL, "tel:${Uri.encode(action.phone)}".toUri()))
                        }.onFailure { Toast.makeText(context, "تعذر فتح تطبيق الاتصال", Toast.LENGTH_SHORT).show() }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("search_quick_call")
                ) {
                    Icon(Icons.Filled.Call, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text("اتصال مباشر")
                }
                OutlinedButton(
                    onClick = {
                        val digits = action.phone.filter(Char::isDigit)
                        val whatsappDigits = when {
                            digits.startsWith("967") -> digits
                            digits.length == 9 -> "967$digits"
                            digits.startsWith("0") && digits.length in 9..10 -> "967${digits.drop(1)}"
                            else -> digits
                        }
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, "https://wa.me/$whatsappDigits".toUri()))
                        }.onFailure { Toast.makeText(context, "تعذر فتح WhatsApp", Toast.LENGTH_SHORT).show() }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("search_quick_whatsapp")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text("مراسلة WhatsApp")
                }
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("رقم الهاتف", action.phone))
                        Toast.makeText(context, "تم نسخ الرقم", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("search_quick_copy")
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text("نسخ الرقم")
                }
                if (mode == SearchScreenMode.NAME) {
                    OutlinedButton(
                        onClick = {
                            val normalized = PhoneNormalizer.normalize(action.phone)
                            quickActionTarget = null
                            if (normalized.isValid) onReversePhoneLookup(normalized.normalizedPhone)
                        },
                        modifier = Modifier.fillMaxWidth().testTag("search_quick_reverse_phone")
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = null)
                        Spacer(Modifier.width(10.dp))
                        Text("البحث عن هذا الرقم")
                    }
                }
                OutlinedButton(
                    onClick = {
                        val normalized = PhoneNormalizer.normalize(action.phone)
                        quickActionTarget = null
                        if (normalized.isValid) onInspectPhone(normalized.normalizedPhone, normalized.nationalDigits)
                    },
                    modifier = Modifier.fillMaxWidth().testTag("search_quick_related_names")
                ) {
                    Icon(Icons.Filled.People, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text("عرض كافة الأسماء المرتبطة")
                }
            }
        }
    }
}

@Composable
private fun ExternalRelationalDetailsDialog(
    match: ExternalRelationalSearchResult,
    onDismiss: () -> Unit,
    onOpenRecord: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
                Text("تفاصيل السجل المرتبط", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "${match.sourceName} • ${match.details.record.table} • ROWID ${match.details.record.rowId}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("search_external_details_dialog"),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
            ) {
                ExternalRelationalRecordSection(
                    "السجل المطابق • ${match.details.record.table}",
                    match.details.record.fields
                )
                if (match.details.unavailableSearchColumns.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = DaleelShapes.medium,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                        ) {
                            Text(
                                "أعمدة لم يشملها البحث لغياب الفهرس الأصلي",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                match.details.unavailableSearchColumns.take(12).joinToString("، ") +
                                    (if (match.details.unavailableSearchColumns.size > 12) {
                                        "، و${match.details.unavailableSearchColumns.size - 12} حقلاً آخر."
                                    } else {
                                        "."
                                    }),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                "لذلك لا تعني النتيجة الخالية من المطابقات غياب البيانات في هذه الأعمدة.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
                if (match.details.unavailableRelations.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = DaleelShapes.medium,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                        ) {
                            Text(
                                "تنبيهات حول اكتمال الربط بين السجلات",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            match.details.unavailableRelations.forEach { reason ->
                                Text(
                                    reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                }
                match.details.related.forEach { section ->
                    Text(
                        section.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    section.records.forEach { record ->
                        ExternalRelationalRecordSection(
                            "${record.table} • ROWID ${record.rowId}",
                            record.fields
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onOpenRecord,
                modifier = Modifier.testTag(
                    "search_open_external_record_${match.sourceId}_${match.details.record.table}_${match.details.record.rowId}"
                )
            ) { Text("فتح في المستعرض") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("إغلاق") } },
        containerColor = MaterialTheme.colorScheme.surface
    )
}

@Composable
private fun ExternalRelationalRecordSection(
    title: String,
    fields: List<Pair<String, String?>>
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = DaleelShapes.medium,
        border = daleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            fields.forEach { (column, value) ->
                when (column.substringAfterLast('.').lowercase()) {
                    "phone_accounts" -> {
                        val accounts = ExternalSqliteStructuredFieldParser.parsePhoneAccounts(value)
                        Text(
                            "الحسابات المرتبطة",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        if (accounts.isEmpty()) {
                            Text("لا توجد بيانات حسابات.", style = MaterialTheme.typography.bodySmall)
                        }
                        accounts.forEach { account ->
                            ExternalRelationalStructuredPayload(
                                parsed = account,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            )
                        }
                    }
                    "phone_more_data_row" -> {
                        ExternalSqliteStructuredFieldParser.parsePhoneMoreData(value)?.let { payload ->
                            ExternalRelationalStructuredPayload(
                                parsed = payload,
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer
                            )
                        }
                    }
                    else -> ExternalRelationalFieldRow(column, value)
                }
            }
        }
    }
}

@Composable
private fun ExternalRelationalStructuredPayload(
    parsed: ExternalSqliteStructuredFieldParser.ParsedObject,
    containerColor: Color
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = DaleelShapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
        ) {
            Text(
                parsed.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            parsed.fields.forEach { (key, value) ->
                Text(
                    "${ExternalSqliteStructuredFieldParser.labelForKey(key)}: $value",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            parsed.rawFallback?.let { raw ->
                Text(
                    "تعذر تحليل JSON؛ النص الأصلي محفوظ للعرض:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(raw, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun ExternalRelationalFieldRow(
    column: String,
    value: String?,
    testTag: String? = null
) {
    val key = column.substringAfterLast('.').lowercase()
    val variant = when (key) {
        "activation_state", "activation_address" -> DaleelBadgeVariant.Info
        "card_number", "card_type" -> DaleelBadgeVariant.Warning
        "source" -> DaleelBadgeVariant.Success
        else -> DaleelBadgeVariant.Neutral
    }
    val label = when (key) {
        "activation_state" -> "المحافظة"
        "activation_address" -> "مكان التفعيل"
        "card_number" -> "رقم البطاقة"
        "card_type" -> "نوع البطاقة"
        "source" -> "اسم المصدر"
        "phone_accounts" -> "الحسابات المرتبطة"
        "phone_more_data_row" -> "بيانات إضافية"
        "phone_serial" -> "الرقم التسلسلي"
        "imsi_number", "imsi" -> "IMSI"
        "imei_number", "sim_imei" -> "IMEI"
        "sim_numbers", "sim" -> "رقم الشريحة"
        "phones", "number" -> "الرقم"
        "names", "name" -> "الاسم"
        "created_at" -> "تاريخ الإضافة"
        "activation_date" -> "تاريخ التفعيل"
        "date" -> "التاريخ"
        "note" -> "الملاحظة"
        "search_field" -> "حقل البحث"
        else -> ExternalSqliteStructuredFieldParser.labelForKey(key)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(testTag ?: "search_external_field_${key}"),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
        shape = RoundedCornerShape(DaleelCorners.md),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = DaleelSpacing.sm, vertical = DaleelSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            DaleelBadge(text = label, variant = variant)
            Text(
                value?.takeIf { it.isNotBlank() } ?: "—",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun InternalDirectorySearchCard(hit: InternalDirectorySearchHit, onClick: () -> Unit) {
    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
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
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = onClick,
        enabled = match.phone.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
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
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = onClick,
        enabled = match.phone.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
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
    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),) {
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
    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),) {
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
        DaleelBadge(text = identity.operator.arabicName, variant = DaleelBadgeVariant.Info)
        Text(
            text = "${when (identity.lineType) {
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
