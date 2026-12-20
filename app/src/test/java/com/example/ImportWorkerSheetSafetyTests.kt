package com.example

import com.example.domain.importer.ImportWorker
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.SheetColumnMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportWorkerSheetSafetyTests {
    private val contacts = ParsedSheetTable(
        name = "1 • export.xlsx • Contacts",
        headers = listOf("Name", "Phone Number"),
        rows = listOf(listOf("Mohammed", "712345678")),
        hasHeaderRow = true,
        detectedNameColumn = 0,
        detectedPhoneColumns = listOf(1)
    )
    private val sms = contacts.copy(
        name = "1 • export.xlsx • SMS",
        headers = listOf("Sender", "Receiver", "Message", "Date"),
        rows = listOf(listOf("712345678", "733456789", "Hi", "2026-12-20")),
        detectedNameColumn = null,
        detectedPhoneColumns = emptyList()
    )
    private val calls = contacts.copy(
        name = "1 • export.xlsx • CallLog",
        headers = listOf("Caller Name", "Phone Number", "Duration", "Call Type"),
        rows = listOf(listOf("Mohammed", "712345678", "00:01:20", "Incoming"))
    )
    private val uncertain = contacts.copy(
        name = "1 • export.xlsx • Other",
        headers = listOf("عنوان", "قيمة"),
        rows = listOf(listOf("غير معروف", "بيانات")),
        detectedNameColumn = null,
        detectedPhoneColumns = emptyList()
    )

    @Test fun workerAlwaysRejectsSmsAndCallLogSheets() {
        val sheets = listOf(contacts, sms, calls, uncertain)
        val mappings = sheets.map { sheet ->
            SheetColumnMapping(
                sheetOrTableName = sheet.name,
                include = sheet != uncertain,
                hasHeaderRow = sheet.hasHeaderRow,
                nameColumnIndex = sheet.detectedNameColumn,
                phoneColumnIndices = sheet.detectedPhoneColumns
            )
        }
        val safe = ImportWorker.filterSafeSheetMappings(
            sheets = sheets,
            mappings = mappings,
            mappingsProvided = true
        )
        assertEquals(listOf(contacts.name), safe.map { it.sheetOrTableName })
    }

    @Test fun workerAcceptsUncertainOnlyAfterExplicitConfirmation() {
        val sheets = listOf(contacts, uncertain)
        val unconfirmed = listOf(
            SheetColumnMapping(contacts.name, true, true, 0, listOf(1)),
            SheetColumnMapping(uncertain.name, false, true, null, emptyList())
        )
        val confirmed = unconfirmed.map { it.copy(include = true) }
        assertEquals(
            listOf(contacts.name),
            ImportWorker.filterSafeSheetMappings(sheets, unconfirmed, mappingsProvided = true)
                .map { it.sheetOrTableName }
        )
        assertEquals(
            listOf(contacts.name, uncertain.name),
            ImportWorker.filterSafeSheetMappings(sheets, confirmed, mappingsProvided = true)
                .map { it.sheetOrTableName }
        )
    }

    @Test fun fingerprintMismatchIsRejectedAndLegacyBlankFingerprintRemainsCompatible() {
        assertTrue(ImportWorker.stagedFileMatchesFingerprint("abc123", "ABC123"))
        assertFalse(ImportWorker.stagedFileMatchesFingerprint("abc123", "changed"))
        assertTrue(ImportWorker.stagedFileMatchesFingerprint("", "any-content"))
    }
}
