package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import com.example.caller.CallerPermissionsStatus
import com.example.data.db.model.DatabaseStats
import com.example.ui.navigation.AppRoute
import com.example.ui.screens.HomeDashboardScreen
import com.example.ui.theme.DaleelTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [NoOpComposeTraceShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeDashboardScreenUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetComposeDispatcherBeforeEachTest() {
        resetComposeMainChoreographerForRobolectric()
    }

    private val noCallerPermissions = CallerPermissionsStatus(
        hasCallScreeningRole = false,
        hasOverlayPermission = false,
        hasNotificationPermission = false,
        hasReadPhoneStatePermission = false
    )

    @Test
    fun dashboardSearchHeaderScrollsWithTheMetricGrid() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    isOwner = false
                )
            }
        }

        val dashboard = composeRule.onNodeWithTag("home_dashboard_list")
        composeRule.onNodeWithTag("home_dashboard_scroll_header").assertIsDisplayed()
        composeRule.onNodeWithTag("home_dashboard_search_panel").assertIsDisplayed()
        composeRule.onAllNodesWithTag("home_dashboard_list").assertCountEquals(1)

        dashboard.performScrollToIndex(7)
        composeRule.onAllNodesWithTag("home_dashboard_scroll_header").assertCountEquals(0)
        dashboard.performScrollToIndex(0)
        composeRule.onNodeWithTag("home_dashboard_scroll_header").assertIsDisplayed()
    }

    @Test
    fun dashboardQuickSearchAcceptsTextAndSubmitsItFromTheHomeScreen() {
        val submittedQueries = mutableListOf<String>()
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onQuickSearch = { submittedQueries += it },
                    onManualLock = {},
                    isOwner = false
                )
            }
        }

        val searchInput = composeRule.onNodeWithTag("home_search_entry")
        searchInput.performTextInput("محمد علي")
        searchInput.assertIsFocused()
        searchInput.performImeAction()
        searchInput.assertIsNotFocused()
        composeRule.onNodeWithTag("home_search_submit").performClick()
        assertEquals(listOf("محمد علي"), submittedQueries)
    }

    @Test
    fun dashboardCarrierFilterChipsAreImmediatelyAvailableAndRouteToPhoneSearch() {
        val selected = mutableListOf<com.example.ui.screens.SearchCarrierFilter>()
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onCarrierFilterSelected = { selected += it },
                    isOwner = false
                )
            }
        }

        composeRule.onNodeWithTag("home_carrier_filters_toggle").performClick()
        composeRule.onNodeWithTag("home_carrier_filters").assertIsDisplayed()
        composeRule.onNodeWithTag("home_carrier_filter_yemen_mobile").performClick()
        assertEquals(listOf(com.example.ui.screens.SearchCarrierFilter.YEMEN_MOBILE), selected)
    }

    @Test
    fun dashboardSearchCardsNavigateToTheirDedicatedSearchModes() {
        val destinations = mutableListOf<AppRoute>()
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = { destinations += it },
                    onManualLock = {},
                    isOwner = true
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("بحث بالاسم").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(AppRoute.SearchByName), destinations)

        composeRule.onNodeWithText("بحث بالرقم").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(AppRoute.SearchByName, AppRoute.SearchByPhone), destinations)
    }

    @Test
    fun standardUserDashboardHidesManagerSmsArchiveAndCallerIdSettings() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onManualLock = {},
                    isOwner = false
                )
            }
        }

        val dashboard = composeRule.onNodeWithTag("home_dashboard_list")
        dashboard.performScrollToIndex(2)
        composeRule.onAllNodesWithTag("home_sms_archive").assertCountEquals(0)
        composeRule.onAllNodesWithText("إعداد كاشف المتصل", substring = true).assertCountEquals(0)
        dashboard.performScrollToIndex(1)
        composeRule.onNodeWithTag("home_sms_association_search").assertIsDisplayed()
    }

    @Test
    fun managerDashboardRetainsSmsArchiveAndCallerIdSettings() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onManualLock = {},
                    isOwner = true
                )
            }
        }

        val dashboard = composeRule.onNodeWithTag("home_dashboard_list")
        dashboard.performScrollToIndex(1)
        composeRule.onNodeWithTag("home_sms_archive").assertIsDisplayed()
        dashboard.performScrollToIndex(2)
        composeRule.onNodeWithText("إعداد كاشف المتصل").assertIsDisplayed()
    }

    @Test(timeout = 45_000)
    fun dashboardExpandsAdditionalDatabaseMetricsOnDemand() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(
                        numbersWithMultipleNames = 12,
                        namesWithMultipleNumbers = 8,
                        yemeniNumbersCount = 1200,
                        internationalNumbersCount = 42
                    ),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onManualLock = {},
                    isOwner = false
                )
            }
        }

        composeRule.onAllNodesWithText("أرقام بأكثر من اسم").assertCountEquals(0)

        // [مُعدل] Scroll by stable lazy-grid item indices; text-based scroll-to-node
        // entered Robolectric's Espresso idle loop indefinitely on this animated grid.
        val dashboard = composeRule.onNodeWithTag("home_dashboard_list")
        dashboard.performScrollToIndex(2)
        composeRule.onNodeWithTag("home_dashboard_toggle_stats").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("عرض أقل").assertIsDisplayed()

        dashboard.performScrollToIndex(9)
        composeRule.onNodeWithText("أرقام بأكثر من اسم").assertIsDisplayed()
        dashboard.performScrollToIndex(10)
        composeRule.onNodeWithText("أسماء بأكثر من رقم").assertIsDisplayed()

        dashboard.performScrollToIndex(2)
        composeRule.onNodeWithTag("home_dashboard_toggle_stats").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("كل الإحصائيات").assertIsDisplayed()
        composeRule.onAllNodesWithText("أرقام بأكثر من اسم").assertCountEquals(0)
    }

    @Test
    fun dashboardShowsCallScreeningSetupPromptWhenRoleIsNotEnabled() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onManualLock = {},
                    isOwner = true
                )
            }
        }

        composeRule.onNodeWithTag("home_dashboard_list")
            .performScrollToIndex(2)
        composeRule.onNodeWithText("إعداد كاشف المتصل").assertIsDisplayed()
        composeRule.onNodeWithText("فعّل دور كشف المكالمات من إعدادات الجهاز.").assertIsDisplayed()
    }

    @Test
    fun dashboardShowsLinkedExternalSqlitePhoneCountAndOpensSources() {
        val destinations = mutableListOf<AppRoute>()
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(
                        externalSqliteSourcesCount = 2,
                        externalSqlitePhoneCellsCount = 2400L,
                        externalSqliteStatisticsPendingCount = 0,
                        externalSqliteStatisticsUnavailableCount = 1
                    ),
                    callerStatus = noCallerPermissions,
                    onNavigate = { destinations += it },
                    onManualLock = {},
                    isOwner = false
                )
            }
        }

        composeRule.onNodeWithTag("home_dashboard_list").performScrollToIndex(5)
        composeRule.onNodeWithTag("dashboard_external_sqlite_phone_count")
            .assertIsDisplayed()
            .performClick()

        assertEquals(listOf(AppRoute.ManageSources), destinations)
        composeRule.onNodeWithText("2400").assertIsDisplayed()
        composeRule.onNodeWithText("2 قاعدة مرتبطة • إحصاء 1 غير متاح • العداد يشمل المصادر التي اكتملت إحصاءاتها فقط").assertIsDisplayed()
    }

    @Test
    fun standardUserDashboardOffersExternalSqliteLinkShortcut() {
        val destinations = mutableListOf<AppRoute>()
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(),
                    callerStatus = noCallerPermissions,
                    onNavigate = { destinations += it },
                    onManualLock = {},
                    isOwner = false
                )
            }
        }

        composeRule.onNodeWithTag("home_dashboard_list").performScrollToIndex(8)
        composeRule.onNodeWithTag("home_external_sqlite_link").performClick()
        assertEquals(listOf(AppRoute.ImportDatabase), destinations)
    }

    @Test
    fun homeDisplaysTotalInternalYemeniAndInternationalNumberCounts() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(
                        totalDistinctNumbers = 12,
                        yemeniNumbersCount = 8,
                        internationalNumbersCount = 4
                    ),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    onManualLock = {},
                    isOwner = true
                )
            }
        }
        composeRule.onNodeWithTag("home_dashboard_list").performScrollToIndex(4)
        composeRule.onNodeWithTag("home_internal_number_total").assertIsDisplayed()
        composeRule.onNodeWithText("إجمالي الأرقام", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("يمني 8 • دولي 4", substring = true)
            .assertIsDisplayed()
    }



    @Test
    fun dashboardUsesConsistentSurfacesForSearchAndStatistics() {
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(totalDistinctNumbers = 1200),
                    callerStatus = noCallerPermissions,
                    onNavigate = {},
                    isOwner = true
                )
            }
        }

        composeRule.onNodeWithTag("home_dashboard_search_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("home_dashboard_list")
            .performScrollToIndex(4)
        composeRule.onNodeWithTag("dashboard_glass_stat_إجمالي الأرقام").assertIsDisplayed()
    }

    @Test
    fun dashboardMetricTilesAvoidNestedCardsAndKeepLongValuesReadableAtNarrowWidth() {
        composeRule.setContent {
            DaleelTheme {
                Box(modifier = Modifier.width(320.dp).height(760.dp)) {
                    HomeDashboardScreen(
                        stats = DatabaseStats(
                            totalDistinctNumbers = 123456789,
                            yemeniNumbersCount = 123456,
                            internationalNumbersCount = 987654,
                            importedFilesCount = 12345,
                            importedDatabasesCount = 6789
                        ),
                        callerStatus = noCallerPermissions,
                        onNavigate = {},
                        isOwner = false
                    )
                }
            }
        }

        // For a standard user the grid has no owner-only caller card:
        // item 0 is the scrollable search header, item 1 the SMS card, item 2 the overview header, item 3 the first metric.
        composeRule.onNodeWithTag("home_dashboard_list")
            .performScrollToIndex(3)
        composeRule.onNodeWithTag("home_internal_number_total").assertIsDisplayed()
        composeRule.onNodeWithText("إجمالي الأرقام").assertIsDisplayed()
        composeRule.onNodeWithText("يمني 123456 • دولي 987654").assertIsDisplayed()

        // The next metric is a separate lazy-grid item; scroll to it independently.
        composeRule.onNodeWithTag("home_dashboard_list")
            .performScrollToIndex(4)
        composeRule.onNodeWithTag("home_sources_count").assertIsDisplayed()
        composeRule.onNodeWithText("ملفات وقواعد داخلية وخارجية").assertIsDisplayed()
        composeRule.onAllNodesWithTag("daleel_stat_card").assertCountEquals(0)
    }

    @Test
    fun homeShowsLiveSmsTotalAndOpensSmsArchive() {
        val destinations = mutableListOf<AppRoute>()
        composeRule.setContent {
            DaleelTheme {
                HomeDashboardScreen(
                    stats = DatabaseStats(totalArchivedSmsCount = 12_450L),
                    callerStatus = noCallerPermissions,
                    onNavigate = { destinations += it },
                    isOwner = true
                )
            }
        }

        composeRule.onNodeWithTag("home_dashboard_list").performScrollToIndex(5)
        composeRule.onNodeWithTag("home_sms_archive_message_total")
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText("SMS: 12,450").assertIsDisplayed()
        assertEquals(listOf(AppRoute.SmsArchives), destinations)
    }

}
