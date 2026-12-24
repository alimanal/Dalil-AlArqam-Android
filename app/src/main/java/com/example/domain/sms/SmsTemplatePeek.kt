package com.example.domain.sms

import android.util.Xml
import com.example.domain.importer.SheetContentClassifier
import com.example.domain.importer.SheetContentType
import jxl.Workbook
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.math.BigDecimal
import java.util.TreeMap
import java.util.zip.ZipInputStream

/**
 * Reads only a small worksheet prefix directly from the selected document stream.
 *
 * XLSX shared strings are commonly stored after worksheet XML in ZIP packages, so worksheet
 * cells retain shared-string indices until the ZIP stream reaches sharedStrings.xml. The peek
 * never writes the source to disk and never hashes it.
 */
internal object SmsTemplatePeek {
    private const val HEADER_SCAN_ROWS = 15
    private const val MAX_SHARED_STRINGS = 8_192
    private const val MAX_COLUMNS = 256
    private const val SHARED_PREFIX = "__SMS_SHARED_INDEX__:"
    private val worksheetPath = Regex("""xl/worksheets/[^/]+\.xml""")

    fun inspect(fileName: String, input: InputStream): SmsTemplatePeekResult {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "xlsx", "xlsm" -> inspectXlsx(fileName, input)
            "xls" -> inspectXls(fileName, input)
            else -> SmsTemplatePeekResult.NO_MATCH
        }
    }

    private fun inspectXlsx(fileName: String, input: InputStream): SmsTemplatePeekResult {
        return try {
            val sharedStrings = HashMap<Long, String>()
            var hasSharedStringsEntry = false
            var hasWorkbookEntry = false
            var declaredSheetCount: Int? = null
            val samples = ArrayList<List<SmsRawSpreadsheetRow>>()
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    when {
                        entry.name == "xl/workbook.xml" -> {
                            hasWorkbookEntry = true
                            declaredSheetCount = readWorkbookSheetCount(zip)
                        }
                        entry.name == "xl/sharedStrings.xml" -> {
                            hasSharedStringsEntry = true
                            readSharedStrings(zip, sharedStrings)
                        }
                        worksheetPath.matches(entry.name) -> {
                            val sheetName = entry.name.substringAfterLast('/').substringBeforeLast('.')
                            val sample = readWorksheetPrefix(zip, sheetName)
                            samples += sample
                            val sampleHasUnresolvedSharedString = sample.any { row ->
                                row.cells.any { it.startsWith(SHARED_PREFIX) && it.removePrefix(SHARED_PREFIX).toLongOrNull()?.let(sharedStrings::containsKey) != true }
                            }
                            if (!sampleHasUnresolvedSharedString && isStrictSmsTemplate(fileName, sample)) {
                                return SmsTemplatePeekResult.MATCH
                            }
                            val allSamplesResolved = samples.all { rows ->
                                rows.none { row ->
                                    row.cells.any { it.startsWith(SHARED_PREFIX) && it.removePrefix(SHARED_PREFIX).toLongOrNull()?.let(sharedStrings::containsKey) != true }
                                }
                            }
                            if (hasWorkbookEntry && declaredSheetCount != null &&
                                samples.size >= requireNotNull(declaredSheetCount) && allSamplesResolved
                            ) {
                                return SmsTemplatePeekResult.NO_MATCH
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            if (!hasWorkbookEntry || samples.isEmpty()) return SmsTemplatePeekResult.NO_MATCH
            var unresolvedSharedString = false
            for (sample in samples) {
                val resolved = sample.map { row ->
                    row.copy(cells = row.cells.map { cell ->
                        if (!cell.startsWith(SHARED_PREFIX)) {
                            cell
                        } else {
                            val index = cell.removePrefix(SHARED_PREFIX).toLongOrNull()
                            val value = index?.let(sharedStrings::get)
                            if (value == null) unresolvedSharedString = true
                            value.orEmpty()
                        }
                    })
                }
                if (isStrictSmsTemplate(fileName, resolved)) return SmsTemplatePeekResult.MATCH
            }
            if (unresolvedSharedString && hasSharedStringsEntry) {
                SmsTemplatePeekResult.INDETERMINATE
            } else {
                SmsTemplatePeekResult.NO_MATCH
            }
        } catch (_: Exception) {
            // A malformed or non-OOXML ZIP must be rejected without staging the entire file.
            SmsTemplatePeekResult.NO_MATCH
        }
    }

    private fun readWorkbookSheetCount(input: InputStream): Int {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        var count = 0
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") count++
            event = parser.next()
        }
        return count
    }

    private fun readSharedStrings(
        input: InputStream,
        destination: MutableMap<Long, String>
    ) {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")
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
                XmlPullParser.TEXT -> if (insideString && insideText) {
                    value.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> insideText = false
                    "si" -> if (insideString) {
                        destination[index] = value.toString()
                        index++
                        insideString = false
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun readWorksheetPrefix(
        input: InputStream,
        sheetName: String
    ): List<SmsRawSpreadsheetRow> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")
        val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS)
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
        var done = false

        while (event != XmlPullParser.END_DOCUMENT && !done) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        currentRowNumber = parser.getAttributeValue(null, "r")?.toLongOrNull()
                            ?: (previousRowNumber + 1L)
                        previousRowNumber = currentRowNumber
                        if (currentRowNumber > HEADER_SCAN_ROWS) {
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
                XmlPullParser.TEXT -> if (insideValue || insideInlineText) {
                    cellText.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> insideValue = false
                    "t" -> insideInlineText = false
                    "c" -> if (insideCell) {
                        if (cellIndex in 0 until MAX_COLUMNS) {
                            cells[cellIndex] = resolveCell(cellType, cellText.toString())
                        }
                        insideCell = false
                    }
                    "row" -> if (insideRow) {
                        if (cells.values.any(String::isNotBlank)) {
                            val maxColumn = cells.lastKeyOrNull() ?: -1
                            val values = if (maxColumn < 0) emptyList() else
                                (0..maxColumn).map { cells[it].orEmpty() }
                            rows += SmsRawSpreadsheetRow(sheetName, currentRowNumber, values)
                        }
                        insideRow = false
                        if (currentRowNumber >= HEADER_SCAN_ROWS) done = true
                    }
                }
            }
            if (!done) event = parser.next()
        }
        return rows
    }

    private fun inspectXls(fileName: String, input: InputStream): SmsTemplatePeekResult {
        return try {
            val workbook = Workbook.getWorkbook(input)
            try {
                workbook.sheets.forEachIndexed { sheetIndex, sheet ->
                    val rows = ArrayList<SmsRawSpreadsheetRow>(HEADER_SCAN_ROWS)
                    val rowLimit = minOf(sheet.rows, HEADER_SCAN_ROWS)
                    val columnLimit = minOf(sheet.columns, MAX_COLUMNS)
                    for (rowIndex in 0 until rowLimit) {
                        val cells = (0 until columnLimit).map { column ->
                            sheet.getCell(column, rowIndex).contents.orEmpty()
                        }
                        if (cells.any(String::isNotBlank)) {
                            rows += SmsRawSpreadsheetRow(
                                sheet.name.ifBlank { "Sheet" + (sheetIndex + 1) },
                                rowIndex + 1L,
                                cells
                            )
                        }
                    }
                    if (isStrictSmsTemplate(fileName, rows)) return SmsTemplatePeekResult.MATCH
                }
                SmsTemplatePeekResult.NO_MATCH
            } finally {
                workbook.close()
            }
        } catch (_: Exception) {
            SmsTemplatePeekResult.NO_MATCH
        }
    }

    private fun isStrictSmsTemplate(
        fileName: String,
        rows: List<SmsRawSpreadsheetRow>
    ): Boolean {
        if (rows.isEmpty()) return false
        return SheetContentClassifier.classifySmsSheet(
            rows = rows.map { it.cells },
            fileName = fileName,
            sheetName = rows.first().sheetName
        ).type == SheetContentType.SMS
    }

    private fun resolveCell(type: String, raw: String): String {
        val value = raw.trim()
        return when (type) {
            "s" -> value.toLongOrNull()?.let { SHARED_PREFIX + it }.orEmpty()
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
