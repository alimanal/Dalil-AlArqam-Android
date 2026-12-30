package com.example

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.runtime.mutableStateOf
import com.example.data.db.dao.SmsMessageSearchHit
import com.example.data.db.dao.SmsArchiveOverview
import com.example.ui.screens.SmsArchiveScreen
import com.example.ui.theme.DaleelTheme
import com.example.ui.viewmodel.SmsArchiveUiState
import com.example.ui.viewmodel.SmsArchiveImportPreview
import com.example.ui.viewmodel.SmsSheetMappingDraft
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsArchiveScreenUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTextSearchHit() = SmsMessageSearchHit(
        messageId = 19L,
        archiveId = 4L,
        archiveName = "أرشيف الاختبار الخاص",
        sourceFileId = 7L,
        sourceFileName = "رسائل.xlsx",
        senderRaw = "777123456",
        receiverRaw = "711222333",
        senderNormalized = "967777123456",
        receiverNormalized = "967711222333",
        body = "موعد الاجتماع غداً الساعة العاشرة",
        timestampMs = 1_700_000_000_000L,
        peerNameRaw = "جهة الاختبار"
    )

    @Test
    fun ownerCanExplicitlyRetryAPausedSmsImportBatch() {
        var retryCalls = 0
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        pausedImportBatchId = "paused-batch",
                        errorMessage = "توقفت الدفعة بعد تعذر الوصول إلى ملف مؤقت."
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onRetryPausedImport = { retryCalls++ }
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_retry_paused_import").assertIsDisplayed().performClick()
        assertEquals(1, retryCalls)
    }

    @Test
    fun skippedFileDetailsAreHiddenWhileBackgroundImportIsRunning() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        isImporting = true,
                        importStage = "ملف 2 من 4 • جاري الاستيراد",
                        skippedFileCount = 3,
                        skippedFileIssues = listOf("ملف قديم.xlsx: خطأ معاينة سابق")
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        assertEquals(0, composeRule.onAllNodesWithText("تفاصيل الملفات أو المجلدات المتعذرة").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("ملف قديم.xlsx: خطأ معاينة سابق").fetchSemanticsNodes().size)
    }

    @Test
    fun ownerSeesTheThreePrimaryArchiveActionsAndCanCreatePathOrChooseFilesPeriod() {
        var folderPickerCalls = 0
        var periodFilePickerCalls = 0
        var createdPath: Triple<Int, Int?, String?>? = null
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = { folderPickerCalls++ },
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onCreateArchivePath = { year, month, note -> createdPath = Triple(year, month, note) },
                    onPickFilesForPeriod = { _, _ -> periodFilePickerCalls++ }
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_create_path").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_create_path_confirm").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(Triple(2020, null, null), createdPath)
        composeRule.onNodeWithTag("sms_archive_import_folders").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_import_files").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_files_target_confirm").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, folderPickerCalls)
        assertEquals(1, periodFilePickerCalls)
    }


    @Test
    fun ownerCanAddMultipleFoldersToBatchAndChooseCommonPeriodBeforeImport() {
        var addFolderCalls = 0
        var prepareCalls = 0
        var selectedCommonPeriod = Triple(false, null as Int?, null as Int?)
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        isFolderBatchPreparing = true,
                        folderBatchUseCommonPeriod = true,
                        folderBatchCommonYear = 2020,
                        folderBatchCommonMonth = 4,
                        folderBatchItems = listOf(
                            com.example.ui.viewmodel.SmsFolderBatchItemUi(
                                id = "a", displayName = "أحمد", fileCount = 2,
                                targetYear = 2020, targetMonth = 4, ownerLevel = 0, personalArchive = true
                            ),
                            com.example.ui.viewmodel.SmsFolderBatchItemUi(
                                id = "b", displayName = "محمد", fileCount = 1,
                                targetYear = 2020, targetMonth = 4, ownerLevel = 1, personalArchive = true
                            )
                        )
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = { addFolderCalls++ },
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onUpdateFolderBatchRouting = { common, year, month -> selectedCommonPeriod = Triple(common, year, month) },
                    onPrepareFolderBatch = { prepareCalls++ }
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasText("مجلد 1: أحمد"))
        composeRule.onNodeWithText("مجلد 1: أحمد").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasText("مجلد 2: محمد"))
        composeRule.onNodeWithText("مجلد 2: محمد").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_folder_batch_common_period"))
        composeRule.onNodeWithTag("sms_folder_batch_common_period").performClick()
        assertEquals(Triple(true, 2020, 4), selectedCommonPeriod)
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_folder_batch_independent_period"))
        composeRule.onNodeWithTag("sms_folder_batch_independent_period").performClick()
        assertEquals(Triple(false, null, null), selectedCommonPeriod)
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_folder_batch_add_another"))
        composeRule.onNodeWithTag("sms_folder_batch_add_another").performClick()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_folder_batch_prepare_import"))
        composeRule.onNodeWithTag("sms_folder_batch_prepare_import").assertIsDisplayed().performClick()
        assertEquals(1, addFolderCalls)
        assertEquals(1, prepareCalls)
        assertEquals(Triple(false, null, null), selectedCommonPeriod)
    }

    @Test
    fun hierarchyShowsLegacyArchivesAndNavigatesYearThenMonthToPeople() {
        val oldArchive = SmsArchiveOverview(
            id = 1, name = "أرشيف قديم", folderUri = null, createdAt = 1, updatedAt = 1,
            ownerName = "صاحب قديم", ownerPhone = null, fileCount = 1, messageCount = 5
        )
        val monthlyArchive = SmsArchiveOverview(
            id = 2, name = "أحمد", folderUri = null, createdAt = 2, updatedAt = 2,
            ownerName = "أحمد", ownerPhone = null, fileCount = 2, messageCount = 13,
            archiveYear = 2020, archiveMonth = 4
        )
        val screenState = mutableStateOf(SmsArchiveUiState(archives = listOf(oldArchive, monthlyArchive)))
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = screenState.value,
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onOpenArchiveYear = { year -> screenState.value = screenState.value.copy(archiveBrowseLevel = 1, archiveBrowseYear = year) },
                    onOpenArchiveMonth = { year, month -> screenState.value = screenState.value.copy(archiveBrowseLevel = 2, archiveBrowseYear = year, archiveBrowseMonth = month) },
                    onBackArchivePeriod = { screenState.value = screenState.value.copy(archiveBrowseLevel = (screenState.value.archiveBrowseLevel - 1).coerceAtLeast(0)) }
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_archive_general_header"))
        composeRule.onNodeWithText("أرشيفات عامة / بدون سنة").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasText("أرشيف قديم"))
        composeRule.onNodeWithText("أرشيف قديم").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_archive_year_2020"))
        composeRule.onNodeWithTag("sms_archive_year_2020").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_archive_month_2020_4"))
        composeRule.onNodeWithTag("sms_archive_month_open_2020_4").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(2, screenState.value.archiveBrowseLevel)
        assertEquals(2020, screenState.value.archiveBrowseYear)
        assertEquals(4, screenState.value.archiveBrowseMonth)

        // In the month-detail state the stable LazyColumn order is:
        // screen header, message search, management toolbar, month header,
        // quick-import actions, then the archived person.
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToIndex(3)
        composeRule.onNodeWithTag("sms_archive_month_detail_header").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToIndex(4)
        composeRule.onNodeWithTag("sms_month_import_folders").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_month_import_files").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToIndex(5)
        composeRule.onNodeWithText("أحمد").assertIsDisplayed()
    }

    @Test
    fun pendingFolderShowsOwnerLevelOptionsAndEditableGroup() {
        var selectedLevel = -1
        var selectedGroup = ""
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        pendingCollectionFolderName = "تفريغات شهر 3",
                        pendingFolderDisplayName = "تفريغات شهر 3",
                        pendingFolderTargetCollectionName = "تفريغات شهر 3",
                        pendingFolderOwnerGroups = listOf(
                            com.example.domain.importer.FolderOwnerGroupPreview(
                                key = "تفريغات شهر 3/أحمد صالح",
                                folderName = "أحمد صالح",
                                ownerName = "أحمد صالح",
                                fileCount = 2
                            )
                        ),
                        selectedPendingFolderOwnerKey = "تفريغات شهر 3/أحمد صالح"
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onPendingFolderOwnerLevelChange = { selectedLevel = it },
                    onSelectPendingFolderOwnerGroup = { selectedGroup = it }
                )
            }
        }

        composeRule.onNodeWithTag("sms_folder_owner_level_0").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_folder_owner_level_1").performClick()
        assertEquals(1, selectedLevel)
        composeRule.onNodeWithTag("sms_folder_owner_group_${"تفريغات شهر 3/أحمد صالح".hashCode()}")
            .performClick()
        assertEquals("تفريغات شهر 3/أحمد صالح", selectedGroup)
        composeRule.onNodeWithTag("sms_folder_owner_group_name").assertIsDisplayed()
    }

    @Test
    fun standardUserSeesArchiveEmptyStateWithoutOwnerImportControls() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(),
                    isOwner = false,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onAllNodesWithText("البحث عن محادثات رقم").assertCountEquals(0)
        composeRule.onAllNodesWithText("بحث في جميع أرشيفات الرسائل").assertCountEquals(0)
        composeRule.onNodeWithText("لا توجد أرشيفات بعد").assertIsDisplayed()
        composeRule.onNodeWithText("لم يشارك المالك أي أرشيف رسائل بعد.").assertIsDisplayed()
        composeRule.onAllNodesWithText("اختيار مجلد الهاتف").assertCountEquals(0)
        composeRule.onAllNodesWithText("إنشاء باسم يدوي").assertCountEquals(0)
    }

    @Test
    fun managerSeesSearchAcrossAllArchivesField() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onSearchMessagesAcrossArchives = {}
                )
            }
        }
        composeRule.onNodeWithTag("sms_archive_text_search").assertExists().assertIsDisplayed()
        composeRule.onNodeWithText("بحث في جميع أرشيفات الرسائل").assertExists()
    }

    @Test
    fun textSearchKeepsKeyboardFocusWhenSearchStatusAndResultsRecompose() {
        val hit = sampleTextSearchHit()
        val screenState = mutableStateOf(SmsArchiveUiState())
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = screenState.value,
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onSearchMessagesAcrossArchives = { value ->
                        screenState.value = screenState.value.copy(
                            messageSearchQuery = value,
                            messageSearchResults = if (value.length >= 2) listOf(hit) else emptyList(),
                            isSearchingMessageText = value.length >= 2,
                            infoMessage = if (value.length >= 2) "ظهرت نتائج البحث" else null
                        )
                    }
                )
            }
        }
        val searchField = composeRule.onNodeWithTag("sms_archive_text_search")
        searchField.performClick()
        searchField.performTextInput("مو")
        composeRule.waitForIdle()
        searchField.assertTextEquals("بحث في جميع أرشيفات الرسائل", "مو")
        searchField.assertIsFocused()
        searchField.performTextInput("عد")
        composeRule.waitForIdle()
        searchField.assertTextEquals("بحث في جميع أرشيفات الرسائل", "موعد")
        searchField.assertIsFocused()
        composeRule.onNodeWithText("ظهرت نتائج البحث").assertExists()
    }

    @Test
    fun managerSeesMessageSearchResultsAndCanOpenTheConversation() {
        var openedMessageId: Long? = null
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        messageSearchQuery = "موعد الاجتماع",
                        messageSearchResults = listOf(sampleTextSearchHit())
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onOpenMessageSearchConversation = { openedMessageId = it.messageId }
                )
            }
        }
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToNode(hasTestTag("sms_search_group_toggle_4"))
        composeRule.onNodeWithText("أرشيف الاختبار الخاص").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_search_group_toggle_4").assertTextEquals("+").performClick()
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToNode(hasText("موعد الاجتماع غداً الساعة العاشرة"))
        composeRule.onNodeWithText("موعد الاجتماع غداً الساعة العاشرة").assertIsDisplayed()
        composeRule.onNodeWithText("فتح المحادثة").performScrollTo().performClick()
        assertEquals(19L, openedMessageId)
    }

    @Test
    fun standardUserCannotSeeStaleManagerSearchConversation() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(selectedMessageSearchHit = sampleTextSearchHit()),
                    isOwner = false,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }
        composeRule.onAllNodesWithText("أرشيف الاختبار الخاص").assertCountEquals(0)
        composeRule.onAllNodesWithText("موعد الاجتماع غداً الساعة العاشرة").assertCountEquals(0)
        composeRule.onNodeWithText("لا توجد أرشيفات بعد").assertIsDisplayed()
    }

    @Test
    fun folderInspectionProgressShowsFileCountAndCurrentStage() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        isInspectingFile = true,
                        importProgressDone = 2L,
                        importProgressTotal = 5L,
                        importStage = "تحليل الملف 3 من 5: Messages.xlsx"
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {}, onDeleteArchive = {}, onRenameArchive = { _, _ -> },
                    onSelectArchive = {}, onPickExcel = {}, onPickExcelFolder = {}, onStartImport = {},
                    onUpdateColumn = { _, _, _ -> }, onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> }, onExcludeCarriersChange = {}, onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {}, onAllowedPhrasesChange = {}, onSearchPhone = {},
                    onOpenConversation = {}, onLoadMoreMessages = {}, onCloseConversation = {}, onBackToArchives = {}
                )
            }
        }
        composeRule.onNodeWithText("تحليل الملف 3 من 5: Messages.xlsx").assertIsDisplayed()
        composeRule.onNodeWithText("تم فحص 2 من 5 ملفاً (40٪)").assertIsDisplayed()
    }

    @Test
    fun backgroundImportProgressIsVisibleAndUsesProcessedRowCount() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        selectedArchiveId = 7L,
                        selectedArchiveName = "أرشيف هاتف الاختبار",
                        isImporting = true,
                        importProgressDone = 25L,
                        importProgressTotal = 100L,
                        importStage = "جاري حفظ رسائل Excel..."
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithText("جاري حفظ رسائل Excel...").assertIsDisplayed()
        composeRule.onNodeWithText("تمت معالجة 25 من 100 صفاً (25٪)").assertIsDisplayed()
        composeRule.onNodeWithText("أرشيف هاتف الاختبار").assertIsDisplayed()
    }
    @Test
    fun ownerCanCreateYearMonthPathAndChooseMultipleFilesForTheSelectedPeriod() {
        var selectedPath: Triple<Int, Int?, String?>? = null
        var filePickerPeriod: Pair<Int?, Int?>? = null
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {},
                    onCreateArchivePath = { year, month, note -> selectedPath = Triple(year, month, note) },
                    onPickFilesForPeriod = { year, month -> filePickerPeriod = year to month }
                )
            }
        }
        composeRule.onNodeWithTag("sms_archive_create_path").performClick()
        composeRule.onNodeWithTag("sms_archive_path_note").performTextInput("اختبار مسار أبريل")
        composeRule.onNodeWithTag("sms_archive_create_path_confirm").performScrollTo().performClick()
        assertEquals(Triple(2020, null, "اختبار مسار أبريل"), selectedPath)
        composeRule.onNodeWithTag("sms_archive_import_files").performClick()
        composeRule.onNodeWithTag("sms_archive_files_target_confirm").performClick()
        assertEquals(2020 to null, filePickerPeriod)
    }

    @Test
    fun archiveCollectionCanBeReopenedAndAcceptAnotherDumpLater() {
        val archive = SmsArchiveOverview(
            id = 21L,
            name = "حسين حسن — +967771234567",
            folderUri = null,
            createdAt = 1L,
            updatedAt = 2L,
            ownerName = "حسين حسن",
            ownerPhone = "+967771234567",
            fileCount = 2,
            messageCount = 12L,
            collectionName = "تفريغات عام 2020"
        )
        var pickedFileCollection: String? = null
        var pickedFolderCollection: String? = null
        val state = mutableStateOf(SmsArchiveUiState(archives = listOf(archive)))
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = state.value,
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = { pickedFileCollection = state.value.selectedCollectionName },
                    onPickExcelFolder = { pickedFolderCollection = state.value.selectedCollectionName },
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = { state.value = state.value.copy(selectedCollectionName = null) },
                    onSelectCollection = { name, collectionId -> state.value = state.value.copy(selectedCollectionName = name, selectedCollectionId = collectionId) }
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_archive_collection_تفريغات عام 2020"))
        composeRule.onNodeWithTag("sms_archive_collection_تفريغات عام 2020").performClick()
        composeRule.onNodeWithText("حسين حسن — +967771234567").assertIsDisplayed()
        composeRule.onNodeWithText("1.").assertExists()
        composeRule.onNodeWithTag("sms_archive_add_dump_to_collection").assertIsDisplayed().performClick()
        assertEquals("تفريغات عام 2020", pickedFileCollection)
        composeRule.onNodeWithTag("sms_archive_add_folder_to_collection").assertIsDisplayed().performClick()
        assertEquals("تفريغات عام 2020", pickedFolderCollection)
    }

    @Test
    fun archiveListDateFilterOpensDateRangePicker() {
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(),
                    isOwner = true,
                    onPickArchiveFolder = {}, onDeleteArchive = {}, onRenameArchive = { _, _ -> },
                    onSelectArchive = {}, onPickExcel = {}, onPickExcelFolder = {}, onStartImport = {},
                    onUpdateColumn = { _, _, _ -> }, onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> }, onExcludeCarriersChange = {}, onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {}, onAllowedPhrasesChange = {}, onSearchPhone = {},
                    onOpenConversation = {}, onLoadMoreMessages = {}, onCloseConversation = {}, onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_list_date_filter").performClick()
        composeRule.onNodeWithTag("sms_archive_list_date_picker").assertIsDisplayed()
        composeRule.onNodeWithText("إلغاء").performClick()
    }

    @Test
    fun messageSearchConversationOpensMaterialDateRangePicker() {
        val state = SmsArchiveUiState(selectedMessageSearchHit = sampleTextSearchHit())
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = state, isOwner = true,
                    onPickArchiveFolder = {}, onDeleteArchive = {}, onRenameArchive = { _, _ -> },
                    onSelectArchive = {}, onPickExcel = {}, onPickExcelFolder = {}, onStartImport = {},
                    onUpdateColumn = { _, _, _ -> }, onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> }, onExcludeCarriersChange = {}, onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {}, onAllowedPhrasesChange = {}, onSearchPhone = {},
                    onOpenConversation = {}, onLoadMoreMessages = {}, onCloseConversation = {}, onBackToArchives = {}
                )
            }
        }
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToNode(hasText("تصفية بالتاريخ"))
        composeRule.onNodeWithTag("sms_archive_date_range_filter").performClick()
        composeRule.onNodeWithTag("sms_archive_date_range_picker").assertIsDisplayed()
        composeRule.onNodeWithText("إلغاء").performClick()
    }

    @Test
    fun activeDateRangeCanBeClearedFromMessageConversation() {
        var requestedStart: Long? = 12_000L
        var requestedEnd: Long? = 34_000L
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        selectedMessageSearchHit = sampleTextSearchHit(),
                        messageSearchStartDateMs = 12_000L,
                        messageSearchEndDateMs = 34_000L
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {}, onDeleteArchive = {}, onRenameArchive = { _, _ -> },
                    onSelectArchive = {}, onPickExcel = {}, onPickExcelFolder = {}, onStartImport = {},
                    onUpdateColumn = { _, _, _ -> }, onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> }, onExcludeCarriersChange = {}, onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {}, onAllowedPhrasesChange = {}, onSearchPhone = {},
                    onOpenConversation = {}, onLoadMoreMessages = {}, onCloseConversation = {}, onBackToArchives = {},
                    onFilterMessageSearchConversationByDateRange = { start, end -> requestedStart = start; requestedEnd = end }
                )
            }
        }
        composeRule.onNodeWithTag("sms_archive_screen").performScrollToNode(hasText("مسح التصفية"))
        composeRule.onNodeWithTag("sms_archive_date_range_clear").performClick()
        assertEquals(null, requestedStart)
        assertEquals(null, requestedEnd)
    }

    @Test
    fun ownerCanChooseSmsFilesOrStartRecursiveFolderImportFromArchiveHome() {
        var filePickerCalls = 0
        var folderPickerCalls = 0
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = { filePickerCalls++ },
                    onPickExcelFolder = { folderPickerCalls++ },
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_import_files").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_files_target_confirm").performClick()
        composeRule.onNodeWithTag("sms_archive_import_folders").assertIsDisplayed().performClick()
        assertEquals(0, filePickerCalls)
        assertEquals(1, folderPickerCalls)
    }

    @Test
    fun ownerCanChooseSmsFilesOrStartRecursiveFolderImportInsideCollection() {
        var filePickerCalls = 0
        var folderPickerCalls = 0
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        selectedCollectionName = "تفريغات عام 2026",
                        selectedCollectionId = "collection-2026"
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = { filePickerCalls++ },
                    onPickExcelFolder = { folderPickerCalls++ },
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_add_dump_to_collection").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_add_folder_to_collection").assertIsDisplayed().performClick()
        assertEquals(1, filePickerCalls)
        assertEquals(1, folderPickerCalls)
    }

    @Test
    fun unidentifiedSmsWorkbookRequiresOwnerNameAndShowsPhoneAsOptional() {
        val preview = SmsArchiveImportPreview(
            fileName = "MessagesBackup.xlsx",
            stagedFilePath = "/tmp/messages.xlsx",
            contentHash = "content-hash",
            sheets = listOf(
                SmsSheetMappingDraft(
                    sheetName = "Messages",
                    headers = listOf("Sender", "Receiver", "Body", "Date"),
                    include = true,
                    hasHeaderRow = true,
                    headerRowNumber = 1L,
                    senderColumn = 0,
                    receiverColumn = 1,
                    bodyColumn = 2,
                    dateColumn = 3,
                    timeColumn = null,
                    requiresOwnerPhone = true,
                    requiresOwnerPhoneForDirection = true
                )
            ),
            requiresOwnerName = true
        )
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(preview = preview),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_owner_name").assertIsDisplayed()
        composeRule.onNodeWithText("اسم صاحب التفريغ (مطلوب)").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasText("رقم صاحب الهاتف (اختياري)"))
        composeRule.onNodeWithText("رقم صاحب الهاتف (اختياري)").assertIsDisplayed()
        composeRule.onNodeWithText(
            "لم يُستنتج اسم من الملف أو المجلد. أدخل الاسم قبل الاستيراد؛ رقم الهاتف اختياري ولن يُنشأ رقم افتراضي."
        ).assertIsDisplayed()
    }

    @Test
    fun ownerCanImportFilesOrFoldersInsideAHandsetArchiveThatBelongsToACollection() {
        var filePickerCalls = 0
        var folderPickerCalls = 0
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        selectedArchiveId = 42L,
                        selectedArchiveName = "يحيى محمد",
                        selectedCollectionName = "تفريغات عام 2026",
                        selectedCollectionId = "collection-2026"
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = { filePickerCalls++ },
                    onPickExcelFolder = { folderPickerCalls++ },
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_add_excel_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_add_excel_folder_button").assertIsDisplayed().performClick()
        assertEquals(1, filePickerCalls)
        assertEquals(1, folderPickerCalls)
    }

    @Test
    fun activeAndQueuedReviewItemsCanBeRemovedFromTheQueue() {
        val active = SmsArchiveImportPreview(
            fileName = "active.xlsx",
            stagedFilePath = "/tmp/sms-active-review.xlsx",
            contentHash = "active-hash",
            sheets = listOf(
                SmsSheetMappingDraft(
                    sheetName = "Messages",
                    headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
                    include = true,
                    hasHeaderRow = true,
                    headerRowNumber = 1L,
                    senderColumn = 0,
                    receiverColumn = 1,
                    bodyColumn = 4,
                    dateColumn = 2,
                    timeColumn = null,
                    requiresOwnerPhone = false
                )
            )
        )
        val queued = active.copy(
            fileName = "queued.xlsx",
            stagedFilePath = "/tmp/sms-queued-review.xlsx",
            contentHash = "queued-hash"
        )
        val removedPaths = mutableListOf<String>()
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        selectedCollectionName = "مسار المراجعة",
                        selectedCollectionId = "review-test",
                        preview = active,
                        queuedPreviews = listOf(queued)
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {}, onDeleteArchive = {}, onRenameArchive = { _, _ -> },
                    onSelectArchive = {}, onPickExcel = {}, onPickExcelFolder = {}, onStartImport = {},
                    onUpdateColumn = { _, _, _ -> }, onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> }, onExcludeCarriersChange = {}, onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {}, onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {}, onSearchPhone = {}, onOpenConversation = {},
                    onLoadMoreMessages = {}, onCloseConversation = {}, onBackToArchives = {},
                    onRemovePreview = { removedPaths += it }
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_archive_remove_active_preview"))
        composeRule.onNodeWithTag("sms_archive_remove_active_preview").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_archive_remove_queued_1"))
        composeRule.onNodeWithTag("sms_archive_remove_queued_1").assertIsDisplayed().performClick()
        assertEquals(listOf(active.stagedFilePath, queued.stagedFilePath), removedPaths)
    }
    @Test
    fun messageSearchResultsAreGroupedByArchiveAndCanCollapseAndExpand() {
        val first = sampleTextSearchHit()
        val hits = listOf(
            first,
            first.copy(messageId = 20L, body = "موعد الاجتماع المؤجل", timestampMs = first.timestampMs - 1_000L),
            first.copy(
                messageId = 21L,
                archiveId = 8L,
                archiveName = "أرشيف آخر",
                body = "موعد الاجتماع في الأرشيف الآخر",
                timestampMs = first.timestampMs - 2_000L
            )
        )
        composeRule.setContent {
            DaleelTheme {
                SmsArchiveScreen(
                    state = SmsArchiveUiState(
                        messageSearchQuery = "موعد الاجتماع",
                        messageSearchResults = hits
                    ),
                    isOwner = true,
                    onPickArchiveFolder = {},
                    onDeleteArchive = {},
                    onRenameArchive = { _, _ -> },
                    onSelectArchive = {},
                    onPickExcel = {},
                    onPickExcelFolder = {},
                    onStartImport = {},
                    onUpdateColumn = { _, _, _ -> },
                    onOwnerIdentityChange = { _, _ -> },
                    onIncludeSheet = { _, _ -> },
                    onExcludeCarriersChange = {},
                    onExcludeAdvertisementsChange = {},
                    onExcludeMissedCallNotificationsChange = {},
                    onAllowedSendersChange = {},
                    onAllowedPhrasesChange = {},
                    onSearchPhone = {},
                    onOpenConversation = {},
                    onLoadMoreMessages = {},
                    onCloseConversation = {},
                    onBackToArchives = {}
                )
            }
        }

        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasTestTag("sms_search_group_toggle_4"))
        composeRule.onAllNodesWithText("أرشيف الاختبار الخاص").assertCountEquals(1)
        composeRule.onNodeWithTag("sms_search_group_toggle_4").assertTextEquals("+")
        composeRule.onAllNodesWithText("موعد الاجتماع غداً الساعة العاشرة").assertCountEquals(0)

        composeRule.onNodeWithTag("sms_search_group_toggle_4").performClick()
        composeRule.onNodeWithTag("sms_search_group_toggle_4").assertTextEquals("−")
        composeRule.onNodeWithText("2 نتيجة مطابقة").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_archive_screen")
            .performScrollToNode(hasText("موعد الاجتماع غداً الساعة العاشرة"))
        composeRule.onNodeWithText("موعد الاجتماع غداً الساعة العاشرة").assertIsDisplayed()

        composeRule.onNodeWithTag("sms_search_group_toggle_4").performClick()
        composeRule.onNodeWithTag("sms_search_group_toggle_4").assertTextEquals("+")
        composeRule.onAllNodesWithText("موعد الاجتماع غداً الساعة العاشرة").assertCountEquals(0)
    }

}
