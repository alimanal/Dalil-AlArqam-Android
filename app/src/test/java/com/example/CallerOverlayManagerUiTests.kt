package com.example

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import com.example.caller.CallerOverlayManager
import com.example.data.db.model.CallerExternalRecordTarget
import com.example.data.db.model.CallerLookupResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallerOverlayManagerUiTests {

    @Test
    fun overlayUsesBrandCardHeaderAndDirectExternalRecordAction() {
        val context: Context = RuntimeEnvironment.getApplication()
        val result = CallerLookupResult(
            queriedRawNumber = "771234567",
            normalizedNumber = "+967771234567",
            isExempted = false,
            primaryName = "اسم تجريبي",
            namesByFrequency = emptyList(),
            totalMatchingEntries = 1,
            externalRelationshipDetails = listOf(
                "logsdb • companys_numbers • ROWID 10 • companys_numbers.activation_state: صنعاء • companys_numbers.activation_state: عدن • companys_numbers.card_number: 12345"
            ),
            externalRecordTargets = listOf(
                CallerExternalRecordTarget(
                    sourceId = 9L,
                    sourceName = "logsdb.db",
                    table = "companys_numbers",
                    rowId = 10L
                )
            )
        )
        val card = CallerOverlayManager.createOverlayCard(context, isDarkTheme = true)
        val header = CallerOverlayManager.createOverlayHeader(
            context = context,
            result = result,
            isOutgoing = false,
            isDarkTheme = true
        )
        val detailsButton = CallerOverlayManager.createOverlayDetailsButton(
            context = context,
            result = result,
            isDarkTheme = true
        )

        assertTrue(card.background is GradientDrawable)
        assertNotNull(header.findViewWithTag<View>("caller_overlay_app_icon"))
        assertNotNull(header.findViewWithTag<View>("caller_overlay_app_title"))
        assertNotNull(header.findViewWithTag<View>("caller_overlay_call_direction"))
        assertNotNull(header.findViewWithTag<View>("caller_overlay_close"))
        assertNotNull(detailsButton)
        assertEquals("عرض التفاصيل الكاملة", (detailsButton as TextView).text.toString())
        assertEquals(
            listOf(
                "activation_state" to "صنعاء",
                "activation_state" to "عدن",
                "card_number" to "12345"
            ),
            CallerOverlayManager.importantOverlayFields(result.externalRelationshipDetails)
        )
    }
}
