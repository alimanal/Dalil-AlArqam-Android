package com.example.ui.screens

import androidx.compose.ui.text.input.ImeAction

import com.example.ui.components.rememberKeyboardDismissActions

import com.example.ui.theme.DaleelShapes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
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
import com.example.domain.sms.SmsPhoneLookupTokens
import com.example.domain.sms.SmsPhoneReferenceMatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SmsAssociationSearchScreen(
    state: SmsArchiveUiState,
    onSearch: (String) -> Unit,
    onOpenConversation: (SmsArchiveAssociation) -> Unit,
    onCloseConversation: () -> Unit,
    onLoadMoreMessages: () -> Unit,
    onBack: () -> Unit,
    isOwner: Boolean = true
) {
    var phone by remember { mutableStateOf(state.associationQuery) }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp)) {
        if (state.selectedAssociation == null) {
            DaleelSectionHeader(
                title = "البحث عن ارتباطات الرسائل",
                subtitle = "أدخل رقم الهاتف؛ تُستخرج كل الرسائل التي يظهر فيها الرقم مرسلاً أو مستقبلاً عبر جميع التفريغات."
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                shape = DaleelShapes.large,
                value = phone,
                onValueChange = { phone = it },
                modifier = Modifier.fillMaxWidth().testTag("sms_association_phone_input"),
                singleLine = true,
                label = { Text("رقم الهاتف") },
                placeholder = { Text("712345678 أو +967712345678") }
            ,
                keyboardActions = rememberKeyboardDismissActions(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    val submittedPhone = phone
                    phone = ""
                    onSearch(submittedPhone)
                },
                enabled = phone.isNotBlank() && !state.isSearching,
                modifier = Modifier.fillMaxWidth().testTag("sms_association_search_button")
            ) { Text(if (state.isSearching) "جارٍ البحث…" else "البحث في كل الأرشيفات") }
            state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            state.infoMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            if (state.isSearching) LinearProgressIndicator(Modifier.fillMaxWidth())
            val associationListState = rememberLazyListState()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = associationListState,
                    modifier = Modifier.fillMaxSize().testTag("sms_association_results"),
                    contentPadding = PaddingValues(top = 10.dp, bottom = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    itemsIndexed(state.associations, key = { _, item -> "${item.archiveId}:${item.sourceFileId}:${item.peerPhone}" }) { index, association ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("${index + 1}.", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            Box(Modifier.weight(1f)) {
                                AssociationCard(association, showArchiveContext = isOwner) { onOpenConversation(association) }
                            }
                        }
                    }
                }
                DaleelLazyListScrollbar(
                    associationListState,
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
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
                            association.peerName?.takeIf(String::isNotBlank) ?: association.peerPhone,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            softWrap = true
                        )
                        Text(
                            association.peerPhone,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.Message,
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
                        "محادثة محفوظة • ${association.archiveName} • ${association.sourceFileName}",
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
            val conversationListState = rememberLazyListState()
            Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = conversationListState,
                modifier = Modifier.fillMaxSize()
                    .testTag("sms_association_conversation"),
                contentPadding = PaddingValues(start = 12.dp, top = 14.dp, end = 12.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                itemsIndexed(state.messages, key = { _, message -> message.id }) { index, message ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("${index + 1}.", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box(Modifier.weight(1f)) {
                            AssociationMessageBubble(
                                message = message,
                                lookupPhone = state.normalizedLookupPhone,
                                isArchiveOwner = state.selectedAssociation?.ownerPhone == state.normalizedLookupPhone
                            )
                        }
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
                conversationListState,
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 1.dp)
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
            Icon(Icons.AutoMirrored.Filled.Message, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).widthIn(min = 0.dp).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(association.peerName?.takeIf(String::isNotBlank) ?: association.peerPhone,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(association.peerPhone, style = MaterialTheme.typography.labelSmall)
                if (showArchiveContext) {
                    association.ownerName?.takeIf(String::isNotBlank)?.let { owner ->
                        Text(
                            "صاحب التفريغ: $owner",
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
private fun AssociationMessageBubble(
    message: SmsMessageEntity,
    lookupPhone: String,
    isArchiveOwner: Boolean
) {
    val normalizedLookup = PhoneNormalizer.normalize(lookupPhone, "YE")
    val bodyMatches = normalizedLookup.isValid && runCatching {
        SmsPhoneReferenceMatcher.containsReference(
            message.body,
            SmsPhoneLookupTokens.from(normalizedLookup)
        )
    }.getOrDefault(false)
    val isRelevant = isArchiveOwner ||
        message.senderNormalized == lookupPhone ||
        message.receiverNormalized == lookupPhone ||
        bodyMatches
    val outgoing = message.senderNormalized == lookupPhone
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 312.dp)
                    .then(
                        if (isRelevant) Modifier.testTag("sms_association_relevant_message")
                        else Modifier
                    ),
                color = if (outgoing) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                border = if (isRelevant) {
                    androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.85f)
                    )
                } else null,
                shape = RoundedCornerShape(
                    topStart = 19.dp,
                    topEnd = 19.dp,
                    bottomStart = if (outgoing) 19.dp else 5.dp,
                    bottomEnd = if (outgoing) 5.dp else 19.dp
                )
            ) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) {
                    Text(
                        text = message.body,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isRelevant) {
                        Text(
                            "مطابقة الرقم",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.align(Alignment.End).padding(top = 3.dp)
                        )
                    }
                }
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
    SimpleDateFormat("h:mm a", Locale.forLanguageTag("ar")).format(Date(timestamp))

private fun formatAssociationDate(timestamp: Long): String =
    SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale.getDefault()).format(Date(timestamp))
