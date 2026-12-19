package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import com.example.caller.CallerOperatorBadge
import com.example.domain.search.ExternalPhoneSearchResult
import com.example.ui.screens.ExternalPhoneSearchCard
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.YemenOperatorLogoForNumber
import com.example.ui.components.YemenOperatorLogo
import com.example.domain.normalization.YemenOperator
import com.example.ui.theme.DaleelTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YemenOperatorLogoUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allKnownOperatorsExposeAnAccessibleBadgeAndYemen4gHasItsTextFallback() {
        val logoCases = listOf(
            "707123456" to "واي",
            "711234567" to "سبأفون",
            "731234567" to "يو",
            "771234567" to "يمن موبايل",
            "1234567" to "الاتصالات اليمنية",
            "+8821612345678" to "الثريا"
        )
        composeRule.setContent {
            DaleelTheme {
                Column {
                    logoCases.forEach { (number, _) ->
                        YemenOperatorLogoForNumber(number)
                    }
                    YemenOperatorLogoForNumber("101123456")
                }
            }
        }
        composeRule.waitForIdle()

        logoCases.forEach { (_, operatorName) ->
            // Artwork and text fallbacks both expose the same accessible operator label.
            composeRule.onNodeWithContentDescription(operatorName).assertIsDisplayed()
        }
        composeRule.onNodeWithText("4G").assertIsDisplayed()
        composeRule.onAllNodesWithTag("operator_logo_for_number").assertCountEquals(7)
    }

    @Test
    fun searchInputShowsOperatorLogoBeforeTheFullNumberIsTyped() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "077",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigate = {},
                    onNavigateToImport = {},
                    mode = com.example.ui.screens.SearchScreenMode.PHONE
                )
            }
        }
        composeRule.waitForIdle()

        // The compact search field intentionally shows the carrier artwork, not
        // a second text label. The merged logo semantics provide its accessible name.
        composeRule.onNodeWithTag(
            "operator_logo_asset_YEMEN_MOBILE",
            useUnmergedTree = true
        ).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("يمن موبايل").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("يمن موبايل").assertCountEquals(1)
    }

    @Test
    fun searchResultCarrierRowIsAbsentForUnknownNumberPrefix() {
        composeRule.setContent {
            DaleelTheme {
                YemenOperatorLogoForNumber("799123456")
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag("operator_logo_for_number").assertCountEquals(0)
    }

    @Test
    fun actualExternalPhoneSearchCardDisplaysDetectedOperatorLogo() {
        composeRule.setContent {
            DaleelTheme {
                ExternalPhoneSearchCard(
                    ExternalPhoneSearchResult(
                        name = "اختبار الاسم",
                        phone = "771234567",
                        occurrences = 2L,
                        sourceName = "قاعدة اختبار"
                    ),
                    onClick = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("operator_logo_for_number", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("يمن موبايل", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun actualCallerScreenOperatorBadgeDisplaysDetectedOperatorLogo() {
        composeRule.setContent {
            DaleelTheme {
                CallerOperatorBadge("731234567")
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("caller_operator_badge").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("يو").assertIsDisplayed()
        composeRule.onNodeWithText("يو • محمول • حسب البادئة").assertIsDisplayed()
    }

    @Test
    fun callerScreenDoesNotShowOperatorBadgeForUnknownPrefix() {
        composeRule.setContent {
            DaleelTheme {
                CallerOperatorBadge("799123456")
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag("caller_operator_badge").assertCountEquals(0)
    }

    @Test
    fun actualBundledLogoImagesAreDisplayedForEveryOperatorWithArtwork() {
        composeRule.setContent {
            DaleelTheme {
                Column {
                    listOf(
                        YemenOperator.Y_TELECOM,
                        YemenOperator.SABAFON,
                        YemenOperator.YOU,
                        YemenOperator.YEMEN_MOBILE,
                        YemenOperator.PUBLIC_TELECOM_FIXED,
                        YemenOperator.THURAYA
                    ).forEach { operator ->
                        YemenOperatorLogo(operator)
                    }
                    YemenOperatorLogo(YemenOperator.TELEYEMEN_4G)
                }
            }
        }
        composeRule.waitForIdle()

        listOf(
            "operator_logo_asset_Y_TELECOM",
            "operator_logo_asset_SABAFON",
            "operator_logo_asset_YOU",
            "operator_logo_asset_YEMEN_MOBILE",
            "operator_logo_asset_PUBLIC_TELECOM_FIXED",
            "operator_logo_asset_THURAYA"
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }
        composeRule.onNodeWithText("4G", useUnmergedTree = true).assertIsDisplayed()
    }


}
