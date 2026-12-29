package com.example

import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsColumnMapping
import com.example.domain.sms.SmsImportFilter
import com.example.domain.sms.SmsImportPipeline
import com.example.domain.sms.SmsRawSpreadsheetRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone
import java.util.Locale

class SmsImportPipelineTests {

    @Test
    fun excludesLogsGmailAndReportFromAnyFilenamePositionAndCasing() {
        val excludedNames = listOf(
            "LOGS.xlsx",
            "Logs2025.xlsx",
            "CallLogs2025.xlsx",
            "app_logs.xlsx",
            "prefix-LoGs_2026-final.xlsx",
            "GMAIL.xlsx",
            "GmailExport.xlsx",
            "my_gmail_backup.xlsx",
            "prefix-GmAiL99!.xlsx",
            "Report.xlsx",
            "REPORTS.xlsx",
            "MonthlyReport.xlsx",
            "SummaryReport2026.xlsx",
            "prefix-rEpOrT-final.xlsx"
        )

        excludedNames.forEach { fileName ->
            assertTrue(
                "The filename marker must be matched partially and case-insensitively: $fileName",
                SmsImportFilter.isExcludedFileName(fileName)
            )
        }
    }

    @Test
    fun filenameExclusionUsesRootLocaleRatherThanDeviceLocale() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertTrue(SmsImportFilter.isExcludedFileName("GMAIL-EXPORT.xlsx"))
            assertTrue(SmsImportFilter.isExcludedFileName("LOGS2025.xlsx"))
            assertTrue(SmsImportFilter.isExcludedFileName("MONTHLYREPORT.xlsx"))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun filenameExclusionDoesNotRejectUnrelatedSmsExports() {
        listOf(
            "sms-export.xlsx",
            "messages_2025.xlsx",
            "chat-history.xlsx",
            "conversation-archive.xlsm"
        ).forEach { fileName ->
            assertFalse(
                "Unrelated SMS export names must remain eligible: $fileName",
                SmsImportFilter.isExcludedFileName(fileName)
            )
        }
    }

    @Test
    fun twoThousandRowWorkerBatchesPreserveEveryMappedMessageAndFilteringDecision() {
        assertEquals(2_000, com.example.domain.sms.SmsArchiveImportWorker.BATCH_SIZE)
        assertEquals(1_000, com.example.domain.importer.ImportEngine.SQLITE_IMPORT_BATCH_SIZE)

        val kept = ArrayList<Long>()
        val excluded = ArrayList<Long>()
        for (rowNumber in 1L..1_001L) {
            val result = SmsImportPipeline.mapRow(
                row = SmsRawSpreadsheetRow(
                    sheetName = "Messages",
                    rowNumber = rowNumber,
                    cells = listOf(
                        "777123456",
                        "711234567",
                        "رسالة شخصية رقم $rowNumber",
                        "2026-12-05",
                        "14:35"
                    )
                ),
                mapping = SmsColumnMapping(0, 1, 2, 3, 4),
                archiveId = 90,
                sourceFileId = 91
            )
            if (result.excluded) excluded += rowNumber
            else if (result.message != null) kept += result.message.rowNumber
        }
        assertTrue(excluded.isEmpty())
        assertEquals((1L..1_001L).toList(), kept)
    }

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
    fun preservesShortCodesAndAlphaSmsPeerIdsAsReviewMessages() {
        val mapping = SmsColumnMapping(
            bodyColumn = 3,
            dateColumn = 4,
            peerPhoneColumn = 2,
            directionColumn = 5,
            peerNameColumn = 1,
            ownerPhone = "+967771234567",
            ownerName = "Owner"
        )
        val shortCode = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "SMS Backup", 41,
                listOf("41", "Service Center", "111", "Service notification", "2024-01-31 10:00:00", "inbox")
            ),
            mapping = mapping,
            archiveId = 8,
            sourceFileId = 14,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertFalse(shortCode.excluded)
        assertNotNull(shortCode.message)
        assertTrue(shortCode.needsReview)
        assertEquals("111", shortCode.message?.senderRaw)
        assertEquals("raw:111", shortCode.message?.senderNormalized)
        assertEquals("+967771234567", shortCode.message?.receiverNormalized)
        assertEquals("REVIEW", shortCode.message?.importDecision)
        assertTrue(shortCode.message?.decisionReason.orEmpty().contains("UNVERIFIED_PEER_ADDRESS"))

        val alphaAddress = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "SMS Backup", 42,
                listOf("42", "Carrier", "YemenMobile", "Account notice", "2024-01-31 10:01:00", "sent")
            ),
            mapping = mapping,
            archiveId = 8,
            sourceFileId = 14,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertFalse(alphaAddress.excluded)
        assertNotNull(alphaAddress.message)
        assertTrue(alphaAddress.needsReview)
        assertEquals("YemenMobile", alphaAddress.message?.receiverRaw)
        assertEquals("raw:yemenmobile", alphaAddress.message?.receiverNormalized)
        assertEquals("+967771234567", alphaAddress.message?.senderNormalized)
        assertEquals("REVIEW", alphaAddress.message?.importDecision)

        val sixDigitServiceCode = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "SMS Backup", 43,
                listOf("43", "Service", "287898", "Short-code service reply", "2024-01-31 10:02:00", "inbox")
            ),
            mapping = mapping,
            archiveId = 8,
            sourceFileId = 14,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(sixDigitServiceCode.message)
        assertTrue(sixDigitServiceCode.needsReview)
        assertEquals("raw:287898", sixDigitServiceCode.message?.senderNormalized)

        val alphaEmail = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "SMS Backup", 44,
                listOf("44", "Service", "bbv@urdoc.us", "Service sender", "2024-01-31 10:03:00", "sent")
            ),
            mapping = mapping,
            archiveId = 8,
            sourceFileId = 14,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(alphaEmail.message)
        assertTrue(alphaEmail.needsReview)
        assertEquals("raw:bbv@urdoc.us", alphaEmail.message?.receiverNormalized)

        val knownCarrierSender = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "SMS Backup", 45,
                listOf("45", "Carrier", "YemenMobile", "تم تفعيل الخدمة بنجاح", "2024-01-31 10:04:00", "inbox")
            ),
            mapping = mapping,
            archiveId = 8,
            sourceFileId = 14,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertTrue("High-confidence carrier sender filtering must remain active for opaque SMS IDs.", knownCarrierSender.excluded)
        assertNull(knownCarrierSender.message)
        assertEquals("KNOWN_CARRIER_SENDER", knownCarrierSender.reason)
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
    fun repeatedTextTimestampsAreReusedWithoutCrossingTimeZones() {
        val utc = TimeZone.getTimeZone("UTC")
        val plusThree = TimeZone.getTimeZone("GMT+03:00")
        val timestampText = "2024-02-01 07:51:00"
        val expectedUtc = SmsImportPipeline.parseTimestamp(timestampText, "", utc)

        assertNotNull(expectedUtc)
        repeat(5_000) {
            assertEquals(expectedUtc, SmsImportPipeline.parseTimestamp(timestampText, "", utc))
        }

        val expectedPlusThree = SmsImportPipeline.parseTimestamp(timestampText, "", plusThree)
        assertNotNull(expectedPlusThree)
        assertNotEquals(expectedUtc, expectedPlusThree)
        assertEquals(expectedPlusThree, SmsImportPipeline.parseTimestamp(timestampText, "", plusThree))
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
    fun repeatedHeaderCheckSkipsOrdinaryRowsUsingMappedEndpointColumns() {
        val handsetMapping = SmsColumnMapping(
            bodyColumn = 3,
            dateColumn = 4,
            peerPhoneColumn = 2,
            directionColumn = 5,
            peerNameColumn = 1
        )
        val handsetHeader = listOf("SNo", "Name", "Phone", "Body", "Date", "Type")
        val handsetData = listOf(
            "1", "Peer 1", "+967712345678", "A normal message",
            "2024-02-01 07:51:00", "inbox"
        )

        assertTrue(SmsColumnDetector.isRepeatedHeaderRow(handsetHeader, handsetMapping))
        assertFalse(SmsColumnDetector.isRepeatedHeaderRow(handsetData, handsetMapping))

        val directMapping = SmsColumnMapping(
            senderColumn = 1,
            receiverColumn = 2,
            bodyColumn = 4,
            dateColumn = 6,
            directionColumn = 3
        )
        val directHeader = listOf(
            "#", "من", "إلى", "الاتجاه", "المضمون", "Message Type",
            "الختم الزمني-التاريخ", "الختم الزمني-الوقت"
        )
        val directData = listOf(
            "1", "712345678", "", "واردة", "مرحبا", "SMS",
            "45200.5", "06/12/2020 12:08:54 AM(UTC+3)"
        )

        assertTrue(SmsColumnDetector.isRepeatedHeaderRow(directHeader, directMapping))
        assertFalse(SmsColumnDetector.isRepeatedHeaderRow(directData, directMapping))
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
        assertEquals(1, detected.mapping?.peerNameColumn)
        assertNull(detected.mapping?.senderColumn)
        assertNull(detected.mapping?.receiverColumn)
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
    fun importsInboxAndSentRowsWhenFilenameProvidesOwnerNameWithoutPhone() {
        val mapping = SmsColumnMapping(
            bodyColumn = 3,
            dateColumn = 4,
            peerPhoneColumn = 2,
            directionColumn = 5,
            peerNameColumn = 1,
            ownerName = "صاحب الهاتف من اسم الملف"
        )
        val inbox = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow(
                "SMS Backup", 2,
                listOf("1", "أحمد جهة الاتصال", "770250520", "رسالة واردة", "2026-12-05 10:15:00", "inbox")
            ),
            mapping, archiveId = 3, sourceFileId = 9,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(inbox.message)
        assertEquals("+967770250520", inbox.message?.senderNormalized)
        assertEquals("", inbox.message?.receiverNormalized)
        assertEquals("770250520", inbox.message?.senderRaw)
        assertEquals("صاحب الهاتف من اسم الملف", inbox.message?.receiverRaw)
        assertEquals("أحمد جهة الاتصال", inbox.message?.peerNameRaw)

        val sent = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow(
                "SMS Backup", 3,
                listOf("2", "أحمد جهة الاتصال", "770250520", "رسالة صادرة", "2026-12-05 10:16:00", "sent")
            ),
            mapping, archiveId = 3, sourceFileId = 9,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(sent.message)
        assertEquals("", sent.message?.senderNormalized)
        assertEquals("+967770250520", sent.message?.receiverNormalized)
        assertEquals("صاحب الهاتف من اسم الملف", sent.message?.senderRaw)
        assertEquals("770250520", sent.message?.receiverRaw)
        assertEquals("أحمد جهة الاتصال", sent.message?.peerNameRaw)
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


    @Test
    fun detectsAllSevenReferenceWorkbookLayouts() {
        fun row(sheet: String, number: Long, cells: List<String>) =
            SmsRawSpreadsheetRow(sheet, number, cells)

        val model1 = listOf(
            row("نموذج١", 1, listOf("", "رسائل فورية (16)")),
            row("نموذج١", 2, listOf("#", "من", "إلى", "الاتجاه", "المضمون", "Message Type", "الختم الزمني-التاريخ", "الختم الزمني-الوقت")),
            row("نموذج١", 3, listOf("1", "712345678", "", "واردة", "مرحبا", "SMS", "45200.5", "06/12/2020 12:08:54 AM(UTC+3)"))
        )
        val d1 = SmsColumnDetector.detect(model1)
        assertEquals(2L, d1.headerRowNumber)
        assertEquals(4, d1.mapping?.bodyColumn)
        assertEquals(6, d1.mapping?.dateColumn)
        assertEquals(7, d1.mapping?.timeColumn)
        assertEquals(3, d1.mapping?.directionColumn)
        assertFalse(d1.requiresOwnerPhone)

        val m2Headers = MutableList(17) { "" }
        m2Headers[1] = "من"; m2Headers[2] = "إلى"; m2Headers[6] = "الاتجاه"
        m2Headers[8] = "المضمون"; m2Headers[9] = "Message Type"; m2Headers[12] = "المجلد"
        m2Headers[15] = "الختم الزمني-التاريخ"; m2Headers[16] = "الختم الزمني-الوقت"
        val m2Data = MutableList(17) { "" }
        m2Data[1] = "712345678"; m2Data[6] = "واردة"; m2Data[8] = "نص الرسالة"
        m2Data[9] = "SMS"; m2Data[12] = "Inbox"; m2Data[15] = "45200.5"
        m2Data[16] = "06/12/2020 12:08:54 AM(UTC+3)"
        val d2 = SmsColumnDetector.detect(listOf(row("نموذج٢", 1, m2Headers), row("نموذج٢", 2, m2Data)))
        assertEquals(8, d2.mapping?.bodyColumn)
        assertEquals(15, d2.mapping?.dateColumn)
        assertEquals(16, d2.mapping?.timeColumn)
        assertEquals(6, d2.mapping?.directionColumn)
        assertNotEquals(9, d2.mapping?.directionColumn)
        assertFalse(d2.requiresOwnerPhone)

        val d3 = SmsColumnDetector.detect(
            listOf(
                row("نموذج٣", 1, listOf("وقت الاستلام", "رقم المستقبل", "المرسل", "الحالة", "وقت الإرسال", "الرسالة", "-", "")),
                row("نموذج٣", 2, listOf("2020-01-06 20:31:00", "771234567", "712345678", "delivered", "2020-01-06 20:32:00", "رسالة", "Reciever", "064a064806280"))
            )
        )
        assertEquals(5, d3.mapping?.bodyColumn)
        assertEquals(4, d3.mapping?.dateColumn)
        assertEquals(6, d3.mapping?.directionColumn)
        assertFalse(d3.requiresOwnerPhone)

        val m4Title = listOf("", "رسائل فورية (1087)")
        val m4Headers = listOf("#", "من", "إلى", "المضمون", "نوع الرسالة", "SMSC", "وصف الجهاز", "المجلد", "الموقع", "المصدر", "الختم الزمني-التاريخ", "الختم الزمني-الوقت")
        val m4Data = listOf("1", "900", "", "تنبيه خدمة", "SMS", "+966505051152", "", "Inbox", "", "", "45200.5", "06/12/2020 12:08:54 AM(UTC+3)")
        val d4 = SmsColumnDetector.detect(listOf(row("نموذج٤", 1, m4Title), row("نموذج٤", 2, m4Headers), row("نموذج٤", 3, m4Data)))
        assertEquals(2L, d4.headerRowNumber)
        assertEquals(3, d4.mapping?.bodyColumn)
        assertEquals(10, d4.mapping?.dateColumn)
        assertEquals(11, d4.mapping?.timeColumn)
        assertEquals(7, d4.mapping?.directionColumn)
        assertFalse(d4.requiresOwnerPhone)

        val m5Headers = MutableList(42) { "" }
        m5Headers[0] = "#"; m5Headers[1] = "دردشة #"
        m5Headers[18] = "من"; m5Headers[19] = "إلى"; m5Headers[25] = "المضمون"
        m5Headers[30] = "الختم الزمني: التاريخ"; m5Headers[31] = "الختم الزمني: الوقت"
        val m5Data = MutableList(42) { "" }
        m5Data[0] = "1"; m5Data[1] = "98"
        m5Data[18] = "Owner (المالك)"; m5Data[19] = "711234567"
        m5Data[25] = "رسالة داخل دردشة"; m5Data[30] = "45200.5"
        m5Data[31] = "23/01/2021 06:19:00 PM(UTC+3)"
        val d5 = SmsColumnDetector.detect(
            listOf(row("نموذج٥", 1, listOf("", "دردشة (98)")), row("نموذج٥", 2, m5Headers), row("نموذج٥", 3, m5Data))
        )
        assertEquals(25, d5.mapping?.bodyColumn)
        assertEquals(30, d5.mapping?.dateColumn)
        assertEquals(31, d5.mapping?.timeColumn)
        assertNull(d5.mapping?.peerNameColumn)
        assertFalse(d5.requiresOwnerPhone)

        val d6 = SmsColumnDetector.detect(
            listOf(
                row("نموذج٦", 1, listOf("SNo", "Name", "Phone", "Body", "Date", "Type")),
                row("نموذج٦", 2, listOf("1", "محمد", "716539554", "نص", "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص", "inbox"))
            )
        )
        assertEquals(2, d6.mapping?.peerPhoneColumn)
        assertEquals(1, d6.mapping?.peerNameColumn)
        assertEquals(3, d6.mapping?.bodyColumn)
        assertEquals(5, d6.mapping?.directionColumn)
        assertFalse(d6.requiresOwnerPhone)

        val d7 = SmsColumnDetector.detect(
            listOf(
                row("Sheet6", 1, listOf("#", "من", "إلى", "الاتجاه", "المضمون", "Message Type", "المجلد", "الختم الزمني-التاريخ", "الختم الزمني-الوقت")),
                row("Sheet6", 2, listOf("1", "712345678", "", "واردة", "وارد", "SMS", "Inbox", "45200.5", "06/12/2020 12:08:54 AM(UTC+3)")),
                // This export has a stale "واردة" value even though the row is in Sent.
                row("Sheet6", 3, listOf("2", "", "715227662", "واردة", "712278022", "SMS", "Sent", "45201.5", "06/13/2020 12:08:54 AM(UTC+3)"))
            )
        )
        assertEquals(6, d7.mapping?.directionColumn)
        assertEquals(7, d7.mapping?.dateColumn)
        assertEquals(8, d7.mapping?.timeColumn)
        assertFalse(d7.requiresOwnerPhone)
    }


    @Test
    fun skipsNearMatchHeaderAndFindsTheFollowingApprovedTemplate() {
        val rows = listOf(
            SmsRawSpreadsheetRow("Export", 1, listOf("من", "إلى", "المضمون", "التاريخ")),
            SmsRawSpreadsheetRow("Export", 2, listOf("SNo", "Name", "Phone", "Body", "Date", "Type")),
            SmsRawSpreadsheetRow("Export", 3, listOf("1", "أحمد", "770250520", "رسالة", "2026-12-01", "inbox"))
        )

        val detection = SmsColumnDetector.detect(rows)
        assertEquals(2L, detection.headerRowNumber)
        assertNotNull(detection.mapping)
        assertEquals(3, detection.mapping?.bodyColumn)
    }

    @Test
    fun rejectsGenericArabicFourColumnLayoutOutsideTheSevenApprovedTemplates() {
        val rows = listOf(
            SmsRawSpreadsheetRow(
                "أي ورقة",
                1,
                listOf("من", "إلى", "المضمون", "التاريخ")
            ),
            SmsRawSpreadsheetRow(
                "أي ورقة",
                2,
                listOf("712345678", "771234567", "رسالة عادية", "2026-12-01")
            )
        )

        val detection = SmsColumnDetector.detect(rows)
        assertFalse(detection.hasHeaderRow && detection.mapping != null)
        assertNull(detection.mapping)
    }

    @Test
    fun rejectsArabicEndpointsWithTimestampButWithoutApprovedCellebriteMarkers() {
        val rows = listOf(
            SmsRawSpreadsheetRow(
                "Messages",
                1,
                listOf("من", "إلى", "المضمون", "التاريخ", "الوقت")
            ),
            SmsRawSpreadsheetRow(
                "Messages",
                2,
                listOf("712345678", "771234567", "رسالة", "2026-12-01", "10:00")
            )
        )

        assertNull(SmsColumnDetector.detect(rows).mapping)
    }

    @Test
    fun detectsLaboratoryRoleColumnFromFirstTwentyRowsAndUsesSentTimeWithoutOwner() {
        fun row(number: Long, cells: List<String>) = SmsRawSpreadsheetRow("Lab Messages", number, cells)
        val rows = listOf(
            row(1, listOf("وقت الاستلام", "رقم المستقبل", "المرسل", "الحالة", "وقت الإرسال", "الرسالة", "-", "")),
            row(2, listOf("2020-01-06 20:31:00", "771234567", "712345678", "delivered", "2020-01-06 20:32:00", "رسالة واردة", "Reciever", "064a064806280")),
            row(3, listOf("2020-01-06 20:33:00", "771234567", "712345678", "sent", "2020-01-06 20:34:00", "رسالة صادرة", "Sender", "064a064806280"))
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping
        assertNotNull(mapping)
        assertEquals(6, mapping?.directionColumn)
        assertEquals(4, mapping?.dateColumn)
        assertNull(mapping?.receivedTimestampColumn)
        assertNull(mapping?.sentTimestampColumn)
        assertFalse(detection.requiresOwnerPhone)

        val imported = SmsImportPipeline.mapRow(
            row = rows[1],
            mapping = mapping!!.copy(ownerName = "Messages"),
            archiveId = 31,
            sourceFileId = 41,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(imported.message)
        assertEquals(
            SmsImportPipeline.parseTimestamp("2020-01-06 20:32:00", timeZone = TimeZone.getTimeZone("UTC")),
            imported.message?.timestampMs
        )
    }

    @Test
    fun importsCellebriteCombinedNumberAndNameWhenOwnerHasNoPhone() {
        fun row(number: Long, cells: List<String>) = SmsRawSpreadsheetRow("Messages", number, cells)
        val rows = listOf(
            row(1, listOf("", "رسائل فورية (16)")),
            row(2, listOf("#", "من", "إلى", "الاتجاه", "المضمون", "Message Type", "الختم الزمني-التاريخ", "الختم الزمني-الوقت")),
            row(3, listOf("1", "714996746 يوسف سفياني", "", "واردة", "مرحبا_x000d_كيف حالك", "SMS", "2020-01-06 20:32:00", ""))
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping
        assertNotNull(mapping)
        assertFalse(detection.requiresOwnerPhone)
        val imported = SmsImportPipeline.mapRow(
            rows[2],
            mapping!!.copy(ownerName = "Messages"),
            archiveId = 32,
            sourceFileId = 42,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(imported.message)
        assertEquals("714996746", imported.message?.senderRaw)
        assertEquals("Messages", imported.message?.receiverRaw)
        assertEquals("يوسف سفياني", imported.message?.peerNameRaw)
        assertEquals("مرحبا\nكيف حالك", imported.message?.body)
        assertEquals("", imported.message?.receiverNormalized)
    }

    @Test
    fun recognizesCellebriteOwnerMarkerWithoutPhoneAndImportsThePeer() {
        fun row(number: Long, cells: List<String>) = SmsRawSpreadsheetRow("دردشة", number, cells)
        val headers = listOf("#", "دردشة #", "من", "إلى", "المضمون", "الختم الزمني: التاريخ", "الختم الزمني: الوقت")
        val values = listOf("1", "98", "Owner (المالك)", "711234567", "رسالة_x000d_داخل الدردشة", "2021-01-23 18:19:00", "")
        val detection = SmsColumnDetector.detect(listOf(row(1, headers), row(2, values)))
        assertNotNull(detection.mapping)
        assertFalse(detection.requiresOwnerPhone)
        val result = SmsImportPipeline.mapRow(
            row(2, values),
            detection.mapping!!.copy(ownerName = "Messages"),
            archiveId = 33,
            sourceFileId = 43,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(result.message)
        assertEquals("Messages", result.message?.senderRaw)
        assertEquals("711234567", result.message?.receiverRaw)
        assertEquals("رسالة\nداخل الدردشة", result.message?.body)
    }

    @Test
    fun importsStandardBackupTemplateWithBlankOwnerAndArabicWeekdayTimestamp() {
        val rows = listOf(
            SmsRawSpreadsheetRow("Messages", 1, listOf("SNo", "Name", "Phone", "Body", "Date", "Type")),
            SmsRawSpreadsheetRow("Messages", 2, listOf("1", "محمد", "716539554", "رسالة شخصية", "السبت ٢٠/٠٢/٢٠٢١ at ٠٩:٤٠:٤٩ م", "inbox"))
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping
        assertNotNull(mapping)
        assertEquals(1, mapping?.peerNameColumn)
        assertEquals(2, mapping?.peerPhoneColumn)
        assertEquals(5, mapping?.directionColumn)
        assertFalse(detection.requiresOwnerPhone)
        val imported = SmsImportPipeline.mapRow(
            rows[1],
            mapping!!.copy(ownerName = "Messages"),
            archiveId = 34,
            sourceFileId = 44,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(imported.message)
        assertEquals("محمد", imported.message?.peerNameRaw)
        assertEquals(
            SmsImportPipeline.parseTimestamp("السبت ٢٠/٠٢/٢٠٢١ at ٠٩:٤٠:٤٩ م", timeZone = TimeZone.getTimeZone("UTC")),
            imported.message?.timestampMs
        )
    }

    @Test
    fun mapsSeparateSenderAndReceiverNamesWithoutTreatingThemAsPhoneNumbers() {
        val rows = listOf(
            SmsRawSpreadsheetRow("Messages", 1, listOf("Sender Phone", "Sender Name", "Receiver Phone", "Receiver Name", "Direction", "Body", "Date")),
            SmsRawSpreadsheetRow("Messages", 2, listOf("712345678", "يوسف", "771234567", "محمد", "inbox", "مرحبا", "2021-02-20 09:40:49"))
        )
        val detection = SmsColumnDetector.detect(rows)
        assertNull(detection.mapping)
        val mapping = SmsColumnMapping(
            senderColumn = 0,
            senderNameColumn = 1,
            receiverColumn = 2,
            receiverNameColumn = 3,
            directionColumn = 4,
            bodyColumn = 5,
            dateColumn = 6
        )
        val result = SmsImportPipeline.mapRow(
            rows[1],
            mapping,
            archiveId = 35,
            sourceFileId = 45,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(result.message)
        assertEquals("يوسف", result.message?.senderNameRaw)
        assertEquals("محمد", result.message?.receiverNameRaw)
        assertEquals("يوسف", result.message?.peerNameRaw)
    }

    @Test
    fun rejectsUnapprovedSchemaAfterMoreThanFortyPreambleRows() {
        val preamble = List(45) { index ->
            SmsRawSpreadsheetRow("LongReport", index + 1L, listOf("عنوان تمهيدي ${index + 1}"))
        }
        val headers = SmsRawSpreadsheetRow(
            "LongReport", 46,
            listOf("#", "رقم جهة الاتصال", "محتوى الرسالة", "تاريخ ووقت الرسالة", "نوع الرسالة")
        )
        val data = SmsRawSpreadsheetRow(
            "LongReport", 47,
            listOf("1", "712345678", "رسالة اختبار", "2026-12-05 14:35:20", "inbox")
        )
        val detected = SmsColumnDetector.detect(preamble + listOf(headers, data))
        assertFalse(detected.hasHeaderRow)
        assertNull(detected.headerRowNumber)
        assertNull(detected.mapping)
    }



    @Test
    fun rejectsTheFirstRowWhenColumnLabelsAreUnfamiliar() {
        val header = SmsRawSpreadsheetRow(
            "CustomExport", 1, listOf("طرف أ", "طرف ب", "النص", "الختم")
        )
        val data = SmsRawSpreadsheetRow(
            "CustomExport", 2, listOf("777123456", "711234567", "رسالة شخصية", "2026-12-05 10:15:00")
        )
        val detected = SmsColumnDetector.detect(listOf(header, data))
        assertFalse(detected.hasHeaderRow)
        assertNull(detected.headerRowNumber)
        assertNull(detected.mapping)
    }

    @Test
    fun rejectsFourColumnArabicNearMatchEvenWhenItIsTheFirstHeaderRow() {
        val firstHeader = SmsRawSpreadsheetRow(
            "NormalExport", 1, listOf("من", "إلى", "المضمون", "الختم الزمني: التاريخ")
        )
        val data = SmsRawSpreadsheetRow(
            "NormalExport", 2, listOf("777123456", "711234567", "رسالة", "2026-12-05 10:15:00")
        )
        val laterHeaderLikeRow = SmsRawSpreadsheetRow(
            "NormalExport", 3, listOf("من", "إلى", "المضمون", "الختم الزمني: التاريخ")
        )
        val detected = SmsColumnDetector.detect(listOf(firstHeader, data, laterHeaderLikeRow))
        assertNull(detected.mapping)
        assertNull(detected.headerRowNumber)
    }

    @Test
    fun infersMissingEndpointFromItsPositionWhenDirectionColumnIsInconsistent() {
        val result = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("Sheet6", 7, listOf("", "715227662", "رسالة صادرة", "2026-12-05", "واردة")),
            SmsColumnMapping(
                senderColumn = 0, receiverColumn = 1, bodyColumn = 2, dateColumn = 3,
                directionColumn = 4, ownerPhone = "+967771234567", ownerPhoneRequired = true
            ),
            archiveId = 1, sourceFileId = 1, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(result.message)
        assertEquals("+967771234567", result.message?.senderNormalized)
        assertEquals("+967715227662", result.message?.receiverNormalized)
        assertEquals("", result.message?.peerNameRaw)
    }

    @Test
    fun fillsOmittedOwnerEndpointFromDirectionWithoutGuessingOtherEndpoint() {
        val incoming = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("Export", 2, listOf("712345678", "", "رسالة واردة", "2026-12-05", "واردة")),
            SmsColumnMapping(
                senderColumn = 0, receiverColumn = 1, bodyColumn = 2, dateColumn = 3,
                directionColumn = 4, ownerPhone = "+967771234567", ownerPhoneRequired = true
            ),
            archiveId = 1, sourceFileId = 1, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(incoming.message)
        assertEquals("+967712345678", incoming.message?.senderNormalized)
        assertEquals("+967771234567", incoming.message?.receiverNormalized)

        val outgoing = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("Export", 3, listOf("", "712345678", "رسالة صادرة", "2026-12-05", "صادرة")),
            SmsColumnMapping(
                senderColumn = 0, receiverColumn = 1, bodyColumn = 2, dateColumn = 3,
                directionColumn = 4, ownerPhone = "+967771234567", ownerPhoneRequired = true
            ),
            archiveId = 1, sourceFileId = 1, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(outgoing.message)
        assertEquals("+967771234567", outgoing.message?.senderNormalized)
        assertEquals("+967712345678", outgoing.message?.receiverNormalized)
    }

    @Test
    fun choosesReceivedOrSentTimestampByMatchingOwnerEndpoint() {
        val mapping = SmsColumnMapping(
            senderColumn = 2,
            receiverColumn = 1,
            bodyColumn = 5,
            dateColumn = 0,
            receivedTimestampColumn = 0,
            sentTimestampColumn = 4,
            ownerPhone = "+967771234567",
            ownerPhoneRequired = true
        )
        val received = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("نموذج٣", 2, listOf("45200.25", "+967771234567", "+967712345678", "delivered", "45200.75", "رسالة واردة")),
            mapping, archiveId = 1, sourceFileId = 1, timeZone = TimeZone.getTimeZone("UTC")
        )
        val sent = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("نموذج٣", 3, listOf("45200.25", "+967712345678", "+967771234567", "sent", "45200.75", "رسالة صادرة")),
            mapping, archiveId = 1, sourceFileId = 1, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(received.message)
        assertNotNull(sent.message)
        assertEquals(SmsImportPipeline.parseTimestamp("45200.25"), received.message?.timestampMs)
        assertEquals(SmsImportPipeline.parseTimestamp("45200.75"), sent.message?.timestampMs)
    }

    @Test
    fun ownerMarkerInCombinedChatExportUsesFilenameIdentity() {
        val result = SmsImportPipeline.mapRow(
            SmsRawSpreadsheetRow("نموذج٥", 3, List(32) { index ->
                when (index) {
                    18 -> "Owner (المالك)"
                    19 -> "711234567"
                    20 -> "مشارك"
                    25 -> "رسالة ضمن دردشة"
                    30 -> "45200.5"
                    31 -> "06/12/2020 12:08:54 AM(UTC+3)"
                    else -> ""
                }
            }),
            SmsColumnMapping(
                senderColumn = 18, receiverColumn = 19, bodyColumn = 25, dateColumn = 31,
                ownerPhone = "+967771234567", ownerPhoneRequired = true
            ),
            archiveId = 1, sourceFileId = 1, timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(result.message)
        assertEquals("+967771234567", result.message?.senderNormalized)
        assertEquals("+967711234567", result.message?.receiverNormalized)
    }

    @Test
    fun excelSerialFractionWinsOverAdjacentFullDateTimeText() {
        val utc = TimeZone.getTimeZone("UTC")
        val exportZone = TimeZone.getTimeZone("GMT+03:00")
        val serialOnly = SmsImportPipeline.parseTimestamp("45200.5", "", exportZone)
        val withCompanion = SmsImportPipeline.parseTimestamp("45200.5", "06/12/2020 12:08:54 AM(UTC+3)", utc)
        assertNotNull(serialOnly)
        assertEquals(serialOnly, withCompanion)
        assertNotNull(SmsImportPipeline.parseTimestamp("06/12/2020 12:08:54 AM(UTC+3)", "", utc))
    }


    @Test
    fun appliesExplicitUtcOffsetWhenOffsetIsInDateOrTimeCell() {
        val exportZone = TimeZone.getTimeZone("GMT+03:00")
        val expected = java.util.Calendar.getInstance(exportZone, java.util.Locale.US).apply {
            clear()
            set(2020, java.util.Calendar.DECEMBER, 6, 0, 8, 54)
        }.timeInMillis
        val utc = TimeZone.getTimeZone("UTC")

        assertEquals(
            expected,
            SmsImportPipeline.parseTimestamp("06/12/2020", "12:08:54 AM (UTC+03:00)", utc)
        )
        assertEquals(
            expected,
            SmsImportPipeline.parseTimestamp("06/12/2020 12:08:54 AM (UTC+03:00)", "", utc)
        )
        // The real workbook stores a fractional Excel serial and repeats the local timestamp beside it.
        assertEquals(
            expected,
            SmsImportPipeline.parseTimestamp("44171.00618055556", "06/12/2020 12:08:54 AM(UTC+3)", utc)
        )
    }

}
