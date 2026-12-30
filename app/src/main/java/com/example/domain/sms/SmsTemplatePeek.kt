package com.example.domain.sms

import android.util.Xml
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Excel-only SMS template gate. Production import stages each SAF document once and calls
 * the file-backed ZipFile inspector; the bounded InputStream overload remains only for
 * isolated stream compatibility tests. Unsupported extensions and contact-named workbooks
 * return NO_MATCH before reading the supplied file or stream.
 */
internal object SmsTemplatePeek {
    private const val HEADER_SCAN_ROWS = 200
    private const val VALID_DATA_ROWS_AFTER_HEADER = 5
    private const val HEADER_DATA_LOOKAHEAD_ROWS = 30
    private const val MAX_DELIMITED_PEEK_BYTES = 128 * 1024
    private const val MAX_TEMPLATE_PEEK_ROWS = HEADER_SCAN_ROWS
    private const val MAX_STREAM_XLSX_PEEK_ROWS =
        MAX_TEMPLATE_PEEK_ROWS + VALID_DATA_ROWS_AFTER_HEADER
    // Real handset exports can put a 600+ KiB sharedStrings.xml before workbook.xml.
    // The 2 MiB bound covers that table plus the bounded worksheet prefix without
    // decompressing the remainder of the workbook.
    private const val MAX_STREAM_XLSX_PEEK_BYTES = 2 * 1024 * 1024
    private const val MAX_PEEK_SHARED_STRING_INDEXES = 4_096
    private const val MAX_PEEK_SHARED_STRING_INDEX_TO_SCAN = 100_000L
    // The approved SNo/Name/Phone/Body/Date/Type export has appeared with 9,017
    // unique shared strings. The separate 8 MiB byte budget remains the hard heap bound.
    private const val MAX_SHARED_STRINGS = 16_384
    private const val MAX_PEEK_SHARED_STRINGS_BYTES = 8L * 1024L * 1024L
    private const val MAX_PEEK_SHARED_STRING_CHARS = 16 * 1024
    private const val MAX_COLUMNS = 64
    private const val MAX_XLSX_SHEETS_TO_INSPECT = 8
    private const val MAX_EMPTY_WORKSHEET_SCAN_BYTES = 1L * 1024L * 1024L
    private const val MAX_CELL_TEXT_CHARS = 1_048_576
    private const val MAX_PEEK_ROW_TEXT_CHARS = 2L * 1024L * 1024L
    private const val SHARED_PREFIX = "__SMS_SHARED_INDEX__:"
    private val worksheetPath = Regex("""xl/worksheets/[^/]+\.xml""")
    private val SAF_PRE_WORKBOOK_METADATA_ENTRIES = setOf(
        "[Content_Types].xml",
        "_rels/.rels",
        "docProps/app.xml",
        "docProps/core.xml",
        // Valid XLSX packages commonly store relationships before workbook.xml.
        "xl/_rels/workbook.xml.rels",
        "xl/styles.xml",
        "xl/theme/theme1.xml"
    )

    fun inspect(fileName: String, file: File): SmsTemplatePeekResult =
        inspectWithSnapshot(fileName, file).result

    /** Returns the bounded, already-classified sample so the preview does not parse it again. */
    fun inspectWithSnapshot(fileName: String, file: File): SmsTemplatePeekInspection {
        if (!isSupportedStagedSmsFileName(fileName)) {
            return SmsTemplatePeekInspection(
                SmsTemplatePeekResult.NO_MATCH,
                rejectionReason = "امتداد الملف أو اسمه غير مؤهل لفحص أرشيف SMS."
            )
        }
        if (!file.isFile || file.length() <= 0L) {
            return SmsTemplatePeekInspection(
                SmsTemplatePeekResult.NO_MATCH,
                rejectionReason = "الملف المرحلي فارغ أو غير موجود."
            )
        }
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "xlsx", "xlsm" -> inspectXlsx(fileName, file)
            "xls" -> inspectXls(fileName, file)
            "csv", "tsv" -> inspectDelimitedFileWithSnapshot(fileName, file)
            else -> SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
        }
    }

    private fun isSupportedStagedSmsFileName(fileName: String): Boolean =
        !SmsArchiveFilenameParser.isExcludedNonSmsFileName(fileName) &&
            fileName.substringAfterLast('.', "").lowercase() in setOf("xlsx", "xlsm", "xls", "csv", "tsv")

    /**
     * Fast non-seekable Excel precheck. XLSX uses ZipInputStream, identifies a header only
     * within the first 200 worksheet rows, and reads up to five following data rows for validation.
     * Binary XLS remains indeterminate on a non-seekable stream; its staged seekable copy is inspected with the bounded HSSF event reader.
     */
    fun inspect(fileName: String, input: InputStream): SmsTemplatePeekResult =
        inspectWithSnapshot(fileName, input).result

    /**
     * SAF-stream counterpart of the seekable inspection. A MATCH carries the exact bounded
     * sample used to approve the workbook, so staging does not need to parse that worksheet again.
     */
    fun inspectWithSnapshot(fileName: String, input: InputStream): SmsTemplatePeekInspection {
        if (!isExcelWorkbookName(fileName)) {
            return SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
        }
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "xlsx", "xlsm" -> inspectXlsxStreamWithSnapshot(fileName, input)
            "xls" -> SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
            else -> SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
        }
    }

    private fun isExcelWorkbookName(fileName: String): Boolean =
        !SmsArchiveFilenameParser.isExcludedNonSmsFileName(fileName) &&
            fileName.substringAfterLast('.', "").lowercase() in setOf("xlsx", "xlsm", "xls")

    private fun inspectXlsxStreamWithSnapshot(
        fileName: String,
        input: InputStream
    ): SmsTemplatePeekInspection {
        val boundedInput = BoundedInputStream(SmsProgressInputStream(input), MAX_STREAM_XLSX_PEEK_BYTES.toLong())
        val inflatedBudget = ZipEntryInflatedByteBudget(MAX_STREAM_XLSX_PEEK_BYTES.toLong())
        val result = try {
            ZipInputStream(boundedInput).use { zip ->
                var workbookSheetCount: Int? = null
                var workbookSheetName: String? = null
                var sharedStrings: Map<Long, String> = emptyMap()

                while (true) {
                    val entry = zip.nextEntry ?: return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
                    when {
                        entry.name == "xl/workbook.xml" -> {
                            val metadata = readWorkbookMetadata(inflatedBudget.wrap(NonClosingInputStream(zip)))
                            workbookSheetCount = metadata.sheetCount
                            workbookSheetName = metadata.firstSheetName
                            if (metadata.sheetCount <= 0) {
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
                            }
                            if (metadata.sheetCount > 1) {
                                // The bounded streaming peek cannot safely choose the right
                                // worksheet without random access to workbook relationships.
                                // Stage once, then let the seekable inspector resolve every tab.
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
                            }
                            zip.closeEntry()
                        }
                        entry.name == "xl/sharedStrings.xml" -> {
                            if (workbookSheetCount != null && workbookSheetCount != 1) {
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
                            }
                            val peek = readSharedStringsForStream(inflatedBudget.wrap(NonClosingInputStream(zip)))
                            if (peek.exceededLimits) {
                                // A non-seekable stream cannot jump to a high SST index. Stage the
                                // file and use the seekable snapshot inspector as the safe fallback.
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
                            }
                            sharedStrings = peek.values
                            zip.closeEntry()
                        }
                        worksheetPath.matches(entry.name) -> {
                            if (workbookSheetCount == null) {
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
                            }
                            if (workbookSheetCount != 1) {
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
                            }
                            val sheetName = workbookSheetName?.takeIf(String::isNotBlank)
                                ?: entry.name.substringAfterLast('/').substringBeforeLast('.')
                            val rows = readWorksheetPrefix(
                                inflatedBudget.wrap(NonClosingInputStream(zip)),
                                sheetName,
                                sharedStrings,
                                maxPreviewRows = MAX_STREAM_XLSX_PEEK_ROWS
                            )
                            val unresolved = rows.any { row ->
                                row.cells.any { it.startsWith(SHARED_PREFIX) }
                            }
                            if (unresolved) {
                                return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
                            }
                            return@use if (isStrictSmsTemplate(
                                fileName,
                                rows,
                                maximumHeaderRow = MAX_TEMPLATE_PEEK_ROWS.toLong()
                            )) {
                                SmsTemplatePeekInspection(
                                    result = SmsTemplatePeekResult.MATCH,
                                    sheetName = sheetName,
                                    sampleRows = rows,
                                    sheetEntryPath = entry.name
                                )
                            } else {
                                SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
                            }
                        }
                        workbookSheetCount == null &&
                            entry.name in SAF_PRE_WORKBOOK_METADATA_ENTRIES -> drainZipEntry(zip, inflatedBudget)
                        workbookSheetCount == null -> {
                            return@use SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
                        }
                        else -> drainZipEntry(zip, inflatedBudget)
                    }
                }
                SmsTemplatePeekInspection(SmsTemplatePeekResult.NO_MATCH)
            }
        } catch (_: Exception) {
            SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
        }
        return if (boundedInput.limitReached) {
            SmsTemplatePeekInspection(SmsTemplatePeekResult.INDETERMINATE)
        } else {
            result
        }
    }

    private data class WorkbookMetadata(
        val sheetCount: Int,
        val firstSheetName: String?
    )

    private fun readWorkbookMetadata(input: InputStream): WorkbookMetadata {
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        var count = 0
        var firstSheetName: String? = null
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                count++
                if (firstSheetName == null) {
                    firstSheetName = parser.getAttributeValue(null, "name")
                }
                if (count > 1) return WorkbookMetadata(count, firstSheetName)
            }
            event = parser.next()
        }
        return WorkbookMetadata(count, firstSheetName)
    }

    private fun inspectDelimitedStream(fileName: String, input: InputStream): SmsTemplatePeekResult {
        return try {
            val output = ByteArrayOutputStream(MAX_DELIMITED_PEEK_BYTES)
            val buffer = ByteArray(8 * 1024)
            var reachedEof = false
            while (output.size() < MAX_DELIMITED_PEEK_BYTES) {
                val remaining = MAX_DELIMITED_PEEK_BYTES - output.size()
                val count = SmsArchivePrecheck.readChunkWithProgress(
                    input, buffer, 0, minOf(buffer.size, remaining)
                )
                if (count < 0) {
                    reachedEof = true
                    break
                }
                check(count > 0) { "توقف فحص تدفق SMS دون قراءة أي بايت." }
                output.write(buffer, 0, count)
            }
            val text = output.toString(StandardCharsets.UTF_8.name())
            val delimiter = if (fileName.endsWith(".tsv", ignoreCase = true)) '\t' else ','
            val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
            var physicalLine = 0L
            var detectedHeaderRow: Long? = null
            var potentialHeaderSeen = false
            BufferedReader(StringReader(text)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    physicalLine++
                    if (physicalLine > HEADER_SCAN_ROWS + HEADER_DATA_LOOKAHEAD_ROWS) break
                    val cells = splitDelimitedLine(
                        if (physicalLine == 1L) line.removePrefix("\uFEFF") else line,
                        delimiter
                    )
                    if (cells.any(String::isNotBlank)) {
                        rows += SmsRawSpreadsheetRow(fileName.substringBeforeLast('.'), physicalLine, cells)
                        if (SmsColumnDetector.isSmsHeaderRow(cells)) potentialHeaderSeen = true
                        // A semantic-looking row is only a candidate. Do not stop at a
                        // near-match until the strict seven-template detector has a mapping.
                        if (detectedHeaderRow == null && potentialHeaderSeen) {
                            detectedHeaderRow = SmsColumnDetector.detect(rows).headerRowNumber
                        }
                        val headerRow = detectedHeaderRow
                        if (headerRow != null &&
                            rows.count { it.rowNumber > headerRow } >= VALID_DATA_ROWS_AFTER_HEADER
                        ) break
                    }
                }
            }
            when {
                isStrictSmsTemplate(fileName, rows) -> SmsTemplatePeekResult.MATCH
                reachedEof -> SmsTemplatePeekResult.NO_MATCH
                else -> SmsTemplatePeekResult.INDETERMINATE
            }
        } catch (_: Exception) {
            SmsTemplatePeekResult.INDETERMINATE
        }
    }

    private fun inspectXlsx(fileName: String, file: File): SmsTemplatePeekInspection {
        val diagnostics = ArrayList<SmsTemplateSheetDiagnostic>()
        var declaredSheetCount: Int? = null
        fun rejected(result: SmsTemplatePeekResult, reason: String) =
            SmsTemplatePeekInspection(
                result = result,
                sheetDiagnostics = diagnostics.toList(),
                rejectionReason = reason,
                declaredSheetCount = declaredSheetCount
            )

        return try {
            ZipFile(file).use { zip ->
                val workbookEntry = zip.getEntry("xl/workbook.xml")
                    ?: return rejected(SmsTemplatePeekResult.NO_MATCH, "الملف لا يحتوي xl/workbook.xml.")
                val sheetReferences = zip.getInputStream(workbookEntry).use(::readWorkbookSheetReferences)
                declaredSheetCount = sheetReferences.size
                if (sheetReferences.isEmpty()) {
                    return rejected(SmsTemplatePeekResult.NO_MATCH, "ملف workbook.xml لا يعلن أي أوراق عمل.")
                }
                if (sheetReferences.size > MAX_XLSX_SHEETS_TO_INSPECT) {
                    diagnostics += sheetReferences.mapIndexed { index, reference ->
                        SmsTemplateSheetDiagnostic(
                            sheetName = reference.name.ifBlank { "ورقة ${index + 1}" },
                            entryPath = null,
                            rowCount = 0,
                            firstHeaderRow = null,
                            populated = null,
                            reason = "لم تُفحص الورقة لأن عدد التبويبات تجاوز الحد الآمن $MAX_XLSX_SHEETS_TO_INSPECT."
                        )
                    }
                    return rejected(
                        SmsTemplatePeekResult.NO_MATCH,
                        "عدد الأوراق ${sheetReferences.size} يتجاوز الحد الآمن $MAX_XLSX_SHEETS_TO_INSPECT."
                    )
                }

                // Legacy handset exports sometimes omit workbook.xml.rels altogether.
                // Resolve the conventional worksheetN.xml order locally instead of marking
                // the whole workbook indeterminate and falling back to a 65-row reader.
                val relationshipsEntry = zip.getEntry("xl/_rels/workbook.xml.rels")
                val relationships = relationshipsEntry?.let { entry ->
                    zip.getInputStream(entry).use(::readWorkbookRelationships)
                }.orEmpty()

                val unresolvedSheets = ArrayList<XlsxWorksheetPeek>(sheetReferences.size)
                for ((index, sheetReference) in sheetReferences.withIndex()) {
                    val relationshipTarget = sheetReference.relationshipId
                        .takeIf(String::isNotBlank)
                        ?.let(relationships::get)
                    val sheetPath = SmsXlsxStreamingReader.resolveSmsXlsxWorksheetEntryPath(
                        zip = zip,
                        target = relationshipTarget,
                        fallbackIndex = index + 1
                    ) ?: run {
                        diagnostics += SmsTemplateSheetDiagnostic(
                            sheetName = sheetReference.name.ifBlank { "ورقة ${index + 1}" },
                            entryPath = relationshipTarget,
                            rowCount = 0,
                            firstHeaderRow = null,
                            populated = null,
                            reason = "تعذر إيجاد ملف الورقة من العلاقة أو من المسار التقليدي worksheets/sheet${index + 1}.xml."
                        )
                        return rejected(
                            SmsTemplatePeekResult.INDETERMINATE,
                            "تعذر حل مسار الورقة ${sheetReference.name.ifBlank { "ورقة ${index + 1}" }}."
                        )
                    }
                    val worksheetEntry = zip.getEntry(sheetPath)
                        ?: return rejected(
                            SmsTemplatePeekResult.INDETERMINATE,
                            "مدخل ZIP للورقة غير موجود: ${sheetPath}."
                        )
                    val sheetName = sheetReference.name.ifBlank { "ورقة ${index + 1}" }
                    val rows = zip.getInputStream(worksheetEntry).use { input ->
                        readWorksheetPrefix(
                            input,
                            sheetName,
                            emptyMap(),
                            maxPreviewRows = MAX_TEMPLATE_PEEK_ROWS + VALID_DATA_ROWS_AFTER_HEADER
                        )
                    }
                    val hasContent = rows.isNotEmpty() ||
                        zip.getInputStream(worksheetEntry).use(::worksheetContainsValues)
                    val relationshipNote = when {
                        relationshipsEntry == null ->
                            "علاقة workbook.rels غير موجودة؛ استُخدم ترتيب الأوراق التقليدي."
                        relationshipTarget.isNullOrBlank() ->
                            "معرّف العلاقة مفقود؛ استُخدم ترتيب الأوراق التقليدي."
                        relationshipTarget.replace('\\', '/').trimStart('/') != sheetPath ->
                            "تم تطبيع مسار العلاقة إلى ${sheetPath}."
                        else -> "مسار العلاقة حُلّ بنجاح."
                    }
                    unresolvedSheets += XlsxWorksheetPeek(
                        sheetName = sheetName,
                        sheetPath = sheetPath,
                        rows = rows,
                        hasContent = hasContent,
                        relationshipNote = relationshipNote
                    )
                }

                val requestedIndexes = LinkedHashSet<Long>()
                unresolvedSheets.forEach { worksheet ->
                    collectSharedStringIndexes(worksheet.rows).forEach { index ->
                        if (index !in requestedIndexes &&
                            requestedIndexes.size >= MAX_PEEK_SHARED_STRING_INDEXES
                        ) {
                            return rejected(
                                SmsTemplatePeekResult.INDETERMINATE,
                                "المعاينة تحتاج أكثر من $MAX_PEEK_SHARED_STRING_INDEXES مؤشراً لسلاسل XLSX المشتركة."
                            )
                        }
                        requestedIndexes += index
                    }
                }
                val sharedStringsEntry = zip.getEntry("xl/sharedStrings.xml")
                if (requestedIndexes.isNotEmpty() && sharedStringsEntry == null) {
                    return rejected(
                        SmsTemplatePeekResult.INDETERMINATE,
                        "توجد خلايا من نوع shared string لكن xl/sharedStrings.xml مفقود."
                    )
                }
                val maximumSharedStringIndex = requestedIndexes.maxOrNull()
                if (maximumSharedStringIndex != null &&
                    maximumSharedStringIndex > MAX_PEEK_SHARED_STRING_INDEX_TO_SCAN
                ) {
                    return rejected(
                        SmsTemplatePeekResult.INDETERMINATE,
                        "أعلى مؤشر shared string هو ${maximumSharedStringIndex} ويتجاوز حد المسح السريع $MAX_PEEK_SHARED_STRING_INDEX_TO_SCAN."
                    )
                }
                val sharedStrings = if (requestedIndexes.isEmpty() || sharedStringsEntry == null) {
                    emptyMap()
                } else {
                    zip.getInputStream(sharedStringsEntry).use { input ->
                        readSharedStrings(input, requestedIndexes)
                    }
                }

                var matchedSheet: SmsTemplatePeekInspection? = null
                for (worksheet in unresolvedSheets) {
                    val resolvedSample = resolveSharedStringReferences(worksheet.rows, sharedStrings)
                    val unresolved = resolvedSample.any { row ->
                        row.cells.any { it.startsWith(SHARED_PREFIX) }
                    }
                    val detection = SmsColumnDetector.detect(resolvedSample)
                    val headerRow = detection.headerRowNumber
                    if (unresolved) {
                        diagnostics += SmsTemplateSheetDiagnostic(
                            worksheet.sheetName,
                            worksheet.sheetPath,
                            resolvedSample.size,
                            headerRow,
                            worksheet.hasContent,
                            "تعذر حل مؤشر سلسلة مشتركة في صفوف المعاينة."
                        )
                        return rejected(
                            SmsTemplatePeekResult.INDETERMINATE,
                            "تعذر حل جميع قيم sharedStrings في الورقة ${worksheet.sheetName}."
                        )
                    }

                    val matchedHeaderRow = detection.headerRowNumber
                        .takeIf { detection.mapping != null }
                    val sample = if (matchedHeaderRow != null) {
                        resolvedSample
                            .filter { it.rowNumber >= matchedHeaderRow }
                            .take(1 + VALID_DATA_ROWS_AFTER_HEADER)
                    } else {
                        resolvedSample
                    }
                    if (sample.isEmpty()) {
                        val reason = if (worksheet.hasContent) {
                            "الورقة تحتوي بيانات، لكن لا توجد صفوف قابلة للقراءة ضمن نافذة 200 صف."
                        } else {
                            "الورقة فارغة."
                        }
                        diagnostics += SmsTemplateSheetDiagnostic(
                            worksheet.sheetName,
                            worksheet.sheetPath,
                            resolvedSample.size,
                            headerRow,
                            worksheet.hasContent,
                            "$reason ${worksheet.relationshipNote}"
                        )
                        if (worksheet.hasContent) {
                            return rejected(
                                SmsTemplatePeekResult.NO_MATCH,
                                "الورقة ${worksheet.sheetName} تحتوي بيانات دون صفوف SMS قابلة للقراءة."
                            )
                        }
                        continue
                    }

                    val strictMatch = isStrictSmsTemplate(
                        fileName,
                        sample,
                        maximumHeaderRow = MAX_TEMPLATE_PEEK_ROWS.toLong()
                    )
                    if (!strictMatch) {
                        val reason = when {
                            headerRow != null && headerRow > MAX_TEMPLATE_PEEK_ROWS ->
                                "عُثر على صف ترويسة عند ${headerRow} بعد حد 200 صف."
                            headerRow != null ->
                                "صف الترويسة ${headerRow} لا يطابق أحد قوالب SMS السبعة المعتمدة."
                            else ->
                                "لم يُعثر على ترويسة من قوالب SMS السبعة ضمن أول 200 صف."
                        }
                        diagnostics += SmsTemplateSheetDiagnostic(
                            worksheet.sheetName,
                            worksheet.sheetPath,
                            resolvedSample.size,
                            headerRow,
                            worksheet.hasContent,
                            "$reason ${worksheet.relationshipNote}"
                        )
                        return rejected(
                            SmsTemplatePeekResult.NO_MATCH,
                            "الورقة ${worksheet.sheetName}: $reason"
                        )
                    }

                    diagnostics += SmsTemplateSheetDiagnostic(
                        worksheet.sheetName,
                        worksheet.sheetPath,
                        resolvedSample.size,
                        headerRow,
                        worksheet.hasContent,
                        "مطابقة لقالب SMS معتمد. ${worksheet.relationshipNote}"
                    )
                    if (matchedSheet != null) {
                        return rejected(
                            SmsTemplatePeekResult.NO_MATCH,
                            "المصنف يحتوي أكثر من ورقة SMS مطابقة؛ لا تُدمج الأوراق تلقائياً."
                        )
                    }
                    matchedSheet = SmsTemplatePeekInspection(
                        result = SmsTemplatePeekResult.MATCH,
                        sheetName = worksheet.sheetName,
                        sampleRows = sample,
                        sheetEntryPath = worksheet.sheetPath
                    )
                }

                matchedSheet?.copy(
                    sheetDiagnostics = diagnostics.toList(),
                    declaredSheetCount = declaredSheetCount
                ) ?: SmsTemplatePeekInspection(
                    result = SmsTemplatePeekResult.NO_MATCH,
                    sheetDiagnostics = diagnostics.toList(),
                    rejectionReason = "لم يتضمن المصنف ورقة غير فارغة تطابق قالب SMS معتمداً.",
                    declaredSheetCount = declaredSheetCount
                )
            }
        } catch (error: Exception) {
            SmsTemplatePeekInspection(
                result = SmsTemplatePeekResult.INDETERMINATE,
                sheetDiagnostics = diagnostics.toList(),
                rejectionReason = "تعذر تحليل XLSX محلياً: ${error.message ?: error.javaClass.simpleName}.",
                declaredSheetCount = declaredSheetCount
            )
        }
    }

    private data class XlsxWorksheetPeek(
        val sheetName: String,
        val sheetPath: String,
        val rows: List<SmsRawSpreadsheetRow>,
        val hasContent: Boolean,
        val relationshipNote: String
    )

    private fun worksheetContainsValues(input: InputStream): Boolean {
        val bounded = BoundedInputStream(input, MAX_EMPTY_WORKSHEET_SCAN_BYTES)
        return try {
            val parser = Xml.newPullParser()
            parser.configureSmsSpreadsheetParser()
            parser.setInput(bounded, "UTF-8")
            var insideCell = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> if (parser.name == "c") insideCell = true
                    XmlPullParser.TEXT -> if (insideCell && !parser.text.isNullOrBlank()) return true
                    XmlPullParser.END_TAG -> if (parser.name == "c") insideCell = false
                }
                event = parser.next()
            }
            // Reaching the scan cap means the extra worksheet was not proven empty.
            bounded.limitReached
        } catch (_: Exception) {
            // A truncated or malformed extra sheet is ambiguous; reject it conservatively.
            true
        }
    }

    private data class WorkbookSheetReference(val name: String, val relationshipId: String)

    private fun XmlPullParser.attributeValueByLocalName(localName: String): String? {
        for (index in 0 until attributeCount) {
            if (getAttributeName(index).substringAfterLast(':').equals(localName, ignoreCase = true)) {
                return getAttributeValue(index)
            }
        }
        return null
    }

    private fun readWorkbookSheetReferences(input: InputStream): List<WorkbookSheetReference> {
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        parser.setInput(input, "UTF-8")
        val references = ArrayList<WorkbookSheetReference>(1)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.substringAfterLast(':') == "sheet") {
                val name = parser.attributeValueByLocalName("name").orEmpty()
                val relationshipId = parser.attributeValueByLocalName("id").orEmpty()
                // Keep every declared worksheet. A missing relationship is ambiguous and
                // must not make an otherwise hidden extra sheet disappear from validation.
                references += WorkbookSheetReference(name, relationshipId)
            }
            event = parser.next()
        }
        return references
    }

    private fun readWorkbookRelationships(input: InputStream): Map<String, String> {
        val relationships = HashMap<String, String>()
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.substringAfterLast(':') == "Relationship") {
                val id = parser.attributeValueByLocalName("Id") ?: parser.attributeValueByLocalName("id")
                val target = parser.attributeValueByLocalName("Target")
                if (!id.isNullOrBlank() && !target.isNullOrBlank()) relationships[id] = target
            }
            event = parser.next()
        }
        return relationships
    }

    private fun normalizeWorksheetTarget(target: String): String {
        val normalized = target.replace('\\', '/').trimStart('/')
        val path = if (normalized.startsWith("xl/")) normalized else "xl/$normalized"
        val segments = ArrayList<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments += segment
            }
        }
        return segments.joinToString("/")
    }

    private data class SharedStringsStreamPeek(
        val values: Map<Long, String>,
        val exceededLimits: Boolean
    )

    /**
     * A non-seekable SAF stream cannot jump within sharedStrings.xml. Retain only a small
     * prefix; if the table exceeds the prefix/count/memory budget, stop immediately and return
     * INDETERMINATE so the staged random-access inspector can resolve worksheet indexes safely.
     */
    private fun readSharedStringsForStream(input: InputStream): SharedStringsStreamPeek {
        val result = LinkedHashMap<Long, String>(MAX_SHARED_STRINGS)
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        var index = 0L
        var estimatedMemoryBytes = 0L
        var insideString = false
        var insideText = false
        val value = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            if (Thread.currentThread().isInterrupted) {
                throw java.io.InterruptedIOException("تم إلغاء فحص سلاسل XLSX المشتركة.")
            }
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> {
                        insideString = true
                        value.setLength(0)
                    }
                    "t" -> if (insideString) insideText = true
                }
                XmlPullParser.TEXT -> if (insideString && insideText) {
                    val text = parser.text.orEmpty()
                    if (value.length < MAX_PEEK_SHARED_STRING_CHARS) {
                        value.append(text, 0, minOf(text.length, MAX_PEEK_SHARED_STRING_CHARS - value.length))
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> insideText = false
                    "si" -> if (insideString) {
                        val sharedString = value.toString()
                        estimatedMemoryBytes += sharedString.length.toLong() * 2L + 40L
                        if (index >= MAX_SHARED_STRINGS || estimatedMemoryBytes > MAX_PEEK_SHARED_STRINGS_BYTES) {
                            return SharedStringsStreamPeek(result, true)
                        }
                        result[index++] = sharedString
                        insideString = false
                    }
                }
            }
            event = parser.next()
        }
        return SharedStringsStreamPeek(result, false)
    }
    private fun collectSharedStringIndexes(rows: List<SmsRawSpreadsheetRow>): Set<Long> {
        val indexes = LinkedHashSet<Long>()
        rows.forEach { row ->
            row.cells.forEach { cell ->
                if (cell.startsWith(SHARED_PREFIX)) {
                    val index = cell.removePrefix(SHARED_PREFIX).toLongOrNull()
                        ?: throw IOException("مؤشر سلسلة مشتركة غير صالح في معاينة XLSX.")
                    if (index < 0L || index > Int.MAX_VALUE.toLong()) {
                        throw IOException("مؤشر سلسلة مشتركة خارج النطاق المدعوم في معاينة XLSX.")
                    }
                    if (index !in indexes && indexes.size >= MAX_PEEK_SHARED_STRING_INDEXES) {
                        throw IOException("تجاوزت معاينة XLSX حد 400 مؤشر سلسلة مشتركة.")
                    }
                    indexes += index
                }
            }
        }
        return indexes
    }

    private fun resolveSharedStringReferences(
        rows: List<SmsRawSpreadsheetRow>,
        sharedStrings: Map<Long, String>
    ): List<SmsRawSpreadsheetRow> = rows.map { row ->
        row.copy(cells = row.cells.map { cell ->
            if (!cell.startsWith(SHARED_PREFIX)) cell
            else resolveCell("s", cell.removePrefix(SHARED_PREFIX), sharedStrings)
        })
    }

    private fun readSharedStrings(input: InputStream, requestedIndexes: Set<Long>): Map<Long, String> {
        if (requestedIndexes.isEmpty()) return emptyMap()
        val maximumRequiredIndex = requestedIndexes.maxOrNull() ?: return emptyMap()
        val result = HashMap<Long, String>(requestedIndexes.size)
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        input.use { source ->
            parser.setInput(source, "UTF-8")
            var event = parser.eventType
            var index = 0L
            var parserEvents = 0L
            var estimatedMemoryBytes = 0L
            var insideString = false
            var insideText = false
            val value = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT && index <= maximumRequiredIndex) {
                if ((parserEvents++ and 0xFFL) == 0L && Thread.currentThread().isInterrupted) {
                    throw java.io.InterruptedIOException("تم إلغاء فحص سلاسل XLSX المشتركة.")
                }
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "si" -> {
                            insideString = true
                            value.setLength(0)
                        }
                        "t" -> if (insideString) insideText = true
                    }
                    XmlPullParser.TEXT -> if (insideString && insideText) {
                        val text = parser.text.orEmpty()
                        if (value.length < MAX_PEEK_SHARED_STRING_CHARS) {
                            value.append(text, 0, minOf(text.length, MAX_PEEK_SHARED_STRING_CHARS - value.length))
                        }
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "t" -> insideText = false
                        "si" -> if (insideString) {
                            if (index in requestedIndexes) {
                                val sharedString = value.toString()
                                estimatedMemoryBytes += sharedString.length.toLong() * 2L + 40L
                                if (estimatedMemoryBytes > MAX_PEEK_SHARED_STRINGS_BYTES) {
                                    throw IOException("تجاوزت سلاسل المعاينة حد الذاكرة المؤقتة.")
                                }
                                result[index] = sharedString
                            }
                            insideString = false
                            if (index == maximumRequiredIndex) break
                            index++
                        }
                    }
                }
                event = parser.next()
            }
        }
        return result
    }
    private fun readWorksheetPrefix(
        input: InputStream,
        sheetName: String,
        sharedStrings: Map<Long, String>,
        maxPreviewRows: Int = HEADER_SCAN_ROWS + HEADER_DATA_LOOKAHEAD_ROWS
    ): List<SmsRawSpreadsheetRow> {
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        parser.setInput(input, "UTF-8")
        val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
        val cells = TreeMap<Int, String>()
        val cellText = StringBuilder()
        var event = parser.eventType
        var insideRow = false
        var insideCell = false
        var insideValue = false
        var insideInlineText = false
        var cellType = ""
        var cellIndex = -1
        var rowTextChars = 0L
        var previousRowNumber = 0L
        var currentRowNumber = 0L
        var detectedHeaderRow: Long? = null
        var potentialHeaderSeen = false
        var dataRowsAfterHeader = 0
        var done = false
        val maximumPreviewRow = maxPreviewRows

        while (event != XmlPullParser.END_DOCUMENT && !done) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        currentRowNumber = parser.getAttributeValue(null, "r")?.toLongOrNull()
                            ?: (previousRowNumber + 1L)
                        previousRowNumber = currentRowNumber
                        if (currentRowNumber > maximumPreviewRow) {
                            done = true
                        } else {
                            insideRow = true
                            cells.clear()
                            rowTextChars = 0L
                        }
                    }
                    "c" -> if (insideRow) {
                        insideCell = true
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        cellIndex = columnReferenceToIndex(parser.getAttributeValue(null, "r").orEmpty())
                            .takeIf { it in 0 until MAX_COLUMNS } ?: -1
                        cellText.setLength(0)
                    }
                    "v" -> if (insideCell && cellIndex >= 0) insideValue = true
                    "t" -> if (insideCell && cellIndex >= 0 && cellType == "inlineStr") insideInlineText = true
                }
                XmlPullParser.TEXT -> if (insideValue || insideInlineText) {
                    val text = parser.text.orEmpty()
                    if (cellText.length.toLong() + text.length > MAX_CELL_TEXT_CHARS) {
                        throw IOException("تجاوزت خلية XLSX حد المعاينة الآمن.")
                    }
                    cellText.append(text)
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> insideValue = false
                    "t" -> insideInlineText = false
                    "c" -> if (insideCell) {
                        if (cellIndex in 0 until MAX_COLUMNS) {
                            val cellValue = resolveCell(cellType, cellText.toString(), sharedStrings)
                            if (cellValue.length.toLong() > MAX_PEEK_ROW_TEXT_CHARS - rowTextChars) {
                                throw IOException("تجاوز إجمالي نص صف XLSX حد المعاينة الآمن.")
                            }
                            rowTextChars += cellValue.length.toLong()
                            // Preserve blank cells inside the strict 64-column bound: the approved
                            // laboratory template uses a trailing blank header for its direction role.
                            cells[cellIndex] = cellValue
                        }
                        insideCell = false
                    }
                    "row" -> if (insideRow) {
                        if (cells.values.any(String::isNotBlank)) {
                            val maxColumn = cells.lastKeyOrNull() ?: -1
                            val values = if (maxColumn < 0) emptyList() else
                                (0..maxColumn).map { cells[it].orEmpty() }
                            val row = SmsRawSpreadsheetRow(sheetName, currentRowNumber, values)
                            rows += row

                            // Resolve the strict schema once it becomes complete. Re-running
                            // the full detector over the growing sample for every later SMS row
                            // is redundant: after a valid mapping is found, only the bounded
                            // five-row evidence window remains to be collected.
                            // ZipFile reads shared-string references before resolving the
                            // sharedStrings table. Re-running the full detector over those marker
                            // tokens on every growing row cannot match and causes quadratic
                            // normalization work. Inline strings and SAF rows with a resolved SST
                            // remain eligible for the existing early-stop optimization.
                            val rowHasUnresolvedSharedStrings = values.any {
                                it.startsWith(SHARED_PREFIX)
                            }
                            if (!rowHasUnresolvedSharedStrings) {
                                val headerRow = detectedHeaderRow
                                if (headerRow == null) {
                                    // Avoid re-running the full detector on every title/preamble row.
                                    // Approved templates all expose at least one semantic SMS header
                                    // signature; once seen, keep gathering the short data evidence window.
                                    if (SmsColumnDetector.isSmsHeaderRow(values)) {
                                        potentialHeaderSeen = true
                                    }
                                    if (potentialHeaderSeen) {
                                        val detection = SmsColumnDetector.detect(rows)
                                        val matchedHeaderRow = detection.headerRowNumber
                                        if (detection.mapping != null && matchedHeaderRow != null) {
                                            detectedHeaderRow = matchedHeaderRow
                                            dataRowsAfterHeader = rows.count { it.rowNumber > matchedHeaderRow }
                                        }
                                    }
                                } else if (currentRowNumber > headerRow) {
                                    dataRowsAfterHeader++
                                }
                                if (detectedHeaderRow != null &&
                                    dataRowsAfterHeader >= VALID_DATA_ROWS_AFTER_HEADER
                                ) {
                                    done = true
                                }
                            }
                        }
                        insideRow = false
                    }
                }
            }
            if (!done) event = parser.next()
        }
        // The scan is bounded by physical row (header window + five data rows), but
        // the reusable preview contains only the detected SMS header and its following
        // evidence rows. This preserves the existing <=65-row preview contract even when
        // the approved header is near physical row 200.
        val matchedHeaderRow = detectedHeaderRow
        return if (matchedHeaderRow != null) {
            rows.filter { it.rowNumber >= matchedHeaderRow }
        } else {
            rows
        }
    }

    private fun inspectDelimitedFileWithSnapshot(
        fileName: String,
        file: File
    ): SmsTemplatePeekInspection {
        return try {
            val output = ByteArrayOutputStream(MAX_DELIMITED_PEEK_BYTES)
            val buffer = ByteArray(8 * 1024)
            var reachedEof = false
            FileInputStream(file).use { input ->
                while (output.size() < MAX_DELIMITED_PEEK_BYTES) {
                    val remaining = MAX_DELIMITED_PEEK_BYTES - output.size()
                    val count = SmsArchivePrecheck.readChunkWithProgress(
                        input,
                        buffer,
                        0,
                        minOf(buffer.size, remaining)
                    )
                    if (count < 0) {
                        reachedEof = true
                        break
                    }
                    if (count == 0) throw IOException("توقف فحص CSV المحلي دون تقدم.")
                    output.write(buffer, 0, count)
                }
            }

            val delimiter = if (fileName.endsWith(".tsv", ignoreCase = true)) '\t' else ','
            val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
            val text = output.toString(StandardCharsets.UTF_8.name())
            BufferedReader(StringReader(text)).use { reader ->
                var physicalLine = 0L
                var headerRow: Long? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    physicalLine++
                    if (physicalLine > HEADER_SCAN_ROWS + HEADER_DATA_LOOKAHEAD_ROWS) break
                    val cells = splitDelimitedLine(
                        if (physicalLine == 1L) line.removePrefix("\uFEFF") else line,
                        delimiter
                    )
                    if (cells.any(String::isNotBlank)) {
                        rows += SmsRawSpreadsheetRow(file.nameWithoutExtension, physicalLine, cells)
                        if (headerRow == null && SmsColumnDetector.isSmsHeaderRow(cells)) {
                            headerRow = SmsColumnDetector.detect(rows).headerRowNumber
                        }
                        val currentHeader = headerRow
                        if (currentHeader != null &&
                            rows.count { it.rowNumber > currentHeader } >= VALID_DATA_ROWS_AFTER_HEADER
                        ) break
                    }
                }
            }

            val detection = SmsColumnDetector.detect(rows)
            val firstHeaderRow = detection.headerRowNumber
            val strictMatch = isStrictSmsTemplate(
                fileName,
                rows,
                maximumHeaderRow = HEADER_SCAN_ROWS.toLong()
            )
            val sheetDiagnostic = SmsTemplateSheetDiagnostic(
                sheetName = file.nameWithoutExtension,
                entryPath = null,
                rowCount = rows.size,
                firstHeaderRow = firstHeaderRow,
                populated = rows.isNotEmpty(),
                reason = when {
                    strictMatch -> "CSV محلي يطابق قالب SMS معتمداً."
                    firstHeaderRow != null ->
                        "صف الترويسة $firstHeaderRow لا يطابق أحد قوالب SMS السبعة المعتمدة."
                    !reachedEof ->
                        "لم يكتمل فحص أول 128 KiB؛ لم يُعثر على ترويسة مطابقة في النافذة المقروءة."
                    else ->
                        "لم يُعثر على ترويسة من قوالب SMS السبعة ضمن أول 200 سطر."
                }
            )
            if (strictMatch && firstHeaderRow != null) {
                val sample = rows.asSequence()
                    .filter { it.rowNumber >= firstHeaderRow }
                    .take(VALID_DATA_ROWS_AFTER_HEADER + 1)
                    .toList()
                SmsTemplatePeekInspection(
                    result = SmsTemplatePeekResult.MATCH,
                    sheetName = file.nameWithoutExtension,
                    sampleRows = sample,
                    sheetDiagnostics = listOf(sheetDiagnostic),
                    declaredSheetCount = 1
                )
            } else {
                SmsTemplatePeekInspection(
                    result = if (reachedEof) SmsTemplatePeekResult.NO_MATCH else SmsTemplatePeekResult.INDETERMINATE,
                    sheetDiagnostics = listOf(sheetDiagnostic),
                    rejectionReason = sheetDiagnostic.reason,
                    declaredSheetCount = 1
                )
            }
        } catch (error: Exception) {
            SmsTemplatePeekInspection(
                result = SmsTemplatePeekResult.INDETERMINATE,
                rejectionReason = "تعذر تحليل CSV محلياً: ${error.message ?: error.javaClass.simpleName}.",
                sheetDiagnostics = listOf(
                    SmsTemplateSheetDiagnostic(
                        sheetName = file.nameWithoutExtension,
                        entryPath = null,
                        rowCount = 0,
                        firstHeaderRow = null,
                        populated = null,
                        reason = error.message ?: error.javaClass.simpleName
                    )
                )
            )
        }
    }

    private fun inspectXls(fileName: String, file: File): SmsTemplatePeekInspection {
        return try {
            SmsXlsStreamingReader(file).use { reader ->
                val sheets = reader.sheets()
                if (sheets.size != 1) {
                    return SmsTemplatePeekInspection(
                        result = SmsTemplatePeekResult.NO_MATCH,
                        sheetDiagnostics = sheets.map { sheet ->
                            SmsTemplateSheetDiagnostic(
                                sheetName = sheet.name,
                                entryPath = null,
                                rowCount = 0,
                                firstHeaderRow = null,
                                populated = null,
                                reason = "ملفات XLS ذات الأوراق المتعددة تحتاج مراجعة منفصلة؛ لم يُفحص هذا التبويب."
                            )
                        },
                        rejectionReason = "عدد أوراق XLS هو ${sheets.size}؛ يدعم فحص XLS الحالي ورقة واحدة فقط.",
                        declaredSheetCount = sheets.size
                    )
                }
                val sheet = sheets.single()
                val rows = reader.previewRowsSnapshot
                val headerRow = SmsColumnDetector.detect(rows).headerRowNumber
                val strictMatch = headerRow != null && isStrictSmsTemplate(
                    fileName,
                    rows,
                    maximumHeaderRow = HEADER_SCAN_ROWS.toLong()
                )
                val diagnostic = SmsTemplateSheetDiagnostic(
                    sheetName = sheet.name,
                    entryPath = null,
                    rowCount = rows.size,
                    firstHeaderRow = headerRow,
                    populated = rows.isNotEmpty(),
                    reason = if (strictMatch) {
                        "ورقة XLS تطابق قالب SMS معتمداً."
                    } else {
                        when {
                            headerRow != null -> "صف الترويسة $headerRow لا يطابق أحد قوالب SMS السبعة المعتمدة."
                            else -> "لم يُعثر على ترويسة SMS ضمن أول 200 صف."
                        }
                    }
                )
                if (strictMatch) {
                    val boundedSample = rows.asSequence()
                        .filter { it.rowNumber >= requireNotNull(headerRow) }
                        .take(VALID_DATA_ROWS_AFTER_HEADER + 1)
                        .toList()
                    SmsTemplatePeekInspection(
                        result = SmsTemplatePeekResult.MATCH,
                        sheetName = sheet.name,
                        sampleRows = boundedSample,
                        sheetDiagnostics = listOf(diagnostic),
                        declaredSheetCount = 1
                    )
                } else {
                    SmsTemplatePeekInspection(
                        result = SmsTemplatePeekResult.NO_MATCH,
                        sheetDiagnostics = listOf(diagnostic),
                        rejectionReason = diagnostic.reason,
                        declaredSheetCount = 1
                    )
                }
            }
        } catch (deadline: SmsXlsPreviewDeadlineExceededException) {
            throw deadline
        } catch (error: Exception) {
            SmsTemplatePeekInspection(
                SmsTemplatePeekResult.INDETERMINATE,
                rejectionReason = "تعذر تحليل XLS محلياً: ${error.message ?: error.javaClass.simpleName}.",
                declaredSheetCount = null
            )
        }
    }

    private fun inspectDelimited(fileName: String, file: File): SmsTemplatePeekResult {
        return try {
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8)).use { reader ->
                val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
                val delimiter = if (fileName.endsWith(".tsv", ignoreCase = true)) '\t' else ','
                var physicalLine = 0L
                var detectedHeaderRow: Long? = null
                var potentialHeaderSeen = false
                while (true) {
                    val line = reader.readLine() ?: break
                    physicalLine++
                    if (physicalLine > HEADER_SCAN_ROWS + HEADER_DATA_LOOKAHEAD_ROWS) break
                    val cells = splitDelimitedLine(if (physicalLine == 1L) line.removePrefix("\uFEFF") else line, delimiter)
                    if (cells.any(String::isNotBlank)) {
                        rows += SmsRawSpreadsheetRow(file.nameWithoutExtension, physicalLine, cells)
                        if (SmsColumnDetector.isSmsHeaderRow(cells)) potentialHeaderSeen = true
                        if (detectedHeaderRow == null && potentialHeaderSeen) {
                            detectedHeaderRow = SmsColumnDetector.detect(rows).headerRowNumber
                        }
                        val headerRow = detectedHeaderRow
                        if (headerRow != null &&
                            rows.count { it.rowNumber > headerRow } >= VALID_DATA_ROWS_AFTER_HEADER
                        ) break
                    }
                }
                if (isStrictSmsTemplate(fileName, rows)) SmsTemplatePeekResult.MATCH else SmsTemplatePeekResult.NO_MATCH
            }
        } catch (_: Exception) {
            SmsTemplatePeekResult.INDETERMINATE
        }
    }

    private fun splitDelimitedLine(line: String, delimiter: Char): List<String> {
        val result = ArrayList<String>()
        val value = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '"' && quoted && index + 1 < line.length && line[index + 1] == '"' -> {
                    value.append('"')
                    index++
                }
                char == '"' -> quoted = !quoted
                char == delimiter && !quoted -> {
                    result += value.toString()
                    value.setLength(0)
                }
                else -> value.append(char)
            }
            index++
        }
        result += value.toString()
        return result
    }

    internal fun matchesStrictSmsTemplate(
        fileName: String,
        rows: List<SmsRawSpreadsheetRow>
    ): Boolean = isStrictSmsTemplate(fileName, rows)

    private fun isStrictSmsTemplate(
        fileName: String,
        rows: List<SmsRawSpreadsheetRow>,
        maximumHeaderRow: Long? = null
    ): Boolean {
        if (rows.isEmpty()) return false
        val detection = SmsColumnDetector.detect(rows)
        val headerRow = detection.headerRowNumber ?: return false
        if (maximumHeaderRow != null && headerRow > maximumHeaderRow) return false
        val contentType = SheetContentClassifier.classifySmsSheet(
            rows = rows.map { it.cells },
            fileName = fileName,
            sheetName = rows.first().sheetName,
            precomputedDetection = detection
        ).type
        return contentType == SheetContentType.SMS && detection.mapping != null
    }

    private fun resolveCell(type: String, raw: String, sharedStrings: Map<Long, String>): String {
        val value = raw.trim()
        return when (type) {
            "s" -> value.toLongOrNull()?.let { index ->
                sharedStrings[index] ?: "$SHARED_PREFIX$index"
            }.orEmpty()
            "b" -> if (value == "1") "true" else "false"
            "inlineStr", "str", "e" -> raw
            else -> runCatching {
                if (value.contains('E', true) || value.endsWith(".0")) {
                    val number = BigDecimal(value).stripTrailingZeros()
                    if (number.scale() <= 0) number.toPlainString() else value
                } else value
            }.getOrDefault(value)
        }.trim()
    }

    private fun columnReferenceToIndex(reference: String): Int {
        var index = 0
        var found = false
        for (ch in reference) {
            if (ch in 'A'..'Z' || ch in 'a'..'z') {
                found = true
                val digit = ch.uppercaseChar().code - 'A'.code + 1
                if (index > (MAX_COLUMNS - digit) / 26) return MAX_COLUMNS
                index = index * 26 + digit
            } else break
        }
        return if (found) index - 1 else -1
    }

    private fun <T : Comparable<T>> TreeMap<T, *>.lastKeyOrNull(): T? =
        if (isEmpty()) null else lastKey()
}

internal enum class SmsTemplatePeekResult {
    MATCH,
    NO_MATCH,
    INDETERMINATE
}

internal data class SmsTemplateSheetDiagnostic(
    val sheetName: String,
    val entryPath: String?,
    val rowCount: Int,
    val firstHeaderRow: Long?,
    val populated: Boolean?,
    val reason: String
)

internal data class SmsTemplatePeekInspection(
    val result: SmsTemplatePeekResult,
    val sheetName: String? = null,
    val sampleRows: List<SmsRawSpreadsheetRow> = emptyList(),
    val sheetEntryPath: String? = null,
    val sheetDiagnostics: List<SmsTemplateSheetDiagnostic> = emptyList(),
    val rejectionReason: String? = null,
    val declaredSheetCount: Int? = null
) {
    fun diagnosticSummary(maxLength: Int = 1_800): String {
        val resolvedSheetCount = declaredSheetCount ?: sheetDiagnostics.size.takeIf { it > 0 }
        val sheetText = if (resolvedSheetCount == null) {
            "عدد الأوراق غير معروف."
        } else if (sheetDiagnostics.isEmpty()) {
            "عدد الأوراق $resolvedSheetCount؛ لا تتوفر تفاصيل تبويبات قابلة للقراءة."
        } else {
            "عدد الأوراق $resolvedSheetCount" +
                (if (sheetDiagnostics.size < resolvedSheetCount) "؛ تفاصيل ${sheetDiagnostics.size} تبويبات" else "") +
                ": " + sheetDiagnostics.joinToString(" | ") { sheet ->
                    sheet.sheetName + " [" + (sheet.entryPath ?: "مسار غير معروف") +
                        "؛ صفوف=" + sheet.rowCount +
                        "؛ أول ترويسة=" + (sheet.firstHeaderRow?.toString() ?: "غير موجودة") +
                        "؛ بيانات=" + (sheet.populated?.toString() ?: "غير محسوم") +
                        "؛ " + sheet.reason + "]"
                }
        }
        return listOfNotNull(rejectionReason, sheetText)
            .joinToString(" — ")
            .take(maxLength)
    }
}


    private fun drainZipEntry(zip: ZipInputStream, budget: ZipEntryInflatedByteBudget) {
        val input = budget.wrap(NonClosingInputStream(zip))
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = SmsArchivePrecheck.readChunkWithProgress(input, buffer)
            if (count < 0) break
            check(count > 0) { "توقف تصريف إدخال ZIP دون قراءة أي بايت." }
            // The shared budget covers all inflated ZIP members in this fallback pass.
        }
        zip.closeEntry()
    }

    private class ZipEntryInflatedByteBudget(private val maximumBytes: Long) {
        private var totalBytesRead = 0L

        fun wrap(input: InputStream): InputStream = object : FilterInputStream(input) {
            override fun read(): Int {
                if (totalBytesRead >= maximumBytes) {
                    throw IOException("تجاوز مسار SAF حد ${maximumBytes / 1024L} KiB للبيانات المفكوكة من ZIP.")
                }
                val value = super.read()
                if (value >= 0) totalBytesRead++
                return value
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                val remaining = maximumBytes - totalBytesRead
                if (remaining <= 0L) {
                    throw IOException("تجاوز مسار SAF حد ${maximumBytes / 1024L} KiB للبيانات المفكوكة من ZIP.")
                }
                val count = super.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
                if (count > 0) totalBytesRead += count.toLong()
                return count
            }

            override fun close() = Unit
        }
    }

private class BoundedInputStream(
    input: InputStream,
    private val maximumBytes: Long
) : FilterInputStream(input) {
    var bytesRead: Long = 0L
        private set
    var limitReached: Boolean = false
        private set

    override fun read(): Int {
        if (bytesRead >= maximumBytes) {
            limitReached = true
            return -1
        }
        val value = super.read()
        if (value >= 0) bytesRead++
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRead >= maximumBytes) {
            limitReached = true
            return -1
        }
        val allowed = minOf(length.toLong(), maximumBytes - bytesRead).toInt()
        val count = super.read(buffer, offset, allowed)
        if (count > 0) bytesRead += count.toLong()
        return count
    }
}

private class NonClosingInputStream(input: InputStream) : FilterInputStream(input) {
    override fun close() = Unit
}
