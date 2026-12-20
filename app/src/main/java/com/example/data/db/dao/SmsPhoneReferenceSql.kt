package com.example.data.db.dao

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.example.domain.sms.SmsPhoneLookupTokens

/**
 * Lightweight candidate-only SQL. Number normalization and exact digit boundaries are
 * checked in Kotlin after rows are fetched, avoiding deep SQL expression trees.
 */
internal object SmsPhoneReferenceSql {
    private fun likeClause(column: String, count: Int): String =
        List(count) { "$column LIKE ?" }.joinToString(" OR ", prefix = "(", postfix = ")")

    private fun candidateWhere(tokens: SmsPhoneLookupTokens): String =
        """
            (
                m.senderNormalized = ?
                OR m.receiverNormalized = ?
                OR ${likeClause("a.ownerPhone", tokens.candidateLikePatterns().size)}
                OR ${likeClause("m.body", tokens.candidateLikePatterns().size)}
            )
        """.trimIndent()

    private fun candidateArguments(lookupPhone: String, tokens: SmsPhoneLookupTokens): Array<Any> {
        val patterns = tokens.candidateLikePatterns()
        return arrayOf(lookupPhone, lookupPhone, *patterns.toTypedArray(), *patterns.toTypedArray())
    }

    fun associationCandidates(lookupPhone: String, tokens: SmsPhoneLookupTokens): SupportSQLiteQuery {
        val sql = """
            SELECT
                m.id AS messageId,
                m.archiveId AS archiveId,
                a.name AS archiveName,
                m.sourceFileId AS sourceFileId,
                f.fileName AS sourceFileName,
                m.senderNormalized AS senderNormalized,
                m.receiverNormalized AS receiverNormalized,
                m.body AS body,
                m.timestampMs AS timestampMs,
                m.peerNameRaw AS peerNameRaw,
                a.ownerName AS ownerName,
                a.ownerPhone AS ownerPhone
            FROM sms_messages m
            INNER JOIN sms_archives a ON a.id = m.archiveId
            INNER JOIN sms_archive_files f ON f.id = m.sourceFileId
            WHERE ${candidateWhere(tokens)}
            ORDER BY m.timestampMs DESC, m.id DESC
        """.trimIndent()
        return SimpleSQLiteQuery(sql, candidateArguments(lookupPhone, tokens))
    }

    fun conversationCandidates(
        archiveId: Long,
        sourceFileId: Long,
        lookupPhone: String,
        tokens: SmsPhoneLookupTokens,
        ownerMatches: Boolean,
        limit: Int,
        offset: Int
    ): SupportSQLiteQuery {
        val patterns = tokens.candidateLikePatterns()
        val sql = """
            SELECT m.*
            FROM sms_messages m
            WHERE m.archiveId = ?
              AND m.sourceFileId = ?
              AND (
                  ? = 1
                  OR m.senderNormalized = ?
                  OR m.receiverNormalized = ?
                  OR ${likeClause("m.body", patterns.size)}
              )
            ORDER BY m.timestampMs ASC, m.id ASC
            LIMIT ? OFFSET ?
        """.trimIndent()
        return SimpleSQLiteQuery(
            sql,
            arrayOf<Any>(archiveId, sourceFileId, if (ownerMatches) 1 else 0,
                lookupPhone, lookupPhone, *patterns.toTypedArray(), limit, offset)
        )
    }
}
