package com.example.domain.importer

import com.example.domain.normalization.PhoneNormalizer

/**
 * Removes only duplicate valid Yemeni phone identities within one spreadsheet row.
 * The first source-cell representation is retained verbatim for storage/audit.
 * Invalid and non-Yemeni values are deliberately not collapsed here.
 */
internal object ExcelRowPhoneDeduplicator {
    fun keepDistinctValidYemeniNumbers(
        rawPhones: List<String>,
        defaultRegion: String = "YE"
    ): List<String> {
        val seen = HashSet<String>()
        return rawPhones.filter { rawPhone ->
            if (rawPhone.isBlank()) {
                false
            } else {
                val normalized = PhoneNormalizer.normalize(rawPhone, defaultRegion)
                !normalized.isYemeni || !normalized.isValid ||
                    seen.add(normalized.normalizedPhone)
            }
        }
    }
}
