package com.example

import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsImportPipeline
import com.example.domain.sms.SmsRawSpreadsheetRow
import com.example.domain.sms.SmsColumnMapping
import com.example.domain.sms.SmsImportFilter
import com.example.domain.sms.SmsStreamingReaderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SmsRealWorldTemplatesTests {

    private fun row(sheet: String, number: Long, vararg cells: String) =
        SmsRawSpreadsheetRow(sheet, number, cells.toList())

    private fun classify(rows: List<SmsRawSpreadsheetRow>, fileName: String = "export.xlsx") =
        SheetContentClassifier.classifySmsSheet(rows.map { it.cells }, fileName)

    @Test
    fun detectsInstantMessagesModel16AfterTitlePreamble() {
        val rows = listOf(
            row("رسائل فورية", 1, "رسائل فورية (16)"),
            row("رسائل فورية", 2, "SNo", "Name", "Phone", "Body", "Date", "Type"),
            row("رسائل فورية", 3, "1", "يوسف سفياني", "714996746", "رسالة شخصية", "2020-05-22 10:57:15", "inbox")
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(2L, detection.headerRowNumber)
        assertEquals(2, detection.mapping?.peerPhoneColumn)
        assertEquals(5, detection.mapping?.directionColumn)
    }

    @Test
    fun rejectsDirectArabicEndpointsWithoutFullCellebriteMarkers() {
        val rows = listOf(
            row("رسائل فورية", 1, "رسائل فورية (1087)"),
            row("رسائل فورية", 2, "من", "إلى", "المضمون", "الختم الزمني: التاريخ"),
            row("رسائل فورية", 3, "712345678", "777123456", "رسالة بين طرفين", "2020-05-22 10:57:15")
        )
        val detection = SmsColumnDetector.detect(rows)
        assertEquals(SheetContentType.UNCERTAIN, classify(rows).type)
        assertNull(detection.mapping)
    }

    @Test
    fun detectsBriefMessageExportAfterMultiplePreambleRows() {
        val rows = listOf(
            row("Messages", 1, "Brief Message Export"),
            row("Messages", 2, "Exported by handset"),
            row("Messages", 3, "Sends", "Receives", "DateSend", "DateReceive", "Messages"),
            row("Messages", 4, "771234567", "712345678", "03/11/2022 01:32 PM", "03/11/2022 01:32 PM", "مرحبا")
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(3L, detection.headerRowNumber)
        assertEquals(4, detection.mapping?.bodyColumn)
    }

    @Test
    fun detectsCallingNumberAndMessageDataTemplate() {
        val rows = listOf(
            row("Messages", 1, "Index", "MsgId", "ScNo", "Calling Number", "Called Number", "Submit Time", "Message Data"),
            row("Messages", 2, "1", "MSG-123", "967700000001", "771234567", "712345678", "2022-04-03 20:03:15", "رسالة مختبر")
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(3, detection.mapping?.senderColumn)
        assertEquals(4, detection.mapping?.receiverColumn)
        assertEquals(6, detection.mapping?.bodyColumn)
        assertEquals(5, detection.mapping?.dateColumn)
    }

    @Test
    fun detectsCellebriteChat98WithoutTreatingConversationStartAsCallLog() {
        val rows = listOf(
            row("دردشة", 1, "دردشة (98)"),
            row(
                "دردشة", 2,
                "وقت البدء: التاريخ", "وقت البدء: الوقت", "من", "إلى", "المضمون",
                "الختم الزمني-التاريخ", "الختم الزمني-الوقت", "نوع الرسالة", "المجلد"
            ),
            row(
                "دردشة", 3,
                "2020-05-22", "10:00:00 PM", "Owner (المالك) غير معروف",
                "714996746 يوسف سفياني", "مرحبا_x000d_بكم",
                "22/05/2020", "10:57:15 PM(UTC+3)", "SMS", "Inbox"
            )
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(2L, detection.headerRowNumber)
        assertNotNull(mapping)
        assertEquals(5, mapping?.dateColumn)
        assertEquals(6, mapping?.timeColumn)
        assertEquals(8, mapping?.directionColumn)
        assertNull(mapping?.receivedTimestampColumn)
    }

    @Test
    fun prefersFullSendTimestampOverReceiveTimeOnlyAndSkipsHexPayload() {
        val hexPayload = "064a064806330641002006270644064506330641"
        val rows = listOf(
            row(
                "Lab", 1,
                "وقت الاستلام", "رقم المستقبل", "المرسل", "الحالة",
                "وقت الارسال", "Message Data", "الرسالة"
            ),
            row(
                "Lab", 2,
                "20:32:07", "777123456", "711234567", "received",
                "2020-01-06 20:32:00", hexPayload, "رسالة واضحة"
            )
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertNotNull(mapping)
        assertEquals(4, mapping?.dateColumn)
        assertEquals(6, mapping?.bodyColumn)
        assertNull(mapping?.timeColumn)
        assertTrue(detection.dateCandidates.contains(4))
        assertFalse(detection.dateCandidates.contains(0))
    }

    @Test
    fun rejectsMessageFormatAndFolderWithoutApprovedCellebriteStructure() {
        val rows = listOf(
            row("Cellebrite", 1, "من", "إلى", "المضمون", "الختم الزمني-التاريخ",
                "نوع الرسالة", "المجلد"),
            row("Cellebrite", 2, "712345678", "777123456", "رسالة", "2020-05-22 10:57:15",
                "MMS", "Sent")
        )
        val detection = SmsColumnDetector.detect(rows)
        assertEquals(SheetContentType.UNCERTAIN, classify(rows).type)
        assertNull(detection.mapping)
    }

    @Test
    fun rejectsSentAndReadDateColumnsWithoutApprovedCellebriteStructure() {
        val rows = listOf(
            row("Cellebrite", 1, "من", "إلى", "المضمون", "مقروءة-التاريخ",
                "أرسل-التاريخ", "نوع الرسالة", "المجلد"),
            row("Cellebrite", 2, "712345678", "777123456", "رسالة",
                "2020-05-22 10:58:00", "2020-05-22 10:57:15", "SMS", "Inbox")
        )
        val detection = SmsColumnDetector.detect(rows)
        assertEquals(SheetContentType.UNCERTAIN, classify(rows).type)
        assertNull(detection.mapping)
    }

    @Test
    fun mapsSnoNamePhoneTemplateUsingArabicWeekdayTimestamp() {
        val headers = row("SMS Backup", 1, "SNo", "Name", "Phone", "Body", "Date", "Type")
        val data = row(
            "SMS Backup", 2, "1", "يوسف سفياني", "714996746", "رسالة شخصية",
            "السبت ٢٠/٠٢/٢٠٢١ at ٠٩:٤٠:٤٩ م", "inbox"
        )
        val detection = SmsColumnDetector.detect(listOf(headers, data))
        val mapping = detection.mapping?.copy(ownerPhone = "+967771234567")

        assertNotNull(mapping)
        val result = SmsImportPipeline.mapRow(
            data,
            mapping!!,
            archiveId = 1,
            sourceFileId = 1,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        val expected = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2021, Calendar.FEBRUARY, 20, 21, 40, 49)
        }.timeInMillis

        assertNotNull(result.message)
        assertEquals(expected, result.message?.timestampMs)
        assertEquals("يوسف سفياني", result.message?.peerNameRaw)
    }

    @Test
    fun parsesArabicWeekdayTimestampWithArabicDigitsAndAtSeparator() {
        val utc = TimeZone.getTimeZone("UTC")
        val actual = SmsImportPipeline.parseTimestamp(
            "السبت ٢٠/٠٢/٢٠٢١ at ٠٩:٤٠:٤٩ م",
            timeZone = utc
        )
        val expected = Calendar.getInstance(utc).apply {
            clear()
            set(2021, Calendar.FEBRUARY, 20, 21, 40, 49)
        }.timeInMillis

        assertEquals(expected, actual)
    }

    @Test
    fun parsesCellebriteTimestampWithSeparateTimeAndUtcPlusThreeOffset() {
        val actual = SmsImportPipeline.parseTimestamp(
            dateValue = "22/05/2020",
            timeValue = "10:57:15 PM(UTC+3)",
            timeZone = TimeZone.getTimeZone("UTC")
        )
        val expected = Calendar.getInstance(TimeZone.getTimeZone("GMT+03:00")).apply {
            clear()
            set(2020, Calendar.MAY, 22, 22, 57, 15)
        }.timeInMillis

        assertEquals(expected, actual)
    }

    @Test
    fun extractsPeerPhoneAndArabicNameFromOneMixedCellebriteEndpointCell() {
        val result = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "Cellebrite", 3,
                listOf("Owner (المالك) غير معروف", "714996746 يوسف سفياني", "مرحبا_x000d_بكم", "22/05/2020", "10:57:15 PM(UTC+3)")
            ),
            mapping = SmsColumnMapping(
                senderColumn = 0,
                receiverColumn = 1,
                bodyColumn = 2,
                dateColumn = 3,
                timeColumn = 4,
                ownerName = "صاحب الهاتف"
            ),
            archiveId = 1,
            sourceFileId = 1,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("صاحب الهاتف", result.message?.senderRaw)
        assertEquals("+967714996746", result.message?.receiverNormalized)
        assertEquals("يوسف سفياني", result.message?.peerNameRaw)
        assertEquals("مرحبا\nبكم", result.message?.body)
    }

    @Test
    fun extractsSaudiInternationalNumberAndPeerNameFromMixedEndpointCell() {
        val result = SmsImportPipeline.mapRow(
            row = SmsRawSpreadsheetRow(
                "Cellebrite", 4,
                listOf("777123456", "+966593244287 بلعيد عبدالله", "رسالة", "2020-05-22 10:57:15")
            ),
            mapping = SmsColumnMapping(
                senderColumn = 0, receiverColumn = 1, bodyColumn = 2, dateColumn = 3
            ),
            archiveId = 1,
            sourceFileId = 1,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertNotNull(result.message)
        assertEquals("+966593244287", result.message?.receiverNormalized)
        assertEquals("بلعيد عبدالله", result.message?.peerNameRaw)
    }


    @Test
    fun backupTemplateAcceptsAllNumberAndDateSynonymsWithPunctuation() {
        val numberHeaders = listOf("Number", "Mobile", "Phone No")
        val dateHeaders = listOf("Date/Time", "DateTime")
        for (numberHeader in numberHeaders) {
            for (dateHeader in dateHeaders) {
                val rows = listOf(
                    row("Backup", 1, "SNo", "Name", numberHeader, "Body", dateHeader, "Type"),
                    row("Backup", 2, "1", "Ahmed", "771234567", "hello", "2022-04-03 10:00:00", "inbox")
                )
                val detection = SmsColumnDetector.detect(rows)
                assertEquals(2, detection.mapping?.peerPhoneColumn)
                assertEquals(4, detection.mapping?.dateColumn)
                assertEquals(SheetContentType.SMS, classify(rows).type)
            }
        }
    }

    @Test
    fun laboratoryTemplateAcceptsExpandedArabicAndMessageDataSynonyms() {
        val rows = listOf(
            row("Lab", 1, "وقت الاستلام", "المستلم", "رقم المرسل", "الحالة", "وقت الإرسال", "محتوى الرسالة"),
            row("Lab", 2, "20:32:07", "777123456", "711234567", "received", "2020-01-06 20:32:00", "رسالة واضحة")
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(2, detection.mapping?.senderColumn)
        assertEquals(1, detection.mapping?.receiverColumn)
        assertEquals(5, detection.mapping?.bodyColumn)
    }

    @Test
    fun rejectsGenericDirectAndIncompleteCellebriteLayoutsOutsideSevenTemplates() {
        val directRows = listOf(
            row("Instant", 1, "المرسل", "رقم المستلم", "نص الرسالة", "التاريخ"),
            row("Instant", 2, "771234567", "712345678", "رسالة مباشرة", "2022-04-03 10:00:00")
        )
        val direct = SmsColumnDetector.detect(directRows)
        assertEquals(SheetContentType.UNCERTAIN, classify(directRows).type)
        assertNull(direct.mapping)

        val cellebriteRows = listOf(
            row("Cellebrite", 1, "Sender (From)", "إلى", "Message Data", "Date/Time",
                "نوع الرسالة", "المجلد"),
            row("Cellebrite", 2, "771234567", "712345678", "رسالة", "2022-04-03 10:00:00",
                "SMS", "Inbox")
        )
        val cellebrite = SmsColumnDetector.detect(cellebriteRows)
        assertEquals(SheetContentType.UNCERTAIN, classify(cellebriteRows).type)
        assertNull(cellebrite.mapping)
    }

    @Test
    fun messageDataTemplateDoesNotRequireIndexScNoOrMsgId() {
        val rows = listOf(
            row("Message Data", 1, "Calling Number", "Called Number", "Submit Time", "Message Data"),
            row("Message Data", 2, "771234567", "712345678", "2022-04-03 20:03:15", "رسالة دون معرّف اختياري")
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(0, detection.mapping?.senderColumn)
        assertEquals(1, detection.mapping?.receiverColumn)
        assertEquals(3, detection.mapping?.bodyColumn)
        assertEquals(2, detection.mapping?.dateColumn)
    }

    @Test
    fun mapsCellebriteArabicTwentyEightColumnsWithSplitTimestampsAndServiceIds() {
        val headers = listOf(
            "#", "من", "إلى", "نسخة", "نسخة مختفية", "الأولوية", "الاتجاه", "الموضوع",
            "المضمون", "نوع الرسالة", "SMSC", "وصف الجهاز", "المجلد", "الموقع", "المصدر",
            "الختم الزمني-التاريخ", "الختم الزمني-الوقت", "أرسل-التاريخ", "أرسل-الوقت",
            "مقروءة-التاريخ", "مقروءة-الوقت", "محذوف", "التسمية", "ملاحظة علامة",
            "معلومات الملف المصدر", "رسالة بنجمة", "مصور", "مشفر يدويًا"
        )
        assertEquals(28, headers.size)

        fun cellebriteRow(
            rowNumber: Long,
            from: String,
            to: String,
            direction: String,
            body: String,
            timestampDate: String = "",
            timestampTime: String = "",
            sentDate: String = "",
            sentTime: String = "",
            readDate: String = "",
            readTime: String = ""
        ): SmsRawSpreadsheetRow {
            val cells = MutableList(28) { "" }
            cells[0] = rowNumber.toString()
            cells[1] = from
            cells[2] = to
            cells[6] = direction
            cells[8] = body
            cells[9] = "SMS"
            cells[15] = timestampDate
            cells[16] = timestampTime
            cells[17] = sentDate
            cells[18] = sentTime
            cells[19] = readDate
            cells[20] = readTime
            return row("Cellebrite", rowNumber, *cells.toTypedArray())
        }

        val dataRows = listOf(
            cellebriteRow(
                2, "+967771234567 (أحمد)", "", "وارد", "رسالة واردة بالأرقام المختلطة",
                timestampDate = "2020-05-24", readDate = "24/05/2020", readTime = "10:30:00 ص"
            ),
            cellebriteRow(
                3, "", "771234568 محمد", "صادر", "رسالة صادرة بالأرقام المختلطة",
                sentDate = "2024-05-25", sentTime = "04:15:00 م"
            ),
            cellebriteRow(
                4, "BankOTP", "", "مستلمة", "رسالة من معرّف خدمة نصي",
                readDate = "45292", readTime = "0.5"
            ),
            cellebriteRow(
                5, "", "54321", "مرسلة", "رسالة إلى كود قصير",
                sentDate = "45292", sentTime = "0.5"
            ),
            cellebriteRow(
                6, "+967771234569 (خالد)", "", "Incoming", "تاريخ صحيح ووقت تالف",
                readDate = "2020-05-24", readTime = "وقت غير صالح"
            ),
            cellebriteRow(
                7, "", "771234570 ناصر", "Outgoing", "تاريخ ISO ووقت فارغ",
                sentDate = "2024-05-26", sentTime = ""
            )
        )
        val rows = listOf(row("Cellebrite", 1, *headers.toTypedArray())) + dataRows
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertNotNull(mapping)
        assertEquals(1, mapping?.senderColumn)
        assertEquals(2, mapping?.receiverColumn)
        assertEquals(6, mapping?.directionColumn)
        assertEquals(8, mapping?.bodyColumn)
        assertEquals(15, mapping?.dateColumn)
        assertEquals(16, mapping?.timeColumn)
        assertEquals(17, mapping?.sentTimestampColumn)
        assertEquals(18, mapping?.sentTimeColumn)
        assertEquals(19, mapping?.receivedTimestampColumn)
        assertEquals(20, mapping?.receivedTimeColumn)
        assertFalse(detection.requiresOwnerPhoneForDirection)
        assertFalse(detection.requiresOwnerPhoneForTimestampSelection)

        val resolvedMapping = mapping!!.copy(
            ownerPhone = "+967770000001",
            ownerName = "صاحب الهاتف"
        )
        val settings = SmsImportFilter.Settings(
            excludeKnownCarriers = false,
            excludeAdvertisements = false,
            excludeMissedCallNotifications = false
        )
        val results = dataRows.map { data ->
            SmsImportPipeline.mapRow(
                row = data,
                mapping = resolvedMapping,
                archiveId = 1L,
                sourceFileId = 7L,
                timeZone = TimeZone.getTimeZone("UTC"),
                filterSettings = settings
            )
        }

        assertEquals("Every Cellebrite row must become a persisted message, including service IDs in REVIEW.", 6, results.count { it.message != null })
        assertTrue(results.all { it.message != null })
        assertEquals("+967771234567", results[0].message?.senderNormalized)
        assertEquals("+967770000001", results[0].message?.receiverNormalized)
        assertEquals("أحمد", results[0].message?.peerNameRaw)
        assertEquals("+967770000001", results[1].message?.senderNormalized)
        assertEquals("+967771234568", results[1].message?.receiverNormalized)
        assertEquals("محمد", results[1].message?.peerNameRaw)
        assertEquals("REVIEW", results[2].message?.importDecision)
        assertEquals("REVIEW", results[3].message?.importDecision)

        fun utc(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
            Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(year, month - 1, day, hour, minute, 0)
            }.timeInMillis

        assertEquals(utc(2020, 5, 24, 10, 30), results[0].message?.timestampMs)
        assertEquals(utc(2024, 5, 25, 16, 15), results[1].message?.timestampMs)
        assertEquals(utc(2024, 1, 1, 12, 0), results[2].message?.timestampMs)
        assertEquals(utc(2024, 1, 1, 12, 0), results[3].message?.timestampMs)
        assertEquals(utc(2020, 5, 24), results[4].message?.timestampMs)
        assertEquals(utc(2024, 5, 26), results[5].message?.timestampMs)
    }

    @Test
    fun rejectsCompactMobileHeadersInContactsWithCreatedDate() {
        val result = SheetContentClassifier.classifySmsSheet(
            listOf(
                listOf("SNo", "FullName", "Mobile1", "Mobile2", "Created Date"),
                listOf("1", "أحمد", "771234567", "712345678", "2020-01-01")
            ),
            "contacts.xlsx"
        )

        assertEquals(SheetContentType.CONTACTS, result.type)
    }

    @Test
    fun ignoresZipFilesWithoutAttemptingToTreatThemAsSmsWorkbooks() {
        assertTrue(SheetContentClassifier.isExcludedSmsArchiveFileName("sms-export.zip"))
        assertFalse(SmsStreamingReaderFactory.isSupportedExtension("sms-export.zip"))
        assertEquals(
            SheetContentType.UNCERTAIN,
            SheetContentClassifier.classifySmsSheet(
                listOf(listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")),
                "sms-export.zip"
            ).type
        )
    }

    @Test
    fun excludesYouMtnArabicNumericMissedCallNotificationEvenWhenSenderIsPhoneNumber() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "736035954",
                receiver = "777123456",
                body = "٧٣٦٠٣٥٩٥٤ إتصل بك في ٢٣\\٠٢\\٢٠٢٠ الساعة ٠٩:٤٦ ص عددالمرات ١"
            )
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.MISSED_CALL_NOTIFICATION, result.reason)
    }

    @Test
    fun excludesMawjoodMissedCallNotificationEvenWhenSenderIsPhoneNumber() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "+966501234567",
                receiver = "777123456",
                body = "You have (1) missed call(s), 27/05 17:27. This SMS is from Mawjood service."
            )
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.MISSED_CALL_NOTIFICATION, result.reason)
    }
}
