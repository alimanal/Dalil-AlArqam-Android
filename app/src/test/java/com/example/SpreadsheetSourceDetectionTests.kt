package com.example

import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.SpreadsheetImporter
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpreadsheetSourceDetectionTests {
    @Test fun onlyXlsxXlsmAndXlsExtensionsAreEligible() {
        listOf("records.xlsx", "records.XLSM", "records.xls").forEach { name ->
            assertTrue(name, SheetContentClassifier.isSupportedExcelImportFileName(name))
        }
        listOf("records.csv", "records.tsv", "records.vcf", "records.zip", "records", "records.xlsx.tmp").forEach { name ->
            assertTrue("$name must not be accepted", !SheetContentClassifier.isSupportedExcelImportFileName(name))
        }
    }

    @Test fun rejectsCsvTsvVcfAndExtensionlessFilesEvenWhenTheirContentsLookImportable() {
        val csv = tempFile("name,phone\\nMohammed,712345678\\n")
        val tsv = tempFile("name\\tphone\\nMohammed\\t712345678\\n")
        val vcf = tempFile("BEGIN:VCARD\\nVERSION:3.0\\nFN:Mohammed\\nTEL:712345678\\nEND:VCARD\\n")
        val workbook = tempFile()
        try {
            ZipOutputStream(workbook.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("xl/workbook.xml"))
                out.write("<workbook/>".toByteArray())
                out.closeEntry()
            }
            assertNull(SpreadsheetImporter.detectSourceType("contacts.csv", "text/csv", csv))
            assertNull(SpreadsheetImporter.detectSourceType("export.tsv", "text/tab-separated-values", tsv))
            assertNull(SpreadsheetImporter.detectSourceType("mislabelled.xls", "application/vnd.ms-excel", csv))
            assertNull(SpreadsheetImporter.detectSourceType("mislabelled.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", csv))
            assertNull(SpreadsheetImporter.detectSourceType("contacts.vcf", "text/vcard", vcf))
            assertNull(SpreadsheetImporter.detectSourceType("workbook", "application/octet-stream", workbook))
            assertNull(SpreadsheetImporter.detectSourceType("renamed.zip", "application/zip", workbook))
            listOf(ImportSourceType.CSV, ImportSourceType.VCF, ImportSourceType.XLS).forEach { unsupported ->
                try {
                    SpreadsheetImporter.parseFile(csv, unsupported)
                    throw AssertionError("$unsupported must not be parsed by the contacts importer")
                } catch (_: IllegalArgumentException) { }
                try {
                    SpreadsheetImporter.parsePreviewFile(csv, unsupported)
                    throw AssertionError("$unsupported must not be previewed by the contacts importer")
                } catch (_: IllegalArgumentException) { }
            }
        } finally {
            csv.delete(); tsv.delete(); vcf.delete(); workbook.delete()
        }
    }

    @Test fun recognizesXlsxOnlyWhenWorkbookEntryExists() {
        val xlsx = tempFile()
        val zip = tempFile()
        try {
            ZipOutputStream(xlsx.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("xl/workbook.xml"))
                out.write("<workbook/>".toByteArray())
                out.closeEntry()
            }
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("readme.txt"))
                out.write("not an excel workbook".toByteArray())
                out.closeEntry()
            }
            assertEquals(ImportSourceType.XLSX, SpreadsheetImporter.detectSourceType("book.xlsx", "application/octet-stream", xlsx))
            assertNull(SpreadsheetImporter.detectSourceType("archive.zip", "application/zip", zip))
            assertNull(SpreadsheetImporter.detectSourceType("archive.zip", "application/zip", xlsx))
        } finally {
            xlsx.delete()
            zip.delete()
        }
    }

    @Test fun binaryXlsPreviewRejectsFilesLargerThan15MiBBeforeOpeningWorkbook() {
        val file = tempFile()
        try {
            file.outputStream().use { output ->
                output.write(byteArrayOf(
                    0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
                    0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
                ))
            }
            java.io.RandomAccessFile(file, "rw").use { it.setLength(15L * 1024L * 1024L + 1L) }
            try {
                SpreadsheetImporter.parsePreviewFile(file, ImportSourceType.XLS)
                throw AssertionError("Oversized binary XLS preview must be refused")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("15 MiB"))
            }
        } finally {
            file.delete()
        }
    }

    @Test fun detectsMacroEnabledWorkbookAsXlsx() {
        val file = tempFile()
        try {
            ZipOutputStream(file.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("xl/workbook.xml"))
                out.write("<workbook/>".toByteArray())
                out.closeEntry()
            }
            assertEquals(ImportSourceType.XLSX, SpreadsheetImporter.detectSourceType("book.xlsm", null, file))
        } finally {
            file.delete()
        }
    }

    @Test fun classifiesEachSheetIndependentlyInsideOneWorkbook() {
        val file = tempFile()
        val workbookXml = """<?xml version="1.0" encoding="UTF-8"?>
            <workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="Contacts" sheetId="1" r:id="rId1"/>
                <sheet name="SMS" sheetId="2" r:id="rId2"/>
                <sheet name="CallLog" sheetId="3" r:id="rId3"/>
              </sheets>
            </workbook>
        """.trimIndent()
        val relationshipsXml = """<?xml version="1.0" encoding="UTF-8"?>
            <Relationships>
              <Relationship Id="rId1" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Target="worksheets/sheet2.xml"/>
              <Relationship Id="rId3" Target="worksheets/sheet3.xml"/>
            </Relationships>
        """.trimIndent()
        fun worksheet(headers: List<String>, values: List<String>): String {
            fun cell(column: Char, row: Int, value: String): String =
                "<c r=\"$column$row\" t=\"inlineStr\"><is><t>$value</t></is></c>"
            val headerRow = headers.mapIndexed { index, value -> cell('A' + index, 1, value) }.joinToString("")
            val dataRow = values.mapIndexed { index, value -> cell('A' + index, 2, value) }.joinToString("")
            return "<worksheet><sheetData><row r=\"1\">$headerRow</row><row r=\"2\">$dataRow</row></sheetData></worksheet>"
        }
        try {
            ZipOutputStream(file.outputStream()).use { out ->
                fun add(name: String, contents: String) {
                    out.putNextEntry(ZipEntry(name))
                    out.write(contents.toByteArray(Charsets.UTF_8))
                    out.closeEntry()
                }
                add("xl/workbook.xml", workbookXml)
                add("xl/_rels/workbook.xml.rels", relationshipsXml)
                add("xl/worksheets/sheet1.xml", worksheet(
                    listOf("Name", "Phone Number"), listOf("Mohammed", "712345678")
                ))
                add("xl/worksheets/sheet2.xml", worksheet(
                    listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
                    listOf(
                        "712345678", "733456789",
                        "2026-12-20 10:00:00", "2026-12-20 10:00:00", "Hello"
                    )
                ))
                add("xl/worksheets/sheet3.xml", worksheet(
                    listOf("Caller Name", "Phone Number", "Duration", "Call Type"),
                    listOf("Mohammed", "712345678", "00:01:20", "Incoming")
                ))
            }
            assertEquals(
                ImportSourceType.XLSX,
                SpreadsheetImporter.detectSourceType("workbook.xlsx", "application/octet-stream", file)
            )
            val sheets = SpreadsheetImporter.parseFile(file, ImportSourceType.XLSX)
            assertEquals(3, sheets.size)
            assertEquals(SheetContentType.CONTACTS, SheetContentClassifier.classify(sheets[0]).type)
            assertEquals(SheetContentType.SMS, SheetContentClassifier.classify(sheets[1]).type)
            assertEquals(SheetContentType.CALL_LOG, SheetContentClassifier.classify(sheets[2]).type)
        } finally {
            file.delete()
        }
    }

    @Test fun csvPreviewIsRejectedEvenWhenTheFileContainsContactRows() {
        val file = tempFile("Name,Phone Number\\nPerson,712345678\\n")
        try {
            try {
                SpreadsheetImporter.parsePreviewFile(file, ImportSourceType.CSV)
                throw AssertionError("CSV preview must be disabled")
            } catch (_: IllegalArgumentException) { }
        } finally {
            file.delete()
        }
    }

    private fun tempFile(contents: String): File = File.createTempFile("dalil-detect-", ".tmp").apply {
        writeText(contents)
    }

    private fun tempFile(): File = File.createTempFile("dalil-detect-", ".tmp")
}
