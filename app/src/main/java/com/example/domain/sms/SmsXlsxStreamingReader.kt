package com.example.domain.sms

import android.util.Xml
import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.UUID
import java.util.TreeMap
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Spreadsheet XML is untrusted. AOSP Xml.newPullParser() enables document declarations,
 * while some test parsers do not implement this feature and default to disabled. Explicitly
 * disable DTD processing where supported; tolerate only an unsupported feature that reports
 * itself as disabled.
 */
internal fun XmlPullParser.configureSmsSpreadsheetParser() {
    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    try {
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    } catch (error: XmlPullParserException) {
        if (getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) throw error
    }
}

data class SmsWorkbookSheet(
    val name: String,
    val entryPath: String
)

/**
 * Uses Android's allocatable-space APIs where available so cached files may be cleared
 * before an XLSX shared-string spill consumes the safety reserve. Android 7.x falls back
 * to StatFs because StorageManager's allocation APIs start at API 26.
 */
internal fun interface SmsSharedStringsDiskSpaceGuard {
    fun ensureAvailable(directory: File, requiredBytes: Long)
}

internal class AndroidSmsSharedStringsDiskSpaceGuard(context: Context) : SmsSharedStringsDiskSpaceGuard {
    private val storageManager = context.applicationContext
        .getSystemService(StorageManager::class.java)

    override fun ensureAvailable(directory: File, requiredBytes: Long) {
        if (requiredBytes < 0L) throw IOException("حجم التخزين المؤقت المطلوب غير صالح.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && storageManager != null) {
            val storageUuid = storageManager.getUuidForPath(directory)
            val allocatableBytes = storageManager.getAllocatableBytes(storageUuid)
            if (allocatableBytes < requiredBytes) {
                throw IOException("لا توجد مساحة قابلة للتخصيص كافية لفهرس السلاسل المشتركة في XLSX.")
            }
            // This lets Android reclaim clearable cache before the worker grows the spill files.
            storageManager.allocateBytes(storageUuid, requiredBytes)
        } else {
            val availableBytes = StatFs(directory.absolutePath).availableBytes
            if (availableBytes < requiredBytes) {
                throw IOException("لا توجد مساحة تخزين آمنة كافية لفهرس السلاسل المشتركة في XLSX.")
            }
        }
    }
}

/** Reads XLSX worksheets one row at a time with shared strings held in memory. */
private fun XmlPullParser.attributeValueByLocalName(localName: String): String? {
    for (index in 0 until attributeCount) {
        if (getAttributeName(index).substringAfterLast(':').equals(localName, ignoreCase = true)) {
            return getAttributeValue(index)
        }
    }
    return null
}

internal class SmsXlsxStreamingReader(
    private val file: File,
    private val cacheDirectory: File,
    private val previewMode: Boolean = false,
    suppliedZipFile: ZipFile? = null,
    private val diskSpaceGuard: SmsSharedStringsDiskSpaceGuard? = null
) : SmsStreamingSpreadsheetReader {

    private val zip = suppliedZipFile ?: ZipFile(file)
    private var inMemorySharedStrings: List<String>? = null
    private var spilledSharedStrings: SmsSharedStringsDiskStore? = null
    private val previewSharedStringIndexes = LinkedHashSet<Int>()
    private val previewSharedStrings = HashMap<Int, String>()
    // Columns after the first 64 are never retained in preview rows. These bounded side
    // counters preserve the aggregate text budget after shared strings are resolved.
    private val previewOverflowSharedStringIndexesByRow = HashMap<Long, MutableList<Int>>()
    private val previewOverflowTextCharsByRow = HashMap<Long, Long>()

    init {
        require(file.isFile) { "ملف Excel غير موجود." }
        if (!previewMode) {
            try {
                loadSharedStrings()
            } catch (error: Exception) {
                try {
                    spilledSharedStrings?.close()
                } catch (_: Exception) {
                    // Preserve the original workbook parse failure.
                }
                try {
                    zip.close()
                } catch (_: Exception) {
                    // Preserve the original workbook parse failure.
                }
                throw error
            }
        }
    }

    override fun resolveValidatedSingleSheet(
        sheetName: String,
        validatedEntryPath: String?
    ): SmsWorkbookSheet? {
        if (validatedEntryPath.isNullOrBlank()) {
            return super<SmsStreamingSpreadsheetReader>.resolveValidatedSingleSheet(sheetName, null)
        }
        val actualPath = validatedEntryPath.replace('\\', '/')
        if (actualPath.startsWith("/") ||
            !actualPath.endsWith(".xml") ||
            !actualPath.split('/').contains("worksheets") ||
            actualPath.split('/').any { it.isBlank() || it == "." || it == ".." }
        ) return null
        return zip.getEntry(actualPath)?.let { SmsWorkbookSheet(sheetName, actualPath) }
    }

    override fun sheets(): List<SmsWorkbookSheet> {
        val relationships = readWorkbookRelationships()
        val result = ArrayList<SmsWorkbookSheet>()
        val entry = zip.getEntry("xl/workbook.xml") ?: return result
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.configureSmsSpreadsheetParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var fallbackIndex = 1
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name.substringAfterLast(':') == "sheet") {
                    val name = parser.attributeValueByLocalName("name") ?: "ورقة $fallbackIndex"
                    val relationshipId = parser.attributeValueByLocalName("id")
                    val target = relationshipId?.let(relationships::get)
                    val entryPath = resolveSmsXlsxWorksheetEntryPath(zip, target, fallbackIndex)
                        ?: normalizeSheetTarget(target ?: "worksheets/sheet$fallbackIndex.xml")
                    result += SmsWorkbookSheet(name, entryPath)
                    fallbackIndex++
                }
                event = parser.next()
            }
        }
        return result
    }

    override suspend fun readSampleRows(sheet: SmsWorkbookSheet, maxRows: Int): List<SmsRawSpreadsheetRow> {
        val requestedSampleLimit = maxRows.coerceAtLeast(1)
        var dataSampleLimit = if (previewMode) {
            minOf(requestedSampleLimit, PREVIEW_DATA_SAMPLE_ROWS)
        } else requestedSampleLimit
        if (previewMode) {
            // Preview shared strings are scoped to one worksheet sample. Retaining previous
            // sheets here would make the 24 MiB per-sample budget accumulate across the book.
            previewSharedStringIndexes.clear()
            previewSharedStrings.clear()
            previewOverflowSharedStringIndexesByRow.clear()
            previewOverflowTextCharsByRow.clear()
            val maximumRequestedPreviewRows = minOf(requestedSampleLimit, MAX_PREVIEW_DATA_SAMPLE_ROWS)
            val rawSample = ArrayList<SmsRawSpreadsheetRow>(PREVIEW_HEADER_SCAN_ROWS + maximumRequestedPreviewRows)
            // Reserve room for the approved laboratory template, but keep ordinary schemas
            // at five data rows. The strict header signature below is the only expansion gate.
            val maximumPreviewRow = PREVIEW_HEADER_SCAN_ROWS + maximumRequestedPreviewRows
            // The preview reader is also the recovery path for nonstandard or
            // relation-less packages. Read through the same 200-row header window as the
            // local template inspector; resolving the shared-string table once below avoids
            // repeatedly running the column detector over unresolved marker tokens.
            forEachRow(sheet) { row ->
                if (row.rowNumber > maximumPreviewRow) return@forEachRow false
                rawSample += row
                true
            }
            val resolved = resolvePreviewSharedStrings(rawSample)
            validateResolvedPreviewTextBudget(resolved)
            val detection = SmsColumnDetector.detect(resolved)
            val headerRow = detection.headerRowNumber
            val resolvedHeaderIndex = if (headerRow == null) -1 else
                resolved.indexOfFirst { it.rowNumber == headerRow }
            return if (resolvedHeaderIndex < 0) {
                resolved
            } else {
                // Keep the first complete approved header and its bounded data sample.
                // Physical row numbers are retained for the worker's header skip logic.
                resolved.drop(resolvedHeaderIndex)
                    .take((1 + dataSampleLimit).coerceAtMost(resolved.size - resolvedHeaderIndex))
            }
        }
        val sample = ArrayList<SmsRawSpreadsheetRow>(MAX_HEADER_PREAMBLE_ROWS + dataSampleLimit)
        var detectedHeaderRow: Long? = null
        var potentialHeaderSeen = false
        var rowsAfterHeader = 0
        forEachRow(sheet) { row ->
            sample += row
            if (SmsColumnDetector.isSmsHeaderRow(row.cells)) potentialHeaderSeen = true
            // A semantic-looking row is only a candidate. Continue scanning until one of the
            // seven approved templates produces a complete deterministic mapping; otherwise an
            // early near-match could hide the real header later in the 200-row preamble window.
            if (detectedHeaderRow == null && potentialHeaderSeen) {
                detectedHeaderRow = SmsColumnDetector.detect(sample).headerRowNumber
            }
            val headerRow = detectedHeaderRow
            if (headerRow != null) {
                if (row.rowNumber > headerRow) rowsAfterHeader++
                rowsAfterHeader < dataSampleLimit
            } else {
                // Header candidates are limited to physical rows 1..200. Permit a bounded
                // data look-ahead so a row-200 header can be validated against row 201+.
                row.rowNumber <= MAX_HEADER_PREAMBLE_ROWS + MAX_HEADER_DATA_LOOKAHEAD_ROWS
            }
        }
        return sample
    }

    private fun validateResolvedPreviewTextBudget(rows: List<SmsRawSpreadsheetRow>) {
        rows.forEach { row ->
            var rowTextChars = 0L
            row.cells.forEach { cell ->
                if (cell.length > MAX_CELL_TEXT_CHARS) {
                    throw IOException("تجاوزت خلية معاينة XLSX الحد الآمن بعد فك السلسلة المشتركة.")
                }
                if (cell.length.toLong() > MAX_PREVIEW_ROW_TEXT_CHARS - rowTextChars) {
                    throw IOException("تجاوز إجمالي نص صف XLSX حد المعاينة بعد فك السلاسل المشتركة.")
                }
                rowTextChars += cell.length.toLong()
            }
            val overflowInlineChars = previewOverflowTextCharsByRow[row.rowNumber] ?: 0L
            if (overflowInlineChars > MAX_PREVIEW_ROW_TEXT_CHARS - rowTextChars) {
                throw IOException("تجاوز إجمالي نص صف XLSX حد المعاينة بعد فك السلاسل المشتركة.")
            }
            rowTextChars += overflowInlineChars
            previewOverflowSharedStringIndexesByRow[row.rowNumber].orEmpty().forEach { index ->
                val cell = previewSharedStrings[index].orEmpty()
                if (cell.length > MAX_CELL_TEXT_CHARS) {
                    throw IOException("تجاوزت خلية معاينة XLSX الحد الآمن بعد فك السلسلة المشتركة.")
                }
                if (cell.length.toLong() > MAX_PREVIEW_ROW_TEXT_CHARS - rowTextChars) {
                    throw IOException("تجاوز إجمالي نص صف XLSX حد المعاينة بعد فك السلاسل المشتركة.")
                }
                rowTextChars += cell.length.toLong()
            }
        }
    }

    /**
     * Resolves only the shared-string indexes referenced by the bounded worksheet preview.
     * Preview reads the worksheet first, opens sharedStrings.xml once, and stops at the
     * greatest requested index. It never creates disk spill files or probes storage.
     */
    private suspend fun resolvePreviewSharedStrings(
        sample: List<SmsRawSpreadsheetRow>
    ): List<SmsRawSpreadsheetRow> {
        if (previewSharedStringIndexes.isEmpty()) return sample
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return sample
        val requested = previewSharedStringIndexes.toSet()
        val maximumRequiredIndex = requested.maxOrNull() ?: return sample
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()

        zip.getInputStream(entry).use { input ->
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var stringIndex = 0
            var parserEvents = 0L
            var estimatedMemoryBytes = 0L
            var insideString = false
            var insideText = false
            val value = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT && stringIndex <= maximumRequiredIndex) {
                if ((parserEvents++ and 0xFFL) == 0L) currentCoroutineContext().ensureActive()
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
                        if (value.length < MAX_PREVIEW_SHARED_STRING_CHARS) {
                            value.append(text, 0, minOf(text.length, MAX_PREVIEW_SHARED_STRING_CHARS - value.length))
                        }
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "t" -> insideText = false
                        "si" -> if (insideString) {
                            if (stringIndex in requested) {
                                val sharedString = value.toString()
                                estimatedMemoryBytes += sharedString.length.toLong() * 2L + 40L
                                if (estimatedMemoryBytes > MAX_PREVIEW_SHARED_STRINGS_BYTES) {
                                    throw IOException("تجاوزت سلاسل معاينة XLSX حد الذاكرة المؤقتة.")
                                }
                                previewSharedStrings[stringIndex] = sharedString
                            }
                            insideString = false
                            if (stringIndex == maximumRequiredIndex) break
                            stringIndex++
                        }
                    }
                }
                event = parser.next()
            }
        }

        return sample.map { row ->
            row.copy(cells = row.cells.map { cell ->
                if (!cell.startsWith(PREVIEW_SHARED_STRING_PREFIX)) cell
                else cell.removePrefix(PREVIEW_SHARED_STRING_PREFIX).toIntOrNull()
                    ?.let(previewSharedStrings::get).orEmpty()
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
            parser.configureSmsSpreadsheetParser()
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
            var rowTextChars = 0L
            var parserEvents = 0L
            val maximumColumns = MAX_COLUMNS
            val row = TreeMap<Int, String>()
            val cellText = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT) {
                if ((parserEvents++ and 0xFFL) == 0L) currentCoroutineContext().ensureActive()
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "row" -> {
                            val parsedRowNumber = parser.getAttributeValue(null, "r")?.toLongOrNull()
                                ?: (nextRowNumber + 1L)
                            // Dimensions are advisory metadata. Never parse cells beyond the
                            // bounded physical-row window, even if a sparse tail row is enormous.
                            if (previewMode && parsedRowNumber > MAX_PREVIEW_PHYSICAL_ROW) {
                                return delivered
                            }
                            insideRow = true
                            row.clear()
                            rowTextChars = 0L
                            currentRowNumber = parsedRowNumber
                            nextRowNumber = currentRowNumber
                        }
                        "c" -> if (insideRow) {
                            insideCell = true
                            cellType = parser.getAttributeValue(null, "t").orEmpty()
                            val cellReference = parser.getAttributeValue(null, "r").orEmpty()
                            cellIndex = columnReferenceToIndex(cellReference)
                                .takeIf { it in 0 until maximumColumns } ?: -1
                            cellText.setLength(0)
                        }
                        "v" -> if (insideCell && cellIndex >= 0) insideValue = true
                        "t" -> if (insideCell && cellIndex >= 0 && cellType == "inlineStr") insideInlineText = true
                    }
                    XmlPullParser.TEXT -> if (insideValue || insideInlineText) {
                        val text = parser.text.orEmpty()
                        if (cellText.length.toLong() + text.length > MAX_CELL_TEXT_CHARS) {
                            throw IOException("تجاوزت خلية XLSX الحد الآمن لحجم النص.")
                        }
                        cellText.append(text)
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "v" -> insideValue = false
                        "t" -> insideInlineText = false
                        "c" -> if (insideCell) {
                            if (cellIndex >= 0) {
                                val cellValue = resolveCellValue(cellType, cellText.toString())
                                if (cellValue.length > MAX_CELL_TEXT_CHARS) {
                                    throw IOException("تجاوزت خلية XLSX الحد الآمن بعد فك السلسلة المشتركة.")
                                }
                                if (cellValue.length.toLong() > MAX_ROW_TEXT_CHARS - rowTextChars) {
                                    throw IOException("تجاوز إجمالي نص صف XLSX الحد الآمن.")
                                }
                                rowTextChars += cellValue.length.toLong()
                                if (!previewMode || cellIndex < MAX_PREVIEW_COLUMNS) {
                                    // Keep blank cells inside the bounded window; some approved
                                    // SMS formats encode direction in a trailing blank header.
                                    row[cellIndex] = cellValue
                                } else if (cellType == "s") {
                                    val sharedIndex = cellText.toString().trim().toIntOrNull()
                                        ?: throw IOException("مؤشر السلسلة المشتركة في معاينة XLSX غير صالح.")
                                    val references = previewOverflowSharedStringIndexesByRow
                                        .getOrPut(currentRowNumber) { ArrayList() }
                                    if (references.size >= MAX_PREVIEW_OVERFLOW_SHARED_STRING_REFERENCES) {
                                        throw IOException("تجاوز صف XLSX عدد مراجع المعاينة الإضافية الآمن.")
                                    }
                                    references += sharedIndex
                                } else {
                                    val overflowChars = previewOverflowTextCharsByRow[currentRowNumber] ?: 0L
                                    if (cellValue.length.toLong() > MAX_PREVIEW_ROW_TEXT_CHARS - overflowChars) {
                                        throw IOException("تجاوز إجمالي نص صف XLSX حد المعاينة بعد فك السلاسل المشتركة.")
                                    }
                                    previewOverflowTextCharsByRow[currentRowNumber] =
                                        overflowChars + cellValue.length.toLong()
                                }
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

    /**
     * Keep shared strings in heap only while their estimated object footprint stays under
     * 24 MiB. Larger tables spill to a temporary indexed binary store (not a per-file SQLite
     * database); random lookup remains O(1), and close() removes both temporary files.
     */
    private fun loadSharedStrings() {
        val entry = zip.getEntry("xl/sharedStrings.xml")
        if (entry == null) {
            inMemorySharedStrings = emptyList()
            return
        }
        val estimatedCapacity = if (entry.size > 0L) {
            (entry.size / 64L).coerceAtMost(SHARED_STRINGS_MEMORY_LIMIT_BYTES / 64L)
                .coerceAtLeast(16L).toInt()
        } else 16
        val values = ArrayList<String>(estimatedCapacity)
        var estimatedMemoryBytes = 0L
        var diskStore: SmsSharedStringsDiskStore? = null
        val parser = Xml.newPullParser()
        parser.configureSmsSpreadsheetParser()
        try {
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
                        XmlPullParser.TEXT -> if (inString && inText) {
                            val text = parser.text.orEmpty()
                            if (value.length.toLong() + text.length > MAX_SHARED_STRING_CHARS) {
                                throw IOException("تجاوز نص مشترك في XLSX الحد الآمن.")
                            }
                            value.append(text)
                        }
                        XmlPullParser.END_TAG -> when (parser.name) {
                            "t" -> inText = false
                            "si" -> if (inString) {
                                val sharedString = value.toString()
                                val estimatedStringBytes = sharedString.length.toLong() * 2L + 40L
                                if (diskStore == null &&
                                    estimatedMemoryBytes + estimatedStringBytes <= SHARED_STRINGS_MEMORY_LIMIT_BYTES
                                ) {
                                    values += sharedString
                                    estimatedMemoryBytes += estimatedStringBytes
                                } else {
                                    if (diskStore == null) {
                                        val created = SmsSharedStringsDiskStore(cacheDirectory, diskSpaceGuard = diskSpaceGuard)
                                        diskStore = created
                                        values.forEach(created::append)
                                        values.clear()
                                    }
                                    diskStore.append(sharedString)
                                }
                                inString = false
                            }
                        }
                    }
                    event = parser.next()
                }
            }
            if (diskStore == null) {
                inMemorySharedStrings = values
            } else {
                spilledSharedStrings = diskStore
                inMemorySharedStrings = null
            }
        } catch (error: Exception) {
            diskStore?.close()
            throw error
        }
    }

    private fun resolveCellValue(type: String, raw: String): String {
        val value = raw.trim()
        return when (type) {
            "s" -> if (previewMode) {
                val index = value.toIntOrNull()
                    ?: throw IOException("مؤشر السلسلة المشتركة في معاينة XLSX غير صالح.")
                if (index < 0) throw IOException("مؤشر السلسلة المشتركة في معاينة XLSX سالب.")
                if (index > MAX_PREVIEW_SHARED_STRING_INDEX_TO_SCAN) {
                    throw IOException(
                        "مؤشر السلسلة المشتركة $index يتجاوز حد المعاينة المحلي $MAX_PREVIEW_SHARED_STRING_INDEX_TO_SCAN."
                    )
                }
                previewSharedStrings[index] ?: run {
                    if (index !in previewSharedStringIndexes &&
                        previewSharedStringIndexes.size >= MAX_PREVIEW_SHARED_STRING_INDEXES
                    ) {
                        throw IOException("تجاوزت معاينة XLSX حد 400 مؤشر سلسلة مشتركة.")
                    }
                    previewSharedStringIndexes += index
                    "$PREVIEW_SHARED_STRING_PREFIX$index"
                }
            } else {
                value.toLongOrNull()?.let { index ->
                    if (index <= Int.MAX_VALUE.toLong()) {
                        inMemorySharedStrings?.getOrNull(index.toInt())
                            ?: spilledSharedStrings?.get(index).orEmpty()
                    } else {
                        spilledSharedStrings?.get(index).orEmpty()
                    }
                }.orEmpty()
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
            parser.configureSmsSpreadsheetParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name.substringAfterLast(':') == "Relationship") {
                    val id = parser.attributeValueByLocalName("Id") ?: parser.attributeValueByLocalName("id")
                    val target = parser.attributeValueByLocalName("Target")
                    if (!id.isNullOrBlank() && !target.isNullOrBlank()) result[id] = target
                }
                event = parser.next()
            }
        }
        return result
    }

    private fun normalizeSheetTarget(target: String): String =
        normalizeSmsXlsxWorksheetTarget(target)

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
        runCatching { spilledSharedStrings?.close() }.fold(onSuccess = {}, onFailure = {})
        spilledSharedStrings = null
        runCatching { zip.close() }.fold(onSuccess = {}, onFailure = {})
    }

    companion object {
        private const val MAX_HEADER_PREAMBLE_ROWS = 200
        private const val MAX_HEADER_DATA_LOOKAHEAD_ROWS = 30
        /**
 * Resolve worksheet relationship targets against the workbook directory and the actual ZIP
 * entry names. Some legacy exporters omit the leading "xl/" from either relationship targets
 * or physical ZIP paths; relationship-less workbooks may use conventional sheetN.xml order.
 */
internal fun resolveSmsXlsxWorksheetEntryPath(
    zip: ZipFile,
    target: String?,
    fallbackIndex: Int
): String? {
    val candidates = LinkedHashSet<String>()
    if (!target.isNullOrBlank()) {
        val raw = target.trim().replace('\\', '/')
        val normalized = normalizeSmsXlsxWorksheetTarget(raw)
        if (normalized.isNotBlank()) candidates += normalized
        val rawEntry = raw.trimStart('/')
        if (rawEntry.isNotBlank()) candidates += rawEntry
        if (rawEntry.startsWith("xl/")) {
            candidates += rawEntry.removePrefix("xl/")
        } else if (!rawEntry.startsWith("/")) {
            candidates += "xl/$rawEntry"
        }
    }
    if (fallbackIndex > 0) {
        candidates += "xl/worksheets/sheet$fallbackIndex.xml"
        candidates += "worksheets/sheet$fallbackIndex.xml"
    }
    return candidates.firstOrNull { path ->
        path.endsWith(".xml") &&
            !path.startsWith("/") &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." } &&
            path.split('/').contains("worksheets") &&
            zip.getEntry(path) != null
    }
}

internal fun normalizeSmsXlsxWorksheetTarget(target: String): String {
    val raw = target.trim().replace('\\', '/')
    val path = when {
        raw.startsWith("/") -> raw.trimStart('/')
        raw.startsWith("xl/") -> raw
        else -> "xl/$raw"
    }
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

private const val MAX_COLUMNS = 512
        private const val MAX_CELL_TEXT_CHARS = 1_048_576
        private const val MAX_ROW_TEXT_CHARS = 8L * 1024L * 1024L
        private const val MAX_PREVIEW_ROW_TEXT_CHARS = 2L * 1024L * 1024L
        private const val MAX_SHARED_STRING_CHARS = 4 * 1024 * 1024
        private const val MAX_PREVIEW_SHARED_STRINGS_BYTES = 24L * 1024L * 1024L
        private const val MAX_PREVIEW_SHARED_STRING_CHARS = 16 * 1024
        private const val MAX_PREVIEW_SHARED_STRING_INDEXES = 400
        private const val MAX_PREVIEW_SHARED_STRING_INDEX_TO_SCAN = 100_000
        private const val PREVIEW_HEADER_SCAN_ROWS = 200
        private const val PREVIEW_DATA_SAMPLE_ROWS = 5
        private const val MAX_PREVIEW_DATA_SAMPLE_ROWS = 5
        private const val MAX_PREVIEW_PHYSICAL_ROW = PREVIEW_HEADER_SCAN_ROWS + MAX_PREVIEW_DATA_SAMPLE_ROWS
        private const val MAX_PREVIEW_COLUMNS = 64
        private const val MAX_PREVIEW_OVERFLOW_SHARED_STRING_REFERENCES = 448
        private const val SHARED_STRINGS_MEMORY_LIMIT_BYTES = 24L * 1024L * 1024L
        private const val PREVIEW_SHARED_STRING_PREFIX = "\\u0001SMS_SHARED:"
    }
}


/**
 * Disk-backed random-access shared-string table. The fixed-width offset file allows O(1)
 * lookup without retaining a Long offset for every unique string in heap.
 */
internal class SmsSharedStringsDiskStore(
    cacheDirectory: File,
    private val maxDiskBytes: Long = MAX_SHARED_STRINGS_DISK_LIMIT_BYTES,
    private val diskSpaceGuard: SmsSharedStringsDiskSpaceGuard? = null
) : Closeable {
    init {
        require(maxDiskBytes >= 0L) { "حد تخزين السلاسل المشتركة لا يجوز أن يكون سالباً." }
    }
    private val directory = cacheDirectory.apply {
        if (!exists() && !mkdirs()) {
            throw IOException("تعذر إنشاء مجلد التخزين المؤقت لسلاسل XLSX.")
        }
    }
    private val token = UUID.randomUUID().toString()
    private val indexFile = File(directory, "sms-shared-strings-index-$token.bin")
    private val dataFile = File(directory, "sms-shared-strings-data-$token.bin")
    private val index = RandomAccessFile(indexFile, "rw")
    private val data = RandomAccessFile(dataFile, "rw")
    private var count = 0L
    private var diskBytesWritten = 0L
    private var nextFreeSpaceCheckAtBytes = 0L
    private var nextFreeSpaceCheckAtNanos = 0L
    private val cache = LinkedHashMap<Long, String>(CACHE_CAPACITY, 0.75f, true)
    private var cacheMemoryBytes = 0L


    @Synchronized
    fun append(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_SHARED_STRING_BYTES) {
            throw IOException("تجاوزت قيمة نصية واحدة في XLSX الحد الآمن البالغ 16 MiB.")
        }
        // The total spill budget includes both UTF-8 data records and their
        // fixed-width 64-bit index entries; neither backing file can grow outside it.
        val recordBytes = Integer.BYTES.toLong() + bytes.size.toLong()
        val totalBytes = recordBytes + Long.SIZE_BYTES
        if (totalBytes > maxDiskBytes - diskBytesWritten) {
            throw IOException("تجاوز فهرس السلاسل المشتركة في XLSX الحد التراكمي الآمن على القرص.")
        }
        // Check capacity at bounded intervals and at most once per minute. Android's
        // allocatable-space API can reclaim cached files; the byte cap remains strict even
        // between checks and when the reader is used without an Android guard in unit tests.
        val nowNanos = System.nanoTime()
        if (diskSpaceGuard != null &&
            diskBytesWritten >= nextFreeSpaceCheckAtBytes &&
            nowNanos >= nextFreeSpaceCheckAtNanos
        ) {
            diskSpaceGuard.ensureAvailable(
                directory,
                DISK_SAFETY_RESERVE_BYTES + FREE_SPACE_CHECK_INTERVAL_BYTES
            )
            nextFreeSpaceCheckAtBytes = diskBytesWritten + FREE_SPACE_CHECK_INTERVAL_BYTES
            nextFreeSpaceCheckAtNanos = nowNanos + SPACE_CHECK_INTERVAL_NANOS
        }
        val offset = data.length()
        data.seek(offset)
        data.writeInt(bytes.size)
        data.write(bytes)
        index.seek(count * Long.SIZE_BYTES)
        index.writeLong(offset)
        count++
        diskBytesWritten += totalBytes
    }

    @Synchronized
    fun get(stringIndex: Long): String? {
        if (stringIndex < 0L || stringIndex >= count) return null
        cache[stringIndex]?.let { return it }
        index.seek(stringIndex * Long.SIZE_BYTES)
        val offset = index.readLong()
        if (offset < 0L || offset >= data.length()) return null
        data.seek(offset)
        val length = data.readInt()
        if (length < 0 || length > MAX_SHARED_STRING_BYTES) return null
        val bytes = ByteArray(length)
        data.readFully(bytes)
        val value = String(bytes, StandardCharsets.UTF_8)
        val estimatedBytes = value.length.toLong() * 2L + STRING_OBJECT_OVERHEAD_BYTES
        // Large cells remain usable but bypass the cache; otherwise 256 legal 16 MiB
        // values could retain several GiB after the initial shared-string spill.
        if (estimatedBytes <= CACHE_MEMORY_LIMIT_BYTES) {
            cache[stringIndex] = value
            cacheMemoryBytes += estimatedBytes
            val iterator = cache.entries.iterator()
            while ((cacheMemoryBytes > CACHE_MEMORY_LIMIT_BYTES || cache.size > CACHE_CAPACITY) &&
                iterator.hasNext()
            ) {
                val eldest = iterator.next()
                cacheMemoryBytes -= eldest.value.length.toLong() * 2L + STRING_OBJECT_OVERHEAD_BYTES
                iterator.remove()
            }
        }
        return value
    }

    override fun close() {
        try {
            index.close()
        } catch (_: Exception) {
            // Best-effort cleanup; the caller owns the original import result.
        }
        try {
            data.close()
        } catch (_: Exception) {
            // Best-effort cleanup; the caller owns the original import result.
        }
        indexFile.delete()
        dataFile.delete()
        cache.clear()
    }

    private companion object {
        const val CACHE_CAPACITY = 256
        const val CACHE_MEMORY_LIMIT_BYTES = 8L * 1024L * 1024L
        const val STRING_OBJECT_OVERHEAD_BYTES = 40L
        const val MAX_SHARED_STRING_BYTES = 16 * 1024 * 1024
        const val MAX_SHARED_STRINGS_DISK_LIMIT_BYTES = 1024L * 1024L * 1024L
        const val DISK_SAFETY_RESERVE_BYTES = 128L * 1024L * 1024L
        const val FREE_SPACE_CHECK_INTERVAL_BYTES = 16L * 1024L * 1024L
        const val SPACE_CHECK_INTERVAL_NANOS = 60_000_000_000L
    }
}
