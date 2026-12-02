package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer

object ColumnDetector {

    private val NAME_KEYWORDS = listOf(
        "الاسم", "اسم", "الاسماء", "الاسم الكامل", "صاحب الرقم", "المالك",
        "العميل", "الموظف", "الجهة", "المتصل", "الشخص", "المشترك",
        "name", "full_name", "fullname", "display_name", "contact", "caller",
        "title", "person", "client", "customer", "owner", "first_name", "fname"
    )

    private val PHONE_KEYWORDS = listOf(
        "الرقم", "رقم", "الهاتف", "هاتف", "جوال", "الجوال", "موبايل", "الموبايل",
        "تلفون", "التلفون", "تليفون", "واتس", "واتساب", "اتصال", "هواتف",
        "phone", "mobile", "tel", "telephone", "cell", "whatsapp", "number",
        "num", "msisdn", "contact_number", "phone1", "phone2", "phone3",
        "mobile1", "mobile2", "tel1", "tel2"
    )

    private val IGNORED_KEYWORDS = listOf(
        "العنوان", "عنوان", "ملاحظات", "ملاحظة", "البريد", "ايميل", "الايميل",
        "التاريخ", "الوصف", "المدينة", "المحافظة", "الشارع", "الرقم التسلسلي", "م",
        "address", "note", "notes", "email", "mail", "date", "created", "updated",
        "city", "street", "description", "remark", "id", "serial", "index"
    )

    data class DetectionResult(
        val hasHeaderRow: Boolean,
        val headers: List<String>,
        val dataRows: List<List<String>>,
        val detectedNameColumn: Int?,
        val detectedPhoneColumns: List<Int>
    )

    fun detectColumns(rawRows: List<List<String>>): DetectionResult {
        if (rawRows.isEmpty()) {
            return DetectionResult(false, emptyList(), emptyList(), null, emptyList())
        }

        val maxCols = rawRows.maxOf { it.size }.coerceAtLeast(1)
        val firstRow = rawRows.first()
        val hasHeader = looksLikeHeaderRow(firstRow, rawRows.drop(1).take(10))

        val headers = if (hasHeader) {
            (0 until maxCols).map { idx ->
                firstRow.getOrNull(idx)?.trim().orEmpty().ifBlank { "عمود ${idx + 1}" }
            }
        } else {
            (0 until maxCols).map { idx -> "عمود ${idx + 1}" }
        }

        val dataRows = if (hasHeader) rawRows.drop(1) else rawRows
        val sampleRows = dataRows.take(50)

        val nameScores = DoubleArray(maxCols)
        val phoneScores = DoubleArray(maxCols)

        for (col in 0 until maxCols) {
            val headerNorm = if (hasHeader) ArabicNormalizer.normalize(headers[col]) else ""
            if (headerNorm.isNotEmpty()) {
                if (IGNORED_KEYWORDS.any { headerNorm == ArabicNormalizer.normalize(it) }) {
                    nameScores[col] -= 2.0
                    phoneScores[col] -= 2.0
                }
                if (NAME_KEYWORDS.any { headerNorm.contains(ArabicNormalizer.normalize(it)) }) {
                    nameScores[col] += 5.0
                }
                if (PHONE_KEYWORDS.any { headerNorm.contains(ArabicNormalizer.normalize(it)) }) {
                    phoneScores[col] += 5.0
                }
            }

            // Content-based scoring
            val nonEmpty = sampleRows.mapNotNull { r -> r.getOrNull(col)?.trim()?.takeIf { it.isNotEmpty() } }
            if (nonEmpty.isNotEmpty()) {
                var phoneLikeCount = 0
                var textLikeCount = 0
                for (cell in nonEmpty) {
                    val ascii = ArabicNormalizer.normalizeDigitsToAscii(cell)
                    val digits = ascii.count { it.isDigit() }
                    val letters = ascii.count { it.isLetter() }
                    if (digits >= 6 && letters == 0) {
                        phoneLikeCount++
                    } else if (letters >= 2 && digits < letters) {
                        textLikeCount++
                    }
                }
                val phoneRatio = phoneLikeCount.toDouble() / nonEmpty.size
                val textRatio = textLikeCount.toDouble() / nonEmpty.size

                if (phoneRatio >= 0.45) {
                    phoneScores[col] += phoneRatio * 6.0
                }
                if (textRatio >= 0.45) {
                    nameScores[col] += textRatio * 5.0
                }
            }
        }

        val detectedPhones = (0 until maxCols)
            .filter { phoneScores[it] >= 2.5 }
            .sortedByDescending { phoneScores[it] }

        val detectedName = (0 until maxCols)
            .filter { it !in detectedPhones && nameScores[it] >= 2.0 }
            .maxByOrNull { nameScores[it] }

        return DetectionResult(
            hasHeaderRow = hasHeader,
            headers = headers,
            dataRows = dataRows,
            detectedNameColumn = detectedName,
            detectedPhoneColumns = detectedPhones
        )
    }

    private fun looksLikeHeaderRow(firstRow: List<String>, nextRows: List<List<String>>): Boolean {
        if (firstRow.isEmpty()) return false
        val firstRowNormalized = firstRow.map { ArabicNormalizer.normalize(it) }
        val keywordMatches = firstRowNormalized.count { cell ->
            cell.isNotEmpty() && (
                NAME_KEYWORDS.any { cell.contains(ArabicNormalizer.normalize(it)) } ||
                    PHONE_KEYWORDS.any { cell.contains(ArabicNormalizer.normalize(it)) } ||
                    IGNORED_KEYWORDS.any { cell == ArabicNormalizer.normalize(it) }
                )
        }
        if (keywordMatches >= 1) return true

        // If first row has zero phone-like cells while next rows do have phone-like cells, first row is likely a header
        val firstRowHasPhone = firstRow.any { cell ->
            val ascii = ArabicNormalizer.normalizeDigitsToAscii(cell.trim())
            ascii.count { it.isDigit() } >= 6 && ascii.none { it.isLetter() }
        }
        val nextRowsHavePhone = nextRows.any { row ->
            row.any { cell ->
                val ascii = ArabicNormalizer.normalizeDigitsToAscii(cell.trim())
                ascii.count { it.isDigit() } >= 6 && ascii.none { it.isLetter() }
            }
        }
        return !firstRowHasPhone && nextRowsHavePhone
    }

    fun isPhoneColumnName(columnName: String): Boolean {
        val norm = ArabicNormalizer.normalize(columnName)
        return PHONE_KEYWORDS.any { norm.contains(ArabicNormalizer.normalize(it)) }
    }

    fun isNameColumnName(columnName: String): Boolean {
        val norm = ArabicNormalizer.normalize(columnName)
        return NAME_KEYWORDS.any { norm.contains(ArabicNormalizer.normalize(it)) }
    }

    fun looksLikePhoneValue(value: String): Boolean {
        return PhoneNormalizer.extractDigitsQuery(value).length >= 6 &&
            ArabicNormalizer.normalizeDigitsToAscii(value).none { it.isLetter() }
    }
}
