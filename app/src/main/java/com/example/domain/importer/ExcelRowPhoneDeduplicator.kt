package com.example.domain.importer

import com.example.domain.normalization.PhoneNormalizer

/** Deduplicates valid phone identities from any country while preserving the first raw spelling. */
internal object ExcelRowPhoneDeduplicator {
    fun keepDistinctValidYemeniNumbers(rawPhones: List<String>, defaultRegion: String = "YE"): List<String> {
        val seen = HashSet<String>()
        return rawPhones.filter { raw ->
            if (raw.isBlank()) false else {
                val parsed = PhoneNormalizer.normalize(raw, defaultRegion)
                parsed.isValid && parsed.normalizedPhone.isNotBlank() && seen.add(parsed.normalizedPhone)
            }
        }
    }
}