package com.example

import com.example.ui.viewmodel.SmsColumnRole
import com.example.ui.viewmodel.SmsSheetMappingDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SmsSheetMappingDraftTests {
    @Test
    fun manuallyChoosingOneDateColumnOverridesSendAndReceiveTimestampSelection() {
        val detected = SmsSheetMappingDraft(
            sheetName = "Messages",
            headers = listOf("DateReceive", "Body", "Phone", "Direction", "DateSend"),
            include = true,
            hasHeaderRow = true,
            headerRowNumber = 1L,
            senderColumn = null,
            receiverColumn = null,
            bodyColumn = 1,
            dateColumn = 0,
            timeColumn = null,
            peerPhoneColumn = 2,
            directionColumn = 3,
            receivedTimestampColumn = 0,
            sentTimestampColumn = 4,
            requiresOwnerPhone = true
        )

        val manuallyOverridden = detected.withColumn(SmsColumnRole.DATE, 4)

        assertEquals(4, manuallyOverridden.dateColumn)
        assertNull(manuallyOverridden.receivedTimestampColumn)
        assertNull(manuallyOverridden.sentTimestampColumn)
        assertFalse(manuallyOverridden.requiresOwnerPhone)
    }
}
