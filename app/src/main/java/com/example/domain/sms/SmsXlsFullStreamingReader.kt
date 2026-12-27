package com.example.domain.sms

import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import org.apache.poi.hssf.eventusermodel.AbortableHSSFListener
import org.apache.poi.hssf.eventusermodel.FormatTrackingHSSFListener
import org.apache.poi.hssf.eventusermodel.HSSFEventFactory
import org.apache.poi.hssf.eventusermodel.HSSFListener
import org.apache.poi.hssf.eventusermodel.HSSFRequest
import org.apache.poi.hssf.record.BOFRecord
import org.apache.poi.hssf.record.BlankRecord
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
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.math.BigDecimal
import java.util.Locale
import java.util.TreeMap

/**
 * Full, row-at-a-time BIFF8 reader for import. It keeps only the current row and the
 * shared-string table required by the HSSF event model; it never creates an HSSFWorkbook.
 */
internal class SmsXlsFullStreamingReader(
    private val file: File
) : SmsStreamingSpreadsheetReader {
    private val sheetNames = ArrayList<String>(1)
    private val formatter = DataFormatter(Locale.US)
    private var worksheetStarted = false

    init {
        require(file.isFile && file.length() > 0L) { "ملف XLS غير موجود أو فارغ." }
        readSheetMetadata()
    }

    override fun sheets(): List<SmsWorkbookSheet> =
        if (worksheetStarted && sheetNames.size == 1) {
            listOf(SmsWorkbookSheet(sheetNames.single().ifBlank { "ورقة 1" }, "0"))
        } else {
            emptyList()
        }

    override suspend fun readSampleRows(
        sheet: SmsWorkbookSheet,
        maxRows: Int
    ): List<SmsRawSpreadsheetRow> {
        val sample = ArrayList<SmsRawSpreadsheetRow>(maxRows.coerceAtLeast(1))
        forEachRow(sheet) { row ->
            sample += row
            sample.size < maxRows.coerceAtLeast(1)
        }
        return sample
    }

    private fun readSheetMetadata() {
        val listener = object : AbortableHSSFListener() {
            override fun abortableProcessRecord(record: Record): Short {
                when (record) {
                    is BoundSheetRecord -> {
                        sheetNames += record.sheetname
                        if (sheetNames.size > 1) return STOP_PROCESSING
                    }
                    is BOFRecord -> if (record.type == BOFRecord.TYPE_WORKSHEET) {
                        worksheetStarted = sheetNames.size == 1
                        return STOP_PROCESSING
                    }
                }
                return CONTINUE_PROCESSING
            }
        }
        val request = HSSFRequest().apply { addListenerForAllRecords(listener) }
        FileInputStream(file).use { source ->
            POIFSFileSystem(source).use { fileSystem ->
                val workbookStreamName = when {
                    fileSystem.root.hasEntry("Workbook") -> "Workbook"
                    fileSystem.root.hasEntry("Book") -> "Book"
                    else -> throw IOException("لا يحتوي ملف XLS على تدفق Workbook صالح.")
                }
                fileSystem.createDocumentInputStream(workbookStreamName).use { workbookStream ->
                    HSSFEventFactory().abortableProcessEvents(request, workbookStream)
                }
            }
        }
    }

    override suspend fun forEachRow(
        sheet: SmsWorkbookSheet,
        onRow: suspend (SmsRawSpreadsheetRow) -> Boolean
    ): Long {
        require(sheet.entryPath == "0" && sheets().singleOrNull()?.name == sheet.name) {
            "ورقة XLS غير موجودة: ${sheet.name}"
        }
        val callerContext = currentCoroutineContext()
        var deliveredRows = 0L
        var currentRowIndex = -1
        var currentCells = TreeMap<Int, String>()
        var currentRowKeepGoing = true
        var pendingStringFormula: FormulaRecord? = null
        var sharedStringTable: SSTRecord? = null
        var recordCount = 0L
        var currentWorksheetStarted = false

        fun flushCurrentRow(): Boolean {
            if (currentRowIndex < 0 || currentCells.isEmpty()) return true
            val lastColumn = currentCells.lastKey()
            val cells = (0..lastColumn).map { column -> currentCells[column].orEmpty() }
            currentCells.clear()
            // Styled blank rows carry BlankRecord records but no cell values. Do not send them
            // to the import pipeline or count them as source data rows.
            if (cells.none(String::isNotBlank)) return true
            callerContext.ensureActive()
            val row = SmsRawSpreadsheetRow(
                sheetName = sheet.name,
                rowNumber = currentRowIndex.toLong() + 1L,
                cells = cells
            )
            val keepGoing = runBlocking { onRow(row) }
            if (keepGoing) deliveredRows++
            return keepGoing
        }

        fun moveToRow(rowIndex: Int): Boolean {
            if (rowIndex < 0) return true
            if (currentRowIndex != rowIndex) {
                if (!flushCurrentRow()) {
                    currentRowKeepGoing = false
                    return false
                }
                currentRowIndex = rowIndex
                currentCells = TreeMap()
            }
            return true
        }

        fun moveToCell(cell: CellValueRecordInterface): Boolean = moveToRow(cell.row)

        fun putCell(column: Int, value: String) {
            if (column !in 0 until MAX_COLUMNS) return
            val bounded = value.take(MAX_CELL_CHARS)
            val currentTextLength = currentCells.values.sumOf { it.length.toLong() }
            if (bounded.length.toLong() > MAX_ROW_TEXT_CHARS - currentTextLength) {
                throw IOException("تجاوز نص صف XLS حد القراءة الآمن.")
            }
            currentCells[column] = bounded
        }

        val formatTracker = FormatTrackingHSSFListener(HSSFListener { })
        val listener = object : AbortableHSSFListener() {
            override fun abortableProcessRecord(record: Record): Short {
                recordCount++
                if ((recordCount and RECORD_CANCELLATION_MASK) == 0L) {
                    callerContext.ensureActive()
                }
                formatTracker.processRecord(record)

                when (record) {
                    is SSTRecord -> sharedStringTable = record
                    is BOFRecord -> if (record.type == BOFRecord.TYPE_WORKSHEET) currentWorksheetStarted = true
                    is LabelSSTRecord -> if (currentWorksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(
                            record.column.toInt(),
                            sharedStringTable?.getString(record.getSSTIndex())?.toString().orEmpty()
                        )
                    }
                    is LabelRecord -> if (currentWorksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(record.column.toInt(), record.value.orEmpty())
                    }
                    is NumberRecord -> if (currentWorksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(record.column.toInt(), formatNumber(record, record.value, formatTracker))
                    }
                    is RKRecord -> if (currentWorksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        putCell(record.column.toInt(), formatNumber(record, record.getRKNumber(), formatTracker))
                    }
                    is MulRKRecord -> if (currentWorksheetStarted) {
                        if (!moveToRow(record.row)) return STOP_PROCESSING
                        val firstColumn = record.firstColumn
                        repeat(record.numColumns) { offset ->
                            val column = firstColumn + offset
                            if (column in 0 until MAX_COLUMNS) {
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
                    is BlankRecord -> if (
                        currentWorksheetStarted &&
                        record.row == currentRowIndex &&
                        currentCells.isNotEmpty()
                    ) {
                        // Preserve trailing blank columns only after this row already contains
                        // values. Standalone styled blank rows are ignored without allocating a row.
                        putCell(record.column.toInt(), "")
                    }
                    is BoolErrRecord -> if (currentWorksheetStarted) {
                        if (!moveToCell(record)) return STOP_PROCESSING
                        if (record.isBoolean()) {
                            putCell(record.column.toInt(), record.getBooleanValue().toString())
                        }
                    }
                    is FormulaRecord -> if (currentWorksheetStarted) {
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
                        if (formula != null && currentWorksheetStarted) {
                            putCell(formula.column.toInt(), record.string.orEmpty())
                            pendingStringFormula = null
                        }
                    }
                    is EOFRecord -> if (currentWorksheetStarted) {
                        currentRowKeepGoing = flushCurrentRow()
                        return STOP_PROCESSING
                    }
                }
                return if (currentRowKeepGoing) CONTINUE_PROCESSING else STOP_PROCESSING
            }
        }

        val request = HSSFRequest().apply { addListenerForAllRecords(listener) }
        try {
            FileInputStream(file).use { source ->
                POIFSFileSystem(source).use { fileSystem ->
                    val workbookStreamName = when {
                        fileSystem.root.hasEntry("Workbook") -> "Workbook"
                        fileSystem.root.hasEntry("Book") -> "Book"
                        else -> throw IOException("لا يحتوي ملف XLS على تدفق Workbook صالح.")
                    }
                    fileSystem.createDocumentInputStream(workbookStreamName).use { workbookStream ->
                        HSSFEventFactory().abortableProcessEvents(request, workbookStream)
                    }
                }
            }
            if (currentRowKeepGoing) flushCurrentRow()
            callerContext.ensureActive()
            return deliveredRows
        } finally {
            sharedStringTable = null
            pendingStringFormula = null
            currentCells.clear()
        }
    }

    override fun close() = Unit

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
        private const val MAX_COLUMNS = 256
        private const val MAX_CELL_CHARS = 262_144
        private const val MAX_ROW_TEXT_CHARS = 2L * 1024L * 1024L
        private const val RECORD_CANCELLATION_MASK = 0x3ffL
        private const val CONTINUE_PROCESSING: Short = 0
        private const val STOP_PROCESSING: Short = -1
    }
}
