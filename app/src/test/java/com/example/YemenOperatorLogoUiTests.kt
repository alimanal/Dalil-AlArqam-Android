package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.ui.screens.YemenOperatorLogoForNumber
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
    fun allOfficialOperatorDrawablesRenderAndYemen4gHasItsTextFallback() {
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
            // The description is supplied by Image only when the real bundled drawable is loaded.
            composeRule.onNodeWithContentDescription(operatorName).assertIsDisplayed()
        }
        composeRule.onNodeWithText("4G").assertIsDisplayed()
        composeRule.onNodeWithTag("operator_logo_for_number").assertIsDisplayed()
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
}
