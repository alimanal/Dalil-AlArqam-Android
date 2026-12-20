package com.example.data.db.dao

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.example.domain.sms.SmsPhoneLookupTokens

/**
 * Parameterized Room raw queries for cross-archive SMS phone linking.
 * The body projection removes common phone formatting and maps Arabic digits to ASCII;
 * SQL digit boundaries prevent a phone from matching as a substring of a longer number.
 */
internal object SmsPhoneReferenceSql {
    private fun normalizedDigitsExpression(source: String): String = buildString {
        var expression = source
        val separators = listOf(
            "' '", "char(9)", "char(10)", "char(13)", "char(160)",
            "'+'", "','", "'،'", "':'", "'-'", "'‐'", "'‑'", "'‒'", "'–'", "'—'", "'―'",
            "'('", "')'", "'.'", "'/'", "'['", "']'"
        )
        separators.forEach { separator ->
            expression = "REPLACE($expression, $separator, '')"
        }
        val arabicDigits = "٠١٢٣٤٥٦٧٨٩"
        val easternArabicDigits = "۰۱۲۳۴۵۶۷۸۹"
        arabicDigits.forEachIndexed { index, digit ->
            expression = "REPLACE($expression, '$digit', '$index')"
        }
        easternArabicDigits.forEachIndexed { index, digit ->
            expression = "REPLACE($expression, '$digit', '$index')"
        }
        append(expression)
    }

    private val bodyDigitsExpression = normalizedDigitsExpression("COALESCE(m.body, '')")
    private val ownerDigitsExpression = normalizedDigitsExpression("COALESCE(a.ownerPhone, '')")

    private fun tokenMatch(column: String, token: String): String = """
        (
            $column = $token
            OR $column GLOB ($token || '[^0-9]*')
            OR $column GLOB ('*[^0-9]' || $token)
            OR $column GLOB ('*[^0-9]' || $token || '[^0-9]*')
        )
    """.trimIndent()

    private fun tokenMatches(column: String): String = listOf(
        tokenMatch(column, ":nationalDigits"),
        tokenMatch(column, ":internationalDigits"),
        tokenMatch(column, ":international00Digits"),
        tokenMatch(column, ":localDigits")
    ).joinToString(" OR ", prefix = "(", postfix = ")")

    private fun bodyMatch(): String = tokenMatches("bodyDigits")
    private fun ownerMatch(): String = tokenMatches("ownerDigits")

    private fun matchingCte(): String = """
        WITH normalized_messages AS (
            SELECT
                m.*,
                a.name AS archiveName,
                a.ownerName AS ownerName,
                a.ownerPhone AS ownerPhone,
                f.fileName AS sourceFileName,
                $bodyDigitsExpression AS bodyDigits,
                $ownerDigitsExpression AS ownerDigits
            FROM sms_messages m
            INNER JOIN sms_archives a ON a.id = m.archiveId
            INNER JOIN sms_archive_files f ON f.id = m.sourceFileId
        ),
        matching AS (
            SELECT *
            FROM normalized_messages
            WHERE senderNormalized = :lookupPhone
               OR receiverNormalized = :lookupPhone
               OR ownerPhone = :lookupPhone
               OR ${ownerMatch()}
               OR ${bodyMatch()}
        )
    """.trimIndent()

    private fun arguments(
        lookupPhone: String,
        tokens: SmsPhoneLookupTokens,
        extras: Array<Any>
    ): Array<Any> = arrayOf(
        lookupPhone,
        tokens.nationalDigits,
        tokens.internationalDigits,
        tokens.international00Digits,
        tokens.localDigits,
        *extras
    )

    fun associations(lookupPhone: String, tokens: SmsPhoneLookupTokens): SupportSQLiteQuery {
        val sql = """
            ${matchingCte()}
            SELECT
                m.archiveId AS archiveId,
                MAX(m.archiveName) AS archiveName,
                m.sourceFileId AS sourceFileId,
                MAX(m.sourceFileName) AS sourceFileName,
                :lookupPhone AS peerPhone,
                MAX(m.timestampMs) AS lastTimestamp,
                COUNT(*) AS messageCount,
                (SELECT latest.body FROM matching latest
                 WHERE latest.archiveId = m.archiveId AND latest.sourceFileId = m.sourceFileId
                 ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS lastMessageBody,
                (SELECT latest.peerNameRaw FROM matching latest
                 WHERE latest.archiveId = m.archiveId AND latest.sourceFileId = m.sourceFileId
                   AND latest.peerNameRaw IS NOT NULL AND latest.peerNameRaw != ''
                 ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS peerName,
                MAX(m.ownerName) AS ownerName,
                MAX(m.ownerPhone) AS ownerPhone
            FROM matching m
            GROUP BY m.archiveId, m.sourceFileId
            ORDER BY lastTimestamp DESC, archiveName, sourceFileName
        """.trimIndent()
        return SimpleSQLiteQuery(sql, arguments(lookupPhone, tokens, emptyArray()))
    }

    fun conversation(
        archiveId: Long,
        sourceFileId: Long,
        lookupPhone: String,
        tokens: SmsPhoneLookupTokens,
        limit: Int,
        offset: Int
    ): SupportSQLiteQuery {
        val sql = """
            ${matchingCte()}
            SELECT
                id, archiveId, sourceFileId, sheetName, rowNumber,
                senderRaw, receiverRaw, senderNormalized, receiverNormalized,
                body, timestampMs, importDecision, decisionReason, importedAt, peerNameRaw
            FROM matching
            WHERE archiveId = :archiveId AND sourceFileId = :sourceFileId
            ORDER BY timestampMs ASC, id ASC
            LIMIT :limit OFFSET :offset
        """.trimIndent()
        val args = arguments(
            lookupPhone,
            tokens,
            arrayOf(archiveId, sourceFileId, limit, offset)
        )
        return SimpleSQLiteQuery(sql, args)
    }
}
