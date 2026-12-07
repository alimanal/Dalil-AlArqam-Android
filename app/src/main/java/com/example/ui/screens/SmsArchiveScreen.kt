package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.db.dao.SmsArchiveOverview
import com.example.data.db.dao.SmsConversationSummary
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.ui.viewmodel.SmsArchiveImportPreview
import com.example.ui.viewmodel.SmsArchiveUiState
import com.example.ui.viewmodel.SmsColumnRole
import com.example.ui.viewmodel.SmsSheetMappingDraft
import com.example.ui.components.DaleelSectionHeader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmsArchiveScreen(
    state: SmsArchiveUiState,
    isOwner: Boolean,
    onCreateArchive: (String) -> Unit,
    onPickArchiveFolder: () -> Unit,
    onDeleteArchive: (Long) -> Unit,
    onSelectArchive: (Long) -> Unit,
    onPickExcel: () -> Unit,
    onPickExcelFolder: () -> Unit,
    onStartImport: () -> Unit,
    onUpdateColumn: (String, SmsColumnRole, Int?) -> Unit,
    onOwnerIdentityChange: (String, String) -> Unit,
    onIncludeSheet: (String, Boolean) -> Unit,
    onExcludeCarriersChange: (Boolean) -> Unit,
    onExcludeAdvertisementsChange: (Boolean) -> Unit,
    onAllowedSendersChange: (String) -> Unit,
    onAllowedPhrasesChange: (String) -> Unit,
    onSearchPhone: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onLoadMoreMessages: () -> Unit,
    onCloseConversation: () -> Unit,
    onBackToArchives: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var archiveName by remember { mutableStateOf("") }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("sms_archive_screen"),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DaleelSectionHeader(
                        title = "أرشيف رسائل SMS",
                        subtitle = "أرشيفات مستقلة لكل هاتف، مع عرض المحادثات زمنياً.",
                        modifier = Modifier.testTag("sms_archive_header")
                    )
                    if (isOwner && state.selectedArchiveId == null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = onPickArchiveFolder,
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_folder_button")
                            ) {
                                Text("اختيار مجلد الهاتف")
                            }
                            TextButton(
                                onClick = { showCreateDialog = true },
                                modifier = Modifier.fillMaxWidth().testTag("sms_archive_create_button")
                            ) {
                                Text("إنشاء باسم يدوي")
                            }
                        }
                    }
                }
            }

            state.errorMessage?.let { message -> item { NoticeCard(message, true) } }
            state.infoMessage?.let { message -> item { NoticeCard(message, false) } }

            if (state.isInspectingFile || state.isImporting) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(state.importStage ?: if (state.isInspectingFile) "جارٍ تحليل ملف Excel…" else "جارٍ استيراد الرسائل…")
                            if (state.isImporting && state.importProgressTotal > 0L) {
                                val progress = (state.importProgressDone.toFloat() / state.importProgressTotal.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    "تمت معالجة ${state.importProgressDone} من ${state.importProgressTotal} صفاً (${(progress * 100).toInt()}٪)",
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

            if (state.selectedArchiveId == null) {
                item { SectionHeading("أرشيفات الهواتف", "كل أرشيف مستقل ولا تُدمج رسائله مع أرشيف آخر.") }
                if (state.archives.isEmpty()) {
                    item {
                        EmptyArchiveCard(
                            "لا توجد أرشيفات بعد",
                            if (isOwner) "أنشئ أرشيفاً باسم الهاتف ثم أضف ملفات Excel الخاصة به." else "لم يشارك المالك أي أرشيف رسائل بعد."
                        )
                    }
                }
                items(state.archives, key = { it.id }) { archive ->
                    ArchiveCard(archive, isOwner, { onSelectArchive(archive.id) }, { onDeleteArchive(archive.id) })
                }
            } else {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onBackToArchives) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "العودة") }
                        Column(Modifier.weight(1f)) {
                            Text(state.selectedArchiveName ?: "أرشيف الهاتف", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                state.files.size.toString() + " ملف • " + state.files.sumOf { it.importedRows } + " رسالة محفوظة",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isOwner) {
                            IconButton(onClick = { state.selectedArchiveId?.let(onDeleteArchive) }) {
                                Icon(Icons.Filled.Delete, "حذف الأرشيف", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                item {
                    SectionHeading("ملفات هذا الأرشيف", "يمكن إضافة ملفات أخرى لاحقاً إلى الأرشيف نفسه.")
                    if (state.files.isEmpty()) {
                        Text("لم تتم إضافة ملفات إلى هذا الأرشيف بعد.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            state.files.forEach { ArchiveFileRow(it) }
                        }
                    }
                    if (isOwner) {
                        OutlinedButton(
                            onClick = onPickExcel,
                            enabled = !state.isImporting && !state.isInspectingFile,
                            modifier = Modifier.fillMaxWidth().testTag("sms_archive_add_excel_button")
                        ) {
                            Icon(Icons.Filled.UploadFile, null)
                            Spacer(Modifier.width(8.dp))
                            Text("إضافة ملف أو ملفات Excel")
                        }
                        if (isOwner) {
                            OutlinedButton(onClick = onPickExcelFolder, modifier = Modifier.fillMaxWidth(), enabled = !state.isImporting && !state.isInspectingFile) {
                                Icon(Icons.Filled.Folder, null)
                                Spacer(Modifier.width(8.dp))
                                Text("إضافة مجلد بكل ملفات Excel داخله")
                            }
                        }
                    }
                }

                state.preview?.let { preview ->
                    item {
                        ImportPreviewCard(
                            preview = preview,
                            excludeKnownCarriers = state.excludeKnownCarriers,
                            excludeAdvertisements = state.excludeAdvertisements,
                            allowedSendersText = state.allowedSendersText,
                            allowedPhrasesText = state.allowedPhrasesText,
                            onUpdateColumn = onUpdateColumn,
                            onOwnerIdentityChange = onOwnerIdentityChange,
                            onIncludeSheet = onIncludeSheet,
                            onExcludeCarriersChange = onExcludeCarriersChange,
                            onExcludeAdvertisementsChange = onExcludeAdvertisementsChange,
                            onAllowedSendersChange = onAllowedSendersChange,
                            onAllowedPhrasesChange = onAllowedPhrasesChange,
                            onStartImport = onStartImport,
                            enabled = isOwner && !state.isImporting
                        )
                    }
                }

                item {
                    Divider()
                    SectionHeading("البحث عن محادثات رقم", "يبحث في الرسائل الواردة والصادرة داخل هذا الأرشيف فقط.")
                    var phone by remember(state.selectedArchiveId) { mutableStateOf(state.searchPhone) }
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("رقم الهاتف") },
                        placeholder = { Text("+967 أو الرقم المحلي") }
                    )
                    Button(
                        onClick = { onSearchPhone(phone) },
                        enabled = phone.isNotBlank() && !state.isSearching,
                        modifier = Modifier.fillMaxWidth().testTag("sms_archive_search_button")
                    ) {
                        Icon(Icons.Filled.Search, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.isSearching) "جارٍ البحث…" else "عرض المحادثات المرتبطة")
                    }
                }

                if (state.conversations.isNotEmpty()) {
                    item { SectionHeading("المحادثات المرتبطة", state.conversations.size.toString() + " محادثة في هذا الأرشيف") }
                    items(state.conversations, key = { it.peerPhone }) { conversation ->
                        ConversationCard(
                            conversation = conversation,
                            savedName = state.conversationNames[conversation.peerPhone]?.firstOrNull(),
                            selected = state.selectedPeerPhone == conversation.peerPhone
                        ) {
                            onOpenConversation(conversation.peerPhone)
                        }
                    }
                }

                state.selectedPeerPhone?.let { peer ->
                    item {
                        Divider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onCloseConversation) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "العودة للمحادثات") }
                            Column(Modifier.weight(1f)) {
                                Text(state.selectedPeerNames.takeIf { it.isNotEmpty() }?.joinToString("، ") ?: state.messages.firstOrNull()?.peerNameRaw?.takeIf(String::isNotBlank) ?: peer, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                if (state.selectedPeerNames.isNotEmpty()) {
                                    Text(peer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Icon(Icons.Filled.Sms, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (state.messages.isEmpty()) item { Text("لا توجد رسائل في هذه المحادثة.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(state.messages, key = { it.id }) { message ->
                        SmsMessageBubble(message, state.normalizedLookupPhone)
                    }
                    if (state.hasMoreMessages || state.isLoadingMoreMessages) {
                        item {
                            OutlinedButton(
                                onClick = onLoadMoreMessages,
                                enabled = !state.isLoadingMoreMessages,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (state.isLoadingMoreMessages) "جارٍ تحميل بقية الرسائل…" else "تحميل رسائل أقدم")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("إنشاء أرشيف هاتف") },
            text = {
                OutlinedTextField(
                    value = archiveName,
                    onValueChange = { archiveName = it },
                    singleLine = true,
                    label = { Text("اسم الأرشيف أو الهاتف") },
                    placeholder = { Text("مثلاً: هاتف العمل") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onCreateArchive(archiveName)
                    archiveName = ""
                    showCreateDialog = false
                }, enabled = archiveName.isNotBlank()) { Text("إنشاء") }
            },
            dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("إلغاء") } }
        )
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
private fun ArchiveCard(archive: SmsArchiveOverview, isOwner: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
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
            Text("الحالة: " + file.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportPreviewCard(
    preview: SmsArchiveImportPreview,
    excludeKnownCarriers: Boolean,
    excludeAdvertisements: Boolean,
    allowedSendersText: String,
    allowedPhrasesText: String,
    onUpdateColumn: (String, SmsColumnRole, Int?) -> Unit,
    onOwnerIdentityChange: (String, String) -> Unit,
    onIncludeSheet: (String, Boolean) -> Unit,
    onExcludeCarriersChange: (Boolean) -> Unit,
    onExcludeAdvertisementsChange: (Boolean) -> Unit,
    onAllowedSendersChange: (String) -> Unit,
    onAllowedPhrasesChange: (String) -> Unit,
    onStartImport: () -> Unit,
    enabled: Boolean
) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("مراجعة ملف الاستيراد", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(preview.fileName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value = preview.ownerName.orEmpty(), onValueChange = { onOwnerIdentityChange(it, preview.ownerPhone.orEmpty()) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("اسم صاحب الهاتف (اختياري)") })
            OutlinedTextField(value = preview.ownerPhone.orEmpty(), onValueChange = { onOwnerIdentityChange(preview.ownerName.orEmpty(), it) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("رقم الهاتف المفرغ — مطلوب لهذا القالب") }, supportingText = { Text("لا يُستنتج الرقم من التاريخ أو أرقام الرسائل.") })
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
            OutlinedTextField(
                value = allowedSendersText,
                onValueChange = onAllowedSendersChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("مرسلون مستثنون من الحذف") },
                supportingText = { Text("اكتب معرّفات المرسلين مفصولة بفواصل أو أسطر.") },
                minLines = 1,
                maxLines = 3
            )
            OutlinedTextField(
                value = allowedPhrasesText,
                onValueChange = onAllowedPhrasesChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("عبارات يجب الاحتفاظ برسائلها") },
                supportingText = { Text("أي رسالة تحتوي إحدى هذه العبارات ستُحفظ.") },
                minLines = 1,
                maxLines = 3
            )
            Divider()
            preview.sheets.forEach { sheet ->
                Divider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = sheet.include, onCheckedChange = { onIncludeSheet(sheet.sheetName, it) })
                    Column(Modifier.weight(1f)) {
                        Text(sheet.sheetName, fontWeight = FontWeight.SemiBold)
                        Text(
                            sheet.headers.size.toString() + " أعمدة • " + if (sheet.hasHeaderRow) "صف عناوين مكتشف" else "دون صف عناوين",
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
                        ColumnIndexField("المرسل", sheet.senderColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.SENDER, it) }
                        ColumnIndexField("المستقبل", sheet.receiverColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.RECEIVER, it) }
                        ColumnIndexField("رقم الطرف", sheet.peerPhoneColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.PEER_PHONE, it) }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ColumnIndexField("الاتجاه", sheet.directionColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.DIRECTION, it) }
                        ColumnIndexField("اسم الطرف", sheet.peerNameColumn, sheet.headers.size, true) { onUpdateColumn(sheet.sheetName, SmsColumnRole.PEER_NAME, it) }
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
            Button(onClick = onStartImport, enabled = enabled && preview.sheets.any { it.include && it.isComplete }, modifier = Modifier.fillMaxWidth()) {
                Text("بدء الاستيراد في الخلفية")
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
            Column(Modifier.weight(1f).padding(horizontal = 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(savedName ?: conversation.peerName?.takeIf(String::isNotBlank) ?: conversation.peerPhone, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (savedName != null || !conversation.peerName.isNullOrBlank()) Text(conversation.peerPhone, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(conversation.lastMessageBody, style = MaterialTheme.typography.bodySmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    SimpleDateFormat("yyyy/MM/dd  hh:mm a", Locale("ar")).format(Date(timestamp))
