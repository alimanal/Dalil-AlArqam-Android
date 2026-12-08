package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.ui.screens.AppInfoScreen
import com.example.ui.screens.ManageSourcesScreen
import com.example.ui.theme.DaleelTheme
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

        composeRule.onNodeWithTag("app_info_screen").assertIsDisplayed()
        composeRule.onNodeWithText("عن التطبيق").assertIsDisplayed()
        composeRule.onNodeWithText("الخصوصية والتشفير الفعلي").assertIsDisplayed()
        composeRule.onNodeWithText("شرح الصلاحيات المطلوبة").assertIsDisplayed()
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
}
