package com.example

import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsRawSpreadsheetRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsYemeniTemplateDetectionTests {
    @Test fun detectsBriefMessageExportAfterTitleRowAndMapsBothTimestamps() {
        val result = SmsColumnDetector.detect(listOf(
            SmsRawSpreadsheetRow("Messages", 1, listOf("Brief Message Export")),
            SmsRawSpreadsheetRow("Messages", 2, listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")),
            SmsRawSpreadsheetRow("Messages", 3, listOf("771234567", "712345678", "03/11/2022 01:32 PM", "03/11/2022 01:32 PM", "مرحبا"))
        ))
        assertTrue(result.hasHeaderRow)
        assertEquals(2L, result.headerRowNumber)
        assertEquals(0, result.mapping?.senderColumn)
        assertEquals(1, result.mapping?.receiverColumn)
        assertEquals(4, result.mapping?.bodyColumn)
        assertEquals(2, result.mapping?.sentTimestampColumn)
        assertEquals(3, result.mapping?.receivedTimestampColumn)
    }

    @Test fun detectsCallingNumberTemplateAndPreservesSourceMetadataColumns() {
        val header = listOf("Index", "MsgId", "ScNo", "Calling Number", "Called Number", "Submit Time", "Message Data")
        val result = SmsColumnDetector.detect(listOf(
            SmsRawSpreadsheetRow("Messages", 1, header),
            SmsRawSpreadsheetRow("Messages", 2, listOf("1", "MSG-123", "967700000001", "771234567", "712345678", "2022.04.03 20:03:15", "مرحبا")),
            SmsRawSpreadsheetRow("Messages", 3, header)
        ))
        assertTrue(result.hasHeaderRow)
        assertEquals(3, result.mapping?.senderColumn)
        assertEquals(4, result.mapping?.receiverColumn)
        assertEquals(6, result.mapping?.bodyColumn)
        assertEquals(5, result.mapping?.dateColumn)
        assertEquals(1, result.mapping?.messageIdColumn)
        assertEquals(2, result.mapping?.serviceCenterColumn)
        assertTrue(SmsColumnDetector.isRepeatedHeaderRow(header))
    }
    @Test fun searchesPastMultiplePreambleRowsForTheRealSmsHeader() {
        val result = SmsColumnDetector.detect(listOf(
            SmsRawSpreadsheetRow("Messages", 1, listOf("Brief Message Export")),
            SmsRawSpreadsheetRow("Messages", 2, listOf("Exported by handset")),
            SmsRawSpreadsheetRow("Messages", 3, listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")),
            SmsRawSpreadsheetRow("Messages", 4, listOf("771234567", "712345678", "2022-04-03", "2022-04-03", "مرحبا"))
        ))
        assertTrue(result.hasHeaderRow)
        assertEquals(3L, result.headerRowNumber)
        assertEquals(0, result.mapping?.senderColumn)
        assertEquals(1, result.mapping?.receiverColumn)
        assertEquals(2, result.mapping?.sentTimestampColumn)
        assertEquals(3, result.mapping?.receivedTimestampColumn)
    }

}
