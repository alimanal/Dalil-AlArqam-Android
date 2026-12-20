package com.example.domain.sms

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.NormalizedPhoneResult

/**
 * Canonical digit-only representations used when looking for a number inside imported SMS text.
 * Stored archive rows remain unchanged; this is a search-only projection.
 */
data class SmsPhoneLookupTokens(
    val nationalDigits: String,
    val internationalDigits: String,
    val international00Digits: String,
    val localDigits: String
) {
    fun all(): List<String> = listOf(
        nationalDigits,
        internationalDigits,
        international00Digits,
        localDigits
    ).filter(String::isNotBlank).distinct()

    /** Broad SQLite LIKE filters; exact boundaries are checked by SmsPhoneReferenceMatcher on IO. */
    fun candidateLikePatterns(): List<String> {
        val arabic = "٠١٢٣٤٥٦٧٨٩"
        val easternArabic = "۰۱۲۳۴۵۶۷۸۹"
        return all().flatMap { token ->
            val variants = listOf(
                token,
                token.map { digit -> if (digit in '0'..'9') arabic[digit - '0'] else digit }.joinToString(""),
                token.map { digit -> if (digit in '0'..'9') easternArabic[digit - '0'] else digit }.joinToString("")
            )
            variants.map { value -> "%${value.toCharArray().joinToString("%")}%" }
        }.distinct()
    }

    companion object {
        fun from(phone: NormalizedPhoneResult): SmsPhoneLookupTokens {
            require(phone.isValid && phone.nationalDigits.isNotBlank() && phone.normalizedPhone.isNotBlank()) {
                "لا يمكن إنشاء مفاتيح بحث لرقم غير صالح."
            }
            val international = phone.normalizedPhone.filter(Char::isDigit)
            val local = if (phone.isYemeni) "0${phone.nationalDigits}" else phone.nationalDigits
            return SmsPhoneLookupTokens(
                nationalDigits = phone.nationalDigits,
                internationalDigits = international,
                international00Digits = "00$international",
                localDigits = local
            )
        }
    }
}

/** Formatting-insensitive exact phone-token matching for SMS bodies. */
object SmsPhoneReferenceMatcher {
    private val formatting = Regex("[\\s\\p{Z}\\-‐‑‒–—―()+./,:،\\u200E\\u200F\\u202A-\\u202E\\[\\]]")

    fun containsReference(body: String, tokens: SmsPhoneLookupTokens): Boolean {
        if (body.isBlank()) return false
        val cleaned = formatting.replace(ArabicNormalizer.normalizeDigitsToAscii(body), "")
        return tokens.all().any { token ->
            Regex("(?<![0-9])${Regex.escape(token)}(?![0-9])").containsMatchIn(cleaned)
        }
    }
}
