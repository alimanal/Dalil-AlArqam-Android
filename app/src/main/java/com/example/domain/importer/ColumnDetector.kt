package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer

object ColumnDetector {
    private val NAME_KEYWORDS = listOf(
        "الاسم", "اسم", "الاسماء", "الاسم الكامل", "صاحب الرقم", "المالك", "العميل",
        "الموظف", "الجهة", "المتصل", "الشخص", "المشترك", "name", "full_name",
        "fullname", "display_name", "contact", "caller", "title", "person", "client",
        "customer", "owner", "first_name", "fname"
    )
    private val PHONE_KEYWORDS = listOf(
        "الرقم", "رقم", "الهاتف", "هاتف", "جوال", "الجوال", "موبايل", "الموبايل",
        "تلفون", "التلفون", "تليفون", "واتس", "واتساب", "اتصال", "هواتف",
        "phone", "mobile", "tel", "telephone", "cell", "whatsapp", "number",
        "num", "msisdn", "contact_number", "phone1", "phone2", "phone3", "mobile1",
        "mobile2", "tel1", "tel2"
    )
    private val IGNORED_KEYWORDS = listOf(
        "العنوان", "عنوان", "ملاحظات", "ملاحظة", "البريد", "ايميل", "الايميل",
        "التاريخ", "الوصف", "المدينة", "المحافظة", "الشارع", "الرقم التسلسلي",
        "رقم تسلسلي", "اسم الملف", "اسم الورقة", "file name", "sheet name", "serial number",
        "address", "note", "notes", "email", "mail", "date", "created", "updated",
        "city", "street", "description", "remark", "id", "serial", "index"
    )

    data class DetectionResult(
        val hasHeaderRow: Boolean, val headers: List<String>, val dataRows: List<List<String>>,
        val detectedNameColumn: Int?, val detectedPhoneColumns: List<Int>,
        val headerRowIndex: Int? = null,
        val firstDataRowNumber: Int = if (hasHeaderRow) 2 else 1
    )

    fun detectColumns(rawRows: List<List<String>>): DetectionResult {
        if (rawRows.isEmpty()) return DetectionResult(false, emptyList(), emptyList(), null, emptyList())
        val maxCols = rawRows.maxOf { it.size }.coerceAtLeast(1)
        val headerIndex = findHeaderRowIndex(rawRows)
        val headerRow = headerIndex?.let(rawRows::get)
        val hasHeader = headerRow != null
        val headers = if (headerRow != null) {
            (0 until maxCols).map { i -> headerRow.getOrNull(i)?.trim().orEmpty().ifBlank { "عمود ${i + 1}" } }
        } else (0 until maxCols).map { "عمود ${it + 1}" }
        val dataRows = rawRows.drop(headerIndex?.plus(1) ?: 0)
        val sampleRows = dataRows.take(50)
        val nameScores = DoubleArray(maxCols)
        val phoneScores = DoubleArray(maxCols)

        for (col in 0 until maxCols) {
            val headerNorm = if (hasHeader) ArabicNormalizer.normalize(headers[col]) else ""
            val ignored = headerNorm.isNotEmpty() &&
                IGNORED_KEYWORDS.any { headerNorm == ArabicNormalizer.normalize(it) }
            if (headerNorm.isNotEmpty()) {
                if (ignored) {
                    nameScores[col] -= 2.0
                    phoneScores[col] -= 2.0
                } else {
                    if (NAME_KEYWORDS.any { headerNorm.contains(ArabicNormalizer.normalize(it)) }) nameScores[col] += 5.0
                    if (PHONE_KEYWORDS.any { headerNorm.contains(ArabicNormalizer.normalize(it)) }) phoneScores[col] += 5.0
                }
            }
            val nonEmpty = sampleRows.mapNotNull { it.getOrNull(col)?.trim()?.takeIf(String::isNotEmpty) }
            if (nonEmpty.isNotEmpty()) {
                var phones = 0
                var names = 0
                for (cell in nonEmpty) {
                    val ascii = ArabicNormalizer.normalizeDigitsToAscii(cell)
                    val digits = ascii.count(Char::isDigit)
                    val letters = ascii.count(Char::isLetter)
                    if (digits >= 6 && letters == 0) phones++
                    else if (letters >= 2 && digits < letters) names++
                }
                val phoneRatio = phones.toDouble() / nonEmpty.size
                val nameRatio = names.toDouble() / nonEmpty.size
                if (phoneRatio >= 0.45) phoneScores[col] += phoneRatio * 6.0
                if (nameRatio >= 0.45) nameScores[col] += nameRatio * 5.0
            }
        }
        val phoneColumns = (0 until maxCols).filter { phoneScores[it] >= 2.5 }.sortedByDescending { phoneScores[it] }
        val nameColumn = (0 until maxCols).filter { it !in phoneColumns && nameScores[it] >= 2.0 }
            .maxByOrNull { nameScores[it] }
        return DetectionResult(hasHeader, headers, dataRows, nameColumn, phoneColumns,
            headerIndex, headerIndex?.plus(2) ?: 1)
    }

    private fun findHeaderRowIndex(rows: List<List<String>>): Int? {
        for (index in 0 until minOf(rows.size, 40)) {
            var hasName = false
            var hasPhone = false
            var matched = 0
            rows[index].forEach { raw ->
                val value = ArabicNormalizer.normalize(raw)
                if (value.isBlank()) return@forEach
                val ignored = IGNORED_KEYWORDS.any { value == ArabicNormalizer.normalize(it) }
                val name = !ignored && NAME_KEYWORDS.any { value.contains(ArabicNormalizer.normalize(it)) }
                val phone = !ignored && PHONE_KEYWORDS.any { value.contains(ArabicNormalizer.normalize(it)) }
                if (name) hasName = true
                if (phone) hasPhone = true
                if (name || phone || ignored) matched++
            }
            if (hasName && hasPhone && matched >= 2) return index
        }
        // Compatibility for generic two-column tables, but never discard a one-cell title.
        val first = rows.firstOrNull().orEmpty()
        if (first.count(String::isNotBlank) >= 2) {
            val firstHasPhone = first.any(::looksLikePhoneValue)
            val followingHasPhone = rows.drop(1).take(10).any { row -> row.any(::looksLikePhoneValue) }
            if (!firstHasPhone && followingHasPhone) return 0
        }
        return null
    }

    fun isPhoneColumnName(columnName: String): Boolean {
        val norm = ArabicNormalizer.normalize(columnName)
        return PHONE_KEYWORDS.any { norm.contains(ArabicNormalizer.normalize(it)) } &&
            IGNORED_KEYWORDS.none { norm == ArabicNormalizer.normalize(it) }
    }
    fun isNameColumnName(columnName: String): Boolean {
        val norm = ArabicNormalizer.normalize(columnName)
        return NAME_KEYWORDS.any { norm.contains(ArabicNormalizer.normalize(it)) } &&
            IGNORED_KEYWORDS.none { norm == ArabicNormalizer.normalize(it) }
    }
    fun looksLikePhoneValue(value: String): Boolean =
        PhoneNormalizer.extractDigitsQuery(value).length >= 6 &&
            ArabicNormalizer.normalizeDigitsToAscii(value).none { it.isLetter() }
}