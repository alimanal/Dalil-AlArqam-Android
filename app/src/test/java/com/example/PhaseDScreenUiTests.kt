package com.example

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.example.security.PinVerificationResult
import com.example.ui.screens.AppInfoScreen
import com.example.ui.screens.BackupRestoreScreen
import com.example.ui.screens.ManageDatabaseScreen
import com.example.ui.screens.ManageSourcesScreen
import com.example.ui.theme.DaleelTheme
import com.example.ui.viewmodel.BackupUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhaseDScreenUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appInfoScreenDisplaysPrivacyPermissionsAndPlatformSections() {
        composeRule.setContent {
            DaleelTheme {
                AppInfoScreen()
            }
        }

        val appInfoList = composeRule.onNodeWithTag("app_info_screen")
        appInfoList.assertIsDisplayed()
        appInfoList.performScrollToNode(hasText("عن التطبيق"))
        composeRule.onNodeWithText("عن التطبيق").assertIsDisplayed()
        appInfoList.performScrollToNode(hasText("الخصوصية والتشفير الفعلي"))
        composeRule.onNodeWithText("الخصوصية والتشفير الفعلي").assertIsDisplayed()
        appInfoList.performScrollToNode(hasText("شرح الصلاحيات المطلوبة"))
        composeRule.onNodeWithText("شرح الصلاحيات المطلوبة").assertIsDisplayed()
        appInfoList.performScrollToNode(hasText("قيود نظام Android والشركات المصنعة (بكل شفافية)"))
        composeRule.onNodeWithText("قيود نظام Android والشركات المصنعة (بكل شفافية)").assertIsDisplayed()
    }

    @Test
    fun manageSourcesScreenExplainsEmptyStateWhenNoSourcesAreImported() {
        composeRule.setContent {
            DaleelTheme {
                ManageSourcesScreen(
                    sources = emptyList(),
                    selectedSourceEntries = emptyList(),
                    onSelectSource = {},
                    onDeleteSource = {}
                )
            }
        }

        composeRule.onNodeWithTag("manage_sources_screen").assertIsDisplayed()
        composeRule.onNodeWithText("لا توجد ملفات أو قواعد مستوردة").assertIsDisplayed()
        composeRule.onNodeWithText(
            "ستظهر هنا جميع ملفات Excel و CSV و VCF وقواعد SQLite مع تفاصيل التتبع لكل مصدر."
        ).assertIsDisplayed()
    }

    @Test
    fun manageDatabaseScreenShowsEmptyStateAndManualEntryAction() {
        composeRule.setContent {
            DaleelTheme {
                ManageDatabaseScreen(
                    initialTab = 0,
                    allEntries = emptyList(),
                    nameOnlyEntries = emptyList(),
                    duplicates = emptyList(),
                    phonesMultiNames = emptyList(),
                    namesMultiPhones = emptyList(),
                    categories = emptyList(),
                    onAddManualEntry = { _, _, _ -> },
                    onEditEntry = { _, _, _, _ -> },
                    onDeleteEntry = {},
                    onInspectPhone = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("manage_database_screen").assertIsDisplayed()
        composeRule.onNodeWithText("إدارة سجلات الدليل").assertIsDisplayed()
        composeRule.onNodeWithText("لا توجد سجلات بعد").assertIsDisplayed()
        composeRule.onNodeWithTag("add_manual_entry_fab").assertIsDisplayed()
    }

    @Test
    fun backupActionsRespectManagerAndOrdinaryUserRoles() {
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = true,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _ -> },
                    onInspectBackup = { _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        composeRule.onNodeWithTag("backup_restore_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("export_backup_button").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_backup_button").assertIsDisplayed()

        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = false,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _ -> },
                    onInspectBackup = { _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        composeRule.onNodeWithTag("restore_backup_button").assertIsDisplayed()
        composeRule.onAllNodesWithTag("export_backup_button").assertCountEquals(0)
    }

}
