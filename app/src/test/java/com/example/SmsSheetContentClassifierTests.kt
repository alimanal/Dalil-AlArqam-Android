package com.example

import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsSheetContentClassifierTests {
    @Test fun acceptsBriefMessageExportSheet() {
        val result = SheetContentClassifier.classifySmsSheet(listOf(
            listOf("Brief Message Export"),
            listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
            listOf("771234567", "712345678", "2022-01-01", "2022-01-01", "hello")
        ), "mixed.xlsx")
        assertEquals(SheetContentType.SMS, result.type)
    }

    @Test fun acceptsMessageDataTemplateWithScNoAsSmsMetadata() {
        val result = SheetContentClassifier.classifySmsSheet(listOf(
            listOf("Index", "MsgId", "ScNo", "Calling Number", "Called Number", "Submit Time", "Message Data"),
            listOf("1", "id-1", "967700000001", "771234567", "712345678", "2022-01-01", "hello")
        ), "export.xls")
        assertEquals(SheetContentType.SMS, result.type)
    }

    @Test fun aValidTemplateIsAcceptedEvenWhenBothNamesLookUnrelated() {
        val result = SheetContentClassifier.classifySmsSheet(
            rows = listOf(
                listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
                listOf("771234567", "712345678", "2022-01-01 10:00:00", "2022-01-01 10:00:00", "رسالة")
            ),
            fileName = "Contacts.xlsx",
            sheetName = "PhoneBook"
        )
        assertEquals(SheetContentType.SMS, result.type)
    }

    @Test fun genericSenderReceiverHeadersAreRejectedEvenWhenFilenameLooksLikeSms() {
        val result = SheetContentClassifier.classifySmsSheet(listOf(
            listOf("Sender", "Receiver", "Message Body", "Date"),
            listOf("771234567", "712345678", "رسالة نصية مؤكدة", "2022-01-01")
        ), "contacts.xlsx")
        assertEquals(SheetContentType.UNCERTAIN, result.type)
    }

    @Test fun smsNamesNeverAcceptUnknownWorksheetStructures() {
        val explicitNames = listOf(
            "SMS.xlsx", "Message.xlsx", "Messages.xlsx",
            "رسائل.xlsx", "الرسائل.xlsx", "نصية.xlsx", "رسائل فورية.xlsx", "دردشة.xlsx"
        )
        explicitNames.forEach { name ->
            val result = SheetContentClassifier.classifySmsSheet(
                rows = listOf(
                    listOf(""),
                    listOf("عنوان غير معروف", "عمود إضافي"),
                    listOf("712345678", "رسالة تجريبية")
                ),
                fileName = name,
                sheetName = "Export"
            )
            assertEquals("$name cannot accept an unknown schema", SheetContentType.UNCERTAIN, result.type)
        }
        val sheetNameResult = SheetContentClassifier.classifySmsSheet(
            rows = listOf(listOf("غير معروف"), listOf("رسالة")),
            fileName = "export.xlsx",
            sheetName = "رسائل فورية"
        )
        assertEquals(SheetContentType.UNCERTAIN, sheetNameResult.type)
    }

    @Test fun explicitContactsOrCallLogNamesOverrideSmsNames() {
        val contacts = SheetContentClassifier.classifySmsSheet(
            rows = listOf(
                listOf("Full Name", "Mobile 1", "Mobile 2"),
                listOf("Ahmed", "771234567", "712345678")
            ),
            fileName = "Messages.xlsx",
            sheetName = "Contacts"
        )
        assertEquals(SheetContentType.CONTACTS, contacts.type)

        val calls = SheetContentClassifier.classifySmsSheet(
            rows = listOf(
                listOf("Date", "Calling No", "Called No", "Duration Sec KB", "Cell ID", "IMEI"),
                listOf("2022-01-01", "771234567", "712345678", "10", "123", "123456")
            ),
            fileName = "Messages.xlsx",
            sheetName = "Call History"
        )
        assertEquals(SheetContentType.CALL_LOG, calls.type)
    }

    @Test fun rejectsContactsSheet() {
        val result = SheetContentClassifier.classifySmsSheet(listOf(
            listOf("SNo", "Full Name", "Mobile 1", "Mobile 2"),
            listOf("1", "Ahmed", "771234567", "712345678")
        ), "mixed.xlsx")
        assertEquals(SheetContentType.CONTACTS, result.type)
    }

    @Test fun rejectsCallLogAndNetworkSheets() {
        val result = SheetContentClassifier.classifySmsSheet(listOf(
            listOf("Date", "Calling No", "Called No", "Duration Sec KB", "Cell ID", "IMEI"),
            listOf("2022-01-01", "771234567", "712345678", "10", "123", "123456")
        ), "Call History.xlsx")
        assertEquals(SheetContentType.CALL_LOG, result.type)
    }
    @Test fun excludesContactsAndCallHistoryFileNamesButKeepsSmsFiles() {
        assertTrue(SheetContentClassifier.isExcludedSmsArchiveFileName("Contacts_2020.xlsx"))
        assertTrue(SheetContentClassifier.isExcludedSmsArchiveFileName("Call_History_2020.xls"))
        assertTrue(SheetContentClassifier.isExcludedSmsArchiveFileName("network_CDR_export.csv"))
        assertTrue(SheetContentClassifier.isExcludedSmsArchiveFileName("export.zip"))
        assertEquals(false, SheetContentClassifier.isExcludedSmsArchiveFileName("SMS_771234567.xlsx"))
    }

}
