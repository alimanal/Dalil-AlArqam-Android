package com.example.domain.sms

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Compact, restart-safe counts for row-level import failures and exclusions.
 * The detail suffix keeps the actual rejected source value/reason visible to the user.
 */
object SmsImportFailureReasons {
    private val json = Json { ignoreUnknownKeys = true }

    fun keyFor(result: SmsRowImportResult): String? {
        if (!result.excluded && result.message != null) return null
        val category = if (result.excluded) "EXCLUDED" else "INVALID"
        val code = result.reason?.take(64)?.ifBlank { null } ?: "INVALID_ROW"
        val detail = result.error.orEmpty().replace('|', ' ').replace('\n', ' ').take(120)
        return "$category|$code|$detail"
    }

    fun record(target: MutableMap<String, Long>, result: SmsRowImportResult) {
        keyFor(result)?.let { key -> target[key] = (target[key] ?: 0L) + 1L }
    }

    fun merge(target: MutableMap<String, Long>, incoming: Map<String, Long>) {
        incoming.forEach { (key, count) ->
            if (key.isNotBlank() && count > 0L) target[key] = (target[key] ?: 0L) + count
        }
    }

    fun encode(counts: Map<String, Long>): String =
        json.encodeToString(counts.filterValues { it > 0L })

    fun decode(raw: String): MutableMap<String, Long> {
        if (raw.isBlank()) return linkedMapOf()
        return runCatching {
            json.decodeFromString<Map<String, Long>>(raw)
                .filterValues { it > 0L }
                .toMutableMap()
        }.getOrElse { linkedMapOf() }
    }

    fun formatSummary(raw: String): String? {
        val counts = decode(raw)
        if (counts.isEmpty()) return null
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .take(6)
            .joinToString(" • ") { (key, count) -> "$count × ${displayReason(key)}" }
    }

    private fun displayReason(key: String): String {
        val parts = key.split('|', limit = 3)
        val category = parts.getOrNull(0).orEmpty()
        val code = parts.getOrNull(1).orEmpty()
        val detail = parts.getOrNull(2).orEmpty().trim()
        val label = when (code) {
            "EMPTY_BODY" -> "مضمون فارغ"
            "MISSING_ENDPOINT" -> "رقم مفقود"
            "INVALID_TIMESTAMP" -> "تاريخ غير صالح"
            "INVALID_PHONE", "INVALID_PEER_PHONE" -> "رقم غير صالح"
            "UNKNOWN_DIRECTION", "UNKNOWN_MESSAGE_DIRECTION" -> "اتجاه غير معروف"
            "EXCLUDED_CARRIER" -> "مرسل مستبعد"
            "EXCLUDED_ADVERTISEMENT" -> "رسالة إعلانية مستبعدة"
            else -> code.replace('_', ' ').lowercase()
        }
        return when {
            detail.isNotBlank() && detail.contains(label) -> detail
            detail.isNotBlank() && category == "EXCLUDED" -> "استبعاد: $detail"
            detail.isNotBlank() -> "$label: $detail"
            category == "EXCLUDED" -> "مستبعدة: $label"
            else -> label
        }
    }
}
