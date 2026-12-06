package com.example

import com.example.domain.sms.SmsColumnMapping
import com.example.domain.sms.SmsImportFilter
import com.example.domain.sms.SmsImportPipeline
import com.example.domain.sms.SmsRawSpreadsheetRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SmsImportPipelineTests {

    @Test
    fun mapsPersonalMessageAndKeepsOriginalRowProvenance() {
        val result = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                sheetName = "رسائل الهاتف",
                rowNumber = 27,
                cells = listOf("777123456", "711234567", "سأصل بعد قليل", "2026-12-05", "14:35:20")
            ),
            mapping = SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 3,
            sourceFileId = 9,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("رسائل الهاتف", result.message?.sheetName)
        assertEquals(27L, result.message?.rowNumber)
        assertEquals("سأصل بعد قليل", result.message?.body)
        assertEquals("+967777123456", result.message?.senderNormalized)
        assertEquals("+967711234567", result.message?.receiverNormalized)
        assertEquals("KEEP", result.message?.importDecision)
    }

    @Test
    fun excludesCarrierAndPromotionalMessagesBeforeStorage() {
        val carrier = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("Sheet1", 2, listOf("YOU", "777123456", "رسالة من الشبكة", "2026-12-05", "10:00")),
            SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 1,
            sourceFileId = 1
        )
        val ad = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("Sheet1", 3, listOf("PromoCenter", "777123456", "عرض خاص لفترة محدودة", "2026-12-05", "10:01")),
            SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 1,
            sourceFileId = 1
        )

        assertTrue(carrier.excluded)
        assertTrue(ad.excluded)
        assertNull(carrier.message)
        assertNull(ad.message)
    }

    @Test
    fun ambiguousMessageIsPreservedAndMarkedForReview() {
        val result = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("Sheet1", 4, listOf("777123456", "711234567", "هل شاهدت العرض الذي أرسلته؟", "2026-12-05", "11:00")),
            SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 1,
            sourceFileId = 1
        )

        assertFalse(result.excluded)
        assertTrue(result.needsReview)
        assertNotNull(result.message)
        assertEquals("REVIEW", result.message?.importDecision)
    }

    @Test
    fun parsesCommonArabicArchiveDateFormatsAndExcelSerials() {
        val utc = TimeZone.getTimeZone("UTC")
        val iso = SmsImportPipeline.parseTimestamp("2026-12-05", "14:35:00", utc)
        val dmy = SmsImportPipeline.parseTimestamp("05/12/2026 14:35:00", "", utc)
        val excel = SmsImportPipeline.parseTimestamp("46361", "14:35:00", utc)

        assertNotNull(iso)
        assertEquals(iso, dmy)
        assertEquals(iso, excel)
    }

    @Test
    fun rejectsUnknownDateInsteadOfInventingTimestamp() {
        assertNull(SmsImportPipeline.parseTimestamp("أمس بعد المغرب", ""))
    }

    @Test
    fun preservesOtpEvenIfOtherAdvertisementWordsAppear() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message("UnknownSender", "777123456", "Your verification code is 123456. Do not share it.")
        )
        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
    }
}
