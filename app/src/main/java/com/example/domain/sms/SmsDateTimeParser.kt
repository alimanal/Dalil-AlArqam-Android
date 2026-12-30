package com.example.domain.sms

import com.example.domain.normalization.ArabicNormalizer
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Parses exported SMS dates/times, including Cellebrite split cells and Excel serial values.
 * A missing or malformed time is deliberately treated as midnight on a valid date.
 */
object SmsDateTimeParser {
    private const val MILLIS_PER_DAY = 86_400_000.0
    private val DATE_OFFSET_SUFFIX_REGEX = Regex("""\s*\(UTC[+-]\d{1,2}(?::?\d{2})?\)\s*$""", RegexOption.IGNORE_CASE)
    private val WEEKDAY_PREFIX_REGEX = Regex("""^\s*[\p{L}]+\s+""")
    private val AT_SEPARATOR_REGEX = Regex("""\s+at\s+""", RegexOption.IGNORE_CASE)
    private val UTC_OFFSET_REGEX = Regex("""\(UTC([+-])(\d{1,2})(?::?(\d{2}))?\)""", RegexOption.IGNORE_CASE)

    private val DATE_ONLY_PATTERNS = listOf(
        "yyyy-MM-dd", "yyyy/MM/dd", "dd/MM/yyyy", "d/M/yyyy", "dd-MM-yyyy", "MM/dd/yyyy"
    )
    private val DATE_TIME_PATTERNS = listOf(
        "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm",
        "dd/MM/yyyy HH:mm:ss", "dd/MM/yyyy HH:mm", "d/M/yyyy H:mm",
        "dd-MM-yyyy HH:mm:ss", "dd-MM-yyyy HH:mm", "MM/dd/yyyy HH:mm:ss", "MM/dd/yyyy HH:mm",
        "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "dd/MM/yyyy h:mm:ss a", "d/M/yyyy h:mm:ss a", "MM/dd/yyyy h:mm:ss a",
        "yyyy-MM-dd h:mm:ss a", "dd/MM/yyyy h:mm a", "MM/dd/yyyy h:mm a", "yyyy-MM-dd h:mm a"
    )
    private val TIME_PATTERNS = listOf("H:mm:ss", "H:mm", "h:mm:ss a", "hh:mm:ss a", "h:mm a", "hh:mm a")
    private val FORMATTERS = ThreadLocal.withInitial {
        (DATE_ONLY_PATTERNS + DATE_TIME_PATTERNS + TIME_PATTERNS).distinct().associateWith { pattern ->
            SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
        }
    }
    private data class CacheKey(val date: String, val time: String, val zoneId: String, val rawOffset: Int)
    private val cache = ThreadLocal.withInitial { LinkedHashMap<CacheKey, Long>(128, 0.75f, true) }

    fun parseTimestamp(
        dateValue: String,
        timeValue: String = "",
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val zone = explicitUtcOffsetTimeZone(dateValue)
            ?: explicitUtcOffsetTimeZone(timeValue)
            ?: timeZone
        val key = if (dateValue.length <= 128 && timeValue.length <= 64) {
            CacheKey(dateValue, timeValue, zone.id, zone.rawOffset)
        } else null
        val localCache = cache.get()
        if (key != null) localCache[key]?.let { return it }
        val parsed = parseUncached(dateValue, timeValue, zone)
        if (key != null && parsed != null) {
            localCache[key] = parsed
            if (localCache.size > 128) {
                val iterator = localCache.entries.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
        return parsed
    }

    private fun parseUncached(dateValue: String, timeValue: String, zone: TimeZone): Long? {
        var date = ArabicNormalizer.normalizeDigitsToAscii(dateValue.trim())
            .replace(DATE_OFFSET_SUFFIX_REGEX, "")
            .replace(WEEKDAY_PREFIX_REGEX, "")
            .replace(AT_SEPARATOR_REGEX, " ")
            .trim()
        if (date.isBlank()) return null
        date = normalizeArabicTime(date)
        val time = normalizeArabicTime(
            ArabicNormalizer.normalizeDigitsToAscii(timeValue.trim().replace(DATE_OFFSET_SUFFIX_REGEX, ""))
        )

        val serial = date.takeIf { it.isExcelSerialText() }?.toDoubleOrNull()
        if (serial != null && serial in 0.0..2_958_465.0) {
            val wholeDays = floor(serial)
            val excelUtcMillis = ((wholeDays - 25_569.0) * MILLIS_PER_DAY).toLong()
            val localMidnight = excelUtcMillis - zone.getOffset(excelUtcMillis)
            val embeddedFraction = ((serial - wholeDays) * MILLIS_PER_DAY).roundToLong()
            if (embeddedFraction > 0L) return localMidnight + embeddedFraction
            return localMidnight + (parseTimeValue(time) ?: 0L)
        }

        // A date column can unexpectedly contain a complete date-time string.
        parseFormatted(date, DATE_TIME_PATTERNS, zone)?.let { return it }
        val dateAtMidnight = parseFormatted(date, DATE_ONLY_PATTERNS, zone) ?: return null
        return dateAtMidnight + (parseTimeValue(time) ?: 0L)
    }

    private fun String.isExcelSerialText(): Boolean =
        isNotEmpty() && count { it == '.' } <= 1 && all { it in '0'..'9' || it == '.' }

    private fun parseTimeValue(value: String): Long? {
        if (value.isBlank()) return null
        val fraction = value.toDoubleOrNull()
        if (fraction != null && fraction in 0.0..1.0) {
            return (fraction * MILLIS_PER_DAY).roundToLong().coerceAtMost(MILLIS_PER_DAY.toLong() - 1L)
        }
        val parsed = parseFormatted(value, TIME_PATTERNS, TimeZone.getTimeZone("UTC")) ?: return null
        val calendar = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            timeInMillis = parsed
        }
        return ((calendar.get(java.util.Calendar.HOUR_OF_DAY) * 3600L +
            calendar.get(java.util.Calendar.MINUTE) * 60L +
            calendar.get(java.util.Calendar.SECOND)) * 1_000L)
    }

    private fun parseFormatted(value: String, patterns: List<String>, zone: TimeZone): Long? {
        for (pattern in patterns) {
            val formatter = FORMATTERS.get().getValue(pattern)
            formatter.timeZone = zone
            val position = ParsePosition(0)
            val parsed = formatter.parse(value, position)
            if (parsed != null && position.index == value.length) return parsed.time
        }
        return null
    }

    private fun normalizeArabicTime(value: String): String =
        value.replace("صباحًا", "AM").replace("صباحا", "AM")
            .replace("مساءً", "PM").replace("مساء", "PM")
            .replace("ص", "AM").replace("م", "PM").trim()

    private fun explicitUtcOffsetTimeZone(value: String): TimeZone? {
        val match = UTC_OFFSET_REGEX.find(value) ?: return null
        val hours = match.groupValues[2].toIntOrNull() ?: return null
        val minutes = match.groupValues[3].takeIf(String::isNotBlank)?.toIntOrNull() ?: 0
        if (hours > 14 || minutes > 59) return null
        val id = "GMT" + match.groupValues[1] + hours.toString().padStart(2, '0') +
            ":" + minutes.toString().padStart(2, '0')
        return TimeZone.getTimeZone(id)
    }
}
