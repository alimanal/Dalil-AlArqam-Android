package com.example.domain.importer

import android.database.Cursor
import android.util.Base64

/**
 * Typed cursor values for WITHOUT ROWID primary-key scans.
 * Values are encoded with their SQLite storage class so checkpoints can safely
 * reconstruct SQL literals without lossy string coercion.
 */
internal object SqlitePrimaryKeyCursorToken {
    private const val VERSION = "p1"
    private const val BASE64_FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun encode(cursor: Cursor, indices: List<Int>): String {
        require(indices.isNotEmpty()) { "A primary-key cursor must not be empty" }
        return buildString {
            append(VERSION)
            append('|')
            append(indices.size)
            indices.forEach { index ->
                val value = if (cursor.isNull(index)) {
                    "N"
                } else when (cursor.getType(index)) {
                    Cursor.FIELD_TYPE_INTEGER -> "I" + cursor.getLong(index).toString()
                    Cursor.FIELD_TYPE_FLOAT -> {
                        val number = cursor.getDouble(index)
                        require(number.isFinite()) { "Non-finite primary-key value" }
                        "R" + number.toString()
                    }
                    Cursor.FIELD_TYPE_STRING -> "T" + cursor.getString(index).orEmpty()
                        .toByteArray(Charsets.UTF_8).joinToString("") {
                            "%02x".format(it.toInt() and 0xff)
                        }
                    Cursor.FIELD_TYPE_BLOB -> "B" + cursor.getBlob(index).joinToString("") {
                        "%02x".format(it.toInt() and 0xff)
                    }
                    else -> throw IllegalArgumentException("Unsupported NULL primary-key value")
                }
                append('|')
                append(Base64.encodeToString(value.toByteArray(Charsets.UTF_8), BASE64_FLAGS))
            }
        }
    }

    /** Returns safely escaped SQL literals in primary-key order, or null for an invalid token. */
    fun decodeSqlLiterals(token: String?, expectedCount: Int): List<String?>? {
        if (token.isNullOrBlank() || expectedCount <= 0) return null
        val parts = token.split('|')
        if (parts.size != expectedCount + 2 || parts[0] != VERSION) return null
        if (parts[1].toIntOrNull() != expectedCount) return null
        return runCatching {
            parts.drop(2).map { encoded ->
                val raw = String(Base64.decode(encoded, BASE64_FLAGS), Charsets.UTF_8)
                require(raw.isNotEmpty())
                when (raw) {
                    "N" -> null
                    else -> when (raw[0]) {
                    'I' -> raw.substring(1).toLong().toString()
                    'R' -> raw.substring(1).toDouble().also { require(it.isFinite()) }.toString()
                    'T' -> {
                        val hex = raw.substring(1)
                        require(hex.length % 2 == 0 && hex.all { it in "0123456789abcdefABCDEF" })
                        "CAST(X'$hex' AS TEXT)"
                    }
                    'B' -> {
                        val hex = raw.substring(1)
                        require(hex.length % 2 == 0 && hex.all { it in "0123456789abcdefABCDEF" })
                        "X'$hex'"
                    }
                    else -> error("Unknown primary-key value type")
                    }
                }
            }
        }.getOrNull()
    }
}
