package com.example

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import com.example.security.SessionPinLoginResult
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
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun loginShowsOnlyGenericPinFieldAndRoutesEnteredPin() {
        var submitted: String? = null
        composeRule.setContent {
            DaleelTheme {
                SessionLoginScreen(onLogin = {
                    submitted = it
                    SessionPinLoginResult.Success
                })
            }
        }
        composeRule.onNodeWithText("تسجيل الدخول").assertIsDisplayed()
        composeRule.onAllNodesWithText("المدير").assertCountEquals(0)
        composeRule.onAllNodesWithText("المستخدم العادي").assertCountEquals(0)
        composeRule.onNodeWithTag("session_login_password_input").performScrollTo().performTextInput("4826")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("session_login_button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals("4826", submitted)
    }
}
