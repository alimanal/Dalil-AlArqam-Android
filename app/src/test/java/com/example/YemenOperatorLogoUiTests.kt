package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
    fun searchResultCarrierRowDisplaysTheBundledCompanyLogo() {
        composeRule.setContent {
            DaleelTheme {
                YemenOperatorLogoForNumber("777123456")
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("operator_logo_for_number").assertIsDisplayed()
        composeRule.onNodeWithText("يمن موبايل").assertIsDisplayed()
        // This content description exists only when the real drawable was resolved and rendered.
        composeRule.onNodeWithContentDescription("يمن موبايل").assertIsDisplayed()
    }

    @Test
    fun searchResultCarrierRowIsAbsentForUnknownNumberPrefix() {
        composeRule.setContent {
            DaleelTheme {
                YemenOperatorLogoForNumber("799123456")
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("operator_logo_for_number").assertDoesNotExist()
    }
}
