package com.example.domain.sms

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer

/**
 * Reads optional owner identity hints from an SMS export filename.
 * The filename is never treated as authoritative: callers must let the user confirm/edit
 * the suggestion, and a missing phone number must remain missing.
 */
data class SmsArchiveOwnerSuggestion(
    val ownerName: String?,
    val ownerPhone: String?
)

object SmsArchiveFilenameParser {
    private val mobileCandidate = Regex(
        """(?<![\p{L}\p{N}])(?:\+?967|00967)?[\s().-]*[0٠۰]?[7٧۷](?:[\s().-]*[0-9٠-٩۰-۹]){8}(?![\p{L}\p{N}])"""
    )

    fun parse(fileName: String): SmsArchiveOwnerSuggestion {
        val stem = fileName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""\.(xlsx|xlsm|xls)$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (stem.isBlank() || stem.startsWith("SMS_", ignoreCase = true)) {
            return SmsArchiveOwnerSuggestion(null, null)
        }

        val match = mobileCandidate.find(stem)
        val phone = match?.value?.let { raw ->
            val ascii = ArabicNormalizer.normalizeDigitsToAscii(raw)
            val compactDigits = ascii.filter(Char::isDigit)
            val localForParser = if (compactDigits.length == 9 && compactDigits.startsWith("7")) "0$ascii" else ascii
            val normalized = PhoneNormalizer.normalize(localForParser, "YE")
            normalized.normalizedPhone.takeIf { normalized.isValid && normalized.isYemeni && SmsImportFilter.isYemeniMobileNumber(raw) }
        }
        val name = (if (match != null) stem.removeRange(match.range) else stem)
            .replace(Regex("""[ _-]+"""), " ")
            .trim()
            .takeIf { it.isNotBlank() && !it.matches(Regex("""[0-9٠-٩۰-۹\s._-]+""")) }

        return SmsArchiveOwnerSuggestion(name, phone)
    }
}
