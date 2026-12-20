package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer

/** Compatibility facade; content decisions are made independently for every sheet. */
object ContactsOnlyFileFilter {
    private val smsNameIndicators = listOf(
        "sms", "messages", "message", "رسائل", "تفريغ رسائل", "inbox", "sent",
        "صادر", "وارد", "calllog", "call log", "سجل المكالمات"
    ).map(::normalize)

    fun isSmsLikeFile(fileName: String, sheets: List<ParsedSheetTable> = emptyList()): Boolean {
        val normalizedName = normalize(fileName)
        if (smsNameIndicators.any { it.isNotBlank() && normalizedName.contains(it) }) return true
        return sheets.any { sheet ->
            SheetContentClassifier.classify(sheet).type in
                setOf(SheetContentType.SMS, SheetContentType.CALL_LOG)
        }
    }

    fun isContactsOnlyCandidate(fileName: String, sheets: List<ParsedSheetTable>): Boolean =
        sheets.any { SheetContentClassifier.classify(it).type == SheetContentType.CONTACTS } ||
            (sheets.isEmpty() && fileName.substringAfterLast('.', "").equals("vcf", ignoreCase = true))

    private fun normalize(value: String): String =
        ArabicNormalizer.normalize(ArabicNormalizer.normalizeDigitsToAscii(value))
}
