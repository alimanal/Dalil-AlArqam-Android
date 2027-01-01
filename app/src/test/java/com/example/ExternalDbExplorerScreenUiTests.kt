package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.ui.screens.ExternalDbExplorerScreen
import com.example.ui.theme.DaleelTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalMaterial3Api::class)
class ExternalDbExplorerScreenUiTests {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun explorerContentUsesHostScaffoldBelowTheSharedTopAppBar() {
        composeRule.setContent {
            DaleelTheme {
                Scaffold(
                    contentWindowInsets = WindowInsets.safeDrawing,
                    topBar = {
                        TopAppBar(
                            title = { Text("مستعرض القواعد الخارجية") },
                            modifier = Modifier.testTag("shared_top_app_bar"),
                            colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                titleContentColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .testTag("host_scaffold_content")
                    ) {
                        ExternalDbExplorerScreen(sources = emptyList())
                    }
                }
            }
        }

        composeRule.onNodeWithTag("shared_top_app_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("host_scaffold_content").assertIsDisplayed()
        composeRule.onNodeWithText("مصادر SQLite المرتبطة").assertIsDisplayed()
        composeRule.onNodeWithText(
            "لا توجد قواعد خارجية مسجلة حتى الآن. أضف قاعدة SQLite من شاشة ربط قاعدة البيانات أولاً."
        ).assertIsDisplayed()
        composeRule.onNodeWithText("مستعرض القواعد الخارجية").assertIsDisplayed()
    }
}
