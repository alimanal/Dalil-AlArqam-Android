package com.example

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.components.DaleelActionTile
import com.example.ui.components.DaleelSectionHeader
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DaleelSharedComponentsUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sectionHeaderRendersTitleAndOptionalSubtitle() {
        composeRule.setContent {
            DaleelTheme {
                DaleelSectionHeader(
                    title = "ابدأ البحث",
                    subtitle = "اختر طريقة الوصول"
                )
            }
        }

        composeRule.onNodeWithText("ابدأ البحث").assertIsDisplayed()
        composeRule.onNodeWithText("اختر طريقة الوصول").assertIsDisplayed()
    }

    @Test
    fun actionTileDisplaysContentAndDispatchesClick() {
        var clicks = 0
        composeRule.setContent {
            DaleelTheme {
                DaleelActionTile(
                    title = "البحث بالاسم",
                    description = "اعثر على شخص",
                    icon = Icons.Filled.Search,
                    containerColor = MaterialTheme.colorScheme.surface,
                    iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("shared_action_tile"),
                    onClick = { clicks++ }
                )
            }
        }

        composeRule.onNodeWithText("البحث بالاسم").assertIsDisplayed()
        composeRule.onNodeWithText("اعثر على شخص").assertIsDisplayed()
        composeRule.onNodeWithTag("shared_action_tile").performClick()
        assertEquals(1, clicks)
    }
}
