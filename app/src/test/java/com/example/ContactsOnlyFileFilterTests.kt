package com.example

import com.example.domain.importer.ContactsOnlyFileFilter
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsOnlyFileFilterTests {
    private val contacts = listOf(ParsedSheetTable(
        name = "Sheet1",
        headers = listOf("الاسم", "رقم الهاتف"),
        rows = listOf(listOf("محمد صالح", "712345678")),
        hasHeaderRow = true,
        detectedNameColumn = 0,
        detectedPhoneColumns = listOf(1),
        firstDataRowNumber = 2
    ))

    @Test fun excludesSmsNamedFilesWhenContentIsActuallyMessages() {
        assertTrue(ContactsOnlyFileFilter.isSmsLikeFile("SMS_١٨-يونيو-٢٠٢٢-٠٥_٤٨.xlsx"))
        val messages = contacts.first().copy(
            headers = listOf("المرسل", "المستلم", "نص الرسالة", "التاريخ"),
            rows = listOf(listOf("712345678", "733456789", "مرحبا", "2026-12-20")),
            detectedNameColumn = null,
            detectedPhoneColumns = emptyList()
        )
        assertFalse(ContactsOnlyFileFilter.isContactsOnlyCandidate("SMS_١٨-يونيو-٢٠٢٢-٠٥_٤٨.xlsx", listOf(messages)))
    }

    @Test fun contactAndArabicContactsNamedExcelFilesAreSkippedByFilename() {
        listOf(
            "ContactList.xlsx",
            "monthly_CONTACTS_export.XLSM",
            "backup-contact-2026.XLS",
            "جهات الاتصال.xlsx",
            "تفريغ_جهات_الاتصال_2026.xlsm"
        ).forEach { fileName ->
            assertTrue(fileName, SheetContentClassifier.isContactSpreadsheetFileName(fileName))
            assertFalse(fileName, ContactsOnlyFileFilter.isContactsOnlyCandidate(fileName, contacts))
        }
    }

    @Test fun contactAndArabicContactsNamedExcelFilesAreSkippedByFilename() {
        listOf(
            "ContactList.xlsx",
            "monthly_CONTACTS_export.XLSM",
            "backup-contact-2026.XLS",
            "جهات الاتصال.xlsx",
            "تفريغ_جهات_الاتصال_2026.xlsm"
        ).forEach { fileName ->
            assertTrue(fileName, SheetContentClassifier.isContactSpreadsheetFileName(fileName))
            assertFalse(fileName, ContactsOnlyFileFilter.isContactsOnlyCandidate(fileName, contacts))
        }
    }

    @Test fun acceptsRandomlyNamedContactFileWithNameAndPhoneColumns() {
        assertTrue(ContactsOnlyFileFilter.isContactsOnlyCandidate("export_001.xlsx", contacts))
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(contacts.first()).type)
    }

    @Test fun smsFilenameAlwaysExcludesEvenWhenWorksheetLooksLikeContacts() {
        assertTrue(ContactsOnlyFileFilter.isSmsLikeFile("SMS_export.xlsx"))
        assertFalse(ContactsOnlyFileFilter.isContactsOnlyCandidate("SMS_export.xlsx", contacts))
        assertFalse(ContactsOnlyFileFilter.isContactsOnlyCandidate("phone_sms_backup.xlsx", contacts))
    }

    @Test fun callHistoryAndMessageExportNamesAreExcludedBeforePreviewSelection() {
        val excludedNames = listOf(
            "Call History_2022.xlsx",
            "Call_History.csv",
            "CallHistory.xls",
            "Call Histo_2022.xlsx",
            "Message_Export.xlsx",
            "Messages.csv",
            "تفريغ رسائل.xlsx",
            "رسائل_2022.csv"
        )

        excludedNames.forEach { fileName ->
            assertTrue(
                "Expected $fileName to be immediately excluded",
                SheetContentClassifier.isExcludedContactImportFileName(fileName)
            )
            assertTrue(
                "Expected $fileName to be hidden by the import filename filter",
                ContactsOnlyFileFilter.isSmsLikeFile(fileName)
            )
            assertFalse(
                "Expected $fileName not to be offered as a contacts preview candidate",
                ContactsOnlyFileFilter.isContactsOnlyCandidate(fileName, contacts)
            )
        }
    }

    @Test fun callHistoryAndMessageFilenameMatchingIsCaseInsensitiveAndSeparatorIndependent() {
        val names = listOf(
            "CALL HISTORY.xlsx",
            "call_history.csv",
            "callhistory.xls",
            "cAlL hIsTo_2022.xlsx",
            "MESSAGE_export.xlsx",
            "mEsSaGeS.csv"
        )
        names.forEach { fileName ->
            assertTrue(fileName, SheetContentClassifier.isExcludedContactImportFileName(fileName))
        }
    }

    @Test fun excludesMessageBodyColumnsWhenMessageStructureIsPresent() {
        val messages = contacts.first().copy(
            headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
            rows = listOf(listOf(
                "712345678", "733456789",
                "2026-12-20 10:00:00", "2026-12-20 10:00:00", "A short text"
            )),
            detectedNameColumn = null,
            detectedPhoneColumns = emptyList()
        )
        assertFalse(ContactsOnlyFileFilter.isContactsOnlyCandidate("export.xlsx", listOf(messages)))
        assertEquals(SheetContentType.SMS, SheetContentClassifier.classify(messages).type)
    }

    @Test fun separatesContactsSmsAndCallLogSheetsIndependently() {
        val sms = contacts.first().copy(
            name = "SMS",
            headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
            rows = listOf(listOf(
                "712345678", "733456789",
                "2026-12-20 10:00:00", "2026-12-20 10:00:00", "hello"
            )),
            detectedNameColumn = null,
            detectedPhoneColumns = emptyList()
        )
        val calls = contacts.first().copy(
            name = "CallLog",
            headers = listOf("Caller Name", "Phone Number", "Duration", "Call Type"),
            rows = listOf(listOf("محمد", "712345678", "00:02:10", "Incoming"))
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(contacts.first()).type)
        assertEquals(SheetContentType.SMS, SheetContentClassifier.classify(sms).type)
        assertEquals(SheetContentType.CALL_LOG, SheetContentClassifier.classify(calls).type)
    }

    @Test fun ordinaryPresentColumnDoesNotTurnContactsIntoSms() {
        val sheet = contacts.first().copy(
            headers = listOf("Name", "Phone Number", "Present", "Added Date"),
            rows = listOf(listOf("Mohammed", "712345678", "yes", "2026-12-19"))
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheet).type)
    }

    @Test fun longNotesAndAddedDateDoNotRejectContacts() {
        val sheet = contacts.first().copy(
            headers = listOf("الاسم", "رقم الهاتف", "ملاحظات", "تاريخ الإضافة"),
            rows = listOf(
                listOf("محمد", "712345678", "ملاحظة مطولة عن جهة الاتصال وتفاصيلها", "2026-12-19"),
                listOf("أحمد", "733456789", "وصف طويل آخر مع تفاصيل إضافية لا تمثل رسالة", "2026-12-18")
            )
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheet).type)
    }
}
