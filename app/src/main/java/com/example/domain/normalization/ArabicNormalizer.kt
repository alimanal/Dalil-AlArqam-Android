package com.example.domain.normalization

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

object ArabicNormalizer {

    private val DIACRITICS_REGEX = Regex("[\u064B-\u065F\u0670\u06D6-\u06ED]")
    private val TATWEEL_REGEX = Regex("\u0640")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val NON_ALPHANUM_ARABIC_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
    private const val ORDER_CONFLICT_PENALTY = 0.35

    fun normalizeDigitsToAscii(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun normalize(input: String): String {
        if (input.isBlank()) return ""
        var text = normalizeDigitsToAscii(input.trim())
        text = DIACRITICS_REGEX.replace(text, "")
        text = TATWEEL_REGEX.replace(text, "")

        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                'ى' -> sb.append('ي')
                'ة' -> sb.append('ه')
                else -> sb.append(ch.lowercaseChar())
            }
        }
        val cleaned = NON_ALPHANUM_ARABIC_REGEX.replace(sb.toString(), " ")
        return MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
    }

    fun condense(normalized: String): String {
        if (normalized.isEmpty()) return ""
        return normalized.replace(" ", "")
    }

    fun normalizeAndCondense(input: String): Pair<String, String> {
        val norm = normalize(input)
        return norm to condense(norm)
    }

    fun buildFtsQuery(normalizedQuery: String): String {
        val tokens = normalizedQuery
            .split(' ')
            .map { it.trim().replace("\"", "").replace("*", "") }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { "$it*" }
    }

    /** Normalizes both names and computes an order-aware phrase match score. */
    fun computeNameMatchScore(query: String, candidate: String): Double {
        val (queryNorm, queryCondensed) = normalizeAndCondense(query)
        val (targetNorm, targetCondensed) = normalizeAndCondense(candidate)
        return computeSimilarity(queryNorm, queryCondensed, targetNorm, targetCondensed)
    }

    fun computeSimilarity(
        queryNorm: String,
        queryCondensed: String,
        targetNorm: String,
        targetCondensed: String
    ): Double {
        if (queryNorm.isEmpty() || targetNorm.isEmpty()) return 0.0
        if (targetNorm == queryNorm) return 1.0
        if (targetCondensed == queryCondensed && queryCondensed.isNotEmpty()) return 0.98
        if (targetNorm.startsWith(queryNorm)) return 0.92
        if (targetCondensed.startsWith(queryCondensed)) return 0.90
        if (targetNorm.contains(queryNorm)) return 0.85
        if (targetCondensed.contains(queryCondensed)) return 0.82

        val qTokens = queryNorm.split(' ').filter { it.isNotEmpty() }
        val tTokens = targetNorm.split(' ').filter { it.isNotEmpty() }
        var matchedTokens = 0.0
        for (qt in qTokens) {
            val bestTokenMatch = tTokens.maxOfOrNull { tt ->
                when {
                    tt == qt -> 1.0
                    tt.startsWith(qt) -> 0.85
                    qt.length >= 3 && tt.contains(qt) -> 0.70
                    else -> levenshteinSimilarity(qt, tt)
                }
            } ?: 0.0
            if (bestTokenMatch >= 0.65) {
                matchedTokens += bestTokenMatch
            }
        }
        // Token-set similarity alone treats reordered names as good candidates.
        // Penalize candidates where most query words exist but cannot be matched in order.
        val orderedCount = orderedTokenMatchCount(qTokens, tTokens)
        val orderedCoverage = if (qTokens.isEmpty()) 0.0
            else orderedCount.toDouble() / qTokens.size.toDouble()
        val matchedCoverage = if (qTokens.isEmpty()) 0.0
            else matchedTokens / qTokens.size.toDouble()
        val orderConflict = qTokens.size >= 2 &&
            matchedCoverage >= 0.75 &&
            orderedCoverage + 0.05 < matchedCoverage
        val orderPenalty = if (orderConflict) ORDER_CONFLICT_PENALTY else 1.0

        val tokenScore = if (qTokens.isNotEmpty()) {
            (matchedTokens / qTokens.size) * 0.78 * orderedCoverage * orderPenalty
        } else 0.0
        val wholeLevenshtein = max(
            levenshteinSimilarity(queryNorm, targetNorm),
            levenshteinSimilarity(queryCondensed, targetCondensed)
        ) * 0.75 * orderPenalty

        return max(tokenScore, wholeLevenshtein)
    }

    /** Longest common subsequence count used to compare word order. */
    private fun orderedTokenMatchCount(queryTokens: List<String>, targetTokens: List<String>): Int {
        if (queryTokens.isEmpty()) return 0
        val dp = Array(queryTokens.size + 1) { IntArray(targetTokens.size + 1) }
        for (i in 1..queryTokens.size) {
            for (j in 1..targetTokens.size) {
                val q = queryTokens[i - 1]
                val t = targetTokens[j - 1]
                val matches = q == t || (q.length >= 3 && t.startsWith(q))
                dp[i][j] = if (matches) dp[i - 1][j - 1] + 1
                else max(dp[i - 1][j], dp[i][j - 1])
            }
        }
        return dp[queryTokens.size][targetTokens.size]
    }

    /**
     * Character trigrams with boundary markers for bounded fuzzy-token candidate generation.
     * Tokens shorter than three characters deliberately produce no fuzzy keys.
     */
    fun characterTrigrams(token: String): Set<String> {
        if (token.length < 3) return emptySet()
        val padded = "^$token$"
        return (0..padded.length - 3).mapTo(linkedSetOf()) { index ->
            padded.substring(index, index + 3)
        }
    }

    /** Jaccard overlap used to rank a small trigram-derived token candidate set. */
    fun trigramSimilarity(a: String, b: String): Double {
        val left = characterTrigrams(a)
        val right = characterTrigrams(b)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        val intersection = left.count { it in right }
        val union = left.size + right.size - intersection
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    fun levenshteinSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val lenA = a.length
        val lenB = b.length
        if (lenA == 0 || lenB == 0) return 0.0
        val maxLen = max(lenA, lenB)
        val dist = levenshteinDistance(a, b)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..n) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }

    fun formatCountryNameArabic(regionCode: String): String {
        if (regionCode.isBlank()) return "غير محدد"
        return when (regionCode.uppercase(Locale.US)) {
            "YE" -> "اليمن"
            "SA" -> "السعودية"
            "AE" -> "الإمارات"
            "EG" -> "مصر"
            "OM" -> "عُمان"
            "KW" -> "الكويت"
            "QA" -> "قطر"
            "BH" -> "البحرين"
            "JO" -> "الأردن"
            "IQ" -> "العراق"
            "SY" -> "سوريا"
            "LB" -> "لبنان"
            "SD" -> "السودان"
            "US" -> "الولايات المتحدة"
            "GB" -> "المملكة المتحدة"
            else -> Locale.forLanguageTag("und-$regionCode").getDisplayCountry(Locale.forLanguageTag("ar")).ifBlank { regionCode }
        }
    }
}
