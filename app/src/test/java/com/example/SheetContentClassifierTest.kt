package com.example

import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SheetContentClassifierTest {
    @Test
    fun excludesSmsFilenamePrefixAndAnyCaseInsensitiveSmsSubstring() {
        assertTrue(SheetContentClassifier.isSmsFileName("SMS_2026.xlsx"))
        assertTrue(SheetContentClassifier.isSmsFileName("sms_export.csv"))
        assertTrue(SheetContentClassifier.isSmsFileName("phone_SMS_dump.xls"))
        assertFalse(SheetContentClassifier.isSmsFileName("Contacts_2026.xlsx"))
    }

    @Test
    fun briefMessageTitleDoesNotBypassTheTemplateAllowlist() {
        val sheet = table(
            headers = listOf("Name", "Mobile 1"),
            top = listOf(listOf("Brief Message Export"), listOf(""), listOf(""), listOf(""), listOf(""))
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheet).type)
    }

    @Test
    fun excludesPrimarySmsDumpHeaders() {
        val sheet = table(
            headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
        )
        assertEquals(SheetContentType.SMS, SheetContentClassifier.classify(sheet).type)
    }

    @Test
    fun edgeMarkersDoNotBypassTheTemplateAllowlist() {
        val edge = listOf(
            "Index", "MsgId", "ScNo", "Calling Number", "Called Number",
            "Submit Time", "Message Data"
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(table(
            headers = listOf("Full Name", "Mobile 1"), top = listOf(edge)
        )).type)
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(table(
            headers = listOf("Full Name", "Mobile 1"), bottom = listOf(edge)
        )).type)
    }

    @Test
    fun isolatedEdgeMarkersDoNotQualifyAsSmsTemplates() {
        val markers = listOf(
            "Index", "MsgId", "ScNo", "Calling Number", "Called Number",
            "Submit Time", "Message Data"
        )
        markers.forEach { marker ->
            assertEquals(
                "Expected top-edge marker $marker to reject the sheet",
                SheetContentType.CONTACTS,
                SheetContentClassifier.classify(
                    table(headers = listOf("Full Name", "Mobile 1"), top = listOf(listOf(marker)))
                ).type
            )
            assertEquals(
                "Expected bottom-edge marker $marker to reject the sheet",
                SheetContentType.CONTACTS,
                SheetContentClassifier.classify(
                    table(headers = listOf("Full Name", "Mobile 1"), bottom = listOf(listOf(marker)))
                ).type
            )
        }
    }

    @Test
    fun excludesFirstRealWorldCdrHeaderSet() {
        val sheet = table(headers = listOf(
            "Date", "Caller", "Called No.", "Duration(sec/Kb)", "Destination",
            "Cell ID", "Cell Name", "IMEI", "Call Type"
        ))
        assertEquals(SheetContentType.CALL_LOG, SheetContentClassifier.classify(sheet).type)
    }

    @Test
    fun excludesSecondRealWorldCdrHeaderSet() {
        val sheet = table(headers = listOf(
            "Service Type", "Call Type", "Calling No.", "Called No.", "Cell ID",
            "Cell Name", "Usage Start Time"
        ))
        assertEquals(SheetContentType.CALL_LOG, SheetContentClassifier.classify(sheet).type)
    }

    @Test
    fun messageDataAndMsgIdWithoutTheFullTemplateRemainContactLike() {
        val sheet = table(
            headers = listOf("Full Name", "Mobile 1", "MsgId", "Message Data"),
            nameColumn = 0,
            phoneColumns = listOf(1)
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheet).type)
    }

    @Test
    fun contactPrefixedFileAndStandardFullNameMobileHeadersAreAcceptedImmediately() {
        val sheet = table(
            headers = listOf(
                "SNo", "Full Name", "Email", "Address",
                "Mobile 1", "Mobile 2", "Mobile 3", "Mobile 4"
            ),
            nameColumn = 1,
            phoneColumns = listOf(4, 5, 6, 7)
        )
        assertEquals(
            SheetContentType.CONTACTS,
            SheetContentClassifier.classify(sheet, "Contact.xlsx").type
        )
        assertEquals(
            SheetContentType.CONTACTS,
            SheetContentClassifier.classify(sheet, "Contacts_2026.xlsx").type
        )
    }

    @Test
    fun photoAndLocationHeadersDoNotMatchShortSmsAliases() {
        val sheet = table(
            headers = listOf("Full Name", "Mobile 1", "Photo", "Location"),
            nameColumn = 0,
            phoneColumns = listOf(1)
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheet).type)
    }

    @Test
    fun dateAddedAndLongNotesDoNotCauseSmsOrCallLogRejection() {
        val sheet = table(
            headers = listOf("Full Name", "Mobile 1", "Date Added", "Notes"),
            rows = listOf(listOf("محمد علي", "712345678", "2026-12-20", "ملاحظة مطولة عن جهة الاتصال")),
            nameColumn = 0,
            phoneColumns = listOf(1)
        )
        assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheet).type)
    }

    private fun table(
        headers: List<String>,
        rows: List<List<String>> = listOf(listOf("Sample Contact", "712345678")),
        nameColumn: Int? = null,
        phoneColumns: List<Int> = emptyList(),
        top: List<List<String>> = emptyList(),
        bottom: List<List<String>> = emptyList()
    ) = ParsedSheetTable(
        name = "Sheet1",
        headers = headers,
        rows = rows,
        hasHeaderRow = true,
        detectedNameColumn = nameColumn,
        detectedPhoneColumns = phoneColumns,
        sourceTopRows = top,
        sourceBottomRows = bottom
    )
}
