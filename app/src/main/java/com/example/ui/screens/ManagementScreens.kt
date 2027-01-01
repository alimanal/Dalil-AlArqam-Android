package com.example.ui.screens

import androidx.compose.ui.graphics.toArgb

import com.example.ui.components.rememberKeyboardDismissActions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import com.example.ui.components.daleelCardBorder
import com.example.ui.theme.DaleelShapes
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.data.db.model.CategoryWithCount
import com.example.data.db.model.CompactDirectoryManagementEntry
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.DuplicateRecordSummary
import com.example.data.db.model.MultiNamePhoneSummary
import com.example.data.db.model.MultiPhoneNameSummary
import com.example.domain.normalization.PhoneValidationStatus
import com.example.ui.components.ArabicFormatters
import com.example.ui.components.DaleelSectionHeader
import java.util.Calendar
import java.util.TimeZone
import com.example.ui.components.DaleelLazyGridScrollbar
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.EntryEditorDialog

@Composable
fun ManageDatabaseScreen(
    initialTab: Int,
    allEntries: List<DirectoryEntryWithDetails>,
    compactEntries: List<CompactDirectoryManagementEntry>,
    nameOnlyEntries: List<DirectoryEntryWithDetails>,
    compactNameOnlyEntries: List<CompactDirectoryManagementEntry>,
    duplicates: List<DuplicateRecordSummary>,
    phonesMultiNames: List<MultiNamePhoneSummary>,
    namesMultiPhones: List<MultiPhoneNameSummary>,
    categories: List<CategoryWithCount>,
    onAddManualEntry: (String, String, Long?) -> Unit,
    onEditEntry: (DirectoryEntryEntity, String, String, Long?) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onInspectPhone: (String, String) -> Unit
) {
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 4)) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<DirectoryEntryEntity?>(null) }

    val tabs = listOf(
        "جميع السجلات (${allEntries.size + compactEntries.size})",
        "بدون أرقام (${nameOnlyEntries.size + compactNameOnlyEntries.size})",
        "المكررة (${duplicates.size})",
        "أرقام بأكثر من اسم (${phonesMultiNames.size})",
        "أسماء بأكثر من رقم (${namesMultiPhones.size})"
    )

    Column(modifier = Modifier.fillMaxSize().testTag("manage_database_screen")) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DaleelSectionHeader(title = "إدارة سجلات الدليل",
                subtitle = "راجع السجلات والتكرارات والعلاقات بين الأسماء والأرقام",
                modifier = Modifier.weight(1f))
            Button(onClick = { showAddDialog = true }, modifier = Modifier.testTag("add_manual_entry_fab")) {
                Text("＋ إضافة سجل")
            }
        }
            PrimaryScrollableTabRow(selectedTabIndex = selectedTab, modifier = Modifier.testTag("manage_database_tabs")) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(title) }
                    )
                }
            }

            val manageGridState = rememberLazyGridState()
            Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 280.dp),
                state = manageGridState,
                modifier = Modifier.fillMaxSize().testTag("manage_database_list"),
                contentPadding = PaddingValues(start = 18.dp, top = 14.dp, end = 18.dp, bottom = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (selectedTab) {
                    0 -> {
                        if (allEntries.isEmpty() && compactEntries.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyStateCard(
                                    icon = Icons.Filled.Storage,
                                    title = "لا توجد سجلات بعد",
                                    subtitle = "استورد ملف Excel أو SQLite أو أضف سجلاً يدوياً عبر زر (+)."
                                )
                            }
                        } else {
                            items(compactEntries, key = { "compact-${it.id}" }) { item ->
                                CompactEntryManageCard(item = item, onInspectPhone = onInspectPhone)
                            }
                            items(allEntries, key = { "legacy-${it.entry.id}" }) { item ->
                                EntryManageCard(
                                    item = item,
                                    onEdit = { editingEntry = item.entry },
                                    onDelete = { onDeleteEntry(item.entry.id) }
                                )
                            }
                        }
                    }

                    1 -> {
                        if (nameOnlyEntries.isEmpty() && compactNameOnlyEntries.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyStateCard(
                                    icon = Icons.Filled.Storage,
                                    title = "لا توجد سجلات بدون أرقام",
                                    subtitle = "تظهر هنا السجلات التي استُوردت باسم فقط دون رقم هاتف."
                                )
                            }
                        } else {
                            items(compactNameOnlyEntries, key = { "compact-name-only-${it.id}" }) { item ->
                                CompactEntryManageCard(item = item, onInspectPhone = onInspectPhone)
                            }
                            items(nameOnlyEntries, key = { "legacy-name-only-${it.entry.id}" }) { item ->
                                EntryManageCard(
                                    item = item,
                                    onEdit = { editingEntry = item.entry },
                                    onDelete = { onDeleteEntry(item.entry.id) }
                                )
                            }
                        }
                    }

                    2 -> {
                        if (duplicates.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyStateCard(
                                    icon = Icons.Filled.Storage,
                                    title = "لا توجد سجلات مكررة",
                                    subtitle = "يحتفظ التطبيق بجميع النسخ المستوردة دون حذف تلقائي ويعرض مصادرها هنا."
                                )
                            }
                        } else {
                            items(duplicates) { dup ->
                                Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(dup.rawName.ifBlank { "بدون اسم" }, fontWeight = FontWeight.Bold)
                                            Text("${dup.occurrenceCount} نسخ", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                        }
                                        Text(dup.rawPhone.ifBlank { "بدون رقم" }, style = MaterialTheme.typography.bodyMedium)
                                        Text("الملفات: ${dup.filesSummary}", style = MaterialTheme.typography.bodySmall)
                                        Text("الأوراق/الجداول: ${dup.sheetsSummary}", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }

                    3 -> {
                        if (phonesMultiNames.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyStateCard(
                                    icon = Icons.Filled.Storage,
                                    title = "لا توجد أرقام مرتبطة بأكثر من اسم",
                                    subtitle = "عند ارتباط رقم واحد بعدة أسماء، ستظهر جميعها هنا مرتبة."
                                )
                            }
                        } else {
                            items(phonesMultiNames, key = { it.normalizedPhone }) { item ->
                                Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = { onInspectPhone(item.normalizedPhone, "") },
                                    
                                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(item.normalizedPhone, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                            Text("${item.distinctNameCount} أسماء (${item.totalOccurrences}×)", fontWeight = FontWeight.Bold)
                                        }
                                        Text(item.namesPreview, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }

                    4 -> {
                        if (namesMultiPhones.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyStateCard(
                                    icon = Icons.Filled.Storage,
                                    title = "لا توجد أسماء مرتبطة بأكثر من رقم",
                                    subtitle = "عند وجود أكثر من رقم لنفس الاسم، ستظهر هنا."
                                )
                            }
                        } else {
                            items(namesMultiPhones, key = { it.normalizedName }) { item ->
                                Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(item.sampleRawName, fontWeight = FontWeight.Bold)
                                            Text("${item.distinctPhoneCount} أرقام", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                        }
                                        Text(item.phonesPreview, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            DaleelLazyGridScrollbar(
                gridState = manageGridState,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
            )
            }
    }

    if (showAddDialog) {
        EntryEditorDialog(
            title = "إضافة سجل جديد",
            initialName = "",
            initialPhone = "",
            initialCategoryId = null,
            categories = categories,
            onDismiss = { showAddDialog = false },
            onSave = { name, phone, catId ->
                showAddDialog = false
                onAddManualEntry(name, phone, catId)
            }
        )
    }

    editingEntry?.let { entry ->
        EntryEditorDialog(
            title = "تعديل السجل",
            initialName = entry.rawName,
            initialPhone = entry.rawPhone,
            initialCategoryId = entry.categoryId,
            categories = categories,
            onDismiss = { editingEntry = null },
            onSave = { name, phone, catId ->
                editingEntry = null
                onEditEntry(entry, name, phone, catId)
            }
        )
    }
}

@Composable
private fun CompactEntryManageCard(
    item: CompactDirectoryManagementEntry,
    onInspectPhone: (String, String) -> Unit
) {
    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        onClick = { item.normalizedPhone.takeIf(String::isNotBlank)?.let { onInspectPhone(it, "") } },
        enabled = item.normalizedPhone.isNotBlank(),
        modifier = Modifier.testTag("compact_directory_entry_${item.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                item.rawName.ifBlank { "بدون اسم" },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                item.rawPhone.ifBlank { "بدون رقم هاتف" },
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.rawPhone.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                    else if (item.isValidPhone) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
            )
            if (item.normalizedPhone.isNotBlank() && item.normalizedPhone != item.rawPhone) {
                Text(
                    "المفتاح الموحّد: ${item.normalizedPhone}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                "المصدر: ${item.sourceNames.replace(",", "، ").ifBlank { "غير محدد" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (item.occurrenceCount > 1) {
                Text(
                    "مرتبط بـ ${item.occurrenceCount} مصادر",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun EntryManageCard(
    item: DirectoryEntryWithDetails,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val e = item.entry
    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(e.rawName.ifBlank { "بدون اسم" }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    text = if (e.hasPhone) e.rawPhone else "بدون رقم هاتف",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (!e.hasPhone || e.isValidPhone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                Text(
                    text = "المصدر: ${item.sourceFileName} | ${e.sheetOrTableName} (${e.rowNumber})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                item.categoryName?.let {
                    Text("التصنيف: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
            }
            Row {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "تعديل السجل")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "حذف السجل", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageSourcesScreen(
    sources: List<ImportSourceEntity>,
    selectedSourceEntries: List<DirectoryEntryWithDetails>,
    externalSqliteSources: List<ExternalSqliteSourceEntity> = emptyList(),
    onSelectSource: (Long) -> Unit,
    onDeleteSource: (Long) -> Unit,
    onToggleExternalSource: (Long, Boolean) -> Unit = { _, _ -> },
    onDeleteExternalSource: (Long) -> Unit = {},
    onUnlockExternalSource: (Long, String, (String?) -> Unit) -> Unit = { _, _, _ -> },
    isOwner: Boolean = true
) {
    var showSourcesDateRangePicker by remember { mutableStateOf(false) }
    var sourceStartDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var sourceEndDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    val visibleImportedSources = (if (isOwner) sources else emptyList()).filter { source ->
        val start = sourceStartDateMillis?.let { sourcesPickerDayBoundary(it, false) }
        val end = (sourceEndDateMillis ?: sourceStartDateMillis)?.let { sourcesPickerDayBoundary(it, true) }
        (start == null || source.importedAt >= start) && (end == null || source.importedAt <= end)
    }
    val visibleExternalSqliteSources = externalSqliteSources.filter { source ->
        val start = sourceStartDateMillis?.let { sourcesPickerDayBoundary(it, false) }
        val end = (sourceEndDateMillis ?: sourceStartDateMillis)?.let { sourcesPickerDayBoundary(it, true) }
        (start == null || source.createdAt >= start) && (end == null || source.createdAt <= end)
    }
    var inspectedSourceId by remember { mutableStateOf<Long?>(null) }
    var unlockSource by remember { mutableStateOf<ExternalSqliteSourceEntity?>(null) }
    var unlockPassword by remember { mutableStateOf("") }
    var unlockError by remember { mutableStateOf<String?>(null) }
    val hapticFeedback = androidx.compose.ui.platform.LocalHapticFeedback.current

    val sourcesGridState = rememberLazyGridState()
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 280.dp),
        state = sourcesGridState,
        modifier = Modifier.fillMaxSize().testTag("manage_sources_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AssistChip(
                    onClick = { showSourcesDateRangePicker = true },
                    label = { Text("تصفية بالتاريخ") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.testTag("manage_sources_date_filter")
                )
                if (sourceStartDateMillis != null || sourceEndDateMillis != null) {
                    TextButton(
                        onClick = { sourceStartDateMillis = null; sourceEndDateMillis = null },
                        modifier = Modifier.testTag("manage_sources_date_clear")
                    ) { Text("مسح التصفية") }
                }
            }
        }
        if (visibleExternalSqliteSources.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                DaleelSectionHeader(
                    title = "قواعد SQLite الخارجية",
                    subtitle = "حالة الاتصال والفهارس والإحصاءات ومهام المعالجة"
                )
            }
            items(visibleExternalSqliteSources, key = { "external-${it.id}" }) { source ->
                Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        modifier = Modifier.testTag("external_source_card_${source.id}"),
                    
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(source.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                val archiveLabel = when (source.displayName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)) {
                                    "rar" -> " • مستخرج من RAR"
                                    "zip" -> " • مستخرج من ZIP"
                                    else -> ""
                                }
                                Text(
                                    (if (source.phoneColumn.isBlank()) {
                                        "ربط شامل لجميع الجداول • قراءة فقط"
                                    } else {
                                        "${source.tableName} • ${source.phoneColumn}"
                                    }) + " • ${source.fileSizeBytes / (1024L * 1024L)} MB$archiveLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = source.enabled, onCheckedChange = { onToggleExternalSource(source.id, it) })
                        }
                        val phoneIndexLabel = when (source.indexingState) {
                            "NOT_REQUIRED" -> "غير مطلوب • مستكشف شامل للقراءة فقط"
                            "READY", "AUXILIARY_READY" -> "جاهز"
                            "INDEX_REQUIRED" -> "يتطلب بناء فهرس"
                            "AUXILIARY_INDEXING" -> "جارٍ البناء"
                            "AUXILIARY_FAILED", "SEARCH_FAILED" -> "تعذر الإكمال"
                            "LOCKED_NEEDS_UNLOCK" -> "متوقف مؤقتاً؛ يلزم فتح القاعدة المشفرة"
                            else -> source.indexingState
                        }
                        Text(
                            (if (source.encrypted) "قاعدة مشفرة" else "قاعدة غير مشفرة") +
                                " • فهرس الأرقام: $phoneIndexLabel" +
                                (source.lastError?.let { " • $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (source.indexingState == "LOCKED_NEEDS_UNLOCK" || source.indexingState == "AUXILIARY_FAILED") {
                                MaterialTheme.colorScheme.error
                            } else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val nameIndexLabel = when (source.nameIndexState) {
                            "NOT_REQUIRED" -> "غير مطلوب"
                            "PENDING" -> "بانتظار البدء"
                            "REQUESTED" -> "مطلوب"
                            "BUILDING" -> "جارٍ البناء"
                            "READY" -> "جاهز"
                            "NATIVE_READY" -> "بحث مباشر بفهرس القاعدة"
                            "NO_NATIVE_INDEX" -> "لا يوجد فهرس أسماء أصلي؛ البحث بالاسم غير متاح"
                            "FAILED" -> "فشل"
                            "LOCKED_NEEDS_UNLOCK" -> "متوقف مؤقتاً؛ يلزم فتح القاعدة المشفرة"
                            else -> source.nameIndexState
                        }
                        Text(
                            "فهرس الأسماء: $nameIndexLabel" +
                                (source.nameIndexError?.let { " • $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (source.nameIndexState == "FAILED" || source.nameIndexState == "LOCKED_NEEDS_UNLOCK") MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (source.nameIndexState == "BUILDING" || source.nameIndexState == "READY") {
                            val nameIndexPercent = if (source.nameIndexingProgressTotal > 0L) {
                                ((source.nameIndexingProgressDone * 100L) / source.nameIndexingProgressTotal)
                                    .coerceIn(0L, 100L).toInt()
                            } else if (source.nameIndexState == "READY") 100 else 0
                            Text(
                                "تقدم فهرسة الأسماء: $nameIndexPercent% " +
                                    "(${source.nameIndexingProgressDone} / ${source.nameIndexingProgressTotal} صف)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (source.nameIndexState == "READY" || source.nameIndexingProgressTotal > 0L) {
                                LinearProgressIndicator(
                                    progress = { nameIndexPercent / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                        when (source.statisticsState) {
                            "READY" -> Text(
                                "الإحصاءات: ${source.sourceRowCount} صف • ${source.nonEmptyNameCount} صفًا به اسم • ${source.nonEmptyPhoneCount} خانة رقم ممتلئة عبر الأعمدة المحددة",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            "MAPPING_STATS_UNAVAILABLE" -> Text(
                                "إحصاءات العدد غير متاحة لهذا النوع من ربط الجداول؛ لم يُجرَ مسح شامل لتجنب تحميل القاعدة.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            "FAILED" -> Text(
                                "تعذر حساب إحصاءات المصدر. افتح القاعدة المشفرة إن كانت مشفرة، أو أعد المحاولة.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            else -> Text(
                                if (source.statisticsState == "CALCULATING") "جارٍ حساب الإحصاءات من قراءة القاعدة مرة واحدة..." else "إحصاءات المصدر بانتظار الحساب.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (source.indexingState == "AUXILIARY_INDEXING" || source.indexingState == "AUXILIARY_READY") {
                            val indexPercent = if (source.indexingProgressTotal > 0L) ((source.indexingProgressDone * 100L) / source.indexingProgressTotal).coerceIn(0L, 100L).toInt() else 0
                            Text("تقدم الفهرسة: $indexPercent% (${source.indexingProgressDone} / ${source.indexingProgressTotal} صف)", style = MaterialTheme.typography.bodySmall)
                            if (source.indexingProgressTotal > 0L) LinearProgressIndicator(progress = { indexPercent / 100f }, modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (source.encrypted) OutlinedButton(onClick = { unlockSource = source; unlockPassword = ""; unlockError = null }) { Text("فتح القاعدة المشفرة") }
                            if (isOwner) {
                                OutlinedButton(onClick = { onDeleteExternalSource(source.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = null)
                                    Text("حذف")
                                }
                            }
                        }
                    }
                }
            }
        }
        if (visibleImportedSources.isEmpty() && visibleExternalSqliteSources.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyStateCard(
                    icon = Icons.Filled.FolderOpen,
                    title = if (isOwner) "لا توجد ملفات أو قواعد مستوردة" else "لا توجد قواعد SQLite مرتبطة",
                    subtitle = if (isOwner) {
                        "ستظهر هنا جميع ملفات Excel و CSV و VCF وقواعد SQLite مع تفاصيل التتبع لكل مصدر."
                    } else {
                        "اربط قاعدة SQLite خارجية من شاشة ربط قاعدة SQLite لتظهر هنا."
                    }
                )
            }
        } else {
            if (visibleImportedSources.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    DaleelSectionHeader(
                        title = "ملفات الاستيراد",
                        subtitle = "ملفات Excel وCSV وVCF ومعلومات السجلات ومصادرها"
                    )
                }
            }
            items(visibleImportedSources, key = { it.id }) { src ->
                Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        modifier = Modifier.testTag("import_source_card_${src.id}"),
                    
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(src.fileName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${src.sourceType} • ${src.sheetOrTableCount} أوراق/جداول • ${src.totalRecordsImported} سجل",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onDeleteSource(src.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "حذف المصدر", tint = MaterialTheme.colorScheme.error)
                            }
                        }

                        Text(
                            text = "صالح: ${src.validPhoneCount} | غير صالح: ${src.invalidPhoneCount} | بدون رقم: ${src.nameOnlyCount}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "تاريخ الاستيراد: ${ArabicFormatters.formatTimestamp(src.importedAt)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedButton(
                            onClick = {
                                if (inspectedSourceId == src.id) {
                                    inspectedSourceId = null
                                } else {
                                    inspectedSourceId = src.id
                                    onSelectSource(src.id)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (inspectedSourceId == src.id) "إخفاء سجلات المصدر" else "عرض سجلات هذا المصدر")
                        }

                        if (inspectedSourceId == src.id) {
                            selectedSourceEntries.take(25).forEach { item ->
                                Text(
                                    text = "• ${item.entry.rawName.ifBlank { "بدون اسم" }} — ${item.entry.rawPhone.ifBlank { "بدون رقم" }} (${item.entry.sheetOrTableName}:${item.entry.rowNumber})",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    DaleelLazyGridScrollbar(
        gridState = sourcesGridState,
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
    )
    }

    if (showSourcesDateRangePicker) {
        SourcesDateRangePickerDialog(
            initialStartDateMillis = sourceStartDateMillis,
            initialEndDateMillis = sourceEndDateMillis,
            onDismiss = { showSourcesDateRangePicker = false },
            onConfirm = { startDate, endDate ->
                sourceStartDateMillis = startDate
                sourceEndDateMillis = endDate
                showSourcesDateRangePicker = false
            }
        )
    }
    if (unlockSource != null) {
        ModalBottomSheet(
            onDismissRequest = { unlockSource = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(modifier = Modifier.fillMaxWidth().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("فتح قاعدة SQLite المشفرة", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(unlockSource?.displayName.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(shape = DaleelShapes.large, value = unlockPassword, onValueChange = { unlockPassword = it; unlockError = null }, label = { Text("كلمة مرور قاعدة البيانات") }, singleLine = true, isError = unlockError != null, modifier = Modifier.fillMaxWidth(),
                    keyboardActions = rememberKeyboardDismissActions(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                unlockError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { unlockSource = null }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(onClick = {
                        val selected = unlockSource ?: return@Button
                        onUnlockExternalSource(selected.id, unlockPassword) { error ->
                            unlockError = error
                            if (error == null) unlockSource = null else hapticFeedback.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        }
                    }, modifier = Modifier.weight(1f)) { Text("فتح") }
                }
            }
        }
    }
}

@Composable
fun InvalidNumbersScreen(    invalidEntries: List<DirectoryEntryWithDetails>,
    categories: List<CategoryWithCount>,
    onEditEntry: (DirectoryEntryEntity, String, String, Long?) -> Unit,
    onDeleteEntry: (Long) -> Unit
) {
    var editing by remember { mutableStateOf<DirectoryEntryEntity?>(null) }

    val invalidGridState = rememberLazyGridState()
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 280.dp),
        state = invalidGridState,
        modifier = Modifier.fillMaxSize().testTag("invalid_numbers_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (invalidEntries.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyStateCard(
                    icon = Icons.Filled.ErrorOutline,
                    title = "لا توجد أرقام غير صالحة أو غامضة",
                    subtitle = "تظهر هنا أي أرقام لم يجتز التحقق منها عبر libphonenumber ليراجعها المالك دون دمج غير موثوق."
                )
            }
        } else {
            items(invalidEntries, key = { it.entry.id }) { item ->
                val e = item.entry
                val reasonLabel = runCatching { PhoneValidationStatus.valueOf(e.phoneValidationReason).arabicLabel }
                    .getOrDefault(e.phoneValidationReason)
                Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(e.rawName.ifBlank { "بدون اسم" }, fontWeight = FontWeight.Bold)
                            Text(e.rawPhone, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                            Text("السبب: $reasonLabel • ${item.sourceFileName} (${e.sheetOrTableName}:${e.rowNumber})", style = MaterialTheme.typography.bodySmall)
                        }
                        Row {
                            IconButton(onClick = { editing = e }) {
                                Icon(Icons.Filled.Edit, contentDescription = "تصحيح الرقم")
                            }
                            IconButton(onClick = { onDeleteEntry(e.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
    DaleelLazyGridScrollbar(
        gridState = invalidGridState,
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
    )
    }

    editing?.let { entry ->
        EntryEditorDialog(
            title = "تصحيح الرقم غير الصالح",
            initialName = entry.rawName,
            initialPhone = entry.rawPhone,
            initialCategoryId = entry.categoryId,
            categories = categories,
            onDismiss = { editing = null },
            onSave = { name, phone, catId ->
                editing = null
                onEditEntry(entry, name, phone, catId)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExceptionsScreen(
    exceptions: List<ExceptionNumberEntity>,
    onAddException: (String, String, Boolean) -> Unit,
    onDeleteException: (Long) -> Unit
) {
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }, modifier = Modifier.padding(bottom = 88.dp).testTag("add_exception_fab")) {
                Icon(Icons.Filled.Add, contentDescription = "إضافة استثناء")
            }
        }
    ) { padding ->
        val exceptionsGridState = rememberLazyGridState()
        Box(Modifier.fillMaxSize().padding(padding)) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 280.dp),
            state = exceptionsGridState,
            modifier = Modifier.fillMaxSize().testTag("exceptions_screen"),
            contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (exceptions.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyStateCard(
                        icon = Icons.Filled.Block,
                        title = "قائمة الاستثناءات فارغة",
                        subtitle = "الأرقام المضافة هنا تُستثنى من إظهار نافذة كشف الهوية عند الاتصال."
                    )
                }
            } else {
                items(exceptions, key = { it.id }) { ex ->
                    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ex.rawPhone, fontWeight = FontWeight.Bold)
                                Text(ex.label.ifBlank { "استثناء" }, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = if (ex.suppressCallerPopup) "كتم نافذة كشف المتصل مفعّل" else "مراقبة فقط",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = { onDeleteException(ex.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "حذف الاستثناء", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        DaleelLazyGridScrollbar(
            gridState = exceptionsGridState,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
        )
        }
    }

    if (showAdd) {
        var phone by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        var suppress by remember { mutableStateOf(true) }
        ModalBottomSheet(
            onDismissRequest = { showAdd = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(modifier = Modifier.fillMaxWidth().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("إضافة رقم إلى الاستثناءات", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                OutlinedTextField(shape = DaleelShapes.large, value = phone, onValueChange = { phone = it }, label = { Text("رقم الهاتف") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done), singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardActions = rememberKeyboardDismissActions()
)
                OutlinedTextField(shape = DaleelShapes.large, value = label, onValueChange = { label = it }, label = { Text("الوصف / السبب") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardActions = rememberKeyboardDismissActions(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = suppress, onCheckedChange = { suppress = it }); Text("عدم إظهار نافذة كشف الهوية لهذا الرقم") }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { showAdd = false }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(enabled = phone.isNotBlank(), onClick = { showAdd = false; onAddException(phone, label, suppress) }, modifier = Modifier.weight(1f)) { Text("حفظ") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    categories: List<CategoryWithCount>,
    onCreateCategory: (String, String, String) -> Unit,
    onUpdateCategory: (CategoryEntity) -> Unit,
    onDeleteCategory: (Long) -> Unit
) {
    var showCreate by remember { mutableStateOf(false) }
    var editingCat by remember { mutableStateOf<CategoryWithCount?>(null) }
    val categoryPrimaryColor = MaterialTheme.colorScheme.primary
    val defaultCategoryColorHex = remember(categoryPrimaryColor) {
        "#%06X".format(0xFFFFFF and categoryPrimaryColor.toArgb())
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreate = true },
                modifier = Modifier.padding(bottom = 88.dp).testTag("add_category_fab")
            ) {
                Icon(Icons.Filled.Add, contentDescription = "تصنيف جديد")
            }
        }
    ) { padding ->
        val categoriesGridState = rememberLazyGridState()
        Box(Modifier.fillMaxSize().padding(padding)) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 280.dp),
            state = categoriesGridState,
            modifier = Modifier.fillMaxSize().testTag("categories_screen"),
            contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (categories.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyStateCard(
                        icon = Icons.Filled.Category,
                        title = "لا توجد تصنيفات",
                        subtitle = "أنشئ تصنيفات مثل أفراد، شركات، مؤسسات، جهات أخرى."
                    )
                }
            } else {
                items(categories, key = { it.id }) { cat ->
                    Card(
        shape = DaleelShapes.large,
        border = daleelCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cat.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("${cat.entryCount} سجل مسند", style = MaterialTheme.typography.bodySmall)
                            }
                            Row {
                                IconButton(onClick = { editingCat = cat }) {
                                    Icon(Icons.Filled.Edit, contentDescription = "تعديل التصنيف")
                                }
                                IconButton(onClick = { onDeleteCategory(cat.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "حذف التصنيف", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
        DaleelLazyGridScrollbar(
            gridState = categoriesGridState,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
        )
        }
    }

    if (showCreate) {
        var name by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { showCreate = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(modifier = Modifier.fillMaxWidth().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("إنشاء تصنيف جديد", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                OutlinedTextField(shape = DaleelShapes.large, value = name, onValueChange = { name = it }, label = { Text("اسم التصنيف") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardActions = rememberKeyboardDismissActions(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { showCreate = false }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(enabled = name.isNotBlank(), onClick = { showCreate = false; onCreateCategory(name, defaultCategoryColorHex, "label") }, modifier = Modifier.weight(1f)) { Text("إنشاء") }
                }
            }
        }
    }

    editingCat?.let { cat ->
        var name by remember { mutableStateOf(cat.name) }
        ModalBottomSheet(
            onDismissRequest = { editingCat = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(modifier = Modifier.fillMaxWidth().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("تعديل التصنيف", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                OutlinedTextField(shape = DaleelShapes.large, value = name, onValueChange = { name = it }, label = { Text("اسم التصنيف") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardActions = rememberKeyboardDismissActions(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { editingCat = null }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(enabled = name.isNotBlank(), onClick = {
                        editingCat = null
                        onUpdateCategory(CategoryEntity(id = cat.id, name = name.trim(), colorHex = cat.colorHex, iconName = cat.iconName, isDefault = cat.isDefault))
                    }, modifier = Modifier.weight(1f)) { Text("حفظ") }
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesDateRangePickerDialog(
    initialStartDateMillis: Long?,
    initialEndDateMillis: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long, Long) -> Unit
) {
    val pickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialStartDateMillis,
        initialSelectedEndDateMillis = initialEndDateMillis
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = pickerState.selectedStartDateMillis != null, onClick = {
                val start = pickerState.selectedStartDateMillis ?: return@TextButton
                onConfirm(start, pickerState.selectedEndDateMillis ?: start)
            }) { Text("تطبيق") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    ) {
        Column(Modifier.testTag("manage_sources_date_picker")) {
            Text(
                "تصفية المصادر حسب تاريخ الإضافة",
                Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                style = MaterialTheme.typography.titleMedium
            )
            DateRangePicker(state = pickerState, showModeToggle = false, modifier = Modifier.heightIn(max = 560.dp))
        }
    }
}

/** Converts UTC-midnight picker values into the device's local calendar-day boundaries. */
private fun sourcesPickerDayBoundary(utcMidnightMillis: Long, endOfDay: Boolean): Long {
    val pickedDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = utcMidnightMillis
    }
    return Calendar.getInstance().apply {
        clear()
        set(pickedDate.get(Calendar.YEAR), pickedDate.get(Calendar.MONTH), pickedDate.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        if (endOfDay) {
            add(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MILLISECOND, -1)
        }
    }.timeInMillis
}
