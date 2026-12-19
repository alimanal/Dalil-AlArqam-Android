package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import com.example.data.db.model.CompactDirectoryManagementEntry
import com.example.ui.screens.ManageDatabaseScreen
import com.example.ui.theme.DaleelTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManageDatabaseCompactEntriesUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsCompactImportedNameAndPhoneInAllRecordsTab() {
        composeRule.setContent {
            DaleelTheme {
                ManageDatabaseScreen(
                    initialTab = 0,
                    allEntries = emptyList(),
                    compactEntries = listOf(
                        CompactDirectoryManagementEntry(
                            id = "name:17",
                            rawName = "فارس أحمد",
                            rawPhone = "777123456",
                            normalizedPhone = "+967777123456",
                            countryCode = "YE",
                            isValidPhone = true,
                            sourceNames = "contacts.xlsx",
                            occurrenceCount = 1,
                            isNameOnly = false
                        )
                    ),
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
        composeRule.onNodeWithText("فارس أحمد").assertIsDisplayed()
        composeRule.onNodeWithText("777123456").assertIsDisplayed()
        composeRule.onNodeWithText("المصدر: contacts.xlsx").assertIsDisplayed()
    }

    @Test
    fun compactNameOnlyRecordsAppearInTheirDedicatedTab() {
        composeRule.setContent {
            DaleelTheme {
                ManageDatabaseScreen(
                    initialTab = 0,
                    allEntries = emptyList(),
                    compactEntries = emptyList(),
                    nameOnlyEntries = emptyList(),
                    compactNameOnlyEntries = listOf(
                        CompactDirectoryManagementEntry(
                            id = "name-only:9",
                            rawName = "صالح محمد",
                            rawPhone = "",
                            normalizedPhone = "",
                            countryCode = "",
                            isValidPhone = false,
                            sourceNames = "names.xlsx",
                            occurrenceCount = 1,
                            isNameOnly = true
                        )
                    ),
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

        composeRule.onNodeWithText("بدون أرقام (1)").performClick()
        composeRule.onNodeWithText("صالح محمد").assertIsDisplayed()
        composeRule.onNodeWithText("المصدر: names.xlsx").assertIsDisplayed()
    }
    @Test
    fun manualAddActionIsPlacedInManagementHeaderAboveTheRecordsList() {
        composeRule.setContent {
            DaleelTheme {
                ManageDatabaseScreen(initialTab = 0, allEntries = emptyList(), compactEntries = emptyList(),
                    nameOnlyEntries = emptyList(), compactNameOnlyEntries = emptyList(), duplicates = emptyList(),
                    phonesMultiNames = emptyList(), namesMultiPhones = emptyList(), categories = emptyList(),
                    onAddManualEntry = { _, _, _ -> }, onEditEntry = { _, _, _, _ -> },
                    onDeleteEntry = {}, onInspectPhone = { _, _ -> })
            }
        }
        composeRule.onNodeWithTag("manage_database_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("add_manual_entry_fab").assertIsDisplayed()
        composeRule.onNodeWithTag("add_manual_entry_fab").performClick()
        composeRule.onNodeWithText("إضافة سجل جديد").assertIsDisplayed()
    }
}
