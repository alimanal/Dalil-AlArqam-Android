package com.example

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.components.DaleelActionTile
import com.example.ui.components.DaleelButton
import com.example.ui.components.DaleelBadge
import com.example.ui.components.DaleelDataRow
import com.example.ui.components.DaleelStatCard
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.StatMetricCard
import com.example.ui.components.ShimmerSearchCard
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
    fun longArabicButtonLabelRemainsVisibleInConstrainedWidth() {
        var clicks = 0
        composeRule.setContent {
            DaleelTheme {
                Box(modifier = Modifier.width(220.dp)) {
                    DaleelButton(
                        text = "إعدادات كاشف المتصل والخصوصية",
                        onClick = { clicks++ }
                    )
                }
            }
        }

        composeRule.onNodeWithText("إعدادات كاشف المتصل والخصوصية").assertIsDisplayed()
        composeRule.onNodeWithText("إعدادات كاشف المتصل والخصوصية").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun longArabicBadgeLabelRemainsInsideItsSurface() {
        composeRule.setContent {
            DaleelTheme {
                Box(modifier = Modifier.width(156.dp)) {
                    DaleelBadge(
                        text = "قاعدة بيانات خارجية قيد المزامنة",
                        modifier = Modifier.testTag("long_arabic_badge")
                    )
                }
            }
        }

        composeRule.onNodeWithTag("long_arabic_badge").assertIsDisplayed()
        composeRule.onNodeWithText("قاعدة بيانات خارجية قيد المزامنة").assertIsDisplayed()
    }

    @Test
    fun longArabicDataRowContentWrapsWithinAvailableWidth() {
        composeRule.setContent {
            DaleelTheme {
                Box(modifier = Modifier.width(232.dp)) {
                    DaleelDataRow(
                        title = "جهة اتصال باسم طويل يتجاوز عرض البطاقة",
                        subtitle = "رقم الهاتف: +967 771 234 567 890",
                        trailing = { DaleelBadge(text = "مصدر خارجي") }
                    )
                }
            }
        }

        composeRule.onNodeWithText("جهة اتصال باسم طويل يتجاوز عرض البطاقة").assertIsDisplayed()
        composeRule.onNodeWithText("رقم الهاتف: +967 771 234 567 890").assertIsDisplayed()
    }

    @Test
    fun largeMetricValueRemainsVisibleInNarrowCard() {
        composeRule.setContent {
            DaleelTheme {
                Box(modifier = Modifier.width(156.dp)) {
                    DaleelStatCard(
                        label = "إجمالي السجلات",
                        value = "123456789012345"
                    )
                }
            }
        }

        composeRule.onNodeWithText("123 456 789 012 345").assertIsDisplayed()
    }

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

    @Test
    fun statMetricCardRendersValueAndDispatchesClick() {
        var clicks = 0
        composeRule.setContent {
            DaleelTheme {
                StatMetricCard(
                    title = "عدد السجلات",
                    value = "125000",
                    icon = Icons.Filled.Search,
                    modifier = Modifier.testTag("stat_metric_card"),
                    onClick = { clicks++ }
                )
            }
        }

        composeRule.onNodeWithText("عدد السجلات").assertIsDisplayed()
        composeRule.onNodeWithText("125000").assertIsDisplayed()
        composeRule.onNodeWithTag("stat_metric_card").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun longMetricCountIsGroupedAndRemainsVisible() {
        composeRule.setContent {
            DaleelTheme {
                Box(modifier = Modifier.width(170.dp)) {
                    StatMetricCard(
                        title = "إجمالي السجلات",
                        value = "123456789012345",
                        icon = Icons.Filled.Search
                    )
                }
            }
        }

        composeRule.onNodeWithText("123 456 789 012 345").assertIsDisplayed()
        composeRule.onNodeWithText("إجمالي السجلات").assertIsDisplayed()
    }

    @Test
    fun emptyStateCardRendersMessageAndDispatchesOptionalAction() {
        var actions = 0
        composeRule.setContent {
            DaleelTheme {
                EmptyStateCard(
                    icon = Icons.Filled.Search,
                    title = "لا توجد نتائج",
                    subtitle = "جرّب عبارة بحث أخرى",
                    actionLabel = "إعادة المحاولة",
                    onAction = { actions++ }
                )
            }
        }

        composeRule.onNodeWithText("لا توجد نتائج").assertIsDisplayed()
        composeRule.onNodeWithText("جرّب عبارة بحث أخرى").assertIsDisplayed()
        composeRule.onNodeWithText("إعادة المحاولة").performClick()
        assertEquals(1, actions)
    }


    @Test
    fun shimmerSearchCardRendersAsAnAccessibleLoadingPlaceholder() {
        composeRule.setContent {
            DaleelTheme {
                ShimmerSearchCard()
            }
        }

        composeRule.onNodeWithTag("shimmer_search_card").assertIsDisplayed()
    }
}
