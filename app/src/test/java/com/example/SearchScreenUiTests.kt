package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTextInput
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchScreenMode
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SearchScreenUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun phoneSearchAcceptsArabicNumeralsAndRejectsLetters() {
        val query = mutableStateOf("")
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = null,
                    isSearching = false,
                    onQueryChange = { query.value = it },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithText("البحث برقم الهاتف").assertExists()
        composeRule.onNodeWithTag("search_query_input").performTextInput("abc")
        assertEquals("", query.value)

        composeRule.onNodeWithTag("search_query_input").performTextInput("٧٧١٢٣٤٥٦٧")
        assertEquals("٧٧١٢٣٤٥٦٧", query.value)
    }

    @Test
    fun nameSearchRejectsPhoneOnlyInputAndAcceptsPartialArabicNames() {
        val query = mutableStateOf("")
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = null,
                    isSearching = false,
                    onQueryChange = { query.value = it },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    mode = SearchScreenMode.NAME
                )
            }
        }

        composeRule.onNodeWithText("البحث بالاسم").assertExists()
        composeRule.onNodeWithTag("search_query_input").performTextInput("771234567")
        assertEquals("", query.value)

        composeRule.onNodeWithTag("search_query_input").performTextInput("محمد علي")
        assertEquals("محمد علي", query.value)
    }

    @Test
    fun clearSearchActionResetsTheControlledQuery() {
        val query = mutableStateOf("771234567")
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = null,
                    isSearching = false,
                    onQueryChange = { query.value = it },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithTag("search_clear_button", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick) { action -> action() }
        assertEquals("", query.value)
    }
}
