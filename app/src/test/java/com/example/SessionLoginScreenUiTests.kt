package com.example

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.security.PinVerificationResult
import com.example.security.StandardPinResult
import com.example.ui.components.SessionLoginScreen
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionLoginScreenUiTests {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectedStandardAccountUsesOnlyStandardPinVerifier() {
        var ownerAttempts = 0
        var standardPin: String? = null

        composeRule.setContent {
            DaleelTheme {
                SessionLoginScreen(
                    isOwnerConfigured = true,
                    isStandardUserConfigured = true,
                    onOwnerLogin = {
                        ownerAttempts++
                        PinVerificationResult.Success
                    },
                    onStandardUserLogin = {
                        standardPin = it
                        StandardPinResult.Success
                    }
                )
            }
        }

        composeRule.onNodeWithText("المستخدم العادي").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("session_login_password_input").performScrollTo().performTextInput("4826")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("session_login_button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(0, ownerAttempts)
        assertEquals("4826", standardPin)
    }

    @Test
    fun ownerIsSelectedByDefaultAfterReturningToLogin() {
        var ownerPin: String? = null
        var standardAttempts = 0

        composeRule.setContent {
            DaleelTheme {
                SessionLoginScreen(
                    isOwnerConfigured = true,
                    isStandardUserConfigured = true,
                    onOwnerLogin = {
                        ownerPin = it
                        PinVerificationResult.Success
                    },
                    onStandardUserLogin = {
                        standardAttempts++
                        StandardPinResult.Success
                    }
                )
            }
        }

        composeRule.onNodeWithTag("session_login_password_input").performScrollTo().performTextInput("1357")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("session_login_button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals("1357", ownerPin)
        assertEquals(0, standardAttempts)
    }
}
