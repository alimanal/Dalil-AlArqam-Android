package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.FirstRunSecuritySetupScreen
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `app name matches Daleel Al Arqam`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("دليل الأرقام", context.getString(R.string.app_name))
    }

    @Test
    fun `final merged manifest contains zero INTERNET permission`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "INTERNET permission must NOT be present in merged AndroidManifest.xml!",
            requested.contains(Manifest.permission.INTERNET)
        )
        assertFalse(
            "ACCESS_NETWORK_STATE permission must NOT be present in merged AndroidManifest.xml!",
            requested.contains(Manifest.permission.ACCESS_NETWORK_STATE)
        )
        assertFalse(
            "READ_CONTACTS must NOT be present in AndroidManifest.xml!",
            requested.contains(Manifest.permission.READ_CONTACTS)
        )
    }

    @Test
    fun `call screening service is declared in manifest`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent("android.telecom.CallScreeningService").setPackage(context.packageName)
        val resolved = context.packageManager.queryIntentServices(intent, 0)
        assertTrue("DaleelCallScreeningService must be resolved in manifest", resolved.isNotEmpty())
        assertEquals(
            "android.permission.BIND_CALL_SCREENING_SERVICE",
            resolved.first().serviceInfo.permission
        )
    }

    @Test
    fun `first run security setup UI displays PIN creation and one time recovery key`() {
        var finished = false
        composeRule.setContent {
            DaleelTheme {
                FirstRunSecuritySetupScreen(
                    onSetupPin = { "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789" },
                    onCompleted = { finished = true }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("setup_pin_input").performTextInput("123456")
        composeRule.onNodeWithTag("setup_confirm_pin_input").performTextInput("123456")
        composeRule.onNodeWithTag("setup_create_pin_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recovery_key_display").assertIsDisplayed()
        composeRule.onNodeWithTag("ack_recovery_checkbox").performClick()
        composeRule.onNodeWithTag("setup_finish_button").performClick()
        composeRule.waitForIdle()
        assertTrue(finished)
    }
}
