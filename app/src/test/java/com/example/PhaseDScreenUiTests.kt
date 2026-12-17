package com.example

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollToNode
import com.example.caller.CallerPermissionsStatus
import com.example.data.preferences.UserPreferencesState
import com.example.security.PinVerificationResult
import com.example.security.BackupRecoveryIndexEntry
import com.example.ui.screens.AppInfoScreen
import com.example.ui.screens.BackupRestoreScreen
import com.example.ui.screens.CategoriesScreen
import com.example.ui.screens.ExceptionsScreen
import com.example.ui.screens.InvalidNumbersScreen
import com.example.ui.screens.ManageDatabaseScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.screens.ManageSourcesScreen
import com.example.ui.theme.DaleelTheme
import com.example.ui.viewmodel.BackupUiState
import org.junit.Assert.assertEquals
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
    fun manageSourcesDateFilterOpensDateRangePicker() {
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

        composeRule.onNodeWithTag("manage_sources_date_filter").performClick()
        composeRule.onNodeWithTag("manage_sources_date_picker").assertIsDisplayed()
        composeRule.onNodeWithText("إلغاء").performClick()
    }

    @Test
    fun manageDatabaseScreenShowsEmptyStateAndManualEntryAction() {
        composeRule.setContent {
            DaleelTheme {
                ManageDatabaseScreen(
                    initialTab = 0,
                    allEntries = emptyList(),
                    compactEntries = emptyList(),
                    nameOnlyEntries = emptyList(),
                    compactNameOnlyEntries = emptyList(),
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
        composeRule.onNodeWithTag("add_manual_entry_fab").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("إضافة سجل جديد").assertIsDisplayed()
        composeRule.onNodeWithText("رقم الهاتف (اختياري للسجلات بدون رقم)").assertIsDisplayed()
    }

    @Test
    fun exceptionEntryOpensKeyboardAwareBottomSheet() {
        composeRule.setContent {
            DaleelTheme {
                ExceptionsScreen(
                    exceptions = emptyList(),
                    onAddException = { _, _, _ -> },
                    onDeleteException = {}
                )
            }
        }

        composeRule.onNodeWithTag("add_exception_fab").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("إضافة رقم إلى الاستثناءات").assertIsDisplayed()
        composeRule.onNodeWithText("رقم الهاتف").assertIsDisplayed()
        composeRule.onNodeWithText("الوصف / السبب").assertIsDisplayed()
    }

    @Test
    fun categoryCreationOpensBottomSheetInsteadOfAlertDialog() {
        composeRule.setContent {
            DaleelTheme {
                CategoriesScreen(
                    categories = emptyList(),
                    onCreateCategory = { _, _, _ -> },
                    onUpdateCategory = {},
                    onDeleteCategory = {}
                )
            }
        }

        composeRule.onNodeWithTag("add_category_fab").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("إنشاء تصنيف جديد").assertIsDisplayed()
        composeRule.onNodeWithText("اسم التصنيف").assertIsDisplayed()
    }

    @Test
    fun managerCanSeeBothBackupExportAndRestoreActions() {
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = true,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        val backupList = composeRule.onNodeWithTag("backup_restore_screen")
        backupList.assertIsDisplayed()
        backupList.performScrollToNode(hasTestTag("export_backup_button"))
        composeRule.onNodeWithTag("export_backup_button").assertIsDisplayed()
        composeRule.onNodeWithTag("export_sms_backup_button").assertIsDisplayed()
        backupList.performScrollToNode(hasTestTag("restore_backup_button"))
        composeRule.onNodeWithTag("restore_backup_button").assertIsDisplayed()
    }

    @Test
    fun ordinaryUserWithoutDirectoryRestorePermissionCannotRestoreOrCreateBackups() {
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = false,
                    canRestoreDirectory = false,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        composeRule.onNodeWithTag("backup_restore_screen").assertIsDisplayed()
        composeRule.onAllNodesWithTag("restore_backup_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("export_backup_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("export_sms_backup_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_pin_input").assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_recovery_input").assertCountEquals(0)
        composeRule.onNodeWithText(
            "استيراد النسخ الاحتياطية غير متاح لهذا الحساب.",
            substring = true
        ).assertIsDisplayed()
    }

    @Test
    fun ordinaryUserWithDirectoryRestorePermissionCanRestoreOnlyDirectoryBackup() {
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = false,
                    canRestoreDirectory = true,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        val backupList = composeRule.onNodeWithTag("backup_restore_screen")
        backupList.assertIsDisplayed()
        composeRule.onNodeWithText(
            "يمكن للمستخدم العادي استيراد نسخة الدليل الداخلي",
            substring = true
        ).assertExists()
        backupList.performScrollToNode(hasTestTag("restore_backup_button"))
        composeRule.onNodeWithTag("restore_backup_button").assertIsDisplayed()
        composeRule.onAllNodesWithTag("export_backup_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("export_sms_backup_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_standard_pin_input").assertCountEquals(1)
        composeRule.onAllNodesWithTag("backup_pin_input").assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_recovery_input").assertCountEquals(0)
    }
    @Test
    fun ordinaryUserWithSmsRestorePermissionCanImportSmsUsingOnlyTheirOwnPin() {
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = false,
                    canRestoreDirectory = false,
                    canRestoreSmsArchives = true,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        val backupList = composeRule.onNodeWithTag("backup_restore_screen")
        backupList.assertIsDisplayed()
        backupList.performScrollToNode(hasTestTag("restore_backup_button"))
        composeRule.onNodeWithTag("restore_backup_button").assertIsDisplayed()
        composeRule.onNodeWithText("استيراد نسخة أرشيف SMS").assertIsDisplayed()
        composeRule.onAllNodesWithTag("backup_standard_pin_input").assertCountEquals(1)
        composeRule.onAllNodesWithTag("backup_pin_input").assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_recovery_input").assertCountEquals(0)
    }

    @Test
    fun ownerExportRequiresPinAndRecoveryKeyBeforeVerification() {
        var verifyCalls = 0
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = true,
                    onVerifyPin = {
                        verifyCalls++
                        PinVerificationResult.Success
                    },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        val backupList = composeRule.onNodeWithTag("backup_restore_screen")
        backupList.performScrollToNode(hasTestTag("export_backup_button"))
        composeRule.onNodeWithTag("export_backup_button").performClick()
        composeRule.waitForIdle()
        backupList.performScrollToNode(hasTestTag("auth_error_text"))
        composeRule.onNodeWithTag("auth_error_text")
            .assertTextEquals("أدخل رمز المالك المستخدم عند إنشاء النسخة ومفتاح الاسترداد أولاً")
        assertEquals(0, verifyCalls)
    }

    @Test
    fun ownerExportRejectsWrongPinBeforeLaunchingDocumentPicker() {
        var verifyCalls = 0
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(),
                    isOwner = true,
                    onVerifyPin = {
                        verifyCalls++
                        PinVerificationResult.WrongPin(remainingAttempts = 2)
                    },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        composeRule.onNodeWithTag("backup_pin_input").performTextInput("1234")
        composeRule.onNodeWithTag("backup_recovery_input").performTextInput("recovery-test")

        val backupList = composeRule.onNodeWithTag("backup_restore_screen")
        backupList.performScrollToNode(hasTestTag("export_backup_button"))
        composeRule.onNodeWithTag("export_backup_button").performClick()
        composeRule.waitForIdle()
        backupList.performScrollToNode(hasTestTag("auth_error_text"))
        composeRule.onNodeWithTag("auth_error_text")
            .assertTextEquals("رمز المالك غير صحيح. المتبقي: 2")
        assertEquals(1, verifyCalls)
    }

    @Test
    fun ownerCanSeePortableRecoveryIndexWithBackupNameAndCode() {
        val code = "A1".repeat(32)
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(
                        recoveryIndex = listOf(
                            BackupRecoveryIndexEntry(
                                id = "00000000-0000-0000-0000-000000000001",
                                backupName = "نسخة اختبار 2026.daleelbak",
                                recoveryCode = code,
                                backupType = "DIRECTORY",
                                createdAt = 1_767_000_000_000L
                            )
                        )
                    ),
                    isOwner = true,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        val backupList = composeRule.onNodeWithTag("backup_restore_screen")
        backupList.performScrollToNode(hasText("نسخة اختبار 2026.daleelbak"))
        composeRule.onNodeWithText("نسخة اختبار 2026.daleelbak").assertIsDisplayed()
        backupList.performScrollToNode(hasTestTag("backup_recovery_code_00000000-0000-0000-0000-000000000001"))
        composeRule.onNodeWithTag("backup_recovery_code_00000000-0000-0000-0000-000000000001").assertIsDisplayed()
        backupList.performScrollToNode(hasTestTag("backup_copy_recovery_code_00000000-0000-0000-0000-000000000001"))
        composeRule.onNodeWithTag("backup_copy_recovery_code_00000000-0000-0000-0000-000000000001").assertIsDisplayed()
        composeRule.onNodeWithTag("backup_copy_recovery_code_00000000-0000-0000-0000-000000000001").performClick()
    }

    @Test
    fun ordinaryUserCannotSeeManagerPortableRecoveryIndex() {
        val code = "B2".repeat(32)
        composeRule.setContent {
            DaleelTheme {
                BackupRestoreScreen(
                    state = BackupUiState(
                        recoveryIndex = listOf(
                            BackupRecoveryIndexEntry(
                                id = "00000000-0000-0000-0000-000000000002",
                                backupName = "نسخة سرية للمدير.daleelbak",
                                recoveryCode = code,
                                backupType = "DIRECTORY",
                                createdAt = 1_767_000_000_000L
                            )
                        )
                    ),
                    isOwner = false,
                    canRestoreSmsArchives = true,
                    onVerifyPin = { PinVerificationResult.NotConfigured },
                    onExportBackup = { _, _, _, _, _, _ -> },
                    onExportSmsBackup = { _, _, _, _, _ -> },
                    onInspectBackup = { _, _, _, _, _ -> },
                    onConfirmRestore = {},
                    onCancelRestore = {}
                )
            }
        }

        composeRule.onNodeWithTag("backup_restore_screen").assertIsDisplayed()
        composeRule.onAllNodesWithText("فهرس النسخ الاحتياطية ورموز الاستعادة").assertCountEquals(0)
        composeRule.onAllNodesWithText("نسخة سرية للمدير.daleelbak").assertCountEquals(0)
        composeRule.onAllNodesWithText(code).assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_portable_recovery_input").assertCountEquals(1)
    }

    @Test
    fun securitySettingsScreenDisplaysPermissionAndPrivacySections() {
        composeRule.setContent {
            DaleelTheme {
                SecuritySettingsScreen(
                    prefs = UserPreferencesState(),
                    callerStatus = CallerPermissionsStatus(
                        hasCallScreeningRole = false,
                        hasOverlayPermission = false,
                        hasNotificationPermission = false,
                        hasReadPhoneStatePermission = false
                    ),
                    testLookupResult = null,
                    standardUserConfigured = false,
                    onConfigureStandardUserPin = { _, _ -> true },
                    onRefreshCallerStatus = {},
                    onChangePin = { _, _ -> PinVerificationResult.NotConfigured },
                    onResetPinWithRecovery = { _, _ -> false },
                    onThemeModeChange = {},
                    onDynamicColorChange = {},
                    onRegionChange = {},
                    onCallerIdToggle = {},
                    onOverlayToggle = {},
                    onLockScreenToggle = {},
                    onSuppressExemptToggle = {},
                    onTestCallerLookup = {},
                    onShowRecoveryKey = { null }
                )
            }
        }

        val settingsList = composeRule.onNodeWithTag("security_settings_screen")
        settingsList.assertIsDisplayed()
        settingsList.performScrollToNode(hasText("الأمان والإعدادات"))
        composeRule.onNodeWithText("الأمان والإعدادات").assertIsDisplayed()
        settingsList.performScrollToNode(hasText("إعدادات كشف المتصل والصلاحيات الرسمية"))
        composeRule.onNodeWithText("إعدادات كشف المتصل والصلاحيات الرسمية").assertIsDisplayed()
        settingsList.performScrollToNode(hasText("اختبار كشف الرقم من القاعدة المحلية"))
        composeRule.onNodeWithText("اختبار كشف الرقم من القاعدة المحلية").assertIsDisplayed()
        settingsList.performScrollToNode(hasText("المظهر والدولة الافتراضية"))
        composeRule.onNodeWithText("المظهر والدولة الافتراضية").assertIsDisplayed()
        settingsList.performScrollToNode(hasText("حساب المستخدم العادي"))
        composeRule.onNodeWithText("حساب المستخدم العادي").assertIsDisplayed()
    }


    @Test
    fun invalidNumbersScreenExplainsEmptyReviewQueue() {
        composeRule.setContent {
            DaleelTheme {
                InvalidNumbersScreen(
                    invalidEntries = emptyList(),
                    categories = emptyList(),
                    onEditEntry = { _, _, _, _ -> },
                    onDeleteEntry = {}
                )
            }
        }

        composeRule.onNodeWithTag("invalid_numbers_screen").assertIsDisplayed()
        composeRule.onNodeWithText("لا توجد أرقام غير صالحة أو غامضة").assertIsDisplayed()
    }

    @Test
    fun exceptionsScreenShowsEmptyStateAndAddAction() {
        composeRule.setContent {
            DaleelTheme {
                ExceptionsScreen(
                    exceptions = emptyList(),
                    onAddException = { _, _, _ -> },
                    onDeleteException = {}
                )
            }
        }

        composeRule.onNodeWithTag("exceptions_screen").assertIsDisplayed()
        composeRule.onNodeWithText("قائمة الاستثناءات فارغة").assertIsDisplayed()
        composeRule.onNodeWithTag("add_exception_fab").assertIsDisplayed()
    }

    @Test
    fun categoriesScreenShowsEmptyStateAndCreateAction() {
        composeRule.setContent {
            DaleelTheme {
                CategoriesScreen(
                    categories = emptyList(),
                    onCreateCategory = { _, _, _ -> },
                    onUpdateCategory = {},
                    onDeleteCategory = {}
                )
            }
        }

        composeRule.onNodeWithTag("categories_screen").assertIsDisplayed()
        composeRule.onNodeWithText("لا توجد تصنيفات").assertIsDisplayed()
        composeRule.onNodeWithTag("add_category_fab").assertIsDisplayed()
    }

}
