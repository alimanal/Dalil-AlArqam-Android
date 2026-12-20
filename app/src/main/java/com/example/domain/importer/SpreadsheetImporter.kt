package com.example.domain.importer

import android.util.Xml
import jxl.CellType
import jxl.NumberCell
import jxl.Workbook
import jxl.WorkbookSettings
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.math.BigDecimal
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipFile

object SpreadsheetImporter {

    fun parseFile(file: File, sourceType: ImportSourceType): List<ParsedSheetTable> {
        return when (sourceType) {
            ImportSourceType.XLSX -> parseXlsx(file)
            ImportSourceType.XLS -> parseXlsWithFallback(file)
            ImportSourceType.CSV -> parseCsv(file)
            ImportSourceType.VCF -> parseVcf(file)
            ImportSourceType.SQLITE_DB, ImportSourceType.BATCH -> emptyList()
        }
    }

    /**
     * Bounded preview path for folder discovery. XLSX/CSV/VCF rows are sampled while
     * streaming; the worker later reparses the staged source in full for actual import.
     */
    fun parsePreviewFile(file: File, sourceType: ImportSourceType): List<ParsedSheetTable> =
        when (sourceType) {
            ImportSourceType.XLSX -> parseXlsxPreview(file)
            ImportSourceType.XLS -> parseXlsPreview(file)
            ImportSourceType.CSV -> parseCsvPreview(file)
            ImportSourceType.VCF -> parseVcfInternal(file, previewOnly = true)
            ImportSourceType.SQLITE_DB, ImportSourceType.BATCH -> emptyList()
        }

    private fun parseXlsxPreview(file: File): List<ParsedSheetTable> {
        val sheets = mutableListOf<ParsedSheetTable>()
        ZipFile(file).use { zip ->
            val sampledSheets = readWorkbookSheetTargets(zip).mapNotNull { (sheetName, entryPath) ->
                val entry = zip.getEntry(entryPath) ?: return@mapNotNull null
                val sampled = zip.getInputStream(entry).use(::parseWorksheetXmlSampled)
                sheetName to sampled
            }
            // Keep only shared strings actually referenced by sampled cells, not the whole
            // workbook-wide sharedStrings table.
            val requiredIndices = sampledSheets.flatMap { (_, sampled) ->
                sampled.rows + sampled.sourceTopRows + sampled.sourceBottomRows
            }.flatMap { it.asSequence() }
                .mapNotNull(::sharedStringIndex)
                .toSet()
            val sharedStrings = readSelectedSharedStrings(zip, requiredIndices)
            for ((sheetName, sampled) in sampledSheets) {
                if (sampled.rows.isNotEmpty()) {
                    fun resolveRows(rows: List<List<String>>): List<List<String>> =
                        rows.map { row ->
                            row.map { value ->
                                val index = sharedStringIndex(value)
                                if (index == null) value else sharedStrings[index].orEmpty()
                            }
                        }
                    val resolvedRows = resolveRows(sampled.rows)
                    val detected = ColumnDetector.detectColumns(resolvedRows)
                    val dataCount = (sampled.totalRows - if (detected.headerRowIndex != null) 1L else 0L)
                        .coerceAtLeast(0L)
                    sheets.add(
                        ParsedSheetTable(
                            name = sheetName,
                            headers = detected.headers,
                            rows = detected.dataRows,
                            hasHeaderRow = detected.hasHeaderRow,
                            detectedNameColumn = detected.detectedNameColumn,
                            detectedPhoneColumns = detected.detectedPhoneColumns,
                            firstDataRowNumber = detected.firstDataRowNumber,
                            sourceRowCount = dataCount,
                            sourceTopRows = resolveRows(sampled.sourceTopRows),
                            sourceBottomRows = resolveRows(sampled.sourceBottomRows)
                        )
                    )
                }
            }
        }
        return sheets
    }

    private fun sharedStringIndex(value: String): Int? =
        value.takeIf { it.startsWith(SHARED_STRING_MARKER) }
            ?.removePrefix(SHARED_STRING_MARKER)?.toIntOrNull()

    private fun readSelectedSharedStrings(zip: ZipFile, requiredIndices: Set<Int>): Map<Int, String> {
        if (requiredIndices.isEmpty()) return emptyMap()
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return emptyMap()
        val values = HashMap<Int, String>(requiredIndices.size)
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var currentIndex = -1
            var insideSi = false
            var insideText = false
            var insidePhonetic = false
            val currentText = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "si" -> {
                            currentIndex++
                            insideSi = currentIndex in requiredIndices
                            if (insideSi) currentText.setLength(0)
                        }
                        "rPh" -> insidePhonetic = true
                        "t" -> if (insideSi && !insidePhonetic) insideText = true
                    }
                    XmlPullParser.TEXT -> if (insideSi && insideText && !insidePhonetic) {
                        currentText.append(parser.text ?: "")
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "t" -> insideText = false
                        "rPh" -> insidePhonetic = false
                        "si" -> {
                            if (insideSi) values[currentIndex] = currentText.toString()
                            insideSi = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return values
    }

    private fun parseWorksheetXmlSampled(input: InputStream): SampledRows {
        val sampler = RowSampleCollector(PREVIEW_SAMPLE_ROWS)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        var currentRow = mutableListOf<String>()
        var inRow = false
        var inCell = false
        var cellType = ""
        var cellColIndex = -1
        var inValueTag = false
        var inInlineTag = false
        val cellBuffer = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        inRow = true
                        currentRow = mutableListOf()
                    }
                    "c" -> if (inRow) {
                        inCell = true
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        val ref = parser.getAttributeValue(null, "r").orEmpty()
                        cellColIndex = columnRefToIndex(ref).takeIf { it >= 0 } ?: currentRow.size
                        cellBuffer.setLength(0)
                    }
                    "v" -> if (inCell) inValueTag = true
                    "t" -> if (inCell && cellType == "inlineStr") inInlineTag = true
                }
                XmlPullParser.TEXT -> if (inValueTag || inInlineTag) cellBuffer.append(parser.text ?: "")
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> inValueTag = false
                    "t" -> inInlineTag = false
                    "c" -> if (inCell) {
                        val rawVal = cellBuffer.toString().trim()
                        val resolved = when (cellType) {
                            "s" -> rawVal.toIntOrNull()?.let { SHARED_STRING_MARKER + it }.orEmpty()
                            "inlineStr", "str", "e" -> rawVal
                            "b" -> if (rawVal == "1") "true" else "false"
                            else -> normalizeExcelNumericString(rawVal)
                        }
                        while (currentRow.size <= cellColIndex) currentRow.add("")
                        currentRow[cellColIndex] = resolved.trim()
                        inCell = false
                    }
                    "row" -> if (inRow) {
                        if (currentRow.any { it.isNotBlank() }) sampler.add(currentRow)
                        inRow = false
                    }
                }
            }
            event = parser.next()
        }
        return sampler.finish()
    }

    private fun parseXlsPreview(file: File): List<ParsedSheetTable> {
        val header = file.inputStream().use { input -> readPrefix(input, 64) }
        val isZip = header.size >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        if (isZip) return if (isXlsxWorkbookPackage(file)) parseXlsxPreview(file) else emptyList()

        val oleSignature = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        )
        if (header.size >= oleSignature.size &&
            header.copyOfRange(0, oleSignature.size).contentEquals(oleSignature)
        ) {
            require(file.length() <= MAX_BINARY_XLS_PREVIEW_BYTES) {
                "تجاوز ملف XLS الثنائي سقف المعاينة الآمن البالغ 15 MiB؛ لم يُفتح في الذاكرة."
            }
            return parseBinaryXlsPreview(file)
        }

        val textPrefix = String(header, Charsets.UTF_8).trimStart()
        return if (textPrefix.startsWith("<?xml", ignoreCase = true) ||
            textPrefix.startsWith("<Workbook", ignoreCase = true)
        ) {
            parseSpreadsheetMlXmlPreview(file)
        } else {
            parseCsvPreview(file)
        }
    }

    private fun parseBinaryXlsPreview(file: File): List<ParsedSheetTable> {
        val sheets = mutableListOf<ParsedSheetTable>()
        val settings = WorkbookSettings().apply {
            encoding = "Cp1256"
            setSuppressWarnings(true)
        }
        var workbook: Workbook? = null
        try {
            workbook = Workbook.getWorkbook(file, settings)
            for (sheet in workbook.sheets) {
                val rowCount = sheet.rows
                val columnCount = sheet.columns
                if (rowCount == 0 || columnCount == 0) continue
                val sampler = RowSampleCollector(PREVIEW_SAMPLE_ROWS)
                for (rowIndex in 0 until rowCount) {
                    val row = MutableList(columnCount) { columnIndex ->
                        val cell = sheet.getCell(columnIndex, rowIndex)
                        when (cell.type) {
                            CellType.NUMBER, CellType.NUMBER_FORMULA -> {
                                val number = (cell as? NumberCell)?.value
                                if (number != null) {
                                    val decimal = BigDecimal.valueOf(number).stripTrailingZeros()
                                    if (decimal.scale() <= 0) decimal.toPlainString()
                                    else cell.contents.trim()
                                } else cell.contents.trim()
                            }
                            else -> cell.contents?.trim().orEmpty()
                        }
                    }
                    if (row.any(String::isNotBlank)) sampler.add(row)
                }
                val sampled = sampler.finish()
                if (sampled.rows.isNotEmpty()) {
                    val detected = ColumnDetector.detectColumns(sampled.rows)
                    val dataCount = (sampled.totalRows -
                        if (detected.headerRowIndex != null) 1L else 0L).coerceAtLeast(0L)
                    sheets += ParsedSheetTable(
                        name = sheet.name.ifBlank { "ورقة" },
                        headers = detected.headers,
                        rows = detected.dataRows,
                        hasHeaderRow = detected.hasHeaderRow,
                        detectedNameColumn = detected.detectedNameColumn,
                        detectedPhoneColumns = detected.detectedPhoneColumns,
                        firstDataRowNumber = detected.firstDataRowNumber,
                        sourceRowCount = dataCount,
                        sourceTopRows = sampled.sourceTopRows,
                        sourceBottomRows = sampled.sourceBottomRows
                    )
                }
            }
        } finally {
            workbook?.close()
        }
        return sheets
    }

    private fun parseSpreadsheetMlXmlPreview(file: File): List<ParsedSheetTable> {
        val sheets = mutableListOf<ParsedSheetTable>()
        file.inputStream().use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var currentSheetName = "ورقة 1"
            var sampler = RowSampleCollector(PREVIEW_SAMPLE_ROWS)
            var currentRow = mutableListOf<String>()
            var inData = false
            val buffer = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when {
                        parser.name.endsWith("Worksheet") -> {
                            currentSheetName = parser.getAttributeValue(null, "ss:Name")
                                ?: parser.getAttributeValue(null, "Name")
                                ?: "ورقة " + (sheets.size + 1)
                            sampler = RowSampleCollector(PREVIEW_SAMPLE_ROWS)
                        }
                        parser.name.endsWith("Row") -> currentRow = mutableListOf()
                        parser.name.endsWith("Data") -> {
                            inData = true
                            buffer.setLength(0)
                        }
                    }
                    XmlPullParser.TEXT -> if (inData) buffer.append(parser.text ?: "")
                    XmlPullParser.END_TAG -> when {
                        parser.name.endsWith("Data") -> {
                            inData = false
                            currentRow.add(buffer.toString().trim())
                        }
                        parser.name.endsWith("Row") -> {
                            if (currentRow.any(String::isNotBlank)) sampler.add(currentRow)
                        }
                        parser.name.endsWith("Worksheet") -> {
                            val sampled = sampler.finish()
                            if (sampled.rows.isNotEmpty()) {
                                val detected = ColumnDetector.detectColumns(sampled.rows)
                                val dataCount = (sampled.totalRows -
                                    if (detected.headerRowIndex != null) 1L else 0L).coerceAtLeast(0L)
                                sheets += ParsedSheetTable(
                                    name = currentSheetName,
                                    headers = detected.headers,
                                    rows = detected.dataRows,
                                    hasHeaderRow = detected.hasHeaderRow,
                                    detectedNameColumn = detected.detectedNameColumn,
                                    detectedPhoneColumns = detected.detectedPhoneColumns,
                                    firstDataRowNumber = detected.firstDataRowNumber,
                                    sourceRowCount = dataCount,
                                    sourceTopRows = sampled.sourceTopRows,
                                    sourceBottomRows = sampled.sourceBottomRows
                                )
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return sheets
    }

    private const val SHARED_STRING_MARKER = "\u0000DALIL_SHARED_STRING:"

    private fun parseCsvPreview(file: File): List<ParsedSheetTable> {
        val input = file.inputStream()
        val prefix = try {
            readPrefix(input, SNIFF_BYTES)
        } catch (error: Exception) {
            input.close()
            throw error
        }
        val (charset, offset) = detectCharset(prefix)
        val prefixText = String(prefix, offset, prefix.size - offset, charset)
        val delimiter = detectCsvDelimiter(prefixText)
        val replay = java.io.SequenceInputStream(
            ByteArrayInputStream(prefix.copyOfRange(offset, prefix.size)),
            input
        )
        val sampler = RowSampleCollector(PREVIEW_SAMPLE_ROWS)
        BufferedReader(InputStreamReader(replay, charset)).use { reader ->
            var field = StringBuilder()
            var row = mutableListOf<String>()
            var quoted = false
            while (true) {
                val value = reader.read()
                if (value < 0) break
                val ch = value.toChar()
                when {
                    ch == '"' -> {
                        if (quoted) {
                            reader.mark(1)
                            val next = reader.read()
                            if (next == '"'.code) field.append('"')
                            else {
                                quoted = false
                                if (next >= 0) reader.reset()
                            }
                        } else quoted = true
                    }
                    ch == delimiter && !quoted -> {
                        row.add(field.toString().trim())
                        field = StringBuilder()
                    }
                    (ch == '\n' || ch == '\r') && !quoted -> {
                        if (ch == '\r') {
                            reader.mark(1)
                            val next = reader.read()
                            if (next != '\n'.code && next >= 0) reader.reset()
                        }
                        row.add(field.toString().trim())
                        field = StringBuilder()
                        if (row.any(String::isNotBlank)) sampler.add(row)
                        row = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            if (field.isNotEmpty() || row.isNotEmpty()) {
                row.add(field.toString().trim())
                if (row.any(String::isNotBlank)) sampler.add(row)
            }
        }
        val sampled = sampler.finish()
        if (sampled.rows.isEmpty()) return emptyList()
        val detected = ColumnDetector.detectColumns(sampled.rows)
        val dataCount = (sampled.totalRows - if (detected.headerRowIndex != null) 1L else 0L)
            .coerceAtLeast(0L)
        return listOf(
            ParsedSheetTable(
                name = "CSV",
                headers = detected.headers,
                rows = detected.dataRows,
                hasHeaderRow = detected.hasHeaderRow,
                detectedNameColumn = detected.detectedNameColumn,
                detectedPhoneColumns = detected.detectedPhoneColumns,
                firstDataRowNumber = detected.firstDataRowNumber,
                sourceRowCount = dataCount,
                sourceTopRows = sampled.sourceTopRows,
                sourceBottomRows = sampled.sourceBottomRows
            )
        )
    }

    private fun readPrefix(input: InputStream, maximumBytes: Int): ByteArray {
        val output = ByteArray(maximumBytes)
        var offset = 0
        while (offset < maximumBytes) {
            val count = input.read(output, offset, maximumBytes - offset)
            if (count <= 0) break
            offset += count
        }
        return output.copyOf(offset)
    }

    private data class SampledRows(
        val rows: List<List<String>>,
        val totalRows: Long,
        val sourceTopRows: List<List<String>> = emptyList(),
        val sourceBottomRows: List<List<String>> = emptyList()
    )

    private class RowSampleCollector(private val maximumRows: Int) {
        private val random = kotlin.random.Random(0)
        private val sourceTopRows = mutableListOf<List<String>>()
        private val sourceBottomRows = mutableListOf<List<String>>()
        private val headCount = maximumRows / 2
        private val tailCount = maximumRows - headCount
        private val head = mutableListOf<Pair<Long, List<String>>>()
        private val reservoir = MutableList<Pair<Long, List<String>>?>(tailCount) { null }
        var totalRows: Long = 0L
            private set

        fun add(row: List<String>) {
            if (row.none(String::isNotBlank)) return
            totalRows++
            val copy = row.toList()
            if (sourceTopRows.size < CLASSIFICATION_EDGE_ROWS) sourceTopRows += copy
            sourceBottomRows += copy
            if (sourceBottomRows.size > CLASSIFICATION_EDGE_ROWS) sourceBottomRows.removeAt(0)
            val indexedRow = (totalRows - 1L) to copy
            if (head.size < headCount) {
                head += indexedRow
                return
            }
            if (tailCount == 0) return
            val seenTail = totalRows - headCount
            val slot = random.nextLong(seenTail)
            if (slot < tailCount.toLong()) {
                reservoir[slot.toInt()] = indexedRow
            }
        }

        fun finish(): SampledRows = SampledRows(
            rows = (head + reservoir.filterNotNull()).sortedBy { it.first }.map { it.second },
            totalRows = totalRows,
            sourceTopRows = sourceTopRows.toList(),
            sourceBottomRows = sourceBottomRows.toList()
        )
    }

    private const val PREVIEW_SAMPLE_ROWS = 100

    /**
     * Hashes logical workbook values, not the filename or ZIP/container metadata.
     * Identical sheets and cell values therefore have the same identity when renamed or repacked.
     */
    fun computeContentHash(sheets: List<ParsedSheetTable>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fun add(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val size = bytes.size
            digest.update((size ushr 24).toByte())
            digest.update((size ushr 16).toByte())
            digest.update((size ushr 8).toByte())
            digest.update(size.toByte())
            digest.update(bytes)
        }
        add(sheets.size.toString())
        sheets.forEach { sheet ->
            add(sheet.name)
            add(if (sheet.hasHeaderRow) "header" else "no-header")
            add(sheet.headers.size.toString())
            sheet.headers.forEach(::add)
            add(sheet.rows.size.toString())
            sheet.rows.forEach { row ->
                add(row.size.toString())
                row.forEach(::add)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun detectSourceType(fileName: String, headerBytes: ByteArray): ImportSourceType? {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".xlsx") -> ImportSourceType.XLSX
            lower.endsWith(".xls") -> ImportSourceType.XLS
            lower.endsWith(".csv") || lower.endsWith(".tsv") -> ImportSourceType.CSV
            lower.endsWith(".vcf") -> ImportSourceType.VCF
            lower.endsWith(".db") || lower.endsWith(".sqlite") || lower.endsWith(".sqlite3") ->
                ImportSourceType.SQLITE_DB
            headerBytes.size >= 15 &&
                String(headerBytes.copyOfRange(0, 15), Charsets.US_ASCII) == "SQLite format 3" ->
                ImportSourceType.SQLITE_DB
            headerBytes.size >= 4 &&
                headerBytes[0] == 0x50.toByte() && headerBytes[1] == 0x4B.toByte() ->
                ImportSourceType.XLSX
            headerBytes.size >= 4 &&
                headerBytes[0] == 0xD0.toByte() && headerBytes[1] == 0xCF.toByte() ->
                ImportSourceType.XLS
            else -> null
        }
    }

    /**
     * Content-aware source detection for folder scans. ZIP archives are never import
     * sources: a PK signature is accepted only after the Excel workbook entry is verified.
     */
    fun detectSourceType(fileName: String, mimeType: String?, file: File): ImportSourceType? {
        val lower = fileName.lowercase(Locale.ROOT)
        if (lower.endsWith(".zip")) return null
        if (!file.isFile || file.length() <= 0L) return null

        val prefix = file.inputStream().use { input -> readPrefix(input, SNIFF_BYTES) }
        val oleSignature = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        )
        val isOle = prefix.size >= oleSignature.size &&
            prefix.copyOfRange(0, oleSignature.size).contentEquals(oleSignature)
        val isZip = prefix.size >= 4 && prefix[0] == 0x50.toByte() && prefix[1] == 0x4B.toByte()
        val mime = mimeType.orEmpty().lowercase(Locale.ROOT)
        val text = runCatching {
            val (charset, offset) = detectCharset(prefix)
            String(prefix, offset, prefix.size - offset, charset)
                .trimStart('\uFEFF', '\u0000', ' ', '\t', '\r', '\n')
        }.getOrDefault("")

        val xlsxPackage = isZip && isXlsxWorkbookPackage(file)
        val vCard = text.startsWith("BEGIN:VCARD", ignoreCase = true)
        val delimited = looksLikeDelimitedText(text)

        return when {
            lower.endsWith(".xlsx") || lower.endsWith(".xlsm") ->
                ImportSourceType.XLSX.takeIf { xlsxPackage }
            lower.endsWith(".xls") -> when {
                isOle -> ImportSourceType.XLS
                text.startsWith("<?xml", ignoreCase = true) || text.startsWith("<Workbook", ignoreCase = true) ->
                    ImportSourceType.XLS
                else -> null
            }
            lower.endsWith(".csv") || lower.endsWith(".tsv") ->
                ImportSourceType.CSV.takeIf { delimited }
            lower.endsWith(".vcf") -> ImportSourceType.VCF.takeIf { vCard }
            isZip -> ImportSourceType.XLSX.takeIf { xlsxPackage }
            isOle -> ImportSourceType.XLS
            vCard -> ImportSourceType.VCF
            mime.contains("vcard") -> ImportSourceType.VCF.takeIf { vCard }
            mime.contains("spreadsheetml") || mime.contains("ms-excel") ->
                when {
                    xlsxPackage -> ImportSourceType.XLSX
                    isOle -> ImportSourceType.XLS
                    else -> null
                }
            mime.contains("csv") || mime.contains("tab-separated") ->
                ImportSourceType.CSV.takeIf { delimited }
            delimited -> ImportSourceType.CSV
            else -> null
        }
    }

    private fun isXlsxWorkbookPackage(file: File): Boolean = runCatching {
        ZipFile(file).use { zip -> zip.getEntry("xl/workbook.xml") != null }
    }.getOrDefault(false)

    private fun looksLikeDelimitedText(sample: String): Boolean {
        val lines = sample.lineSequence().filter { it.isNotBlank() }.take(8).toList()
        if (lines.size < 2) return false
        val delimiter = detectCsvDelimiter(lines.joinToString("\n"))
        val widths = lines.map { line ->
            var quoted = false
            var separators = 0
            line.forEach { ch ->
                when {
                    ch == '"' -> quoted = !quoted
                    ch == delimiter && !quoted -> separators++
                }
            }
            separators + 1
        }
        return widths.count { it >= 2 } >= 2 && widths.distinct().size <= 2
    }

    private const val SNIFF_BYTES = 64 * 1024
    private const val MAX_BINARY_XLS_PREVIEW_BYTES = 15L * 1024L * 1024L
    private const val CLASSIFICATION_EDGE_ROWS = 5

    // ==================== XLSX Streaming Parser ====================
    fun parseXlsx(file: File): List<ParsedSheetTable> {
        val sheets = mutableListOf<ParsedSheetTable>()
        ZipFile(file).use { zip ->
            val sharedStrings = readSharedStrings(zip)
            val sheetEntries = readWorkbookSheetTargets(zip)

            for ((sheetName, entryPath) in sheetEntries) {
                val entry = zip.getEntry(entryPath) ?: continue
                val rawRows = zip.getInputStream(entry).use { input ->
                    parseWorksheetXml(input, sharedStrings)
                }
                if (rawRows.isNotEmpty()) {
                    val detected = ColumnDetector.detectColumns(rawRows)
                    sheets.add(
                        ParsedSheetTable(
                            name = sheetName,
                            headers = detected.headers,
                            rows = detected.dataRows,
                            hasHeaderRow = detected.hasHeaderRow,
                            detectedNameColumn = detected.detectedNameColumn,
                            detectedPhoneColumns = detected.detectedPhoneColumns,
                            firstDataRowNumber = detected.firstDataRowNumber,
                            sourceTopRows = rawRows.take(CLASSIFICATION_EDGE_ROWS),
                            sourceBottomRows = rawRows.takeLast(CLASSIFICATION_EDGE_ROWS)
                        )
                    )
                }
            }
        }
        return sheets
    }

    private fun readSharedStrings(zip: ZipFile): List<String> {
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return emptyList()
        val list = ArrayList<String>()
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")

            var eventType = parser.eventType
            var insideSi = false
            var insideT = false
            var insidePhonetic = false
            val currentText = StringBuilder()

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "si" -> {
                                insideSi = true
                                currentText.setLength(0)
                            }
                            "rPh" -> insidePhonetic = true
                            "t" -> if (insideSi && !insidePhonetic) insideT = true
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (insideT && !insidePhonetic) {
                            currentText.append(parser.text ?: "")
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "t" -> insideT = false
                            "rPh" -> insidePhonetic = false
                            "si" -> {
                                list.add(currentText.toString())
                                insideSi = false
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
        }
        return list
    }

    private fun readWorkbookSheetTargets(zip: ZipFile): List<Pair<String, String>> {
        val relsMap = mutableMapOf<String, String>()
        val relsEntry = zip.getEntry("xl/_rels/workbook.xml.rels")
        if (relsEntry != null) {
            zip.getInputStream(relsEntry).use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, "UTF-8")
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                        val id = parser.getAttributeValue(null, "Id")
                        val target = parser.getAttributeValue(null, "Target")
                        if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                            val normalizedTarget = target.trimStart('/').let {
                                if (it.startsWith("xl/")) it else "xl/$it"
                            }
                            relsMap[id] = normalizedTarget
                        }
                    }
                    event = parser.next()
                }
            }
        }

        val sheets = mutableListOf<Pair<String, String>>()
        val wbEntry = zip.getEntry("xl/workbook.xml")
        if (wbEntry != null) {
            zip.getInputStream(wbEntry).use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, "UTF-8")
                var event = parser.eventType
                var index = 1
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                        val name = parser.getAttributeValue(null, "name") ?: "ورقة $index"
                        val rId = parser.getAttributeValue(null, "r:id")
                            ?: (0 until parser.attributeCount)
                                .firstOrNull { parser.getAttributeName(it).endsWith("id") && parser.getAttributeValue(it).startsWith("rId") }
                                ?.let { parser.getAttributeValue(it) }
                        val target = rId?.let { relsMap[it] } ?: "xl/worksheets/sheet$index.xml"
                        sheets.add(name to target)
                        index++
                    }
                    event = parser.next()
                }
            }
        }

        if (sheets.isEmpty()) {
            val entries = zip.entries().toList()
                .filter { it.name.startsWith("xl/worksheets/sheet") && it.name.endsWith(".xml") }
                .sortedBy { it.name }
            entries.forEachIndexed { i, entry ->
                sheets.add("ورقة ${i + 1}" to entry.name)
            }
        }
        return sheets
    }

    private fun parseWorksheetXml(
        input: InputStream,
        sharedStrings: List<String>
    ): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")

        var event = parser.eventType
        var currentRow = mutableListOf<String>()
        var inRow = false
        var inCell = false
        var cellType = ""
        var cellColIndex = -1
        var inValueTag = false
        var inInlineTag = false
        val cellBuffer = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> {
                            inRow = true
                            currentRow = mutableListOf()
                        }
                        "c" -> if (inRow) {
                            inCell = true
                            cellType = parser.getAttributeValue(null, "t").orEmpty()
                            val ref = parser.getAttributeValue(null, "r").orEmpty()
                            cellColIndex = columnRefToIndex(ref).takeIf { it >= 0 } ?: currentRow.size
                            cellBuffer.setLength(0)
                        }
                        "v" -> if (inCell) inValueTag = true
                        "t" -> if (inCell && cellType == "inlineStr") inInlineTag = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inValueTag || inInlineTag) {
                        cellBuffer.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v" -> inValueTag = false
                        "t" -> inInlineTag = false
                        "c" -> if (inCell) {
                            val rawVal = cellBuffer.toString().trim()
                            val resolved = when (cellType) {
                                "s" -> rawVal.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
                                "inlineStr", "str", "e" -> rawVal
                                "b" -> if (rawVal == "1") "true" else "false"
                                else -> normalizeExcelNumericString(rawVal)
                            }
                            while (currentRow.size <= cellColIndex) {
                                currentRow.add("")
                            }
                            currentRow[cellColIndex] = resolved.trim()
                            inCell = false
                        }
                        "row" -> if (inRow) {
                            if (currentRow.any { it.isNotBlank() }) {
                                rows.add(currentRow)
                            }
                            inRow = false
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun columnRefToIndex(ref: String): Int {
        if (ref.isEmpty()) return -1
        var index = 0
        var foundLetter = false
        for (ch in ref) {
            if (ch in 'A'..'Z' || ch in 'a'..'z') {
                foundLetter = true
                index = index * 26 + (ch.uppercaseChar().code - 'A'.code + 1)
            } else {
                break
            }
        }
        return if (foundLetter) index - 1 else -1
    }

    private fun normalizeExcelNumericString(raw: String): String {
        if (raw.isEmpty()) return ""
        return try {
            if (raw.contains('E', ignoreCase = true) || raw.endsWith(".0")) {
                val bd = BigDecimal(raw).stripTrailingZeros()
                if (bd.scale() <= 0) bd.toPlainString() else raw
            } else {
                raw
            }
        } catch (_: Exception) {
            raw
        }
    }

    // ==================== XLS Parser (BIFF8 via JExcelApi + fallbacks) ====================
    fun parseXlsWithFallback(file: File): List<ParsedSheetTable> {
        val header = file.inputStream().use { input ->
            val buf = ByteArray(64)
            val read = input.read(buf)
            if (read > 0) buf.copyOf(read) else ByteArray(0)
        }
        // Check if file with .xls extension is actually PKZIP (.xlsx)
        if (header.size >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) {
            return parseXlsx(file)
        }
        // Check if OLE2 BIFF8 (.xls)
        if (header.size >= 4 && header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte()) {
            return parseBinaryXls(file)
        }
        // Fallback for XML Spreadsheet / CSV disguised as .xls
        val textPrefix = String(header, Charsets.UTF_8).trimStart()
        return if (textPrefix.startsWith("<?xml", ignoreCase = true) || textPrefix.startsWith("<Workbook", ignoreCase = true)) {
            parseSpreadsheetMlXml(file)
        } else {
            parseCsv(file)
        }
    }

    private fun parseBinaryXls(file: File): List<ParsedSheetTable> {
        val sheets = mutableListOf<ParsedSheetTable>()
        val settings = WorkbookSettings().apply {
            encoding = "Cp1256"
            setSuppressWarnings(true)
        }
        var workbook: Workbook? = null
        try {
            workbook = Workbook.getWorkbook(file, settings)
            for (sheet in workbook.sheets) {
                val rowCount = sheet.rows
                val colCount = sheet.columns
                if (rowCount == 0 || colCount == 0) continue

                val rawRows = mutableListOf<List<String>>()
                for (r in 0 until rowCount) {
                    val rowCells = MutableList(colCount) { c ->
                        val cell = sheet.getCell(c, r)
                        when (cell.type) {
                            CellType.NUMBER, CellType.NUMBER_FORMULA -> {
                                val num = (cell as? NumberCell)?.value
                                if (num != null) {
                                    val bd = BigDecimal.valueOf(num).stripTrailingZeros()
                                    if (bd.scale() <= 0) bd.toPlainString() else cell.contents.trim()
                                } else {
                                    cell.contents.trim()
                                }
                            }
                            else -> cell.contents?.trim().orEmpty()
                        }
                    }
                    if (rowCells.any { it.isNotBlank() }) {
                        rawRows.add(rowCells)
                    }
                }
                if (rawRows.isNotEmpty()) {
                    val detected = ColumnDetector.detectColumns(rawRows)
                    sheets.add(
                        ParsedSheetTable(
                            name = sheet.name.ifBlank { "ورقة" },
                            headers = detected.headers,
                            rows = detected.dataRows,
                            hasHeaderRow = detected.hasHeaderRow,
                            detectedNameColumn = detected.detectedNameColumn,
                            detectedPhoneColumns = detected.detectedPhoneColumns,
                            firstDataRowNumber = detected.firstDataRowNumber,
                            sourceTopRows = rawRows.take(CLASSIFICATION_EDGE_ROWS),
                            sourceBottomRows = rawRows.takeLast(CLASSIFICATION_EDGE_ROWS)
                        )
                    )
                }
            }
        } finally {
            workbook?.close()
        }
        return sheets
    }

    private fun parseSpreadsheetMlXml(file: File): List<ParsedSheetTable> {
        val sheets = mutableListOf<ParsedSheetTable>()
        file.inputStream().use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var currentSheetName = "ورقة 1"
            var currentRows = mutableListOf<List<String>>()
            var currentRow = mutableListOf<String>()
            var inData = false
            val buf = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when {
                        parser.name.endsWith("Worksheet") -> {
                            currentSheetName = parser.getAttributeValue(null, "ss:Name")
                                ?: parser.getAttributeValue(null, "Name")
                                ?: "ورقة ${sheets.size + 1}"
                            currentRows = mutableListOf()
                        }
                        parser.name.endsWith("Row") -> currentRow = mutableListOf()
                        parser.name.endsWith("Data") -> {
                            inData = true
                            buf.setLength(0)
                        }
                    }
                    XmlPullParser.TEXT -> if (inData) buf.append(parser.text ?: "")
                    XmlPullParser.END_TAG -> when {
                        parser.name.endsWith("Data") -> {
                            inData = false
                            currentRow.add(buf.toString().trim())
                        }
                        parser.name.endsWith("Row") -> {
                            if (currentRow.any { it.isNotBlank() }) currentRows.add(currentRow)
                        }
                        parser.name.endsWith("Worksheet") -> {
                            if (currentRows.isNotEmpty()) {
                                val detected = ColumnDetector.detectColumns(currentRows)
                                sheets.add(
                                    ParsedSheetTable(
                                        name = currentSheetName,
                                        headers = detected.headers,
                                        rows = detected.dataRows,
                                        hasHeaderRow = detected.hasHeaderRow,
                                        detectedNameColumn = detected.detectedNameColumn,
                                        detectedPhoneColumns = detected.detectedPhoneColumns,
                                        firstDataRowNumber = detected.firstDataRowNumber,
                                        sourceTopRows = currentRows.take(CLASSIFICATION_EDGE_ROWS),
                                        sourceBottomRows = currentRows.takeLast(CLASSIFICATION_EDGE_ROWS)
                                    )
                                )
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return sheets
    }

    // ==================== CSV Parser (UTF-8 / UTF-16 / Windows-1256) ====================
    fun parseCsv(file: File): List<ParsedSheetTable> {
        val bytes = file.readBytes()
        if (bytes.isEmpty()) return emptyList()

        val (charset, startOffset) = detectCharset(bytes)
        val text = String(bytes, startOffset, bytes.size - startOffset, charset)
        if (text.isBlank()) return emptyList()

        val delimiter = detectCsvDelimiter(text)
        val rawRows = parseCsvText(text, delimiter)
        if (rawRows.isEmpty()) return emptyList()

        val detected = ColumnDetector.detectColumns(rawRows)
        return listOf(
            ParsedSheetTable(
                name = "CSV",
                headers = detected.headers,
                rows = detected.dataRows,
                hasHeaderRow = detected.hasHeaderRow,
                detectedNameColumn = detected.detectedNameColumn,
                detectedPhoneColumns = detected.detectedPhoneColumns,
                firstDataRowNumber = detected.firstDataRowNumber,
                sourceTopRows = rawRows.take(CLASSIFICATION_EDGE_ROWS),
                sourceBottomRows = rawRows.takeLast(CLASSIFICATION_EDGE_ROWS)
            )
        )
    }

    private fun detectCharset(bytes: ByteArray): Pair<Charset, Int> {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return Charsets.UTF_8 to 3
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return Charsets.UTF_16LE to 2
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return Charsets.UTF_16BE to 2
        }
        // Check if valid UTF-8; otherwise fall back to Windows-1256 for Arabic legacy CSV
        return if (isLikelyValidUtf8(bytes)) {
            Charsets.UTF_8 to 0
        } else {
            runCatching { Charset.forName("windows-1256") }.getOrDefault(Charsets.UTF_8) to 0
        }
    }

    private fun isLikelyValidUtf8(bytes: ByteArray): Boolean {
        var i = 0
        val limit = minOf(bytes.size, 8192)
        while (i < limit) {
            val b = bytes[i].toInt() and 0xFF
            val follow = when {
                b <= 0x7F -> 0
                b in 0xC2..0xDF -> 1
                b in 0xE0..0xEF -> 2
                b in 0xF0..0xF4 -> 3
                else -> return false
            }
            if (i + follow >= bytes.size) break
            for (k in 1..follow) {
                val next = bytes[i + k].toInt() and 0xFF
                if ((next and 0xC0) != 0x80) return false
            }
            i += follow + 1
        }
        return true
    }

    private fun detectCsvDelimiter(text: String): Char {
        val sampleLines = text.lineSequence().take(5).joinToString("\n")
        val candidates = listOf(',', ';', '\t', '|')
        return candidates.maxByOrNull { delim -> sampleLines.count { it == delim } } ?: ','
    }

    private fun parseCsvText(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    currentRow.add(field.toString().trim())
                    field.setLength(0)
                }
                (ch == '\n' || ch == '\r') && !inQuotes -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    currentRow.add(field.toString().trim())
                    field.setLength(0)
                    if (currentRow.any { it.isNotBlank() }) {
                        rows.add(currentRow)
                    }
                    currentRow = mutableListOf()
                }
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString().trim())
            if (currentRow.any { it.isNotBlank() }) {
                rows.add(currentRow)
            }
        }
        return rows
    }

    // ==================== VCF (vCard) Parser ====================
    fun parseVcf(file: File): List<ParsedSheetTable> = parseVcfInternal(file, previewOnly = false)

    private fun parseVcfInternal(file: File, previewOnly: Boolean): List<ParsedSheetTable> {
        val allContacts = mutableListOf<List<String>>()
        val sample = RowSampleCollector(PREVIEW_SAMPLE_ROWS)
        var maxPhones = 1
        var inCard = false
        var fnName = ""
        var nName = ""
        val phones = mutableListOf<String>()

        fun finishCard() {
            if (inCard) {
                val finalName = fnName.ifBlank { nName }.trim()
                if (finalName.isNotBlank() || phones.isNotEmpty()) {
                    val row = listOf(finalName) + phones.toList()
                    if (previewOnly) sample.add(row) else allContacts.add(row)
                    maxPhones = maxOf(maxPhones, phones.size)
                }
            }
            inCard = false
        }

        fun processLine(rawLine: String) {
            val trimmed = rawLine.trim()
            when {
                trimmed.equals("BEGIN:VCARD", ignoreCase = true) -> {
                    inCard = true
                    fnName = ""
                    nName = ""
                    phones.clear()
                }
                trimmed.equals("END:VCARD", ignoreCase = true) -> finishCard()
                inCard -> {
                    val colonIdx = trimmed.indexOf(':')
                    if (colonIdx > 0) {
                        val propHeader = trimmed.substring(0, colonIdx).uppercase(Locale.US)
                        val propValue = trimmed.substring(colonIdx + 1)
                        val decodedVal = if (propHeader.contains("QUOTED-PRINTABLE")) {
                            decodeQuotedPrintableUtf8(propValue)
                        } else propValue
                        when (propHeader.substringBefore(';')) {
                            "FN" -> fnName = decodedVal.trim()
                            "N" -> if (nName.isBlank()) {
                                nName = decodedVal.split(';').filter(String::isNotBlank).joinToString(" ").trim()
                            }
                            "TEL" -> decodedVal.trim().takeIf(String::isNotBlank)?.let(phones::add)
                        }
                    }
                }
            }
        }

        file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
            var pending = ""
            while (true) {
                val line = reader.readLine() ?: break
                if (pending.isNotEmpty() &&
                    (line.startsWith(" ") || line.startsWith("\t") || pending.endsWith("="))
                ) {
                    pending = pending.removeSuffix("=") + line.trimStart()
                } else {
                    if (pending.isNotEmpty()) processLine(pending)
                    pending = line
                }
            }
            if (pending.isNotEmpty()) processLine(pending)
            if (inCard) finishCard()
        }

        val records = if (previewOnly) sample.finish() else SampledRows(allContacts, allContacts.size.toLong())
        if (records.rows.isEmpty()) return emptyList()
        val headers = buildList {
            add("الاسم")
            for (i in 1..maxPhones) add("الهاتف $i")
        }
        val rows = records.rows.map { contact ->
            List(1 + maxPhones) { index -> contact.getOrNull(index).orEmpty() }
        }
        return listOf(
            ParsedSheetTable(
                name = "VCF",
                headers = headers,
                rows = rows,
                hasHeaderRow = true,
                detectedNameColumn = 0,
                detectedPhoneColumns = (1..maxPhones).toList(),
                firstDataRowNumber = 1,
                sourceRowCount = records.totalRows
            )
        )
    }

    private fun decodeQuotedPrintableUtf8(input: String): String {
        val out = ArrayList<Byte>(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '=' && i + 2 < input.length) {
                val hex = input.substring(i + 1, i + 3)
                val byteVal = hex.toIntOrNull(16)
                if (byteVal != null) {
                    out.add(byteVal.toByte())
                    i += 3
                    continue
                }
            }
            out.addAll(ch.toString().toByteArray(Charsets.UTF_8).toList())
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
