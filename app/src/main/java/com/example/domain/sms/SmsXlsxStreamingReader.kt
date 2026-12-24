package com.example.domain.sms

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.util.LruCache
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.math.BigDecimal
import java.util.TreeMap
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
    cacheDirectory: File,
    private val previewMode: Boolean = false
) : SmsStreamingSpreadsheetReader {

    private val zip = ZipFile(file)
    private var sharedStringsFile: File? = null
    private var sharedStringsDb: SQLiteDatabase? = null
    private var sharedStringLookup: SQLiteStatement? = null
    private var inMemorySharedStrings: List<String>? = null
    private val sharedStringCache = LruCache<Long, String>(8_192)
    private val previewSharedStringIndexes = LinkedHashSet<Long>()
    private val previewSharedStrings = HashMap<Long, String>()

    init {
        require(file.isFile) { "ملف Excel غير موجود." }
        // Preview only resolves shared-string indices referenced by the sampled rows.
        // The full SQLite spool is reserved for the background import reader.
        if (!previewMode) {
            val sharedStringsEntry = zip.getEntry("xl/sharedStrings.xml")
            if (sharedStringsEntry == null) {
                inMemorySharedStrings = emptyList()
            } else if (sharedStringsEntry.size in 0 until SHARED_STRINGS_MEMORY_LIMIT_BYTES) {
                inMemorySharedStrings = loadSharedStringsInMemory()
            } else {
                val databaseFile = File.createTempFile("sms-shared-strings-", ".db", cacheDirectory)
                val database = SQLiteDatabase.openOrCreateDatabase(databaseFile.absolutePath, null)
                database.execSQL(
                    "CREATE TABLE shared_strings (stringIndex INTEGER PRIMARY KEY NOT NULL, value TEXT NOT NULL)"
                )
                sharedStringsFile = databaseFile
                sharedStringsDb = database
                sharedStringLookup = database.compileStatement(
                    "SELECT value FROM shared_strings WHERE stringIndex = ?"
                )
                spoolSharedStrings()
            }
        }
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
        if (previewMode) {
            previewSharedStringIndexes.clear()
            // Keep already resolved values across worksheets in the same preview session.
            // Shared-string-backed headers cannot be recognized until their requested values
            // are resolved. Preview is deliberately capped at the first 30 physical rows.
            val rawSample = ArrayList<SmsRawSpreadsheetRow>(dataSampleLimit)
            forEachRow(sheet) { row ->
                rawSample += row
                rawSample.size < dataSampleLimit
            }
            return resolvePreviewSharedStrings(rawSample)
        }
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

    /**
     * Resolves only the shared-string indices referenced by the preview sample.
     * It streams sharedStrings.xml in index order, retains requested values in memory,
     * and stops as soon as every requested index has been found.
     */
    private fun resolvePreviewSharedStrings(
        sample: List<SmsRawSpreadsheetRow>
    ): List<SmsRawSpreadsheetRow> {
        if (previewSharedStringIndexes.isEmpty()) return sample
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return sample
        val requested = previewSharedStringIndexes.filterNot(previewSharedStrings::containsKey).toSet()
        if (requested.isEmpty()) {
            return sample.map { row ->
                row.copy(cells = row.cells.map { cell ->
                    if (!cell.startsWith(PREVIEW_SHARED_STRING_PREFIX)) cell
                    else cell.removePrefix(PREVIEW_SHARED_STRING_PREFIX).toLongOrNull()
                        ?.let(previewSharedStrings::get).orEmpty()
                })
            }
        }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        zip.getInputStream(entry).use { input ->
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var stringIndex = 0L
            var insideString = false
            var insideText = false
            val value = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT && requested.any { it !in previewSharedStrings }) {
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
                            if (stringIndex in requested) previewSharedStrings[stringIndex] = value.toString()
                            stringIndex++
                            insideString = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return sample.map { row ->
            row.copy(cells = row.cells.map { cell ->
                if (!cell.startsWith(PREVIEW_SHARED_STRING_PREFIX)) {
                    cell
                } else {
                    cell.removePrefix(PREVIEW_SHARED_STRING_PREFIX).toLongOrNull()
                        ?.let(previewSharedStrings::get).orEmpty()
                }
            })
        }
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

    private fun loadSharedStringsInMemory(): List<String> {
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return emptyList()
        val values = ArrayList<String>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        zip.getInputStream(entry).use { input ->
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var inString = false
            var inText = false
            val value = StringBuilder()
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
                            values += value.toString()
                            inString = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return values
    }

    private fun spoolSharedStrings() {
        val database = sharedStringsDb ?: return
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
            database.beginTransaction()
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
                                database.insertOrThrow("shared_strings", null, values)
                                stringIndex++
                                pending++
                                inString = false
                                if (pending >= 1000) {
                                    database.setTransactionSuccessful()
                                    database.endTransaction()
                                    database.beginTransaction()
                                    pending = 0
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    private fun resolveCellValue(type: String, raw: String): String {
        val value = raw.trim()
        return when (type) {
            "s" -> value.toLongOrNull()?.let { index ->
                if (previewMode) {
                    previewSharedStringIndexes += index
                    "$PREVIEW_SHARED_STRING_PREFIX$index"
                } else {
                    inMemorySharedStrings?.getOrNull(index.toInt())
                        ?: sharedStringCache.get(index)
                        ?: run {
                            val resolved = runCatching {
                                val lookup = sharedStringLookup ?: return@runCatching ""
                                lookup.clearBindings()
                                lookup.bindLong(1, index)
                                lookup.simpleQueryForString()
                            }.getOrDefault("")
                            sharedStringCache.put(index, resolved)
                            resolved
                        }
                }
            }.orEmpty()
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
        runCatching { sharedStringLookup?.close() }.fold(onSuccess = {}, onFailure = {})
        runCatching { sharedStringsDb?.close() }.fold(onSuccess = {}, onFailure = {})
        runCatching { zip.close() }.fold(onSuccess = {}, onFailure = {})
        sharedStringsFile?.let { databaseFile ->
            runCatching { databaseFile.delete() }.fold(onSuccess = {}, onFailure = {})
            runCatching { File(databaseFile.absolutePath + "-journal").delete() }.fold(onSuccess = {}, onFailure = {})
        }
    }

    companion object {
        private const val MAX_HEADER_PREAMBLE_ROWS = 200
        private const val SHARED_STRINGS_MEMORY_LIMIT_BYTES = 4L * 1024L * 1024L
        private const val PREVIEW_SHARED_STRING_PREFIX = "\\u0001SMS_SHARED:"
    }
}
