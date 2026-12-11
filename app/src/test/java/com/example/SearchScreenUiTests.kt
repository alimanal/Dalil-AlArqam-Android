package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToLog
import com.example.domain.search.SearchResponse
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchScreenMode
import com.example.ui.navigation.AppRoute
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
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithText("البحث بالرقم", substring = true).assertExists()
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
                    onNavigate = {},
                    mode = SearchScreenMode.NAME
                )
            }
        }

        composeRule.onNodeWithText("البحث بالاسم", substring = true).assertExists()
        composeRule.onNodeWithTag("search_query_input").performTextInput("771234567")
        assertEquals("", query.value)

        composeRule.onNodeWithTag("search_query_input").performTextInput("محمد علي")
        assertEquals("محمد علي", query.value)
    }

    @Test
    fun clearSearchActionIsVisibleForNonEmptyQuery() {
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
                    onNavigate = {},
                    mode = SearchScreenMode.BOTH
                )
            }
        }

        composeRule.onNodeWithContentDescription("مسح البحث").assertExists()
        composeRule.onNodeWithContentDescription("مسح البحث").performClick()
        assertEquals("The clear action must reset the controlled query.", "", query.value)
    }
    @Test
    fun resultCountIsReadOnlyAndDoesNotExposeAnEmptyClickAction() {
        val response = SearchResponse(
            query = "محمد",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 3L
        )
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "محمد",
                    response = response,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.NAME
                )
            }
        }

        composeRule.onNodeWithText("0 نتيجة", substring = true)
            .assertExists()
            .assertHasNoClickAction()
    }


    @Test
    fun tabsNavigateToCorrectRoutes() {
        val navigatedRoutes = mutableListOf<AppRoute>()
        val mode = mutableStateOf(SearchScreenMode.BOTH)

        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = { route ->
                        navigatedRoutes += route
                        mode.value = when (route) {
                            AppRoute.Search -> SearchScreenMode.BOTH
                            AppRoute.SearchByName -> SearchScreenMode.NAME
                            AppRoute.SearchByPhone -> SearchScreenMode.PHONE
                            else -> mode.value
                        }
                    },
                    mode = mode.value
                )
            }
        }

        composeRule.onNodeWithTag("search_tab_name").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_tab_phone").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_tab_all").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(AppRoute.SearchByName, AppRoute.SearchByPhone, AppRoute.Search),
            navigatedRoutes
        )
    }

    @Test
    fun activeTabReflectsInitialMode() {
        val mode = mutableStateOf(SearchScreenMode.BOTH)

        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = {},
                    mode = mode.value
                )
            }
        }

        fun assertSelectedTab(expectedTag: String) {
            listOf("search_tab_all", "search_tab_name", "search_tab_phone").forEach { tag ->
                val node = composeRule.onNodeWithTag(tag)
                if (tag == expectedTag) {
                    node.assertIsSelected()
                } else {
                    node.assertIsNotSelected()
                }
            }
        }

        composeRule.waitForIdle()
        assertSelectedTab("search_tab_all")

        mode.value = SearchScreenMode.NAME
        composeRule.waitForIdle()
        assertSelectedTab("search_tab_name")

        mode.value = SearchScreenMode.PHONE
        composeRule.waitForIdle()
        assertSelectedTab("search_tab_phone")
    }

    @Test
    fun keypadVisibleInPhoneMode() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithTag("search_phone_key_5").assertExists()
    }

    @Test
    fun keypadHiddenInBothMode() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = {},
                    mode = SearchScreenMode.BOTH
                )
            }
        }

        composeRule.onAllNodesWithTag("search_phone_key_5").assertCountEquals(0)
    }

    @Test
    fun keypadHiddenInNameMode() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = {},
                    mode = SearchScreenMode.NAME
                )
            }
        }

        composeRule.onAllNodesWithTag("search_phone_key_5").assertCountEquals(0)
    }

    @Test
    fun numericKeypadDigitsAppendToQuery() {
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
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithTag("search_phone_key_5").performClick()
        assertEquals("5", query.value)
    }

    @Test
    fun numericKeypadBackspaceRemovesLastDigit() {
        val query = mutableStateOf("")
        val queryChanges = mutableListOf<String>()
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = null,
                    isSearching = false,
                    onQueryChange = {
                        queryChanges += it
                        query.value = it
                    },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithTag("search_phone_key_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_phone_key_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_phone_key_3").performClick()
        composeRule.waitForIdle()
        assertEquals("123", query.value)
        composeRule.onNodeWithTag("search_phone_key_backspace").assertHasClickAction()
        composeRule.onRoot(useUnmergedTree = true).printToLog("BACKSPACE_SEMANTICS")
        val backspaceBounds = composeRule.onNodeWithTag("search_phone_key_backspace")
            .fetchSemanticsNode().boundsInRoot
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        println("BACKSPACE_BOUNDS root=$rootBounds node=$backspaceBounds")
        composeRule.onNodeWithTag("search_phone_key_backspace").performClick()
        composeRule.waitForIdle()
        assertEquals("12", queryChanges.lastOrNull())
        assertEquals("12", query.value)
    }

    @Test
    fun numericKeypadClearEmptiesQuery() {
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
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithTag("search_phone_key_5").performClick()
        assertEquals("5", query.value)
        composeRule.onNodeWithTag("search_clear_button").performClick()
        assertEquals("", query.value)
    }

    @Test
    fun systemKeyboardStillWorksInPhoneMode() {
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
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithTag("search_query_input").performTextInput("7712")
        assertEquals("7712", query.value)
    }

}
