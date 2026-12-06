package com.example.domain.sms

import com.example.domain.normalization.ArabicNormalizer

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
    val peerNameCandidates: List<Int> = emptyList()
)

object SmsColumnDetector {

    private val senderHeaders = listOf(
        "المرسل", "رقم المرسل", "من", "sender", "from", "originator", "originating address"
    )
    private val receiverHeaders = listOf(
        "المستقبل", "المستلم", "رقم المستقبل", "الى", "إلى", "to", "receiver", "recipient", "destination"
    )
    private val bodyHeaders = listOf(
        "نص الرسالة", "محتوى الرسالة", "الرسالة", "نص", "message body", "message", "body", "content", "text"
    )
    private val dateHeaders = listOf(
        "التاريخ والوقت", "تاريخ الرسالة", "تاريخ", "التاريخ", "timestamp", "datetime", "date", "sent at"
    )
    private val peerPhoneHeaders = listOf("phone", "رقم الهاتف", "الهاتف", "phone number")
    private val directionHeaders = listOf("type", "نوع", "الاتجاه", "direction", "folder")
    private val peerNameHeaders = listOf("name", "الاسم", "اسم الطرف", "contact name")
    private val timeHeaders = listOf(
        "وقت الرسالة", "وقت الارسال", "الوقت", "الساعة", "time", "sent time"
    )

    fun detect(sampleRows: List<SmsRawSpreadsheetRow>): SmsColumnDetection {
        if (sampleRows.isEmpty()) {
            return SmsColumnDetection(emptyList(), false, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        }

        val ordered = sampleRows.sortedBy { it.rowNumber }
        val first = ordered.first().cells
        val maxColumns = ordered.maxOf { it.cells.size }.coerceAtLeast(1)
        val headersLikely = first.count { cell ->
            val header = normalizeHeader(cell)
            header.isNotEmpty() && (
                matches(header, senderHeaders) || matches(header, receiverHeaders) ||
                    matches(header, bodyHeaders) || matches(header, dateHeaders) || matches(header, timeHeaders) ||
                    matches(header, peerPhoneHeaders) || matches(header, directionHeaders) || matches(header, peerNameHeaders)
                )
        } >= 2

        val headers = (0 until maxColumns).map { index ->
            if (headersLikely) first.getOrNull(index)?.trim().orEmpty().ifBlank { "عمود ${index + 1}" }
            else "عمود ${index + 1}"
        }
        val dataRows = if (headersLikely) ordered.drop(1) else ordered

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
            val phoneRatio = values.count(::looksLikePhoneCell).toDouble() / values.size
            column.takeIf { phoneRatio >= 0.5 }?.let { it to phoneRatio }
        }.sortedByDescending { it.second }.map { it.first }

        val textColumnsByContent = (0 until maxColumns).mapNotNull { column ->
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            if (values.isEmpty()) return@mapNotNull null
            val textRatio = values.count { value ->
                value.length >= 3 && value.any(Char::isLetter) && !looksLikePhoneCell(value)
            }.toDouble() / values.size
            column.takeIf { textRatio >= 0.45 }?.let { it to textRatio }
        }.sortedByDescending { it.second }.map { it.first }

        val sender = senderCandidates.firstOrNull() ?: phoneColumnsByContent.getOrNull(0)
        val receiver = receiverCandidates.firstOrNull()
            ?: phoneColumnsByContent.firstOrNull { it != sender }
        val body = bodyCandidates.firstOrNull()
            ?: textColumnsByContent.firstOrNull { it != sender && it != receiver }
        val date = dateCandidates.firstOrNull()
            ?: (0 until maxColumns).firstOrNull { column ->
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
            SmsColumnMapping(bodyColumn = body, dateColumn = date, timeColumn = time, peerPhoneColumn = peerPhone, directionColumn = direction, peerNameColumn = peerName)
        } else if (sender != null && receiver != null && body != null && date != null &&
            sender != receiver && sender != body && receiver != body &&
            time != sender && time != receiver && time != body) {
            SmsColumnMapping(sender, receiver, body, date, time)
        } else null

        return SmsColumnDetection(
            headers = headers,
            hasHeaderRow = headersLikely,
            mapping = mapping,
            senderCandidates = (senderCandidates + phoneColumnsByContent).distinct(),
            receiverCandidates = (receiverCandidates + phoneColumnsByContent).distinct(),
            bodyCandidates = (bodyCandidates + textColumnsByContent).distinct(),
            dateCandidates = dateCandidates.ifEmpty { listOfNotNull(date) },
            timeCandidates = timeCandidates,
            peerPhoneCandidates = peerPhoneCandidates,
            directionCandidates = directionCandidates,
            peerNameCandidates = peerNameCandidates
        )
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

    private fun normalizeHeader(value: String): String =
        ArabicNormalizer.normalize(value).replace(" ", "")

    private fun looksLikePhoneCell(value: String): Boolean {
        val normalized = ArabicNormalizer.normalizeDigitsToAscii(value)
        val digits = normalized.count(Char::isDigit)
        return digits in 6..16 && normalized.none(Char::isLetter)
    }
}
