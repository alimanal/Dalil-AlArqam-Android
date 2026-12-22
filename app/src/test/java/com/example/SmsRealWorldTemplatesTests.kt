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
    fun detectsSixDirectSmsWorkbookModelsUsingTheirRealHeaderShapes() {
        val samples = listOf(
            listOf(
                row("Model 1", 1, "", "رسائل فورية (16)"),
                row("Model 1", 2, "#", "من", "إلى", "الاتجاه", "المضمون", "Message Type", "الختم الزمني-التاريخ", "الختم الزمني-الوقت"),
                row("Model 1", 3, "1", "714996746 يوسف", "", "واردة", "رسالة شخصية", "SMS", "2020-05-22 22:57:15", "22/05/2020 10:57:15 PM(UTC+3)")
            ),
            listOf(
                row("Model 2", 1, "#", "من", "إلى", "نسخة", "نسخة مختفية", "الأولوية", "الاتجاه", "الموضوع", "المضمون", "نوع الرسالة", "SMSC", "وصف الجهاز", "المجلد", "الموقع", "المصدر", "الختم الزمني-التاريخ", "الختم الزمني-الوقت"),
                row("Model 2", 2, "1", "712698952", "", "", "", "", "واردة", "", "رسالة شخصية", "SMS", "", "", "Inbox", "", "", "2021-02-05 10:13:23", "05/02/2021 10:13:23 AM(UTC+3)")
            ),
            listOf(
                row("Model 3", 1, "وقت الاستلام", "رقم المستقبل", "المرسل", "الحالة", "وقت الارسال", "الرسالة", "-", "-"),
                row("Model 3", 2, "2020-02-14 17:07:45", "967736035954", "967735337009", "s-delivered", "2020-02-14 17:07:00", "رسالة شخصية", "Reciever", "064a0648")
            ),
            listOf(
                row("Model 4", 1, "", "رسائل فورية (1087)"),
                row("Model 4", 2, "#", "من", "إلى", "المضمون", "نوع الرسالة", "SMSC", "وصف الجهاز", "المجلد", "الموقع", "المصدر", "الختم الزمني-التاريخ", "الختم الزمني-الوقت"),
                row("Model 4", 3, "1", "MYSAWA-AD", "", "رسالة خدمة", "SMS", "+966505051152", "", "Inbox", "", "Phone", "2021-05-28 22:36:43", "28/05/2021 10:36:43 PM(UTC+3)")
            ),
            listOf(
                row("Model 6", 1, "SNo", "Name", "Phone", "Body", "Date", "Type"),
                row("Model 6", 2, "1", "محرش", "+967716204445", "رسالة شخصية", "السبت ٢٠/٠٢/٢٠٢١ at ٠٩:٤٠:٤٩ م", "inbox")
            ),
            listOf(
                row("Model 7", 1, "#", "من", "إلى", "الاتجاه", "المضمون", "Message Type", "المجلد", "الختم الزمني-التاريخ", "الختم الزمني-الوقت"),
                row("Model 7", 2, "1", "+966551016947", "", "واردة", "رسالة شخصية", "SMS", "Inbox", "2018-04-30 19:37:08", "4/30/2018 7:37:08 PM")
            )
        )

        samples.forEachIndexed { index, rows ->
            val detection = SmsColumnDetector.detect(rows)
            assertNotNull("Model ${index + 1} must have a usable mapping", detection.mapping)
            assertEquals("Model ${index + 1} must classify as SMS", SheetContentType.SMS, classify(rows).type)
            if (index == 2) {
                assertEquals(6, detection.mapping?.directionColumn)
                assertFalse(detection.requiresOwnerPhone)
            }
        }
    }

    @Test
    fun usesRecieverAndSenderRowMarkersToChooseTheCorrectTimestampWithoutOwnerPhone() {
        val rows = listOf(
            row("Model 3", 1, "وقت الاستلام", "رقم المستقبل", "المرسل", "الحالة", "وقت الارسال", "الرسالة", "-", "-"),
            row("Model 3", 2, "2020-02-14 17:07:45", "967736035954", "967735337009", "s-delivered", "2020-02-14 17:07:00", "رسالة واردة", "Reciever", "064a0648"),
            row("Model 3", 3, "2020-02-14 17:23:46", "967735337009", "967736035954", "s-delivered", "2020-02-14 17:23:00", "118639102.0", "Sender", "118639102")
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping
        assertNotNull(mapping)
        assertEquals(6, mapping?.directionColumn)
        assertFalse(detection.requiresOwnerPhone)

        val incoming = SmsImportPipeline.mapRow(
            rows[1], mapping!!, archiveId = 1, sourceFileId = 1,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        val outgoing = SmsImportPipeline.mapRow(
            rows[2], mapping, archiveId = 1, sourceFileId = 1,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(incoming.message)
        assertNotNull(outgoing.message)
        assertEquals(
            SmsImportPipeline.parseTimestamp("2020-02-14 17:07:45", timeZone = TimeZone.getTimeZone("UTC")),
            incoming.message?.timestampMs
        )
        assertEquals(
            SmsImportPipeline.parseTimestamp("2020-02-14 17:23:00", timeZone = TimeZone.getTimeZone("UTC")),
            outgoing.message?.timestampMs
        )
        assertEquals("118639102.0", outgoing.message?.body)
    }

    @Test
    fun preservesAlphaAndShortCodeSendersWhenTheReceiverIsVerified() {
        val mapping = SmsColumnMapping(
            senderColumn = 0,
            receiverColumn = 1,
            bodyColumn = 2,
            dateColumn = 3,
            directionColumn = 4,
            ownerPhone = "771234567"
        )
        listOf("Facebook", "111 111").forEach { serviceSender ->
            val result = SmsImportPipeline.mapRow(
                row("Service SMS", 2, serviceSender, "", "إشعار خدمة شخصي", "2026-12-20 10:15:00", ""),
                mapping,
                archiveId = 3,
                sourceFileId = 9,
                timeZone = TimeZone.getTimeZone("UTC")
            )
            assertNotNull("$serviceSender should be preserved as a sender ID", result.message)
            assertEquals("", result.message?.senderNormalized)
            assertEquals("+967771234567", result.message?.receiverNormalized)
        }
    }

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
    fun detectsInstantMessagesModel1087WithDirectArabicEndpoints() {
        val rows = listOf(
            row("رسائل فورية", 1, "رسائل فورية (1087)"),
            row("رسائل فورية", 2, "من", "إلى", "المضمون", "الختم الزمني: التاريخ"),
            row("رسائل فورية", 3, "712345678", "777123456", "رسالة بين طرفين", "2020-05-22 10:57:15")
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(1, detection.mapping?.receiverColumn)
        assertEquals(2, detection.mapping?.bodyColumn)
        assertEquals(3, detection.mapping?.dateColumn)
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
                "#", "دردشة #", "المعرف", "وقت البدء: التاريخ", "وقت البدء: الوقت",
                "آخر نشاط: التاريخ", "آخر نشاط: الوقت", "الاسم", "الوصف", "المشاركون",
                "عدد المرفقات", "المصدر", "رسالة فورية #", "من", "إلى",
                "المضمون", "الحالة", "الختم الزمني: التاريخ", "الختم الزمني: الوقت",
                "نوع الرسالة", "المجلد"
            ),
            row(
                "دردشة", 3,
                "1", "1", "65", "2021-01-23 18:19:00", "23/01/2021 06:19:00 PM",
                "2021-01-23 18:19:00", "23/01/2021 06:19:00 PM", "INFO", "وصف",
                "INFO Owner (المالك)", "0", "Native Messages", "1", "INFO",
                "Owner (المالك)", "SIGNAL: رمز تحقق", "مقروءة", "2021-01-23 18:19:00",
                "23/01/2021 06:19:00 PM", "SMS", "Inbox"
            )
        )
        val detection = SmsColumnDetector.detect(rows)
        val mapping = detection.mapping

        assertEquals(SheetContentType.UNCERTAIN, classify(rows).type)
        assertEquals(2L, detection.headerRowNumber)
        assertNull(mapping)
        assertTrue(detection.hasHeaderRow)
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
    fun distinguishesMessageFormatSmsMmsFromFolderDirection() {
        val rows = listOf(
            row(
                "Cellebrite", 1,
                "من", "إلى", "المضمون", "الختم الزمني-التاريخ",
                "نوع الرسالة", "المجلد"
            ),
            row(
                "Cellebrite", 2,
                "712345678", "777123456", "رسالة", "2020-05-22 10:57:15",
                "MMS", "Sent"
            )
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(5, detection.mapping?.directionColumn)
    }

    @Test
    fun recognizesSentAndReadDateHeadersAsTimestampCandidates() {
        val rows = listOf(
            row(
                "Cellebrite", 1,
                "من", "إلى", "المضمون", "مقروءة-التاريخ",
                "أرسل-التاريخ", "نوع الرسالة", "المجلد"
            ),
            row(
                "Cellebrite", 2,
                "712345678", "777123456", "رسالة",
                "2020-05-22 10:58:00", "2020-05-22 10:57:15", "SMS", "Inbox"
            )
        )
        val detection = SmsColumnDetector.detect(rows)

        assertEquals(SheetContentType.SMS, classify(rows).type)
        assertEquals(listOf(3), detection.receivedTimestampCandidates)
        assertEquals(listOf(4), detection.sentTimestampCandidates)
        // [مُعدل] عمود المجلد يحدد الاتجاه صراحةً (Inbox)، لذلك لا نطلب رقم المالك
        // للاختيار بين ختم الاستلام والإرسال؛ نتحقق من اختيار وقت الاستلام فعلياً.
        val mapping = detection.mapping
        assertNotNull(mapping)
        assertEquals(6, mapping?.directionColumn)
        assertFalse(detection.requiresOwnerPhoneForTimestampSelection)
        val imported = SmsImportPipeline.mapRow(
            rows[1],
            mapping!!,
            archiveId = 1,
            sourceFileId = 1,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNotNull(imported.message)
        assertEquals(
            SmsImportPipeline.parseTimestamp(
                "2020-05-22 10:58:00",
                timeZone = TimeZone.getTimeZone("UTC")
            ),
            imported.message?.timestampMs
        )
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
