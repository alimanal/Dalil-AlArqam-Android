package com.example.domain.sms

import jxl.Workbook
import android.util.Log
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.PushbackReader
import java.util.zip.ZipFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale

interface SmsStreamingSpreadsheetReader : Closeable {
    fun sheets(): List<SmsWorkbookSheet>
    suspend fun readSampleRows(sheet: SmsWorkbookSheet, maxRows: Int = 30): List<SmsRawSpreadsheetRow>
    suspend fun forEachRow(sheet: SmsWorkbookSheet, onRow: suspend (SmsRawSpreadsheetRow) -> Boolean): Long
}

/** Chooses a reader from verified file signatures, not the display-name extension alone. */
object SmsStreamingReaderFactory {
    private val extensions = setOf("xlsx", "xlsm", "xls", "csv", "tsv")
    private val zipSignature = byteArrayOf(0x50, 0x4b, 0x03, 0x04)
    private val oleSignature = byteArrayOf(0xd0.toByte(), 0xcf.toByte(), 0x11, 0xe0.toByte(), 0xa1.toByte(), 0xb1.toByte(), 0x1a, 0xe1.toByte())

    fun readPrefix(file: File, maxBytes: Int = MAX_SIGNATURE_SNIFF_BYTES): ByteArray {
        require(maxBytes > 0) { "حد قراءة التوقيع يجب أن يكون موجباً." }
        val buffer = ByteArray(maxBytes)
        var total = 0
        FileInputStream(file).use { input ->
            while (total < buffer.size) {
                val count = input.read(buffer, total, buffer.size - total)
                if (count <= 0) break
                total += count
            }
        }
        return buffer.copyOf(total)
    }

    fun open(file: File, cacheDirectory: File): SmsStreamingSpreadsheetReader {
        require(file.isFile && file.length() > 0L) { "ملف التفريغ فارغ أو غير موجود." }
        val extension = file.extension.lowercase(Locale.ROOT)
        require(extension != "zip") { "ملفات ZIP المضغوطة ليست ملفات تفريغ SMS مباشرة." }
        val prefix = readPrefix(file)
        val isZip = prefix.size >= 4 && prefix.copyOfRange(0, 4).contentEquals(zipSignature)
        val isOle = prefix.size >= 8 && prefix.copyOfRange(0, 8).contentEquals(oleSignature)
        if (extension.isBlank()) {
            require(looksLikeSupportedExtensionlessFile(prefix)) {
                "الملف بلا امتداد ولا يحمل توقيع تفريغ SMS أو مصنف Excel معروفاً."
            }
        }
        return when {
            isZip -> {
                val isOoxmlWorkbook = ZipFile(file).use { zip -> zip.getEntry("xl/workbook.xml") != null }
                require(isOoxmlWorkbook) { "ملف ZIP عادي وليس مصنف Excel؛ تم استبعاده من استيراد SMS." }
                SmsXlsxStreamingReader(file, cacheDirectory)
            }
            extension == "xlsx" || extension == "xlsm" -> {
                require(isZip) { "محتوى XLSX/XLSM غير صالح أو لا يطابق توقيع المصنف." }
                SmsXlsxStreamingReader(file, cacheDirectory)
            }
            isOle || extension == "xls" -> {
                require(file.length() <= MAX_XLS_BYTES) {
                    "ملف XLS الثنائي أكبر من حد المعاينة الآمن البالغ 15 MiB."
                }
                SmsLegacyXlsStreamingReader(file)
            }
            extension == "csv" || extension == "tsv" || extension.isBlank() ->
                SmsDelimitedStreamingReader(file)
            else -> throw IllegalArgumentException("صيغة الملف غير مدعومة في استيراد SMS.")
        }
    }

    fun isSupportedExtension(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in extensions

    fun looksLikeSupportedExtensionlessFile(prefix: ByteArray): Boolean {
        if (prefix.isEmpty()) return false
        if (prefix.size >= 4 && prefix.copyOfRange(0, 4).contentEquals(zipSignature)) return true
        if (prefix.size >= 8 && prefix.copyOfRange(0, 8).contentEquals(oleSignature)) return true
        val sample = when {
            prefix.size >= 2 && prefix[0] == 0xff.toByte() && prefix[1] == 0xfe.toByte() ->
                String(prefix, 2, prefix.size - 2, Charsets.UTF_16LE)
            prefix.size >= 2 && prefix[0] == 0xfe.toByte() && prefix[1] == 0xff.toByte() ->
                String(prefix, 2, prefix.size - 2, Charsets.UTF_16BE)
            prefix.any { it == 0.toByte() } -> return false
            else -> String(prefix, Charsets.UTF_8)
        }.lowercase(Locale.ROOT)
        val smsSignatures = listOf(
            "sends", "receives", "datesend", "datereceive", "messages",
            "sender", "receiver", "recipient", "from number", "to number",
            "message body", "message text", "timestamp", "date/time", "body",
            "calling number", "called number", "submit time", "message data",
            "brief message export", "رقم المرسل", "المرسل", "المستقبل", "نص الرسالة", "نص الرساله"
        )
        return smsSignatures.any { sample.contains(it) }
    }

    fun shouldSkipLegacyXls(name: String, prefix: ByteArray, sizeBytes: Long): Boolean {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val isOle = prefix.size >= 8 && prefix.copyOfRange(0, 8).contentEquals(oleSignature)
        return (extension == "xls" || extension.isBlank() && isOle) && sizeBytes > MAX_XLS_BYTES
    }

    const val MAX_XLS_BYTES = 15L * 1024L * 1024L
    const val MAX_SIGNATURE_SNIFF_BYTES = 64 * 1024
}

private class SmsDelimitedStreamingReader(private val file: File) : SmsStreamingSpreadsheetReader {
    private val delimiter = detectDelimiter(file)
    private val sheet = SmsWorkbookSheet(file.nameWithoutExtension.ifBlank { "رسائل SMS" }, "0")

    override fun sheets(): List<SmsWorkbookSheet> = listOf(sheet)

    override suspend fun readSampleRows(sheet: SmsWorkbookSheet, maxRows: Int): List<SmsRawSpreadsheetRow> {
        val sample = ArrayList<SmsRawSpreadsheetRow>(maxRows.coerceAtLeast(1) + 8)
        var headerRow: Long? = null
        var rowsAfterHeader = 0
        forEachRow(sheet) { row ->
            sample += row
            if (headerRow == null && SmsColumnDetector.isSmsHeaderRow(row.cells)) {
                headerRow = row.rowNumber
            }
            val currentHeaderRow = headerRow
            if (currentHeaderRow != null && row.rowNumber > currentHeaderRow) {
                rowsAfterHeader++
            }
            if (currentHeaderRow != null) rowsAfterHeader < maxRows.coerceAtLeast(1)
            else sample.size < MAX_HEADER_PREAMBLE_ROWS
        }
        return sample
    }

    override suspend fun forEachRow(
        sheet: SmsWorkbookSheet,
        onRow: suspend (SmsRawSpreadsheetRow) -> Boolean
    ): Long {
        require(sheet.entryPath == "0") { "ورقة CSV غير معروفة." }
        var rowNumber = 0L
        var delivered = 0L
        readDelimitedRecords(file, delimiter) { cells ->
            rowNumber++
            val clean = cells.mapIndexed { index, value -> if (index == 0) value.removePrefix("\uFEFF") else value }
            if (clean.any(String::isNotBlank)) {
                delivered++
                onRow(SmsRawSpreadsheetRow(sheet.name, rowNumber, clean))
            } else true
        }.let { }
        return delivered
    }

    override fun close() = Unit

    companion object { private const val MAX_HEADER_PREAMBLE_ROWS = 200 }
}

private class SmsLegacyXlsStreamingReader(file: File) : SmsStreamingSpreadsheetReader {
    private val workbook = Workbook.getWorkbook(file)
    private val sheetList = workbook.sheetNames.mapIndexed { index, name ->
        SmsWorkbookSheet(name.ifBlank { "ورقة ${index + 1}" }, index.toString())
    }

    override fun sheets(): List<SmsWorkbookSheet> = sheetList

    override suspend fun readSampleRows(sheet: SmsWorkbookSheet, maxRows: Int): List<SmsRawSpreadsheetRow> {
        val sample = ArrayList<SmsRawSpreadsheetRow>(maxRows.coerceAtLeast(1) + 8)
        var headerRow: Long? = null
        var rowsAfterHeader = 0
        forEachRow(sheet) { row ->
            sample += row
            if (headerRow == null && SmsColumnDetector.isSmsHeaderRow(row.cells)) {
                headerRow = row.rowNumber
            }
            val currentHeaderRow = headerRow
            if (currentHeaderRow != null && row.rowNumber > currentHeaderRow) {
                rowsAfterHeader++
            }
            if (currentHeaderRow != null) rowsAfterHeader < maxRows.coerceAtLeast(1)
            else sample.size < MAX_HEADER_PREAMBLE_ROWS
        }
        return sample
    }

    override suspend fun forEachRow(
        sheet: SmsWorkbookSheet,
        onRow: suspend (SmsRawSpreadsheetRow) -> Boolean
    ): Long {
        val index = sheet.entryPath.toIntOrNull() ?: return 0L
        require(index in sheetList.indices) { "ورقة XLS غير موجودة: ${sheet.name}" }
        val source = workbook.getSheet(index)
        val columns = source.columns.coerceAtMost(MAX_COLUMNS)
        var delivered = 0L
        for (rowIndex in 0 until source.rows) {
            val cells = (0 until columns).map { column -> source.getCell(column, rowIndex).contents.orEmpty().take(MAX_CELL_CHARS) }
            if (cells.any(String::isNotBlank)) {
                delivered++
                if (!onRow(SmsRawSpreadsheetRow(sheet.name, rowIndex + 1L, cells))) break
            }
        }
        return delivered
    }

    override fun close() {
        // [مُضاف] Preserve best-effort close behavior while consuming runCatching's result.
        runCatching { workbook.close() }.onFailure { error ->
            Log.w("SmsStreaming", "تعذر إغلاق مصنف XLS بعد القراءة.", error)
        }
    }

    companion object {
        private const val MAX_HEADER_PREAMBLE_ROWS = 200
        private const val MAX_COLUMNS = 256
        private const val MAX_CELL_CHARS = 262_144
    }
}

private suspend fun readDelimitedRecords(
    file: File,
    delimiter: Char,
    onRecord: suspend (List<String>) -> Boolean
) {
    val source = PushbackReader(BufferedReader(InputStreamReader(FileInputStream(file), detectCharset(file))), 2)
    source.use { reader ->
        val fields = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var rowHasContent = false
        var keepReading = true

        suspend fun finishRecord(): Boolean {
            fields += field.toString()
            field.setLength(0)
            val record = fields.toList()
            fields.clear()
            rowHasContent = false
            return if (record.any(String::isNotBlank)) onRecord(record) else true
        }

        while (keepReading) {
            val code = reader.read()
            if (code < 0) {
                if (inQuotes) throw IllegalArgumentException("ملف CSV يحتوي على علامة اقتباس مفتوحة.")
                if (rowHasContent || field.isNotEmpty() || fields.isNotEmpty()) keepReading = finishRecord()
                break
            }
            val ch = code.toChar()
            when {
                ch == '"' && inQuotes -> {
                    val next = reader.read()
                    if (next == '"'.code) field.append('"')
                    else {
                        inQuotes = false
                        if (next >= 0) reader.unread(next)
                    }
                    rowHasContent = true
                }
                ch == '"' && field.isEmpty() -> { inQuotes = true; rowHasContent = true }
                ch == delimiter && !inQuotes -> {
                    fields += field.toString()
                    field.setLength(0)
                    require(fields.size < MAX_COLUMNS) { "ملف CSV يحتوي على أكثر من 256 عموداً." }
                    rowHasContent = true
                }
                (ch == '\n' || ch == '\r') && !inQuotes -> {
                    if (ch == '\r') {
                        val next = reader.read()
                        if (next >= 0 && next != '\n'.code) reader.unread(next)
                    }
                    keepReading = finishRecord()
                }
                else -> {
                    field.append(ch)
                    require(field.length <= MAX_CELL_CHARS) { "أحد حقول CSV يتجاوز الحد الآمن للقراءة." }
                    rowHasContent = true
                }
            }
        }
    }
}

private fun detectDelimiter(file: File): Char {
    if (file.extension.equals("tsv", ignoreCase = true)) return '\t'
    // Inspect a bounded prefix across multiple physical lines: exports may start
    // with a title row before the actual delimited header.
    val sample = FileInputStream(file).use { input ->
        val bytes = ByteArray(64 * 1024)
        val count = input.read(bytes).coerceAtLeast(0)
        String(bytes, 0, count, detectCharset(file))
    }
    val counts = linkedMapOf('\t' to 0, ',' to 0, ';' to 0)
    var quoted = false
    var index = 0
    while (index < sample.length) {
        val ch = sample[index]
        when {
            ch == '"' && quoted && index + 1 < sample.length && sample[index + 1] == '"' -> index++
            ch == '"' -> quoted = !quoted
            !quoted && counts.containsKey(ch) -> counts[ch] = counts.getValue(ch) + 1
        }
        index++
    }
    return counts.maxByOrNull { it.value }?.key?.takeIf { counts.getValue(it) > 0 } ?: ','
}

private fun detectCharset(file: File): Charset {
    val first = ByteArray(3)
    val count = FileInputStream(file).use { it.read(first) }
    return when {
        count >= 2 && first[0] == 0xff.toByte() && first[1] == 0xfe.toByte() -> Charsets.UTF_16LE
        count >= 2 && first[0] == 0xfe.toByte() && first[1] == 0xff.toByte() -> Charsets.UTF_16BE
        else -> StandardCharsets.UTF_8
    }
}

private const val MAX_COLUMNS = 256
private const val MAX_CELL_CHARS = 262_144
