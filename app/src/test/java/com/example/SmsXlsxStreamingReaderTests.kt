package com.example

import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsStreamingReaderFactory
import com.example.domain.sms.SmsSharedStringsDiskStore
import com.example.domain.sms.SmsSharedStringsDiskSpaceGuard
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsXlsxStreamingReader
import com.example.domain.sms.SmsWorkbookSheet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsXlsxStreamingReaderTests {
    @Test
    fun sharedStringDiskSpillStopsAtCumulativeByteLimitAndCleansFiles() {
        val directory = java.nio.file.Files.createTempDirectory("sms-shared-spill-limit").toFile()
        val store = SmsSharedStringsDiskStore(directory, maxDiskBytes = 23L)
        try {
            // 4-byte length prefix + 3 UTF-8 bytes + one 8-byte index entry.
            store.append("abc")
            assertEquals("abc", store.get(0L))
            var rejected = false
            try {
                store.append("12345") // Data record plus another 8-byte index entry exceeds 23 bytes.
            } catch (_: IOException) {
                rejected = true
            }
            assertTrue("Disk spill must reject writes beyond the cumulative limit.", rejected)
            assertEquals("The first bounded entry must remain readable.", "abc", store.get(0L))
            assertEquals("A rejected append must not publish a second index entry.", null, store.get(1L))
            val indexFiles = directory.listFiles().orEmpty().filter { it.name.startsWith("sms-shared-strings-index-") }
            val dataFiles = directory.listFiles().orEmpty().filter { it.name.startsWith("sms-shared-strings-data-") }
            assertEquals(1, indexFiles.size)
            assertEquals(1, dataFiles.size)
            assertTrue(indexFiles.single().length() <= 8L)
            assertTrue(dataFiles.single().length() <= 7L)
        } finally {
            store.close()
        }
        assertFalse(
            "Closing the spill store must remove both temporary files.",
            directory.listFiles().orEmpty().any {
                it.name.startsWith("sms-shared-strings-index-") ||
                    it.name.startsWith("sms-shared-strings-data-")
            }
        )
        directory.deleteRecursively()
    }

    @Test
    fun sharedStringDiskStoreChecksAllocatableCapacityAtBoundedIntervals() {
        val directory = java.nio.file.Files.createTempDirectory("sms-shared-space-guard").toFile()
        val checkedReservations = ArrayList<Long>()
        val guard = SmsSharedStringsDiskSpaceGuard { checkedDirectory, requiredBytes ->
            assertEquals(directory.canonicalFile, checkedDirectory.canonicalFile)
            checkedReservations += requiredBytes
        }
        val store = SmsSharedStringsDiskStore(
            cacheDirectory = directory,
            maxDiskBytes = 1_024L * 1_024L,
            diskSpaceGuard = guard
        )
        try {
            repeat(100) { index -> store.append("row-$index") }
            assertEquals(
                "The free-space guard must check once at the start, not once per shared string.",
                listOf(144L * 1024L * 1024L),
                checkedReservations
            )
            assertEquals(100, (0L until 100L).count { store.get(it) != null })
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullReaderDoesNotExpandDocumentTypeEntitiesInWorksheetXml() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-no-docdecl").toFile()
        val file = File(directory, "doctype-entity.xlsx")
        try {
            val worksheet = """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE worksheet [<!ENTITY injected "Sends">]>
                <worksheet><sheetData>
                  <row r="1"><c r="A1" t="inlineStr"><is><t>&injected;</t></is></c></row>
                </sheetData></worksheet>""".trimIndent()
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/worksheets/sheet1.xml", worksheet)
            }

            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                var expandedEntityValueObserved = false
                try {
                    reader.forEachRow(reader.sheets().single()) { row ->
                        expandedEntityValueObserved = row.cells.singleOrNull() == "Sends"
                        false
                    }
                } catch (_: Exception) {
                    // Rejecting a DTD-bearing worksheet outright is also a safe outcome.
                }
                assertFalse(
                    "Untrusted worksheet DTD entities must not be expanded into semantic header values.",
                    expandedEntityValueObserved
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsRowsWhoseCombinedCellTextExceedsTheBoundEvenWhenEachCellIsValid() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-row-budget").toFile()
        val file = File(directory, "oversized-row.xlsx")
        try {
            val cellText = "x".repeat(900_000)
            val row = buildString {
                repeat(10) { column ->
                    val letter = ('A'.code + column).toChar()
                    append("""<c r="$letter" t="inlineStr"><is><t>""")
                    append(cellText)
                    append("</t></is></c>")
                }
            }
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData><row r="1">$row</row></sheetData></worksheet>""")
            }

            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                var rejected = false
                try {
                    reader.forEachRow(reader.sheets().single()) { true }
                } catch (error: IOException) {
                    rejected = error.message.orEmpty().contains("إجمالي نص صف")
                }
                assertTrue(
                    "Ten individually valid cells must not bypass the aggregate 8 MiB row limit.",
                    rejected
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullReaderAndTemplatePeekScanTwoHundredRowsWhileInteractivePreviewRemainsAtSixtyFive() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-header-scan").toFile()
        val file = File(directory, "messages.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                val rows = StringBuilder()
                rows.append("""<row r="1"><c r="A1" t="inlineStr"><is><t>Export report</t></is></c><c r="B1" t="inlineStr"><is><t>Generated by workbook</t></is></c></row>""")
                for (row in 2..199) {
                    rows.append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>Report metadata $row</t></is></c></row>""")
                }
                rows.append("""<row r="200"><c r="A200" t="inlineStr"><is><t>Sends</t></is></c><c r="B200" t="inlineStr"><is><t>Receives</t></is></c><c r="C200" t="inlineStr"><is><t>DateSend</t></is></c><c r="D200" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E200" t="inlineStr"><is><t>Messages</t></is></c></row>""")
                rows.append("""<row r="201"><c r="A201" t="inlineStr"><is><t>771234567</t></is></c><c r="B201" t="inlineStr"><is><t>712345678</t></is></c><c r="C201" t="inlineStr"><is><t>2022-04-03 10:00</t></is></c><c r="D201" t="inlineStr"><is><t>2022-04-03 10:01</t></is></c><c r="E201" t="inlineStr"><is><t>مرحبا</t></is></c></row>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$rows</sheetData></worksheet>""")
            }
            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                val sample = reader.readSampleRows(reader.sheets().single(), 40)
                val detection = SmsColumnDetector.detect(sample)
                assertEquals(200L, detection.headerRowNumber)
                assertTrue(sample.any { it.rowNumber == 201L })
            } finally {
                reader.close()
            }

            val seekablePeek = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
            assertEquals(
                "The seekable strict precheck must accept the approved template header at physical row 200.",
                SmsTemplatePeekResult.MATCH,
                seekablePeek.result
            )
            assertEquals(200L, SmsColumnDetector.detect(seekablePeek.sampleRows).headerRowNumber)
            assertTrue(seekablePeek.sampleRows.last().rowNumber <= 205L)

            val previewReader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            try {
                val previewSample = previewReader.readSampleRows(previewReader.sheets().single(), 40)
                assertEquals(
                    "The local fallback preview must share the strict 200-row header window.",
                    200L,
                    SmsColumnDetector.detect(previewSample).headerRowNumber
                )
                assertEquals(
                    "This fixture contains one data row after the header, so the preview holds two actual rows.",
                    2,
                    previewSample.size
                )
                assertEquals(200L, previewSample.first().rowNumber)
                assertEquals(201L, previewSample.last().rowNumber)
            } finally {
                previewReader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun stagedCsvIsInspectedLocallyWhileSafStreamPrecheckNeverReadsCsvContent() {
        val directory = java.nio.file.Files.createTempDirectory("sms-delimited-rejected").toFile()
        val file = File(directory, "messages.csv")
        try {
            file.writeText("Sends,Receives,DateSend,DateReceive,Messages\n771234567,712345678,2022-04-03,2022-04-03,مرحبا", Charsets.UTF_8)
            assertFalse(SmsStreamingReaderFactory.isSupportedExtension(file.name))
            assertFalse(SmsStreamingReaderFactory.isSupportedExtension("Contacts.xlsx"))
            val localCsv = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
            assertEquals(
                "A strict approved CSV template is accepted after local staging.",
                SmsTemplatePeekResult.MATCH,
                localCsv.result
            )
            assertNotNull(SmsColumnDetector.detect(localCsv.sampleRows).mapping)
            assertEquals(
                "A contact-named workbook stays excluded even when staged bytes contain an SMS-like CSV.",
                SmsTemplatePeekResult.NO_MATCH,
                SmsTemplatePeek.inspectWithSnapshot("جهات الاتصال.xlsx", file).result
            )
            val bytes = "Sends,Receives,DateSend,DateReceive,Messages".toByteArray(Charsets.UTF_8)
            val input = java.io.ByteArrayInputStream(bytes)
            assertEquals(SmsTemplatePeekResult.NO_MATCH, SmsTemplatePeek.inspect(file.name, input))
            assertEquals("Rejected formats must not be read by the precheck.", bytes.size, input.available())
            try {
                SmsStreamingReaderFactory.open(file, directory)
                throw AssertionError("CSV must not open in the SMS streaming reader")
            } catch (_: IllegalArgumentException) { }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun laboratoryTemplatePreviewUsesOnlyFiveDataRowsAndFixedTrailingDirectionColumn() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-lab-preview-five-rows").toFile()
        val file = File(directory, "laboratory.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                val rows = buildString {
                    append("""<row r="1"><c r="A1" t="inlineStr"><is><t>Received Time</t></is></c><c r="B1" t="inlineStr"><is><t>Receiver Number</t></is></c><c r="C1" t="inlineStr"><is><t>Sender Number</t></is></c><c r="D1" t="inlineStr"><is><t>Status</t></is></c><c r="E1" t="inlineStr"><is><t>Sent Time</t></is></c><c r="F1" t="inlineStr"><is><t>Message</t></is></c><c r="G1" t="inlineStr"><is><t></t></is></c></row>""")
                    for (row in 2..21) {
                        val role = if (row in 2..11) "pending" else "receiver"
                        append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>10:00:00</t></is></c><c r="B$row" t="inlineStr"><is><t>771234567</t></is></c><c r="C$row" t="inlineStr"><is><t>712345678</t></is></c><c r="D$row" t="inlineStr"><is><t>pending</t></is></c><c r="E$row" t="inlineStr"><is><t>2022-04-03 10:00</t></is></c><c r="F$row" t="inlineStr"><is><t>Hello $row</t></is></c><c r="G$row" t="inlineStr"><is><t>$role</t></is></c></row>""")
                    }
                }
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>$rows</sheetData></worksheet>""")
            }

            assertEquals(SmsTemplatePeekResult.MATCH, SmsTemplatePeek.inspect(file.name, file))
            SmsStreamingReaderFactory.open(file, directory, previewMode = true).use { reader ->
                val sample = reader.readSampleRows(reader.sheets().single(), 60)
                assertEquals(6, sample.size)
                assertEquals(1L, SmsColumnDetector.detect(sample).headerRowNumber)
                assertEquals(6, SmsColumnDetector.detect(sample).mapping?.directionColumn)
                assertEquals(6L, sample.last().rowNumber)
            }
        } finally {
            directory.deleteRecursively()
        }
    }
    @Test
    fun fullSampleContinuesPastIncompleteSemanticHeaderUntilApprovedTemplateIsFound() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-near-header").toFile()
        val file = File(directory, "messages.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                val rows = buildString {
                    append("""<row r="1"><c r="A1" t="inlineStr"><is><t>من</t></is></c><c r="B1" t="inlineStr"><is><t>إلى</t></is></c><c r="C1" t="inlineStr"><is><t>المضمون</t></is></c><c r="D1" t="inlineStr"><is><t>الختم الزمني: التاريخ</t></is></c></row>""")
                    for (row in 2..7) {
                        append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>Report metadata $row</t></is></c></row>""")
                    }
                    append("""<row r="8"><c r="A8" t="inlineStr"><is><t>Sends</t></is></c><c r="B8" t="inlineStr"><is><t>Receives</t></is></c><c r="C8" t="inlineStr"><is><t>DateSend</t></is></c><c r="D8" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E8" t="inlineStr"><is><t>Messages</t></is></c></row>""")
                    append("""<row r="9"><c r="A9" t="inlineStr"><is><t>771234567</t></is></c><c r="B9" t="inlineStr"><is><t>712345678</t></is></c><c r="C9" t="inlineStr"><is><t>2022-04-03 10:00</t></is></c><c r="D9" t="inlineStr"><is><t>2022-04-03 10:01</t></is></c><c r="E9" t="inlineStr"><is><t>مرحبا</t></is></c></row>""")
                }
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>$rows</sheetData></worksheet>""")
            }

            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                val sample = reader.readSampleRows(reader.sheets().single(), 5)
                assertEquals(8L, SmsColumnDetector.detect(sample).headerRowNumber)
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun previewResolvesRequestedSharedStringsBeyondFirstThousandWithoutSqliteSpool() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-preview-shared").toFile()
        val file = File(directory, "Messages.xlsx")
        try {
            val sharedValues = buildList {
                repeat(1_000) { add("unused shared value $it") }
                addAll(listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages",
                    "712345678", "771234567", "2022-01-01", "2022-01-01", "Hello from SMS"))
            }
            val sharedXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
                sharedValues.forEach { value ->
                    append("<si><t>")
                    append(value)
                    append("</t></si>")
                }
                append("</sst>")
            }
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/sharedStrings.xml", sharedXml)
                val dataRows = (2..40).joinToString("") { rowNumber ->
                    """<row r="$rowNumber"><c r="A$rowNumber" t="s"><v>1005</v></c><c r="B$rowNumber" t="s"><v>1006</v></c><c r="C$rowNumber" t="s"><v>1007</v></c><c r="D$rowNumber" t="s"><v>1008</v></c><c r="E$rowNumber" t="s"><v>1009</v></c></row>"""
                }
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>1000</v></c><c r="B1" t="s"><v>1001</v></c><c r="C1" t="s"><v>1002</v></c><c r="D1" t="s"><v>1003</v></c><c r="E1" t="s"><v>1004</v></c></row>$dataRows</sheetData></worksheet>""")
            }
            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            try {
                val sample = reader.readSampleRows(reader.sheets().single(), 10)
                assertEquals(6, sample.size)
                assertEquals(listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"), sample[0].cells)
                assertEquals(listOf("712345678", "771234567", "2022-01-01", "2022-01-01", "Hello from SMS"), sample[1].cells)
                val resolvedStrings = reader.javaClass.getDeclaredField("previewSharedStrings")
                    .apply { isAccessible = true }
                    .get(reader) as Map<*, *>
                assertEquals((1_000..1_009).toSet(), resolvedStrings.keys)
                assertTrue(directory.listFiles()?.none { it.name.startsWith("sms-shared-strings-") } == true)
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun previewAndStrictPeekFinishThreeFiftyThousandStringWorkbooksWithoutSpillOrTailReads() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-preview-50k-shared").toFile()
        try {
            val sharedXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><sst>""")
                repeat(50_000) { index ->
                    val value = when (index) {
                        1000 -> "Sends"
                        1001 -> "Receives"
                        1002 -> "DateSend"
                        1003 -> "DateReceive"
                        1004 -> "Messages"
                        1005 -> "712345678"
                        1006 -> "771234567"
                        1007 -> "2022-01-01"
                        1008 -> "2022-01-01"
                        1009 -> "Hello from SMS"
                        else -> "unused shared value $index"
                    }
                    append("<si><t>")
                    append(value)
                    append("</t></si>")
                    if (index == 1009) {
                        // A parser that reads one more shared string must fail. The valid
                        // preview is complete at index 1009 and must close the SST stream now.
                        append("<!DOCTYPE tail [<!ENTITY neverRead 'tail'>]>")
                    }
                }
                append("</sst>")
            }
            val worksheet = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>""")
                append("""<row r="1"><c r="A1" t="s"><v>1000</v></c><c r="B1" t="s"><v>1001</v></c><c r="C1" t="s"><v>1002</v></c><c r="D1" t="s"><v>1003</v></c><c r="E1" t="s"><v>1004</v></c></row>""")
                for (row in 2..6) {
                    append("""<row r="$row"><c r="A$row" t="s"><v>1005</v></c><c r="B$row" t="s"><v>1006</v></c><c r="C$row" t="s"><v>1007</v></c><c r="D$row" t="s"><v>1008</v></c><c r="E$row" t="s"><v>1009</v></c></row>""")
                }
                append("</sheetData></worksheet>")
            }
            fun writeWorkbook(file: File, sms: Boolean) {
                ZipOutputStream(file.outputStream()).use { zip ->
                    addEntry(zip, "xl/workbook.xml",
                        """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                    addEntry(zip, "xl/_rels/workbook.xml.rels",
                        """<?xml version="1.0"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""")
                    if (sms) {
                        addEntry(zip, "xl/sharedStrings.xml", sharedXml)
                        addEntry(zip, "xl/worksheets/sheet1.xml", worksheet)
                    } else {
                        addEntry(zip, "xl/worksheets/sheet1.xml",
                            """<?xml version="1.0"?><worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Contact Name</t></is></c><c r="B1" t="inlineStr"><is><t>Mobile Number</t></is></c><c r="C1" t="inlineStr"><is><t>Email</t></is></c><c r="D1" t="inlineStr"><is><t>Address</t></is></c></row></sheetData></worksheet>""")
                    }
                }
            }

            val smsFiles = (1..3).map { index ->
                File(directory, "SMS-large-$index.xlsx").also { writeWorkbook(it, true) }
            }
            val nonSmsFiles = (1..16).map { index ->
                File(directory, "Workbook-$index.xlsx").also { writeWorkbook(it, false) }
            }

            val started = System.nanoTime()
            nonSmsFiles.forEach { file ->
                assertEquals(SmsTemplatePeekResult.NO_MATCH, SmsTemplatePeek.inspect(file.name, file))
            }
            smsFiles.forEach { file ->
                java.io.FileInputStream(file).use { safInput ->
                    assertEquals(
                        "Huge non-seekable shared-string prefixes must return to staging without draining the SST.",
                        SmsTemplatePeekResult.INDETERMINATE,
                        SmsTemplatePeek.inspect(file.name, safInput)
                    )
                }
                val inspection = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
                assertEquals(SmsTemplatePeekResult.MATCH, inspection.result)
                assertEquals(6, inspection.sampleRows.size)
                assertEquals(1L, SmsColumnDetector.detect(inspection.sampleRows).headerRowNumber)

                SmsStreamingReaderFactory.open(file, directory, previewMode = true).use { reader ->
                    val sample = reader.readSampleRows(reader.sheets().single(), 60)
                    assertEquals(6, sample.size)
                    assertEquals(listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"), sample.first().cells)
                    val resolved = reader.javaClass.getDeclaredField("previewSharedStrings")
                        .apply { isAccessible = true }
                        .get(reader) as Map<*, *>
                    assertEquals((1000..1009).toSet(), resolved.keys)
                }
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertTrue("All 19 large-folder prechecks and three staged previews must finish below 2s (actual=${elapsedMs}ms).", elapsedMs < 2_000L)
            assertTrue(
                "Preview must not leave shared-string spill files behind.",
                directory.listFiles().orEmpty().none { it.name.startsWith("sms-shared-strings-") }
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun previewStopsAfterFiveDataRowsWhileSearchingTheFullTwoHundredRowHeaderWindow() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-preview-15-rows").toFile()
        val file = File(directory, "messages.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>
                    <row r="1"><c r="A1" t="inlineStr"><is><t>Export title</t></is></c></row>
                    <row r="2"><c r="A2" t="inlineStr"><is><t>Brief Message Export</t></is></c></row>
                    <row r="3"><c r="A3" t="inlineStr"><is><t>Sends</t></is></c><c r="B3" t="inlineStr"><is><t>Receives</t></is></c><c r="C3" t="inlineStr"><is><t>DateSend</t></is></c><c r="D3" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E3" t="inlineStr"><is><t>Messages</t></is></c></row>
                    ${(4..30).joinToString("") { row -> """<row r="$row"><c r="A$row" t="inlineStr"><is><t>771234567</t></is></c><c r="B$row" t="inlineStr"><is><t>712345678</t></is></c><c r="C$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="D$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="E$row" t="inlineStr"><is><t>Message $row</t></is></c></row>""" }}
                    </sheetData></worksheet>""".trimIndent())
            }
            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            try {
                val sample = reader.readSampleRows(reader.sheets().single(), 10)
                assertEquals(6, sample.size)
                assertEquals(3L, SmsColumnDetector.detect(sample).headerRowNumber)
                assertEquals(3L, sample.first().rowNumber)
                assertEquals(8L, sample.last().rowNumber)
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }


    @Test
    fun previewFindsHeaderAtPhysicalRowSixtyAndStopsAfterFiveDataRows() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-preview-row-60").toFile()
        val file = File(directory, "messages.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                val rows = StringBuilder()
                for (row in 1..59) {
                    rows.append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>Report preamble $row</t></is></c></row>""")
                }
                rows.append("""<row r="60"><c r="A60" t="inlineStr"><is><t>Sends</t></is></c><c r="B60" t="inlineStr"><is><t>Receives</t></is></c><c r="C60" t="inlineStr"><is><t>DateSend</t></is></c><c r="D60" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E60" t="inlineStr"><is><t>Messages</t></is></c></row>""")
                for (row in 61..65) {
                    rows.append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>771234567</t></is></c><c r="B$row" t="inlineStr"><is><t>712345678</t></is></c><c r="C$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="D$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="E$row" t="inlineStr"><is><t>Message $row</t></is></c></row>""")
                }
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>$rows</sheetData></worksheet>""")
            }
            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            try {
                val sample = reader.readSampleRows(reader.sheets().single(), 10)
                assertEquals(6, sample.size)
                assertEquals(60L, SmsColumnDetector.detect(sample).headerRowNumber)
                assertEquals(65L, sample.last().rowNumber)
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullImportLoadsSmallSharedStringsInMemoryWithoutTemporarySqlite() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-full-shared-memory").toFile()
        val file = File(directory, "messages.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/sharedStrings.xml",
                    """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>Sender</t></si><si><t>Receiver</t></si><si><t>Message</t></si><si><t>Date</t></si><si><t>712345678</t></si><si><t>771234567</t></si><si><t>مرحبا من الدفعة</t></si><si><t>2026-12-01</t></si></sst>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row><row r="2"><c r="A2" t="s"><v>4</v></c><c r="B2" t="s"><v>5</v></c><c r="C2" t="s"><v>6</v></c><c r="D2" t="s"><v>7</v></c></row></sheetData></worksheet>""")
            }
            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                val sample = reader.readSampleRows(reader.sheets().single(), 10)
                assertEquals(listOf("Sender", "Receiver", "Message", "Date"), sample.first().cells)
                assertEquals(listOf("712345678", "771234567", "مرحبا من الدفعة", "2026-12-01"), sample[1].cells)
                assertTrue(
                    "Small sharedStrings.xml must bypass the temporary SQLite database.",
                    directory.listFiles()?.none { it.name.startsWith("sms-shared-strings-") } == true
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun spilledSharedStringLruIsBoundedByBytesNotOnlyEntryCount() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-shared-cache-budget").toFile()
        val file = File(directory, "many-large-shared-strings.xlsx")
        try {
            val sharedValue = "x".repeat(1_000_000)
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                zip.write("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""".toByteArray())
                repeat(30) {
                    zip.write("<si><t>".toByteArray())
                    zip.write(sharedValue.toByteArray(Charsets.UTF_8))
                    zip.write("</t></si>".toByteArray())
                }
                zip.write("</sst>".toByteArray())
                zip.closeEntry()
                val rows = buildString {
                    for (rowNumber in 1..30) {
                        val stringIndex = rowNumber - 1
                        append("""<row r="$rowNumber"><c r="A$rowNumber" t="s"><v>$stringIndex</v></c></row>""")
                    }
                }
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>$rows</sheetData></worksheet>""")
            }

            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                var rowsRead = 0
                reader.forEachRow(reader.sheets().single()) {
                    rowsRead++
                    assertEquals(sharedValue, it.cells.single())
                    true
                }
                assertEquals(30, rowsRead)
                val spilledStore = reader.javaClass.getDeclaredField("spilledSharedStrings")
                    .apply { isAccessible = true }.get(reader)
                assertNotNull("Large shared strings should use the disk-backed table.", spilledStore)
                val retainedBytes = spilledStore.javaClass.getDeclaredField("cacheMemoryBytes")
                    .apply { isAccessible = true }.getLong(spilledStore)
                assertTrue(
                    "The LRU must stay within its 8 MiB byte budget even when each cached cell is large.",
                    retainedBytes <= 8L * 1024L * 1024L
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullImportSpillsLargeSharedStringsToIndexedBinaryFilesAndCleansThemUp() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-shared-spill").toFile()
        val file = File(directory, "large-shared-strings.xlsx")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                zip.write("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""".toByteArray(Charsets.UTF_8))
                val filler = "unused shared string " + "x".repeat(100)
                repeat(200_000) {
                    zip.write("<si><t>$filler</t></si>".toByteArray(Charsets.UTF_8))
                }
                listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages",
                    "771234567", "712345678", "2022-04-03", "2022-04-03", "مرحبا").forEach { value ->
                    zip.write("<si><t>$value</t></si>".toByteArray(Charsets.UTF_8))
                }
                zip.write("</sst>".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
                    <row r="1"><c r="A1" t="s"><v>200000</v></c><c r="B1" t="s"><v>200001</v></c><c r="C1" t="s"><v>200002</v></c><c r="D1" t="s"><v>200003</v></c><c r="E1" t="s"><v>200004</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>200005</v></c><c r="B2" t="s"><v>200006</v></c><c r="C2" t="s"><v>200007</v></c><c r="D2" t="s"><v>200008</v></c><c r="E2" t="s"><v>200009</v></c></row>
                    </sheetData></worksheet>""".trimIndent())
            }

            val reader = SmsStreamingReaderFactory.open(file, directory)
            val spillFiles = directory.listFiles()?.filter { it.name.startsWith("sms-shared-strings-") }.orEmpty()
            try {
                assertEquals(listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages"),
                    reader.readSampleRows(reader.sheets().single(), 10).first().cells)
                val inMemory = reader.javaClass.getDeclaredField("inMemorySharedStrings")
                    .apply { isAccessible = true }.get(reader)
                val diskStore = reader.javaClass.getDeclaredField("spilledSharedStrings")
                    .apply { isAccessible = true }.get(reader)
                assertEquals(null, inMemory)
                org.junit.Assert.assertNotNull("Large shared strings must spill instead of growing heap.", diskStore)
                assertEquals("Both indexed data and offset files should be present.", 2, spillFiles.size)
                assertTrue("Shared strings must not create per-file SQLite databases.",
                    spillFiles.none { it.extension == "db" })
                assertEquals(listOf("771234567", "712345678", "2022-04-03", "2022-04-03", "مرحبا"),
                    reader.readSampleRows(reader.sheets().single(), 10)[1].cells)
            } finally {
                reader.close()
            }
            assertTrue("Temporary shared-string files must be deleted when the reader closes.",
                directory.listFiles()?.none { it.name.startsWith("sms-shared-strings-") } == true)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fullImportAppliesCellLimitAfterResolvingSharedStrings() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-shared-cell-limit").toFile()
        val file = File(directory, "oversized-shared-cell.xlsx")
        try {
            val largeValue = "x".repeat(1_100_000)
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/sharedStrings.xml",
                    """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>$largeValue</t></si></sst>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c></row></sheetData></worksheet>""")
            }

            val reader = SmsStreamingReaderFactory.open(file, directory)
            try {
                var rejected = false
                try {
                    reader.forEachRow(reader.sheets().single()) { true }
                } catch (error: IOException) {
                    rejected = error.message.orEmpty().contains("بعد فك السلسلة المشتركة")
                }
                assertTrue(
                    "A large shared-string value must not bypass the 1 MiB resolved-cell limit.",
                    rejected
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun previewAppliesAggregateRowLimitAfterResolvingSharedStrings() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-preview-shared-row").toFile()
        val file = File(directory, "oversized-shared-preview-row.xlsx")
        try {
            val sharedValue = "x".repeat(16_000)
            val cellCount = 140
            val sharedValues = buildString {
                append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
                repeat(cellCount) { append("<si><t>$sharedValue</t></si>") }
                append("</sst>")
            }
            fun columnName(zeroBasedIndex: Int): String {
                var value = zeroBasedIndex + 1
                val result = StringBuilder()
                while (value > 0) {
                    val remainder = (value - 1) % 26
                    result.insert(0, ('A'.code + remainder).toChar())
                    value = (value - 1) / 26
                }
                return result.toString()
            }
            val cells = buildString {
                repeat(cellCount) { index ->
                    val reference = columnName(index)
                    append("""<c r="$reference" t="s"><v>$index</v></c>""")
                }
            }
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/sharedStrings.xml", sharedValues)
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData><row r="1">$cells</row></sheetData></worksheet>""")
            }

            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            try {
                var rejected = false
                try {
                    reader.readSampleRows(reader.sheets().single(), 5)
                } catch (error: IOException) {
                    rejected = error.message.orEmpty().contains("بعد فك السلاسل المشتركة")
                }
                assertTrue(
                    "Resolved shared-string cells must count toward the 2 MiB preview row limit.",
                    rejected
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun previewSharedStringMemoryIsResetBetweenWorksheetSamples() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-preview-sheet-cache").toFile()
        val file = File(directory, "multiple-preview-sheets.xlsx")
        try {
            val sharedStrings = buildString {
                append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
                repeat(10) { append("<si><t>header-$it</t></si>") }
                append("</sst>")
            }
            fun headerRow(startIndex: Int): String = buildString {
                append("""<row r="1">""")
                repeat(5) { column ->
                    val letter = ('A'.code + column).toChar()
                    append("""<c r="$letter" t="s"><v>${startIndex + column}</v></c>""")
                }
                append("</row>")
            }
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="First" sheetId="1" r:id="rId1"/><sheet name="Second" sheetId="2" r:id="rId2"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/></Relationships>""")
                addEntry(zip, "xl/sharedStrings.xml", sharedStrings)
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>${headerRow(0)}</sheetData></worksheet>""")
                addEntry(zip, "xl/worksheets/sheet2.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>${headerRow(5)}</sheetData></worksheet>""")
            }

            val reader = SmsStreamingReaderFactory.open(file, directory, previewMode = true)
            try {
                val sheets = reader.sheets()
                assertEquals(2, sheets.size)
                reader.readSampleRows(sheets[0], 5)
                val cachedAfterFirst = reader.javaClass.getDeclaredField("previewSharedStrings")
                    .apply { isAccessible = true }.get(reader) as Map<*, *>
                assertEquals((0..4).toSet(), cachedAfterFirst.keys)

                reader.readSampleRows(sheets[1], 5)
                val cachedAfterSecond = reader.javaClass.getDeclaredField("previewSharedStrings")
                    .apply { isAccessible = true }.get(reader) as Map<*, *>
                assertEquals(
                    "Resolved strings from a prior sheet must not accumulate in the next worksheet preview cache.",
                    (5..9).toSet(),
                    cachedAfterSecond.keys
                )
            } finally {
                reader.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun arabicNamedPreviewReusesSafSnapshotAndBoundsXfdDimensionsAndLateRows() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-xlsx-arabic-xfd-preview").toFile()
        val fileName = "SMS_٣١-يناير-٢٠٢٤-١١-٣٢.xlsx"
        val file = File(directory, fileName)
        try {
            val headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
            fun cell(reference: String, value: String): String =
                """<c r="$reference" t="inlineStr"><is><t>$value</t></is></c>"""
            val headerCells = headers.mapIndexed { index, value ->
                cell("${('A'.code + index).toChar()}1", value)
            }.joinToString("") + cell("XFD1", "ignored-far-column")
            val dataRows = (2..6).joinToString("") { row ->
                val values = listOf(
                    "712345678",
                    "771234567",
                    "2024-01-31 11:32:00",
                    "2024-01-31 11:33:00",
                    "SMS body $row"
                )
                "<row r=\"$row\">" + values.mapIndexed { index, value ->
                    cell("${('A'.code + index).toChar()}$row", value)
                }.joinToString("") + "</row>"
            }
            ZipOutputStream(file.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0"?><worksheet><dimension ref="A1:XFD1048576"/><sheetData><row r="1">$headerCells</row>$dataRows</sheetData></worksheet>""")
            }

            val inspection = SmsTemplatePeek.inspectWithSnapshot(fileName, file.inputStream())
            assertEquals(SmsTemplatePeekResult.MATCH, inspection.result)
            assertEquals("Messages", inspection.sheetName)
            assertEquals(6, inspection.sampleRows.size)
            assertEquals(headers, inspection.sampleRows.first().cells)
            assertTrue(
                "The XFD cell and worksheet dimension must not expand retained preview columns.",
                inspection.sampleRows.all { it.cells.size <= 64 }
            )

            SmsStreamingReaderFactory.open(file, directory, previewMode = true).use { reader ->
                val previewStarted = System.nanoTime()
                val sample = reader.readSampleRows(
                    SmsWorkbookSheet("Messages", "xl/worksheets/sheet1.xml"),
                    60
                )
                val previewMs = (System.nanoTime() - previewStarted) / 1_000_000L
                assertEquals(6, sample.size)
                assertEquals(headers, sample.first().cells)
                assertTrue(sample.all { it.cells.size <= 64 })
                assertTrue(
                    "The bounded synthetic preview must finish within 50 ms; actual ${previewMs}ms.",
                    previewMs < 50L
                )
            }

            val lateFile = File(directory, "late-row.xlsx")
            val lateCells = buildString {
                repeat(16_384) {
                    append("""<c r="XFD1048576"><v></v></c>""")
                }
            }
            ZipOutputStream(lateFile.outputStream()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""")
                addEntry(zip, "xl/worksheets/sheet1.xml",
                    """<worksheet><dimension ref="A1:XFD1048576"/><sheetData><row r="1048576">$lateCells</row></sheetData></worksheet>""")
            }
            SmsStreamingReaderFactory.open(lateFile, directory, previewMode = true).use { reader ->
                val lateStarted = System.nanoTime()
                val sample = reader.readSampleRows(
                    SmsWorkbookSheet("Messages", "xl/worksheets/sheet1.xml"),
                    60
                )
                val latePreviewMs = (System.nanoTime() - lateStarted) / 1_000_000L
                assertTrue("A row after the physical preview window must be skipped at its opening tag.", sample.isEmpty())
                assertTrue("A row numbered 1,048,576 must not consume the 15-second timeout.", latePreviewMs < 50L)
            }
        } finally {
            directory.deleteRecursively()
        }
    }


    @Test
    fun sixColumnXlsxSnapshotsAccept626And5004MessagesAndPreviewBelow500Ms() {
        val directory = java.nio.file.Files.createTempDirectory("sms-six-column-xlsx").toFile()
        val januaryFile = File(directory, "SMS_31-يناير-2024_10-00.xlsx")
        val februaryFile = File(directory, "SMS_٠١-فبراير-٢٠٢٤-٠٧-٥١.xlsx")

        fun inlineCell(reference: String, value: String): String =
            "<c r=\"$reference\" t=\"inlineStr\"><is><t>$value</t></is></c>"

        fun numericCell(reference: String, value: Int): String =
            "<c r=\"$reference\"><v>$value</v></c>"

        fun writeWorkbook(file: File, messageCount: Int, date: String) {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                addEntry(zip, "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>""")
                addEntry(zip, "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""")
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                zip.write("""<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>""".toByteArray(Charsets.UTF_8))
                val headers = listOf("SNo", "Name", "Phone", "Body", "Date", "Type")
                val headerXml = "<row r=\"1\">" + headers.mapIndexed { index, value ->
                    inlineCell("${('A'.code + index).toChar()}1", value)
                }.joinToString("") + "</row>"
                zip.write(headerXml.toByteArray(Charsets.UTF_8))
                for (index in 1..messageCount) {
                    val rowNumber = index + 1
                    val type = if (index % 2 == 0) "Inbox" else "Sent"
                    val rowXml = buildString {
                        append("<row r=\"$rowNumber\">")
                        append(numericCell("A$rowNumber", index))
                        append(inlineCell("B$rowNumber", "Peer $index"))
                        append(inlineCell("C$rowNumber", "+967712345678"))
                        append(inlineCell("D$rowNumber", "Message $index"))
                        append(inlineCell("E$rowNumber", date))
                        append(inlineCell("F$rowNumber", type))
                        append("</row>")
                    }
                    zip.write(rowXml.toByteArray(Charsets.UTF_8))
                }
                zip.write("</sheetData></worksheet>".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }

        try {
            writeWorkbook(januaryFile, 626, "2024-01-31 10:00:00")
            writeWorkbook(februaryFile, 5_004, "2024-02-01 07:51:00")

            // Warm XML/ZIP parser initialization outside the measured preview assertions.
            assertEquals(
                SmsTemplatePeekResult.MATCH,
                SmsTemplatePeek.inspectWithSnapshot(januaryFile.name, januaryFile).result
            )

            val candidates = listOf(
                januaryFile to 626,
                februaryFile to 5_004
            )
            candidates.forEach { (file, expectedMessages) ->
                val startedNanos = System.nanoTime()
                val inspection = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
                val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L

                assertEquals("The six-column workbook must pass the strict SMS gate: ${file.name}",
                    SmsTemplatePeekResult.MATCH, inspection.result)
                assertEquals("The bounded snapshot must contain its header and five data rows.",
                    6, inspection.sampleRows.size)
                assertEquals(listOf("SNo", "Name", "Phone", "Body", "Date", "Type"),
                    inspection.sampleRows.first().cells)
                val detection = SmsColumnDetector.detect(inspection.sampleRows)
                assertNotNull(detection.mapping)
                assertEquals(2, detection.mapping?.peerPhoneColumn)
                assertEquals(3, detection.mapping?.bodyColumn)
                assertEquals(4, detection.mapping?.dateColumn)
                assertEquals(5, detection.mapping?.directionColumn)
                assertEquals(1, detection.mapping?.peerNameColumn)
                SmsStreamingReaderFactory.open(file, directory, previewMode = false).use { reader ->
                    val physicalRows = runBlocking {
                        reader.forEachRow(reader.sheets().single()) { true }
                    }
                    assertEquals("The full workbook must contain exactly the header plus $expectedMessages messages.",
                        expectedMessages.toLong() + 1L, physicalRows)
                }
                assertTrue(
                    "Preview must finish below 500ms for ${file.name}; actual ${elapsedMs}ms.",
                    elapsedMs < 500L
                )
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun addEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    @Test
    fun validatedWorksheetEntryPathDoesNotReopenWorkbookRelationships() {
        val directory = java.nio.file.Files.createTempDirectory("sms-validated-entry").toFile()
        val file = File.createTempFile("sms-validated-entry-", ".xlsx", directory)
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                addEntry(
                    zip,
                    "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData/></worksheet>"""
                )
            }

            val reader = SmsXlsxStreamingReader(file, directory)
            try {
                assertEquals(
                    SmsWorkbookSheet("Messages", "xl/worksheets/sheet1.xml"),
                    reader.resolveValidatedSingleSheet("Messages", "xl/worksheets/sheet1.xml")
                )
                assertNull(reader.resolveValidatedSingleSheet("Messages", "xl/worksheets/missing.xml"))
                assertNull(reader.resolveValidatedSingleSheet("Messages", "xl/worksheets/../workbook.xml"))
                assertNull(reader.resolveValidatedSingleSheet("Messages", null))
            } finally {
                reader.close()
            }
        } finally {
            file.delete()
            directory.deleteRecursively()
        }
    }

}
