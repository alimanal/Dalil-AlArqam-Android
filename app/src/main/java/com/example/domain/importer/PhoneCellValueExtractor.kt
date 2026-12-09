package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer

/**
 * Extracts only validated phone numbers from noisy spreadsheet cells.
 * It handles serials, explanatory text, split formatting, multiple numbers and repeats.
 */
object PhoneCellValueExtractor {
    private val digitRuns = Regex("[0-9٠-٩۰-۹]+")
    private val formattingOnly = Regex("[\\s().,/\\-]*")

    fun extractDistinctValid(value: String, defaultRegion: String = "YE"): List<String> {
        if (value.isBlank()) return emptyList()
        val ascii = ArabicNormalizer.normalizeDigitsToAscii(value)
        val runs = digitRuns.findAll(ascii).toList()
        if (runs.isEmpty()) return emptyList()
        data class Candidate(
            val start: Int,
            val endExclusive: Int,
            val normalizedPhone: String,
            val raw: String
        )
        val candidates = ArrayList<Candidate>()

        fun add(raw: String, start: Int, endExclusive: Int) {
            val candidate = raw.trim().trim(',', ';', '|', ':')
            if (candidate.isBlank()) return
            val parsed = PhoneNormalizer.normalize(candidate, defaultRegion)
            if (parsed.isValid && parsed.normalizedPhone.isNotBlank()) {
                candidates += Candidate(start, endExclusive, parsed.normalizedPhone, candidate)
            }
        }

        fun valid(raw: String): Boolean {
            val parsed = PhoneNormalizer.normalize(raw, defaultRegion)
            return parsed.isValid && parsed.normalizedPhone.isNotBlank()
        }

        fun addSplitLongRun(digits: String, sourceStart: Int) {
            val parts = splitLongRun(digits, ::valid)
            var cursor = 0
            for (part in parts) {
                val index = digits.indexOf(part, cursor)
                if (index < 0) continue
                add(part, sourceStart + index, sourceStart + index + part.length)
                cursor = index + part.length
            }
        }
        // Prefer complete standalone number sequences: "11 712345678" yields only 712345678.
        for (run in runs) {
            val start = if (run.range.first > 0 && ascii[run.range.first - 1] == '+') run.range.first - 1
                else run.range.first
            add(value.substring(start, run.range.last + 1), start, run.range.last + 1)
            val digits = run.value
            if (digits.length > 16 && !valid(digits)) {
                addSplitLongRun(digits, run.range.first)
            } else if (digits.length in 10..18 && !valid(digits)) {
                // Strip a short serial prefix only when the remaining complete value validates.
                for (prefix in 1..3) {
                    if (digits.length - prefix >= 6 && valid(digits.substring(prefix))) {
                        add(
                            value.substring(run.range.first + prefix, run.range.last + 1),
                            run.range.first + prefix,
                            run.range.last + 1
                        )
                        break
                    }
                }
            }
        }

        // Also assemble phone numbers whose digits are separated only by display formatting.
        for (start in runs.indices) {
            var end = start
            while (end < runs.lastIndex && end - start < 5) {
                val separator = ascii.substring(runs[end].range.last + 1, runs[end + 1].range.first)
                if (!formattingOnly.matches(separator)) break
                end++
                val joinedDigits = ascii.substring(runs[start].range.first, runs[end].range.last + 1)
                    .filter(Char::isDigit)
                val containsCompleteNumberToken = (start..end).any { token ->
                    val part = runs[token].value
                    part.length >= 6 && valid(part)
                }
                if (!containsCompleteNumberToken) {
                    val begin = if (runs[start].range.first > 0 && ascii[runs[start].range.first - 1] == '+')
                        runs[start].range.first - 1 else runs[start].range.first
                    add(
                        value.substring(begin, runs[end].range.last + 1),
                        begin,
                        runs[end].range.last + 1
                    )
                    if (joinedDigits.length > 16) {
                        addSplitLongRun(joinedDigits, runs[start].range.first)
                    }
                }
            }
        }
        // A single contiguous 18-digit value may be two repeated 9-digit numbers.
        for (run in runs) {
            if (run.value.length > 16) addSplitLongRun(run.value, run.range.first)
        }
        // A short valid-looking fragment must not be emitted when it is fully
        // contained inside a longer validated phone candidate from the same cell.
        // This prevents e.g. the tail "123 4567" of "+966 50 123 4567" becoming
        // a second, unrelated local number.
        val completeCandidates = candidates.filterNot { fragment ->
            candidates.any { enclosing ->
                enclosing !== fragment &&
                    enclosing.endExclusive - enclosing.start > fragment.endExclusive - fragment.start &&
                    enclosing.start <= fragment.start &&
                    enclosing.endExclusive >= fragment.endExclusive
            }
        }
        return completeCandidates
            .sortedWith(compareBy<Candidate> { it.start }.thenByDescending { it.endExclusive })
            .distinctBy { it.normalizedPhone }
            .map { it.raw }
    }

    private fun splitLongRun(value: String, isValid: (String) -> Boolean): List<String> {
        if (value.length !in 12..32) return emptyList()
        if (value.length % 2 == 0) {
            val half = value.length / 2
            if (half in 6..16) {
                val left = value.substring(0, half)
                val right = value.substring(half)
                if (left == right && isValid(left)) return listOf(left, right)
            }
        }
        val memo = HashMap<Int, List<String>?>()
        fun solve(offset: Int): List<String>? {
            if (offset == value.length) return emptyList()
            if (memo.containsKey(offset)) return memo[offset]
            for (length in minOf(16, value.length - offset) downTo 6) {
                val part = value.substring(offset, offset + length)
                if (!isValid(part)) continue
                val tail = solve(offset + length)
                if (tail != null) {
                    val result = listOf(part) + tail
                    memo[offset] = result
                    return result
                }
            }
            memo[offset] = null
            return null
        }
        return solve(0).orEmpty()
    }
}
