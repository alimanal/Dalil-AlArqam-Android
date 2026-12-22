package com.example.domain.sms

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.math.BigDecimal
import java.util.TreeMap
import java.util.LinkedHashMap
import java.util.zip.ZipFile

data class SmsWorkbookSheet(
    val name: String,
    val entryPath: String
)

/**
 * Reads XLSX worksheets one row at a time. The workbook's shared-string table is spooled
 * to a temporary SQLite file instead of being retained as a giant in-memory List<String>.
 */
class SmsXlsxStreamingReader(
    private val file: File,
    cacheDirectory: File
) : SmsStreamingSpreadsheetReader {

    private val zip = ZipFile(file)
    private val sharedStringsFile = File.createTempFile("sms-shared-strings-", ".db", cacheDirectory)
    private val sharedStringsDb = SQLiteDatabase.openOrCreateDatabase(sharedStringsFile.absolutePath, null)
    private val sharedStringLookup: SQLiteStatement
    // [مُضاف] ذاكرة مؤقتة محدودة للنصوص المتكررة (رؤوس الأعمدة وحالات الرسائل).
    private val sharedStringCache = LinkedHashMap<Long, String>(512, 0.75f, true)

    init {
        require(file.isFile) { "ملف Excel غير موجود." }
        sharedStringsDb.execSQL(
            "CREATE TABLE shared_strings (stringIndex INTEGER PRIMARY KEY NOT NULL, value TEXT NOT NULL)"
        )
        sharedStringLookup = sharedStringsDb.compileStatement(
            "SELECT value FROM shared_strings WHERE stringIndex = ?"
        )
        spoolSharedStrings()
    }

    override fun sheets(): List<SmsWorkbookSheet> {
        val relationships = readWorkbookRelationships()
        val result = ArrayList<SmsWorkbookSheet>()
        val entry = zip.getEntry("xl/workbook.xml") ?: return result
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var fallbackIndex = 1
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                    val name = parser.getAttributeValue(null, "name") ?: "ورقة $fallbackIndex"
                    var relationshipId: String? = null
                    for (i in 0 until parser.attributeCount) {
                        if (parser.getAttributeName(i).endsWith("id")) {
                            relationshipId = parser.getAttributeValue(i)
                            break
                        }
                    }
                    val target = relationshipId?.let(relationships::get)
                        ?: "worksheets/sheet$fallbackIndex.xml"
                    result += SmsWorkbookSheet(name, normalizeSheetTarget(target))
                    fallbackIndex++
                }
                event = parser.next()
            }
        }
        return result
    }

    override suspend fun readSampleRows(sheet: SmsWorkbookSheet, maxRows: Int): List<SmsRawSpreadsheetRow> {
        val dataSampleLimit = maxRows.coerceAtLeast(1)
        val sample = ArrayList<SmsRawSpreadsheetRow>(MAX_HEADER_PREAMBLE_ROWS + dataSampleLimit)
        var detectedHeaderRow: Long? = null
        var rowsAfterHeader = 0
        forEachRow(sheet) { row ->
            sample += row
            if (detectedHeaderRow == null && SmsColumnDetector.isSmsHeaderRow(row.cells)) {
                detectedHeaderRow = row.rowNumber
            }
            val headerRow = detectedHeaderRow
            if (headerRow != null) {
                if (row.rowNumber > headerRow) rowsAfterHeader++
                rowsAfterHeader < dataSampleLimit
            } else {
                sample.size < MAX_HEADER_PREAMBLE_ROWS
            }
        }
        return sample
    }

    /** Returns the number of non-empty worksheet rows delivered to the callback. */
    override suspend fun forEachRow(
        sheet: SmsWorkbookSheet,
        onRow: suspend (SmsRawSpreadsheetRow) -> Boolean
    ): Long {
        val entry = zip.getEntry(sheet.entryPath)
            ?: throw IllegalArgumentException("ورقة Excel غير موجودة: ${sheet.name}")
        var delivered = 0L
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")

            var event = parser.eventType
            var insideRow = false
            var insideCell = false
            var insideValue = false
            var insideInlineText = false
            var cellType = ""
            var cellIndex = -1
            var nextRowNumber = 0L
            var currentRowNumber = 0L
            val row = TreeMap<Int, String>()
            val cellText = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "row" -> {
                            insideRow = true
                            row.clear()
                            currentRowNumber = parser.getAttributeValue(null, "r")?.toLongOrNull()
                                ?: (nextRowNumber + 1L)
                            nextRowNumber = currentRowNumber
                        }
                        "c" -> if (insideRow) {
                            insideCell = true
                            cellType = parser.getAttributeValue(null, "t").orEmpty()
                            val cellReference = parser.getAttributeValue(null, "r").orEmpty()
                            cellIndex = columnReferenceToIndex(cellReference)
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
                            if (cellIndex >= 0) {
                                row[cellIndex] = resolveCellValue(cellType, cellText.toString())
                            }
                            insideCell = false
                        }
                        "row" -> if (insideRow) {
                            if (row.values.any { it.isNotBlank() }) {
                                val maxColumn = row.lastKeyOrNull() ?: -1
                                val cells = if (maxColumn < 0) emptyList() else
                                    (0..maxColumn).map { row[it].orEmpty() }
                                delivered++
                                if (!onRow(SmsRawSpreadsheetRow(sheet.name, currentRowNumber, cells))) {
                                    return delivered
                                }
                            }
                            insideRow = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return delivered
    }

    private fun spoolSharedStrings() {
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        zip.getInputStream(entry).use { input ->
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var inString = false
            var inText = false
            var stringIndex = 0L
            var pending = 0
            val value = StringBuilder()
            sharedStringsDb.beginTransaction()
            try {
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> when (parser.name) {
                            "si" -> {
                                inString = true
                                value.setLength(0)
                            }
                            "t" -> if (inString) inText = true
                        }
                        XmlPullParser.TEXT -> if (inString && inText) value.append(parser.text.orEmpty())
                        XmlPullParser.END_TAG -> when (parser.name) {
                            "t" -> inText = false
                            "si" -> if (inString) {
                                val values = ContentValues().apply {
                                    put("stringIndex", stringIndex)
                                    put("value", value.toString())
                                }
                                sharedStringsDb.insertOrThrow("shared_strings", null, values)
                                stringIndex++
                                pending++
                                inString = false
                                if (pending >= 1000) {
                                    sharedStringsDb.setTransactionSuccessful()
                                    sharedStringsDb.endTransaction()
                                    sharedStringsDb.beginTransaction()
                                    pending = 0
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
                sharedStringsDb.setTransactionSuccessful()
            } finally {
                sharedStringsDb.endTransaction()
            }
        }
    }

    private fun resolveCellValue(type: String, raw: String): String {
        val value = raw.trim()
        return when (type) {
            "s" -> {
                val index = value.toLongOrNull() ?: return ""
                sharedStringCache[index] ?: run {
                    val resolved = runCatching {
                        sharedStringLookup.clearBindings()
                        sharedStringLookup.bindLong(1, index)
                        sharedStringLookup.simpleQueryForString()
                    }.getOrDefault("")
                    // [مُضاف] سقف ثابت للذاكرة حتى لا يتحول التسريع إلى تحميل جدول النصوص كاملاً.
                    if (sharedStringCache.size >= MAX_SHARED_STRING_CACHE_ENTRIES) {
                        sharedStringCache.remove(sharedStringCache.keys.first())
                    }
                    sharedStringCache[index] = resolved
                    resolved
                }
            }
            "inlineStr", "str", "e" -> raw
            "b" -> if (value == "1") "true" else "false"
            else -> normalizeNumeric(value)
        }.trim()
    }

    private fun readWorkbookRelationships(): Map<String, String> {
        val result = HashMap<String, String>()
        val entry = zip.getEntry("xl/_rels/workbook.xml.rels") ?: return result
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                    val id = parser.getAttributeValue(null, "Id")
                    val target = parser.getAttributeValue(null, "Target")
                    if (!id.isNullOrBlank() && !target.isNullOrBlank()) result[id] = target
                }
                event = parser.next()
            }
        }
        return result
    }

    private fun normalizeSheetTarget(target: String): String {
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

    private fun normalizeNumeric(value: String): String {
        if (value.isEmpty()) return value
        return runCatching {
            if (value.contains('E', true) || value.endsWith(".0")) {
                val number = BigDecimal(value).stripTrailingZeros()
                if (number.scale() <= 0) number.toPlainString() else value
            } else value
        }.getOrDefault(value)
    }

    private fun <T : Comparable<T>> TreeMap<T, *>.lastKeyOrNull(): T? =
        if (isEmpty()) null else lastKey()

    override fun close() {
        runCatching { sharedStringLookup.close() }.fold(onSuccess = {}, onFailure = {})
        runCatching { sharedStringsDb.close() }.fold(onSuccess = {}, onFailure = {})
        runCatching { zip.close() }.fold(onSuccess = {}, onFailure = {})
        runCatching { sharedStringsFile.delete() }.fold(onSuccess = {}, onFailure = {})
        runCatching { File(sharedStringsFile.absolutePath + "-journal").delete() }.fold(onSuccess = {}, onFailure = {})
    }

    companion object {
        private const val MAX_HEADER_PREAMBLE_ROWS = 200
        private const val MAX_SHARED_STRING_CACHE_ENTRIES = 2048
    }
}
