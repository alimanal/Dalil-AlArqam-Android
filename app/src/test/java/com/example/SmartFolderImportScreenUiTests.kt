package com.example
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.domain.importer.ImportWorker
import com.example.ui.screens.ImportSpreadsheetScreen
import com.example.ui.viewmodel.SpreadsheetImportUiState
import org.junit.Rule
import org.junit.Test
class SmartFolderImportScreenUiTests {
    @get:Rule val composeRule = createComposeRule()
    @Test fun showsOwnerEditorAndDiscoveredFileSummary() {
        val source = ImportWorker.SerializableSpreadsheetSource(
            order = 1, fileName = "Contacts.xlsx", sourceType = "XLSX",
            filePath = "/tmp/Contacts.xlsx", ownerName = "محمد صالح",
            pathSegments = listOf("تفريغات ٢٠٢٠", "محمد صالح"), recordCount = 12)
        composeRule.setContent {
            MaterialTheme {
                ImportSpreadsheetScreen(
                    state = SpreadsheetImportUiState(fileName = "مجموعة ملفات (1)",
                        stagedSources = listOf(source), excludedFilesCount = 2),
                    onFilesPicked = {}, onFolderPicked = {}, onUpdateMapping = {},
                    onGeneratePreview = {}, onCommitImportWithPin = {},
                    onApplyReimportWithPin = { _, _, _ -> }, onCancelImport = {}, onReset = {},
                    onUpdateFolderSource = { _, _, _ -> })
            }
        }
        composeRule.onNodeWithText("اكتشاف ملفات دليل الهاتف").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_owner_1").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات الدليل: 1 — المستبعدة تلقائياً: 2").assertIsDisplayed()
    }
}
