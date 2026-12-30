package com.example

import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import com.example.domain.sms.SmsArchivePrecheck
import com.example.domain.sms.SmsSafStagingCopy
import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsTemplatePeekInspection
import com.example.domain.sms.SmsRawSpreadsheetRow
import com.example.domain.sms.SmsStreamingReaderFactory
import com.example.ui.viewmodel.isSmsFolderCandidateMetadataSupported
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsOriginalXlsxStructureTests {
    private data class Fixture(
        val messages: Int,
        val uniqueStrings: Int,
        val fileName: String
    )

    @Test
    fun safSnapshotAcceptsA1DimensionSharedStringWorkbooksWithinPreviewBudget() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-original-xlsx-shape").toFile()
        val fixtures = listOf(
            Fixture(29, 81, "accepted-29.xlsx"),
            Fixture(626, 1_197, "skipped-626.xlsx"),
            Fixture(5_004, 9_017, "skipped-5004.xlsx")
        )
        try {
            fixtures.forEach { fixture ->
                val file = File(directory, fixture.fileName)
                writeWorkbook(file, fixture)

                // The first Robolectric parser invocation includes class-loading/JIT setup.
                // Warm the seekable path before measuring the steady-state bounded preview.
                assertEquals(
                    SmsTemplatePeekResult.MATCH,
                    SmsTemplatePeek.inspectWithSnapshot(file.name, file).result
                )

                var safInspection: SmsTemplatePeekInspection? = null
                val stageFlowStarted = System.nanoTime()
                val stagedFile = requireNotNull(
                    SmsArchivePrecheck.stageIfAccepted(
                        peek = {
                            safInspection = file.inputStream().use { input ->
                                SmsTemplatePeek.inspectWithSnapshot(file.name, input)
                            }
                            requireNotNull(safInspection).result
                        },
                        stage = {
                            file.copyTo(File(directory, "staged-${fixture.fileName}"), overwrite = true)
                        }
                    )
                )
                val stageFlowElapsedMs = (System.nanoTime() - stageFlowStarted) / 1_000_000L
                val streamInspection = requireNotNull(safInspection)

                assertEquals(
                    "The SAF streaming path must accept this bounded workbook directly: ${fixture.fileName}",
                    SmsTemplatePeekResult.MATCH,
                    streamInspection.result
                )
                assertTrue(
                    "SAF precheck + bounded staging must finish below 500ms for ${fixture.fileName}; actual ${stageFlowElapsedMs}ms.",
                    stageFlowElapsedMs < 500L
                )
                assertEquals(6, streamInspection.sampleRows.size)
                assertEquals(
                    listOf("SNo", "Name", "Phone", "Body", "Date", "Type"),
                    streamInspection.sampleRows.first().cells
                )
                assertNotNull(SmsColumnDetector.detect(streamInspection.sampleRows).mapping)
                assertNotNull(SmsArchivePrecheck.matchedPreviewSample(streamInspection))

                // The staged, seekable path remains covered as a fallback and must also
                // ignore the deliberately inaccurate worksheet dimension.
                val stagedStarted = System.nanoTime()
                val stagedInspection = SmsTemplatePeek.inspectWithSnapshot(file.name, stagedFile)
                val stagedElapsedMs = (System.nanoTime() - stagedStarted) / 1_000_000L
                assertEquals(SmsTemplatePeekResult.MATCH, stagedInspection.result)
                assertTrue(
                    "The seekable fallback must finish below 500ms for ${fixture.fileName}; actual ${stagedElapsedMs}ms.",
                    stagedElapsedMs < 500L
                )
                assertTrue(
                    "The seekable fallback must remain within its 65-row physical preview window.",
                    stagedInspection.sampleRows.isNotEmpty() &&
                        stagedInspection.sampleRows.last().rowNumber <= 65L
                )
                assertEquals(
                    listOf("SNo", "Name", "Phone", "Body", "Date", "Type"),
                    stagedInspection.sampleRows.first().cells
                )
                assertNotNull(SmsColumnDetector.detect(stagedInspection.sampleRows).mapping)
                stagedFile.delete()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun workbookRelationshipsBeforeMetadataAndSmsDataOnSecondSheetRemainPreviewable() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-multi-sheet-regression").toFile()
        val uploadedShapeName = "SMS_١٩-أغسطس-٢٠٢٠-٠٨_٠٠.xlsx"
        try {
            val singleSheetFile = File(directory, uploadedShapeName)
            writeSmsBackupWorkbook(singleSheetFile, includeEmptyFirstSheet = false)

            val singleStreamStarted = System.nanoTime()
            val singleStream = singleSheetFile.inputStream().use { input ->
                SmsTemplatePeek.inspectWithSnapshot(uploadedShapeName, input)
            }
            val singleStreamElapsedMs = (System.nanoTime() - singleStreamStarted) / 1_000_000L
            assertEquals(
                "The SAF peek must accept workbook.xml.rels when it appears before workbook.xml.",
                SmsTemplatePeekResult.MATCH,
                singleStream.result
            )
            assertTrue(
                "The relationship-first stream peek must remain below 500ms; actual ${singleStreamElapsedMs}ms.",
                singleStreamElapsedMs < 500L
            )
            assertEquals("SMS Backup", singleStream.sheetName)
            assertEquals(
                listOf("SNo", "Name", "Phone", "Body", "Date", "Type"),
                singleStream.sampleRows.first().cells
            )

            val secondSheetFile = File(directory, "sms-backup-second-sheet.xlsx")
            writeSmsBackupWorkbook(secondSheetFile, includeEmptyFirstSheet = true)
            val streamPeek = secondSheetFile.inputStream().use { input ->
                SmsTemplatePeek.inspectWithSnapshot(secondSheetFile.name, input)
            }
            assertEquals(
                "The non-seekable path must stage a multi-sheet workbook instead of rejecting it.",
                SmsTemplatePeekResult.INDETERMINATE,
                streamPeek.result
            )

            val stagedPath = File(directory, "staged-${secondSheetFile.name}")
            val staged = requireNotNull(
                SmsArchivePrecheck.stageIfAccepted(
                    peek = {
                        secondSheetFile.inputStream().use { input ->
                            SmsTemplatePeek.inspectWithSnapshot(secondSheetFile.name, input).result
                        }
                    },
                    stage = { secondSheetFile.copyTo(stagedPath, overwrite = true) }
                )
            )
            val seekableStarted = System.nanoTime()
            val seekable = SmsTemplatePeek.inspectWithSnapshot(secondSheetFile.name, staged)
            val seekableElapsedMs = (System.nanoTime() - seekableStarted) / 1_000_000L
            assertEquals(
                "The seekable path must select the only approved SMS worksheet even when it is sheet2.",
                SmsTemplatePeekResult.MATCH,
                seekable.result
            )
            assertEquals("SMS Backup", seekable.sheetName)
            assertEquals("xl/worksheets/sheet2.xml", seekable.sheetEntryPath)
            assertEquals(
                listOf("SNo", "Name", "Phone", "Body", "Date", "Type"),
                seekable.sampleRows.first().cells
            )
            assertNotNull(SmsColumnDetector.detect(seekable.sampleRows).mapping)
            assertTrue(
                "The bounded two-sheet preview must finish below 500ms; actual ${seekableElapsedMs}ms.",
                seekableElapsedMs < 500L
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun approvedSmsTemplateHeaderAtRow200IsStillDetectedInside200RowWindow() {
        val directory = java.nio.file.Files.createTempDirectory("sms-header-row-200").toFile()
        try {
            val file = File(directory, "sms-template-header-row-200.xlsx")
            writeSmsBackupWorkbook(
                file,
                includeEmptyFirstSheet = false,
                headerRowNumber = 200,
                messageCount = 5
            )
            val streamStarted = System.nanoTime()
            val stream = file.inputStream().use { input ->
                SmsTemplatePeek.inspectWithSnapshot(file.name, input)
            }
            val streamElapsedMs = (System.nanoTime() - streamStarted) / 1_000_000L
            assertEquals(SmsTemplatePeekResult.MATCH, stream.result)
            assertEquals(200L, SmsColumnDetector.detect(stream.sampleRows).headerRowNumber)
            assertTrue(
                "The bounded stream scan should find the approved header at row 200 below 500ms; actual ${streamElapsedMs}ms.",
                streamElapsedMs < 500L
            )

            val seekableStarted = System.nanoTime()
            val seekable = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
            val seekableElapsedMs = (System.nanoTime() - seekableStarted) / 1_000_000L
            assertEquals(SmsTemplatePeekResult.MATCH, seekable.result)
            assertEquals(200L, SmsColumnDetector.detect(seekable.sampleRows).headerRowNumber)
            assertTrue(
                "The seekable scan should find the approved header at row 200 below 500ms; actual ${seekableElapsedMs}ms.",
                seekableElapsedMs < 500L
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun cdrCellTowerReportWithIncomingSmsEventsIsNeverAcceptedAsSmsArchive() {
        val headers = listOf(
            "company", "التاريخ", "المرسل", "المستقبل", "نوع الحركة", "المدة",
            "خلية الرقم", "اسم الخلية", "خلية 2", "خلية 3", "الرقم", "الرقم الاخر",
            "الطرف الاخر", "خلية الطرف الاخر", "اسمها", "خلية 2 للاخر",
            "خلية 3 للاخر", "IMEI", "IMSI"
        )
        val sample = listOf(
            SmsRawSpreadsheetRow("الخلايا", 1L, headers),
            SmsRawSpreadsheetRow(
                "الخلايا", 2L,
                listOf("Y", "2020-08-19 08:00:00", "715000001", "715000002", "رسالة واردة",
                    "", "", "", "", "", "", "", "", "", "", "", "", "123456789012345", "123456789012345")
            )
        )
        assertTrue(
            "The network/cell report is not one of the seven approved SMS message schemas.",
            !SmsTemplatePeek.matchesStrictSmsTemplate("711600940.xlsx", sample)
        )
        assertEquals(
            SheetContentType.CALL_LOG,
            SheetContentClassifier.classifySmsSheet(
                rows = sample.map { it.cells },
                fileName = "711600940.xlsx",
                sheetName = "الخلايا"
            ).type
        )
    }

    @Test
    fun fortyNineSafFilesWithStrictRootAndRelationlessWorkbooksStageAndInspectUnderThreeSeconds() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("sms-49-ooXML-compatibility").toFile()
        val fixtures = listOf(
            compatibilityWorkbook(strict = false, rootWorksheetPath = false, includeRelationships = true, includeEmptyFirstSheet = false),
            compatibilityWorkbook(strict = true, rootWorksheetPath = true, includeRelationships = true, includeEmptyFirstSheet = false),
            compatibilityWorkbook(strict = false, rootWorksheetPath = false, includeRelationships = false, includeEmptyFirstSheet = false),
            compatibilityWorkbook(strict = false, rootWorksheetPath = true, includeRelationships = true, includeEmptyFirstSheet = true),
            compatibilityCsv()
        )
        val names = listOf(
            "standard.xlsx",
            "strict-رسائل-مخصصة.xlsx",
            "no-workbook-rels.xlsx",
            "multi-sheet-رسائل.xlsx",
            "sms-export.csv"
        )
        try {
            fixtures.forEachIndexed { index, bytes ->
                val warmFile = File(directory, "warm-$index." + names[index].substringAfterLast('.')).also { it.writeBytes(bytes) }
                val warm = SmsTemplatePeek.inspectWithSnapshot(names[index], warmFile)
                assertEquals(
                    "Compatibility fixture ${names[index]} should pass: ${warm.diagnosticSummary()}",
                    SmsTemplatePeekResult.MATCH,
                    warm.result
                )
                assertNotNull(warm.sampleRows.firstOrNull())
                assertNotNull(SmsColumnDetector.detect(warm.sampleRows).mapping)

                // Exercise the general local reader recovery path independently from the
                // optimized seekable template inspector. It must resolve the same sheet set
                // for Strict OOXML, missing relationships, root worksheet paths and blank tabs.
                if (index < 4) {
                    SmsStreamingReaderFactory.open(warmFile, directory, previewMode = true).use { reader ->
                        val sheets = reader.sheets()
                        assertEquals(
                            "The fallback reader must recover every declared tab in fixture " + names[index],
                            if (index == 3) 2 else 1,
                            sheets.size
                        )
                        val smsMatches = sheets.mapNotNull { sheet ->
                            val rows = reader.readSampleRows(sheet, 60)
                            rows.takeIf { SmsTemplatePeek.matchesStrictSmsTemplate(names[index], it) }
                                ?.let { sheet to it }
                        }
                        assertEquals(
                            "Exactly one tab must match SMS in fixture " + names[index],
                            1,
                            smsMatches.size
                        )
                        val expectedSheetName = if (index == 3) "رسائل خاصة" else "رسائل مخصصة"
                        assertEquals(expectedSheetName, smsMatches.single().first.name)
                    }
                }
                warmFile.delete()
            }

            val metadataStarted = System.nanoTime()
            repeat(49) { index ->
                val fixtureIndex = index % fixtures.size
                assertTrue(
                    isSmsFolderCandidateMetadataSupported(
                        names[fixtureIndex],
                        fixtures[fixtureIndex].size.toLong()
                    )
                )
            }
            val metadataPrecheckMs = (System.nanoTime() - metadataStarted) / 1_000_000L

            val semaphore = Semaphore(2)
            val startNanos = System.nanoTime()
            val accepted = SmsArchivePrecheck.mapOrderedWithLimit(
                items = (0 until 49).toList(),
                maxParallelism = 49,
                dispatcher = Dispatchers.IO
            ) { index ->
                val fixtureIndex = index % fixtures.size
                val bytes = fixtures[fixtureIndex]
                val fileName = "batch-$index-" + names[fixtureIndex]
                val staged = File(directory, fileName)
                val result = SmsSafStagingCopy.stageAndInspect(
                    semaphore = semaphore,
                    openInputStream = { ByteArrayInputStream(bytes) },
                    destination = staged,
                    maxBytes = bytes.size.toLong(),
                    openTimeoutMs = 2_000L,
                    copyTimeoutMs = 2_000L,
                    inspectStaged = { localFile ->
                        SmsTemplatePeek.inspectWithSnapshot(localFile.name, localFile)
                    }
                )
                assertEquals(
                    "The entire fixture must pass for $fileName: ${result.inspection.diagnosticSummary()}",
                    SmsTemplatePeekResult.MATCH,
                    result.inspection.result
                )
                assertTrue(result.inspection.sampleRows.isNotEmpty())
                assertNotNull(SmsColumnDetector.detect(result.inspection.sampleRows).mapping)
                when (fixtureIndex) {
                    1 -> {
                        assertEquals("رسائل مخصصة", result.inspection.sheetName)
                        assertEquals("worksheets/sheet1.xml", result.inspection.sheetEntryPath)
                    }
                    2 -> {
                        assertTrue(
                            result.inspection.diagnosticSummary().contains("workbook.rels") ||
                                result.inspection.sheetDiagnostics.any { it.reason.contains("تقليدي") }
                        )
                    }
                    3 -> {
                        assertEquals("رسائل خاصة", result.inspection.sheetName)
                        assertEquals("worksheets/sheet2.xml", result.inspection.sheetEntryPath)
                        assertEquals(2, result.inspection.sheetDiagnostics.size)
                        assertTrue(result.inspection.sheetDiagnostics.first().reason.contains("فارغة"))
                    }
                }
                Triple(index, result.copy.bytesCopied, result.inspection)
            }
            val pipelineElapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
            val totalElapsedMs = metadataPrecheckMs + pipelineElapsedMs

            assertEquals(49, accepted.size)
            assertEquals((0 until 49).toList(), accepted.map { it.first })
            assertTrue("Metadata-only precheck should be negligible (actual ${metadataPrecheckMs}ms).", metadataPrecheckMs < 50L)
            assertTrue(
                "All 49 SAF copies and local previews must finish under 3 seconds; metadata=${metadataPrecheckMs}ms pipeline=${pipelineElapsedMs}ms total=${totalElapsedMs}ms.",
                totalElapsedMs < 3_000L
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fortyNineWorkbooksRejectFirstPopulatedNonSmsTabImmediatelyUnderTwoSeconds() {
        data class InspectedFile(
            val file: File,
            val expectedMatch: Boolean,
            val inspection: SmsTemplatePeekInspection
        )

        val directory = java.nio.file.Files.createTempDirectory("sms-49-immediate-sheet-reject").toFile()
        val rejectedWorkbook = workbookWithPopulatedNonSmsFirstSheetAndHugeTrailingSheets()
        val acceptedWorkbook = compatibilityWorkbook(
            strict = false,
            rootWorksheetPath = false,
            includeRelationships = true,
            includeEmptyFirstSheet = false
        )
        try {
            // Warm XML parser/JIT and verify the fixture intentions before measuring the batch.
            val warmRejected = File(directory, "warm-rejected.xlsx").also { it.writeBytes(rejectedWorkbook) }
            val warmAccepted = File(directory, "warm-accepted.xlsx").also { it.writeBytes(acceptedWorkbook) }
            val warmRejectResult = SmsTemplatePeek.inspectWithSnapshot(warmRejected.name, warmRejected)
            assertEquals(SmsTemplatePeekResult.NO_MATCH, warmRejectResult.result)
            assertEquals(3, warmRejectResult.declaredSheetCount)
            assertEquals(1, warmRejectResult.sheetDiagnostics.size)
            assertEquals(true, warmRejectResult.sheetDiagnostics.single().populated)
            assertEquals(null, warmRejectResult.sheetDiagnostics.single().firstHeaderRow)
            assertEquals(SmsTemplatePeekResult.MATCH, SmsTemplatePeek.inspectWithSnapshot(warmAccepted.name, warmAccepted).result)
            warmRejected.delete()
            warmAccepted.delete()

            val files = ArrayList<Pair<File, Boolean>>(49)
            repeat(38) { index ->
                val file = File(directory, "rejected-$index.xlsx").also { it.writeBytes(rejectedWorkbook) }
                files += file to false
            }
            repeat(11) { index ->
                val file = File(directory, "accepted-$index.xlsx").also { it.writeBytes(acceptedWorkbook) }
                files += file to true
            }

            // Production inspects four SAF files concurrently; keep the regression
            // benchmark at the same bound rather than serializing all 49 local peeks.
            val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
            try {
                val startedNanos = System.nanoTime()
                val futures = executor.invokeAll(
                    files.map { (file, expectedMatch) ->
                        java.util.concurrent.Callable {
                            InspectedFile(
                                file = file,
                                expectedMatch = expectedMatch,
                                inspection = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
                            )
                        }
                    }
                )
                val results = futures.map { it.get() }
                val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L

                var acceptedCount = 0
                var rejectedCount = 0
                results.forEach { result ->
                    val file = result.file
                    val inspection = result.inspection
                    if (result.expectedMatch) {
                        assertEquals(
                            "Valid SMS workbook must pass: ${file.name}: ${inspection.diagnosticSummary()}",
                            SmsTemplatePeekResult.MATCH,
                            inspection.result
                        )
                        assertNotNull(SmsColumnDetector.detect(inspection.sampleRows).mapping)
                        acceptedCount++
                    } else {
                        assertEquals(
                            "Populated first non-SMS tab must reject immediately: ${file.name}: ${inspection.diagnosticSummary()}",
                            SmsTemplatePeekResult.NO_MATCH,
                            inspection.result
                        )
                        assertEquals("Later tabs must not be inspected for ${file.name}", 1, inspection.sheetDiagnostics.size)
                        assertEquals(3, inspection.declaredSheetCount)
                        assertEquals(true, inspection.sheetDiagnostics.single().populated)
                        assertEquals(null, inspection.sheetDiagnostics.single().firstHeaderRow)
                        rejectedCount++
                    }
                }

                assertEquals(11, acceptedCount)
                assertEquals(38, rejectedCount)
                assertTrue(
                    "The 49 local inspections (production parallelism=4) must finish below 2,000ms; actual ${elapsedMs}ms.",
                    elapsedMs < 2_000L
                )
            } finally {
                executor.shutdownNow()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun populatedNonSmsSecondSheetIsDiagnosedAndStillRejected() {
        val directory = java.nio.file.Files.createTempDirectory("sms-cdr-extra-sheet").toFile()
        try {
            val file = File(directory, "sms-with-cdr.xlsx")
            file.writeBytes(
                compatibilityWorkbook(
                    strict = false,
                    rootWorksheetPath = false,
                    includeRelationships = true,
                    includeEmptyFirstSheet = false,
                    includeCdrSecondSheet = true
                )
            )
            val inspection = SmsTemplatePeek.inspectWithSnapshot(file.name, file)
            assertEquals(SmsTemplatePeekResult.NO_MATCH, inspection.result)
            assertTrue(inspection.diagnosticSummary().contains("سجل اتصالات"))
            assertTrue(inspection.sheetDiagnostics.any { it.firstHeaderRow != null })
            assertTrue(
                inspection.sheetDiagnostics.any {
                    it.reason.contains("لا يطابق") || it.reason.contains("لم يُعثر")
                }
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun workbookWithPopulatedNonSmsFirstSheetAndHugeTrailingSheets(): ByteArray {
        val mainNamespace = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val officeRelNamespace = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val packageRelNamespace = "http://schemas.openxmlformats.org/package/2006/relationships"
        fun inlineCell(reference: String, value: String): String =
            """<c r="$reference" t="inlineStr"><is><t>$value</t></is></c>"""

        val firstSheet = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="$mainNamespace"><sheetData>""")
            for (row in 1..205) {
                append("""<row r="$row">""")
                append(inlineCell("A$row", "Export field $row"))
                append(inlineCell("B$row", "Legacy report value $row"))
                append(inlineCell("C$row", "Miscellaneous item $row"))
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }
        // Trailing tabs reference a high shared-string index. The former implementation
        // decompressed this 100,001-entry table before classifying the populated first tab.
        fun trailingSheet(): String = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="$mainNamespace"><sheetData>""")
            for (row in 1..205) {
                append("""<row r="$row"><c r="A$row" t="s"><v>100000</v></c></row>""")
            }
            append("</sheetData></worksheet>")
        }
        val workbook = """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="$mainNamespace" xmlns:r="$officeRelNamespace"><sheets><sheet name="Report 1" sheetId="1" r:id="rId1"/><sheet name="Report 2" sheetId="2" r:id="rId2"/><sheet name="Report 3" sheetId="3" r:id="rId3"/></sheets></workbook>"""
        val relationships = """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="$packageRelNamespace"><Relationship Id="rId1" Type="$officeRelNamespace/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="$officeRelNamespace/worksheet" Target="worksheets/sheet2.xml"/><Relationship Id="rId3" Type="$officeRelNamespace/worksheet" Target="worksheets/sheet3.xml"/></Relationships>"""
        val sharedStrings = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="$mainNamespace" count="100001" uniqueCount="100001">""")
            for (index in 0..100000) append("<si><t>trailing-shared-value-$index</t></si>")
            append("</sst>")
        }

        val output = java.io.ByteArrayOutputStream()
        ZipOutputStream(output.buffered()).use { zip ->
            fun addEntry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            addEntry("xl/workbook.xml", workbook)
            addEntry("xl/_rels/workbook.xml.rels", relationships)
            addEntry("xl/worksheets/sheet1.xml", firstSheet)
            addEntry("xl/worksheets/sheet2.xml", trailingSheet())
            addEntry("xl/worksheets/sheet3.xml", trailingSheet())
            addEntry("xl/sharedStrings.xml", sharedStrings)
        }
        return output.toByteArray()
    }

    private fun compatibilityCsv(): ByteArray =
        (
            "Sends,Receives,DateSend,DateReceive,Messages\n" +
                "771234567,712345678,2022-04-03,2022-04-03,مرحبا SMS\n"
        ).toByteArray(Charsets.UTF_8)

    private fun compatibilityWorkbook(
        strict: Boolean,
        rootWorksheetPath: Boolean,
        includeRelationships: Boolean,
        includeEmptyFirstSheet: Boolean,
        includeCdrSecondSheet: Boolean = false
    ): ByteArray {
        val standardMain = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val standardOfficeRel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val standardPackageRel = "http://schemas.openxmlformats.org/package/2006/relationships"
        val strictMain = "http://purl.oclc.org/ooxml/spreadsheetml/main"
        val strictOfficeRel = "http://purl.oclc.org/ooxml/officeDocument/2006/relationships"
        val strictPackageRel = "http://purl.oclc.org/ooxml/package/relationships"
        val mainNamespace = if (strict) strictMain else standardMain
        val officeRelNamespace = if (strict) strictOfficeRel else standardOfficeRel
        val packageRelNamespace = if (strict) strictPackageRel else standardPackageRel
        val smsSheetName = if (includeEmptyFirstSheet) "رسائل خاصة" else "رسائل مخصصة"
        val relationshipId1 = if (includeRelationships) """ r:id="rId1"""" else ""
        val relationshipId2 = if (includeRelationships) """ r:id="rId2"""" else ""
        val workbookSheets = if (includeEmptyFirstSheet) {
            """<sheet name="بيانات إضافية" sheetId="1"$relationshipId1/><sheet name="$smsSheetName" sheetId="2"$relationshipId2/>"""
        } else if (includeCdrSecondSheet) {
            """<sheet name="$smsSheetName" sheetId="1"$relationshipId1/><sheet name="سجل اتصالات" sheetId="2"$relationshipId2/>"""
        } else {
            """<sheet name="$smsSheetName" sheetId="1"$relationshipId1/>"""
        }
        val workbook = """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="$mainNamespace" xmlns:r="$officeRelNamespace"><sheets>$workbookSheets</sheets></workbook>"""
        val rels = if (!includeRelationships) null else {
            val first = """<Relationship Id="rId1" Type="$officeRelNamespace/worksheet" Target="worksheets/sheet1.xml"/>"""
            val second = if (includeEmptyFirstSheet || includeCdrSecondSheet) {
                """<Relationship Id="rId2" Type="$officeRelNamespace/worksheet" Target="worksheets/sheet2.xml"/>"""
            } else ""
            """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="$packageRelNamespace">$first$second</Relationships>"""
        }
        fun escape(value: String) = value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        fun inlineCell(reference: String, value: String) =
            """<c r="$reference" t="inlineStr"><is><t>${escape(value)}</t></is></c>"""
        fun smsWorksheet(): String {
            val headers = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
            val header = headers.mapIndexed { column, value ->
                inlineCell("${('A'.code + column).toChar()}1", value)
            }.joinToString("")
            val data = listOf("771234567", "712345678", "2022-04-03", "2022-04-03", "مرحبا")
                .mapIndexed { column, value -> inlineCell("${('A'.code + column).toChar()}2", value) }
                .joinToString("")
            return """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="$mainNamespace"><sheetData><row r="1">$header</row><row r="2">$data</row></sheetData></worksheet>"""
        }
        val blankSheet = """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="$mainNamespace"><sheetData/></worksheet>"""
        val cdrSheet = """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="$mainNamespace"><sheetData><row r="1">${inlineCell("A1", "Date")}${inlineCell("B1", "Calling Number")}${inlineCell("C1", "Called Number")}${inlineCell("D1", "Duration")}</row><row r="2">${inlineCell("A2", "2022-04-03")}${inlineCell("B2", "771234567")}${inlineCell("C2", "712345678")}${inlineCell("D2", "20")}</row></sheetData></worksheet>"""
        val sheet1 = if (includeEmptyFirstSheet) blankSheet else smsWorksheet()
        val sheet2 = when {
            includeEmptyFirstSheet -> smsWorksheet()
            includeCdrSecondSheet -> cdrSheet
            else -> null
        }
        val firstEntryPath = if (rootWorksheetPath) "worksheets/sheet1.xml" else "xl/worksheets/sheet1.xml"
        val secondEntryPath = if (rootWorksheetPath) "worksheets/sheet2.xml" else "xl/worksheets/sheet2.xml"
        val output = java.io.ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun add(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>""")
            add("xl/workbook.xml", workbook)
            if (rels != null) add("xl/_rels/workbook.xml.rels", rels)
            add(firstEntryPath, sheet1)
            if (sheet2 != null) add(secondEntryPath, sheet2)
        }
        return output.toByteArray()
    }

    private fun writeSmsBackupWorkbook(
        file: File,
        includeEmptyFirstSheet: Boolean,
        headerRowNumber: Int = 1,
        messageCount: Int = 36
    ) {
        val sharedStrings = ArrayList<String>()
        val indexes = HashMap<String, Int>()
        fun shared(value: String): Int = indexes.getOrPut(value) {
            sharedStrings += value
            sharedStrings.lastIndex
        }
        fun xml(value: String): String = value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        val headers = listOf("SNo", "Name", "Phone", "Body", "Date", "Type")
        val headerIndexes = headers.map(::shared)
        val preambleIndex = if (headerRowNumber > 1) shared("Brief Message Export") else -1
        val peerIndex = shared("+967771687367")
        val timestampIndex = shared("السبت ١٤/٠٣/٢٠٢٠ at ٠٥:٠٣:٥٧ م")
        val directions = (1..messageCount).map { shared(if (it % 2 == 0) "inbox" else "sent") }
        val names = (1..messageCount).map { shared("جهة اتصال ${it}") }
        val bodies = (1..messageCount).map { shared("رسالة اختبارية ${it}") }

        fun worksheet(dataSheet: Boolean): String {
            if (!dataSheet) {
                return """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1"/><sheetData/></worksheet>"""
            }
            val rows = buildString {
                for (preambleRow in 1 until headerRowNumber) {
                    append("""<row r="$preambleRow"><c r="A$preambleRow" t="s"><v>$preambleIndex</v></c></row>""")
                }
                append("""<row r="$headerRowNumber">""")
                headerIndexes.forEachIndexed { column, index ->
                    append("""<c r="${('A'.code + column).toChar()}$headerRowNumber" t="s"><v>$index</v></c>""")
                }
                append("</row>")
                for (row in 1..messageCount) {
                    val physicalRow = headerRowNumber + row
                    append("""<row r="$physicalRow">""")
                    append("""<c r="A$physicalRow"><v>$row</v></c>""")
                    append("""<c r="B$physicalRow" t="s"><v>${names[row - 1]}</v></c>""")
                    append("""<c r="C$physicalRow" t="s"><v>$peerIndex</v></c>""")
                    append("""<c r="D$physicalRow" t="s"><v>${bodies[row - 1]}</v></c>""")
                    append("""<c r="E$physicalRow" t="s"><v>$timestampIndex</v></c>""")
                    append("""<c r="F$physicalRow" t="s"><v>${directions[row - 1]}</v></c>""")
                    append("</row>")
                }
            }
            return """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1:F${headerRowNumber + messageCount}"/><sheetData>$rows</sheetData></worksheet>"""
        }

        val workbookSheets = if (includeEmptyFirstSheet) {
            """<sheet name="Sheet1" sheetId="1" r:id="rId1"/><sheet name="SMS Backup" sheetId="2" r:id="rId2"/>"""
        } else {
            """<sheet name="SMS Backup" sheetId="1" r:id="rId1"/>"""
        }
        val relationships = if (includeEmptyFirstSheet) {
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>"""
        } else {
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>"""
        }
        val sharedStringsXml = buildString {
            val sharedStringUseCount = headers.size + messageCount * 5 + (headerRowNumber - 1).coerceAtLeast(0)
            append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="$sharedStringUseCount" uniqueCount="${sharedStrings.size}">""")
            sharedStrings.forEach { append("<si><t xml:space=\"preserve\">${xml(it)}</t></si>") }
            append("</sst>")
        }

        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            fun addEntry(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            addEntry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>"""
            )
            addEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
            )
            // Match the uploaded package ordering: workbook relationships precede workbook.xml.
            addEntry(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$relationships</Relationships>"""
            )
            addEntry("xl/sharedStrings.xml", sharedStringsXml)
            addEntry(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>$workbookSheets</sheets></workbook>"""
            )
            addEntry(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"/>"""
            )
            if (includeEmptyFirstSheet) {
                addEntry("xl/worksheets/sheet1.xml", worksheet(dataSheet = false))
                addEntry("xl/worksheets/sheet2.xml", worksheet(dataSheet = true))
            } else {
                addEntry("xl/worksheets/sheet1.xml", worksheet(dataSheet = true))
            }
        }
    }

    private fun writeWorkbook(file: File, fixture: Fixture) {
        val sharedStrings = ArrayList<String>(fixture.uniqueStrings)
        val indexes = HashMap<String, Int>(fixture.uniqueStrings * 2)

        fun shared(value: String): Int = indexes.getOrPut(value) {
            sharedStrings += value
            sharedStrings.lastIndex
        }

        val headerIndexes = listOf("SNo", "Name", "Phone", "Body", "Date", "Type").map(::shared)
        val phoneIndex = shared("+967712345678")
        val dateIndex = shared("2024-01-31 10:00:00")
        val inboxIndex = shared("Inbox")
        val sentIndex = shared("Sent")
        val additionalUniqueNames = (fixture.uniqueStrings - fixture.messages - sharedStrings.size)
            .coerceAtLeast(0)
        val uniqueNameCount = minOf(fixture.messages, additionalUniqueNames)
        val nameIndexes = (1..fixture.messages).map { row ->
            shared(if (row <= uniqueNameCount) "Peer $row" else "Peer 1")
        }
        val bodyIndexes = (1..fixture.messages).map { row -> shared("Unique message $row " + "x".repeat(60)) }

        // Preserve the source exports' actual unique-string table sizes. Unreferenced
        // tail strings are intentionally retained in the XLSX package and remain within
        // the bounded 8 MiB shared-string budget.
        while (sharedStrings.size < fixture.uniqueStrings) {
            shared("unused shared value ${sharedStrings.size}")
        }
        require(sharedStrings.size == fixture.uniqueStrings) {
            "Unexpected fixture shared-string count: ${sharedStrings.size}."
        }

        fun xml(value: String): String = value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        val sharedStringsXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${6 + fixture.messages * 5}" uniqueCount="${sharedStrings.size}">""")
            sharedStrings.forEach { value ->
                append("<si><t>${xml(value)}</t></si>")
            }
            append("</sst>")
        }
        val worksheetXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1"/><sheetData>""")
            append("""<row r="1">""")
            headerIndexes.forEachIndexed { column, index ->
                append("""<c r="${('A'.code + column).toChar()}1" t="s"><v>$index</v></c>""")
            }
            append("</row>")
            for (row in 1..fixture.messages) {
                val physicalRow = row + 1
                val typeIndex = if (row % 2 == 0) inboxIndex else sentIndex
                append("""<row r="$physicalRow">""")
                append("""<c r="A$physicalRow"><v>$row</v></c>""")
                append("""<c r="B$physicalRow" t="s"><v>${nameIndexes[row - 1]}</v></c>""")
                append("""<c r="C$physicalRow" t="s"><v>$phoneIndex</v></c>""")
                append("""<c r="D$physicalRow" t="s"><v>${bodyIndexes[row - 1]}</v></c>""")
                append("""<c r="E$physicalRow" t="s"><v>$dateIndex</v></c>""")
                append("""<c r="F$physicalRow" t="s"><v>$typeIndex</v></c>""")
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }

        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            fun addEntry(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            // This is the entry order of the supplied XLSX files: sharedStrings.xml
            // appears before workbook.xml, so a SAF stream must retain the table prefix.
            addEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
            )
            addEntry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>"""
            )
            addEntry(
                "docProps/app.xml",
                """<?xml version="1.0" encoding="UTF-8"?><Properties/>"""
            )
            addEntry(
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8"?><coreProperties/>"""
            )
            addEntry("xl/sharedStrings.xml", sharedStringsXml)
            addEntry(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"/>"""
            )
            addEntry(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="SMS Backup" sheetId="1" r:id="rId3"/></sheets></workbook>"""
            )
            addEntry(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>"""
            )
            addEntry("xl/worksheets/sheet1.xml", worksheetXml)
        }
    }
}
