package com.example.domain.importer

/**
 * Stable checkpoint representation for joined rowid-backed SQLite scans.
 *
 * Each component is a source table rowid in ORDER BY tuple order. A null component
 * represents the NULL-extended side of a LEFT JOIN. This token is deliberately
 * independent of candidate count and safe to persist as plain TEXT.
 */
internal object SqliteRowIdCursorToken {
    private const val VERSION = "r1"

    fun encode(components: List<Long?>): String {
        require(components.size in 2..3) { "A joined rowid cursor must contain two or three components" }
        return buildString {
            append(VERSION)
            append('|')
            append(components.size)
            components.forEach { value ->
                append('|')
                if (value == null) {
                    append('N')
                } else {
                    append('V')
                    append(value)
                }
            }
        }
    }

    fun decode(token: String?): List<Long?>? {
        if (token.isNullOrBlank()) return null
        val parts = token.split('|')
        if (parts.size !in 4..5 || parts[0] != VERSION) return null
        val count = parts[1].toIntOrNull() ?: return null
        if (count !in 2..3 || parts.size != count + 2) return null
        val values = ArrayList<Long?>(count)
        for (part in parts.drop(2)) {
            when {
                part == "N" -> values += null
                part.startsWith('V') -> {
                    val value = part.substring(1).toLongOrNull() ?: return null
                    values += value
                }
                else -> return null
            }
        }
        return values
    }
}
