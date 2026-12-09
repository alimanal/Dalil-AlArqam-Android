package com.example

import com.example.domain.sms.SmsColumnDetector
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
    fun extractsValidatedNumbersFromNoisySmsSenderAndReceiverCells() {
        val result = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "Messages", 12,
                listOf("11\n777123456", "رقم الهاتف: 712345678 712345678", "سأصل بعد قليل", "2026-12-05", "14:35")
            ),
            mapping = SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 7,
            sourceFileId = 13,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("777123456", result.message?.senderRaw)
        assertEquals("712345678", result.message?.receiverRaw)
        assertEquals("+967777123456", result.message?.senderNormalized)
        assertEquals("+967712345678", result.message?.receiverNormalized)
    }

    @Test
    fun extractsPeerNumberFromNoisyHandsetDumpCell() {
        val mapping = SmsColumnMapping(
            bodyColumn = 2,
            dateColumn = 3,
            peerPhoneColumn = 1,
            directionColumn = 4,
            ownerPhone = "+967777123456"
        )
        val result = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow(
                "SMS Backup", 18,
                listOf("18", "رقم الطرف: 712345678 712345678", "رسالة شخصية", "2026-12-05", "inbox")
            ),
            mapping,
            archiveId = 8,
            sourceFileId = 14,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("712345678", result.message?.senderRaw)
        assertEquals("+967712345678", result.message?.senderNormalized)
        assertEquals("+967777123456", result.message?.receiverNormalized)
    }

    @Test
    fun importsMixedYemeniAndInternationalNumbersWithoutMarkingThemInvalid() {
        val result = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                sheetName = "International",
                rowNumber = 8,
                cells = listOf("+966501234567", "+967771234567", "Hello from abroad", "2026-12-05", "09:15")
            ),
            mapping = SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 4,
            sourceFileId = 11,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertFalse(result.excluded)
        assertNotNull(result.message)
        assertEquals("+966501234567", result.message?.senderNormalized)
        assertEquals("+967771234567", result.message?.receiverNormalized)
        assertTrue(result.message?.decisionReason?.startsWith("INTERNATIONAL_PERSONAL_ENDPOINT") == true)
        assertTrue(result.message?.decisionReason?.contains("السعودية") == true)
    }

    @Test
    fun retainsCountryMetadataForInternationalMessagesMarkedForReview() {
        val result = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                sheetName = "International",
                rowNumber = 9,
                cells = listOf("+966501234567", "+967771234567", "شاهدت العرض الذي أرسلته", "2026-12-05", "09:20")
            ),
            mapping = SmsColumnMapping(0, 1, 2, 3, 4),
            archiveId = 4,
            sourceFileId = 11,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("REVIEW", result.message?.importDecision)
        assertTrue(result.message?.decisionReason?.contains("السعودية") == true)
    }

    @Test
    fun importsHandsetBackupWhenOwnerAndPeerUseDifferentInternationalCountries() {
        val mapping = SmsColumnMapping(
            bodyColumn = 3,
            dateColumn = 4,
            peerPhoneColumn = 2,
            directionColumn = 5,
            ownerPhone = "+966501234567"
        )
        val result = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow(
                "SMS Backup", 31,
                listOf("31", "مستخدم دولي", "+971501234567", "رسالة واردة", "2026-12-05", "inbox")
            ),
            mapping,
            archiveId = 8,
            sourceFileId = 12,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("+971501234567", result.message?.senderNormalized)
        assertEquals("+966501234567", result.message?.receiverNormalized)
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
    fun detectsTheSmsBackupWorkbookTemplateColumns() {
        val rows = listOf(
            SmsRawSpreadsheetRow("SMS Backup", 1, listOf("SNo", "Name", "Phone", "Body", "Date", "Type", "")),
            SmsRawSpreadsheetRow("SMS Backup", 2, listOf("1", "ابومرتضى الحمزي", "770250520", "رسالة", "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص", "inbox", ""))
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping
        assertNotNull(mapping)
        assertTrue(detection.hasHeaderRow)
        assertEquals(1, mapping?.peerNameColumn)
        assertEquals(2, mapping?.peerPhoneColumn)
        assertEquals(3, mapping?.bodyColumn)
        assertEquals(4, mapping?.dateColumn)
        assertEquals(5, mapping?.directionColumn)
        assertNull(mapping?.senderColumn)
        assertNull(mapping?.receiverColumn)
    }

    @Test
    fun detectsSmsHeaderAfterTitleRowsAndKeepsPhysicalHeaderRowNumber() {
        val rows = listOf(
            SmsRawSpreadsheetRow("SMS Backup", 1, listOf("تقرير تفريغ الرسائل")),
            SmsRawSpreadsheetRow("SMS Backup", 2, listOf("بيانات الهاتف", "محمد حسن")),
            SmsRawSpreadsheetRow("SMS Backup", 5, listOf("SNo", "Name", "Phone", "Body", "Date", "Type")),
            SmsRawSpreadsheetRow("SMS Backup", 6, listOf("1", "أحمد", "770250520", "رسالة", "2026-12-05", "inbox"))
        )
        val detected = SmsColumnDetector.detect(rows)
        assertTrue(detected.hasHeaderRow)
        assertEquals(5L, detected.headerRowNumber)
        assertEquals(2, detected.mapping?.peerPhoneColumn)
        assertEquals(3, detected.mapping?.bodyColumn)
        assertEquals(4, detected.mapping?.dateColumn)
        assertEquals(5, detected.mapping?.directionColumn)
    }

    @Test
    fun convertsInboxAndSentRowsWithHandsetOwnerAndArabicTimestamp() {
        val mapping = SmsColumnMapping(
            bodyColumn = 3,
            dateColumn = 4,
            peerPhoneColumn = 2,
            directionColumn = 5,
            peerNameColumn = 1,
            ownerPhone = "771234567"
        )
        val inbox = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("SMS Backup", 12, listOf("11", "ابومرتضى الحمزي", "770250520", "رسالة واردة", "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص", "inbox", "")),
            mapping, archiveId = 8, sourceFileId = 12, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(inbox.message)
        assertEquals("+967770250520", inbox.message?.senderNormalized)
        assertEquals("+967771234567", inbox.message?.receiverNormalized)
        assertEquals("ابومرتضى الحمزي", inbox.message?.peerNameRaw)
        assertNotNull(inbox.message?.timestampMs)

        val sent = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("SMS Backup", 13, listOf("12", "ابومرتضى الحمزي", "770250520", "رسالة صادرة", "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص", "sent", "")),
            mapping, archiveId = 8, sourceFileId = 12, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(sent.message)
        assertEquals("+967771234567", sent.message?.senderNormalized)
        assertEquals("+967770250520", sent.message?.receiverNormalized)
    }

    @Test
    fun rejectsUnknownDateInsteadOfInventingTimestamp() {
        assertNull(SmsImportPipeline.parseTimestamp("أمس بعد المغرب", ""))
    }

    @Test
    fun preservesOtpEvenIfOtherAdvertisementWordsAppear() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message("777123456", "711234567", "Your verification code is 123456. Do not share it.")
        )
        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
    }
}
