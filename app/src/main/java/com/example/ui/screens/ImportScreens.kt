package com.example.ui.screens

import androidx.compose.ui.text.input.ImeAction

import com.example.ui.components.rememberKeyboardDismissActions

import com.example.ui.theme.DaleelShapes
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dataset
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.domain.importer.ImportPreviewSummary
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.ReimportDiffReport
import com.example.domain.importer.SheetColumnMapping
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteTableInfo
import com.example.domain.importer.SqliteDbImporter
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.components.DaleelLazyListScrollbar
import com.example.ui.viewmodel.DatabaseImportUiState
import com.example.ui.viewmodel.SpreadsheetImportUiState
import com.example.ui.viewmodel.FolderSheetClassification
import com.example.domain.importer.SheetContentType

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImportSpreadsheetScreen(
    state: SpreadsheetImportUiState,
    onFilesPicked: (List<Uri>) -> Unit,
    onFolderPicked: (Uri) -> Unit,
    onUpdateMapping: (SheetColumnMapping) -> Unit,
    onGeneratePreview: () -> Unit,
    onCommitImportWithPin: () -> Unit,
    onApplyReimportWithPin: (Boolean, Boolean, Boolean) -> Unit,
    onCancelImport: () -> Unit,
    onReset: () -> Unit,
    onUpdateFolderSource: (Int, String?, Boolean?) -> Unit = { _, _, _ -> },
    onFolderOwnerLevelChange: (Int) -> Unit = {},
    onSelectFolderOwnerGroup: (String) -> Unit = {},
    onUpdateFolderOwnerGroup: (String, String) -> Unit = { _, _ -> },
    onContinueFolderScan: () -> Unit = {}
) {
    val filesPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) onFilesPicked(uris) }
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) onFolderPicked(uri) }

    var applyAdd by remember { mutableStateOf(true) }
    var applyMod by remember { mutableStateOf(true) }
    var applyDel by remember { mutableStateOf(false) }
    val sheetGroups = remember(state.sheets, state.sheetClassifications) {
        state.sheets.groupBy { sheet ->
            val template = com.example.domain.importer.SpreadsheetTemplateIdentity.key(
                sheet.headers,
                sheet.hasHeaderRow
            ) ?: "individual:${sheet.name}"
            val type = state.sheetClassifications.firstOrNull { it.sheetName == sheet.name }?.type
                ?: SheetContentType.UNCERTAIN
            template + "|" + type.name
        }.values.map { group -> group.first() to group.size }
    }

    val spreadsheetListState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = spreadsheetListState,
        modifier = Modifier.fillMaxSize().testTag("spreadsheet_import_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            DaleelSectionHeader(
                title = "استيراد ملفات الدليل",
                subtitle = "اختر ملفات Excel أو CSV أو VCF، أو حدد مجلداً كاملاً"
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("spreadsheet_import_source_card"),
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.TableChart, contentDescription = null)
                        Text(
                            text = "استيراد Excel و CSV و VCF",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "يقرأ أوراق العمل والأعمدة المحددة، ويحفظ أرقام الهاتف بصيغتها الأصلية كما وردت في الملف. عند البحث تُزال المسافات والشرطات والأقواس من قيمة المطابقة فقط، دون تغيير البيانات المحفوظة. كما تُقارن الملفات بمحتواها لا بأسمائها.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "يمكن تحديد عدة ملفات في عملية واحدة، أو اختيار مجلد كامل بما في ذلك المجلدات الفرعية.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                filesPickerLauncher.launch(
                                    arrayOf(
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "application/vnd.ms-excel",
                                        "application/vnd.ms-excel.sheet.macroEnabled.12"
                                    )
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_spreadsheet_button")
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null)
                            Spacer(Modifier.size(4.dp))
                            Text("ملفات متعددة")
                        }
                        OutlinedButton(
                            onClick = { folderPickerLauncher.launch(null) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null)
                            Spacer(Modifier.size(4.dp))
                            Text("اختيار مجلد")
                        }
                    }
                    if (state.fileName != null) {
                        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
                            Text("مجموعة جديدة")
                        }
                    }
                }
            }
        }

        if ((state.stagedSources.isNotEmpty() || state.excludedFilesCount > 0 ||
                state.sheetClassifications.isNotEmpty() || state.folderScanIssues.isNotEmpty()) &&
            !state.isImporting
        ) {
            item {
                Card(Modifier.fillMaxWidth().testTag("folder_import_discovery_summary"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val accepted = state.sheetClassifications.count { it.type == SheetContentType.CONTACTS }
                        val uncertain = state.sheetClassifications.count { it.type == SheetContentType.UNCERTAIN }
                        val rejected = state.excludedSheetsCount
                        Text("اكتشاف ملفات دليل الهاتف", fontWeight = FontWeight.Bold)
                        Text("ملفات قابلة للاستيراد: ${state.stagedSources.size}")
                        Text("أوراق دليل الهاتف: $accepted — للمراجعة: $uncertain — رسائل/مكالمات مستبعدة: $rejected")
                        Text("ملفات متعذرة أو غير مدعومة: ${state.excludedFilesCount}")
                        if (state.isFolderImport && state.folderOwnerGroups.isNotEmpty()) {
                            Text("مستوى استخراج اسم صاحب التفريغ", fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(
                                    0 to "تلقائي ذكي",
                                    1 to "المجلدات المباشرة (1)",
                                    2 to "المستوى الثاني (2)"
                                ).forEach { (level, label) ->
                                    FilterChip(
                                        selected = state.folderOwnerLevel == level,
                                        onClick = { onFolderOwnerLevelChange(level) },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("folder_owner_level_$level")
                                    )
                                }
                            }
                            Text("الأسماء التي ستُعتمد — اضغط اسماً لتعديله وتطبيقه على كل ملفاته:",
                                style = MaterialTheme.typography.bodySmall)
                            val ownerNameCounts = state.folderOwnerGroups.groupingBy { it.ownerName.trim() }.eachCount()
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                state.folderOwnerGroups.forEach { group ->
                                    val duplicateName = (ownerNameCounts[group.ownerName.trim()] ?: 0) > 1
                                    val label = if (duplicateName) {
                                        "${group.ownerName} • ${group.contextLabel} • ${group.fileCount}"
                                    } else "${group.ownerName} • ${group.fileCount}"
                                    FilterChip(
                                        selected = state.selectedFolderOwnerKey == group.key,
                                        onClick = { onSelectFolderOwnerGroup(group.key) },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("folder_owner_group_${group.key.hashCode()}")
                                    )
                                }
                            }
                            state.folderOwnerGroups.firstOrNull { it.key == state.selectedFolderOwnerKey }?.let { group ->
                                OutlinedTextField(
                                    value = group.ownerName,
                                    onValueChange = { onUpdateFolderOwnerGroup(group.key, it) },
                                    singleLine = true,
                                    label = { Text("اسم الأرشيف المعتمد") },
                                    supportingText = { Text("سيُطبّق الاسم على جميع الملفات داخل «${group.folderName}» وتفرعاته.") },
                                    modifier = Modifier.fillMaxWidth().testTag("folder_owner_group_name")
                                )
                            }
                        }
                        if (state.hasMoreFolderFiles) {
                            Text("لم يكتمل مسح المجلد بعد؛ تابع الدفعة التالية قبل تنفيذ الاستيراد.")
                        }
                    }
                }
            }
            itemsIndexed(state.stagedSources, key = { _, source -> source.order }) { _, source ->
                var owner by remember(source.order, source.ownerName) { mutableStateOf(source.ownerName) }
                Card(Modifier.fillMaxWidth().testTag("folder_source_${source.order}"),
                    colors = CardDefaults.cardColors(containerColor = if (source.included)
                        MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = source.included,
                                onCheckedChange = { onUpdateFolderSource(source.order, null, it) })
                            Text("تضمين الملف", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedTextField(value = owner,
                            onValueChange = { owner = it; onUpdateFolderSource(source.order, it, null) },
                            label = { Text("اسم صاحب التفريغ / المصدر") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("folder_owner_${source.order}"))
                        Text(source.fileName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        Text((source.pathSegments + source.fileName).joinToString(" / "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("السجلات المكتشفة: ${source.recordCount}", style = MaterialTheme.typography.labelMedium)
                        if (source.sampleRows.isNotEmpty()) {
                            Text("عينة تأكيدية", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            source.sampleRows.take(2).forEachIndexed { rowIndex, row ->
                                Text((rowIndex + 1).toString() + ". " + row.joinToString(" | "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            if (!state.isImporting && state.folderScanIssues.isNotEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("أسباب التجاوز أو تعذر القراءة", fontWeight = FontWeight.Bold)
                            state.folderScanIssues.take(30).forEach { reason ->
                                Text("• " + reason, style = MaterialTheme.typography.bodySmall)
                            }
                            if (state.folderScanIssues.size > 30) {
                                Text("وتوجد أسباب أخرى غير معروضة.", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            if (state.hasMoreFolderFiles) {
                item {
                    OutlinedButton(
                        onClick = onContinueFolderScan,
                        enabled = !state.isLoading,
                        modifier = Modifier.fillMaxWidth().testTag("continue_folder_scan_button")
                    ) {
                        Text("متابعة مسح بقية المجلد")
                    }
                }
            }
        }

        if (state.isLoading) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("جاري تحليل الملف واكتشاف الأعمدة...", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        state.errorMessage?.let { err ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(
                        text = err,
                        modifier = Modifier.padding(14.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        state.infoMessage?.let { info ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null)
                        Text(info)
                    }
                }
            }
        }

        if (state.isImporting) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val hasKnownTotal = state.importProgressTotal > 0
                        val progress = if (hasKnownTotal) {
                            (state.importProgressDone.toFloat() / state.importProgressTotal.toFloat())
                                .coerceIn(0f, 1f)
                        } else null
                        Text(
                            text = if (hasKnownTotal) {
                                "تقدم استيراد الملفات: ${state.importProgressDone} / ${state.importProgressTotal}"
                            } else {
                                "جارٍ تجهيز ملفات الاستيراد..."
                            },
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (progress != null) "اكتمل ${(progress * 100).toInt()}٪" else "جارٍ تحديد إجمالي الملفات",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                if (hasKnownTotal) "ملفات" else "تحضير",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        OutlinedButton(
                            onClick = onCancelImport,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Cancel, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("إلغاء العملية والتراجع الكامل")
                        }
                    }
                }
            }
        }

        if (state.fileName != null && state.sheets.isNotEmpty() && !state.isImporting) {
            item {
                Text(
                    text = "الدفعة: ${state.fileName} (${state.sourceType?.arabicLabel.orEmpty()}) — ${state.sheets.size} ورقة ضمن ${sheetGroups.size} نماذج",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            itemsIndexed(sheetGroups, key = { _, group -> group.first.name }) { index, (sheet, matchingCount) ->
                val mapping = state.mappings.firstOrNull { it.sheetOrTableName == sheet.name }
                if (mapping != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "${index + 1}.",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Box(Modifier.weight(1f)) {
                            SheetMappingCard(
                                sheet = sheet,
                                mapping = mapping,
                                matchingSheetsCount = matchingCount,
                                classification = state.sheetClassifications.firstOrNull {
                                    it.sheetName == sheet.name
                                },
                                onMappingChange = onUpdateMapping
                            )
                        }
                    }
                }
            }

            if (state.isFolderImport) {
                val confirmedContacts = state.mappings.any { mapping ->
                    mapping.include && state.sheetClassifications.firstOrNull {
                        it.sheetName == mapping.sheetOrTableName
                    }?.type in setOf(SheetContentType.CONTACTS, SheetContentType.UNCERTAIN)
                }
                if (confirmedContacts && !state.hasMoreFolderFiles &&
                    state.stagedSources.any { it.included }
                ) {
                    item {
                        Button(
                            onClick = onCommitImportWithPin,
                            enabled = !state.isLoading,
                            modifier = Modifier.fillMaxWidth().testTag("direct_folder_import_button")
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("تنفيذ الاستيراد مباشرة")
                        }
                        Text(
                            "سيُطلب رمز المالك قبل الحفظ، وستُعاد مراجعة بصمة كل ملف وتصنيفه داخل مهمة الاستيراد.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                item {
                    Button(
                        onClick = onGeneratePreview,
                        modifier = Modifier.fillMaxWidth().testTag("preview_spreadsheet_button")
                    ) {
                        Icon(Icons.Filled.Preview, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text("معاينة قبل الاستيراد")
                    }
                }
            }
        }

        state.previewSummary?.let { preview ->
            item {
                ImportPreviewCard(summary = preview)
            }

            if (state.reimportDiff != null) {
                item {
                    ReimportDiffCard(
                        diff = state.reimportDiff,
                        applyAdd = applyAdd,
                        applyMod = applyMod,
                        applyDel = applyDel,
                        onToggleAdd = { applyAdd = it },
                        onToggleMod = { applyMod = it },
                        onToggleDel = { applyDel = it },
                        onApplyApproved = { onApplyReimportWithPin(applyAdd, applyMod, applyDel) },
                        onImportAsIndependentCopy = onCommitImportWithPin
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onCommitImportWithPin,
                            enabled = preview.totalDetectedRecords > 0,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("commit_spreadsheet_button")
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("تنفيذ الاستيراد")
                        }
                        OutlinedButton(
                            onClick = onReset,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("إلغاء")
                        }
                    }
                }
            }
        }
    }
    DaleelLazyListScrollbar(
        listState = spreadsheetListState,
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
    )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SheetMappingCard(
    sheet: ParsedSheetTable,
    mapping: SheetColumnMapping,
    matchingSheetsCount: Int,
    classification: FolderSheetClassification? = null,
    onMappingChange: (SheetColumnMapping) -> Unit
) {
    var nameDropdownExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "الورقة: ${sheet.name}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${sheet.sourceRowCount} صف • ${sheet.headers.size} أعمدة" +
                            if (matchingSheetsCount > 1) " • ينطبق على $matchingSheetsCount جداول مطابقة" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = mapping.include,
                    onCheckedChange = { onMappingChange(mapping.copy(include = it)) }
                )
            }

            classification?.let { decision ->
                val label = when (decision.type) {
                    SheetContentType.CONTACTS -> "دليل هاتف مؤكد"
                    SheetContentType.SMS -> "رسائل SMS مستبعدة"
                    SheetContentType.CALL_LOG -> "سجل مكالمات مستبعد"
                    SheetContentType.UNCERTAIN -> "غير محسوم — يحتاج تأكيدك"
                }
                Text(
                    label + " (" + decision.confidencePercent + "%)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = when (decision.type) {
                        SheetContentType.CONTACTS -> MaterialTheme.colorScheme.primary
                        SheetContentType.UNCERTAIN -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.error
                    }
                )
                decision.evidence.forEach { reason ->
                    Text("• " + reason, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (mapping.include) {
                Text(
                    if (mapping.hasHeaderRow) "تم اكتشاف صف العناوين تلقائياً بعد الصفوف التمهيدية."
                    else "لم يُكتشف صف عناوين؛ عُيّنت الأعمدة حسب محتواها.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                ExposedDropdownMenuBox(
                    expanded = nameDropdownExpanded,
                    onExpandedChange = { nameDropdownExpanded = !nameDropdownExpanded }
                ) {
                    val selectedNameHeader = mapping.nameColumnIndex
                        ?.let { sheet.headers.getOrNull(it) } ?: "بدون عمود اسم"
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = selectedNameHeader,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("عمود الاسم") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = nameDropdownExpanded) },
                        modifier = Modifier
                            .menuAnchor(androidx.compose.material3.ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    ,
                        keyboardActions = rememberKeyboardDismissActions(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                    ExposedDropdownMenu(
                        expanded = nameDropdownExpanded,
                        onDismissRequest = { nameDropdownExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("بدون عمود اسم") },
                            onClick = {
                                onMappingChange(mapping.copy(nameColumnIndex = null))
                                nameDropdownExpanded = false
                            }
                        )
                        sheet.headers.forEachIndexed { idx, header ->
                            DropdownMenuItem(
                                text = { Text("${idx + 1}. $header") },
                                onClick = {
                                    onMappingChange(mapping.copy(nameColumnIndex = idx))
                                    nameDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                Text(
                    text = "أعمدة الأرقام (يمكن اختيار أكثر من عمود):",
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    sheet.headers.forEachIndexed { idx, header ->
                        val selected = idx in mapping.phoneColumnIndices
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = if (selected) {
                                    mapping.phoneColumnIndices - idx
                                } else {
                                    (mapping.phoneColumnIndices + idx).distinct()
                                }
                                onMappingChange(mapping.copy(phoneColumnIndices = next))
                            },
                            label = { Text(header) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImportDatabaseScreen(
    state: DatabaseImportUiState,
    onPickDatabase: (Uri) -> Unit,
    onSubmitPassphrase: (String) -> Unit,
    onUpdateMapping: (SqliteMappingConfig) -> Unit,
    onGeneratePreview: (String?) -> Unit,
    onCommitImportWithPin: () -> Unit,
    onRegisterExternalSource: (Boolean) -> Unit,
    onApplyReimportWithPin: (Boolean, Boolean, Boolean) -> Unit,
    onCancelImport: () -> Unit,
    onReset: () -> Unit,
    externalOnly: Boolean = false,
    onPickDatabases: (List<Uri>) -> Unit = {},
    onPickDatabaseFolder: (Uri) -> Unit = {},
    onGenerateSchemaReport: (Uri, (String) -> Unit) -> Unit = { _, _ -> }
) {
    // Keep Compose state declarations before callbacks that capture them.
    var dbPassphrase by remember { mutableStateOf("") }
    var applyAdd by remember { mutableStateOf(true) }
    var applyMod by remember { mutableStateOf(true) }
    var applyDel by remember { mutableStateOf(false) }
    var rememberExternalPassphrase by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val schemaReportPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onGenerateSchemaReport(uri) { report ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("SQLite schema report", report))
                    Toast.makeText(context, "تم نسخ تقرير هيكل قاعدة البيانات", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "تعذر الوصول إلى الحافظة لنسخ التقرير.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            rememberExternalPassphrase = false
            dbPassphrase = ""
            onPickDatabase(uri)
        }
    }
    val multiplePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            rememberExternalPassphrase = false
            dbPassphrase = ""
            onPickDatabases(uris)
        }
    }
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            rememberExternalPassphrase = false
            dbPassphrase = ""
            onPickDatabaseFolder(uri)
        }
    }

    val databaseListState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = databaseListState,
        modifier = Modifier.fillMaxSize().testTag("sqlite_import_screen"),
        contentPadding = PaddingValues(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            DaleelSectionHeader(
                title = if (externalOnly) "ربط قاعدة SQLite خارجية" else "استيراد قاعدة بيانات SQLite",
                subtitle = if (externalOnly) {
                    "اربط القاعدة للبحث كما هي، دون نقل سجلاتها إلى قاعدة التطبيق."
                } else {
                    "فحص الجداول ثم اختيار الربط أو الاستيراد مع الحفاظ على بنية المصدر"
                }
            )
        }

        if (externalOnly) {
            item {
                Text(
                    "صلاحية المستخدم العادي تتيح ربط قواعد SQLite الخارجية والبحث فيها فقط. الاستيراد إلى الدليل الداخلي وتعديل السجلات يظلان من صلاحيات المدير.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("sqlite_import_source_card"),
                shape = MaterialTheme.shapes.extraLarge,
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.Dataset, contentDescription = null)
                        Text(
                            text = if (externalOnly) "اختيار قاعدة SQLite للربط (.db أو .sqlite أو .sqlite3 أو ZIP أو RAR)" else "استيراد قواعد بيانات SQLite (.db أو .sqlite أو .sqlite3 أو ZIP أو RAR)",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "يفحص الجداول والأعمدة والعلاقات للقراءة فقط. للحفاظ على قاعدة DB ببنيتها وسجلاتها دون تحويل أو تطبيع، استخدم الربط الخارجي؛ وهو الخيار الموصى به للقواعد الكبيرة لأنه لا ينسخ الصفوف إلى قاعدة التطبيق.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { pickerLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_sqlite_button")
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("اختيار DB أو ZIP أو RAR")
                        }
                        if (state.fileName != null || state.needsPassphrase) {
                            OutlinedButton(onClick = {
                                dbPassphrase = ""
                                rememberExternalPassphrase = false
                                onReset()
                            }) {
                                Text("إعادة تعيين")
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { multiplePickerLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f).testTag("pick_sqlite_multiple_button")
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null)
                            Spacer(Modifier.size(4.dp))
                            Text("قواعد متعددة")
                        }
                        OutlinedButton(
                            onClick = { folderPickerLauncher.launch(null) },
                            modifier = Modifier.weight(1f).testTag("pick_sqlite_folder_button")
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null)
                            Spacer(Modifier.size(4.dp))
                            Text("مجلد قواعد")
                        }
                    }
                    OutlinedButton(
                        onClick = { schemaReportPickerLauncher.launch(arrayOf("*/*")) },
                        enabled = !state.isLoading,
                        modifier = Modifier.fillMaxWidth().testTag("sqlite_schema_report_copy_button")
                    ) {
                        Icon(Icons.Filled.Dataset, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text("تقرير هيكل القاعدة (بدون فك الضغط الكامل)")
                    }
                }
            }
        }

        if (state.isLoading) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }

        state.errorMessage?.let { err ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(err, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }

        state.infoMessage?.let { info ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Text(info, modifier = Modifier.padding(14.dp))
                }
            }
        }

        if (state.copyElapsedMs > 0L || state.inspectionElapsedMs > 0L || state.registrationElapsedMs > 0L) {
            item {
                Text(
                    "الأزمنة: النسخ ${state.copyElapsedMs} ms • فحص السكيمة ${state.inspectionElapsedMs} ms • التسجيل ${state.registrationElapsedMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("sqlite_registration_timing")
                )
            }
        }
        if (state.batchSourceTotal > 0) {
            item {
                Text(
                    "المصادر: ${state.batchSourceCompleted}/${state.batchSourceTotal} • المسجلة ${state.batchSourceRegistered} • المتعذرة ${state.batchSourceFailures.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("sqlite_batch_registration_progress")
                )
            }
        }

        if (state.needsPassphrase) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("قاعدة البيانات مشفرة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            shape = DaleelShapes.large,
                            value = dbPassphrase,
                            onValueChange = { dbPassphrase = it },
                            label = { Text("مفتاح فك تشفير SQLCipher") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        ,
                            keyboardActions = rememberKeyboardDismissActions(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                        Button(
                            onClick = {
                                val submittedPassphrase = dbPassphrase
                                dbPassphrase = ""
                                onSubmitPassphrase(submittedPassphrase)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("فتح القاعدة للفحص")
                        }
                    }
                }
            }
        }

        if (state.tables.isNotEmpty() && !state.isImporting) {
            item {
                Text(
                    text = "الجداول المكتشفة في ${state.fileName} (${state.tables.size} جداول):",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            itemsIndexed(state.tables, key = { _, table -> table.name }) { index, table ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "${index + 1}.",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Card(
                        modifier = Modifier.weight(1f),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(table.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                when {
                                    table.estimatedRowCount >= 0L ->
                                        "حوالي ${table.estimatedRowCount} صف (تقدير سريع من فهرس SQLite)"
                                    table.rowCount >= 0 -> "${table.rowCount} صف"
                                    else -> "تعذر تقدير عدد الصفوف دون مسح كامل؛ تم تخطي المسح"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "الأعمدة: ${table.columns.joinToString("، ") { "${it.name} (${it.type.ifBlank { "TEXT" }})" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (table.foreignKeys.isNotEmpty()) {
                                Text(
                                    "العلاقات: ${table.foreignKeys.joinToString(" | ") { "${it.fromColumn} → ${it.targetTable}.${it.toColumn}" }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }


            if (SqliteDbImporter.shouldUseComprehensiveReadOnlyLink(state.tables)) {
                item {
                    SqliteComprehensiveReadOnlyLinkCard(
                        tables = state.tables,
                        encrypted = state.encryptedDatabase && !state.needsPassphrase && state.fileName != null,
                        rememberPassphrase = rememberExternalPassphrase,
                        onRememberPassphraseChange = { rememberExternalPassphrase = it },
                        onRegister = {
                            val rememberForBackground = rememberExternalPassphrase
                            rememberExternalPassphrase = false
                            dbPassphrase = ""
                            onRegisterExternalSource(rememberForBackground)
                        }
                    )
                }
            } else {
                item {
                    SqliteMappingEditorCard(
                        tables = state.tables,
                        currentConfig = state.mappingConfig,
                        onUpdateConfig = onUpdateMapping
                    )
                }

                if (state.mappingConfig?.joinMode == SqliteJoinMode.SINGLE_TABLE &&
                    !state.mappingConfig.phoneColumns.isNullOrEmpty()
                ) {
                    item {
                        if (state.encryptedDatabase && !state.needsPassphrase && state.fileName != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = rememberExternalPassphrase,
                                    onCheckedChange = { rememberExternalPassphrase = it }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("حفظ كلمة المرور لاستكمال العمل بالخلفية")
                                    Text(
                                        "اختياري: تُشفّر بمفتاح Android Keystore وتُستثنى من النسخ الاحتياطي. لا تفعّله إلا إذا أردت أن يستأنف الفهرس بعد إغلاق التطبيق أو إعادة تشغيله.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val rememberForBackground = rememberExternalPassphrase
                                rememberExternalPassphrase = false
                                dbPassphrase = ""
                                onRegisterExternalSource(rememberForBackground)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Dataset, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("ربط قاعدة DB كما هي (موصى به للقواعد الكبيرة)")
                        }
                    }
                } else {
                    item {
                        Text(
                            "الربط الخارجي المباشر متاح هنا للقواعد البسيطة؛ القواعد متعددة الجداول تُفتح عبر خيار الربط الشامل للقراءة فقط.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "قواعد SQLite الخارجية تُحفظ كما هي",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            "لن تُنسخ صفوفها إلى الدليل الداخلي، ولن يُنشأ لها أي فهرس أو ملف جانبي. استخدم «ربط قاعدة DB كما هي» لإضافتها كمصدر مستقل، ويقتصر البحث على الفهارس الأصلية الموجودة داخلها.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        if (state.isImporting) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val percent = if (state.progressTotalRows > 0L) {
                        ((state.progressDoneRows * 100L) / state.progressTotalRows).coerceIn(0L, 100L).toInt()
                    } else 0
                    Text(state.infoMessage ?: "جاري الاستيراد", fontWeight = FontWeight.Bold)
                    if (state.isIndexing) {
                        Text("اكتملت قراءة الصفوف: 100% (${state.progressTotalRows} صف). جارٍ نشر السجلات وإعادة بناء فهارس البحث والفهرس النصي.")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        Text("تقدم الاستيراد: $percent% (${state.progressDoneRows} / ${state.progressTotalRows} صف)")
                        if (state.progressTotalRows > 0L) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (!externalOnly) {
                        OutlinedButton(onClick = onCancelImport, modifier = Modifier.fillMaxWidth()) {
                            Text("إلغاء والتراجع الكامل")
                        }
                    }
                }
            }
        }

        if (!externalOnly) state.previewSummary?.let { preview ->
            item { ImportPreviewCard(summary = preview) }
            if (state.reimportDiff != null) {
                item {
                    ReimportDiffCard(
                        diff = state.reimportDiff,
                        applyAdd = applyAdd,
                        applyMod = applyMod,
                        applyDel = applyDel,
                        onToggleAdd = { applyAdd = it },
                        onToggleMod = { applyMod = it },
                        onToggleDel = { applyDel = it },
                        onApplyApproved = { onApplyReimportWithPin(applyAdd, applyMod, applyDel) },
                        onImportAsIndependentCopy = onCommitImportWithPin
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onCommitImportWithPin,
                            enabled = preview.totalDetectedRecords > 0,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("commit_sqlite_button")
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("تنفيذ الاستيراد")
                        }
                        OutlinedButton(onClick = onReset, modifier = Modifier.weight(1f)) {
                            Text("إلغاء")
                        }
                    }
                }
            }
        }
    }
    DaleelLazyListScrollbar(
        listState = databaseListState,
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
    )
    }
}

@Composable
private fun SqliteComprehensiveReadOnlyLinkCard(
    tables: List<SqliteTableInfo>,
    encrypted: Boolean,
    rememberPassphrase: Boolean,
    onRememberPassphraseChange: (Boolean) -> Unit,
    onRegister: () -> Unit
) {
    val logsDb = SqliteDbImporter.isLogsDbLayout(tables)
    val logTableSummary = listOf(
        "companys_numbers — الاسم: names • الأرقام: number, sim_numbers • المفتاح: number (PK#1) • الهوية والجهاز: imsi_number, imei_number, card_number, card_type, activation_date, activation_address, activation_state",
        "contacts_nambers — الاسم: name • الأرقام: phones • الهوية والجهاز: sim_imei, phone_serial, imsi, sim, created_at",
        "contacts_nambers2 — الاسم: name • الأرقام: phones • الهوية والجهاز: sim_imei, phone_serial, imsi, sim, created_at",
        "nambers_logs — الاسم: لا يوجد • الأرقام: search_field • الهوية والجهاز: sim_imei, phone_serial, imsi, sim, created_at",
        "search_logs — نص البحث: search_field • أعمدة الأرقام: لا يوجد • الهوية والجهاز: sim_imei, phone_serial, imsi, sim, created_at",
        "rowdata — الحسابات/الاسم: phone_accounts • أعمدة الأرقام: لا يوجد • بيانات الجهاز: phone_serial, sim_imei, sim, phone_more_data_row, created_at • المفتاح الأب: id (PK#1)",
        "sources_data — الاسم: name • الرقم: number • البيانات الإضافية: date, note",
        "sources — اسم المصدر: source • المفتاح المرجعي: source_code (PK#1 / UNIQUE)"
    )
    val knownRelations = listOf(
        "contacts_nambers.row_data_id → rowdata.id",
        "contacts_nambers2.row_data_id → rowdata.id",
        "nambers_logs.row_data_id → rowdata.id",
        "search_logs.row_data_id → rowdata.id",
        "sources_data.rource_code → sources.source_code",
        "companys_numbers.number — جدول مستقل ومفتاحه الأساسي PK#1"
    )

    Card(
        modifier = Modifier.fillMaxWidth().testTag("sqlite_comprehensive_link_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = DaleelShapes.large
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilterChip(
                selected = true,
                onClick = {},
                modifier = Modifier.testTag("sqlite_comprehensive_auto_link_chip"),
                label = { Text("ربط شامل تلقائي (جميع الجداول والعلاقات)") }
            )
            Text(
                "تم تحديد هذا الوضع تلقائياً لاكتشاف ${tables.size} جداول. ستبقى القاعدة مصدراً خارجياً للقراءة فقط.",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "لن تُنقل الصفوف إلى دليل الهاتف الداخلي، ولن يُعدّل ملف SQLite الأصلي، ولن تُنشأ فهارس أو ملفات جانبية.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("ملخص الجداول والأعمدة", fontWeight = FontWeight.Bold)
            if (logsDb) {
                logTableSummary.forEachIndexed { index, line ->
                    Text(
                        line,
                        modifier = Modifier.testTag("sqlite_comprehensive_table_summary_$index"),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text("العلاقات التي ستُكتشف تلقائياً", fontWeight = FontWeight.Bold)
                knownRelations.forEachIndexed { index, relation ->
                    Text(
                        "• $relation",
                        modifier = Modifier.testTag("sqlite_comprehensive_relation_$index"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                tables.forEach { table ->
                    Text(
                        "${table.name}: ${table.columns.joinToString { it.name }}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    table.foreignKeys.forEach { relation ->
                        Text(
                            "${table.name}.${relation.fromColumn} → ${relation.targetTable}.${relation.toColumn}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    "سيعرض المستكشف أيضاً العلاقات المستنتجة من مفاتيح *_id عندما يكون الطرف المرجعي وحيداً.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (encrypted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = rememberPassphrase,
                        onCheckedChange = onRememberPassphraseChange
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("حفظ كلمة المرور لاستكمال فتح القاعدة المشفرة")
                        Text(
                            "اختياري: تُشفّر باستخدام Android Keystore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Button(
                onClick = onRegister,
                modifier = Modifier.fillMaxWidth().testTag("sqlite_comprehensive_link_button")
            ) {
                Icon(Icons.Filled.Dataset, contentDescription = null)
                Spacer(Modifier.size(6.dp))
                Text("ربط القاعدة الخارجية للقراءة فقط")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SqliteMappingEditorCard(
    tables: List<SqliteTableInfo>,
    currentConfig: SqliteMappingConfig?,
    onUpdateConfig: (SqliteMappingConfig) -> Unit
) {
    val firstTable = tables.first()
    val unsanitizedConfig = currentConfig ?: SqliteMappingConfig(
        joinMode = SqliteJoinMode.SINGLE_TABLE,
        namesTable = firstTable.name,
        nameColumn = firstTable.suggestedNameCol ?: firstTable.columns.firstOrNull()?.name.orEmpty(),
        phonesTable = firstTable.name,
        phoneColumns = firstTable.suggestedPhoneCols
    )
    val cfg = unsanitizedConfig.copy(
        phoneColumns = unsanitizedConfig.phoneColumns.filterNot(SqliteDbImporter::isForbiddenPhoneColumnName)
    )

    val namesTableObj = tables.firstOrNull { it.name == cfg.namesTable } ?: firstTable
    val phonesTableObj = tables.firstOrNull { it.name == (cfg.phonesTable ?: cfg.namesTable) } ?: namesTableObj
    val bridgeTableObj = tables.firstOrNull { it.name == cfg.bridgeTable }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "ربط الجداول والأعمدة يدوياً أو تلقائياً",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SqliteJoinMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.joinMode == mode,
                        onClick = { onUpdateConfig(cfg.copy(joinMode = mode)) },
                        label = { Text(mode.arabicLabel) }
                    )
                }
            }

            TableColumnDropdown(
                label = "جدول الأسماء",
                selected = namesTableObj.name,
                options = tables.map { it.name },
                onSelect = { tblName ->
                    val tbl = tables.first { it.name == tblName }
                    onUpdateConfig(
                        cfg.copy(
                            namesTable = tblName,
                            nameColumn = tbl.suggestedNameCol ?: tbl.columns.firstOrNull()?.name.orEmpty(),
                            phonesTable = if (cfg.joinMode == SqliteJoinMode.SINGLE_TABLE) tblName else cfg.phonesTable
                        )
                    )
                }
            )

            TableColumnDropdown(
                label = "عمود الاسم",
                selected = cfg.nameColumn,
                options = namesTableObj.columns.map { it.name },
                onSelect = { onUpdateConfig(cfg.copy(nameColumn = it)) }
            )

            if (cfg.joinMode != SqliteJoinMode.SINGLE_TABLE) {
                TableColumnDropdown(
                    label = "مفتاح الربط في جدول الأسماء",
                    selected = cfg.namesJoinKeyColumn.orEmpty(),
                    options = namesTableObj.columns.map { it.name },
                    onSelect = { onUpdateConfig(cfg.copy(namesJoinKeyColumn = it)) }
                )

                TableColumnDropdown(
                    label = "جدول الأرقام",
                    selected = phonesTableObj.name,
                    options = tables.map { it.name },
                    onSelect = { tblName ->
                        val tbl = tables.first { it.name == tblName }
                        onUpdateConfig(
                            cfg.copy(
                                phonesTable = tblName,
                                phoneColumns = tbl.suggestedPhoneCols
                            )
                        )
                    }
                )

                TableColumnDropdown(
                    label = "مفتاح الربط في جدول الأرقام",
                    selected = cfg.phonesJoinKeyColumn.orEmpty(),
                    options = phonesTableObj.columns.map { it.name },
                    onSelect = { onUpdateConfig(cfg.copy(phonesJoinKeyColumn = it)) }
                )
            }

            if (cfg.joinMode == SqliteJoinMode.MANY_TO_MANY) {
                TableColumnDropdown(
                    label = "الجدول الوسيط (Bridge Table)",
                    selected = bridgeTableObj?.name.orEmpty(),
                    options = tables.map { it.name },
                    onSelect = { onUpdateConfig(cfg.copy(bridgeTable = it)) }
                )
                if (bridgeTableObj != null) {
                    TableColumnDropdown(
                        label = "عمود الوسيط المرتبط بالأسماء",
                        selected = cfg.bridgeToNamesColumn.orEmpty(),
                        options = bridgeTableObj.columns.map { it.name },
                        onSelect = { onUpdateConfig(cfg.copy(bridgeToNamesColumn = it)) }
                    )
                    TableColumnDropdown(
                        label = "عمود الوسيط المرتبط بالأرقام",
                        selected = cfg.bridgeToPhonesColumn.orEmpty(),
                        options = bridgeTableObj.columns.map { it.name },
                        onSelect = { onUpdateConfig(cfg.copy(bridgeToPhonesColumn = it)) }
                    )
                }
            }

            Text("أعمدة الأرقام المراد استيرادها:", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                phonesTableObj.columns
                    .filterNot { SqliteDbImporter.isForbiddenPhoneColumnName(it.name) }
                    .forEach { col ->
                    val selected = col.name in cfg.phoneColumns
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val next = if (selected) cfg.phoneColumns - col.name else (cfg.phoneColumns + col.name).distinct()
                            onUpdateConfig(cfg.copy(phoneColumns = next))
                        },
                        label = { Text(col.name) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TableColumnDropdown(
    label: String,
    selected: String,
    options: List<String>,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
        OutlinedTextField(
            shape = DaleelShapes.large,
            value = selected.ifBlank { "اختر..." },
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(androidx.compose.material3.ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
        ,
            keyboardActions = rememberKeyboardDismissActions(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(opt) },
                    onClick = {
                        onSelect(opt)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
fun ImportPreviewCard(summary: ImportPreviewSummary) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "معاينة قبل الاستيراد",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            HorizontalDivider()
            PreviewRow("الملف", summary.fileName)
            PreviewRow("الأوراق / الجداول", summary.sheetOrTableCount.toString())
            PreviewRow(
                if (summary.isSampledPreview) "سجلات مفحوصة في العينة" else "إجمالي السجلات المكتشفة",
                summary.totalDetectedRecords.toString()
            )
            if (summary.isSampledPreview && summary.sourceRowsCount >= 0L) {
                PreviewRow("إجمالي صفوف المصدر (تقديري)", summary.sourceRowsCount.toString())
            }
            PreviewRow("عدد الأسماء", summary.namesCount.toString())
            PreviewRow("عدد الأرقام (الإجمالي)", summary.phoneNumbersCount.toString())
            PreviewRow("الأرقام الصالحة", summary.validNumbersCount.toString())
            PreviewRow("الأرقام غير الصالحة", summary.invalidNumbersCount.toString())
            PreviewRow("سجلات بدون أرقام", summary.nameOnlyRecordsCount.toString())
            PreviewRow(
                "السجلات المكررة المكتشفة",
                if (summary.duplicateRecordsCount < 0) "غير محسوب لهذا الحجم" else summary.duplicateRecordsCount.toString()
            )

            if (summary.sampleRows.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("عينة من السجلات:", style = MaterialTheme.typography.labelLarge)
                summary.sampleRows.take(5).forEach { sample ->
                    Text(
                        text = "• ${sample.rawName.ifBlank { "بدون اسم" }} | ${sample.rawPhone.ifBlank { "بدون رقم" }} (${sample.sheetOrTableName}:${sample.rowNumber})",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ReimportDiffCard(
    diff: ReimportDiffReport,
    applyAdd: Boolean,
    applyMod: Boolean,
    applyDel: Boolean,
    onToggleAdd: (Boolean) -> Unit,
    onToggleMod: (Boolean) -> Unit,
    onToggleDel: (Boolean) -> Unit,
    onApplyApproved: () -> Unit,
    onImportAsIndependentCopy: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Difference, contentDescription = null)
                Text(
                    text = "تقرير إعادة استيراد ملف سابق",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "الملف «${diff.fileName}» مستورد مسبقاً. لن يتم حذف أو تعديل أي سجل تلقائياً قبل موافقتك:",
                style = MaterialTheme.typography.bodySmall
            )
            PreviewRow("سجلات جديدة", diff.addedEntries.size.toString())
            PreviewRow("سجلات معدلة", diff.modifiedEntries.size.toString())
            PreviewRow("سجلات محذوفة من الملف", diff.deletedEntries.size.toString())
            PreviewRow("سجلات دون تغيير", diff.unchangedCount.toString())

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = applyAdd, onCheckedChange = onToggleAdd)
                Text("اعتماد السجلات الجديدة (${diff.addedEntries.size})")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = applyMod, onCheckedChange = onToggleMod)
                Text("اعتماد السجلات المعدلة (${diff.modifiedEntries.size})")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = applyDel, onCheckedChange = onToggleDel)
                Text("حذف السجلات المفقودة (${diff.deletedEntries.size})")
            }

            Button(
                onClick = onApplyApproved,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("تطبيق التغييرات المعتمدة فقط")
            }
            OutlinedButton(
                onClick = onImportAsIndependentCopy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("أو استيراده كمصدر مستقل جديد")
            }
        }
    }
}
