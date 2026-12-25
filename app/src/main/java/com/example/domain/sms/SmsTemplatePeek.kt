package com.example.domain.sms

import android.util.Xml
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import jxl.Workbook
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import java.util.zip.ZipFile

/**
 * Random-access SMS template gate. XLSX worksheet streams are opened directly from ZipFile,
 * so closing a partially consumed XML entry never drains/decompresses the remaining worksheet.
 */
internal object SmsTemplatePeek {
    private const val HEADER_SCAN_ROWS = 60
    private const val VALID_DATA_ROWS_AFTER_HEADER = 5
    private const val MAX_SHARED_STRINGS = 1_000
    private const val MAX_COLUMNS = 256
    private const val SHARED_PREFIX = "__SMS_SHARED_INDEX__:"
    private val worksheetPath = Regex("""xl/worksheets/[^/]+\.xml""")

    fun inspect(fileName: String, file: File): SmsTemplatePeekResult {
        if (!file.isFile || file.length() <= 0L) return SmsTemplatePeekResult.NO_MATCH
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "xlsx", "xlsm" -> inspectXlsx(fileName, file)
            "xls" -> inspectXls(fileName, file)
            else -> SmsTemplatePeekResult.NO_MATCH
        }
    }

    /** Compatibility overload for callers/tests that supply a byte stream. */
    fun inspect(fileName: String, input: InputStream): SmsTemplatePeekResult {
        val extension = fileName.substringAfterLast('.', "xlsx").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "xlsx"
        val temporary = runCatching { File.createTempFile("sms-template-peek-", ".$extension") }
            .getOrElse { return SmsTemplatePeekResult.INDETERMINATE }
        return try {
            FileInputStream(temporary).close()
            temporary.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            inspect(fileName, temporary)
        } catch (_: Exception) {
            SmsTemplatePeekResult.INDETERMINATE
        } finally {
            temporary.delete()
        }
    }

    private fun inspectXlsx(fileName: String, file: File): SmsTemplatePeekResult {
        return try {
            ZipFile(file).use { zip ->
                if (zip.getEntry("xl/workbook.xml") == null) return SmsTemplatePeekResult.NO_MATCH
                val sharedStringsEntry = zip.getEntry("xl/sharedStrings.xml")
                val sharedStrings = if (sharedStringsEntry == null) emptyMap() else {
                    readSharedStrings(zip.getInputStream(sharedStringsEntry))
                }
                var sawWorksheet = false
                var unresolvedSharedStrings = false
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !worksheetPath.matches(entry.name)) continue
                    sawWorksheet = true
                    val sheetName = entry.name.substringAfterLast('/').substringBeforeLast('.')
                    val sample = zip.getInputStream(entry).use { input ->
                        readWorksheetPrefix(input, sheetName, sharedStrings)
                    }
                    val unresolved = sample.any { row ->
                        row.cells.any { it.startsWith(SHARED_PREFIX) }
                    }
                    unresolvedSharedStrings = unresolvedSharedStrings || unresolved
                    if (!unresolved && isStrictSmsTemplate(fileName, sample)) {
                        return SmsTemplatePeekResult.MATCH
                    }
                }
                when {
                    !sawWorksheet -> SmsTemplatePeekResult.NO_MATCH
                    unresolvedSharedStrings && sharedStringsEntry != null -> SmsTemplatePeekResult.INDETERMINATE
                    else -> SmsTemplatePeekResult.NO_MATCH
                }
            }
        } catch (_: Exception) {
            // An unreadable descriptor/provider is not evidence that the workbook is non-SMS.
            // Let stageIfAccepted copy it and run the authoritative staged reader.
            SmsTemplatePeekResult.INDETERMINATE
        }
    }

    private fun readSharedStrings(input: InputStream): Map<Long, String> {
        val result = HashMap<Long, String>(MAX_SHARED_STRINGS)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        input.use { source ->
            parser.setInput(source, "UTF-8")
            var event = parser.eventType
            var index = 0L
            var insideString = false
            var insideText = false
            val value = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT && index < MAX_SHARED_STRINGS) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "si" -> {
                            insideString = true
                            value.setLength(0)
                        }
                        "t" -> if (insideString) insideText = true
                    }
                    XmlPullParser.TEXT -> if (insideString && insideText) value.append(parser.text.orEmpty())
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "t" -> insideText = false
                        "si" -> if (insideString) {
                            result[index++] = value.toString()
                            insideString = false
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
        sharedStrings: Map<Long, String>
    ): List<SmsRawSpreadsheetRow> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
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
        var previousRowNumber = 0L
        var currentRowNumber = 0L
        var headerFound = false
        var dataRowsAfterHeader = 0
        var done = false

        while (event != XmlPullParser.END_DOCUMENT && !done) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        currentRowNumber = parser.getAttributeValue(null, "r")?.toLongOrNull()
                            ?: (previousRowNumber + 1L)
                        previousRowNumber = currentRowNumber
                        if (!headerFound && currentRowNumber > HEADER_SCAN_ROWS) {
                            done = true
                        } else {
                            insideRow = true
                            cells.clear()
                        }
                    }
                    "c" -> if (insideRow) {
                        insideCell = true
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        cellIndex = columnReferenceToIndex(parser.getAttributeValue(null, "r").orEmpty())
                        cellText.setLength(0)
                    }
                    "v" -> if (insideCell) insideValue = true
                    "t" -> if (insideCell && cellType == "inlineStr") insideInlineText = true
                }
                XmlPullParser.TEXT -> if (insideValue || insideInlineText) cellText.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> insideValue = false
                    "t" -> insideInlineText = false
                    "c" -> if (insideCell) {
                        if (cellIndex in 0 until MAX_COLUMNS) {
                            cells[cellIndex] = resolveCell(cellType, cellText.toString(), sharedStrings)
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
                            if (!headerFound && SmsColumnDetector.isSmsHeaderRow(values)) {
                                headerFound = true
                            } else if (headerFound) {
                                dataRowsAfterHeader++
                                if (dataRowsAfterHeader >= VALID_DATA_ROWS_AFTER_HEADER) done = true
                            }
                        }
                        insideRow = false
                    }
                }
            }
            if (!done) event = parser.next()
        }
        return rows
    }

    private fun inspectXls(fileName: String, file: File): SmsTemplatePeekResult {
        return try {
            val workbook = Workbook.getWorkbook(file)
            try {
                workbook.sheets.forEachIndexed { sheetIndex, sheet ->
                    val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
                    val rowLimit = minOf(sheet.rows, HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
                    val columnLimit = minOf(sheet.columns, MAX_COLUMNS)
                    var headerFound = false
                    var dataRowsAfterHeader = 0
                    for (rowIndex in 0 until rowLimit) {
                        if (!headerFound && rowIndex >= HEADER_SCAN_ROWS) break
                        val cells = (0 until columnLimit).map { column ->
                            sheet.getCell(column, rowIndex).contents.orEmpty()
                        }
                        if (cells.any(String::isNotBlank)) {
                            rows += SmsRawSpreadsheetRow(
                                sheet.name.ifBlank { "Sheet" + (sheetIndex + 1) },
                                rowIndex + 1L,
                                cells
                            )
                            if (!headerFound && SmsColumnDetector.isSmsHeaderRow(cells)) {
                                headerFound = true
                            } else if (headerFound) {
                                dataRowsAfterHeader++
                                if (dataRowsAfterHeader >= VALID_DATA_ROWS_AFTER_HEADER) break
                            }
                        }
                    }
                    if (isStrictSmsTemplate(fileName, rows)) return SmsTemplatePeekResult.MATCH
                }
                SmsTemplatePeekResult.NO_MATCH
            } finally {
                workbook.close()
            }
        } catch (_: Exception) {
            // Preserve candidates when the direct descriptor cannot be parsed.
            SmsTemplatePeekResult.INDETERMINATE
        }
    }

    private fun inspectDelimited(fileName: String, file: File): SmsTemplatePeekResult {
        return try {
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8)).use { reader ->
                val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS + VALID_DATA_ROWS_AFTER_HEADER)
                val delimiter = if (fileName.endsWith(".tsv", ignoreCase = true)) '\t' else ','
                var physicalLine = 0L
                var headerFound = false
                var dataRowsAfterHeader = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    physicalLine++
                    if (!headerFound && physicalLine > HEADER_SCAN_ROWS) break
                    val cells = splitDelimitedLine(if (physicalLine == 1L) line.removePrefix("\uFEFF") else line, delimiter)
                    if (cells.any(String::isNotBlank)) {
                        rows += SmsRawSpreadsheetRow(file.nameWithoutExtension, physicalLine, cells)
                        if (!headerFound && SmsColumnDetector.isSmsHeaderRow(cells)) {
                            headerFound = true
                        } else if (headerFound) {
                            dataRowsAfterHeader++
                            if (dataRowsAfterHeader >= VALID_DATA_ROWS_AFTER_HEADER) break
                        }
                    }
                }
                if (isStrictSmsTemplate(fileName, rows)) SmsTemplatePeekResult.MATCH else SmsTemplatePeekResult.NO_MATCH
            }
        } catch (_: Exception) {
            SmsTemplatePeekResult.NO_MATCH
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

    private fun isStrictSmsTemplate(fileName: String, rows: List<SmsRawSpreadsheetRow>): Boolean {
        if (rows.isEmpty()) return false
        return SheetContentClassifier.classifySmsSheet(
            rows = rows.map { it.cells },
            fileName = fileName,
            sheetName = rows.first().sheetName
        ).type == SheetContentType.SMS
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
                index = index * 26 + (ch.uppercaseChar().code - 'A'.code + 1)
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
