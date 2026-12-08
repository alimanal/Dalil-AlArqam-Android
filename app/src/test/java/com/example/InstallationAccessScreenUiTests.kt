package com.example

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.security.OwnerInstallationActivationResult
import com.example.ui.components.InstallationAccessScreen
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallationAccessScreenUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun firstInstallLoginShowsOnlyPasswordFieldAndOneEntryAction() {
        var submittedPassword: String? = null
        composeRule.setContent {
            DaleelTheme {
                InstallationAccessScreen { password ->
                    submittedPassword = password
                    OwnerInstallationActivationResult.Activated(recoveryKey = null)
                }
            }
        }

        composeRule.onNodeWithText("تسجيل الدخول").assertIsDisplayed()
        composeRule.onNodeWithText("كلمة المرور").assertIsDisplayed()
        composeRule.onNodeWithTag("installation_password_input").assertIsDisplayed()
        composeRule.onNodeWithTag("installation_login_button").assertIsDisplayed()
        composeRule.onAllNodesWithText("الدخول كمدير").assertCountEquals(0)
        composeRule.onAllNodesWithText("الدخول كمستخدم عادي").assertCountEquals(0)
        composeRule.onAllNodes(hasTestTag("installation_login_button")).assertCountEquals(1)

        composeRule.onNodeWithTag("installation_password_input").performTextInput("4826")
        composeRule.onNodeWithTag("installation_login_button").performClick()

        assertEquals("4826", submittedPassword)
    }

    @Test
    fun invalidPasswordShowsOneGenericErrorWithoutExposingAccountRoles() {
        composeRule.setContent {
            DaleelTheme {
                InstallationAccessScreen {
                    OwnerInstallationActivationResult.InvalidCode
                }
            }
        }

        composeRule.onNodeWithTag("installation_password_input").performTextInput("0000")
        composeRule.onNodeWithTag("installation_login_button").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("كلمة المرور غير صحيحة.").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("كلمة المرور غير صحيحة.").assertExists()
        composeRule.onAllNodesWithText("رمز تفعيل المدير غير صحيح.").assertCountEquals(0)
        composeRule.onAllNodesWithText("رمز تفعيل المستخدم العادي غير صحيح أو تعذر حفظ الحساب.").assertCountEquals(0)
    }
}
