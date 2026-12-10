package com.example.domain.normalization

/**
 * Prefix-based operator identification for Yemeni numbers.
 *
 * This identifies the originally allocated numbering range, not guaranteed
 * current serving network: number portability/reassignment can invalidate
 * prefix-only carrier guesses. A SIM/network identity (MCC/MNC) is required
 * to know the live serving operator.
 */
enum class YemenOperator(
    val arabicName: String,
    val englishName: String,
    val logoAssetKey: String
) {
    Y_TELECOM("واي", "Y", "operator_y"),
    SABAFON("سبأفون", "SabaFon", "operator_sabafon"),
    YOU("يو", "YOU", "operator_you"),
    YEMEN_MOBILE("يمن موبايل", "Yemen Mobile", "operator_yemen_mobile"),
    TELEYEMEN_4G("يمن 4G", "TeleYemen / Yemen 4G", "operator_yemen_4g"),
    PUBLIC_TELECOM_FIXED("الاتصالات اليمنية", "Public Telecommunication Corporation", "operator_ptc"),
    THURAYA("الثريا", "Thuraya", "operator_thuraya"),
    UNKNOWN("غير محدد", "Unknown", "operator_unknown")
}

enum class YemenLineType {
    MOBILE,
    FIXED_LANDLINE,
    FIXED_WIRELESS_4G,
    SATELLITE,
    UNKNOWN
}

enum class YemenPrefixEvidence {
    ITU_NNP_2026,
    ITU_E164_SHARED_CODE,
    OPERATOR_ANNOUNCEMENT,
    LOCAL_REPORT,
    UNKNOWN
}

data class YemenNumberIdentity(
    val operator: YemenOperator,
    val lineType: YemenLineType,
    /** True means prefix allocation only; it is not a live-network lookup. */
    val isPrefixBased: Boolean = true,
    val evidence: YemenPrefixEvidence = YemenPrefixEvidence.UNKNOWN
)

object YemenOperatorDetector {

    /**
     * Accepts local, national or international text, including Arabic-Indic digits.
     * Recognized examples: 077..., 77..., +96777..., 0096777..., 101......
     */
    fun detect(rawNumber: String): YemenNumberIdentity {
        var digits = ArabicNormalizer.normalizeDigitsToAscii(rawNumber).filter { it.isDigit() }
        if (digits.isBlank()) return unknown()

        when {
            digits.startsWith("00967") -> digits = digits.removePrefix("00967")
            digits.startsWith("0088216") -> digits = digits.removePrefix("00")
            digits.startsWith("00") -> digits = digits.removePrefix("00")
            digits.startsWith("967") && digits.length >= 10 -> digits = digits.removePrefix("967")
            digits.startsWith("0") && digits.length in 8..10 -> digits = digits.removePrefix("0")
        }

        // ITU assigns +882 16 to Thuraya. A documented partner format is
        // +882 16 followed by 8 subscriber digits (E.164 total: 13 digits).
        if (digits.length == 13 && digits.startsWith("88216")) {
            return YemenNumberIdentity(
                YemenOperator.THURAYA,
                YemenLineType.SATELLITE,
                evidence = YemenPrefixEvidence.ITU_E164_SHARED_CODE
            )
        }

        // Yemen-4G / TeleYemen fixed-wireless subscriber numbers are reported
        // as 9 digits beginning 101 (e.g. modem telephone line), not 10 as MNC.
        if (digits.length == 9 && digits.startsWith("101")) {
            return YemenNumberIdentity(
                YemenOperator.TELEYEMEN_4G,
                YemenLineType.FIXED_WIRELESS_4G,
                evidence = YemenPrefixEvidence.LOCAL_REPORT
            )
        }

        if (digits.length == 9) {
            val operator = when (digits.take(2)) {
                "70" -> YemenOperator.Y_TELECOM
                "71", "72" -> YemenOperator.SABAFON
                "73" -> YemenOperator.YOU
                "77", "78" -> YemenOperator.YEMEN_MOBILE
                else -> null
            }
            if (operator != null) {
                val evidence = if (digits.startsWith("78")) {
                    YemenPrefixEvidence.OPERATOR_ANNOUNCEMENT
                } else {
                    YemenPrefixEvidence.ITU_NNP_2026
                }
                return YemenNumberIdentity(operator, YemenLineType.MOBILE, evidence = evidence)
            }
        }

        // Conventional fixed N(S)N: 7 digits, or Sana'a extended range 175 + 5 digits.
        if ((digits.length == 7 && digits.firstOrNull()?.let { it in '1'..'7' } == true) ||
            (digits.length == 8 && digits.startsWith("175"))
        ) {
            return YemenNumberIdentity(
                YemenOperator.PUBLIC_TELECOM_FIXED,
                YemenLineType.FIXED_LANDLINE,
                evidence = YemenPrefixEvidence.ITU_NNP_2026
            )
        }

        return unknown()
    }

    /**
     * Identifies a carrier as soon as its distinguishing prefix has been typed.
     * Unlike detect(), this intentionally accepts incomplete subscriber numbers.
     * It is suitable for live search/dial input only; it never guesses from one digit.
     */
    fun detectPrefix(rawNumber: String): YemenNumberIdentity {
        var digits = ArabicNormalizer.normalizeDigitsToAscii(rawNumber).filter { it.isDigit() }
        if (digits.isBlank()) return unknown()

        when {
            digits.startsWith("00967") -> digits = digits.removePrefix("00967")
            digits.startsWith("967") && digits.length >= 4 -> digits = digits.removePrefix("967")
            digits.startsWith("0088216") -> digits = digits.removePrefix("00")
            digits.startsWith("00") -> digits = digits.removePrefix("00")
            digits.startsWith("0") && digits.length >= 3 -> digits = digits.removePrefix("0")
        }

        if (digits.startsWith("88216") && digits.length >= 5) {
            return YemenNumberIdentity(
                YemenOperator.THURAYA,
                YemenLineType.SATELLITE,
                evidence = YemenPrefixEvidence.ITU_E164_SHARED_CODE
            )
        }

        if (digits.startsWith("101") && digits.length >= 3) {
            return YemenNumberIdentity(
                YemenOperator.TELEYEMEN_4G,
                YemenLineType.FIXED_WIRELESS_4G,
                evidence = YemenPrefixEvidence.LOCAL_REPORT
            )
        }

        if (digits.length >= 2) {
            val operator = when (digits.take(2)) {
                "70" -> YemenOperator.Y_TELECOM
                "71", "72" -> YemenOperator.SABAFON
                "73" -> YemenOperator.YOU
                "77", "78" -> YemenOperator.YEMEN_MOBILE
                else -> null
            }
            if (operator != null) {
                val evidence = if (digits.startsWith("78")) {
                    YemenPrefixEvidence.OPERATOR_ANNOUNCEMENT
                } else {
                    YemenPrefixEvidence.ITU_NNP_2026
                }
                return YemenNumberIdentity(operator, YemenLineType.MOBILE, evidence = evidence)
            }
        }
        return unknown()
    }

    private fun unknown() = YemenNumberIdentity(YemenOperator.UNKNOWN, YemenLineType.UNKNOWN)
}
