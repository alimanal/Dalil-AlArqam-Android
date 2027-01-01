package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasText
import com.example.domain.search.SearchResponse
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.domain.search.ExternalNameSearchResult
import com.example.domain.search.ExternalRelationalSearchResult
import com.example.domain.importer.ExternalSqliteExplorerRepository
import com.example.domain.search.GroupedPhoneResult
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.NameFrequency
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchScreenMode
import com.example.ui.screens.AppInfoScreen
import com.example.ui.navigation.AppRoute
import com.example.resolveSearchNavigationRoute
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [NoOpComposeTraceShadow::class])
class SearchScreenUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetComposeDispatcherBeforeEachTest() {
        resetComposeMainChoreographerForRobolectric()
    }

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

        composeRule.onNodeWithTag("search_tab_phone").assertIsSelected()
        composeRule.onNodeWithTag("search_query_input").performTextInput("abc")
        assertEquals("", query.value)

        composeRule.onNodeWithTag("search_query_input").performTextInput("٧٧١٢٣٤٥٦٧")
        assertEquals("٧٧١٢٣٤٥٦٧", query.value)
    }


    @Test
    fun searchInputKeepsFocusAcrossEachQueryRecompositionAndDoneDismissesIt() {
        val query = mutableStateOf("")
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = null,
                    isSearching = false,
                    onQueryChange = { query.value = it },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }
        val input = composeRule.onNodeWithTag("search_query_input")
        input.performTextInput("7")
        input.assertIsFocused()
        input.performTextInput("12")
        input.assertIsFocused()
        assertEquals("712", query.value)
        input.performImeAction()
        input.assertIsNotFocused()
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

        composeRule.onNodeWithTag("search_tab_name").assertIsSelected()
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
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        composeRule.onNodeWithContentDescription("مسح البحث").assertExists()
        composeRule.onNodeWithContentDescription("مسح البحث").performClick()
        assertEquals("The clear action must reset the controlled query.", "", query.value)
    }

    @Test
    fun carrierFiltersUpdateTheSearchResults() {
        val response = SearchResponse(
            query = "777",
            isPhoneQuery = true,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 1L,
            externalNameResults = listOf(
                ExternalNameSearchResult(
                    name = "اسم يمن موبايل",
                    phone = "+967771234567",
                    sourceName = "قاعدة خارجية"
                )
            )
        )
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "777",
                    response = response,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        // Search controls share the same scroll container as results; scroll back to them when filters need changing.
        composeRule.onNodeWithTag("search_scroll_header").assertIsDisplayed()
        composeRule.onNodeWithTag("search_options_toggle").performClick()
        composeRule.onNodeWithTag("search_detected_carrier_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_yemen_mobile").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_yemen_mobile").assertIsSelected()
        // The grid contains a count header and a section header before this row.
        // Use the row's actual stable LazyGrid key; index-based scrolling to 2
        // stops at the section header, leaving the lazy result uncomposed.
        val yemenMobileResultKey =
            "name|0|قاعدة خارجية|+967771234567|اسم يمن موبايل"
        composeRule.onNodeWithTag("search_screen")
            .performScrollToKey(yemenMobileResultKey)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("اسم يمن موبايل").assertExists()

        // The controls scroll with the results now; return to the header before changing filters.
        composeRule.onNodeWithTag("search_screen").performScrollToKey("search_scroll_header")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_you").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_you").assertIsSelected()
        composeRule.onAllNodesWithText("اسم يمن موبايل").assertCountEquals(0)

        composeRule.onNodeWithTag("search_filter_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_all").assertIsSelected()

        // Clearing the carrier filter restores the same keyed lazy-grid row.
        composeRule.onNodeWithTag("search_screen")
            .performScrollToKey(yemenMobileResultKey)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("اسم يمن موبايل").assertExists()
    }

    @Test
    fun searchHeaderScrollsAwaySoResultsCanUseTheFullViewport() {
        val results = (0 until 24).map { index ->
            ExternalNameSearchResult(
                name = "اسم اختبار $index",
                phone = "7712345" + index.toString().padStart(2, '0'),
                sourceName = "قاعدة اختبار"
            )
        }
        val response = SearchResponse(
            query = "اسم",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 1L,
            externalNameResults = results
        )
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "اسم",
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

        val grid = composeRule.onNodeWithTag("search_screen")
        composeRule.onNodeWithTag("search_scroll_header").assertIsDisplayed()
        grid.performScrollToKey("name|23|قاعدة اختبار|771234523|اسم اختبار 23")
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("search_scroll_header").assertCountEquals(0)
        composeRule.onNodeWithText("اسم اختبار 23").assertIsDisplayed()
    }

    @Test
    fun emptySearchResultsCanBeReachedByStableGridKey() {
        val response = SearchResponse(
            query = "لا توجد",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 1L
        )
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "لا توجد",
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
        composeRule.onNodeWithTag("search_screen")
            .performScrollToKey("empty_results_card")
        composeRule.onNodeWithText("لا توجد نتائج مطابقة").assertIsDisplayed()
    }

    @Test
    fun searchResultMoreMenuOpensQuickActionsSheet() {
        val response = SearchResponse(
            query = "اسم",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 1L,
            externalNameResults = listOf(
                ExternalNameSearchResult(
                    name = "اسم الخيارات السريعة",
                    phone = "+967771234567",
                    sourceName = "قاعدة خارجية"
                )
            )
        )
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "اسم",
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

        composeRule.onNodeWithTag("search_screen").performScrollToKey("name|0|قاعدة خارجية|+967771234567|اسم الخيارات السريعة")
        composeRule.onNodeWithText("اسم الخيارات السريعة").assertIsDisplayed()
        composeRule.onNodeWithTag("search_result_more").performClick()
        composeRule.onNodeWithTag("search_quick_call").assertIsDisplayed()
        composeRule.onNodeWithTag("search_quick_whatsapp").assertIsDisplayed()
        composeRule.onNodeWithTag("search_quick_copy").assertIsDisplayed()
        composeRule.onNodeWithTag("search_quick_related_names").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun reverseNumberLookupActionNormalizesPhoneAndRequestsPhoneSearch() {
        val response = SearchResponse(
            query = "اسم",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 1L,
            externalNameResults = listOf(
                ExternalNameSearchResult(
                    name = "اسم عكسي",
                    phone = "0771 234 567",
                    sourceName = "قاعدة اختبار"
                )
            )
        )
        val query = mutableStateOf("اسم")
        val mode = mutableStateOf(SearchScreenMode.NAME)
        var lookedUpPhone = ""
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = response,
                    isSearching = false,
                    onQueryChange = { query.value = it },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = { route ->
                        if (route == AppRoute.SearchByPhone) mode.value = SearchScreenMode.PHONE
                    },
                    mode = mode.value,
                    onReversePhoneLookup = { phone ->
                        lookedUpPhone = phone
                        query.value = phone
                        mode.value = SearchScreenMode.PHONE
                    }
                )
            }
        }

        composeRule.onNodeWithTag("search_screen")
            .performScrollToKey("name|0|قاعدة اختبار|0771 234 567|اسم عكسي")
        composeRule.onNodeWithTag("search_result_more").performClick()
        composeRule.onNodeWithTag("search_quick_reverse_phone").performScrollTo().assertIsDisplayed().performClick()

        assertEquals("+967771234567", lookedUpPhone)
        assertEquals("+967771234567", query.value)
        assertEquals(SearchScreenMode.PHONE, mode.value)
        composeRule.onAllNodesWithTag("search_quick_call").assertCountEquals(0)
    }

    @Test
    fun phoneSearchShowsSmsArchiveLinkAlertAndOpensMatchingConversation() {
        val association = SmsArchiveAssociation(
            archiveId = 4L,
            archiveName = "أرشيف 2026",
            sourceFileId = 7L,
            sourceFileName = "تفريغ الرسائل.xlsx",
            peerPhone = "+967771234568",
            lastTimestamp = 1_700_000_000_000L,
            messageCount = 2L,
            lastMessageBody = "رقم مرتبط داخل الرسالة",
            peerName = "جهة اتصال"
        )
        var openedAssociation: SmsArchiveAssociation? = null
        var openedPhone = ""
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "+967771234567",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE,
                    smsPhoneLink = association,
                    onOpenSmsPhoneLink = { selected, phone ->
                        openedAssociation = selected
                        openedPhone = phone
                    }
                )
            }
        }

        composeRule.onNodeWithTag("sms_phone_link_alert").assertIsDisplayed()
        composeRule.onNodeWithText("وُجد ارتباط لهذا الرقم في أرشيف الرسائل").assertIsDisplayed()
        composeRule.onNodeWithTag("sms_phone_link_open").performClick()
        assertEquals(association, openedAssociation)
        assertEquals("+967771234567", openedPhone)
    }

    @Test
    fun phoneSearchDoesNotShowSmsArchiveAlertWhenNoAssociationExists() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "+967771234567",
                    response = null,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE,
                    smsPhoneLink = null
                )
            }
        }

        composeRule.onAllNodesWithTag("sms_phone_link_alert").assertCountEquals(0)
        composeRule.onAllNodesWithText("وُجد ارتباط لهذا الرقم في أرشيف الرسائل").assertCountEquals(0)
    }

    @Test
    fun searchingUsesTwoShimmerCardsInsteadOfTheGenericProgressIndicator() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "محمد",
                    response = null,
                    isSearching = true,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.NAME
                )
            }
        }

        composeRule.onAllNodesWithTag("shimmer_search_card").assertCountEquals(2)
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

        composeRule.onNodeWithTag("search_screen").performScrollToKey("result_count_header")
        composeRule.onNodeWithText("0 نتيجة", substring = true)
            .assertExists()
            .assertHasNoClickAction()
    }



    @Test
    fun externalSearchResultsDisplaySequentialResultNumbers() {
        val response = SearchResponse(
            query = "اسم",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 2L,
            externalNameResults = listOf(
                ExternalNameSearchResult(
                    name = "اسم تجريبي",
                    phone = "+967771234567",
                    sourceName = "قاعدة خارجية"
                )
            )
        )
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "اسم",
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

        composeRule.onNodeWithTag("search_screen")
            .performScrollToKey("name|0|قاعدة خارجية|+967771234567|اسم تجريبي")
        composeRule.onNodeWithText("1.").assertExists()
        composeRule.onNodeWithText("اسم تجريبي").assertIsDisplayed()
    }

    @Test
    fun tabsNavigateBetweenDedicatedModesAndClearThePreviousQuery() {
        val navigatedRoutes = mutableListOf<AppRoute>()
        val query = mutableStateOf("محمد")
        val mode = mutableStateOf(SearchScreenMode.NAME)

        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = query.value,
                    response = null,
                    isSearching = false,
                    onQueryChange = { query.value = it },
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = {},
                    onNavigate = { route ->
                        navigatedRoutes += route
                        mode.value = when (route) {
                            AppRoute.SearchByName -> SearchScreenMode.NAME
                            AppRoute.SearchByPhone -> SearchScreenMode.PHONE
                            else -> mode.value
                        }
                    },
                    mode = mode.value
                )
            }
        }

        composeRule.onAllNodesWithTag("search_tab_all").assertCountEquals(0)
        composeRule.onNodeWithTag("search_tab_phone").performClick()
        composeRule.waitForIdle()
        assertEquals("", query.value)
        composeRule.onNodeWithTag("search_tab_name").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(AppRoute.SearchByPhone, AppRoute.SearchByName),
            navigatedRoutes
        )
    }


    @Test
    fun activeTabAlwaysMarksOneOfTheTwoDedicatedSearchModes() {
        val mode = mutableStateOf(SearchScreenMode.NAME)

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
            listOf("search_tab_name", "search_tab_phone").forEach { tag ->
                val node = composeRule.onNodeWithTag(tag)
                if (tag == expectedTag) node.assertIsSelected() else node.assertIsNotSelected()
            }
            composeRule.onAllNodesWithTag("search_tab_all").assertCountEquals(0)
        }

        composeRule.waitForIdle()
        assertSelectedTab("search_tab_name")

        mode.value = SearchScreenMode.PHONE
        composeRule.waitForIdle()
        assertSelectedTab("search_tab_phone")
    }

    @Test
    fun phoneSearchDoesNotRenderAnInAppNumericKeypad() {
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

        listOf(
            "search_phone_key_0",
            "search_phone_key_1",
            "search_phone_key_5",
            "search_phone_key_backspace",
            "search_phone_key_plus"
        ).forEach { tag ->
            composeRule.onAllNodesWithTag(tag).assertCountEquals(0)
        }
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

    @Test
    fun populatedPhoneResultsShareTheMainScrollAndRemainClickable() {
        val inspected = mutableListOf<Pair<String, String>>()
        val groups = (1..18).map { index ->
            val digits = "7712345" + index.toString().padStart(2, '0')
            val displayName = if (index == 18) "الاسم الأخير" else "اسم $index"
            val entry = DirectoryEntryEntity(
                sourceId = 1L,
                rawName = displayName,
                normalizedName = displayName,
                condensedName = displayName.replace(" ", ""),
                rawPhone = digits,
                normalizedPhone = "+967$digits",
                nationalDigits = digits,
                countryCode = "YE",
                isYemeni = true,
                isInternational = false,
                isValidPhone = true,
                hasPhone = true,
                phoneValidationReason = "",
                sheetOrTableName = "Sheet1",
                rowNumber = index,
                sourceColumnName = "Phone",
                recordFingerprint = "search-ui-$index"
            )
            val details = DirectoryEntryWithDetails(
                entry = entry,
                sourceFileName = "sample.xlsx",
                sourceType = "XLSX",
                categoryName = null,
                categoryColorHex = null
            )
            GroupedPhoneResult(
                normalizedPhone = "+967$digits",
                displayPhone = digits,
                countryCode = "YE",
                primaryName = displayName,
                namesByFrequency = listOf(
                    NameFrequency(
                        rawName = displayName,
                        normalizedName = displayName,
                        occurrenceCount = index,
                        sourcesSummary = "sample.xlsx",
                        categoryName = null
                    )
                ),
                entries = listOf(details),
                bestScore = 1.0
            )
        }
        val response = SearchResponse(
            query = "7712",
            isPhoneQuery = true,
            individualResults = emptyList(),
            groupedByPhone = groups,
            elapsedMillis = 4L
        )

        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "7712",
                    response = response,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { phone, digits -> inspected += phone to digits },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE
                )
            }
        }

        // Results are intentionally lazy: scroll the main list until its results section is composed.
        composeRule.onNodeWithTag("search_screen").performScrollToKey("result_count_header")
        composeRule.onNodeWithTag("search_results_list").assertExists()
        composeRule.onNodeWithTag("search_screen").performScrollToKey("17:+967771234518")
        composeRule.onNodeWithText("الاسم الأخير").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_quick_related_names").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("+967771234518" to "771234518"), inspected)
    }


    @Test
    fun duplicateExternalNameRowsDoNotCrashTheSearchResultsList() {
        val duplicate = ExternalNameSearchResult(
            name = "محمد علي",
            phone = "771234567",
            sourceName = "external.db"
        )
        val response = SearchResponse(
            query = "محمد",
            isPhoneQuery = false,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 2L,
            externalNameResults = listOf(duplicate, duplicate)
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

        // The results are rendered by LazyColumn; bring the matching rows into
        // composition before asserting that both duplicate records remain visible.
        composeRule.onNodeWithTag("search_screen")
            .performScrollToKey("name|0|external.db|771234567|محمد علي")
        composeRule.onAllNodesWithText("محمد علي", substring = false).assertCountEquals(2)
    }

    @Test
    fun advancedCarrierAndGroupingControlsAreCollapsedUntilRequested() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(query = "", response = null, isSearching = false,
                    onQueryChange = {}, onInspectPhone = { _, _ -> }, onNavigateToImport = null,
                    onNavigate = {}, mode = SearchScreenMode.PHONE)
            }
        }
        composeRule.onNodeWithTag("search_query_input").assertIsDisplayed()
        composeRule.onNodeWithTag("search_options_toggle").assertIsDisplayed()
        composeRule.onAllNodesWithTag("search_filter_yemen_mobile").assertCountEquals(0)
        composeRule.onNodeWithTag("search_options_toggle").performClick()
        composeRule.onNodeWithTag("search_filter_yemen_mobile").assertIsDisplayed()
        composeRule.onNodeWithTag("search_grouped_chip").assertIsDisplayed()
    }
    @Test
    fun searchNavigationOpensNameSearchDirectlyInsteadOfChooser() {
        assertEquals(AppRoute.SearchByName, resolveSearchNavigationRoute(AppRoute.Search))
        assertEquals(AppRoute.SearchByPhone, resolveSearchNavigationRoute(AppRoute.SearchByPhone))
    }

    @Test
    fun carrierFilterChipsShowTheirBundledOperatorLogos() {
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "", response = null, isSearching = false,
                    onQueryChange = {}, onInspectPhone = { _, _ -> },
                    onNavigateToImport = null, onNavigate = {}, mode = SearchScreenMode.PHONE
                )
            }
        }
        composeRule.onNodeWithTag("search_options_toggle").performClick()
        listOf("YEMEN_MOBILE", "SABAFON", "YOU").forEach { operator ->
            composeRule.onNodeWithTag("operator_logo_asset_$operator").assertExists()
        }
        composeRule.onNodeWithTag("search_carrier_filters").performScrollToIndex(4)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("operator_logo_asset_Y_TELECOM").assertExists()
    }

    @Test
    fun androidManufacturerRestrictionsAreCollapsedAndExpandable() {
        composeRule.setContent { DaleelTheme { AppInfoScreen() } }
        composeRule.onAllNodesWithText("CallScreeningService وحدها لا تعرض واجهة عائمة", substring = true).assertCountEquals(0)
        composeRule.onNodeWithTag("app_info_screen").performScrollToKey("app_info_android_restrictions")
        composeRule.onNodeWithTag("app_info_android_restrictions_toggle").performClick()
        composeRule.onNodeWithText("CallScreeningService وحدها لا تعرض واجهة عائمة", substring = true).assertIsDisplayed()
    }

    @Test
    fun relationalSearchCardShowsLinkedFieldsAndOpensExactExplorerRecord() {
        val relationship = ExternalSqliteExplorerRepository.Relationship(
            childTable = "contacts_nambers",
            childColumn = "row_data_id",
            parentTable = "rowdata",
            parentColumn = "id",
            inferred = true
        )
        val response = SearchResponse(
            query = "777100001",
            isPhoneQuery = true,
            individualResults = emptyList(),
            groupedByPhone = emptyList(),
            elapsedMillis = 2L,
            externalRelationalResults = listOf(
                ExternalRelationalSearchResult(
                    sourceId = 77L,
                    sourceName = "logsdb.db",
                    hit = ExternalSqliteExplorerRepository.SearchHit(
                        table = "contacts_nambers",
                        rowId = 201L,
                        column = "phones",
                        value = "777100001"
                    ),
                    details = ExternalSqliteExplorerRepository.RecordDetails(
                        record = ExternalSqliteExplorerRepository.Record(
                            table = "contacts_nambers",
                            rowId = 201L,
                            fields = listOf(
                                "name" to "Alice",
                                "phones" to "777100001",
                                "sim_imei" to "IMEI-001",
                                "phone_serial" to "SERIAL-001",
                                "created_at" to "2026-01-03"
                            )
                        ),
                        related = listOf(
                            ExternalSqliteExplorerRepository.RelatedSection(
                                title = "contacts_nambers.row_data_id → rowdata.id",
                                table = "rowdata",
                                relationship = relationship,
                                records = listOf(
                                    ExternalSqliteExplorerRepository.Record(
                                        table = "rowdata",
                                        rowId = 101L,
                                        fields = listOf(
                                            "phone_accounts" to "777100006 accounts payload",
                                            "phone_more_data_row" to "extra device data",
                                            "phone_serial" to "SERIAL-001"
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )
        val opened = mutableStateOf<Triple<Long, String, Long>?>(null)
        composeRule.setContent {
            DaleelTheme {
                SearchScreen(
                    query = "777100001",
                    response = response,
                    isSearching = false,
                    onQueryChange = {},
                    onInspectPhone = { _, _ -> },
                    onNavigateToImport = null,
                    onNavigate = {},
                    mode = SearchScreenMode.PHONE,
                    onOpenExternalRecord = { sourceId, table, rowId ->
                        opened.value = Triple(sourceId, table, rowId)
                    }
                )
            }
        }

        val searchScreen = composeRule.onNodeWithTag("search_screen")
        // The result grid is nested in the parent lazy list; compose its section first.
        searchScreen.performScrollToKey("result_count_header")
        searchScreen.performScrollToKey("relational|77|contacts_nambers|201|0")
        composeRule.onNodeWithTag("search_relational_result_card_77_contacts_nambers_201").assertIsDisplayed()
        composeRule.onNodeWithTag("search_external_hit_value").assertIsDisplayed()
        composeRule.onNodeWithText("عرض التفاصيل").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_external_details_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Alice").assertExists()
        composeRule.onAllNodesWithText("777100006 accounts payload").assertCountEquals(2)
        composeRule.onNodeWithText("extra device data").assertExists()
        composeRule.onNodeWithTag("search_open_external_record_77_contacts_nambers_201")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(77L, "contacts_nambers", 201L), opened.value)
    }


}
