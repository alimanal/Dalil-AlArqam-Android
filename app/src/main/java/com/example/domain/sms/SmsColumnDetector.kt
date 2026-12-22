package com.example.domain.sms

import com.example.domain.importer.PhoneCellValueExtractor
import com.example.domain.normalization.ArabicNormalizer
import java.util.Locale

data class SmsColumnDetection(
    val headers: List<String>,
    val hasHeaderRow: Boolean,
    val mapping: SmsColumnMapping?,
    val senderCandidates: List<Int>,
    val receiverCandidates: List<Int>,
    val bodyCandidates: List<Int>,
    val dateCandidates: List<Int>,
    val timeCandidates: List<Int>,
    val peerPhoneCandidates: List<Int> = emptyList(),
    val directionCandidates: List<Int> = emptyList(),
    val peerNameCandidates: List<Int> = emptyList(),
    /** Physical worksheet row containing the header, including skipped title/preamble rows. */
    val headerRowNumber: Long? = null,
    val receivedTimestampCandidates: List<Int> = emptyList(),
    val sentTimestampCandidates: List<Int> = emptyList(),
    val requiresOwnerPhone: Boolean = false,
    val requiresOwnerPhoneForDirection: Boolean = false,
    val requiresOwnerPhoneForTimestampSelection: Boolean = false,
    val messageIdCandidates: List<Int> = emptyList(),
    val serviceCenterCandidates: List<Int> = emptyList()
)

/**
 * Detects SMS export schemas from both header semantics and sampled cell values.
 *
 * It deliberately distinguishes message direction/type from message format (SMS/MMS),
 * and distinguishes message timestamps from conversation-level dates.
 */
object SmsColumnDetector {
    private val senderHeaders = listOf(
        "المرسل", "رقم المرسل", "اسم المرسل", "رقم المتصل", "من",
        "sender", "sender phone", "sender number", "from", "from number", "sends", "calling number",
        "originator", "originating address"
    )
    private val receiverHeaders = listOf(
        "المستقبل", "المستلم", "رقم المستقبل", "رقم المستلم", "الى", "إلى",
        "to", "to number", "receiver", "receiver phone", "recipient", "recipient phone", "destination", "receives", "called number"
    )
    private val bodyHeaders = listOf(
        "المضمون", "نص الرسالة", "محتوى الرسالة", "محتوى نص الرسالة", "الرسالة", "نص",
        "message body", "message text", "sms text", "message content", "message data", "messages", "message", "body", "content", "text"
    )
    private val dateHeaders = listOf(
        "الختم الزمني", "التاريخ والوقت", "تاريخ ووقت الرسالة", "تاريخ الرسالة", "تاريخ",
        "التاريخ", "وقت الرسالة", "message date", "received date", "sent date",
        "date time", "date/time", "timestamp", "datetime", "submit time", "date", "sent at"
    )
    private val receivedTimestampHeaders = listOf("وقت الاستلام", "تاريخ الاستلام", "received at", "received date", "received time", "received timestamp", "datereceive")
    private val sentTimestampHeaders = listOf("وقت الارسال", "وقت الإرسال", "تاريخ الإرسال", "sent date", "sent time", "sent timestamp", "sent at", "datesend")
    private val peerPhoneHeaders = listOf(
        "phone", "رقم الهاتف", "الهاتف", "phone number", "phone no",
        "peer phone", "contact phone", "contact number", "رقم جهة الاتصال", "رقم الطرف الآخر"
    )
    private val directionHeaders = listOf(
        "الاتجاه", "صادر وارد", "المجلد", "folder", "direction",
        "type", "نوع", "حالة الرسالة", "message direction"
    )
    private val peerNameHeaders = listOf(
        "اسم الطرف", "اسم جهة الاتصال", "جهة الاتصال", "جهات الاتصال",
        "contact name", "contact", "contacts", "peer name", "name", "الاسم"
    )
    private val messageIdHeaders = listOf("msg id", "msgid", "message id", "معرف الرسالة", "رقم الرسالة")
    private val serviceCenterHeaders = listOf("scno", "sc no", "service centre number", "service center number", "smsc", "رقم مركز الرسائل")
    private val timeHeaders = listOf("وقت فقط", "وقت الرسالة", "الساعة", "time", "sent time")

    fun detect(sampleRows: List<SmsRawSpreadsheetRow>): SmsColumnDetection {
        if (sampleRows.isEmpty()) {
            return SmsColumnDetection(
                emptyList(), false, null,
                emptyList(), emptyList(), emptyList(), emptyList(), emptyList()
            )
        }

        val ordered = sampleRows.sortedBy { it.rowNumber }
        // Row 1 is the default header row. The only normal exception is a title/description
        // row (usually one populated cell) before the actual table header.
        val firstRow = ordered.firstOrNull()
        // Search the full bounded preamble, not only the row immediately after the title.
        val headerRow = ordered.take(200).firstOrNull { isSmsHeaderRow(it.cells) }
            ?: firstRow?.takeIf { !isTitleOrDescriptionRow(it.cells) }
        val maxColumns = ordered.maxOf { it.cells.size }.coerceAtLeast(1)
        val headers = (0 until maxColumns).map { index ->
            if (headerRow != null) {
                headerRow.cells.getOrNull(index)?.trim().orEmpty().ifBlank { "عمود ${index + 1}" }
            } else {
                "عمود ${index + 1}"
            }
        }

        // Report titles and all rows above the actual header are never message records.
        val dataRows = if (headerRow != null) ordered.filter { it.rowNumber > headerRow.rowNumber } else ordered
        val senderCandidates = rankedHeaderCandidates(headers, senderHeaders)
        val receiverCandidates = rankedHeaderCandidates(headers, receiverHeaders)
        val bodyCandidates = rankedHeaderCandidates(headers, bodyHeaders)
        val receivedCandidates = rankedHeaderCandidates(headers, receivedTimestampHeaders)
        val sentCandidates = rankedHeaderCandidates(headers, sentTimestampHeaders)

        val directionColumnsByContent = (0 until maxColumns).filter { column ->
            directionCoverage(dataRows, column) >= 0.5
        }
        val directionByHeader = (
            rankedHeaderCandidates(headers, directionHeaders) + directionColumnsByContent
        ).distinct().filter { column -> directionCoverage(dataRows, column) > 0.0 }
        val peerPhoneCandidates = rankedHeaderCandidates(headers, peerPhoneHeaders)
        val peerNameCandidates = rankedHeaderCandidates(headers, peerNameHeaders)
        val messageIdCandidates = rankedHeaderCandidates(headers, messageIdHeaders)
        val serviceCenterCandidates = rankedHeaderCandidates(headers, serviceCenterHeaders)

        val phoneColumnsByContent = (0 until maxColumns).mapNotNull { column ->
            val values = dataRows.mapNotNull { row ->
                row.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty)
            }
            if (values.isEmpty()) return@mapNotNull null
            val ratio = values.count(::looksLikePhoneCell).toDouble() / values.size
            if (ratio >= 0.5) column to ratio else null
        }.sortedByDescending { it.second }.map { it.first }

        // Keep the column index, not the (index, score) Pair, for all later role comparisons.
        val textColumnsByContent = (0 until maxColumns).mapNotNull { column ->
            val values = dataRows.mapNotNull { row ->
                row.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty)
            }
            if (values.isEmpty()) return@mapNotNull null
            val ratio = values.count { value ->
                value.length >= 3 && value.any(Char::isLetter) && !looksLikePhoneCell(value) &&
                    !isDirectionValue(value) && !isMessageFormatValue(value)
            }.toDouble() / values.size
            if (ratio >= 0.45) column to ratio else null
        }.sortedByDescending { it.second }.map { it.first }

        val sender = senderCandidates.firstOrNull() ?: phoneColumnsByContent.getOrNull(0)
        val receiver = receiverCandidates.firstOrNull() ?: phoneColumnsByContent.firstOrNull { it != sender }
        val body = bodyCandidates.firstOrNull()
            ?: textColumnsByContent.firstOrNull { it != sender && it != receiver }

        // Prefer the direction/folder column that agrees with which endpoint is missing.
        val rankedDirectionCandidates = directionByHeader.sortedWith(
            compareByDescending<Int> { directionConsistency(dataRows, it, sender, receiver) }
                .thenByDescending { directionCoverage(dataRows, it) }
                .thenByDescending { directionHeaderPriority(headers[it]) }
        )

        val dateCandidates = (0 until maxColumns).mapNotNull { column ->
            val header = headers.getOrNull(column).orEmpty()
            val headerPriority = dateHeaderPriority(header)
            val isReceiveHeader = matchesAny(header, receivedTimestampHeaders)
            val isSendHeader = matchesAny(header, sentTimestampHeaders)
            val hasDateHeader = headerPriority > 0 || isReceiveHeader || isSendHeader ||
                matchesAny(header, dateHeaders)
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            val validRatio = if (values.isEmpty()) 0.0 else
                values.count { isTimestampCell(it) }.toDouble() / values.size
            if (hasDateHeader || validRatio >= 0.5) {
                val explicitOffsetRatio = if (values.isEmpty()) 0.0 else
                    values.count(::hasExplicitUtcOffset).toDouble() / values.size
                // A named timestamp column must outrank numeric IDs such as Index which can
                // resemble Excel date serials when the sample is small.
                val semanticHeaderPriority = when {
                    isReceiveHeader -> 160.0
                    isSendHeader -> 150.0
                    hasDateHeader -> 120.0
                    else -> 0.0
                }
                column to (semanticHeaderPriority + headerPriority + validRatio * 30.0 + explicitOffsetRatio * 40.0)
            } else null
        }.sortedByDescending { it.second }.map { it.first }

        // Prefer explicit receive/send timestamps for the handset-oriented export template.
        val date = receivedCandidates.firstOrNull()
            ?: dateCandidates.firstOrNull()
            ?: sentCandidates.firstOrNull()
        val pureTimeCandidates = rankedHeaderCandidates(headers, timeHeaders)
            .filter { column -> pureTimeCoverage(dataRows, column) >= 0.5 }
        val time = pureTimeCandidates.firstOrNull()?.takeIf { it != date }

        val peerPhone = peerPhoneCandidates.firstOrNull { phoneColumnCoverage(dataRows, it) >= 0.4 }
            ?: phoneColumnsByContent.firstOrNull()
            ?: peerPhoneCandidates.firstOrNull()
        val direction = rankedDirectionCandidates.firstOrNull()
        // Contact-name columns are meaningful only for a one-peer handset dump. In combined
        // chat/message exports, a generic "Name" column may be the conversation title.
        val peerName = if (peerPhone != null && direction != null) peerNameCandidates.firstOrNull() else null

        val usesPeerAndDirection = peerPhone != null && direction != null && body != null && date != null
        val usesDirectEndpoints = sender != null && receiver != null && body != null && date != null &&
            sender != receiver && sender != body && receiver != body &&
            time != sender && time != receiver && time != body

        val hasReceiveAndSendTimes = receivedCandidates.isNotEmpty() && sentCandidates.isNotEmpty()
        val missingDirectEndpoint = dataRows.any { row ->
            val senderValue = sender?.let { row.cells.getOrNull(it).orEmpty() }.orEmpty()
            val receiverValue = receiver?.let { row.cells.getOrNull(it).orEmpty() }.orEmpty()
            senderValue.isBlank() || receiverValue.isBlank() ||
                isOwnerMarker(senderValue) || isOwnerMarker(receiverValue)
        }
        val ownerPhoneForDirection = usesPeerAndDirection ||
            (usesDirectEndpoints && missingDirectEndpoint)
        val ownerPhoneForTimestamp = hasReceiveAndSendTimes
        val ownerRequired = ownerPhoneForDirection || ownerPhoneForTimestamp

        val mapping = when {
            // Explicit sender/receiver columns take precedence over an additional contact column.
            usesDirectEndpoints -> SmsColumnMapping(
                senderColumn = sender,
                receiverColumn = receiver,
                bodyColumn = body,
                dateColumn = date,
                timeColumn = time,
                directionColumn = direction,
                receivedTimestampColumn = receivedCandidates.firstOrNull(),
                sentTimestampColumn = sentCandidates.firstOrNull(),
                ownerPhoneRequired = ownerRequired,
                messageIdColumn = messageIdCandidates.firstOrNull(),
                serviceCenterColumn = serviceCenterCandidates.firstOrNull()
            )
            usesPeerAndDirection -> SmsColumnMapping(
                bodyColumn = body,
                dateColumn = date,
                timeColumn = time,
                peerPhoneColumn = peerPhone,
                directionColumn = direction,
                peerNameColumn = peerName,
                receivedTimestampColumn = receivedCandidates.firstOrNull(),
                sentTimestampColumn = sentCandidates.firstOrNull(),
                ownerPhoneRequired = ownerRequired,
                messageIdColumn = messageIdCandidates.firstOrNull(),
                serviceCenterColumn = serviceCenterCandidates.firstOrNull()
            )
            else -> null
        }

        return SmsColumnDetection(
            headers = headers,
            hasHeaderRow = headerRow != null,
            mapping = mapping,
            senderCandidates = (senderCandidates + phoneColumnsByContent).distinct(),
            receiverCandidates = (receiverCandidates + phoneColumnsByContent).distinct(),
            bodyCandidates = (bodyCandidates + textColumnsByContent).distinct(),
            dateCandidates = dateCandidates,
            timeCandidates = pureTimeCandidates,
            peerPhoneCandidates = peerPhoneCandidates,
            directionCandidates = rankedDirectionCandidates,
            peerNameCandidates = peerNameCandidates,
            headerRowNumber = headerRow?.rowNumber,
            receivedTimestampCandidates = receivedCandidates,
            sentTimestampCandidates = sentCandidates,
            requiresOwnerPhone = ownerRequired,
            requiresOwnerPhoneForDirection = ownerPhoneForDirection,
            requiresOwnerPhoneForTimestampSelection = ownerPhoneForTimestamp,
            messageIdCandidates = messageIdCandidates,
            serviceCenterCandidates = serviceCenterCandidates
        )
    }

    internal fun isTitleOrDescriptionRow(cells: List<String>): Boolean {
        val populated = cells.map(String::trim).filter(String::isNotEmpty)
        if (populated.isEmpty()) return true
        if (populated.size != 1) return false

        val value = populated.single()
        // A valid phone/date, direction value, or compact table-heading term is not a preamble.
        if (looksLikePhoneCell(value) || isTimestampCell(value) || isDirectionValue(value)) return false
        val normalized = normalizeHeader(value)
        val knownHeaderTokens = (senderHeaders + receiverHeaders + bodyHeaders + dateHeaders +
            receivedTimestampHeaders + sentTimestampHeaders + peerPhoneHeaders + directionHeaders)
            .map(::normalizeHeader)
            .toSet()
        if (normalized in knownHeaderTokens) return false
        return value.any(Char::isLetter)
    }

    internal fun isSmsHeaderRow(cells: List<String>): Boolean {
        val values = cells.map(::normalizeHeader)
        val hasSender = values.any { matches(it, senderHeaders) }
        val hasReceiver = values.any { matches(it, receiverHeaders) }
        val hasPeerPhone = values.any { matches(it, peerPhoneHeaders) }
        val hasDirection = values.any { matches(it, directionHeaders) }
        val hasBody = values.any { matches(it, bodyHeaders) }
        val hasDate = values.any {
            matches(it, dateHeaders + receivedTimestampHeaders + sentTimestampHeaders)
        }
        return hasBody && hasDate && ((hasSender && hasReceiver) || (hasPeerPhone && hasDirection))
    }

    fun isRepeatedHeaderRow(cells: List<String>): Boolean = isSmsHeaderRow(cells)

    private fun rankedHeaderCandidates(headers: List<String>, keywords: List<String>): List<Int> =
        headers.mapIndexedNotNull { index, value ->
            index.takeIf { matches(normalizeHeader(value), keywords) }
        }

    private fun matchesAny(value: String, keywords: List<String>): Boolean {
        val normalized = normalizeHeader(value)
        return keywords.any { normalizeHeader(it).let { key -> key.isNotBlank() && normalized.contains(key) } }
    }

    private fun matches(normalized: String, keywords: List<String>): Boolean =
        keywords.any { keyword ->
            val key = normalizeHeader(keyword)
            if (key.isBlank()) false
            else if (key == normalizeHeader("من") || key == normalizeHeader("إلى") ||
                key == normalizeHeader("الى") || key == normalizeHeader("to")) {
                normalized == key
            } else {
                normalized == key || normalized.contains(key)
            }
        }

    private fun normalizeHeader(value: String): String =
        ArabicNormalizer.normalize(value).lowercase(Locale.ROOT)
            .replace(Regex("[\\s_\\-:：]+"), "")

    private fun directionHeaderPriority(value: String): Int {
        val normalized = normalizeHeader(value)
        return when {
            normalized.contains(normalizeHeader("الاتجاه")) -> 100
            normalized.contains(normalizeHeader("المجلد")) || normalized.contains("folder") -> 90
            normalized == "type" || normalized == normalizeHeader("نوع") -> 70
            else -> 20
        }
    }

    private fun directionCoverage(rows: List<SmsRawSpreadsheetRow>, column: Int): Double {
        if (rows.isEmpty()) return 0.0
        val recognized = rows.count { row ->
            val value = row.cells.getOrNull(column).orEmpty().trim()
            value.isNotEmpty() && isDirectionValue(value)
        }
        return recognized.toDouble() / rows.size
    }

    private fun directionConsistency(
        rows: List<SmsRawSpreadsheetRow>,
        directionColumn: Int,
        senderColumn: Int?,
        receiverColumn: Int?
    ): Double {
        if (senderColumn == null || receiverColumn == null) return 0.0
        var checked = 0
        var matched = 0
        rows.forEach { row ->
            val sender = row.cells.getOrNull(senderColumn).orEmpty().trim()
            val receiver = row.cells.getOrNull(receiverColumn).orEmpty().trim()
            val senderMissing = sender.isBlank() || isOwnerMarker(sender)
            val receiverMissing = receiver.isBlank() || isOwnerMarker(receiver)
            val expected = when {
                senderMissing && !receiverMissing -> "OUT"
                receiverMissing && !senderMissing -> "IN"
                else -> null
            } ?: return@forEach
            val actual = directionKind(row.cells.getOrNull(directionColumn).orEmpty())
                ?: return@forEach
            checked++
            if (actual == expected) matched++
        }
        return if (checked == 0) 0.0 else matched.toDouble() / checked
    }

    private fun phoneColumnCoverage(rows: List<SmsRawSpreadsheetRow>, column: Int): Double {
        val values = rows.mapNotNull { row ->
            row.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty)
        }
        if (values.isEmpty()) return 0.0
        return values.count(::looksLikePhoneCell).toDouble() / values.size
    }

    private fun directionKind(value: String): String? {
        val normalized = normalizeHeader(value)
        return when (normalized) {
            "inbox", "incoming", "received", "receive", "in",
            normalizeHeader("وارد"), normalizeHeader("واردة"), normalizeHeader("وارده"),
            normalizeHeader("استلام") -> "IN"
            "outbox", "outgoing", "sent", "send", "out",
            normalizeHeader("صادر"), normalizeHeader("صادرة"), normalizeHeader("صادره"),
            normalizeHeader("إرسال"), normalizeHeader("ارسال") -> "OUT"
            else -> null
        }
    }

    private fun isDirectionValue(value: String): Boolean = directionKind(value) != null

    private fun isMessageFormatValue(value: String): Boolean {
        val normalized = normalizeHeader(value)
        return normalized in setOf("sms", "mms", "im", "rcs", "smsmms")
    }

    private fun dateHeaderPriority(value: String): Int {
        val normalized = normalizeHeader(value)
        return when {
            normalized.contains(normalizeHeader("الختم الزمني")) || normalized.contains("timestamp") -> 120
            normalized.contains(normalizeHeader("وقت الاستلام")) -> 115
            normalized.contains(normalizeHeader("وقت الإرسال")) ||
                normalized.contains(normalizeHeader("وقت الارسال")) ||
                normalized.contains("datesend") -> 110
            normalized.contains("datereceive") || normalized.contains("submittime") -> 115
            normalized.contains(normalizeHeader("تاريخ الرسالة")) -> 100
            normalized.contains(normalizeHeader("تاريخ ووقت الرسالة")) ||
                normalized.contains(normalizeHeader("التاريخ والوقت")) ||
                normalized == "datetime" || normalized == "date/time" -> 95
            normalized == "date" || normalized == normalizeHeader("التاريخ") -> 70
            normalized.contains(normalizeHeader("التاريخ")) -> 65
            else -> 0
        }
    }

    private fun pureTimeCoverage(rows: List<SmsRawSpreadsheetRow>, column: Int): Double {
        val values = rows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
        if (values.isEmpty()) return 0.0
        return values.count(::isPureTimeCell).toDouble() / values.size
    }

    private fun isPureTimeCell(value: String): Boolean =
        Regex("""^\s*\d{1,2}:\d{2}(:\d{2})?\s*([AP]M|ص|م)?\s*$""", RegexOption.IGNORE_CASE)
            .matches(ArabicNormalizer.normalizeDigitsToAscii(value))

    private fun hasExplicitUtcOffset(value: String): Boolean =
        Regex("""\(UTC[+-]\d{1,2}(?::?\d{2})?\)""", RegexOption.IGNORE_CASE).containsMatchIn(value)

    private fun isTimestampCell(value: String): Boolean =
        SmsImportPipeline.parseTimestamp(value) != null ||
            value.trim().toDoubleOrNull()?.let { it in 1.0..2_958_465.0 } == true

    private fun looksLikePhoneCell(value: String): Boolean =
        PhoneCellValueExtractor.extractDistinctValid(value, "YE").isNotEmpty()

    private fun isOwnerMarker(value: String): Boolean {
        val normalized = normalizeHeader(value)
        return normalized.contains(normalizeHeader("المالك")) ||
            normalized.contains("owner")
    }
}
