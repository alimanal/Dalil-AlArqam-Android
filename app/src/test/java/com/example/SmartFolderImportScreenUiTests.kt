package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.domain.importer.ImportWorker
import com.example.ui.screens.ImportSpreadsheetScreen
import com.example.ui.theme.DaleelTheme
import com.example.ui.viewmodel.SpreadsheetImportUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmartFolderImportScreenUiTests {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsOwnerEditorAndDiscoveredFileSummary() {
        val source = ImportWorker.SerializableSpreadsheetSource(
            order = 1,
            fileName = "Contacts.xlsx",
            sourceType = "XLSX",
            filePath = "/tmp/Contacts.xlsx",
            ownerName = "محمد صالح",
            pathSegments = listOf("تفريغات ٢٠٢٠", "محمد صالح"),
            recordCount = 12
        )
        composeRule.setContent {
            DaleelTheme {
                ImportSpreadsheetScreen(
                    state = SpreadsheetImportUiState(
                        fileName = "مجموعة ملفات (1)",
                        stagedSources = listOf(source),
                        excludedFilesCount = 2
                    ),
                    onFilesPicked = {},
                    onFolderPicked = {},
                    onUpdateMapping = {},
                    onGeneratePreview = {},
                    onCommitImportWithPin = {},
                    onApplyReimportWithPin = { _, _, _ -> },
                    onCancelImport = {},
                    onReset = {},
                    onUpdateFolderSource = { _, _, _ -> }
                )
            }
        }

        composeRule.onNodeWithText("اكتشاف ملفات دليل الهاتف").assertIsDisplayed()
        composeRule.onNodeWithTag("spreadsheet_import_screen")
            .performScrollToNode(hasTestTag("folder_owner_1"))
        composeRule.onNodeWithTag("folder_owner_1").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات قابلة للاستيراد: 1").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات متعذرة أو غير مدعومة: 2").assertIsDisplayed()
    }


    @Test
    fun showsOwnerFolderDepthOptionsAndEditableGroupPreview() {
        val source = ImportWorker.SerializableSpreadsheetSource(
            order = 1,
            fileName = "contacts.xlsx",
            sourceType = "XLSX",
            filePath = "/tmp/contacts.xlsx",
            ownerName = "أحمد صالح",
            pathSegments = listOf("تفريغات شهر 3", "أحمد صالح", "جوال 1"),
            recordCount = 10
        )
        composeRule.setContent {
            DaleelTheme {
                ImportSpreadsheetScreen(
                    state = SpreadsheetImportUiState(
                        fileName = "مجموعة ملفات (1)",
                        isFolderImport = true,
                        stagedSources = listOf(source),
                        folderOwnerGroups = listOf(
                            com.example.domain.importer.FolderOwnerGroupPreview(
                                key = "تفريغات شهر 3/أحمد صالح",
                                folderName = "أحمد صالح",
                                ownerName = "أحمد صالح",
                                fileCount = 1
                            )
                        ),
                        selectedFolderOwnerKey = "تفريغات شهر 3/أحمد صالح"
                    ),
                    onFilesPicked = {},
                    onFolderPicked = {},
                    onUpdateMapping = {},
                    onGeneratePreview = {},
                    onCommitImportWithPin = {},
                    onApplyReimportWithPin = { _, _, _ -> },
                    onCancelImport = {},
                    onReset = {},
                    onFolderOwnerLevelChange = {},
                    onSelectFolderOwnerGroup = {},
                    onUpdateFolderOwnerGroup = { _, _ -> }
                )
            }
        }
        composeRule.onNodeWithTag("spreadsheet_import_screen")
            .performScrollToNode(hasTestTag("folder_owner_level_0"))
        composeRule.onNodeWithTag("folder_owner_level_0").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_owner_level_1").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_owner_level_2").assertIsDisplayed()
        composeRule.onNodeWithTag("spreadsheet_import_screen")
            .performScrollToNode(hasTestTag("folder_owner_group_name"))
        composeRule.onNodeWithTag("folder_owner_group_name").assertIsDisplayed()
    }

    @Test
    fun doesNotRenderRejectedSheetRowsOrEvidenceInPreview() {
        composeRule.setContent {
            DaleelTheme {
                ImportSpreadsheetScreen(
                    state = SpreadsheetImportUiState(
                        excludedSheetsCount = 1,
                        sheetClassifications = listOf(
                            com.example.ui.viewmodel.FolderSheetClassification(
                                sheetName = "2 • SMS_export.xlsx • Sheet1",
                                type = com.example.domain.importer.SheetContentType.SMS,
                                confidencePercent = 100,
                                evidence = listOf("عُثر على ترويسات رسائل."),
                                recordCount = 20
                            )
                        )
                    ),
                    onFilesPicked = {},
                    onFolderPicked = {},
                    onUpdateMapping = {},
                    onGeneratePreview = {},
                    onCommitImportWithPin = {},
                    onApplyReimportWithPin = { _, _, _ -> },
                    onCancelImport = {},
                    onReset = {}
                )
            }
        }
        assertTrue(
            composeRule.onAllNodesWithText("SMS_export.xlsx", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            composeRule.onAllNodesWithText("الأوراق المستبعدة تلقائياً")
                .fetchSemanticsNodes().isEmpty()
        )
        composeRule.onNodeWithText("رسائل/مكالمات مستبعدة: 1", substring = true).assertIsDisplayed()
    }

    @Test
    fun hidesFolderScanSkipDetailsWhileBackgroundImportIsRunning() {
        composeRule.setContent {
            DaleelTheme {
                ImportSpreadsheetScreen(
                    state = SpreadsheetImportUiState(
                        isImporting = true,
                        excludedFilesCount = 4,
                        folderScanIssues = listOf("قديم.xlsx: تعذر فتح الملف قبل بدء الاستيراد"),
                        infoMessage = "جاري استيراد الملفات في الخلفية"
                    ),
                    onFilesPicked = {},
                    onFolderPicked = {},
                    onUpdateMapping = {},
                    onGeneratePreview = {},
                    onCommitImportWithPin = {},
                    onApplyReimportWithPin = { _, _, _ -> },
                    onCancelImport = {},
                    onReset = {}
                )
            }
        }

        assertTrue(
            composeRule.onAllNodesWithText("قديم.xlsx: تعذر فتح الملف قبل بدء الاستيراد")
                .fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun showsCurrentOwnerInBackgroundProgressMessage() {
        composeRule.setContent {
            DaleelTheme {
                ImportSpreadsheetScreen(
                    state = SpreadsheetImportUiState(
                        isImporting = true,
                        infoMessage = "جاري استيراد: محمد صالح الحداد — Contacts.xlsx",
                        importProgressDone = 0,
                        importProgressTotal = 1
                    ),
                    onFilesPicked = {},
                    onFolderPicked = {},
                    onUpdateMapping = {},
                    onGeneratePreview = {},
                    onCommitImportWithPin = {},
                    onApplyReimportWithPin = { _, _, _ -> },
                    onCancelImport = {},
                    onReset = {}
                )
            }
        }

        composeRule.onNodeWithText("جاري استيراد: محمد صالح الحداد — Contacts.xlsx").assertIsDisplayed()
    }
}
