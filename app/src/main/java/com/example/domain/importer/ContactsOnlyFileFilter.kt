package com.example.domain.importer
import com.example.domain.normalization.ArabicNormalizer

/** Automatically separates phone-directory exports from SMS and call-log dumps. */
object ContactsOnlyFileFilter {
    private val smsIndicators = listOf(
        "sms", "messages", "message", "رسائل", "تفريغ رسائل", "inbox", "sent",
        "صادر", "وارد", "body", "calllog", "call log", "سجل المكالمات"
    ).map(::normalize)
    private val contactIndicators = listOf(
        "contacts", "contact", "phonebook", "phone book", "دليل", "ارقام", "جهات", "اسماء", "أسماء"
    ).map(::normalize)

    fun isSmsLikeFile(fileName: String, sheets: List<ParsedSheetTable> = emptyList()): Boolean {
        val normalizedName = normalize(fileName)
        if (smsIndicators.any { it.isNotBlank() && normalizedName.contains(it) }) return true
        val headers = sheets.flatMap { it.headers }.joinToString(" ") { normalize(it) }
        if (smsIndicators.any { it.isNotBlank() && headers.contains(it) }) return true
        val rows = sheets.flatMap { it.rows.take(50) }
        if (rows.isNotEmpty()) {
            val longTextRows = rows.count { row -> row.any { it.trim().length >= 240 } }
            if (longTextRows.toDouble() / rows.size.toDouble() >= 0.10) return true
        }
        return false
    }

    fun isContactsOnlyCandidate(fileName: String, sheets: List<ParsedSheetTable>): Boolean {
        if (isSmsLikeFile(fileName, sheets)) return false
        if (fileName.substringAfterLast('.', "").equals("vcf", ignoreCase = true)) return true
        val normalizedName = normalize(fileName)
        if (contactIndicators.any { it.isNotBlank() && normalizedName.contains(it) }) return true
        return sheets.any { sheet ->
            val sample = buildList { add(sheet.headers); addAll(sheet.rows.take(50)) }
            val detected = ColumnDetector.detectColumns(sample)
            detected.detectedNameColumn != null && detected.detectedPhoneColumns.isNotEmpty()
        }
    }

    private fun normalize(value: String): String =
        ArabicNormalizer.normalize(ArabicNormalizer.normalizeDigitsToAscii(value))
}
