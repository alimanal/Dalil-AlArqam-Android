package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import com.example.domain.search.SearchResponse
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchScreenMode
import com.example.ui.navigation.AppRoute
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

        fun render(mode: SearchScreenMode) {
            composeRule.setContent {
                DaleelTheme {
                    SearchScreen(
                        query = "",
                        response = null,
                        isSearching = false,
                        onQueryChange = {},
                        onInspectPhone = { _, _ -> },
                        onNavigateToImport = {},
                        onNavigate = { navigatedRoutes += it },
                        mode = mode
                    )
                }
            }
        }

        render(SearchScreenMode.BOTH)
        composeRule.onNodeWithTag("search_tab_name").performClick()
        composeRule.onNodeWithTag("search_tab_phone").performClick()

        render(SearchScreenMode.PHONE)
        composeRule.onNodeWithTag("search_tab_all").performClick()

        assertEquals(
            listOf(AppRoute.SearchByName, AppRoute.SearchByPhone, AppRoute.Search),
            navigatedRoutes
        )
    }

    @Test
    fun activeTabReflectsInitialMode() {
        fun verifyActiveTab(mode: SearchScreenMode, activeTag: String) {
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
                        mode = mode
                    )
                }
            }
            composeRule.waitForIdle()

            fun sampleTabColor(tag: String) =
                composeRule.onNodeWithTag(tag).captureToImage().toPixelMap().let { pixels ->
                    pixels[pixels.width / 2, pixels.height - 4]
                }

            val activeColor = sampleTabColor(activeTag)
            listOf("search_tab_all", "search_tab_name", "search_tab_phone")
                .filterNot { it == activeTag }
                .forEach { inactiveTag ->
                    assertNotEquals(
                        "Active tab $activeTag must use the selected color, unlike $inactiveTag",
                        activeColor,
                        sampleTabColor(inactiveTag)
                    )
                }
        }

        verifyActiveTab(SearchScreenMode.BOTH, "search_tab_all")
        verifyActiveTab(SearchScreenMode.NAME, "search_tab_name")
        verifyActiveTab(SearchScreenMode.PHONE, "search_tab_phone")
    }

    @Test
    fun numericKeypadVisibleOnlyInPhoneMode() {
        fun render(mode: SearchScreenMode) {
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
                        mode = mode
                    )
                }
            }
        }

        render(SearchScreenMode.PHONE)
        composeRule.onNodeWithTag("search_phone_key_5").assertExists()

        render(SearchScreenMode.BOTH)
        composeRule.onAllNodesWithTag("search_phone_key_5").assertCountEquals(0)

        render(SearchScreenMode.NAME)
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

        composeRule.onNodeWithTag("search_phone_key_1").performClick()
        composeRule.onNodeWithTag("search_phone_key_2").performClick()
        composeRule.onNodeWithTag("search_phone_key_3").performClick()
        composeRule.onNodeWithTag("search_phone_key_backspace").performClick()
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
