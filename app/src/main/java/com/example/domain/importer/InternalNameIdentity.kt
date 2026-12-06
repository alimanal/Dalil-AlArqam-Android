package com.example.domain.importer

/**
 * Identity rule for names in the compact, file-fed internal directory.
 *
 * Only leading/trailing whitespace is ignored. Internal whitespace, punctuation,
 * digits, symbols, emoji, diacritics and letter forms remain significant.
 * The phone key is always part of the identity at the call site.
 */
internal object InternalNameIdentity {
    fun canonicalize(rawName: String): String = rawName.trim()

    fun isDuplicate(existingName: String, incomingName: String): Boolean {
        val incoming = canonicalize(incomingName)
        return incoming.isNotEmpty() && canonicalize(existingName) == incoming
    }
}
