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
import androidx.compose.runtime.LaunchedEffect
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
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenLineType
import com.example.domain.search.ExternalPhoneSearchResult
import com.example.domain.search.GroupedPhoneResult
import com.example.domain.search.SearchResponse
import com.example.domain.search.SearchResultItem
import com.example.data.db.model.InternalDirectorySearchHit
import com.example.ui.components.ArabicFormatters
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatMetricCard
import com.example.ui.components.YemenOperatorLogo
import com.example.ui.navigation.AppRoute

@Composable
fun HomeDashboardScreen(
    stats: DatabaseStats,
    callerStatus: CallerPermissionsStatus,
    onNavigate: (AppRoute) -> Unit,
    onManualLock: () -> Unit,
    isOwner: Boolean = false
) {
    var showAllStats by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                        ),
                        shape = MaterialTheme.shapes.extraLarge
                    )
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            "مساحة الدليل الخاصة بك",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
                        )
                        Text(
                            "كل أرقامك،\nفي مكان واحد.",
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "بحث عربي ذكي وقاعدة محلية مشفّرة تعمل دون إنترنت",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(
                            Icons.Filled.Storage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(13.dp).size(30.dp)
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Surface(color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.15f), shape = MaterialTheme.shapes.extraLarge) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Filled.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                            Text("محلي وخاص", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Surface(color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.15f), shape = MaterialTheme.shapes.extraLarge) {
                        Text(
                            if (isOwner) "وضع المدير" else "وضع البحث والعرض",
                            color = MaterialTheme.colorScheme.onPrimary,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DashboardActionCard("البحث بالاسم", "ابحث عن الأشخاص والأسماء", Icons.Filled.People, Modifier.weight(1f)) {
                    onNavigate(AppRoute.SearchByName)
                }
                DashboardActionCard("البحث بالرقم", "ابحث عن رقم الهاتف", Icons.Filled.Phone, Modifier.weight(1f)) {
                    onNavigate(AppRoute.SearchByPhone)
                }
            }
        }
        item {
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = if (callerStatus.hasCallScreeningRole) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f), shape = MaterialTheme.shapes.medium) {
                        Icon(Icons.Filled.Phone, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(11.dp).size(22.dp))
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            if (callerStatus.hasCallScreeningRole) "خدمة كشف المتصل جاهزة" else "أكمل إعداد كشف المتصل",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (callerStatus.hasCallScreeningRole) {
                                "الدور مفعّل • النافذة العائمة ${if (callerStatus.hasOverlayPermission) "مفعّلة" else "تحتاج إذناً"}"
                            } else {
                                "افتح إعدادات التطبيقات الافتراضية واختر خدمة كشف المكالمات."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isOwner) {
                        androidx.compose.material3.TextButton(onClick = { onNavigate(AppRoute.SecuritySettings) }) {
                            Text("الإعداد")
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("نظرة سريعة", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("ملخص قاعدة البيانات الحالية", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.material3.TextButton(onClick = { showAllStats = !showAllStats }) {
                    Text(if (showAllStats) "إخفاء التفاصيل" else "كل الإحصائيات")
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DashboardMetricCard(
                    title = "السجلات",
                    value = stats.totalRecords.toString(),
                    icon = Icons.Filled.Storage,
                    modifier = Modifier.weight(1f),
                    onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(0)) }) else null
                )
                DashboardMetricCard(
                    title = "الأسماء",
                    value = stats.totalDistinctNames.toString(),
                    icon = Icons.Filled.People,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DashboardMetricCard(
                    title = "الأرقام الفريدة",
                    value = stats.totalDistinctNumbers.toString(),
                    icon = Icons.Filled.Phone,
                    modifier = Modifier.weight(1f)
                )
                DashboardMetricCard(
                    title = "السجلات المكررة",
                    value = stats.duplicateRecordsCount.toString(),
                    icon = Icons.Filled.ContentCopy,
                    modifier = Modifier.weight(1f),
                    onClick = if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(2)) }) else null
                )
            }
        }

        if (showAllStats) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        DashboardMetricCard("أرقام بأكثر من اسم", stats.numbersWithMultipleNames.toString(), Icons.Filled.Badge, Modifier.weight(1f), if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(3)) }) else null)
                        DashboardMetricCard("أسماء بأكثر من رقم", stats.namesWithMultipleNumbers.toString(), Icons.Filled.Call, Modifier.weight(1f), if (isOwner) ({ onNavigate(AppRoute.ManageDatabase(4)) }) else null)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        DashboardMetricCard("أرقام يمنية", stats.yemeniNumbersCount.toString(), Icons.Filled.Phone, Modifier.weight(1f))
                        DashboardMetricCard("أرقام دولية", stats.internationalNumbersCount.toString(), Icons.Filled.Public, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        DashboardMetricCard("ملفات مستوردة", stats.importedFilesCount.toString(), Icons.Filled.Description, Modifier.weight(1f), if (isOwner) ({ onNavigate(AppRoute.ManageSources) }) else null)
                        DashboardMetricCard("قواعد بيانات", stats.importedDatabasesCount.toString(), Icons.Filled.Dataset, Modifier.weight(1f), if (isOwner) ({ onNavigate(AppRoute.ManageSources) }) else null)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        DashboardMetricCard("أرقام غير صالحة", stats.invalidNumbersCount.toString(), Icons.Filled.ErrorOutline, Modifier.weight(1f), if (isOwner) ({ onNavigate(AppRoute.InvalidNumbers) }) else null)
                        DashboardMetricCard("حجم التخزين", ArabicFormatters.formatBytes(stats.databaseSizeBytes), Icons.Filled.Storage, Modifier.weight(1f))
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = MaterialTheme.shapes.large) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Filled.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("آخر عملية استيراد", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(ArabicFormatters.formatTimestamp(stats.lastImportTimestamp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        if (isOwner) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("اختصارات الإدارة", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("الأدوات الأساسية في متناولك", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    DashboardActionCard("استيراد Excel", "جداول وملفات جهات الاتصال", Icons.Filled.TableChart, Modifier.weight(1f)) { onNavigate(AppRoute.ImportSpreadsheet) }
                    DashboardActionCard("استيراد DB", "قواعد SQLite المحلية", Icons.Filled.Dataset, Modifier.weight(1f)) { onNavigate(AppRoute.ImportDatabase) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    DashboardActionCard("إدارة الدليل", "تعديل وتصنيف السجلات", Icons.Filled.Storage, Modifier.weight(1f)) { onNavigate(AppRoute.ManageDatabase(0)) }
                    DashboardActionCard("المصادر", "الملفات وسجل الاستيراد", Icons.Filled.FolderOpen, Modifier.weight(1f)) { onNavigate(AppRoute.ManageSources) }
                }
            }
            item {
                Card(
                    onClick = onManualLock,
                    modifier = Modifier.fillMaxWidth().testTag("home_manual_lock_btn"),
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("قفل واجهة التطبيق يدوياً", style = MaterialTheme.typography.labelLarge)
                    }
                }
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
    onClick: (() -> Unit)? = null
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
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TextButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick) { content() }
}

@Composable
enum class SearchScreenMode { BOTH, NAME, PHONE }

@Composable
fun SearchScreen(
    query: String,
    response: SearchResponse?,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onInspectPhone: (normalizedPhone: String, nationalDigits: String) -> Unit,
    onNavigateToImport: () -> Unit,
    mode: SearchScreenMode = SearchScreenMode.BOTH
) {
    var groupedMode by remember { mutableStateOf(true) }
    LaunchedEffect(mode) { if (mode != SearchScreenMode.BOTH) onQueryChange("") }
    val detectedNetwork = remember(query) {
        if (PhoneNormalizer.looksLikePhoneQuery(query)) {
            YemenOperatorDetector.detectPrefix(query).takeIf { it.lineType != YemenLineType.UNKNOWN }
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 2.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = MaterialTheme.shapes.large
                ) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(13.dp).size(25.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "ابحث في دليلك",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        when (mode) {
                            SearchScreenMode.NAME -> "ابحث عن اسم أو جزء منه"
                            SearchScreenMode.PHONE -> "ابحث عن رقم هاتف بأي تنسيق"
                            SearchScreenMode.BOTH -> "بالاسم أو الرقم، حتى مع اختلاف تنسيق الهاتف"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f)
                    )
                }
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { value ->
                val allowed = when (mode) {
                    SearchScreenMode.BOTH -> true
                    SearchScreenMode.NAME -> value.isBlank() || !PhoneNormalizer.looksLikePhoneQuery(value)
                    SearchScreenMode.PHONE -> value.isBlank() || value.all { it.isDigit() || it in "+()- ./" }
                }
                if (allowed) onQueryChange(value)
            },
            label = {
                Text(when (mode) {
                    SearchScreenMode.NAME -> "اكتب الاسم"
                    SearchScreenMode.PHONE -> "اكتب رقم الهاتف"
                    SearchScreenMode.BOTH -> "اكتب اسماً أو رقماً هاتفياً"
                })
            },
            placeholder = {
                Text(when (mode) {
                    SearchScreenMode.NAME -> "مثال: محمد علي"
                    SearchScreenMode.PHONE -> "مثال: 0777 123 456"
                    SearchScreenMode.BOTH -> "مثال: محمد علي أو 0777 123 456"
                })
            },
            supportingText = {
                Text("المسافات والشرطات والأقواس لا تؤثر في البحث.")
            },
            leadingIcon = {
                if (detectedNetwork != null) {
                    YemenOperatorLogo(detectedNetwork.operator)
                } else {
                    Icon(Icons.Filled.Search, contentDescription = null)
                }
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = "مسح البحث")
                    }
                }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("search_query_input")
        )

        if (detectedNetwork != null) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    YemenOperatorLogo(detectedNetwork.operator)
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            detectedNetwork.operator.arabicName,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = groupedMode,
                onClick = { groupedMode = true },
                label = { Text("تجميع حسب الرقم") },
                modifier = Modifier.testTag("search_grouped_chip")
            )
            FilterChip(
                selected = !groupedMode,
                onClick = { groupedMode = false },
                label = { Text("كل السجلات") },
                modifier = Modifier.testTag("search_individual_chip")
            )
        }

        if (isSearching) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }

        if (response == null) {
            EmptyStateCard(
                icon = Icons.Filled.Search,
                title = "بحث محلي ذكي",
                subtitle = when (mode) {
                    SearchScreenMode.NAME -> "اكتب الاسم كاملاً أو جزءاً منه للبحث في الأسماء."
                    SearchScreenMode.PHONE -> "أدخل رقم الهاتف بأي تنسيق؛ ستتم مطابقة صيغ الأرقام المعروفة."
                    SearchScreenMode.BOTH -> "ابحث بالاسم الكامل أو جزء منه، أو أدخل الرقم بأي تنسيق. تبقى صيغة الرقم الأصلية محفوظة، ويُوحّد التنسيق للمطابقة والعرض."
                },
                actionLabel = "استيراد ملفات للبحث",
                onAction = onNavigateToImport
            )
        } else {
            val count = (if (groupedMode) response.groupedByPhone.size else response.individualResults.size) +
                response.externalPhoneResults.size + response.externalNameResults.size +
                response.internalDirectoryResults.size
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "نتائج البحث",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "زمن التنفيذ ${response.elapsedMillis} مللي ثانية",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AssistChip(
                    onClick = { },
                    label = { Text("$count نتيجة") },
                    leadingIcon = { Icon(Icons.Filled.Dataset, contentDescription = null) }
                )
            }

            if (count == 0) {
                EmptyStateCard(
                    icon = Icons.Filled.Search,
                    title = "لا توجد نتائج مطابقة",
                    subtitle = "جرّب كتابة جزء أقصر من الاسم أو الرقم، وتأكد من عدم وجود خطأ إملائي."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    if (response.internalDirectoryResults.isNotEmpty()) {
                        item {
                            Text(
                                "نتائج الدليل الداخلي المضغوط",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(
                            response.internalDirectoryResults,
                            key = { "internal|${it.phoneKey}|${it.rawName}" }
                        ) { hit ->
                            InternalDirectorySearchCard(hit) {
                                if (hit.phoneKey.isNotBlank() || hit.nationalDigits.isNotBlank()) {
                                    onInspectPhone(hit.phoneKey, hit.nationalDigits)
                                }
                            }
                        }
                    }
                    if (response.externalNameResults.isNotEmpty()) {
                        item {
                            Text(
                                "نتائج الأسماء من قواعد SQLite الخارجية",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(
                            response.externalNameResults,
                            key = { "name|${it.sourceName}|${it.phone}|${it.name}" }
                        ) { match ->
                            ExternalNameSearchCard(match)
                        }
                    }
                    if (response.externalPhoneResults.isNotEmpty()) {
                        item {
                            Text(
                                "نتائج من قواعد SQLite الخارجية",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(
                            response.externalPhoneResults,
                            key = { "${it.sourceName}|${it.phone}|${it.name}" }
                        ) { match ->
                            ExternalPhoneSearchCard(match)
                        }
                    }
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
private fun InternalDirectorySearchCard(
    hit: InternalDirectorySearchHit,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                hit.rawName.ifBlank { "بدون اسم" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (hit.rawPhone.isNotBlank()) {
                YemenOperatorLogoForNumber(hit.rawPhone)
                Text(
                    hit.rawPhone,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (hit.sourceNames.isNotBlank()) {
                Text(
                    "المصدر: ${hit.sourceNames}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ExternalNameSearchCard(match: com.example.domain.search.ExternalNameSearchResult) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        )
    ) {
        Column(
            modifier = Modifier.padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                match.name.ifBlank { "بدون اسم" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (match.phone.isNotBlank()) {
                YemenOperatorLogoForNumber(match.phone)
                Text(
                    match.phone,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                "المصدر: ${match.sourceName} • مطابقة بداية الاسم",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun ExternalPhoneSearchCard(match: ExternalPhoneSearchResult) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        )
    ) {
        Column(
            modifier = Modifier.padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                match.name.ifBlank { "بدون اسم" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            YemenOperatorLogoForNumber(match.phone)
            Text(
                match.phone,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "المصدر: ${match.sourceName} • مرات الظهور: ${match.occurrences}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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

            YemenOperatorLogoForNumber(group.displayPhone)
            Text(
                text = "${group.displayPhone} (${ArabicNormalizer.formatCountryNameArabic(group.countryCode)})",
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
                YemenOperatorLogoForNumber(e.rawPhone.ifBlank { e.normalizedPhone })
                Text(
                    text = if (e.isValidPhone) PhoneNormalizer.cleanForDisplay(e.rawPhone).ifBlank { e.normalizedPhone } else "${PhoneNormalizer.cleanForDisplay(e.rawPhone)} — غير صالح",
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
