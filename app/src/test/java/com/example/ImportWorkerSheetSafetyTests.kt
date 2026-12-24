package com.example

import com.example.domain.importer.ImportWorker
import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.ResilientFileBatchProcessor
import com.example.domain.importer.SpreadsheetImporter
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.SheetColumnMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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
        headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
        rows = listOf(listOf(
            "712345678", "733456789",
            "2026-12-20 10:00:00", "2026-12-20 10:00:00", "Hi"
        )),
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

    @Test
    fun folderBatchContinuesAfterCorruptedExcelAndReportsItsNameAndReason() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("resilient-import-batch").toFile()
        val good = File(directory, "good.xlsx")
        val damaged = File(directory, "damaged.xlsx")
        val imported = mutableListOf<String>()
        try {
            ZipOutputStream(good.outputStream()).use { zip ->
                fun add(name: String, xml: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(xml.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                add(
                    "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Contacts" sheetId="1" r:id="rId1"/></sheets></workbook>"""
                )
                add(
                    "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
                )
                add(
                    "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Name</t></is></c><c r="B1" t="inlineStr"><is><t>Phone Number</t></is></c></row><row r="2"><c r="A2" t="inlineStr"><is><t>Ahmed</t></is></c><c r="B2" t="inlineStr"><is><t>967716150618</t></is></c></row></sheetData></worksheet>"""
                )
            }
            damaged.writeText("not a ZIP/XLSX workbook")
            val summary = ResilientFileBatchProcessor.process(
                sources = listOf(damaged, good),
                fileName = { it.name },
                parse = { file ->
                    SpreadsheetImporter.parseFile(file, ImportSourceType.XLSX)
                        .also { require(it.isNotEmpty()) { "Workbook contains no readable sheets" } }
                },
                consume = { file, sheets ->
                    assertTrue(sheets.isNotEmpty())
                    imported += file.name
                    true
                }
            )

            assertEquals(listOf("good.xlsx"), imported)
            assertEquals(1, summary.importedCount)
            assertEquals(1, summary.skippedFiles.size)
            assertEquals("damaged.xlsx", summary.skippedFiles.single().fileName)
            assertTrue(summary.skippedFiles.single().reason.isNotBlank())
        } finally {
            directory.deleteRecursively()
        }
    }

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
