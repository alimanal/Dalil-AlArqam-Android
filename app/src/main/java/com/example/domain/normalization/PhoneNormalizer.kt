package com.example.domain.normalization

import androidx.collection.LruCache

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.Phonenumber
import java.util.Locale

enum class PhoneValidationStatus(val arabicLabel: String) {
    VALID("صالح"),
    MISSING("بدون رقم"),
    TOO_SHORT("قصير جداً"),
    TOO_LONG("طويل جداً"),
    AMBIGUOUS_FORMAT("صيغة غامضة"),
    INVALID_NUMBER("رقم غير صالح")
}

data class NormalizedPhoneResult(
    val rawPhone: String,
    val normalizedPhone: String,
    val nationalDigits: String,
    val countryCode: String,
    val isYemeni: Boolean,
    val isInternational: Boolean,
    val isValid: Boolean,
    val hasPhone: Boolean,
    val validationStatus: PhoneValidationStatus,
    /** Arabic display name for the resolved numbering region, e.g. المملكة العربية السعودية. */
    val countryName: String = ""
)

object PhoneNormalizer {

    private val phoneUtil: PhoneNumberUtil by lazy { PhoneNumberUtil.getInstance() }
    private val YEMEN_MOBILE_PREFIXES = setOf("70", "71", "72", "73", "77", "78")
    private val YEMEN_LANDLINE_PREFIXES = setOf("01", "02", "03", "04", "05", "06", "07")
    private val STRIP_FORMATTING_REGEX = Regex("[\\s\\p{Z}\\-‐‑‒–—―()./\\u200E\\u200F\\u202A-\\u202E]")
    private val normalizedPhoneCache = LruCache<String, NormalizedPhoneResult>(4_096)

    fun normalize(rawInput: String, defaultRegion: String = "YE"): NormalizedPhoneResult {
        val cacheKey = defaultRegion.uppercase(Locale.ROOT) + '\u0000' + rawInput
        synchronized(normalizedPhoneCache) {
            normalizedPhoneCache.get(cacheKey)?.let { return it }
        }
        val result = normalizeUncached(rawInput, defaultRegion)
        synchronized(normalizedPhoneCache) {
            normalizedPhoneCache.put(cacheKey, result)
        }
        return result
    }

    private fun normalizeUncached(rawInput: String, defaultRegion: String): NormalizedPhoneResult {
        val original = rawInput.trim()
        if (original.isEmpty()) {
            return NormalizedPhoneResult(
                rawPhone = "",
                normalizedPhone = "",
                nationalDigits = "",
                countryCode = "",
                isYemeni = false,
                isInternational = false,
                isValid = false,
                hasPhone = false,
                validationStatus = PhoneValidationStatus.MISSING
            )
        }

        val ascii = ArabicNormalizer.normalizeDigitsToAscii(original)
        // Keep the source representation for auditability; parse a separate formatting-free copy.
        val raw = original
        val cleaned = STRIP_FORMATTING_REGEX.replace(ascii, "")
        if (cleaned.isBlank() || cleaned == "+") {
            return NormalizedPhoneResult(
                rawPhone = "",
                normalizedPhone = "",
                nationalDigits = "",
                countryCode = "",
                isYemeni = false,
                isInternational = false,
                isValid = false,
                hasPhone = false,
                validationStatus = PhoneValidationStatus.MISSING
            )
        }
        // Reject strings with unexpected letters (except leading + or standard extension markers if not pure phone)
        val hasLetters = cleaned.any { it.isLetter() }
        if (hasLetters) {
            return invalidResult(raw, PhoneValidationStatus.INVALID_NUMBER)
        }

        val digitsOnly = cleaned.filter { it.isDigit() }
        if (digitsOnly.length < 6) {
            return invalidResult(raw, PhoneValidationStatus.TOO_SHORT)
        }
        if (digitsOnly.length > 16) {
            return invalidResult(raw, PhoneValidationStatus.TOO_LONG)
        }
        // Reject repetitive dummy numbers like 0000000
        if (digitsOnly.toSet().size == 1 && digitsOnly.length >= 6) {
            return invalidResult(raw, PhoneValidationStatus.INVALID_NUMBER)
        }

        // Most imported Yemeni records use these local or +967 patterns. Validate them
        // with the existing strict rules before invoking libphonenumber's general parser.
        // This keeps phone formatting and validation identical while avoiding a heavy parse
        // for the common case in large Yemeni address books.
        evaluateYemeniFallback(raw, digitsOnly, defaultRegion)?.let { return it }

        val candidateForParse = prepareCandidate(cleaned, digitsOnly, defaultRegion)

        return try {
            val parsed: Phonenumber.PhoneNumber = phoneUtil.parse(candidateForParse, defaultRegion)
            val region = phoneUtil.getRegionCodeForNumber(parsed).orEmpty()
            val isValidLib = phoneUtil.isValidNumber(parsed)

            if (isValidLib && region.isNotBlank()) {
                val e164 = phoneUtil.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164)
                val national = phoneUtil.getNationalSignificantNumber(parsed)
                val isYe = region.equals("YE", ignoreCase = true)
                NormalizedPhoneResult(
                    rawPhone = raw,
                    normalizedPhone = e164,
                    nationalDigits = national,
                    countryCode = region,
                    isYemeni = isYe,
                    isInternational = !isYe,
                    isValid = true,
                    hasPhone = true,
                    validationStatus = PhoneValidationStatus.VALID,
                    countryName = countryDisplayName(region)
                )
            } else {
                // Check strict Yemeni fallback only when number matches exact official Yemeni structure
                evaluateYemeniFallback(raw, digitsOnly, defaultRegion)
                    ?: evaluatePossibleInternationalFallback(raw, parsed)
            }
        } catch (_: NumberParseException) {
            evaluateYemeniFallback(raw, digitsOnly, defaultRegion)
                ?: invalidResult(raw, PhoneValidationStatus.INVALID_NUMBER)
        }
    }

    private fun prepareCandidate(
        cleaned: String,
        digitsOnly: String,
        defaultRegion: String
    ): String {
        if (cleaned.startsWith("+")) return cleaned
        if (cleaned.startsWith("00") && digitsOnly.length >= 9) {
            return "+" + digitsOnly.substring(2)
        }

        // Explicit country calling codes without '+' are common in Excel/SMS exports.
        // Keep the established Yemen and Gulf fast paths, then validate any other
        // E.164-looking candidate against libphonenumber instead of assuming Yemen.
        when {
            digitsOnly.startsWith("967") && digitsOnly.length in 11..12 -> return "+$digitsOnly"
            digitsOnly.startsWith("966") && digitsOnly.length == 12 -> return "+$digitsOnly"
            digitsOnly.startsWith("971") && digitsOnly.length == 12 -> return "+$digitsOnly"
            digitsOnly.startsWith("968") && digitsOnly.length == 11 -> return "+$digitsOnly"
            digitsOnly.startsWith("974") && digitsOnly.length == 11 -> return "+$digitsOnly"
            digitsOnly.startsWith("965") && digitsOnly.length == 11 -> return "+$digitsOnly"
            digitsOnly.startsWith("973") && digitsOnly.length == 11 -> return "+$digitsOnly"
            digitsOnly.startsWith("20") && digitsOnly.length == 12 -> return "+$digitsOnly"
        }

        if (defaultRegion.equals("YE", ignoreCase = true) &&
            digitsOnly.length == 10 && digitsOnly.startsWith("07")
        ) {
            return digitsOnly.substring(1)
        }

        // Some exports omit the '+' but retain the international calling code.
        // Accept this interpretation only when the complete number is valid in
        // libphonenumber. National numbers without a country prefix remain ambiguous.
        if (!digitsOnly.startsWith("0") && digitsOnly.length in 9..15) {
            val internationalCandidate = "+$digitsOnly"
            val validInternational = runCatching {
                phoneUtil.isValidNumber(phoneUtil.parse(internationalCandidate, defaultRegion))
            }.getOrDefault(false)
            if (validInternational) return internationalCandidate
        }
        return cleaned
    }

    private fun evaluateYemeniFallback(
        raw: String,
        digitsOnly: String,
        defaultRegion: String
    ): NormalizedPhoneResult? {
        val candidateDigits = if (digitsOnly.startsWith("00")) digitsOnly.substring(2) else digitsOnly
        if (!defaultRegion.equals("YE", ignoreCase = true) && !candidateDigits.startsWith("967")) {
            return null
        }

        // First resolve the national significant number (NSN), removing only a
        // recognized Yemen international or domestic access prefix.
        val nsn = when {
            candidateDigits.startsWith("967") && candidateDigits.length in 10..12 ->
                candidateDigits.substring(3)
            candidateDigits.startsWith("0") && candidateDigits.length in 8..10 ->
                candidateDigits.substring(1)
            candidateDigits.length in 7..9 -> candidateDigits
            else -> return null
        }

        // ITU 2026 mobile ranges plus Yemen Mobile's separately announced 78 allocation (Dec 2022).
        val isYemeniMobile = nsn.length == 9 &&
            YEMEN_MOBILE_PREFIXES.contains(nsn.substring(0, 2))
        if (isYemeniMobile) {
            return NormalizedPhoneResult(
                rawPhone = raw,
                normalizedPhone = "+967$nsn",
                nationalDigits = nsn,
                countryCode = "YE",
                countryName = "اليمن",
                isYemeni = true,
                isInternational = false,
                isValid = true,
                hasPhone = true,
                validationStatus = PhoneValidationStatus.VALID
            )
        }

        // TeleYemen Yemen-4G fixed-wireless modem numbers are reported in the
        // northern market as 9-digit NSNs beginning 101. They are not ordinary
        // mobile SIM numbers and must not be confused with MCC/MNC 421-10.
        val isYemen4gFixedWireless = nsn.length == 9 && nsn.startsWith("101")
        if (isYemen4gFixedWireless) {
            return NormalizedPhoneResult(
                rawPhone = raw,
                normalizedPhone = "+967$nsn",
                nationalDigits = nsn,
                countryCode = "YE",
                countryName = "اليمن",
                isYemeni = true,
                isInternational = false,
                isValid = true,
                hasPhone = true,
                validationStatus = PhoneValidationStatus.VALID
            )
        }

        // Conventional fixed services: NSN is normally 7 digits; Sana'a includes
        // an 8-digit range beginning 175. Do not apply mobile rules to fixed lines.
        val isYemeniFixed = when {
            nsn.length == 7 -> nsn.firstOrNull()?.let { it in '1'..'7' } == true
            nsn.length == 8 -> nsn.startsWith("175")
            else -> false
        }
        if (!isYemeniFixed) return null

        return NormalizedPhoneResult(
            rawPhone = raw,
            normalizedPhone = "+967$nsn",
            nationalDigits = nsn,
            countryCode = "YE",
            countryName = "اليمن",
            isYemeni = true,
            isInternational = false,
            isValid = true,
            hasPhone = true,
            validationStatus = PhoneValidationStatus.VALID
        )
    }

    private fun evaluatePossibleInternationalFallback(
        raw: String,
        parsed: Phonenumber.PhoneNumber
    ): NormalizedPhoneResult {
        val reason = phoneUtil.isPossibleNumberWithReason(parsed)
        return when (reason) {
            PhoneNumberUtil.ValidationResult.TOO_SHORT ->
                invalidResult(raw, PhoneValidationStatus.TOO_SHORT)
            PhoneNumberUtil.ValidationResult.TOO_LONG ->
                invalidResult(raw, PhoneValidationStatus.TOO_LONG)
            else ->
                invalidResult(raw, PhoneValidationStatus.AMBIGUOUS_FORMAT)
        }
    }

    private fun invalidResult(
        raw: String,
        status: PhoneValidationStatus
    ): NormalizedPhoneResult {
        val digits = ArabicNormalizer.normalizeDigitsToAscii(raw).filter { it.isDigit() }
        return NormalizedPhoneResult(
            rawPhone = raw,
            normalizedPhone = "",
            nationalDigits = digits,
            countryCode = "",
            isYemeni = false,
            isInternational = false,
            isValid = false,
            hasPhone = true,
            validationStatus = status
        )
    }

    /** Resolve the Arabic country/region name without changing the stored raw phone value. */
    fun countryName(rawInput: String, defaultRegion: String = "YE"): String? {
        val normalized = normalize(rawInput, defaultRegion)
        return normalized.countryName.takeIf { normalized.isValid && it.isNotBlank() }
    }

    private fun countryDisplayName(regionCode: String): String {
        if (regionCode == "001") return "رقم دولي غير جغرافي"
        return Locale.forLanguageTag("und-$regionCode").getDisplayCountry(Locale.forLanguageTag("ar"))
            .takeIf { it.isNotBlank() }
            ?: regionCode
    }

    /** Returns a readable phone string for result cards without altering the stored source value. */
    fun cleanForDisplay(rawInput: String): String {
        val ascii = ArabicNormalizer.normalizeDigitsToAscii(rawInput.trim())
        return STRIP_FORMATTING_REGEX.replace(ascii, "")
    }

    /**
     * Exact-match keys for external databases that commonly store the same Yemeni
     * number in local, national, or international notation. The source DB is never
     * rewritten; callers probe these alternatives through its existing index/sidecar.
     */
    fun externalLookupKeys(rawInput: String, normalized: NormalizedPhoneResult): List<String> {
        val keys = linkedSetOf<String>()
        fun add(value: String) {
            if (value.isNotBlank()) keys += value
        }

        val asciiRaw = ArabicNormalizer.normalizeDigitsToAscii(rawInput.trim())
        val rawDigits = asciiRaw.filter { it.isDigit() }
        add(rawDigits)
        add(STRIP_FORMATTING_REGEX.replace(asciiRaw, ""))

        val national = normalized.nationalDigits
        val countryCode = when (normalized.countryCode.uppercase()) {
            "YE" -> "967"
            else -> normalized.normalizedPhone.removePrefix("+")
                .takeIf { it != normalized.nationalDigits }
                ?.removeSuffix(national)
                .orEmpty()
        }
        add(national)
        add(normalized.normalizedPhone)
        if (countryCode.isNotBlank() && national.isNotBlank()) {
            val internationalDigits = countryCode + national
            add(internationalDigits)
            add("00$internationalDigits")
            if (normalized.countryCode.equals("YE", true)) add("0$national")
        }

        // Some legacy SQLite directories store Arabic-Indic or Eastern Arabic digits.
        val asciiKeys = keys.toList()
        asciiKeys.forEach { value ->
            add(value.map { ch ->
                if (ch in '0'..'9') ('\u0660'.code + (ch.code - '0'.code)).toChar() else ch
            }.joinToString(""))
            add(value.map { ch ->
                if (ch in '0'..'9') ('\u06F0'.code + (ch.code - '0'.code)).toChar() else ch
            }.joinToString(""))
        }
        return keys.toList()
    }

    fun extractDigitsQuery(query: String): String {
        return ArabicNormalizer.normalizeDigitsToAscii(query).filter { it.isDigit() }
    }

    fun looksLikePhoneQuery(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false
        val ascii = ArabicNormalizer.normalizeDigitsToAscii(trimmed)
        val digitsCount = ascii.count { it.isDigit() }
        val lettersCount = ascii.count { it.isLetter() }
        return digitsCount >= 2 && lettersCount == 0
    }
}
