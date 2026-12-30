package com.example

import com.example.domain.sms.SmsArchivePrecheck
import com.example.domain.sms.SmsSafStagingCopy
import com.example.domain.sms.SmsProgressInputStream
import com.example.ui.viewmodel.SmsArchiveStagingByteBudget
import com.example.ui.viewmodel.SmsArchiveAcceptedPreviewSlots
import com.example.ui.viewmodel.withInputClosedOnCancellation
import com.example.ui.viewmodel.calculateSmsStagingBudgetLimitBytes
import com.example.ui.viewmodel.resolveSmsArchiveProgressDisplay
import com.example.ui.viewmodel.isSmsFolderCandidateMetadataSupported
import com.example.domain.sms.SmsArchiveImportTask
import com.example.domain.sms.SmsArchiveImportTaskJournal
import com.example.domain.sms.SmsArchiveMonotonicProgress
import com.example.domain.sms.SmsArchiveProgressSnapshot
import com.example.domain.sms.SmsTemplatePeek
import com.example.domain.sms.SmsTemplatePeekResult
import com.example.domain.sms.SmsStreamingReaderFactory
import com.example.domain.sms.SmsRawSpreadsheetRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmsArchivePrecheckTests {

    @Test
    fun zipInflaterMakesProgressWhenSafSourceBulkReadsReturnZero() {
        val expected = "six-column xlsx zip worksheet".toByteArray(Charsets.UTF_8)
        val compressed = ByteArrayOutputStream()
        ZipOutputStream(compressed).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(expected)
            zip.closeEntry()
        }
        val sourceBytes = compressed.toByteArray()
        val transientZeroBulkSource = object : InputStream() {
            private var position = 0
            private var returnedTransientZero = false

            override fun read(): Int =
                throw AssertionError("The SAF ZIP peek must not fall back to one-byte reads.")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!returnedTransientZero) {
                    returnedTransientZero = true
                    return 0
                }
                if (position >= sourceBytes.size) return -1
                val count = minOf(length, sourceBytes.size - position)
                sourceBytes.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }
        }

        ZipInputStream(SmsProgressInputStream(transientZeroBulkSource)).use { zip ->
            assertEquals("xl/worksheets/sheet1.xml", zip.nextEntry?.name)
            assertEquals(expected.toList(), zip.readBytes().toList())
        }
    }

    @Test
    fun transientZeroBulkReadsRetryTheFullBufferWithoutOneByteFallback() {
        val expected = "small SAF workbook".toByteArray(Charsets.UTF_8)
        val source = object : InputStream() {
            private var position = 0
            var zeroBulkReads = 0
            var singleByteReads = 0

            override fun read(): Int {
                singleByteReads++
                return if (position >= expected.size) -1 else expected[position++].toInt() and 0xff
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (zeroBulkReads < 2) {
                    zeroBulkReads++
                    return 0
                }
                if (position >= expected.size) return -1
                val count = minOf(length, expected.size - position)
                expected.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }
        }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)

        while (true) {
            val count = SmsArchivePrecheck.readChunkWithProgress(source, buffer)
            if (count < 0) break
            assertTrue("Every successful copy iteration must consume at least one byte.", count > 0)
            output.write(buffer, 0, count)
        }

        assertEquals(expected.toList(), output.toByteArray().toList())
        assertEquals("Transient zero reads should be retried as full-buffer reads.", 2, source.zeroBulkReads)
        assertEquals("A transient zero must never trigger a one-byte fallback.", 0, source.singleByteReads)
    }

    @Test
    fun repeatedZeroBulkReadsFailFastInsteadOfCopyingOneByteAtATime() {
        val source = object : InputStream() {
            var zeroBulkReads = 0
            var singleByteReads = 0

            override fun read(): Int {
                singleByteReads++
                return 0x41
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                zeroBulkReads++
                return 0
            }
        }

        var failed = false
        try {
            SmsArchivePrecheck.readChunkWithProgress(source, ByteArray(64 * 1024))
        } catch (_: IOException) {
            failed = true
        }

        assertTrue("A broken SAF source must fail after a bounded number of full-buffer retries.", failed)
        assertEquals(8, source.zeroBulkReads)
        assertEquals("Persistent zero bulk reads must not degrade into repeated one-byte reads.", 0, source.singleByteReads)
    }

    @Test
    fun matchedPeekSnapshotIsReusableWithoutOpeningAnotherWorkbookReader() {
        val sample = listOf(
            SmsRawSpreadsheetRow("Messages", 1L, listOf("SNo", "Name", "Phone", "Body", "Date", "Type")),
            SmsRawSpreadsheetRow("Messages", 2L, listOf("1", "Peer", "+967712345678", "Hello", "2024-01-31 10:00:00", "Inbox"))
        )
        val inspection = com.example.domain.sms.SmsTemplatePeekInspection(
            result = SmsTemplatePeekResult.MATCH,
            sheetName = "Messages",
            sampleRows = sample,
            sheetEntryPath = "xl/worksheets/sheet1.xml"
        )

        assertEquals(
            Triple("Messages", "xl/worksheets/sheet1.xml", sample),
            SmsArchivePrecheck.matchedPreviewSample(inspection)
        )
        assertNull(
            SmsArchivePrecheck.matchedPreviewSample(
                inspection.copy(result = SmsTemplatePeekResult.NO_MATCH)
            )
        )
        assertNull(
            SmsArchivePrecheck.matchedPreviewSample(inspection.copy(sampleRows = emptyList()))
        )
    }


    @Test
    fun nineteenFileFolderRejectsDefiniteNonSmsAndDefersAmbiguousMultiSheetBooks() {
        val trailingPayload = ByteArray(256 * 1024).also { java.util.Random(41L).nextBytes(it) }
        val nonMatchingSingleSheet = workbookWithLargeTrailingEntry(
            workbookXml = """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Contacts" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            worksheet = nonSmsWorksheet(),
            trailingPayload = trailingPayload
        )
        val multiSheetWorkbook = workbookWithLargeTrailingEntry(
            workbookXml = """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/><sheet name="Other" sheetId="2" r:id="rId2"/></sheets></workbook>""",
            worksheet = strictTemplateWorksheet(),
            trailingPayload = trailingPayload
        )
        val directory = java.nio.file.Files.createTempDirectory("sms-small-folder-19").toFile()
        try {
            repeat(16) { index ->
                if (index < 8) {
                    File(directory, "multi-sheet-" + index + ".xlsx").writeBytes(multiSheetWorkbook)
                } else {
                    File(directory, "non-sms-" + index + ".xlsx").writeBytes(nonMatchingSingleSheet)
                }
            }
            repeat(3) { index ->
                File(directory, "sms-" + index + ".xlsx").writeBytes(
                    workbookWithWorksheet(strictTemplateWorksheet())
                )
            }

            val files = directory.listFiles().orEmpty().sortedBy { it.name }
            assertEquals("The fixture must represent the reported 19-file folder.", 19, files.size)

            val startedNanos = System.nanoTime()
            files.filter { it.name.startsWith("non-sms-") }.forEach { file ->
                var bytesRead = 0L
                val counted = object : FilterInputStream(java.io.FileInputStream(file)) {
                    override fun read(): Int {
                        val value = super.read()
                        if (value >= 0) bytesRead++
                        return value
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        val count = super.read(buffer, offset, length)
                        if (count > 0) bytesRead += count
                        return count
                    }
                }
                assertEquals(
                    "Definitely non-SMS single-sheet exports must be rejected before staging: " + file.name,
                    SmsTemplatePeekResult.NO_MATCH,
                    SmsTemplatePeek.inspect(file.name, counted)
                )
                assertTrue(
                    "The bounded precheck must leave the large ZIP remainder unread (read=" + bytesRead + " total=" + file.length() + ").",
                    bytesRead < file.length() - trailingPayload.size / 2
                )
            }

            files.filter { it.name.startsWith("multi-sheet-") }.forEach { file ->
                var bytesRead = 0L
                val counted = object : FilterInputStream(java.io.FileInputStream(file)) {
                    override fun read(): Int {
                        val value = super.read()
                        if (value >= 0) bytesRead++
                        return value
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        val count = super.read(buffer, offset, length)
                        if (count > 0) bytesRead += count
                        return count
                    }
                }
                assertEquals(
                    "Ambiguous multi-sheet workbooks must be deferred to relationship-aware inspection.",
                    SmsTemplatePeekResult.INDETERMINATE,
                    SmsTemplatePeek.inspect(file.name, counted)
                )
                assertTrue(
                    "Multi-sheet precheck must still stop before the large ZIP remainder.",
                    bytesRead < file.length() - trailingPayload.size / 2
                )
                val staged = File(directory, "staged-" + file.name).also {
                    file.copyTo(it, overwrite = true)
                }
                assertEquals(
                    "A missing secondary worksheet relationship must never create a false SMS match.",
                    SmsTemplatePeekResult.INDETERMINATE,
                    SmsTemplatePeek.inspect(staged.name, staged)
                )
                staged.delete()
            }

            files.filter { it.name.startsWith("sms-") }.forEach { file ->
                java.io.FileInputStream(file).use { input ->
                    assertEquals(
                        "All three approved SMS workbooks must pass the strict gate.",
                        SmsTemplatePeekResult.MATCH,
                        SmsTemplatePeek.inspect(file.name, input)
                    )
                }
            }

            val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
            assertTrue(
                "The 19-file folder precheck should complete in less than one second (actual=" + elapsedMs + "ms).",
                elapsedMs < 1_000L
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun safStreamPeekSkipsOnlyStandardOfficePreambleBeforeWorkbookXml() {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            addEntry(zip, "[Content_Types].xml", """<?xml version="1.0"?><Types/>""")
            addEntry(zip, "_rels/.rels", """<?xml version="1.0"?><Relationships/>""")
            addEntry(zip, "docProps/app.xml", """<?xml version="1.0"?><Properties/>""")
            addEntry(zip, "docProps/core.xml", """<?xml version="1.0"?><coreProperties/>""")
            addEntry(
                zip,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
            )
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
            )
            addEntry(zip, "xl/worksheets/sheet1.xml", strictTemplateWorksheet())
        }

        assertEquals(
            "A normal Office ZIP metadata preamble must not cause the SAF strict template gate to reject a valid SMS workbook.",
            SmsTemplatePeekResult.MATCH,
            SmsTemplatePeek.inspect("valid-sms.xlsx", ByteArrayInputStream(output.toByteArray()))
        )
    }

    @Test
    fun safStreamClassifiesSharedStringsAboveThePreviousThousandEntryLimit() {
        val headersAndRows = listOf(
            "Sends", "Receives", "DateSend", "DateReceive", "Messages",
            "771234567", "712345678", "2022-04-03", "2022-04-03", "مرحبا"
        )
        val largeSmsStrings = sharedStringsXml(headersAndRows + List(1_000) { "unused-$it" })
        val largeNonSmsStrings = sharedStringsXml(
            listOf("Contact Name", "Mobile Number", "Email", "Address") +
                List(1_000) { "contact-value-$it" }
        )

        val largeSmsWorkbook = workbookWithSharedStrings(
            worksheet = sharedStringSmsWorksheet(),
            sharedStrings = largeSmsStrings,
            stringsBeforeWorksheet = true
        )
        val nonSmsWorkbook = workbookWithSharedStrings(
            worksheet = nonSmsWorksheet(),
            sharedStrings = largeNonSmsStrings,
            stringsBeforeWorksheet = true
        )
        val trailingStringsWorkbook = workbookWithSharedStrings(
            worksheet = sharedStringSmsWorksheet(),
            sharedStrings = sharedStringsXml(headersAndRows),
            stringsBeforeWorksheet = false
        )

        assertEquals(
            "The bounded SAF stream must classify a 1,010-entry shared-string table that is within the new count and byte limits.",
            SmsTemplatePeekResult.MATCH,
            SmsTemplatePeek.inspect("large-sms.xlsx", ByteArrayInputStream(largeSmsWorkbook))
        )
        val nonSmsWithSmsWordsInSharedStrings = workbookWithSharedStrings(
            worksheet = nonSmsWorksheet(),
            sharedStrings = largeSmsStrings,
            stringsBeforeWorksheet = true
        )
        assertEquals(
            "SMS-like strings in the SST must not override a worksheet whose actual columns are not an approved SMS template.",
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("false-positive-sst.xlsx", ByteArrayInputStream(nonSmsWithSmsWordsInSharedStrings))
        )
        assertEquals(
            "Contact-named workbooks are rejected before reading their shared strings.",
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("large-contacts.xlsx", ByteArrayInputStream(nonSmsWorkbook))
        )
        assertEquals(
            "A worksheet whose sharedStrings entry follows it is preserved for the strict seekable check.",
            SmsTemplatePeekResult.INDETERMINATE,
            SmsTemplatePeek.inspect("trailing-strings-sms.xlsx", ByteArrayInputStream(trailingStringsWorkbook))
        )

        val preWorkbookStrings = workbookWithSharedStringsBeforeWorkbook(
            worksheet = sharedStringSmsWorksheet(),
            sharedStrings = sharedStringsXml(headersAndRows)
        )
        assertEquals(
            "A valid SMS workbook may place sharedStrings.xml before workbook.xml in ZIP entry order.",
            SmsTemplatePeekResult.MATCH,
            SmsTemplatePeek.inspect("pre-workbook-strings.xlsx", ByteArrayInputStream(preWorkbookStrings))
        )

        val directory = java.nio.file.Files.createTempDirectory("sms-shared-string-strict").toFile()
        try {
            val largeFile = directory.resolve("large-sms.xlsx")
            largeFile.writeBytes(largeSmsWorkbook)
            assertEquals(
                SmsTemplatePeekResult.MATCH,
                SmsTemplatePeek.inspectWithSnapshot(largeFile.name, largeFile).result
            )

            val trailingFile = directory.resolve("trailing-strings-sms.xlsx")
            trailingFile.writeBytes(trailingStringsWorkbook)
            assertEquals(
                SmsTemplatePeekResult.MATCH,
                SmsTemplatePeek.inspectWithSnapshot(trailingFile.name, trailingFile).result
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun workbookWithSharedStringsBeforeWorkbook(
        worksheet: String,
        sharedStrings: String
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            addEntry(zip, "[Content_Types].xml", """<?xml version="1.0"?><Types/>""")
            addEntry(zip, "_rels/.rels", """<?xml version="1.0"?><Relationships/>""")
            addEntry(zip, "xl/sharedStrings.xml", sharedStrings)
            addEntry(
                zip,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
            )
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
            )
            addEntry(zip, "xl/worksheets/sheet1.xml", worksheet)
        }
        return output.toByteArray()
    }

    private fun sharedStringSmsWorksheet(): String =
        """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>
        <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c><c r="E1" t="s"><v>4</v></c></row>
        <row r="2"><c r="A2" t="s"><v>5</v></c><c r="B2" t="s"><v>6</v></c><c r="C2" t="s"><v>7</v></c><c r="D2" t="s"><v>8</v></c><c r="E2" t="s"><v>9</v></c></row>
        </sheetData></worksheet>""".trimIndent()

    private fun sharedStringsXml(values: List<String>): String {
        val entries = values.joinToString("") { "<si><t>$it</t></si>" }
        return """<?xml version="1.0" encoding="UTF-8"?><sst>$entries</sst>"""
    }

    private fun workbookWithSharedStrings(
        worksheet: String,
        sharedStrings: String,
        stringsBeforeWorksheet: Boolean
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            addEntry(
                zip,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
            )
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
            )
            if (stringsBeforeWorksheet) addEntry(zip, "xl/sharedStrings.xml", sharedStrings)
            addEntry(zip, "xl/worksheets/sheet1.xml", worksheet)
            if (!stringsBeforeWorksheet) addEntry(zip, "xl/sharedStrings.xml", sharedStrings)
        }
        return output.toByteArray()
    }

    @Test
    fun safSharedStringStreamAcceptsSharedStringTablesAboveThePrevious512KiBLimit() {
        val random = java.util.Random(20261227L)
        val values = buildList {
            add("Sends")
            add("Receives")
            add("DateSend")
            add("DateReceive")
            add("Messages")
            repeat(2_000) {
                val bytes = ByteArray(512)
                random.nextBytes(bytes)
                add(android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
            }
        }
        val sharedXml = sharedStringsXml(values)
        val workbook = workbookWithSharedStringsBeforeWorkbook(
            worksheet = sharedStringSmsWorksheet(),
            sharedStrings = sharedXml
        )
        var bytesRead = 0L
        val counted = object : FilterInputStream(ByteArrayInputStream(workbook)) {
            override fun read(): Int {
                val value = super.read()
                if (value >= 0) bytesRead++
                return value
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, length)
                if (count > 0) bytesRead += count.toLong()
                return count
            }
        }

        assertEquals(
            "The bounded SAF peek must resolve a shared-string prefix above the old 512 KiB limit when it fits the new 2 MiB budget.",
            SmsTemplatePeekResult.MATCH,
            SmsTemplatePeek.inspect("large-shared-strings.xlsx", counted)
        )
        assertTrue("SAF precheck must remain within the new 2 MiB bound (read=${bytesRead}).", bytesRead <= 2L * 1024L * 1024L)
        assertTrue("The bounded peek must stop after the approved worksheet sample, not drain the full ZIP.", bytesRead < workbook.size.toLong())
    }

    @Test
    fun safFolderMetadataRejectsUnsupportedAndImpossibleSizesBeforeOpeningStreams() {
        assertTrue(isSmsFolderCandidateMetadataSupported("messages.xlsx", 1024L))
        assertTrue(isSmsFolderCandidateMetadataSupported("messages.xlsm", 1024L))
        assertTrue(isSmsFolderCandidateMetadataSupported("messages.xlsx", -1L))
        assertFalse(isSmsFolderCandidateMetadataSupported("messages.txt", 1024L))
        assertFalse(isSmsFolderCandidateMetadataSupported("messages.xlsx", 0L))
        assertFalse(isSmsFolderCandidateMetadataSupported("messages.xlsx", 5L * 1024L * 1024L * 1024L))
        assertFalse(isSmsFolderCandidateMetadataSupported("messages.xls", 16L * 1024L * 1024L))
    }

    private fun workbookWithLargeTrailingEntry(
        workbookXml: String,
        worksheet: String,
        trailingPayload: ByteArray
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            addEntry(zip, "xl/workbook.xml", workbookXml)
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Target="worksheets/sheet2.xml"/></Relationships>"""
            )
            addEntry(zip, "xl/worksheets/sheet1.xml", worksheet)
            zip.putNextEntry(ZipEntry("custom/trailing.bin"))
            zip.write(trailingPayload)
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    @Test
    fun cancellingSafReadClosesTheBlockedInputStreamImmediately() = runBlocking {
        val closed = CountDownLatch(1)
        val enteredRead = CountDownLatch(1)
        val blockingInput = object : InputStream() {
            @Volatile private var isClosed = false

            override fun read(): Int {
                enteredRead.countDown()
                while (!isClosed) {
                    try {
                        closed.await(25, TimeUnit.MILLISECONDS)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("Read interrupted.", interrupted)
                    }
                }
                return -1
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = read()

            override fun close() {
                isClosed = true
                closed.countDown()
            }
        }

        val reader = launch(Dispatchers.IO) {
            withInputClosedOnCancellation(blockingInput) {
                blockingInput.read()
            }
        }
        assertTrue("The provider stream should enter its blocking read.", enteredRead.await(2, TimeUnit.SECONDS))
        reader.cancelAndJoin()
        assertTrue(
            "Cancellation must close the source stream so the provider read can unblock.",
            closed.await(2, TimeUnit.SECONDS)
        )
    }

    @Test
    fun terminalBatchFailureIsPersistedAsPausedAndNeverAutoRequeued() {
        val context = RuntimeEnvironment.getApplication()
        val journal = SmsArchiveImportTaskJournal(context)
        val task = SmsArchiveImportTask(
            taskId = "paused-task-test",
            archiveId = 1L,
            fileName = "messages.xlsx",
            stagedFilePath = context.cacheDir.resolve("paused-messages.xlsx").absolutePath,
            contentHash = "test-hash",
            mappingsJson = "[]",
            batchId = "paused-batch-test"
        )
        journal.saveBatch(listOf(task))
        assertEquals(listOf("paused-batch-test"), journal.getPendingBatchIds())

        journal.pauseBatch("paused-batch-test", "messages.xlsx: injected read failure")

        val recoveredJournal = SmsArchiveImportTaskJournal(context)
        assertTrue(recoveredJournal.getPendingBatchIds().isEmpty())
        assertEquals(listOf("paused-batch-test"), recoveredJournal.getPausedBatchIds())
        val manifest = recoveredJournal.getBatchManifest("paused-batch-test")
        assertEquals(false, manifest?.isComplete)
        assertEquals("messages.xlsx: injected read failure", manifest?.pausedFailure)
        assertEquals("paused-task-test", recoveredJournal.get("paused-task-test")?.taskId)
    }

    @Test
    fun batchProgressUsesOneStableUnitFromTheFirstUpdate() {
        val beforeAnyFileCompletes = resolveSmsArchiveProgressDisplay(
            batchIndex = 0,
            batchCount = 500,
            processedRows = 12_000L,
            fallbackTotal = 500L
        )
        assertEquals(0L, beforeAnyFileCompletes.done)
        assertEquals(500L, beforeAnyFileCompletes.total)
        assertTrue(beforeAnyFileCompletes.isFileCount)

        val afterOneFileCompletes = resolveSmsArchiveProgressDisplay(
            batchIndex = 1,
            batchCount = 500,
            processedRows = 24_000L,
            fallbackTotal = 500L
        )
        assertEquals(1L, afterOneFileCompletes.done)
        assertEquals(beforeAnyFileCompletes.total, afterOneFileCompletes.total)
        assertEquals(beforeAnyFileCompletes.isFileCount, afterOneFileCompletes.isFileCount)

        val beforeFirstWorkerCheckpoint = resolveSmsArchiveProgressDisplay(
            batchIndex = 0,
            batchCount = 0,
            processedRows = 0L,
            fallbackTotal = 500L,
            fallbackIsFileCount = true
        )
        assertEquals(0L, beforeFirstWorkerCheckpoint.done)
        assertEquals(500L, beforeFirstWorkerCheckpoint.total)
        assertTrue(beforeFirstWorkerCheckpoint.isFileCount)

        val singleFileProgress = resolveSmsArchiveProgressDisplay(
            batchIndex = 0,
            batchCount = 0,
            processedRows = 375L,
            fallbackTotal = 0L
        )
        assertEquals(375L, singleFileProgress.done)
        assertEquals(0L, singleFileProgress.total)
        assertFalse(singleFileProgress.isFileCount)
    }

    @Test
    fun rejectsNonTemplateDelimitedFileBeforeStagingOrHashing() = runBlocking {
        val contactsCsv = "Full Name,Mobile1,Mobile2,Email\nAhmed,771234567,712345678,ahmed@example.com"
        val peek = SmsTemplatePeek.inspect(
            "contacts.csv",
            ByteArrayInputStream(contactsCsv.toByteArray(Charsets.UTF_8))
        )
        assertEquals(SmsTemplatePeekResult.NO_MATCH, peek)

        var stagedCopies = 0
        var digestInitializations = 0
        val preview = SmsArchivePrecheck.stageIfAccepted(
            peek = { peek },
            stage = {
                stagedCopies++
                digestInitializations++
                "staged"
            }
        )

        assertNull(preview)
        assertEquals("A rejected workbook must never be copied to staging.", 0, stagedCopies)
        assertEquals("A rejected workbook must never initialize SHA-256.", 0, digestInitializations)
    }

    @Test
    fun xlsxStreamPeekBoundsCombinedCellTextWithinOneRow() {
        val cellText = "x".repeat(900_000)
        val cells = buildString {
            repeat(3) { column ->
                val letter = ('A'.code + column).toChar()
                append("""<c r="$letter" t="inlineStr"><is><t>""")
                append(cellText)
                append("</t></is></c>")
            }
        }
        val worksheet = """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData><row r="1">$cells</row></sheetData></worksheet>"""
        val peek = SmsTemplatePeek.inspect(
            "messages.xlsx",
            ByteArrayInputStream(workbookWithWorksheet(worksheet))
        )
        assertEquals(
            "An oversized uncertain row must take the safe full-inspection fallback, not exceed the peek heap budget.",
            SmsTemplatePeekResult.INDETERMINATE,
            peek
        )
    }

    @Test
    fun xlsxPrecheckNeverExpandsDocumentTypeEntitiesIntoApprovedSmsHeaders() {
        val worksheet = """<?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE worksheet [
                <!ENTITY h1 "Sends">
                <!ENTITY h2 "Receives">
                <!ENTITY h3 "DateSend">
                <!ENTITY h4 "DateReceive">
                <!ENTITY h5 "Messages">
            ]>
            <worksheet><sheetData>
              <row r="1">
                <c r="A1" t="inlineStr"><is><t>&h1;</t></is></c>
                <c r="B1" t="inlineStr"><is><t>&h2;</t></is></c>
                <c r="C1" t="inlineStr"><is><t>&h3;</t></is></c>
                <c r="D1" t="inlineStr"><is><t>&h4;</t></is></c>
                <c r="E1" t="inlineStr"><is><t>&h5;</t></is></c>
              </row>
              <row r="2">
                <c r="A2" t="inlineStr"><is><t>771234567</t></is></c>
                <c r="B2" t="inlineStr"><is><t>712345678</t></is></c>
                <c r="C2" t="inlineStr"><is><t>2022-04-03</t></is></c>
                <c r="D2" t="inlineStr"><is><t>2022-04-03</t></is></c>
                <c r="E2" t="inlineStr"><is><t>مرحبا</t></is></c>
              </row>
            </sheetData></worksheet>""".trimIndent()

        assertEquals(
            "DOCTYPE entities must not be expanded into a valid-looking allowlisted SMS schema.",
            SmsTemplatePeekResult.INDETERMINATE,
            SmsTemplatePeek.inspect("malicious.xlsx", ByteArrayInputStream(workbookWithWorksheet(worksheet)))
        )
    }

    @Test
    fun rejectsGenericArabicFourColumnSchemaOutsideApprovedTemplates() {
        val csv = "من,إلى,المضمون,التاريخ\n712345678,771234567,رسالة,2026-12-01"
        assertEquals(
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("generic.csv", ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        )
        val stagedRows = listOf(
            SmsRawSpreadsheetRow("Messages", 1L, listOf("من", "إلى", "المضمون", "التاريخ")),
            SmsRawSpreadsheetRow("Messages", 2L, listOf("712345678", "771234567", "رسالة", "2026-12-01"))
        )
        assertFalse(
            "An indeterminate source must not become an accepted generic SMS workbook after staging.",
            SmsTemplatePeek.matchesStrictSmsTemplate("generic.xlsx", stagedRows)
        )
    }

    @Test
    fun stagingByteBudgetNeverReservesBeyondItsLimitAndReleasesFailedCopies() {
        val budget = SmsArchiveStagingByteBudget(100L)
        assertTrue(budget.tryReserve(60L))
        assertFalse(budget.tryReserve(50L))
        budget.release(20L)
        assertTrue(budget.tryReserve(40L))
        assertFalse(budget.tryReserve(21L))
        budget.release(80L)
        assertTrue(budget.tryReserve(100L))
    }

    @Test
    fun acceptedPreviewSlotsEnforceThe500FileCapUnderConcurrentPrechecks() {
        val capacity = 500
        val slots = SmsArchiveAcceptedPreviewSlots(capacity)
        val pool = Executors.newFixedThreadPool(16)
        val start = CountDownLatch(1)
        try {
            val attempts = (0 until 1_000).map {
                pool.submit<Boolean> {
                    start.await()
                    slots.tryReserve()
                }
            }
            start.countDown()
            val accepted = attempts.count { it.get() }
            assertEquals("Concurrent inspection must never reserve more than the configured cap.", capacity, accepted)
            repeat(capacity) { slots.release() }
            assertTrue("A released slot must be available for the next accepted file.", slots.tryReserve())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun stagingBudgetUsesAllocatableBytesWithSafetyReserveAndHardBatchCap() {
        val safetyReserve = 256L * 1024L * 1024L
        val maxBatchBytes = 4L * 1024L * 1024L * 1024L

        assertEquals(0L, calculateSmsStagingBudgetLimitBytes(0L))
        assertEquals(0L, calculateSmsStagingBudgetLimitBytes(safetyReserve))
        assertEquals(1L, calculateSmsStagingBudgetLimitBytes(safetyReserve + 1L))
        assertEquals(
            maxBatchBytes,
            calculateSmsStagingBudgetLimitBytes(safetyReserve + maxBatchBytes)
        )
        assertEquals(maxBatchBytes, calculateSmsStagingBudgetLimitBytes(Long.MAX_VALUE))
        assertEquals(0L, calculateSmsStagingBudgetLimitBytes(Long.MIN_VALUE))
    }

    @Test
    fun rejectsSingleSheetContactXlsxFromSourceStreamWithoutStaging() = runBlocking {
        val bytes = workbookWithWorksheet(nonSmsWorksheet())
        val peek = SmsTemplatePeek.inspect("contacts.xlsx", ByteArrayInputStream(bytes))
        assertEquals(SmsTemplatePeekResult.NO_MATCH, peek)
        val stageCount = AtomicInteger(0)
        val staged = SmsArchivePrecheck.stageIfAccepted(
            peek = { peek },
            stage = { stageCount.incrementAndGet() }
        )
        assertNull(staged)
        assertEquals(0, stageCount.get())
    }

    @Test
    fun safStreamAcceptsHeaderAtRow200ButRejectsRow201() {
        fun cell(column: Char, row: Int, value: String): String =
            "<c r=\"" + column + row + "\" t=\"inlineStr\"><is><t>" + value + "</t></is></c>"

        fun worksheet(headerRow: Int): String {
            val preamble = (1 until headerRow).joinToString("") { row ->
                "<row r=\"" + row + "\">" + cell('A', row, "Report preamble") + "</row>"
            }
            val header = listOf("Sends", "Receives", "DateSend", "DateReceive", "Messages")
                .mapIndexed { index, value -> cell(('A'.code + index).toChar(), headerRow, value) }
                .joinToString("")
            val data = (headerRow + 1..headerRow + 5).joinToString("") { row ->
                "<row r=\"" + row + "\">" +
                    cell('A', row, "771234567") +
                    cell('B', row, "712345678") +
                    cell('C', row, "2022-04-03") +
                    cell('D', row, "2022-04-03") +
                    cell('E', row, "Message " + row) +
                    "</row>"
            }
            return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet><sheetData>" +
                preamble + "<row r=\"" + headerRow + "\">" + header + "</row>" +
                data + "</sheetData></worksheet>"
        }

        assertEquals(
            "The header at row 200 must pass, with five following data rows available for strict classification.",
            SmsTemplatePeekResult.MATCH,
            SmsTemplatePeek.inspect("header-row-200.xlsx", ByteArrayInputStream(workbookWithWorksheet(worksheet(200))))
        )
        assertEquals(
            "A header first appearing at row 201 is outside the 200-row SAF precheck window and must be rejected without staging.",
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("header-row-201.xlsx", ByteArrayInputStream(workbookWithWorksheet(worksheet(201))))
        )
    }

    @Test
    fun xlsxHeaderWithinFirst200RowsMatchesOnSafStream() {
        val rows = buildString {
            repeat(15) { row ->
                append("""<row r="${row + 1}"><c r="A${row + 1}" t="inlineStr"><is><t>Report preamble</t></is></c></row>""")
            }
            append("""<row r="16"><c r="A16" t="inlineStr"><is><t>Sends</t></is></c><c r="B16" t="inlineStr"><is><t>Receives</t></is></c><c r="C16" t="inlineStr"><is><t>DateSend</t></is></c><c r="D16" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E16" t="inlineStr"><is><t>Messages</t></is></c></row>""")
            repeat(5) { index ->
                val row = index + 17
                append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>771234567</t></is></c><c r="B$row" t="inlineStr"><is><t>712345678</t></is></c><c r="C$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="D$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="E$row" t="inlineStr"><is><t>مرحبا</t></is></c></row>""")
            }
        }
        assertEquals(
            SmsTemplatePeekResult.MATCH,
            SmsTemplatePeek.inspect("late-header.xlsx", ByteArrayInputStream(workbookWithWorksheet(
                """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$rows</sheetData></worksheet>"""
            )))
        )
    }

    @Test
    fun nonSeekableXlsxPrecheckReturnsIndeterminateForSafeStagingFallback() {
        val bytes = workbookWithWorksheet(
            worksheet = sharedStringWorksheet(),
            sharedStrings = sharedStrings()
        )
        assertEquals(
            SmsTemplatePeekResult.INDETERMINATE,
            SmsTemplatePeek.inspect("export.xlsx", ByteArrayInputStream(bytes))
        )
    }

    @Test
    fun rejectsDelimitedHeaderOutsideFirstTwoHundredPhysicalLines() {
        val csv = buildString {
            repeat(200) { append("Report preamble\n") }
            append("Sends,Receives,DateSend,DateReceive,Messages\n")
            append("771234567,712345678,2022-04-03,2022-04-03,مرحبا\n")
        }
        assertEquals(
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("late-header.csv", ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        )
    }


    @Test
    fun acceptsHeaderOnPhysicalRowSixtyAndReadsFiveFollowingDataRows() {
        val rows = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>""")
            for (row in 1..59) {
                append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>Report preamble</t></is></c></row>""")
            }
            append("""<row r="60"><c r="A60" t="inlineStr"><is><t>Sends</t></is></c><c r="B60" t="inlineStr"><is><t>Receives</t></is></c><c r="C60" t="inlineStr"><is><t>DateSend</t></is></c><c r="D60" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E60" t="inlineStr"><is><t>Messages</t></is></c></row>""")
            for (row in 61..65) {
                append("""<row r="$row"><c r="A$row" t="inlineStr"><is><t>771234567</t></is></c><c r="B$row" t="inlineStr"><is><t>712345678</t></is></c><c r="C$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="D$row" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="E$row" t="inlineStr"><is><t>Message $row</t></is></c></row>""")
            }
            append("</sheetData></worksheet>")
        }
        val file = File.createTempFile("sms-row-60", ".xlsx")
        try {
            file.writeBytes(workbookWithWorksheet(rows))
            assertEquals(
                SmsTemplatePeekResult.MATCH,
                SmsTemplatePeek.inspect("row-60.xlsx", file)
            )
        } finally {
            file.delete()
        }
    }



    @Test
    fun batchProgressHighWaterMarksNeverDecreaseWhenFailedFileCountersAreRolledBack() {
        val reporter = SmsArchiveMonotonicProgress(
            SmsArchiveProgressSnapshot(totalRows = 10, importedRows = 7, duplicateRows = 1)
        )
        val first = reporter.update(
            SmsArchiveProgressSnapshot(
                totalRows = 100,
                importedRows = 70,
                duplicateRows = 10,
                excludedRows = 8,
                invalidRows = 5,
                reviewRows = 4
            )
        )
        val afterRollback = reporter.update(
            SmsArchiveProgressSnapshot(
                totalRows = 12,
                importedRows = 0,
                duplicateRows = 0,
                excludedRows = 0,
                invalidRows = 0,
                reviewRows = 0
            )
        )

        assertEquals(first, afterRollback)
        val afterMoreRows = reporter.update(
            SmsArchiveProgressSnapshot(totalRows = 120, importedRows = 75, duplicateRows = 12)
        )
        assertTrue(afterMoreRows.totalRows >= afterRollback.totalRows)
        assertTrue(afterMoreRows.importedRows >= afterRollback.importedRows)
        assertTrue(afterMoreRows.duplicateRows >= afterRollback.duplicateRows)
        assertTrue(afterMoreRows.excludedRows >= afterRollback.excludedRows)
        assertTrue(afterMoreRows.invalidRows >= afterRollback.invalidRows)
        assertTrue(afterMoreRows.reviewRows >= afterRollback.reviewRows)
    }

    @Test
    fun precheckRejectsCsvAndTsvBeforeReadingTheirContents() {
        val csv = buildString {
            append("Sends,Receives,DateSend,DateReceive,Messages\n")
            for (index in 1..5) {
                append("771234567,712345678,2022-04-03 10:00,2022-04-03 10:01,Message ")
                append(index)
                append('\n')
            }
        }
        val tsv = buildString {
            append("Sends\tReceives\tDateSend\tDateReceive\tMessages\n")
            for (index in 1..5) {
                append("771234567\t712345678\t2022-04-03 10:00\t2022-04-03 10:01\tMessage ")
                append(index)
                append('\n')
            }
        }
        assertEquals(
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("export.csv", ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        )
        assertEquals(
            SmsTemplatePeekResult.NO_MATCH,
            SmsTemplatePeek.inspect("export.tsv", ByteArrayInputStream(tsv.toByteArray(Charsets.UTF_8)))
        )
    }

    @Test
    fun multiSheetWorkbookIsStagedThenRejectedWhenMoreThanOneSheetMatchesSmsTemplate() = runBlocking {
        val bytes = workbookWithTwoSheets(strictTemplateWorksheet(), strictTemplateWorksheet())
        val streamResult = SmsTemplatePeek.inspect("messages.xlsx", ByteArrayInputStream(bytes))
        assertEquals(
            "A non-seekable multi-sheet workbook must be staged for relationship-aware inspection.",
            SmsTemplatePeekResult.INDETERMINATE,
            streamResult
        )

        val directory = java.nio.file.Files.createTempDirectory("sms-multi-sheet-staging").toFile()
        try {
            val source = File(directory, "messages.xlsx").also { it.writeBytes(bytes) }
            assertEquals(
                "The seekable inspector rejects a workbook with two populated SMS sheets rather than merging them.",
                SmsTemplatePeekResult.NO_MATCH,
                SmsTemplatePeek.inspect(source.name, source)
            )

            var stageCalls = 0
            val stagedFile = File(directory, "staged-messages.xlsx")
            val staged = SmsArchivePrecheck.stageIfAccepted(
                peek = { streamResult },
                stage = {
                    stageCalls++
                    source.copyTo(stagedFile, overwrite = true)
                }
            )
            assertEquals(stagedFile, staged)
            assertEquals(1, stageCalls)
            assertEquals(SmsTemplatePeekResult.NO_MATCH, SmsTemplatePeek.inspect(stagedFile.name, stagedFile))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun boundedParallelInspectionReturnsOriginalInputOrder() = runBlocking {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val results = SmsArchivePrecheck.mapOrderedWithLimit(
            items = (0 until 20).toList(),
            maxParallelism = 4
        ) { index ->
            val nowActive = active.incrementAndGet()
            peak.updateAndGet { previous -> maxOf(previous, nowActive) }
            try {
                delay(((20 - index) % 7 + 1) * 4L)
                "file-$index"
            } finally {
                active.decrementAndGet()
            }
        }

        assertEquals((0 until 20).map { "file-$it" }, results)
        assertTrue("The pool should use more than one worker.", peak.get() > 1)
        assertTrue("The pool must never exceed four active inspections.", peak.get() <= 4)
    }

    @Test
    fun fortyNineSafFilesStageAndPreviewWithoutChargingSemaphoreQueueTimeToCopyTimeout() = runBlocking {
        val sourceBytes = workbookWithWorksheet(strictTemplateWorksheet())
        val directory = java.nio.file.Files.createTempDirectory("sms-saf-49-copy").toFile()
        val semaphore = Semaphore(2)
        val activeProviders = AtomicInteger(0)
        val peakProviders = AtomicInteger(0)
        val startedNanos = System.nanoTime()
        try {
            val results = SmsArchivePrecheck.mapOrderedWithLimit(
                items = (0 until 49).toList(),
                maxParallelism = 49,
                dispatcher = Dispatchers.IO
            ) { index ->
                val staged = File(directory, "sms-$index.xlsx")
                val stagedResult = SmsSafStagingCopy.stageAndInspect(
                    semaphore = semaphore,
                    openInputStream = {
                        val active = activeProviders.incrementAndGet()
                        peakProviders.updateAndGet { previous -> maxOf(previous, active) }
                        object : ByteArrayInputStream(sourceBytes) {
                            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                Thread.sleep(8L)
                                return super.read(buffer, offset, length)
                            }

                            override fun close() {
                                try {
                                    super.close()
                                } finally {
                                    activeProviders.decrementAndGet()
                                }
                            }
                        }
                    },
                    destination = staged,
                    maxBytes = sourceBytes.size.toLong(),
                    openTimeoutMs = 2_000L,
                    // The maximum queue wait is intentionally much longer than this deadline.
                    // Every individual stream copy itself remains comfortably below 150 ms.
                    copyTimeoutMs = 150L,
                    inspectStaged = { localFile ->
                        SmsTemplatePeek.inspectWithSnapshot(localFile.name, localFile)
                    }
                )
                val copied = stagedResult.copy
                val preview = stagedResult.inspection
                assertEquals(
                    "Every staged file must be inspected locally and match the strict SMS template.",
                    SmsTemplatePeekResult.MATCH,
                    preview.result
                )
                assertTrue(preview.sampleRows.isNotEmpty())
                Triple(index, copied, preview)
            }

            val totalElapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
            assertEquals("No one of the 49 valid files may be skipped.", 49, results.size)
            assertEquals((0 until 49).toList(), results.map { it.first })
            assertTrue("The provider semaphore must cap open SAF streams at two.", peakProviders.get() <= 2)
            assertTrue("At least one file must wait behind the bounded provider queue.", results.any { it.second.queueWaitMs > 150L })
            assertTrue("Each copy deadline measures only that file's actual copy.", results.all { it.second.copyElapsedMs < 150L })
            assertTrue("All 49 staged copies and local previews should finish within a few seconds (elapsed=$totalElapsedMs ms).", totalElapsedMs < 5_000L)
            assertEquals(0, activeProviders.get())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun boundedParallelInspectionPreservesNullableResults() = runBlocking {
        val results: List<String?> = SmsArchivePrecheck.mapOrderedWithLimit(
            items = listOf(0, 1, 2, 3),
            maxParallelism = 2
        ) { index ->
            if (index % 2 == 0) null else "file-$index"
        }

        assertEquals(listOf(null, "file-1", null, "file-3"), results)
    }

    @Test
    fun sharedStringsBeyondMemoryBudgetSpillToBoundedDiskStoreAndCleanUp() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val cacheDirectory = File(context.cacheDir, "sms-shared-strings-test-${System.nanoTime()}")
        assertTrue(cacheDirectory.mkdirs())
        val file = File.createTempFile("sms-shared-strings-large-", ".xlsx", context.cacheDir)
        val expected = "value-21000-" + "x".repeat(600)
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                addEntry(
                    zip,
                    "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
                )
                addEntry(
                    zip,
                    "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
                )
                zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                zip.write("<sst>".toByteArray(Charsets.UTF_8))
                repeat(21_001) { index ->
                    val value = if (index == 21_000) expected else "value-$index-" + "x".repeat(600)
                    zip.write("<si><t>".toByteArray(Charsets.UTF_8))
                    zip.write(value.toByteArray(Charsets.UTF_8))
                    zip.write("</t></si>".toByteArray(Charsets.UTF_8))
                }
                zip.write("</sst>".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                addEntry(
                    zip,
                    "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData><row r="1"><c r="A1" t="s"><v>21000</v></c></row></sheetData></worksheet>"""
                )
            }

            val reader = SmsStreamingReaderFactory.open(file, cacheDirectory, previewMode = false)
            try {
                val sheet = reader.sheets().single()
                var resolvedValue = ""
                reader.forEachRow(sheet) { row ->
                    resolvedValue = row.cells.singleOrNull().orEmpty()
                    true
                }
                assertEquals(expected, resolvedValue)
                assertTrue(
                    "The over-budget shared-string table must use its disk-backed index.",
                    cacheDirectory.listFiles().orEmpty().any { it.name.startsWith("sms-shared-strings-index-") }
                )
            } finally {
                reader.close()
            }
            assertFalse(
                "Closing the reader must remove both shared-string spill files.",
                cacheDirectory.listFiles().orEmpty().any {
                    it.name.startsWith("sms-shared-strings-index-") ||
                        it.name.startsWith("sms-shared-strings-data-")
                }
            )
        } finally {
            file.delete()
            cacheDirectory.deleteRecursively()
        }
    }

    @Test
    fun fileBackedStrictPeekReturnsWorkbookSheetNameAndReusableSampleRows() {
        val file = File.createTempFile("sms-reusable-peek-", ".xlsx")
        try {
            file.writeBytes(workbookWithWorksheet(strictTemplateWorksheet()))
            val inspection = SmsTemplatePeek.inspectWithSnapshot("messages.xlsx", file)
            assertEquals(SmsTemplatePeekResult.MATCH, inspection.result)
            assertEquals("Messages", inspection.sheetName)
            assertEquals("xl/worksheets/sheet1.xml", inspection.sheetEntryPath)
            assertTrue(inspection.sampleRows.isNotEmpty())
            assertEquals("Sends", inspection.sampleRows.first().cells.first())
            assertTrue(inspection.sampleRows.any { it.cells.contains("مرحبا") })
        } finally {
            file.delete()
        }
    }

    @Test
    fun matchedPeekInvokesTheStagingPassExactlyOnce() = runBlocking {
        val peek = SmsTemplatePeek.inspect(
            "sms.xlsx",
            ByteArrayInputStream(workbookWithWorksheet(strictTemplateWorksheet()))
        )
        assertEquals(SmsTemplatePeekResult.MATCH, peek)

        val copyCount = AtomicInteger(0)
        val staged = SmsArchivePrecheck.stageIfAccepted(
            peek = { peek },
            stage = { copyCount.incrementAndGet() }
        )
        assertEquals(1, staged)
        assertEquals(1, copyCount.get())
    }

    private fun workbookWithTwoSheets(firstWorksheet: String, secondWorksheet: String): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            addEntry(
                zip,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/><sheet name="Other" sheetId="2" r:id="rId2"/></sheets></workbook>"""
            )
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Target="worksheets/sheet2.xml"/></Relationships>"""
            )
            addEntry(zip, "xl/worksheets/sheet1.xml", firstWorksheet)
            addEntry(zip, "xl/worksheets/sheet2.xml", secondWorksheet)
        }
        return output.toByteArray()
    }

    private fun workbookWithWorksheet(
        worksheet: String,
        sharedStrings: String? = null
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            addEntry(
                zip,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Messages" sheetId="1" r:id="rId1"/></sheets></workbook>"""
            )
            addEntry(
                zip,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?><Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>"""
            )
            addEntry(zip, "xl/worksheets/sheet1.xml", worksheet)
            if (sharedStrings != null) addEntry(zip, "xl/sharedStrings.xml", sharedStrings)
        }
        return output.toByteArray()
    }

    private fun strictTemplateWorksheet(): String =
        """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>
        <row r="1"><c r="A1" t="inlineStr"><is><t>Sends</t></is></c><c r="B1" t="inlineStr"><is><t>Receives</t></is></c><c r="C1" t="inlineStr"><is><t>DateSend</t></is></c><c r="D1" t="inlineStr"><is><t>DateReceive</t></is></c><c r="E1" t="inlineStr"><is><t>Messages</t></is></c></row>
        <row r="2"><c r="A2" t="inlineStr"><is><t>771234567</t></is></c><c r="B2" t="inlineStr"><is><t>712345678</t></is></c><c r="C2" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="D2" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="E2" t="inlineStr"><is><t>مرحبا</t></is></c></row>
        </sheetData></worksheet>""".trimIndent()

    private fun nonSmsWorksheet(): String =
        """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>
        <row r="1"><c r="A1" t="inlineStr"><is><t>Full Name</t></is></c><c r="B1" t="inlineStr"><is><t>Mobile1</t></is></c><c r="C1" t="inlineStr"><is><t>Mobile2</t></is></c><c r="D1" t="inlineStr"><is><t>Email</t></is></c></row>
        <row r="2"><c r="A2" t="inlineStr"><is><t>Ahmed</t></is></c><c r="B2" t="inlineStr"><is><t>771234567</t></is></c><c r="C2" t="inlineStr"><is><t>712345678</t></is></c><c r="D2" t="inlineStr"><is><t>test@example.com</t></is></c></row>
        </sheetData></worksheet>""".trimIndent()

    private fun sharedStringWorksheet(): String =
        """<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>
        <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c><c r="E1" t="s"><v>4</v></c></row>
        <row r="2"><c r="A2" t="inlineStr"><is><t>771234567</t></is></c><c r="B2" t="inlineStr"><is><t>712345678</t></is></c><c r="C2" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="D2" t="inlineStr"><is><t>2022-04-03</t></is></c><c r="E2" t="inlineStr"><is><t>مرحبا</t></is></c></row>
        </sheetData></worksheet>""".trimIndent()

    private fun sharedStrings(): String =
        """<?xml version="1.0" encoding="UTF-8"?><sst><si><t>Sends</t></si><si><t>Receives</t></si><si><t>DateSend</t></si><si><t>DateReceive</t></si><si><t>Messages</t></si></sst>"""

    private fun addEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}
