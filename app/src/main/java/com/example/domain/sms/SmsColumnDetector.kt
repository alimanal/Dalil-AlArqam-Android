package com.example.domain.sms

import com.example.domain.normalization.ArabicNormalizer

data class SmsColumnDetection(
    val headers: List<String>, val hasHeaderRow: Boolean, val mapping: SmsColumnMapping?,
    val senderCandidates: List<Int>, val receiverCandidates: List<Int>, val bodyCandidates: List<Int>,
    val dateCandidates: List<Int>, val timeCandidates: List<Int>,
    val peerPhoneCandidates: List<Int> = emptyList(), val directionCandidates: List<Int> = emptyList(),
    val peerNameCandidates: List<Int> = emptyList(),
    /** Actual worksheet row containing the header, including skipped title/preamble rows. */
    val headerRowNumber: Long? = null
)

object SmsColumnDetector {
    private val senderHeaders = listOf("المرسل", "رقم المرسل", "من", "sender", "from", "originator", "originating address")
    private val receiverHeaders = listOf("المستقبل", "المستلم", "رقم المستقبل", "الى", "إلى", "to", "receiver", "recipient", "destination")
    private val bodyHeaders = listOf("نص الرسالة", "محتوى الرسالة", "الرسالة", "نص", "message body", "message", "body", "content", "text")
    private val dateHeaders = listOf("التاريخ والوقت", "تاريخ الرسالة", "تاريخ", "التاريخ", "timestamp", "datetime", "date", "sent at")
    private val peerPhoneHeaders = listOf("phone", "رقم الهاتف", "الهاتف", "phone number", "peer phone", "contact phone")
    private val directionHeaders = listOf("type", "نوع", "الاتجاه", "direction", "folder", "صادر وارد")
    private val peerNameHeaders = listOf("name", "الاسم", "اسم الطرف", "contact name")
    private val timeHeaders = listOf("وقت الرسالة", "وقت الارسال", "الوقت", "الساعة", "time", "sent time")

    fun detect(sampleRows: List<SmsRawSpreadsheetRow>): SmsColumnDetection {
        if (sampleRows.isEmpty()) return SmsColumnDetection(emptyList(), false, null,
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val ordered = sampleRows.sortedBy { it.rowNumber }
        val headerRow = ordered.take(40).firstOrNull { isSmsHeaderRow(it.cells) }
        val maxColumns = ordered.maxOf { it.cells.size }.coerceAtLeast(1)
        val headers = (0 until maxColumns).map { index ->
            if (headerRow != null) headerRow.cells.getOrNull(index)?.trim().orEmpty().ifBlank { "عمود ${index + 1}" }
            else "عمود ${index + 1}"
        }
        // Ignore all rows through the actual header: they are report metadata, not SMS rows.
        val dataRows = if (headerRow != null) ordered.filter { it.rowNumber > headerRow.rowNumber } else ordered

        val senderCandidates = rankedHeaderCandidates(headers, senderHeaders)
        val receiverCandidates = rankedHeaderCandidates(headers, receiverHeaders)
        val bodyCandidates = rankedHeaderCandidates(headers, bodyHeaders)
        val dateCandidates = rankedHeaderCandidates(headers, dateHeaders)
        val timeCandidates = rankedHeaderCandidates(headers, timeHeaders)
        val peerPhoneCandidates = rankedHeaderCandidates(headers, peerPhoneHeaders)
        val directionCandidates = rankedHeaderCandidates(headers, directionHeaders)
        val peerNameCandidates = rankedHeaderCandidates(headers, peerNameHeaders)

        val phoneColumnsByContent = (0 until maxColumns).mapNotNull { column ->
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            if (values.isEmpty()) return@mapNotNull null
            val ratio = values.count(::looksLikePhoneCell).toDouble() / values.size
            column.takeIf { ratio >= 0.5 }?.let { it to ratio }
        }.sortedByDescending { it.second }.map { it.first }
        val textColumnsByContent = (0 until maxColumns).mapNotNull { column ->
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            if (values.isEmpty()) return@mapNotNull null
            val ratio = values.count { it.length >= 3 && it.any(Char::isLetter) && !looksLikePhoneCell(it) }.toDouble() / values.size
            column.takeIf { ratio >= 0.45 }?.let { it to ratio }
        }.sortedByDescending { it.second }

        val sender = senderCandidates.firstOrNull() ?: phoneColumnsByContent.getOrNull(0)
        val receiver = receiverCandidates.firstOrNull() ?: phoneColumnsByContent.firstOrNull { it != sender }
        val body = bodyCandidates.firstOrNull() ?: textColumnsByContent.firstOrNull { it != sender && it != receiver }
        val date = dateCandidates.firstOrNull() ?: (0 until maxColumns).firstOrNull { column ->
            dataRows.any { row ->
                val value = row.cells.getOrNull(column).orEmpty()
                value.isNotBlank() && SmsImportPipeline.parseTimestamp(value) != null
            }
        }
        val time = timeCandidates.firstOrNull()?.takeIf { it != date }
        val peerPhone = peerPhoneCandidates.firstOrNull()
        val direction = directionCandidates.firstOrNull()
        val peerName = peerNameCandidates.firstOrNull()
        val mapping = if (peerPhone != null && direction != null && body != null && date != null) {
            SmsColumnMapping(bodyColumn = body, dateColumn = date, timeColumn = time,
                peerPhoneColumn = peerPhone, directionColumn = direction, peerNameColumn = peerName)
        } else if (sender != null && receiver != null && body != null && date != null &&
            sender != receiver && sender != body && receiver != body &&
            time != sender && time != receiver && time != body) {
            SmsColumnMapping(sender, receiver, body, date, time)
        } else null

        return SmsColumnDetection(headers, headerRow != null, mapping,
            (senderCandidates + phoneColumnsByContent).distinct(),
            (receiverCandidates + phoneColumnsByContent).distinct(),
            (bodyCandidates + textColumnsByContent).distinct(),
            dateCandidates.ifEmpty { listOfNotNull(date) },
            timeCandidates, peerPhoneCandidates, directionCandidates, peerNameCandidates,
            headerRow?.rowNumber)
    }

    private fun isSmsHeaderRow(cells: List<String>): Boolean {
        val values = cells.map(::normalizeHeader)
        val hasSender = values.any { matches(it, senderHeaders) }
        val hasReceiver = values.any { matches(it, receiverHeaders) }
        val hasPeerPhone = values.any { matches(it, peerPhoneHeaders) }
        val hasDirection = values.any { matches(it, directionHeaders) }
        val hasBody = values.any { matches(it, bodyHeaders) }
        val hasDate = values.any { matches(it, dateHeaders) }
        return hasBody && hasDate && ((hasSender && hasReceiver) || (hasPeerPhone && hasDirection))
    }
    private fun rankedHeaderCandidates(headers: List<String>, keywords: List<String>): List<Int> =
        headers.mapIndexedNotNull { index, value ->
            val normalized = normalizeHeader(value)
            index.takeIf { normalized.isNotEmpty() && matches(normalized, keywords) }
        }
    private fun matches(normalized: String, keywords: List<String>): Boolean =
        keywords.any { keyword ->
            val key = normalizeHeader(keyword)
            key.isNotEmpty() && (normalized == key || normalized.contains(key))
        }
    private fun normalizeHeader(value: String) = ArabicNormalizer.normalize(value).replace(" ", "")
    private fun looksLikePhoneCell(value: String): Boolean {
        val normalized = ArabicNormalizer.normalizeDigitsToAscii(value)
        val digits = normalized.count(Char::isDigit)
        return digits in 6..16 && normalized.none(Char::isLetter)
    }
}