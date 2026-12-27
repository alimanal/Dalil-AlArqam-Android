package com.example.domain.sms

import android.os.SystemClock
import org.apache.poi.hssf.eventusermodel.AbortableHSSFListener
import org.apache.poi.hssf.eventusermodel.FormatTrackingHSSFListener
import org.apache.poi.hssf.eventusermodel.HSSFEventFactory
import org.apache.poi.hssf.eventusermodel.HSSFListener
import org.apache.poi.hssf.eventusermodel.HSSFRequest
import org.apache.poi.hssf.record.BOFRecord
import org.apache.poi.hssf.record.BoolErrRecord
import org.apache.poi.hssf.record.BoundSheetRecord
import org.apache.poi.hssf.record.CellValueRecordInterface
import org.apache.poi.hssf.record.EOFRecord
import org.apache.poi.hssf.record.FormulaRecord
import org.apache.poi.hssf.record.LabelRecord
import org.apache.poi.hssf.record.LabelSSTRecord
import org.apache.poi.hssf.record.MulRKRecord
import org.apache.poi.hssf.record.NumberRecord
import org.apache.poi.hssf.record.RKRecord
import org.apache.poi.hssf.record.Record
import org.apache.poi.hssf.record.SSTRecord
import org.apache.poi.hssf.record.StringRecord
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.DataFormatter
import java.io.FilterInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.File
import java.math.BigDecimal
import java.util.Locale
import java.util.TreeMap

/**
 * Bounded preview reader for binary BIFF8 .xls workbooks.
 *
 * Unlike JXL's usermodel reader, this processes BIFF records in order and aborts the
 * HSSF event stream as soon as the first worksheet crosses the preview row window.
 * It never constructs an HSSFWorkbook or retains workbook-wide rows/styles/cells.
 */
internal class SmsXlsStreamingReader(
    file: File,
    timeoutMs: Long = DEFAULT_PREVIEW_TIMEOUT_MS
) : SmsStreamingSpreadsheetReader {

    private val rows = ArrayList<SmsRawSpreadsheetRow>(MAX_PREVIEW_PHYSICAL_ROW.toInt())
    private val workbookSheets = ArrayList<String>(1)
    private val formatter = DataFormatter(Locale.US)
    private val deadlineMs = SystemClock.elapsedRealtime() + timeoutMs.coerceIn(1L, DEFAULT_PREVIEW_TIMEOUT_MS)

    private var sharedStringTable: SSTRecord? = null
    private var worksheetStarted = false
    private var currentRowIndex = -1
    private var currentCells = TreeMap<Int, String>()
    private var pendingStringFormula: FormulaRecord? = null

    /** First physical row outside the retained 1..65 preview window; null if EOF arrived first. */
    internal var abortedAtPhysicalRowNumberForTest: Long? = null
        private set

    /** Highest physical row whose cells were accepted into the bounded preview. */
    internal var maxProcessedPhysicalRowNumberForTest: Long = 0L
        private set

    internal val previewRowsSnapshot: List<SmsRawSpreadsheetRow>
        get() = rows.toList()

    init {
        require(file.isFile && file.length() > 0L) { "ملف XLS غير موجود أو فارغ." }
        require(timeoutMs > 0L) { "مهلة معاينة XLS يجب أن تكون موجبة." }
        readBoundedFirstSheet(file)
    }

    override fun sheets(): List<SmsWorkbookSheet> =
        if (worksheetStarted && workbookSheets.size == 1) {
            listOf(SmsWorkbookSheet(workbookSheets.single().ifBlank { "ورقة 1" }, "0"))
        } else {
            emptyList()
        }

    override suspend fun readSampleRows(
        sheet: SmsWorkbookSheet,
        maxRows: Int
    ): List<SmsRawSpreadsheetRow> {
        require(sheet.entryPath == "0" && sheets().singleOrNull()?.name == sheet.name) {
            "ورقة XLS غير موجودة: ${sheet.name}"
        }
        val requestedDataRows = minOf(maxRows.coerceAtLeast(1), PREVIEW_DATA_ROWS)
        val headerRow = SmsColumnDetector.detect(rows).headerRowNumber
        if (headerRow == null) return rows.toList()
        return rows.asSequence()
            .filter { it.rowNumber >= headerRow }
            .take(requestedDataRows + 1)
            .toList()
    }

    override suspend fun forEachRow(
        sheet: SmsWorkbookSheet,
        onRow: suspend (SmsRawSpreadsheetRow) -> Boolean
    ): Long {
        require(sheet.entryPath == "0" && sheets().singleOrNull()?.name == sheet.name) {
            "ورقة XLS غير موجودة: ${sheet.name}"
        }
        var delivered = 0L
        for (row in rows) {
            if (!onRow(row)) break
            delivered++
        }
        return delivered
    }

    override fun close() {
        // The SSTRecord can hold many strings. Release the workbook-wide table as soon as the
        // bounded preview has been copied out to the caller.
        sharedStringTable = null
        pendingStringFormula = null
        currentCells.clear()
        rows.clear()
    }

    private fun readBoundedFirstSheet(file: File) {
        val formatTracker = FormatTrackingHSSFListener(HSSFListener { })
        val listener = object : AbortableHSSFListener() {
            override fun abortableProcessRecord(record: Record): Short {
                // This guard runs for every BIFF record, including workbook metadata.
                if (SystemClock.elapsedRealtime() >= deadlineMs) {
                    throw SmsXlsPreviewDeadlineExceededException("انتهت مهلة معاينة ملف XLS بعد 10 ثوانٍ.")
                }
                formatTracker.processRecord(record)

                when (record) {
                    is BoundSheetRecord -> {
                        workbookSheets += record.sheetname
                        if (workbookSheets.size > 1) return STOP_PROCESSING
                    }
                    is SSTRecord -> sharedStringTable = record
                    is BOFRecord -> {
                        if (record.type != BOFRecord.TYPE_WORKBOOK && !worksheetStarted) {
                            // Only a single worksheet is accepted by the strict SMS templates.
                            // Chart, macro, and multi-sheet workbooks fail closed.
                            if (record.type != BOFRecord.TYPE_WORKSHEET || workbookSheets.size != 1) {
                                return STOP_PROCESSING
                            }
                            worksheetStarted = true
                        }
                    }
                    is LabelSSTRecord -> if (worksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        val value = sharedStringTable
                            ?.getString(record.getSSTIndex())
                            ?.toString()
                            .orEmpty()
                        putCell(record.column.toInt(), value)
                    }
                    is LabelRecord -> if (worksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(record.column.toInt(), record.value.orEmpty())
                    }
                    is NumberRecord -> if (worksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(record.column.toInt(), formatNumber(record, record.value, formatTracker))
                    }
                    is RKRecord -> if (worksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(record.column.toInt(), formatNumber(record, record.getRKNumber(), formatTracker))
                    }
                    is MulRKRecord -> if (worksheetStarted) {
                        if (!moveToRow(record.row)) return STOP_PROCESSING
                        val firstColumn = record.firstColumn
                        repeat(record.numColumns) { offset ->
                            val column = firstColumn + offset
                            if (column in 0 until MAX_PREVIEW_COLUMNS) {
                                val formatIndex = record.getXFAt(offset).toInt()
                                val formatString = formatTracker.getFormatString(formatIndex)
                                val value = record.getRKNumberAt(offset)
                                val text = if (formatString != null && formatIndex >= 0) {
                                    formatter.formatRawCellContents(value, formatIndex, formatString)
                                } else {
                                    decimalText(value)
                                }
                                putCell(column, text)
                            }
                        }
                    }
                    is BoolErrRecord -> if (worksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        if (record.isBoolean()) {
                            putCell(record.column.toInt(), record.getBooleanValue().toString())
                        }
                    }
                    is FormulaRecord -> if (worksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        if (record.hasCachedResultString()) {
                            pendingStringFormula = record
                        } else {
                            pendingStringFormula = null
                            putCell(record.column.toInt(), formatNumber(record, record.value, formatTracker))
                        }
                    }
                    is StringRecord -> {
                        val formula = pendingStringFormula
                        if (formula != null && worksheetStarted) {
                            putCell(formula.column.toInt(), record.string.orEmpty())
                            pendingStringFormula = null
                        }
                    }
                    is EOFRecord -> if (worksheetStarted) {
                        flushCurrentRow()
                        return STOP_PROCESSING
                    }
                }
                return CONTINUE_PROCESSING
            }
        }

        val request = HSSFRequest().apply { addListenerForAllRecords(listener) }
        FileInputStream(file).use { source ->
            SmsXlsDeadlineInputStream(source, deadlineMs).use { deadlineSource ->
                POIFSFileSystem(deadlineSource).use { fileSystem ->
                    val workbookStreamName = when {
                        fileSystem.root.hasEntry("Workbook") -> "Workbook"
                        fileSystem.root.hasEntry("Book") -> "Book"
                        else -> throw IOException("لا يحتوي ملف XLS على تدفق Workbook صالح.")
                    }
                    // Keep the same deadline while processing the workbook stream after OLE2 opens.
                    fileSystem.createDocumentInputStream(workbookStreamName).use { document ->
                        SmsXlsDeadlineInputStream(document, deadlineMs).use { deadlineWorkbook ->
                            HSSFEventFactory().abortableProcessEvents(request, deadlineWorkbook)
                        }
                    }
                }
            }
        }
        flushCurrentRow()
        if (!worksheetStarted || workbookSheets.size != 1) rows.clear()
    }

    private fun moveToRow(rowIndex: Int): Boolean {
        val physicalRowNumber = rowIndex.toLong() + 1L
        if (physicalRowNumber > MAX_PREVIEW_PHYSICAL_ROW) {
            abortedAtPhysicalRowNumberForTest = physicalRowNumber
            return false
        }
        maxProcessedPhysicalRowNumberForTest =
            maxOf(maxProcessedPhysicalRowNumberForTest, physicalRowNumber)
        if (currentRowIndex != rowIndex) {
            flushCurrentRow()
            currentRowIndex = rowIndex
            currentCells = TreeMap()
        }
        return true
    }

    private fun moveToCell(cell: CellValueRecordInterface): Boolean =
        moveToRow(cell.row)

    private fun putCell(column: Int, value: String) {
        if (column !in 0 until MAX_PREVIEW_COLUMNS) return
        val bounded = value.take(MAX_CELL_CHARS)
        val currentTextLength = currentCells.values.sumOf { it.length.toLong() }
        if (bounded.length.toLong() > MAX_PREVIEW_ROW_TEXT_CHARS - currentTextLength) {
            throw IOException("تجاوز نص صف XLS حد المعاينة الآمن.")
        }
        currentCells[column] = bounded
    }

    private fun flushCurrentRow() {
        if (currentRowIndex < 0 || currentCells.isEmpty()) return
        val lastColumn = currentCells.lastKey()
        val cells = (0..lastColumn).map { column -> currentCells[column].orEmpty() }
        if (cells.any(String::isNotBlank)) {
            rows += SmsRawSpreadsheetRow(
                sheetName = workbookSheets.firstOrNull().orEmpty().ifBlank { "ورقة 1" },
                rowNumber = currentRowIndex.toLong() + 1L,
                cells = cells
            )
        }
        currentCells.clear()
    }

    private fun formatNumber(
        cell: CellValueRecordInterface,
        value: Double,
        tracker: FormatTrackingHSSFListener
    ): String {
        if (cell is NumberRecord || cell is FormulaRecord) {
            return runCatching { tracker.formatNumberDateCell(cell) }.getOrElse { decimalText(value) }
        }
        val formatIndex = tracker.getFormatIndex(cell)
        val formatString = tracker.getFormatString(cell)
        return if (formatIndex >= 0 && formatString != null) {
            formatter.formatRawCellContents(value, formatIndex, formatString)
        } else {
            decimalText(value)
        }
    }

    private fun decimalText(value: Double): String = runCatching {
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    }.getOrDefault(value.toString())

    private companion object {
        private const val MAX_PREVIEW_PHYSICAL_ROW = 65L
        private const val MAX_PREVIEW_COLUMNS = 64
        private const val MAX_CELL_CHARS = 262_144
        private const val MAX_PREVIEW_ROW_TEXT_CHARS = 2L * 1024L * 1024L
        private const val PREVIEW_DATA_ROWS = 5
        private const val DEFAULT_PREVIEW_TIMEOUT_MS = 10_000L
        private const val CONTINUE_PROCESSING: Short = 0
        private const val STOP_PROCESSING: Short = -1
    }
}

/** Distinguishes an expired bounded preview from an ordinary corrupt-workbook result. */
internal class SmsXlsPreviewDeadlineExceededException(message: String) : IOException(message)

/** Deadline guard used during both OLE2/POIFS construction and BIFF workbook parsing. */
internal class SmsXlsDeadlineInputStream(
    input: InputStream,
    private val deadlineMs: Long
) : FilterInputStream(input) {
    override fun read(): Int {
        checkDeadline()
        return super.read()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        checkDeadline()
        return super.read(buffer, offset, minOf(length, READ_CHUNK_BYTES))
    }

    private fun checkDeadline() {
        if (SystemClock.elapsedRealtime() >= deadlineMs) {
            throw SmsXlsPreviewDeadlineExceededException("انتهت مهلة معاينة ملف XLS بعد 10 ثوانٍ.")
        }
    }

    private companion object {
        private const val READ_CHUNK_BYTES = 8 * 1024
    }
}
