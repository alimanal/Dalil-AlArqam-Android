package com.example

import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.SpreadsheetImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SpreadsheetSourceDetectionTests {
    @Test fun detectsExtensionlessCsvAndTsvByContent() {
        val csv = tempFile("name,phone\nMohammed,712345678\n")
        val tsv = tempFile("name\tphone\nMohammed\t712345678\n")
        try {
            assertEquals(ImportSourceType.CSV, SpreadsheetImporter.detectSourceType("contacts", "application/octet-stream", csv))
            assertEquals(ImportSourceType.CSV, SpreadsheetImporter.detectSourceType("export", "application/octet-stream", tsv))
        } finally {
            csv.delete()
            tsv.delete()
        }
    }

    @Test fun detectsExtensionlessVCardByBeginVcard() {
        val vcf = tempFile("BEGIN:VCARD\nVERSION:3.0\nFN:Mohammed\nTEL:712345678\nEND:VCARD\n")
        try {
            assertEquals(ImportSourceType.VCF, SpreadsheetImporter.detectSourceType("contacts", "application/octet-stream", vcf))
        } finally {
            vcf.delete()
        }
    }

    @Test fun recognizesExtensionlessXlsxOnlyWhenWorkbookEntryExists() {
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
            assertEquals(ImportSourceType.XLSX, SpreadsheetImporter.detectSourceType("book", "application/octet-stream", xlsx))
            assertNull(SpreadsheetImporter.detectSourceType("archive", "application/zip", zip))
            assertNull(SpreadsheetImporter.detectSourceType("archive.zip", "application/zip", xlsx))
        } finally {
            xlsx.delete()
            zip.delete()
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

    private fun tempFile(contents: String): File = File.createTempFile("dalil-detect-", ".tmp").apply {
        writeText(contents)
    }

    private fun tempFile(): File = File.createTempFile("dalil-detect-", ".tmp")
}
