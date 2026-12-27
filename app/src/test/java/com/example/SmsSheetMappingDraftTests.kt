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

    @Test
    fun manualDateOverrideDoesNotRemoveIndependentDirectionPhoneRequirement() {
        val detected = SmsSheetMappingDraft(
            sheetName = "Messages",
            headers = listOf("Phone", "Direction", "Body", "DateReceive", "DateSend"),
            include = true,
            hasHeaderRow = true,
            headerRowNumber = 1L,
            senderColumn = null,
            receiverColumn = null,
            bodyColumn = 2,
            dateColumn = 3,
            timeColumn = null,
            peerPhoneColumn = 0,
            directionColumn = 1,
            receivedTimestampColumn = 3,
            sentTimestampColumn = 4,
            requiresOwnerPhone = true,
            requiresOwnerPhoneForDirection = true,
            requiresOwnerPhoneForTimestampSelection = true
        )

        val manuallyOverridden = detected.withColumn(SmsColumnRole.DATE, 4)

        assertFalse(manuallyOverridden.requiresOwnerPhoneForTimestampSelection)
        assertEquals(true, manuallyOverridden.requiresOwnerPhoneForDirection)
        assertEquals(true, manuallyOverridden.requiresOwnerPhone)
    }

    @Test
    fun validatedWorksheetEntryPathSurvivesSerializableMapping() {
        val draft = SmsSheetMappingDraft(
            sheetName = "Messages",
            headers = listOf("From", "To", "Body", "Date"),
            include = true,
            hasHeaderRow = true,
            headerRowNumber = 1L,
            senderColumn = 0,
            receiverColumn = 1,
            bodyColumn = 2,
            dateColumn = 3,
            timeColumn = null,
            sheetEntryPath = "xl/worksheets/sheet1.xml"
        )

        val mapping = requireNotNull(draft.toSerializable("+967771234567", "CI"))

        assertEquals("xl/worksheets/sheet1.xml", mapping.sheetEntryPath)
    }

    @Test
    fun legacySerializableMappingDefaultsToSheetEnumeration() {
        val mapping = com.example.domain.sms.SmsSheetImportMapping(
            sheetName = "Messages",
            bodyColumn = 2,
            dateColumn = 3
        )

        assertNull(mapping.sheetEntryPath)
    }

}
