package com.example.ui.screens

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

import com.example.ui.components.rememberKeyboardDismissActions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.db.dao.SmsArchiveOverview
import com.example.data.db.dao.SmsConversationSummary
import com.example.data.db.dao.SmsMessageSearchHit
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.ui.viewmodel.SmsArchiveImportPreview
import com.example.ui.viewmodel.SmsArchiveUiState
import com.example.ui.viewmodel.SmsArchiveHierarchyBuilder
import com.example.ui.viewmodel.SmsColumnRole
import com.example.ui.viewmodel.SmsSheetMappingDraft
import com.example.ui.viewmodel.SmsFolderBatchItemUi
import com.example.domain.sms.SmsArchivePeriod
import com.example.domain.sms.SmsImportFailureReasons
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.components.DaleelLazyListScrollbar
import com.example.ui.theme.DaleelShapes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.TimeZone
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SmsArchiveScreen(
    state: SmsArchiveUiState,
    isOwner: Boolean,
    onPickArchiveFolder: () -> Unit,
    onDeleteArchive: (Long) -> Unit,
    onRenameArchive: (Long, String) -> Unit,
    onSelectArchive: (Long) -> Unit,
    onPickExcel: () -> Unit,
    onPickExcelFolder: () -> Unit,
    onStartImport: () -> Unit,
    onUpdateColumn: (String, SmsColumnRole, Int?) -> Unit,
    onOwnerIdentityChange: (String, String) -> Unit,
    onOwnerPhoneAliasesChange: (String) -> Unit = { _ -> },
    onIncludeSheet: (String, Boolean) -> Unit,
    onExcludeCarriersChange: (Boolean) -> Unit,
    onExcludeAdvertisementsChange: (Boolean) -> Unit,
    onExcludeMissedCallNotificationsChange: (Boolean) -> Unit,
    onAllowedSendersChange: (String) -> Unit,
    onAllowedPhrasesChange: (String) -> Unit,
    onSearchPhone: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onLoadMoreMessages: () -> Unit,
    onCloseConversation: () -> Unit,
    onBackToArchives: () -> Unit,
    onSearchMessagesAcrossArchives: (String) -> Unit = {},
    onOpenMessageSearchConversation: (SmsMessageSearchHit) -> Unit = {},
    onLoadMoreMessageSearchMessages: () -> Unit = {},
    onCloseMessageSearchConversation: () -> Unit = {},
    onFilterMessageSearchConversationByDateRange: (Long?, Long?) -> Unit = { _, _ -> },
    onPickCollectionFiles: (String, String?) -> Unit = { _, _ -> },
    onSelectCollection: (String, String?) -> Unit = { _, _ -> },
    onAttachToExistingOwnerArchive: () -> Unit = {},
    onCreateSeparateOwnerArchive: () -> Unit = {},
    onDismissOwnerArchiveChoice: () -> Unit = {},
    onImportPendingFolderAsNewCollection: (String) -> Unit = { _ -> },
    onAttachPendingFolderToExistingCollection: (String, String) -> Unit = { _, _ -> },
    onPendingFolderOwnerLevelChange: (Int) -> Unit = {},
    onSelectPendingFolderOwnerGroup: (String) -> Unit = {},
    onUpdatePendingFolderOwnerGroup: (String, String) -> Unit = { _, _ -> },
    onDismissPendingCollectionFolderChoice: () -> Unit = {},
    onMoveArchiveToCollection: (Long, String, String) -> Unit = { _, _, _ -> },
    onDetachArchiveFromCollection: (Long) -> Unit = {},
    onSelectQueuedPreview: (Int) -> Unit = {},
    onRemovePreview: (String) -> Unit = {},
    onCreateArchivePath: (Int, Int?, String?) -> Unit = { _, _, _ -> },
    onSetTargetArchivePeriod: (Int?, Int?) -> Unit = { _, _ -> },
    onPickFilesForPeriod: (Int?, Int?) -> Unit = { _, _ -> },
    onAssignArchivePeriod: (Long, Int?, Int?) -> Unit = { _, _, _ -> },
    onOpenArchiveYear: (Int) -> Unit = {},
    onOpenArchiveMonth: (Int, Int?) -> Unit = { _, _ -> },
    onBackArchivePeriod: () -> Unit = {},
    onUpdateFolderBatchRouting: (Boolean, Int?, Int?) -> Unit = { _, _, _ -> },
    onUpdateFolderBatchPeriod: (String, Int?, Int?) -> Unit = { _, _, _ -> },
    onUpdateFolderBatchOwnerLevel: (String, Int) -> Unit = { _, _ -> },
    onRemoveFolderFromBatch: (String) -> Unit = {},
    onPrepareFolderBatch: () -> Unit = {},
    onCancelFolderBatch: () -> Unit = {},
    onSetArchiveManagementMode: (Boolean) -> Unit = {},
    onSelectAllArchivesForManagement: () -> Unit = {},
    onClearArchiveManagementSelection: () -> Unit = {},
    onToggleArchiveManagementSelection: (List<Long>) -> Unit = {},
    onMoveSelectedArchivesToYear: (Int) -> Unit = {},
    onRetryPausedImport: () -> Unit = {},
    onRenameArchiveFolder: (Int, Int?, String) -> Unit = { _, _, _ -> },
    onMoveArchiveMonthFolder: (Int, Int, Int?) -> Unit = { _, _, _ -> },
    onRequestDeleteArchiveFolder: (Int, Int?) -> Unit = { _, _ -> },
    onConfirmDeleteArchiveFolder: () -> Unit = {},
    onDismissDeleteArchiveFolder: () -> Unit = {}
) {
    var showCreateArchivePathDialog by rememberSaveable { mutableStateOf(false) }
    var showFilesPeriodDialog by rememberSaveable { mutableStateOf(false) }
    var archivePathYear by rememberSaveable { mutableStateOf("2020") }
    var archivePathMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var archivePathNote by rememberSaveable { mutableStateOf("") }
    var filesTargetYear by rememberSaveable { mutableStateOf("2020") }
    var filesTargetMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var manageArchiveYear by rememberSaveable { mutableStateOf("") }
    var manageArchiveMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var renameArchiveId by remember { mutableStateOf<Long?>(null) }
    var renameArchiveName by remember { mutableStateOf("") }
    var manageArchiveId by remember { mutableStateOf<Long?>(null) }
    var manageNewCollectionName by remember { mutableStateOf("") }
    var showMoveSelectedYearDialog by rememberSaveable { mutableStateOf(false) }
    var selectedTargetYearText by rememberSaveable { mutableStateOf("2026") }
    var folderRenameYear by rememberSaveable { mutableStateOf<Int?>(null) }
    var folderRenameMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var folderRenameName by rememberSaveable { mutableStateOf("") }
    var folderMoveYear by rememberSaveable { mutableStateOf<Int?>(null) }
    var folderMoveMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var folderMoveTargetYearText by rememberSaveable { mutableStateOf("2026") }
    var folderMoveToRoot by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.pendingCollectionFolderName, state.pendingFolderTargetCollectionName) {
        if (state.pendingCollectionFolderName != null) {
            manageNewCollectionName = state.pendingFolderTargetCollectionName
                ?: state.pendingCollectionFolderName.orEmpty()
        }
    }
    var showMessageDateRangePicker by remember { mutableStateOf(false) }
    var showArchiveDateRangePicker by remember { mutableStateOf(false) }
    var archiveStartDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var archiveEndDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    val archivesInDateRange = remember(state.archives, archiveStartDateMillis, archiveEndDateMillis) {
        val start = archiveStartDateMillis?.let { smsPickerDayBoundary(it, endOfDay = false) }
        val end = (archiveEndDateMillis ?: archiveStartDateMillis)?.let { smsPickerDayBoundary(it, endOfDay = true) }
        state.archives.filter { archive ->
            (start == null || archive.createdAt >= start) && (end == null || archive.createdAt <= end)
        }
    }

    val archiveHierarchy = remember(archivesInDateRange) {
        SmsArchiveHierarchyBuilder.build(archivesInDateRange)
    }
    var expandedMessageSearchArchiveIds by remember(state.messageSearchQuery) {
        mutableStateOf<Set<Long>>(emptySet())
    }
    val groupedMessageSearchResults = remember(state.messageSearchResults) {
        com.example.ui.viewmodel.SmsMessageSearchGrouping.group(state.messageSearchResults)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        val archiveListState = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = archiveListState,
            modifier = Modifier.fillMaxSize().testTag("sms_archive_screen"),
            contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "sms_archive_header") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DaleelSectionHeader(
                        title = "أرشيف رسائل SMS",
                        subtitle = "مجلدات أرشيف دائمة؛ أضف تفريغات الهواتف إليها على دفعات متباعدة.",
                        modifier = Modifier.testTag("sms_archive_header")
                    )
                    if (state.selectedArchiveId == null && state.selectedCollectionName.isNullOrBlank() &&
                        state.selectedMessageSearchHit == null) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AssistChip(
                                onClick = { showArchiveDateRangePicker = true },
                                label = { Text("تصفية بالتاريخ") },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                modifier = Modifier.testTag("sms_archive_list_date_filter")
                            )
                            if (archiveStartDateMillis != null || archiveEndDateMillis != null) {
                                TextButton(
                                    onClick = { archiveStartDateMillis = null; archiveEndDateMillis = null },
                                    modifier = Modifier.testTag("sms_archive_list_date_clear")
                                ) { Text("مسح التصفية") }
                                Text(
                                    formatSmsDay(archiveStartDateMillis ?: archiveEndDateMillis!!) + " — " +
                                        formatSmsDay(archiveEndDateMillis ?: archiveStartDateMillis!!),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (isOwner && state.archiveBrowseLevel == 0 &&
                        state.selectedArchiveId == null && state.preview == null &&
                        state.selectedCollectionName.isNullOrBlank() && state.selectedMessageSearchHit == null &&
                        !state.isFolderBatchPreparing
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().testTag("sms_archive_primary_actions"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { showCreateArchivePathDialog = true },
                                enabled = !state.isImporting && !state.isInspectingFile,
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_create_path")
                            ) {
                                Icon(Icons.Filled.Folder, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("إنشاء مسار أرشيف")
                            }
                            OutlinedButton(
                                onClick = onPickExcelFolder,
                                enabled = !state.isImporting && !state.isInspectingFile,
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_import_folders")
                            ) {
                                Icon(Icons.Filled.Folder, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("استيراد مجلدات")
                            }
                            OutlinedButton(
                                onClick = {
                                    filesTargetYear = state.targetArchiveYear?.toString() ?: "2020"
                                    filesTargetMonth = state.targetArchiveMonth
                                    showFilesPeriodDialog = true
                                },
                                enabled = !state.isImporting && !state.isInspectingFile,
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_import_files")
                            ) {
                                Icon(Icons.Filled.UploadFile, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("استيراد ملفات")
                            }
                        }
                    }
                }
            }

            state.errorMessage?.let { message ->
                item(key = "sms_archive_error") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NoticeCard(message, true)
                        if (isOwner && state.pausedImportBatchId != null && !state.isImporting) {
                            Button(
                                onClick = onRetryPausedImport,
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_retry_paused_import")
                            ) {
                                Text("إعادة محاولة دفعة الاستيراد المتوقفة")
                            }
                        }
                    }
                }
            }
            state.infoMessage?.let { message ->
                item(key = "sms_archive_info") { NoticeCard(message, false) }
            }

            state.importTelemetrySummary?.let { summary ->
                item(key = "sms_archive_telemetry") {
                    Card(
                        Modifier.fillMaxWidth().testTag("sms_archive_telemetry"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("قياسات الاستيراد", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            SelectionContainer {
                                Text(summary, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            if (!state.isImporting && state.skippedFileIssues.isNotEmpty()) {
                item(key = "sms_archive_skipped_files") {
                    Card(
                        Modifier.fillMaxWidth().testTag("sms_archive_skipped_files"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "تفاصيل الملفات أو المجلدات المتعذرة — عدد الملفات المتخطاة: ${state.skippedFileCount}",
                                fontWeight = FontWeight.Bold
                            )
                            state.skippedFileIssues.take(30).forEach { issue ->
                                Text("• " + issue, style = MaterialTheme.typography.bodySmall)
                            }
                            if (state.skippedFileIssues.size > 30) {
                                Text("وتوجد تفاصيل إضافية غير معروضة.", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            if (state.isInspectingFile || state.isImporting) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(state.importStage ?: if (state.isInspectingFile) "جارٍ تحليل ملف Excel…" else "جارٍ استيراد الرسائل…")
                            if ((state.isImporting || state.isInspectingFile) && state.importProgressTotal > 0L) {
                                val progress = (state.importProgressDone.toFloat() / state.importProgressTotal.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    if (state.isInspectingFile) {
                                        "تم فحص ${state.importProgressDone} من ${state.importProgressTotal} ملفاً (${(progress * 100).toInt()}٪)"
                                    } else if (state.importProgressIsFileCount) {
                                        "تمت معالجة ${state.importProgressDone} من ${state.importProgressTotal} ملفاً (${(progress * 100).toInt()}٪)"
                                    } else {
                                        "تمت معالجة ${state.importProgressDone} من ${state.importProgressTotal} صفاً (${(progress * 100).toInt()}٪)"
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                if (state.isImporting) {
                                    Text("الصفوف المعالجة: " + state.importProgressDone, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }

            // Keep the controlled text field mounted while results update.
            // Removing it at the 2-character threshold drops focus and truncates input.
            if (
                isOwner &&
                state.selectedArchiveId == null &&
                state.preview == null &&
                state.selectedCollectionName.isNullOrBlank() &&
                state.selectedMessageSearchHit == null
            ) {
                item(key = "sms_archive_text_search_item") {
                    OutlinedTextField(
                        shape = DaleelShapes.large,
                        value = state.messageSearchQuery,
                        onValueChange = onSearchMessagesAcrossArchives,
                        modifier = Modifier.fillMaxWidth().testTag("sms_archive_text_search"),
                        label = { Text("بحث في جميع أرشيفات الرسائل") },
                        placeholder = { Text("ابحث عن نص أو جملة في محتوى الرسائل") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true
                    ,
                        keyboardActions = rememberKeyboardDismissActions(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                }
            }

            if (isOwner && state.selectedMessageSearchHit != null) {
                val searchHit = state.selectedMessageSearchHit
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(searchHit.archiveName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                searchHit.peerNameRaw.ifBlank { searchHit.senderRaw + " ↔ " + searchHit.receiverRaw },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text("المحادثة الكاملة من أرشيف الرسائل", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                }
                item(key = "sms_message_date_filter") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = state.messageSearchStartDateMs != null || state.messageSearchEndDateMs != null, onClick = { showMessageDateRangePicker = true }, label = { Text("تصفية بالتاريخ") }, modifier = Modifier.testTag("sms_archive_date_range_filter"))
                        if (state.messageSearchStartDateMs != null || state.messageSearchEndDateMs != null) {
                            TextButton(onClick = { onFilterMessageSearchConversationByDateRange(null, null) }, modifier = Modifier.testTag("sms_archive_date_range_clear")) { Text("مسح التصفية") }
                            Text(formatSmsDay(state.messageSearchStartDateMs ?: state.messageSearchEndDateMs!!) + " — " + formatSmsDay(state.messageSearchEndDateMs ?: state.messageSearchStartDateMs!!), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (state.messages.isEmpty() && !state.isLoadingMoreMessages) {
                    item(key = "sms_archive_date_filter_empty") {
                        EmptyArchiveCard(if (state.messageSearchStartDateMs != null || state.messageSearchEndDateMs != null) "لا توجد رسائل ضمن الفترة المحددة" else "لا توجد رسائل في هذه المحادثة", "يمكنك تغيير نطاق التاريخ أو مسح التصفية لعرض المحادثة كاملة.")
                    }
                }
                itemsIndexed(state.messages, key = { _, message -> message.id }) { index, message ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("${index + 1}.", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box(Modifier.weight(1f)) { SmsMessageBubble(message, searchHit.senderNormalized) }
                    }
                }
                if (state.isLoadingMoreMessages) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (state.hasMoreMessages && !state.isLoadingMoreMessages) item {
                    TextButton(onClick = onLoadMoreMessageSearchMessages, modifier = Modifier.fillMaxWidth()) {
                        Text("تحميل رسائل أقدم")
                    }
                }
            } else if (state.selectedArchiveId == null && state.preview == null) {
                if (!state.selectedCollectionName.isNullOrBlank()) {
                    item(key = "sms_archive_collection_detail_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(state.selectedCollectionName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(
                                    "مجلد دائم؛ يمكنك إضافة ملفات تفريغ أخرى الآن أو لاحقاً.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (isOwner) {
                        item(key = "sms_archive_collection_add_dump") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onPickExcel,
                                    enabled = !state.isImporting && !state.isInspectingFile,
                                    modifier = Modifier.weight(1f).testTag("sms_archive_add_dump_to_collection")
                                ) {
                                    Icon(Icons.Filled.UploadFile, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("اختيار ملفات")
                                }
                                Button(
                                    onClick = onPickExcelFolder,
                                    enabled = !state.isImporting && !state.isInspectingFile,
                                    modifier = Modifier.weight(1f).testTag("sms_archive_add_folder_to_collection")
                                ) {
                                    Icon(Icons.Filled.Folder, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("استيراد مجلد")
                                }
                            }
                        }
                    }
                    val selectedCollectionId = state.selectedCollectionId.orEmpty()
                    val groupArchives = archivesInDateRange.filter { archive ->
                        if (selectedCollectionId.isNotBlank() && !selectedCollectionId.startsWith("legacy:")) {
                            archive.collectionId == selectedCollectionId
                        } else {
                            archive.collectionName?.trim() == state.selectedCollectionName.trim()
                        }
                    }
                    item(key = "sms_archive_collection_handsets_header") {
                        SectionHeading(
                            "أرشيفات الهواتف في هذا المسار",
                            "${groupArchives.size} هاتف • كل ملف ورسائله محفوظة بصورة مستقلة."
                        )
                    }
                    if (groupArchives.isEmpty()) {
                        item {
                            EmptyArchiveCard(
                                "لا توجد تفريغات في هذا المسار بعد",
                                "أضف ملفاً أو عدة ملفات؛ سيُنشأ أرشيف هاتف لكل هوية يتم التعرف عليها."
                            )
                        }
                    } else {
                        itemsIndexed(groupArchives, key = { _, archive -> archive.id }) { index, archive ->
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("${index + 1}.", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Box(Modifier.weight(1f)) {
                                    ArchiveCard(
                                        archive, isOwner,
                                        { onSelectArchive(archive.id) },
                                        { onDeleteArchive(archive.id) },
                                        {
                                            renameArchiveId = archive.id
                                            renameArchiveName = archive.name
                                        },
                                        {
                                            manageArchiveId = archive.id
                                            manageNewCollectionName = ""
                                            manageArchiveYear = archive.archiveYear?.toString().orEmpty()
                                            manageArchiveMonth = archive.archiveMonth
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else if (state.isFolderBatchPreparing) {
                    item(key = "sms_folder_batch_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("تجهيز دفعة المجلدات", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                "يمكن إضافة مجلدات متعددة بالتتابع. لن يبدأ الاستيراد أو يُطلب رمز المالك حتى تضغط تجهيز الدفعة.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("عدد المجلدات: ${state.folderBatchItems.size}", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                TextButton(onClick = onCancelFolderBatch, enabled = !state.isInspectingFile, modifier = Modifier.testTag("sms_folder_batch_cancel")) { Text("إلغاء الدفعة") }
                            }
                        }
                    }
                    item(key = "sms_folder_batch_routing") {
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("توجيه المجلدات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = state.folderBatchUseCommonPeriod,
                                        onClick = {
                                            onUpdateFolderBatchRouting(true, state.folderBatchCommonYear ?: 2020, state.folderBatchCommonMonth)
                                        },
                                        modifier = Modifier.testTag("sms_folder_batch_common_period")
                                    )
                                    Text("توجيه جميع المجلدات المحددة إلى نفس السنة والشهر")
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = !state.folderBatchUseCommonPeriod,
                                        onClick = { onUpdateFolderBatchRouting(false, null, null) },
                                        modifier = Modifier.testTag("sms_folder_batch_independent_period")
                                    )
                                    Text("تحديد السنة والشهر لكل مجلد بشكل مستقل")
                                }
                                if (state.folderBatchUseCommonPeriod) {
                                    ArchiveYearMonthSelector(
                                        yearText = state.folderBatchCommonYear?.toString().orEmpty(),
                                        onYearTextChange = { raw ->
                                            onUpdateFolderBatchRouting(true, raw.toIntOrNull(), state.folderBatchCommonMonth)
                                        },
                                        month = state.folderBatchCommonMonth,
                                        onMonthChange = { month ->
                                            onUpdateFolderBatchRouting(true, state.folderBatchCommonYear, month)
                                        },
                                        tagPrefix = "sms_batch_common"
                                    )
                                }
                            }
                        }
                    }
                    if (state.folderBatchItems.isEmpty()) {
                        item(key = "sms_folder_batch_empty") {
                            EmptyArchiveCard("قائمة الدفعة فارغة", "اضغط إضافة مجلد آخر لاختيار أول مجلد، ثم كرر ذلك لإضافة بقية المجلدات.")
                        }
                    } else {
                        itemsIndexed(state.folderBatchItems, key = { _, item -> item.id }) { index, folder ->
                            FolderBatchCard(
                                item = folder,
                                index = index,
                                commonPeriod = state.folderBatchUseCommonPeriod,
                                onPeriodChange = { year, month -> onUpdateFolderBatchPeriod(folder.id, year, month) },
                                onOwnerLevelChange = { level -> onUpdateFolderBatchOwnerLevel(folder.id, level) },
                                onRemove = { onRemoveFolderFromBatch(folder.id) }
                            )
                        }
                    }
                    item(key = "sms_folder_batch_actions") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onPickExcelFolder,
                                enabled = !state.isInspectingFile && !state.isImporting,
                                modifier = Modifier.fillMaxWidth().testTag("sms_folder_batch_add_another")
                            ) {
                                Icon(Icons.Filled.Folder, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("+ إضافة مجلد آخر إلى القائمة")
                            }
                            Button(
                                onClick = onPrepareFolderBatch,
                                enabled = state.folderBatchItems.isNotEmpty() && !state.isInspectingFile,
                                modifier = Modifier.fillMaxWidth().testTag("sms_folder_batch_prepare_import")
                            ) {
                                Text("تجهيز استيراد جميع المجلدات (${state.folderBatchItems.size})")
                            }
                        }
                    }
                } else if (isOwner && state.messageSearchQuery.trim().length >= 2) {
                    item(key = "sms_archive_text_search_results_header") {
                        SectionHeading(
                            "نتائج البحث في الرسائل",
                            if (state.isSearchingMessageText) {
                                "جارٍ البحث في جميع الأرشيفات..."
                            } else {
                                "${state.messageSearchResults.size} نتيجة مطابقة داخل ${groupedMessageSearchResults.size} أرشيف."
                            }
                        )
                        if (state.isSearchingMessageText) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else if (state.messageSearchResults.isEmpty()) {
                            EmptyArchiveCard("لا توجد نتائج مطابقة", "جرّب جزءاً آخر من النص أو عبارة موجودة داخل الرسالة.")
                        }
                    }
                    groupedMessageSearchResults.forEach { group ->
                        val expanded = group.archiveId in expandedMessageSearchArchiveIds
                        item(key = "sms_search_archive_group_${group.archiveId}") {
                            Card(
                                modifier = Modifier.fillMaxWidth().testTag("sms_search_archive_group_${group.archiveId}"),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Filled.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(group.archiveName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${group.matchCount} نتيجة مطابقة",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            expandedMessageSearchArchiveIds =
                                                if (expanded) expandedMessageSearchArchiveIds - group.archiveId
                                                else expandedMessageSearchArchiveIds + group.archiveId
                                        },
                                        modifier = Modifier.testTag("sms_search_group_toggle_${group.archiveId}")
                                    ) {
                                        Text(if (expanded) "−" else "+", style = MaterialTheme.typography.titleLarge)
                                    }
                                }
                            }
                        }
                        if (expanded) {
                            itemsIndexed(group.results, key = { _, hit -> "sms_search_hit_${hit.messageId}" }) { index, hit ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("${index + 1}.", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    Box(Modifier.weight(1f)) {
                                        SmsMessageSearchResultCard(hit, state.messageSearchQuery) {
                                            onOpenMessageSearchConversation(hit)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (state.archiveBrowseLevel == 1) {
                    val yearGroup = archiveHierarchy.years.firstOrNull { it.year == state.archiveBrowseYear }
                    if (isOwner) item(key = "sms_archive_management_year_toolbar") {
                        ArchiveManagementToolbar(
                            state = state,
                            onToggleMode = onSetArchiveManagementMode,
                            onSelectAll = onSelectAllArchivesForManagement,
                            onClear = onClearArchiveManagementSelection,
                            onMove = { selectedTargetYearText = state.archiveBrowseYear?.toString() ?: "2026"; showMoveSelectedYearDialog = true }
                        )
                    }
                    item(key = "sms_archive_year_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = onBackArchivePeriod, modifier = Modifier.testTag("sms_archive_back_to_years")) {
                                Text("‹ السنوات")
                            }
                            Text("أرشيفات عام ${state.archiveBrowseYear}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                "${yearGroup?.archiveCount ?: 0} أرشيف شخص • ${yearGroup?.messageCount ?: 0} رسالة",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    val months = yearGroup?.months.orEmpty()
                    if (months.isEmpty()) item {
                        EmptyArchiveCard("لا توجد أشهر مصنفة", "يمكنك إضافة ملفات أو مجلدات إلى هذه السنة.")
                    }
                    itemsIndexed(months, key = { _, month -> "sms_month_${month.year}_${month.month ?: 0}" }) { index, month ->
                        val monthArchiveIds = month.archives.map { it.id }
                        val monthSelected = monthArchiveIds.isNotEmpty() && state.selectedArchiveIds.containsAll(monthArchiveIds)
                        Card(
                            Modifier.fillMaxWidth().clickable {
                                if (state.isArchiveManagementMode) onToggleArchiveManagementSelection(monthArchiveIds)
                                else onOpenArchiveMonth(month.year, month.month)
                            }.testTag("sms_archive_month_${month.year}_${month.month ?: 0}"),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${index + 1}.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(month.folderName?.takeIf(String::isNotBlank) ?: SmsArchivePeriod.monthLabel(month.month), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${month.archiveCount} أرشيف شخص • ${month.messageCount} رسالة",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    month.archiveNote?.takeIf(String::isNotBlank)?.let { note ->
                                        Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (isOwner && month.month != null) {
                                    IconButton(
                                        onClick = {
                                            folderRenameYear = month.year
                                            folderRenameMonth = month.month
                                            folderRenameName = month.folderName ?: SmsArchivePeriod.monthLabel(month.month)
                                        },
                                        modifier = Modifier.testTag("sms_archive_month_rename_${month.year}_${month.month}")
                                    ) { Icon(Icons.Filled.Edit, contentDescription = "إعادة تسمية مجلد الشهر") }
                                    IconButton(
                                        onClick = {
                                            folderMoveYear = month.year
                                            folderMoveMonth = month.month
                                            folderMoveTargetYearText = (month.year + 1).coerceAtMost(2200).toString()
                                            folderMoveToRoot = false
                                        },
                                        modifier = Modifier.testTag("sms_archive_month_move_${month.year}_${month.month}")
                                    ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "نقل مجلد الشهر") }
                                    IconButton(
                                        onClick = { onRequestDeleteArchiveFolder(month.year, month.month) },
                                        modifier = Modifier.testTag("sms_archive_month_delete_${month.year}_${month.month}")
                                    ) { Icon(Icons.Filled.Delete, contentDescription = "حذف مجلد الشهر", tint = MaterialTheme.colorScheme.error) }
                                }
                                if (state.isArchiveManagementMode) {
                                    Checkbox(
                                        checked = monthSelected,
                                        onCheckedChange = { onToggleArchiveManagementSelection(monthArchiveIds) },
                                        modifier = Modifier.testTag("sms_archive_month_select_${month.year}_${month.month ?: 0}")
                                    )
                                } else {
                                    IconButton(
                                        onClick = { onOpenArchiveMonth(month.year, month.month) },
                                        modifier = Modifier.testTag("sms_archive_month_open_${month.year}_${month.month ?: 0}")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "فتح الشهر")
                                    }
                                }
                            }
                        }
                    }
                } else if (state.archiveBrowseLevel == 2) {
                    val monthGroup = archiveHierarchy.years.firstOrNull { it.year == state.archiveBrowseYear }
                        ?.months?.firstOrNull { it.month == state.archiveBrowseMonth }
                    if (isOwner) item(key = "sms_archive_management_month_toolbar") {
                        ArchiveManagementToolbar(
                            state = state,
                            onToggleMode = onSetArchiveManagementMode,
                            onSelectAll = onSelectAllArchivesForManagement,
                            onClear = onClearArchiveManagementSelection,
                            onMove = { selectedTargetYearText = state.archiveBrowseYear?.toString() ?: "2026"; showMoveSelectedYearDialog = true }
                        )
                    }
                    item(key = "sms_archive_month_detail_header") {
                        Column(
                            modifier = Modifier.fillMaxWidth().testTag("sms_archive_month_detail_header"),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            TextButton(onClick = onBackArchivePeriod, modifier = Modifier.testTag("sms_archive_back_to_months")) {
                                Text("‹ ${state.archiveBrowseYear}")
                            }
                            Text(
                                monthGroup?.folderName?.takeIf(String::isNotBlank)
                                    ?: "${SmsArchivePeriod.monthLabel(state.archiveBrowseMonth)} ${state.archiveBrowseYear}",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "${monthGroup?.archiveCount ?: 0} أرشيف شخص • ${monthGroup?.messageCount ?: 0} رسالة",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (isOwner) {
                        item(key = "sms_archive_month_quick_import") {
                            Column(
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_month_quick_import"),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onPickExcelFolder,
                                    enabled = !state.isImporting && !state.isInspectingFile,
                                    modifier = Modifier.fillMaxWidth().testTag("sms_month_import_folders")
                                ) {
                                    Icon(Icons.Filled.Folder, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("+ استيراد مجلدات إلى هذا الشهر")
                                }
                                OutlinedButton(
                                    onClick = { onPickFilesForPeriod(state.archiveBrowseYear, state.archiveBrowseMonth) },
                                    enabled = !state.isImporting && !state.isInspectingFile,
                                    modifier = Modifier.fillMaxWidth().testTag("sms_month_import_files")
                                ) {
                                    Icon(Icons.Filled.UploadFile, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("+ استيراد ملفات إلى هذا الشهر")
                                }
                            }
                        }
                    }
                    val monthArchives = monthGroup?.archives.orEmpty().filterNot { it.isPeriodContainer }
                    if (monthArchives.isEmpty()) item {
                        EmptyArchiveCard("لا توجد أرشيفات أشخاص في هذا الشهر بعد", "أضف مجلداً أو ملفات Excel لإنشاء أرشيفات الأشخاص.")
                    }
                    itemsIndexed(monthArchives, key = { _, archive -> archive.id }) { index, archive ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${index + 1}.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            if (state.isArchiveManagementMode) {
                                Checkbox(
                                    checked = archive.id in state.selectedArchiveIds,
                                    onCheckedChange = { onToggleArchiveManagementSelection(listOf(archive.id)) },
                                    modifier = Modifier.testTag("sms_archive_select_${archive.id}")
                                )
                            }
                            Box(Modifier.weight(1f)) {
                                ArchiveCard(
                                    archive, isOwner,
                                    { onSelectArchive(archive.id) },
                                    { onDeleteArchive(archive.id) },
                                    { renameArchiveId = archive.id; renameArchiveName = archive.name },
                                    {
                                        manageArchiveId = archive.id
                                        manageNewCollectionName = ""
                                        manageArchiveYear = archive.archiveYear?.toString().orEmpty()
                                        manageArchiveMonth = archive.archiveMonth
                                    }
                                )
                            }
                        }
                    }
                } else {
                    if (isOwner) item(key = "sms_archive_management_root_toolbar") {
                        ArchiveManagementToolbar(
                            state = state,
                            onToggleMode = onSetArchiveManagementMode,
                            onSelectAll = onSelectAllArchivesForManagement,
                            onClear = onClearArchiveManagementSelection,
                            onMove = { selectedTargetYearText = "2026"; showMoveSelectedYearDialog = true }
                        )
                    }
                    item { SectionHeading("الأرشيف الزمني", "اختر السنة ثم الشهر لعرض أرشيفات الأشخاص ورسائلهم.") }
                    if (archiveHierarchy.years.isEmpty() && archiveHierarchy.generalArchives.isEmpty()) {
                        item {
                            EmptyArchiveCard(
                                "لا توجد أرشيفات بعد",
                                if (isOwner) "أنشئ مساراً زمنياً أو استورد ملفات ومجلدات لتبدأ الأرشفة." else "لم يشارك المالك أي أرشيف رسائل بعد."
                            )
                        }
                    }
                    itemsIndexed(archiveHierarchy.years, key = { _, year -> "sms_archive_year_${year.year}" }) { index, year ->
                        Card(
                            Modifier.fillMaxWidth().clickable { onOpenArchiveYear(year.year) }
                                .testTag("sms_archive_year_${year.year}"),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${index + 1}.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(year.folderName?.takeIf(String::isNotBlank) ?: year.year.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Text(
                                        "${year.archiveCount} أرشيف شخص • ${year.messageCount} رسالة • ${year.months.size} شهر",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isOwner) {
                                    IconButton(
                                        onClick = {
                                            folderRenameYear = year.year
                                            folderRenameMonth = null
                                            folderRenameName = year.folderName ?: year.year.toString()
                                        },
                                        modifier = Modifier.testTag("sms_archive_year_rename_${year.year}")
                                    ) { Icon(Icons.Filled.Edit, contentDescription = "إعادة تسمية مجلد السنة") }
                                    IconButton(
                                        onClick = { onRequestDeleteArchiveFolder(year.year, null) },
                                        modifier = Modifier.testTag("sms_archive_year_delete_${year.year}")
                                    ) { Icon(Icons.Filled.Delete, contentDescription = "حذف مجلد السنة", tint = MaterialTheme.colorScheme.error) }
                                }
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "فتح السنة")
                            }
                        }
                    }
                    if (archiveHierarchy.generalArchives.isNotEmpty()) {
                        item(key = "sms_archive_general_header") {
                            Column(Modifier.fillMaxWidth().testTag("sms_archive_general_header")) {
                                SectionHeading(
                                    "أرشيفات عامة / بدون سنة",
                                    "أرشيفات قديمة أو غير مصنفة زمنياً؛ ستبقى ظاهرة هنا حتى تعيّن لها سنة وشهراً."
                                )
                            }
                        }
                        val generalCollections = archiveHierarchy.generalArchives
                            .filter { !it.collectionName.isNullOrBlank() }
                            .groupBy { it.collectionId?.takeIf(String::isNotBlank) ?: ("legacy:" + it.collectionName!!.trim()) }
                            .map { (id, archives) -> Triple(id, archives.first().collectionName.orEmpty().trim(), archives) }
                        itemsIndexed(generalCollections, key = { _, group -> "sms_general_collection_${group.first}" }) { index, (groupId, groupName, groupArchives) ->
                            Card(
                                Modifier.fillMaxWidth().clickable { onSelectCollection(groupName, groupId) }
                                    .testTag("sms_archive_collection_${groupName}"),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${index + 1}. ${groupName}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${groupArchives.size} أرشيف هاتف • ${groupArchives.sumOf { it.messageCount }} رسالة",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        val groupedIds = generalCollections.flatMap { it.third }.map { it.id }.toSet()
                        val ungrouped = archiveHierarchy.generalArchives.filter { it.id !in groupedIds }
                        if (ungrouped.isNotEmpty()) {
                            itemsIndexed(ungrouped, key = { _, archive -> archive.id }) { index, archive ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("${index + 1}.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    Box(Modifier.weight(1f)) {
                                        ArchiveCard(
                                            archive, isOwner,
                                            { onSelectArchive(archive.id) },
                                            { onDeleteArchive(archive.id) },
                                            { renameArchiveId = archive.id; renameArchiveName = archive.name },
                                            {
                                                manageArchiveId = archive.id
                                                manageNewCollectionName = ""
                                                manageArchiveYear = archive.archiveYear?.toString().orEmpty()
                                                manageArchiveMonth = archive.archiveMonth
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                if (state.selectedArchiveId == null) "مراجعة مسار الأرشفة"
                                else state.selectedArchiveName ?: "أرشيف الهاتف",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (state.selectedArchiveId == null) {
                                Text(
                                    "المسار: ${state.preview?.collectionName.orEmpty()} • سيُنشأ أرشيف مستقل لكل رقم هاتف مستخرج من اسم الملف.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Text(
                                    state.files.size.toString() + " ملف • " + state.files.sumOf { it.importedRows } + " رسالة محفوظة",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (isOwner && state.selectedArchiveId != null) {
                            IconButton(onClick = { onDeleteArchive(state.selectedArchiveId) }) {
                                Icon(Icons.Filled.Delete, "حذف الأرشيف", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                if (state.selectedArchiveId != null) {
                    item {
                        SectionHeading("ملفات هذا الأرشيف", "يمكن إضافة ملفات أخرى لاحقاً إلى الأرشيف نفسه.")
                        if (state.files.isEmpty()) {
                            Text("لم تتم إضافة ملفات إلى هذا الأرشيف بعد.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isOwner) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onPickExcel,
                                    enabled = !state.isImporting && !state.isInspectingFile,
                                    modifier = Modifier.weight(1f).testTag("sms_archive_add_excel_button")
                                ) {
                                    Icon(Icons.Filled.UploadFile, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("اختيار ملفات")
                                }
                                Button(
                                    onClick = onPickExcelFolder,
                                    modifier = Modifier.weight(1f).testTag("sms_archive_add_excel_folder_button"),
                                    enabled = !state.isImporting && !state.isInspectingFile
                                ) {
                                    Icon(Icons.Filled.Folder, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("استيراد مجلد")
                                }
                            }
                        }
                    }
                    itemsIndexed(state.files, key = { _, file -> file.id }) { index, file ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("${index + 1}.", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Box(Modifier.weight(1f)) { ArchiveFileRow(file) }
                        }
                    }
                }

                if (state.queuedPreviews.isNotEmpty()) {
                    item(key = "sms_import_batch_review_header") {
                        SectionHeading(
                            "ملفات SMS في دفعة المراجعة",
                            "${state.queuedPreviews.size + 1} ملفاً مكتشفاً • اختر أي ملف لتعديل هويته وأعمدته قبل الاستيراد."
                        )
                    }
                    itemsIndexed(state.queuedPreviews, key = { index, item -> "${item.contentHash}_${item.fileName}_$index" }) { index, item ->
                        Card(
                            Modifier.fillMaxWidth().clickable { onSelectQueuedPreview(index) },
                            shape = MaterialTheme.shapes.large,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.fileName, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    IconButton(
                                        onClick = { onRemovePreview(item.stagedFilePath) },
                                        enabled = isOwner && !state.isImporting,
                                        modifier = Modifier.testTag("sms_archive_remove_queued_${index + 1}")
                                    ) {
                                        Icon(Icons.Filled.Delete, contentDescription = "إزالة الملف من الطابور",
                                            tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                                Text(
                                    (item.ownerName?.takeIf(String::isNotBlank) ?: "اسم غير محدد") +
                                        " • " + (item.ownerPhone?.takeIf(String::isNotBlank) ?: "رقم غير محدد"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    item.sheets.size.toString() + " أوراق SMS • " +
                                        if (item.sheets.all { it.isComplete }) "التعيين مكتمل" else "يحتاج مراجعة",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.sheets.all { it.isComplete }) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                state.preview?.let { preview ->
                    item {
                        ImportPreviewCard(
                            preview = preview,
                            queuedFileCount = state.queuedPreviews.size + 1,
                            onRemovePreview = { onRemovePreview(preview.stagedFilePath) },
                            excludeKnownCarriers = state.excludeKnownCarriers,
                            excludeAdvertisements = state.excludeAdvertisements,
                            excludeMissedCallNotifications = state.excludeMissedCallNotifications,
                            allowedSendersText = state.allowedSendersText,
                            allowedPhrasesText = state.allowedPhrasesText,
                            onUpdateColumn = onUpdateColumn,
                            onOwnerIdentityChange = onOwnerIdentityChange,
                            onOwnerPhoneAliasesChange = onOwnerPhoneAliasesChange,
                            onIncludeSheet = onIncludeSheet,
                            onExcludeCarriersChange = onExcludeCarriersChange,
                            onExcludeAdvertisementsChange = onExcludeAdvertisementsChange,
                            onExcludeMissedCallNotificationsChange = onExcludeMissedCallNotificationsChange,
                            onAllowedSendersChange = onAllowedSendersChange,
                            onAllowedPhrasesChange = onAllowedPhrasesChange,
                            onStartImport = onStartImport,
                            enabled = isOwner && !state.isImporting
                        )
                    }
                }


            }
        }
        DaleelLazyListScrollbar(
            archiveListState,
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
        )
        }
    }


    if (state.pendingCollectionFolderName != null) {
        val existingCollections = state.archives.filter { !it.collectionName.isNullOrBlank() }
            .groupBy { it.collectionId?.takeIf(String::isNotBlank) ?: ("legacy:" + it.collectionName!!.trim()) }
            .map { (id, archives) -> id to archives.first().collectionName.orEmpty().trim() }
            .distinctBy { it.first }
        val selectedOwnerGroup = state.pendingFolderOwnerGroups.firstOrNull {
            it.key == state.selectedPendingFolderOwnerKey
        }
        val needsCollection = !state.pendingFolderIsPersonalArchive || state.pendingFolderOwnerLevel > 0
        AlertDialog(
            onDismissRequest = onDismissPendingCollectionFolderChoice,
            title = { Text("تحديد أسماء أصحاب التفريغات") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("المجلد المحدد: «" + (state.pendingFolderDisplayName ?: state.pendingCollectionFolderName).orEmpty() + "»")
                    Text(
                        "اختر من أين يؤخذ اسم صاحب الأرشيف. كل ملف داخل المجلد المحدد وتفرعاته يرث الاسم المختار."
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            0 to "تلقائي ذكي",
                            1 to "المجلدات المباشرة (1)",
                            2 to "المستوى الثاني (2)"
                        ).forEach { (level, label) ->
                            FilterChip(
                                selected = state.pendingFolderOwnerLevel == level,
                                onClick = { onPendingFolderOwnerLevelChange(level) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("sms_folder_owner_level_$level")
                            )
                        }
                    }
                    Text("الأسماء التي ستُعتمد — اضغط اسماً لتعديله:")
                    val ownerNameCounts = state.pendingFolderOwnerGroups.groupingBy { it.ownerName.trim() }.eachCount()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.pendingFolderOwnerGroups.forEach { group ->
                            val duplicateName = (ownerNameCounts[group.ownerName.trim()] ?: 0) > 1
                            val label = if (duplicateName) {
                                "${group.ownerName} • ${group.contextLabel} • ${group.fileCount}"
                            } else "${group.ownerName} • ${group.fileCount}"
                            FilterChip(
                                selected = state.selectedPendingFolderOwnerKey == group.key,
                                onClick = { onSelectPendingFolderOwnerGroup(group.key) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("sms_folder_owner_group_${group.key.hashCode()}")
                            )
                        }
                    }
                    selectedOwnerGroup?.let { group ->
                        OutlinedTextField(
                            value = group.ownerName,
                            onValueChange = { onUpdatePendingFolderOwnerGroup(group.key, it) },
                            singleLine = true,
                            label = { Text("اسم أرشيف صاحب التفريغ") },
                            supportingText = {
                                Text("سيُستخدم الاسم «${group.ownerName}» لكل ${group.fileCount} ملفاً ضمن «${group.folderName}» وتفرعاته.")
                            },
                            modifier = Modifier.fillMaxWidth().testTag("sms_folder_owner_group_name")
                        )
                    }
                    if (needsCollection) {
                        Text("يمكنك اعتماد اسم المجلد كمسار جديد، أو ضمه إلى مسار جماعي موجود.")
                        OutlinedTextField(
                            value = manageNewCollectionName.ifBlank {
                                state.pendingFolderTargetCollectionName ?: state.pendingCollectionFolderName.orEmpty()
                            },
                            onValueChange = { manageNewCollectionName = it },
                            singleLine = true,
                            label = { Text("اسم المسار الجماعي") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (existingCollections.isNotEmpty()) {
                            Text("إلحاق بمسار موجود", style = MaterialTheme.typography.titleSmall)
                            existingCollections.forEach { (id, name) ->
                                TextButton(onClick = {
                                    onAttachPendingFolderToExistingCollection(name, id)
                                }, modifier = Modifier.fillMaxWidth()) { Text(name) }
                            }
                        }
                    } else {
                        Text("سيُنشأ أو يُستخدم أرشيف مستقل بالاسم المعروض أعلاه. رقم الهاتف يبقى اختيارياً.")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onImportPendingFolderAsNewCollection(
                        manageNewCollectionName.ifBlank {
                            state.pendingFolderTargetCollectionName ?: state.pendingCollectionFolderName.orEmpty()
                        }
                    )
                }) {
                    Text(if (needsCollection) "اعتماد المسار والأسماء" else "اعتماد الاسم والمتابعة")
                }
            },
            dismissButton = { TextButton(onClick = onDismissPendingCollectionFolderChoice) { Text("إلغاء") } }
        )
    }

    manageArchiveId?.let { archiveId ->
        val existingCollections = state.archives.filter { !it.collectionName.isNullOrBlank() }
            .groupBy { it.collectionId?.takeIf(String::isNotBlank) ?: ("legacy:" + it.collectionName!!.trim()) }
            .map { (id, archives) -> id to archives.first().collectionName.orEmpty().trim() }
            .distinctBy { it.first }
        AlertDialog(
            onDismissRequest = { manageArchiveId = null },
            title = { Text("تنظيم ارتباط الأرشيف") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("يمكنك نقل هذا الأرشيف إلى مسار جماعي آخر، أو فصله ليصبح مستقلاً.")
                    Text("تعيين السنة والشهر للأرشيف:")
                    ArchiveYearMonthSelector(
                        yearText = manageArchiveYear,
                        onYearTextChange = { manageArchiveYear = it },
                        month = manageArchiveMonth,
                        onMonthChange = { manageArchiveMonth = it },
                        tagPrefix = "sms_manage_archive"
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            onAssignArchivePeriod(archiveId, manageArchiveYear.toIntOrNull(), manageArchiveMonth)
                            manageArchiveId = null
                        }, modifier = Modifier.weight(1f).testTag("sms_archive_assign_period")) { Text("حفظ التصنيف") }
                        TextButton(onClick = {
                            onAssignArchivePeriod(archiveId, null, null)
                            manageArchiveId = null
                        }, modifier = Modifier.weight(1f).testTag("sms_archive_clear_period")) { Text("إلى الأرشيف العام") }
                    }
                    OutlinedTextField(value = manageNewCollectionName, onValueChange = { manageNewCollectionName = it },
                        singleLine = true, label = { Text("اسم مسار جديد") }, modifier = Modifier.fillMaxWidth())
                    existingCollections.forEach { (id, name) ->
                        TextButton(onClick = { onMoveArchiveToCollection(archiveId, name, id); manageArchiveId = null },
                            modifier = Modifier.fillMaxWidth()) { Text("نقل إلى: " + name) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = manageNewCollectionName.trim()
                    if (name.isNotBlank()) onMoveArchiveToCollection(archiveId, name, "manual:" + name.lowercase())
                    manageArchiveId = null
                }) { Text("إنشاء مسار ونقل الأرشيف") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { onDetachArchiveFromCollection(archiveId); manageArchiveId = null }) { Text("فصل المسار") }
                    TextButton(onClick = { manageArchiveId = null }) { Text("إغلاق") }
                }
            }
        )
    }
    if (showMoveSelectedYearDialog) {
        val availableYears = state.archives.mapNotNull { it.archiveYear }.distinct().sortedDescending()
        AlertDialog(
            onDismissRequest = { showMoveSelectedYearDialog = false },
            title = { Text("نقل الأرشيفات المحددة إلى سنة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("سيتم تغيير السنة فقط مع الاحتفاظ بالشهر والمالك والرسائل والملفات المصدرية.")
                    OutlinedTextField(
                        value = selectedTargetYearText,
                        onValueChange = { selectedTargetYearText = it.filter(Char::isDigit).take(4) },
                        singleLine = true,
                        label = { Text("السنة المستهدفة") },
                        modifier = Modifier.fillMaxWidth().testTag("sms_archive_move_target_year")
                    )
                    if (availableYears.isNotEmpty()) {
                        Text("السنوات الموجودة", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            availableYears.forEach { year ->
                                AssistChip(
                                    onClick = { selectedTargetYearText = year.toString() },
                                    label = { Text(year.toString()) },
                                    modifier = Modifier.testTag("sms_archive_move_year_$year")
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selectedTargetYearText.toIntOrNull()?.takeIf { it in 1900..2200 }?.let(onMoveSelectedArchivesToYear)
                        showMoveSelectedYearDialog = false
                    },
                    enabled = selectedTargetYearText.toIntOrNull()?.let { it in 1900..2200 } == true && state.selectedArchiveIds.isNotEmpty(),
                    modifier = Modifier.testTag("sms_archive_move_selected_confirm")
                ) { Text("نقل المحدد") }
            },
            dismissButton = { TextButton(onClick = { showMoveSelectedYearDialog = false }) { Text("إلغاء") } }
        )
    }
    if (state.pendingMatchingArchiveId != null) {
        AlertDialog(
            onDismissRequest = onDismissOwnerArchiveChoice,
            title = { Text("عُثر على أرشيف سابق لصاحب الهاتف") },
            text = {
                Text(
                    "الأرشيف «${state.pendingMatchingArchiveName.orEmpty()}» يطابق رقم الهاتف أو الاسم الكامل المستخرج من المجلد. اختر إلحاق التفريغات به أو إنشاء أرشيف مستقل."
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = onAttachToExistingOwnerArchive) { Text("إلحاق بالأرشيف الموجود") }
                    TextButton(onClick = onCreateSeparateOwnerArchive) { Text("إنشاء أرشيف مستقل") }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissOwnerArchiveChoice) { Text("إلغاء") }
            }
        )
    }

    if (folderRenameYear != null) {
        AlertDialog(
            onDismissRequest = { folderRenameYear = null },
            title = { Text("إعادة تسمية مجلد الأرشيف") },
            text = {
                OutlinedTextField(
                    value = folderRenameName,
                    onValueChange = { folderRenameName = it },
                    singleLine = true,
                    label = { Text("اسم المجلد") },
                    modifier = Modifier.fillMaxWidth().testTag("sms_archive_folder_rename_name")
                )
            },
            confirmButton = {
                TextButton(
                    enabled = folderRenameName.isNotBlank(),
                    onClick = {
                        val year = folderRenameYear ?: return@TextButton
                        onRenameArchiveFolder(year, folderRenameMonth, folderRenameName)
                        folderRenameYear = null
                    },
                    modifier = Modifier.testTag("sms_archive_folder_rename_confirm")
                ) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { folderRenameYear = null }) { Text("إلغاء") } }
        )
    }
    if (folderMoveYear != null && folderMoveMonth != null) {
        AlertDialog(
            onDismissRequest = { folderMoveYear = null; folderMoveMonth = null },
            title = { Text("نقل مجلد الشهر") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("سيُنقل مجلد الشهر مع أرشيفاته وملفات مصدره ورسائله.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = folderMoveToRoot, onCheckedChange = { folderMoveToRoot = it })
                        Text("نقل إلى الجذر Root")
                    }
                    if (!folderMoveToRoot) {
                        OutlinedTextField(
                            value = folderMoveTargetYearText,
                            onValueChange = { folderMoveTargetYearText = it.filter(Char::isDigit).take(4) },
                            singleLine = true,
                            label = { Text("السنة المستهدفة") },
                            modifier = Modifier.fillMaxWidth().testTag("sms_archive_folder_move_target_year")
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = folderMoveToRoot ||
                        folderMoveTargetYearText.toIntOrNull()?.let { it in 1900..2200 && it != folderMoveYear } == true,
                    onClick = {
                        val sourceYear = folderMoveYear ?: return@TextButton
                        val month = folderMoveMonth ?: return@TextButton
                        val targetYear = if (folderMoveToRoot) null else folderMoveTargetYearText.toIntOrNull()
                        onMoveArchiveMonthFolder(sourceYear, month, targetYear)
                        folderMoveYear = null
                        folderMoveMonth = null
                    },
                    modifier = Modifier.testTag("sms_archive_folder_move_confirm")
                ) { Text("نقل المجلد") }
            },
            dismissButton = { TextButton(onClick = { folderMoveYear = null; folderMoveMonth = null }) { Text("إلغاء") } }
        )
    }
    state.pendingFolderDeletionSummary?.let { summary ->
        AlertDialog(
            onDismissRequest = onDismissDeleteArchiveFolder,
            title = { Text("تأكيد حذف المجلد بالكامل") },
            text = {
                Text(
                    "سيتم حذف المجلد ومحتوياته نهائياً: ${summary.folderCount} مجلد، " +
                        "${summary.archiveCount} أرشيف، ${summary.messageCount} رسالة. لا يمكن التراجع عن الحذف."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmDeleteArchiveFolder,
                    modifier = Modifier.testTag("sms_archive_folder_delete_confirm")
                ) { Text("حذف المجلد ومحتوياته", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = onDismissDeleteArchiveFolder) { Text("إلغاء") } }
        )
    }
    renameArchiveId?.let { archiveId ->
        ModalBottomSheet(
            onDismissRequest = { renameArchiveId = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(Modifier.fillMaxWidth().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("إعادة تسمية الأرشيف", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                OutlinedTextField(shape = DaleelShapes.large, value = renameArchiveName, onValueChange = { renameArchiveName = it }, singleLine = true, label = { Text("اسم الأرشيف") }, modifier = Modifier.fillMaxWidth(),
                    keyboardActions = rememberKeyboardDismissActions(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { renameArchiveId = null }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(enabled = renameArchiveName.isNotBlank(), onClick = { onRenameArchive(archiveId, renameArchiveName); renameArchiveId = null }, modifier = Modifier.weight(1f)) { Text("حفظ") }
                }
            }
        }
    }

    if (showCreateArchivePathDialog) {
        ModalBottomSheet(
            onDismissRequest = { showCreateArchivePathDialog = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("إنشاء مسار أرشيف", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                ArchiveYearMonthSelector(
                    yearText = archivePathYear,
                    onYearTextChange = { archivePathYear = it },
                    month = archivePathMonth,
                    onMonthChange = { archivePathMonth = it },
                    tagPrefix = "sms_create_path"
                )
                OutlinedTextField(
                    value = archivePathNote,
                    onValueChange = { archivePathNote = it },
                    modifier = Modifier.fillMaxWidth().testTag("sms_archive_path_note"),
                    label = { Text("ملاحظة اختيارية") },
                    minLines = 2
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { showCreateArchivePathDialog = false }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        enabled = (archivePathYear.toIntOrNull() ?: 0) in 1900..2200,
                        onClick = {
                            onCreateArchivePath(archivePathYear.toInt(), archivePathMonth, archivePathNote.trim().takeIf(String::isNotBlank))
                            showCreateArchivePathDialog = false
                        },
                        modifier = Modifier.weight(1f).testTag("sms_archive_create_path_confirm")
                    ) { Text("إنشاء المسار") }
                }
            }
        }
    }
    if (showFilesPeriodDialog) {
        ModalBottomSheet(
            onDismissRequest = { showFilesPeriodDialog = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("توجيه ملفات SMS المستوردة", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("اختر السنة والشهر اللذين ستُصنّف تحتهما أرشيفات الأشخاص الناتجة عن الملفات.")
                ArchiveYearMonthSelector(
                    yearText = filesTargetYear,
                    onYearTextChange = { filesTargetYear = it },
                    month = filesTargetMonth,
                    onMonthChange = { filesTargetMonth = it },
                    tagPrefix = "sms_files_target"
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { showFilesPeriodDialog = false }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    Button(
                        enabled = (filesTargetYear.toIntOrNull() ?: 0) in 1900..2200,
                        onClick = {
                            val year = filesTargetYear.toInt()
                            onSetTargetArchivePeriod(year, filesTargetMonth)
                            onPickFilesForPeriod(year, filesTargetMonth)
                            showFilesPeriodDialog = false
                        },
                        modifier = Modifier.weight(1f).testTag("sms_archive_files_target_confirm")
                    ) { Text("اختيار الملفات") }
                }
            }
        }
    }
    if (showMessageDateRangePicker) {
        DateRangePickerDialog(initialStartDateMillis = state.messageSearchStartDateMs, initialEndDateMillis = state.messageSearchEndDateMs,
            onDismiss = { showMessageDateRangePicker = false },
            onConfirm = { startDate, endDate -> onFilterMessageSearchConversationByDateRange(startDate, endDate); showMessageDateRangePicker = false })
    }
    if (showArchiveDateRangePicker) {
        DateRangePickerDialog(
            initialStartDateMillis = archiveStartDateMillis,
            initialEndDateMillis = archiveEndDateMillis,
            onDismiss = { showArchiveDateRangePicker = false },
            onConfirm = { startDate, endDate ->
                archiveStartDateMillis = startDate
                archiveEndDateMillis = endDate
                showArchiveDateRangePicker = false
            },
            testTag = "sms_archive_list_date_picker",
            title = "تصفية أرشيفات الرسائل بالتاريخ"
        )
    }


}

@Composable
private fun ArchiveManagementToolbar(
    state: SmsArchiveUiState,
    onToggleMode: (Boolean) -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onMove: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("sms_archive_management_toolbar"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("إدارة الأرشيف", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (state.isArchiveManagementMode) "المحدد: ${state.selectedArchiveIds.size} أرشيف" else "حدد الأشهر أو أرشيفات الهواتف لنقلها دفعة واحدة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.isArchiveManagementMode) {
                    TextButton(onClick = { onToggleMode(false) }, modifier = Modifier.testTag("sms_archive_management_done")) {
                        Text("إنهاء")
                    }
                } else {
                    Button(onClick = { onToggleMode(true) }, modifier = Modifier.testTag("sms_archive_management_start")) {
                        Text("إدارة الأرشيف")
                    }
                }
            }
            if (state.isArchiveManagementMode) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onSelectAll, modifier = Modifier.weight(1f).testTag("sms_archive_select_all")) {
                        Text("تحديد الكل")
                    }
                    TextButton(onClick = onClear, modifier = Modifier.weight(1f).testTag("sms_archive_clear_selection")) {
                        Text("إلغاء التحديد")
                    }
                    Button(
                        onClick = onMove,
                        enabled = state.selectedArchiveIds.isNotEmpty(),
                        modifier = Modifier.weight(1.3f).testTag("sms_archive_move_selected")
                    ) {
                        Text("نقل المحدد إلى سنة…")
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveYearMonthSelector(
    yearText: String,
    onYearTextChange: (String) -> Unit,
    month: Int?,
    onMonthChange: (Int?) -> Unit,
    tagPrefix: String
) {
    var yearMenuExpanded by remember { mutableStateOf(false) }
    var monthMenuExpanded by remember { mutableStateOf(false) }
    var localYearText by remember(tagPrefix) { mutableStateOf(yearText) }
    LaunchedEffect(tagPrefix, yearText) {
        if (yearText.toIntOrNull() != null && yearText != localYearText) {
            localYearText = yearText
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = localYearText,
            onValueChange = { raw ->
                localYearText = raw
                onYearTextChange(raw)
            },
            modifier = Modifier.fillMaxWidth().testTag("${tagPrefix}_year"),
            singleLine = true,
            label = { Text("السنة") },
            supportingText = { Text("اختر سنة من 2020 إلى 2030 أو أدخل سنة مخصصة.") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = rememberKeyboardDismissActions()
        )
        Box {
            OutlinedButton(
                onClick = { yearMenuExpanded = true },
                modifier = Modifier.fillMaxWidth().testTag("${tagPrefix}_year_presets")
            ) {
                Text("السنوات المقترحة 2020–2030")
            }
            DropdownMenu(expanded = yearMenuExpanded, onDismissRequest = { yearMenuExpanded = false }) {
                (2020..2030).forEach { year ->
                    DropdownMenuItem(
                        text = { Text(year.toString()) },
                        onClick = {
                            localYearText = year.toString()
                            onYearTextChange(year.toString())
                            yearMenuExpanded = false
                        }
                    )
                }
            }
        }
        Box {
            OutlinedButton(
                onClick = { monthMenuExpanded = true },
                modifier = Modifier.fillMaxWidth().testTag("${tagPrefix}_month")
            ) {
                Text(month?.let { "%02d - %s".format(Locale.ROOT, it, SmsArchivePeriod.monthNames[it - 1]) }
                    ?: "بدون شهر — أرشيف سنوي عام")
            }
            DropdownMenu(expanded = monthMenuExpanded, onDismissRequest = { monthMenuExpanded = false }) {
                DropdownMenuItem(
                    text = { Text("بدون شهر — أرشيف سنوي عام") },
                    onClick = {
                        onMonthChange(null)
                        monthMenuExpanded = false
                    }
                )
                SmsArchivePeriod.monthNames.forEachIndexed { index, name ->
                    DropdownMenuItem(
                        text = { Text("%02d - %s".format(Locale.ROOT, index + 1, name)) },
                        onClick = {
                            onMonthChange(index + 1)
                            monthMenuExpanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderBatchCard(
    item: SmsFolderBatchItemUi,
    index: Int,
    commonPeriod: Boolean,
    onPeriodChange: (Int?, Int?) -> Unit,
    onOwnerLevelChange: (Int) -> Unit,
    onRemove: () -> Unit
) {
    var month by remember(item.id, item.targetMonth) { mutableStateOf(item.targetMonth) }
    Card(
        modifier = Modifier.fillMaxWidth().testTag("sms_folder_batch_item_${index + 1}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("مجلد ${index + 1}: ${item.displayName}", fontWeight = FontWeight.Bold)
                    Text(
                        "${item.fileCount} ملف Excel • " +
                            if (item.personalArchive) "مجلد شخصي" else "مجلد تفريغات",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRemove, modifier = Modifier.testTag("sms_folder_batch_remove_${index + 1}")) {
                    Icon(Icons.Filled.Delete, contentDescription = "إزالة المجلد", tint = MaterialTheme.colorScheme.error)
                }
            }
            if (commonPeriod) {
                Text(
                    "التوجيه الموحد: ${item.targetYear ?: "—"} • ${SmsArchivePeriod.monthLabel(item.targetMonth)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                ArchiveYearMonthSelector(
                    yearText = item.targetYear?.toString().orEmpty(),
                    onYearTextChange = { raw ->
                        onPeriodChange(raw.toIntOrNull(), month)
                    },
                    month = month,
                    onMonthChange = {
                        month = it
                        onPeriodChange(item.targetYear, it)
                    },
                    tagPrefix = "sms_folder_${index + 1}"
                )
            }
            Text("مستوى مجلدات أصحاب الأرشيفات")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "تلقائي", 1 to "المستوى 1", 2 to "المستوى 2").forEach { (level, label) ->
                    FilterChip(
                        selected = item.ownerLevel == level,
                        onClick = { onOwnerLevelChange(level) },
                        label = { Text(label) },
                        modifier = Modifier.testTag("sms_folder_batch_owner_level_${index + 1}_$level")
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, subtitle: String) {
    DaleelSectionHeader(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.padding(top = 4.dp, bottom = 5.dp)
    )
}

@Composable
private fun NoticeCard(message: String, isError: Boolean) {
    Surface(
        Modifier.fillMaxWidth(),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Text(
            message,
            Modifier.padding(12.dp),
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun EmptyArchiveCard(title: String, subtitle: String) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ArchiveCard(archive: SmsArchiveOverview, isOwner: Boolean, onOpen: () -> Unit, onDelete: () -> Unit, onRename: () -> Unit, onManage: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                Icon(Icons.Filled.Folder, null, Modifier.padding(11.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(archive.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                archive.ownerName?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                archive.ownerPhone?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text(archive.fileCount.toString() + " ملف • " + archive.messageCount + " رسالة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (isOwner) {
                IconButton(onClick = onManage) { Icon(Icons.Filled.MoreVert, "نقل الأرشيف أو فصله عن المسار") }
                IconButton(onClick = onRename) { Icon(Icons.Filled.Edit, "إعادة تسمية") }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "حذف", tint = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun ArchiveFileRow(file: SmsArchiveFileEntity) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(file.fileName, fontWeight = FontWeight.Medium)
            Text(
                "محفوظة: " + file.importedRows + " • مستبعدة: " + file.excludedRows +
                    " • غير صالحة: " + file.invalidRows + " • مراجعة: " + file.reviewRows,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SmsImportFailureReasons.formatSummary(file.rowReasonCountsJson)?.let { summary ->
                Text(
                    "تفاصيل الأسباب: " + summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text("الحالة: " + file.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportPreviewCard(
    preview: SmsArchiveImportPreview,
    queuedFileCount: Int,
    onRemovePreview: () -> Unit,
    excludeKnownCarriers: Boolean,
    excludeAdvertisements: Boolean,
    excludeMissedCallNotifications: Boolean,
    allowedSendersText: String,
    allowedPhrasesText: String,
    onUpdateColumn: (String, SmsColumnRole, Int?) -> Unit,
    onOwnerIdentityChange: (String, String) -> Unit,
    onOwnerPhoneAliasesChange: (String) -> Unit,
    onIncludeSheet: (String, Boolean) -> Unit,
    onExcludeCarriersChange: (Boolean) -> Unit,
    onExcludeAdvertisementsChange: (Boolean) -> Unit,
    onExcludeMissedCallNotificationsChange: (Boolean) -> Unit,
    onAllowedSendersChange: (String) -> Unit,
    onAllowedPhrasesChange: (String) -> Unit,
    onStartImport: () -> Unit,
    enabled: Boolean
) {
    val sheetGroups = remember(preview.sheets) {
        preview.sheets.groupBy { sheet ->
            if (!sheet.hasHeaderRow || sheet.headers.isEmpty()) "individual:${sheet.sheetName}"
            else sheet.headers.joinToString("|") {
                com.example.domain.normalization.ArabicNormalizer.normalize(it).replace(" ", "").trim()
            }
        }.values.map { group -> group.first() to group.size }
    }
    val requiresOwnerPhoneForTimestamp = preview.sheets.any {
        it.include && it.requiresOwnerPhoneForTimestampSelection &&
            it.receivedTimestampColumn != null && it.sentTimestampColumn != null
    }
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (preview.collectionName != null) "مراجعة ملف ضمن مسار جماعي" else "مراجعة ملف الاستيراد",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold
                    )
                    Text(preview.fileName, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = onRemovePreview,
                    enabled = enabled,
                    modifier = Modifier.testTag("sms_archive_remove_active_preview")
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = "إزالة الملف من المراجعة",
                        tint = MaterialTheme.colorScheme.error)
                }
            }
            preview.collectionName?.let { collection ->
                Text("المسار: $collection • سيُنشأ أو يُستخدم أرشيف مستقل لصاحب التفريغ.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (queuedFileCount > 1) {
                Text(
                    "معاينة دفعة تضم $queuedFileCount ملفات. تُطبّق تعديلات الأعمدة على كل الملفات ذات الرؤوس المطابقة، وتُعالج بقية الملفات المكتشفة تلقائياً بالتتابع.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            OutlinedTextField(
                shape = DaleelShapes.large,
                value = preview.ownerName.orEmpty(),
                onValueChange = { onOwnerIdentityChange(it, preview.ownerPhone.orEmpty()) },
                modifier = Modifier.fillMaxWidth().testTag("sms_archive_owner_name"),
                singleLine = true,
                label = { Text(if (preview.requiresOwnerName) "اسم صاحب التفريغ (مطلوب)" else "اسم صاحب التفريغ (اختياري)") },
                supportingText = {
                    Text(
                        if (preview.requiresOwnerName) {
                            "لم يُستنتج اسم من الملف أو المجلد. أدخل الاسم قبل الاستيراد؛ رقم الهاتف اختياري ولن يُنشأ رقم افتراضي."
                        } else {
                            "يُقرأ الاسم من اسم الملف أو المجلد إن وُجد، ويمكنك تصحيحه لهذا الملف فقط."
                        }
                    )
                },
                keyboardActions = rememberKeyboardDismissActions(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
            )
            if (requiresOwnerPhoneForTimestamp && preview.ownerPhone.isNullOrBlank()) {
                Text(
                    "يحتوي الملف على تاريخ إرسال وتاريخ استلام. عند غياب رقم صاحب الهاتف سيُستخدم تاريخ الاستلام وتُوسم الرسائل للمراجعة بدلاً من رفض الأرشفة.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            OutlinedTextField(
                shape = DaleelShapes.large,
                value = preview.ownerPhoneAliasesText,
                onValueChange = onOwnerPhoneAliasesChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("أرقام صاحب الهاتف الأخرى (اختياري)") },
                supportingText = { Text("الأرقام البديلة المستخرجة من المجلد. افصل بينها بفاصلة أو شرطة، ويمكنك تعديلها أو حذفها.") },
                keyboardActions = rememberKeyboardDismissActions(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
            )
            OutlinedTextField(
                shape = DaleelShapes.large,
                value = preview.ownerPhone.orEmpty(),
                onValueChange = { onOwnerIdentityChange(preview.ownerName.orEmpty(), it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("رقم صاحب الهاتف (اختياري)") },
                supportingText = {
                    Text(
                        "يُستخرج من اسم الملف أو المجلد إن وُجد. عند غيابه يمكن إنشاء الأرشيف بالاسم فقط؛ لن ينشئ التطبيق رقماً افتراضياً."
                    )
                }
            ,
                keyboardActions = rememberKeyboardDismissActions(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
            Text("تنقية الرسائل", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = excludeKnownCarriers, onCheckedChange = onExcludeCarriersChange)
                Column(Modifier.weight(1f)) {
                    Text("استبعاد رسائل شركات الاتصالات")
                    Text("مثل YOU وسبأفون ويمن موبايل وY Telecom", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = excludeAdvertisements, onCheckedChange = onExcludeAdvertisementsChange)
                Column(Modifier.weight(1f)) {
                    Text("استبعاد الإعلانات والعروض الواضحة")
                    Text("الرسائل الملتبسة تبقى محفوظة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = excludeMissedCallNotifications, onCheckedChange = onExcludeMissedCallNotificationsChange)
                Column(Modifier.weight(1f)) {
                    Text("استبعاد إشعارات المكالمات الفائتة")
                    Text("مثل إشعارات سبأفون ويمن موبايل التي يظهر فيها رقم المتصل كمرسل.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            OutlinedTextField(
                shape = DaleelShapes.large,
                value = allowedSendersText,
                onValueChange = onAllowedSendersChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("مرسلون مستثنون من الحذف") },
                supportingText = { Text("اكتب معرّفات المرسلين مفصولة بفواصل أو أسطر.") },
                minLines = 1,
                maxLines = 3
            ,
                keyboardActions = rememberKeyboardDismissActions(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
            OutlinedTextField(
                shape = DaleelShapes.large,
                value = allowedPhrasesText,
                onValueChange = onAllowedPhrasesChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("عبارات يجب الاحتفاظ برسائلها") },
                supportingText = { Text("أي رسالة تحتوي إحدى هذه العبارات ستُحفظ.") },
                minLines = 1,
                maxLines = 3
            ,
                keyboardActions = rememberKeyboardDismissActions(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
            HorizontalDivider()
            sheetGroups.forEach { (sheet, matchingCount) ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = sheet.include, onCheckedChange = { onIncludeSheet(sheet.sheetName, it) })
                    Column(Modifier.weight(1f)) {
                        Text(sheet.sheetName, fontWeight = FontWeight.SemiBold)
                        Text(
                            sheet.headers.size.toString() + " أعمدة • " +
                                (if (sheet.hasHeaderRow) "صف عناوين مكتشف" else "دون صف عناوين") +
                                if (matchingCount > 1) " • يطبق على $matchingCount أوراق متطابقة" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        if (sheet.isComplete) "مكتمل" else "يحتاج تعيين",
                        color = if (sheet.isComplete) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                if (sheet.include) {
                    Text(
                        sheet.headers.mapIndexed { index, header -> (index + 1).toString() + ": " + header }.joinToString("  •  "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ColumnIndexField("رقم المرسل", sheet.senderColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.SENDER, it) }
                        ColumnIndexField("اسم المرسل", sheet.senderNameColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.SENDER_NAME, it) }
                        ColumnIndexField("رقم المستقبل", sheet.receiverColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.RECEIVER, it) }
                        ColumnIndexField("اسم المستقبل", sheet.receiverNameColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.RECEIVER_NAME, it) }
                        ColumnIndexField("رقم الطرف", sheet.peerPhoneColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.PEER_PHONE, it) }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ColumnIndexField("الاتجاه", sheet.directionColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.DIRECTION, it) }

                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ColumnIndexField("نص الرسالة", sheet.bodyColumn, sheet.headers.size) { onUpdateColumn(sheet.sheetName, SmsColumnRole.BODY, it) }
                        ColumnIndexField("التاريخ", sheet.dateColumn, sheet.headers.size) { onUpdateColumn(sheet.sheetName, SmsColumnRole.DATE, it) }
                        ColumnIndexField("الوقت", sheet.timeColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.TIME, it) }
                    }
                }
            }
            Text(
                "يُستبعد المرسل المعروف لشركات الاتصالات والإعلان الواضح. الرسائل الملتبسة تُحفظ ولا تُحذف.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onStartImport,
                enabled = enabled &&
                    (!preview.requiresOwnerName || !preview.ownerName.isNullOrBlank()) &&
                    preview.sheets.any { it.include && it.isComplete },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (preview.collectionName != null) "أرشفة هذا الملف ومتابعة الدفعة" else "بدء الاستيراد في الخلفية")
            }
        }
    }
}

@Composable
private fun ColumnIndexField(
    label: String,
    index: Int?,
    columnCount: Int,
    optional: Boolean = false,
    onChange: (Int?) -> Unit
) {
    var value by remember(index) { mutableStateOf(index?.plus(1)?.toString().orEmpty()) }
    OutlinedTextField(
        shape = DaleelShapes.large,
        value = value,
        onValueChange = { text ->
            value = text.filter(Char::isDigit).take(3)
            val number = value.toIntOrNull()
            onChange(
                when {
                    value.isBlank() && optional -> null
                    number != null && number in 1..columnCount -> number - 1
                    else -> null
                }
            )
        },
        modifier = Modifier.width(106.dp),
        label = { Text(label) },
        placeholder = { Text(if (optional) "اختياري" else "رقم العمود") },
        singleLine = true
    ,
        keyboardActions = rememberKeyboardDismissActions(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
}

@Composable
private fun SmsMessageSearchResultCard(hit: SmsMessageSearchHit, query: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.Message, null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    hit.peerNameRaw.ifBlank { hit.senderRaw + " ↔ " + hit.receiverRaw },
                    Modifier.weight(1f).padding(horizontal = 9.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(formatSmsDate(hit.timestampMs), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SmsHighlightedSearchText(hit.body, query, maxLines = 3)
            Text("فتح المحادثة", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun SmsHighlightedSearchText(text: String, query: String, maxLines: Int) {
    val cleanQuery = query.trim()
    val highlightBackground = MaterialTheme.colorScheme.tertiaryContainer
    val highlightForeground = MaterialTheme.colorScheme.onTertiaryContainer
    val highlighted = remember(text, cleanQuery, highlightBackground, highlightForeground) {
        buildAnnotatedString {
            if (cleanQuery.isEmpty()) {
                append(text)
            } else {
                var cursor = 0
                while (cursor < text.length) {
                    val match = text.indexOf(cleanQuery, startIndex = cursor, ignoreCase = true)
                    if (match < 0) {
                        append(text.substring(cursor))
                        break
                    }
                    if (match > cursor) append(text.substring(cursor, match))
                    withStyle(
                        SpanStyle(
                            background = highlightBackground,
                            color = highlightForeground,
                            fontWeight = FontWeight.Bold
                        )
                    ) {
                        append(text.substring(match, match + cleanQuery.length))
                    }
                    cursor = match + cleanQuery.length
                }
            }
        }
    }
    Text(
        text = highlighted,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun ConversationCard(conversation: SmsConversationSummary, savedName: String?, selected: Boolean, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        elevation = CardDefaults.cardElevation(defaultElevation = if (selected) 2.dp else 1.dp),
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(50)) {
                Icon(Icons.AutoMirrored.Filled.Message, null, Modifier.padding(11.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Column(Modifier.weight(1f).widthIn(min = 0.dp).padding(horizontal = 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(savedName ?: conversation.peerName?.takeIf(String::isNotBlank) ?: conversation.peerPhone, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (savedName != null || !conversation.peerName.isNullOrBlank()) Text(conversation.peerPhone, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    conversation.lastMessageBody,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(formatSmsDate(conversation.lastTimestamp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(conversation.messageCount.toString() + " رسالة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun SmsMessageBubble(message: SmsMessageEntity, lookupPhone: String) {
    val outgoing = message.senderNormalized == lookupPhone
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
        Surface(
            Modifier.widthIn(max = 330.dp),
            color = if (outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(
                topStart = 17.dp,
                topEnd = 17.dp,
                bottomStart = if (outgoing) 17.dp else 4.dp,
                bottomEnd = if (outgoing) 4.dp else 17.dp
            )
        ) {
            Column(Modifier.padding(horizontal = 13.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(message.body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    formatSmsDate(message.timestampMs),
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatSmsDate(timestamp: Long): String =
    SimpleDateFormat("yyyy/MM/dd  hh:mm a", Locale.forLanguageTag("ar")).format(Date(timestamp))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRangePickerDialog(
    initialStartDateMillis: Long?,
    initialEndDateMillis: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long, Long) -> Unit,
    testTag: String = "sms_archive_date_range_picker",
    title: String = "تصفية الرسائل بالتاريخ"
) {
    val pickerState = rememberDateRangePickerState(initialSelectedStartDateMillis = initialStartDateMillis, initialSelectedEndDateMillis = initialEndDateMillis)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = pickerState.selectedStartDateMillis != null, onClick = {
                val startDate = pickerState.selectedStartDateMillis ?: return@TextButton
                onConfirm(startDate, pickerState.selectedEndDateMillis ?: startDate)
            }) { Text("تطبيق") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    ) {
        Column(Modifier.testTag(testTag)) {
            Text(title, Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
            DateRangePicker(state = pickerState, showModeToggle = false, modifier = Modifier.heightIn(max = 560.dp))
        }
    }
}

private fun formatSmsDay(timestamp: Long): String = SimpleDateFormat("yyyy/MM/dd", Locale.forLanguageTag("ar")).format(Date(timestamp))


/** Date picker returns UTC-midnight dates while archive timestamps use local time. */
private fun smsPickerDayBoundary(utcMidnightMillis: Long, endOfDay: Boolean): Long {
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
