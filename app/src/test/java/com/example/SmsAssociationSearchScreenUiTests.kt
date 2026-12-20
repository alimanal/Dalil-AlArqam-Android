package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.data.db.entity.SmsMessageEntity
import com.example.ui.screens.SmsAssociationSearchScreen
import com.example.ui.theme.DaleelTheme
import com.example.ui.viewmodel.SmsArchiveUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsAssociationSearchScreenUiTests {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun associationSearchShowsArchiveAndDumpNamesForEachResult() {
        val association = SmsArchiveAssociation(
            archiveId = 12L,
            archiveName = "تفريغات عام 2020",
            sourceFileId = 44L,
            sourceFileName = "رسائل محمد أحمد محسن.xlsx",
            peerPhone = "+967771234567",
            lastTimestamp = 1_700_000_000_000L,
            messageCount = 18L,
            lastMessageBody = "موعد اللقاء غداً",
            peerName = "محمد أحمد محسن"
        )
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(
                        associationQuery = "0771234567",
                        associations = listOf(association)
                    ),
                    onSearch = {},
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }
        composeRule.onNodeWithText("البحث عن ارتباطات الرسائل").assertIsDisplayed()
        composeRule.onNodeWithText("1.").assertIsDisplayed()
        composeRule.onNodeWithText("تفريغات عام 2020 / رسائل محمد أحمد محسن.xlsx").assertIsDisplayed()
        composeRule.onNodeWithText("محمد أحمد محسن").assertIsDisplayed()
    }

    @Test
    fun ownerCanSearchByPhoneAndStillSeeArchiveContext() {
        val association = SmsArchiveAssociation(
            archiveId = 31L,
            archiveName = "حسين حسن",
            sourceFileId = 80L,
            sourceFileName = "SMS_2020_11.xlsx",
            peerPhone = "+967770250520",
            lastTimestamp = 1_700_000_000_000L,
            messageCount = 6L,
            lastMessageBody = "رسالة محفوظة",
            peerName = "أحمد جهة الاتصال",
            ownerName = "حسين حسن"
        )
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(
                        associationQuery = "+967770250520",
                        associations = listOf(association)
                    ),
                    onSearch = {},
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("رقم الهاتف").assertIsDisplayed()
        composeRule.onNodeWithText("صاحب التفريغ: حسين حسن").assertIsDisplayed()
        composeRule.onAllNodesWithText("+967770250520").assertCountEquals(2)
    }

    @Test
    fun tappingAssociationOpensItsConversationContext() {
        val association = SmsArchiveAssociation(
            archiveId = 12L, archiveName = "تفريغات عام 2020",
            sourceFileId = 44L, sourceFileName = "رسائل الهاتف.xlsx",
            peerPhone = "+967771234567", lastTimestamp = 1_700_000_000_000L,
            messageCount = 2L, lastMessageBody = "رسالة أخيرة", peerName = "محمد"
        )
        var selected: SmsArchiveAssociation? = null
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(associationQuery = "0771234567", associations = listOf(association)),
                    onSearch = {},
                    onOpenConversation = { selected = it },
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }
        composeRule.onNodeWithText("رسالة أخيرة").performClick()
        assertEquals(association, selected)
    }
    @Test
    fun selectedConversationHighlightsMessagesRelatedToTheLookupNumber() {
        val association = SmsArchiveAssociation(
            archiveId = 31L,
            archiveName = "أرشيف المطابقة",
            sourceFileId = 32L,
            sourceFileName = "مطابقة.xlsx",
            peerPhone = "+967700000001",
            lastTimestamp = 1_700_000_000_000L,
            messageCount = 1L,
            lastMessageBody = "رقمي هو 00967771234567",
            peerName = "جهة أخرى"
        )
        val message = SmsMessageEntity(
            id = 33L,
            archiveId = 31L,
            sourceFileId = 32L,
            sheetName = "Sheet1",
            rowNumber = 1L,
            senderRaw = "+967700000001",
            receiverRaw = "+967700000002",
            senderNormalized = "+967700000001",
            receiverNormalized = "+967700000002",
            body = "رقمي هو 00967771234567",
            timestampMs = 1_700_000_000_000L,
            importedAt = 1_700_000_000_000L
        )
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(
                        associationQuery = "+967771234567",
                        normalizedLookupPhone = "+967771234567",
                        selectedAssociation = association,
                        messages = listOf(message)
                    ),
                    onSearch = {},
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_association_relevant_message").assertIsDisplayed()
        composeRule.onNodeWithText("مطابقة الرقم").assertIsDisplayed()
    }

    @Test
    fun standardUserAssociationResultsDoNotExposeArchiveBrowsingMetadata() {
        val association = SmsArchiveAssociation(
            archiveId = 21L, archiveName = "مسار خاص", sourceFileId = 91L,
            sourceFileName = "تفريغ خاص.xlsx", peerPhone = "+967771234567",
            lastTimestamp = 1_700_000_000_000L, messageCount = 3L,
            lastMessageBody = "رسالة مرتبطة بالرقم", peerName = "جهة الاتصال",
            ownerName = "صاحب الأرشيف"
        )
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(associationQuery = "+967712345678", associations = listOf(association)),
                    isOwner = false,
                    onSearch = {}, onOpenConversation = {}, onCloseConversation = {},
                    onLoadMoreMessages = {}, onBack = {}
                )
            }
        }
        composeRule.onNodeWithText("رقم الهاتف").assertIsDisplayed()
        composeRule.onAllNodesWithText("مسار خاص").assertCountEquals(0)
        composeRule.onAllNodesWithText("تفريغ خاص.xlsx").assertCountEquals(0)
        composeRule.onAllNodesWithText("صاحب التفريغ: صاحب الأرشيف").assertCountEquals(0)
        composeRule.onNodeWithText("رسالة مرتبطة بالرقم").assertIsDisplayed()
    }

    @Test
    fun standardUserConversationDoesNotExposeArchiveOrSourceFileNames() {
        val association = SmsArchiveAssociation(
            archiveId = 22L,
            archiveName = "مسار أرشيف سري",
            sourceFileId = 92L,
            sourceFileName = "تفريغ هاتف خاص.xlsx",
            peerPhone = "+967771234567",
            lastTimestamp = 1_700_000_000_000L,
            messageCount = 2L,
            lastMessageBody = "رسالة مرتبطة بالرقم",
            peerName = "جهة الاتصال"
        )
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(
                        associationQuery = association.peerPhone,
                        selectedAssociation = association
                    ),
                    isOwner = false,
                    onSearch = {},
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText(association.peerPhone).assertIsDisplayed()
        composeRule.onAllNodesWithText(association.archiveName).assertCountEquals(0)
        composeRule.onAllNodesWithText(association.sourceFileName).assertCountEquals(0)
        composeRule.onAllNodesWithText(
            "محادثة محفوظة • ${association.archiveName} • ${association.sourceFileName}"
        ).assertCountEquals(0)
    }

    @Test
    fun openedAssociationHeaderWrapsLongIdentityAndSourceMetadata() {
        val association = SmsArchiveAssociation(
            archiveId = 15L,
            archiveName = "أرشيف الرسائل النصية المحفوظة لعام 2026",
            sourceFileId = 52L,
            sourceFileName = "تفريغ رسائل محمد أحمد محسن والجهات المرتبطة به.xlsx",
            peerPhone = "+967771234567",
            lastTimestamp = 1_700_000_000_000L,
            messageCount = 14L,
            lastMessageBody = "هذه آخر رسالة محفوظة في الأرشيف",
            peerName = "محمد أحمد محسن صاحب الاسم الطويل"
        )

        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(selectedAssociation = association),
                    onSearch = {},
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("محمد أحمد محسن صاحب الاسم الطويل").assertIsDisplayed()
        composeRule.onNodeWithText(
            "محادثة محفوظة • ${association.archiveName} • ${association.sourceFileName}"
        ).assertIsDisplayed()
        composeRule.onNodeWithText(association.peerPhone).assertIsDisplayed()
    }

    @Test
    fun internationalAssociationDisplaysItsResolvedCountry() {
        val association = SmsArchiveAssociation(
            archiveId = 14L, archiveName = "رسائل دولية",
            sourceFileId = 51L, sourceFileName = "messages.xlsx",
            peerPhone = "+966501234567", lastTimestamp = 1_700_000_000_000L,
            messageCount = 4L, lastMessageBody = "Hello", peerName = "جهة خارجية"
        )
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(
                        associationQuery = "+966551234567",
                        associations = listOf(association)
                    ),
                    onSearch = {},
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("رقم دولي", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("السعودية", substring = true).assertIsDisplayed()
    }

    @Test
    fun associationSearchClearsPhoneFieldAfterSubmittingQuery() {
        var submittedPhone = ""
        composeRule.setContent {
            DaleelTheme {
                SmsAssociationSearchScreen(
                    state = SmsArchiveUiState(),
                    onSearch = { submittedPhone = it },
                    onOpenConversation = {},
                    onCloseConversation = {},
                    onLoadMoreMessages = {},
                    onBack = {}
                )
            }
        }

        val phoneField = composeRule.onNodeWithTag("sms_association_phone_input")
        phoneField.performTextInput("712345678")
        composeRule.onNodeWithTag("sms_association_search_button").performClick()

        assertEquals("712345678", submittedPhone)
        assertEquals(
            "The submitted phone input must be cleared while its label and placeholder remain available.",
            "",
            phoneField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        )
    }
}
