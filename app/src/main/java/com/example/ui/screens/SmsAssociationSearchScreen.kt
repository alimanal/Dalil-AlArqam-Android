package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Message
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.data.db.entity.SmsMessageEntity
import com.example.ui.viewmodel.SmsArchiveUiState
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.components.DaleelLazyListScrollbar
import com.example.domain.normalization.PhoneNormalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SmsAssociationSearchScreen(
    state: SmsArchiveUiState,
    onSearch: (String) -> Unit,
    onOpenConversation: (SmsArchiveAssociation) -> Unit,
    @Suppress("UNUSED_PARAMETER") onCloseConversation: () -> Unit,
    onLoadMoreMessages: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onBack: () -> Unit,
    isOwner: Boolean = true
) {
    var phone by rememberSaveable { mutableStateOf(state.associationQuery) }
    val resultsListState = rememberLazyListState()
    val conversationListState = rememberLazyListState()
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp)) {
        if (state.selectedAssociation == null) {
            DaleelSectionHeader(
                title = "البحث عن ارتباطات الرسائل",
                subtitle = "أدخل رقم الهاتف؛ تُستخرج كل الرسائل التي يظهر فيها الرقم مرسلاً أو مستقبلاً عبر جميع التفريغات."
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = phone,
                onValueChange = { phone = it },
                modifier = Modifier.fillMaxWidth().testTag("sms_association_phone_input"),
                singleLine = true,
                label = { Text("رقم الهاتف") },
                placeholder = { Text("712345678 أو +967712345678") }
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onSearch(phone) },
                enabled = phone.isNotBlank() && !state.isSearching,
                modifier = Modifier.fillMaxWidth().testTag("sms_association_search_button")
            ) { Text(if (state.isSearching) "جارٍ البحث…" else "البحث في كل الأرشيفات") }
            state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            state.infoMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            if (state.isSearching) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = resultsListState,
                    modifier = Modifier.fillMaxSize().testTag("sms_association_results"),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    itemsIndexed(
                        state.associations,
                        key = { _, item -> "${item.archiveId}:${item.sourceFileId}:${item.peerPhone}" }
                    ) { index, association ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "النتيجة ${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            AssociationCard(association, showArchiveContext = isOwner) {
                                onOpenConversation(association)
                            }
                        }
                    }
                }
                DaleelLazyListScrollbar(
                    state = resultsListState,
                    modifier = Modifier.align(Alignment.CenterEnd)
                        .padding(end = 3.dp, top = 8.dp, bottom = 8.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                )
            }
        } else {
            val association = state.selectedAssociation!!
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                association.peerName?.firstOrNull()?.uppercase()
                                    ?: "؟",
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Column(
                        Modifier.weight(1f).widthIn(min = 0.dp).padding(horizontal = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            if (isOwner) association.ownerName?.takeIf(String::isNotBlank)
                                ?: association.archiveName
                            else association.peerName?.takeIf(String::isNotBlank) ?: association.peerPhone,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            softWrap = true
                        )
                        Text(
                            if (isOwner) association.ownerPhone?.takeIf(String::isNotBlank)
                                ?: association.peerPhone
                            else association.peerPhone,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        Icons.Filled.Message,
                        contentDescription = "محادثة مؤرشفة",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                }
            }
            if (isOwner) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Text(
                        "نتيجة من التفريغ • ${association.archiveName} • ${association.sourceFileName}",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = true
                    )
                }
            }
            if (state.isLoadingMoreMessages && state.messages.isEmpty()) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = conversationListState,
                    modifier = Modifier.fillMaxSize().testTag("sms_association_conversation"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    itemsIndexed(state.messages, key = { _, message -> message.id }) { index, message ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "رسالة ${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            AssociationMessageBubble(message, state.normalizedLookupPhone)
                        }
                    }
                    if (state.hasMoreMessages || state.isLoadingMoreMessages) {
                        item {
                            OutlinedButton(
                                onClick = onLoadMoreMessages,
                                enabled = !state.isLoadingMoreMessages,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                            ) {
                                Text(
                                    if (state.isLoadingMoreMessages) "جارٍ تحميل بقية الرسائل…"
                                    else "تحميل رسائل أقدم"
                                )
                            }
                        }
                    }
                }
                DaleelLazyListScrollbar(
                    state = conversationListState,
                    modifier = Modifier.align(Alignment.CenterEnd)
                        .padding(end = 3.dp, top = 8.dp, bottom = 8.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                )
            }
            state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun AssociationCard(
    association: SmsArchiveAssociation,
    showArchiveContext: Boolean,
    onClick: () -> Unit
) {
    val peerPhone = remember(association.peerPhone) {
        PhoneNormalizer.normalize(association.peerPhone, "YE")
    }
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Message, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).widthIn(min = 0.dp).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (showArchiveContext) association.ownerName?.takeIf(String::isNotBlank) ?: association.archiveName
                    else association.peerName?.takeIf(String::isNotBlank) ?: association.peerPhone,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (showArchiveContext) association.ownerPhone?.takeIf(String::isNotBlank) ?: association.peerPhone
                    else association.peerPhone,
                    style = MaterialTheme.typography.labelSmall
                )
                if (showArchiveContext) {
                    association.peerName?.takeIf(String::isNotBlank)?.let { peerName ->
                        Text(
                            "الاسم المرتبط: $peerName",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (peerPhone.isValid && peerPhone.countryName.isNotBlank()) {
                    Text(
                        "الدولة: ${peerPhone.countryName}" +
                            if (peerPhone.isInternational) " • رقم دولي" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (showArchiveContext) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Folder, null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            association.archiveName + " / " + association.sourceFileName,
                            modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            softWrap = true
                        )
                    }
                }
                Text(
                    association.lastMessageBody,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(association.messageCount.toString() + " رسالة", style = MaterialTheme.typography.labelSmall)
                Text(formatAssociationDate(association.lastTimestamp), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AssociationMessageBubble(message: SmsMessageEntity, lookupPhone: String) {
    // The lookup number is the archive owner: messages sent by it are outgoing.
    val outgoing = message.senderNormalized == lookupPhone
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 312.dp),
                color = if (outgoing) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(
                    topStart = 19.dp,
                    topEnd = 19.dp,
                    bottomStart = if (outgoing) 19.dp else 5.dp,
                    bottomEnd = if (outgoing) 5.dp else 19.dp
                )
            ) {
                Text(
                    text = message.body,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = formatAssociationTime(message.timestampMs),
            modifier = Modifier
                .align(if (outgoing) Alignment.End else Alignment.Start)
                .padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatAssociationTime(timestamp: Long): String =
    SimpleDateFormat("h:mm a", Locale("ar")).format(Date(timestamp))

private fun formatAssociationDate(timestamp: Long): String =
    SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale.getDefault()).format(Date(timestamp))
