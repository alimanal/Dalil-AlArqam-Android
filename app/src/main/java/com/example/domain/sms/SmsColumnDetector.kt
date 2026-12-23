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
    val serviceCenterCandidates: List<Int> = emptyList(),
    val senderNameCandidates: List<Int> = emptyList(),
    val receiverNameCandidates: List<Int> = emptyList()
)

/**
 * Detects SMS export schemas from both header semantics and sampled cell values.
 *
 * It deliberately distinguishes message direction/type from message format (SMS/MMS),
 * and distinguishes message timestamps from conversation-level dates.
 */
object SmsColumnDetector {
    private val senderHeaders = listOf(
        "المرسل", "رقم المرسل", "رقم المتصل", "من",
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
        "الختم الزمني-التاريخ", "الختم الزمني-الوقت", "التاريخ والوقت",
        "تاريخ ووقت الرسالة", "تاريخ الرسالة", "تاريخ",
        "التاريخ", "message date", "read date", "مقروءة-التاريخ",
        "date time", "date/time", "timestamp date", "timestamp time",
        "datetime", "submit time", "date", "sent at", "أرسل-التاريخ"
    )
    private val receivedTimestampHeaders = listOf(
        "وقت الاستلام", "تاريخ الاستلام", "received at", "received date", "received time",
        "received timestamp", "datereceive", "مقروءة-التاريخ", "read date"
    )
    private val sentTimestampHeaders = listOf(
        "وقت الارسال", "وقت الإرسال", "تاريخ الإرسال", "sent date", "sent time",
        "sent timestamp", "sent at", "datesend", "أرسل-التاريخ"
    )
    private val peerPhoneHeaders = listOf(
        "phone", "رقم الهاتف", "الهاتف", "phone number", "phone no",
        "peer phone", "contact phone", "contact number", "رقم جهة الاتصال", "رقم الطرف الآخر"
    )
    private val directionHeaders = listOf(
        "الاتجاه", "صادر وارد", "المجلد", "folder", "direction",
        "type", "status", "الحالة", "حالة الرسالة", "message direction"
    )
    private val senderNameHeaders = listOf(
        "اسم المرسل", "sender name", "from name", "originator name"
    )
    private val receiverNameHeaders = listOf(
        "اسم المستقبل", "اسم المستلم", "receiver name", "recipient name", "to name"
    )
    private val peerNameHeaders = listOf(
        "اسم الطرف", "اسم جهة الاتصال", "جهة الاتصال", "جهات الاتصال",
        "contact name", "contact", "contacts", "peer name", "name", "الاسم"
    )
    private val messageIdHeaders = listOf("msg id", "msgid", "message id", "معرف الرسالة", "رقم الرسالة")
    private val serviceCenterHeaders = listOf("scno", "sc no", "service centre number", "service center number", "smsc", "رقم مركز الرسائل")
    private val timeHeaders = listOf(
        "وقت فقط", "وقت الرسالة", "الساعة", "time", "sent time",
        "الختم الزمني-الوقت", "timestamp time", "وقت الاستلام", "وقت الارسال"
    )

    fun detect(sampleRows: List<SmsRawSpreadsheetRow>): SmsColumnDetection {
        if (sampleRows.isEmpty()) {
            return SmsColumnDetection(
                emptyList(), false, null,
                emptyList(), emptyList(), emptyList(), emptyList(), emptyList()
            )
        }

        val ordered = sampleRows.sortedBy { it.rowNumber }
        // [مُعدل] Search for a semantic SMS header before considering a generic header.
        // Report titles and labels such as "رسائل فورية (16)", "دردشة (98)" and
        // "Brief Message Export" are treated as preamble, not as column headers.
        val firstRow = ordered.firstOrNull()
        val boundedRows = ordered.take(200)
        val headerRow = boundedRows.firstOrNull { isSmsHeaderRow(it.cells) }
            ?: boundedRows.firstOrNull { candidate ->
                isLikelyGenericSmsHeaderRow(
                    candidate,
                    boundedRows.filter { it.rowNumber > candidate.rowNumber }.take(12)
                )
            }
            ?: firstRow?.takeIf { !isTitleOrDescriptionRow(it.cells) }
        detectDeterministicTemplate(ordered, headerRow)?.let { return it }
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
        val senderNameCandidates = rankedHeaderCandidates(headers, senderNameHeaders)
        val receiverNameCandidates = rankedHeaderCandidates(headers, receiverNameHeaders)
        val bodyCandidates = rankedHeaderCandidates(headers, bodyHeaders)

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
                    !isDirectionValue(value) && !isMessageFormatValue(value) && !isEncodedHexPayload(value)
            }.toDouble() / values.size
            if (ratio >= 0.45) column to ratio else null
        }.sortedByDescending { it.second }.map { it.first }

        // For fixed exports, the numeric endpoint is selected by role label plus observed
        // phone content; a preceding "Sender Name" column can never steal the phone role.
        val sender = senderCandidates.firstOrNull { phoneColumnCoverage(dataRows, it) >= 0.4 }
            ?: senderCandidates.firstOrNull()
            ?: phoneColumnsByContent.getOrNull(0)
        val receiver = receiverCandidates.firstOrNull { phoneColumnCoverage(dataRows, it) >= 0.4 }
            ?: receiverCandidates.firstOrNull()
            ?: phoneColumnsByContent.firstOrNull { it != sender }
        val usableBodyCandidates = bodyCandidates.filter { column ->
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            values.isNotEmpty() &&
                values.count { !isEncodedHexPayload(it) && !isMessageFormatValue(it) }.toDouble() / values.size >= 0.4
        }
        val body = usableBodyCandidates.firstOrNull()
            ?: textColumnsByContent.firstOrNull { it != sender && it != receiver }

        // Prefer the direction/folder column that agrees with which endpoint is missing.
        val rankedDirectionCandidates = directionByHeader.sortedWith(
            compareByDescending<Int> { directionConsistency(dataRows, it, sender, receiver) }
                .thenByDescending { directionCoverage(dataRows, it) }
                .thenByDescending { directionHeaderPriority(headers[it]) }
        )

        val dateScores = (0 until maxColumns).mapNotNull { column ->
            val header = headers.getOrNull(column).orEmpty()
            if (isNonMessageTimestampHeader(header)) return@mapNotNull null
            val headerPriority = dateHeaderPriority(header)
            val isReceiveHeader = matchesAny(header, receivedTimestampHeaders)
            val isSendHeader = matchesAny(header, sentTimestampHeaders)
            val hasDateHeader = headerPriority > 0 || isReceiveHeader || isSendHeader ||
                matchesAny(header, dateHeaders)
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            val validRatio = if (values.isEmpty()) 0.0 else
                values.count { isTimestampCell(it) }.toDouble() / values.size
            val timeOnlyRatio = if (values.isEmpty()) 0.0 else
                values.count(::isPureTimeCell).toDouble() / values.size
            // A "receive time" column containing only HH:mm:ss is not a message date.
            if ((hasDateHeader || validRatio >= 0.5) && !(timeOnlyRatio >= 0.5 && validRatio < 0.5)) {
                val explicitOffsetRatio = if (values.isEmpty()) 0.0 else
                    values.count(::hasExplicitUtcOffset).toDouble() / values.size
                val semanticHeaderPriority = when {
                    isReceiveHeader && validRatio >= 0.4 -> 165.0
                    isSendHeader && validRatio >= 0.4 -> 160.0
                    hasDateHeader -> 100.0
                    else -> 0.0
                }
                column to (semanticHeaderPriority + headerPriority + validRatio * 100.0 + explicitOffsetRatio * 50.0)
            } else null
        }.sortedByDescending { it.second }
        val dateCandidates = dateScores.map { it.first }
        val validDateColumns = dateCandidates.toSet()
        // Only complete timestamps participate in receive-vs-send owner disambiguation.
        val receivedCandidates = rankedHeaderCandidates(headers, receivedTimestampHeaders)
            .filter { it in validDateColumns }
        val sentCandidates = rankedHeaderCandidates(headers, sentTimestampHeaders)
            .filter { it in validDateColumns }
        val pureTimeCandidates = rankedHeaderCandidates(headers, timeHeaders)
            .filter { column ->
                !isNonMessageTimestampHeader(headers[column]) && pureTimeCoverage(dataRows, column) >= 0.5
            }
            .sortedByDescending { timeHeaderPriority(headers[it]) }
        val labRoleColumn = (0 until maxColumns).firstOrNull { column ->
            val header = headers.getOrNull(column).orEmpty().trim()
            if (header.isNotEmpty() && header != "-") return@firstOrNull false
            val values = dataRows.take(20).mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            values.isNotEmpty() && values.count { labDirectionKind(it) != null }.toDouble() / values.size >= 0.5
        }
        val labTemplate = receivedCandidates.isNotEmpty() && sentCandidates.isNotEmpty() &&
            sender != null && receiver != null && body != null && labRoleColumn != null
        // The laboratory export's authoritative event time is the sent timestamp.
        val date = if (labTemplate) sentCandidates.firstOrNull() else dateCandidates.firstOrNull()
        val dateContainsTime = date?.let { column ->
            val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
            values.isNotEmpty() && values.count(::isFullDateTimeCell).toDouble() / values.size >= 0.5
        } == true
        val time = pureTimeCandidates.firstOrNull()?.takeIf { it != date && !dateContainsTime }

        val peerPhone = peerPhoneCandidates.firstOrNull { phoneColumnCoverage(dataRows, it) >= 0.4 }
            ?: phoneColumnsByContent.firstOrNull()
            ?: peerPhoneCandidates.firstOrNull()
        val direction = rankedDirectionCandidates.firstOrNull() ?: labRoleColumn
        // Contact-name columns are meaningful only for a one-peer handset dump. In combined
        // chat/message exports, a generic "Name" column may be the conversation title.
        val peerName = if (peerPhone != null && direction != null) peerNameCandidates.firstOrNull() else null

        val usesPeerAndDirection = peerPhone != null && direction != null && body != null && date != null
        val usesDirectEndpoints = sender != null && receiver != null && body != null && date != null &&
            sender != receiver && sender != body && receiver != body &&
            time != sender && time != receiver && time != body

        val hasReceiveAndSendTimes = receivedCandidates.isNotEmpty() && sentCandidates.isNotEmpty()
        val missingDirectEndpointWithoutOwnerMarker = dataRows.any { row ->
            val senderValue = sender?.let { row.cells.getOrNull(it).orEmpty() }.orEmpty()
            val receiverValue = receiver?.let { row.cells.getOrNull(it).orEmpty() }.orEmpty()
            (senderValue.isBlank() || receiverValue.isBlank()) &&
                !isOwnerMarker(senderValue) && !isOwnerMarker(receiverValue)
        }
        // Direction or an explicit Owner marker identifies the local side without requiring
        // a handset number. A phone is only needed when an endpoint is blank and its side
        // cannot be determined from either signal.
        val ownerPhoneForDirection = usesDirectEndpoints &&
            missingDirectEndpointWithoutOwnerMarker && direction == null
        val ownerPhoneForTimestamp = hasReceiveAndSendTimes && !labTemplate
        val ownerRequired = ownerPhoneForDirection || ownerPhoneForTimestamp

        val mapping = when {
            // Explicit sender/receiver columns take precedence over an additional contact column.
            usesDirectEndpoints -> SmsColumnMapping(
                senderColumn = sender,
                receiverColumn = receiver,
                senderNameColumn = senderNameCandidates.firstOrNull(),
                receiverNameColumn = receiverNameCandidates.firstOrNull(),
                bodyColumn = body,
                dateColumn = date,
                timeColumn = time,
                directionColumn = direction,
                receivedTimestampColumn = receivedCandidates.firstOrNull()?.takeUnless { labTemplate },
                sentTimestampColumn = sentCandidates.firstOrNull()?.takeUnless { labTemplate },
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
                receivedTimestampColumn = receivedCandidates.firstOrNull()?.takeUnless { labTemplate },
                sentTimestampColumn = sentCandidates.firstOrNull()?.takeUnless { labTemplate },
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
            serviceCenterCandidates = serviceCenterCandidates,
            senderNameCandidates = senderNameCandidates,
            receiverNameCandidates = receiverNameCandidates
        )
    }

    /**
     * Exact matcher for the seven stable Yemeni export layouts. It uses normalized
     * header identity and (for the laboratory template) the first 20 data rows to
     * recognize the direction-role column whose header is blank or "-".
     */
    private fun detectDeterministicTemplate(
        ordered: List<SmsRawSpreadsheetRow>,
        headerRow: SmsRawSpreadsheetRow?
    ): SmsColumnDetection? {
        if (headerRow == null) return null
        val headers = headerRow.cells.map { it.trim() }
        fun exactIndex(vararg names: String): Int? {
            val accepted = names.map(::normalizeHeader).toSet()
            return headers.indexOfFirst { normalizeHeader(it) in accepted }.takeIf { it >= 0 }
        }
        val dataRows = ordered.filter { it.rowNumber > headerRow.rowNumber }.take(30)
        if (dataRows.isEmpty()) return null

        val backupNumber = exactIndex("Phone", "Phone Number")
        val backupName = exactIndex("Name", "Contact Name")
        val backupBody = exactIndex("Body", "Message", "Messages")
        val backupDate = exactIndex("Date", "Date Time", "Timestamp")
        val backupDirection = exactIndex("Type", "Direction")
        if (exactIndex("SNo", "S No", "Serial No") != null &&
            backupName != null && backupNumber != null && backupBody != null &&
            backupDate != null && backupDirection != null &&
            dataRows.count { directionKind(it.cells.getOrNull(backupDirection).orEmpty()) != null }
                .toDouble() / dataRows.size >= 0.5
        ) {
            val mapping = SmsColumnMapping(
                bodyColumn = backupBody,
                dateColumn = backupDate,
                peerPhoneColumn = backupNumber,
                directionColumn = backupDirection,
                peerNameColumn = backupName,
                ownerPhoneRequired = false
            )
            return SmsColumnDetection(
                headers = headers.withGenericEmptyHeaders(),
                hasHeaderRow = true,
                mapping = mapping,
                senderCandidates = emptyList(),
                receiverCandidates = emptyList(),
                bodyCandidates = listOf(backupBody),
                dateCandidates = listOf(backupDate),
                timeCandidates = emptyList(),
                peerPhoneCandidates = listOf(backupNumber),
                directionCandidates = listOf(backupDirection),
                peerNameCandidates = listOf(backupName),
                headerRowNumber = headerRow.rowNumber
            )
        }

        val labReceived = exactIndex("وقت الاستلام", "Received Time")
        val labReceiver = exactIndex("رقم المستقبل", "رقم المستلم", "Receiver Number")
        val labSender = exactIndex("المرسل", "Sender Number")
        val labStatus = exactIndex("الحالة", "Status")
        val labSent = exactIndex("وقت الإرسال", "وقت الارسال", "Sent Time")
        val labBody = exactIndex("الرسالة", "Message", "Messages")
        if (labReceived != null && labReceiver != null && labSender != null &&
            labStatus != null && labSent != null && labBody != null
        ) {
            val roleColumn = (0 until headers.size).firstOrNull { column ->
                val roleHeader = headers[column].trim()
                if (roleHeader.isNotEmpty() && roleHeader != "-") return@firstOrNull false
                val values = dataRows.take(20).mapNotNull {
                    it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty)
                }
                values.isNotEmpty() && values.count { labDirectionKind(it) != null }.toDouble() / values.size >= 0.5
            }
            if (roleColumn != null) {
                val mapping = SmsColumnMapping(
                    senderColumn = labSender,
                    receiverColumn = labReceiver,
                    bodyColumn = labBody,
                    dateColumn = labSent,
                    directionColumn = roleColumn,
                    ownerPhoneRequired = false
                )
                return SmsColumnDetection(
                    headers = headers.withGenericEmptyHeaders(),
                    hasHeaderRow = true,
                    mapping = mapping,
                    senderCandidates = listOf(labSender),
                    receiverCandidates = listOf(labReceiver),
                    bodyCandidates = listOf(labBody),
                    dateCandidates = listOf(labSent, labReceived),
                    timeCandidates = emptyList(),
                    directionCandidates = listOf(roleColumn),
                    headerRowNumber = headerRow.rowNumber,
                    receivedTimestampCandidates = listOf(labReceived),
                    sentTimestampCandidates = listOf(labSent),
                    requiresOwnerPhone = false,
                    requiresOwnerPhoneForDirection = false,
                    requiresOwnerPhoneForTimestampSelection = false
                )
            }
        }

        val sender = exactIndex("من")
        val receiver = exactIndex("إلى", "الى")
        val body = exactIndex("المضمون")
        val date = exactIndex("الختم الزمني-التاريخ", "الختم الزمني: التاريخ")
        val time = exactIndex("الختم الزمني-الوقت", "الختم الزمني: الوقت")
        if (exactIndex("#") == null || sender == null || receiver == null ||
            body == null || date == null
        ) return null

        val directionHeaderColumns = headers.mapIndexedNotNull { index, value ->
            index.takeIf {
                normalizeHeader(value) in setOf(
                    normalizeHeader("الاتجاه"), normalizeHeader("المجلد"),
                    "folder", "direction", "status", "type"
                )
            }
        }
        val contentDirectionColumns = (0 until headers.size).filter { column ->
            val values = dataRows.take(20).mapNotNull {
                it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty)
            }
            values.isNotEmpty() && values.count(::isDirectionValue).toDouble() / values.size >= 0.5
        }
        val directionCandidates = (directionHeaderColumns + contentDirectionColumns).distinct()
            .filter { column ->
                val values = dataRows.mapNotNull { it.cells.getOrNull(column)?.takeIf(String::isNotBlank) }
                values.isNotEmpty() && values.count(::isDirectionValue).toDouble() / values.size >= 0.5
            }
        val direction = directionCandidates.sortedWith(
            compareByDescending<Int> { directionConsistency(dataRows, it, sender, receiver) }
                .thenByDescending { directionHeaderPriority(headers[it]) }
                .thenByDescending { directionCoverage(dataRows, it) }
        ).firstOrNull()
        val hasUnknownUnmarkedEndpoint = dataRows.any { row ->
            val from = row.cells.getOrNull(sender).orEmpty()
            val to = row.cells.getOrNull(receiver).orEmpty()
            (from.isBlank() || to.isBlank()) && !isOwnerMarker(from) && !isOwnerMarker(to)
        }
        val ownerRequired = direction == null && hasUnknownUnmarkedEndpoint
        val senderName = rankedHeaderCandidates(headers, senderNameHeaders).firstOrNull()
        val receiverName = rankedHeaderCandidates(headers, receiverNameHeaders).firstOrNull()
        val messageId = rankedHeaderCandidates(headers, messageIdHeaders).firstOrNull()
        val serviceCenter = rankedHeaderCandidates(headers, serviceCenterHeaders).firstOrNull()
        val mapping = SmsColumnMapping(
            senderColumn = sender,
            receiverColumn = receiver,
            senderNameColumn = senderName,
            receiverNameColumn = receiverName,
            bodyColumn = body,
            dateColumn = date,
            timeColumn = time,
            directionColumn = direction,
            ownerPhoneRequired = ownerRequired,
            messageIdColumn = messageId,
            serviceCenterColumn = serviceCenter
        )
        return SmsColumnDetection(
            headers = headers.withGenericEmptyHeaders(),
            hasHeaderRow = true,
            mapping = mapping,
            senderCandidates = listOf(sender),
            receiverCandidates = listOf(receiver),
            bodyCandidates = listOf(body),
            dateCandidates = listOf(date),
            timeCandidates = listOfNotNull(time),
            directionCandidates = directionCandidates,
            headerRowNumber = headerRow.rowNumber,
            requiresOwnerPhone = ownerRequired,
            requiresOwnerPhoneForDirection = ownerRequired,
            messageIdCandidates = listOfNotNull(messageId),
            serviceCenterCandidates = listOfNotNull(serviceCenter),
            senderNameCandidates = listOfNotNull(senderName),
            receiverNameCandidates = listOfNotNull(receiverName)
        )
    }

    private fun List<String>.withGenericEmptyHeaders(): List<String> =
        mapIndexed { index, value -> value.ifBlank { "عمود ${index + 1}" } }

    internal fun isTitleOrDescriptionRow(cells: List<String>): Boolean {
        val populated = cells.map(String::trim).filter(String::isNotEmpty)
        if (populated.isEmpty()) return true
        val normalizedText = populated.joinToString(" ") { normalizeHeader(it) }
        val hasKnownHeader = (senderHeaders + receiverHeaders + bodyHeaders + dateHeaders +
            receivedTimestampHeaders + sentTimestampHeaders + peerPhoneHeaders + directionHeaders + timeHeaders)
            .any { normalizeHeader(it).let(normalizedText::contains) }
        if (hasKnownHeader) return false
        if (populated.size == 1) {
            val value = populated.single()
            if (looksLikePhoneCell(value) || isTimestampCell(value) || isDirectionValue(value)) return false
            return value.any(Char::isLetter)
        }
        return normalizedText.contains(normalizeHeader("رسائل فورية")) ||
            normalizedText.contains(normalizeHeader("دردشة")) ||
            normalizedText.contains("brief message export") ||
            normalizedText.contains(normalizeHeader("تقرير تفريغ"))
    }

    private fun isLikelyGenericSmsHeaderRow(
        candidate: SmsRawSpreadsheetRow,
        followingRows: List<SmsRawSpreadsheetRow>
    ): Boolean {
        val cells = candidate.cells.map(String::trim)
        val populated = cells.filter(String::isNotEmpty)
        if (populated.size < 3 || isTitleOrDescriptionRow(cells)) return false
        val headerTextCount = populated.count { value ->
            value.any(Char::isLetter) && !looksLikePhoneCell(value) && !isTimestampCell(value)
        }
        if (headerTextCount < 3 || followingRows.isEmpty()) return false
        val rowsWithPhones = followingRows.count { row -> row.cells.count(::looksLikePhoneCell) >= 1 }
        val rowsWithMessageText = followingRows.count { row ->
            row.cells.any { it.length >= 3 && it.any(Char::isLetter) && !isEncodedHexPayload(it) }
        }
        val rowsWithDates = followingRows.count { row -> row.cells.any(::isTimestampCell) }
        return rowsWithPhones > 0 && rowsWithMessageText > 0 && rowsWithDates > 0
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
            normalized.contains(normalizeHeader("الاتجاه")) -> 120
            normalized.contains(normalizeHeader("المجلد")) || normalized.contains("folder") -> 110
            normalized == "status" || normalized == normalizeHeader("الحالة") -> 100
            normalized == "type" -> 80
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

    private fun labDirectionKind(value: String): String? = when (normalizeHeader(value)) {
        "reciever", "receiver" -> "IN"
        "sender" -> "OUT"
        else -> null
    }

    private fun directionKind(value: String): String? {
        val normalized = normalizeHeader(value)
        return when (normalized) {
            "inbox", "incoming", "received", "receive", "reciever", "receiver", "in",
            normalizeHeader("وارد"), normalizeHeader("واردة"), normalizeHeader("وارده"),
            normalizeHeader("استلام") -> "IN"
            "outbox", "outgoing", "sent", "send", "sender", "out",
            normalizeHeader("صادر"), normalizeHeader("صادرة"), normalizeHeader("صادره"),
            normalizeHeader("إرسال"), normalizeHeader("ارسال") -> "OUT"
            else -> null
        }
    }

    private fun isDirectionValue(value: String): Boolean = directionKind(value) != null

    private fun isMessageFormatValue(value: String): Boolean {
        val normalized = normalizeHeader(value).replace("/", "")
        return normalized in setOf("sms", "mms", "im", "rcs", "smsmms")
    }

    private fun dateHeaderPriority(value: String): Int {
        val normalized = normalizeHeader(value)
        if (isNonMessageTimestampHeader(value)) return 0
        return when {
            // [مُضاف] Some Cellebrite exports put a complete date+time value in the
            // timestamp-time column. Prefer it over a date-only Excel serial column;
            // pure HH:mm:ss values are still filtered out by the data-based time-only guard.
            normalized.contains(normalizeHeader("الختم الزمني-الوقت")) ||
                normalized.contains("timestamptime") -> 175
            normalized.contains(normalizeHeader("الختم الزمني-التاريخ")) ||
                normalized.contains("timestampdate") -> 165
            normalized.contains(normalizeHeader("أرسل-التاريخ")) ||
                normalized.contains("datesend") -> 155
            normalized.contains(normalizeHeader("مقروءة-التاريخ")) ||
                normalized.contains("readdate") -> 150
            normalized.contains(normalizeHeader("وقت الاستلام")) -> 125
            normalized.contains(normalizeHeader("وقت الإرسال")) ||
                normalized.contains(normalizeHeader("وقت الارسال")) -> 120
            normalized.contains("datereceive") || normalized.contains("submittime") -> 120
            normalized.contains(normalizeHeader("تاريخ الرسالة")) -> 110
            normalized.contains(normalizeHeader("تاريخ ووقت الرسالة")) ||
                normalized.contains(normalizeHeader("التاريخ والوقت")) ||
                normalized == "datetime" || normalized == "date/time" -> 105
            normalized == "date" || normalized == normalizeHeader("التاريخ") -> 80
            normalized.contains(normalizeHeader("التاريخ")) || normalized.contains("timestamp") -> 70
            else -> 0
        }
    }

    private fun timeHeaderPriority(value: String): Int {
        val normalized = normalizeHeader(value)
        return when {
            normalized.contains(normalizeHeader("الختم الزمني-الوقت")) ||
                normalized.contains("timestamptime") -> 150
            normalized.contains(normalizeHeader("وقت الرسالة")) -> 110
            normalized.contains(normalizeHeader("وقت فقط")) -> 105
            normalized.contains(normalizeHeader("وقت الاستلام")) ||
                normalized.contains(normalizeHeader("وقت الارسال")) -> 90
            else -> 50
        }
    }

    private fun isNonMessageTimestampHeader(value: String): Boolean {
        val normalized = normalizeHeader(value)
        return normalized.contains(normalizeHeader("وقت البدء")) ||
            normalized.contains("starttime") ||
            normalized.contains(normalizeHeader("تاريخ البدء"))
    }

    private fun isFullDateTimeCell(value: String): Boolean {
        val normalized = ArabicNormalizer.normalizeDigitsToAscii(value)
            .replace(Regex("""\s*\(UTC[+-]\d{1,2}(?::?\d{2})?\)\s*$""", RegexOption.IGNORE_CASE), "")
        return Regex(
            """(?:\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4})\s+\d{1,2}:\d{2}""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(normalized)
    }

    private fun isEncodedHexPayload(value: String): Boolean {
        val compact = value.filterNot(Char::isWhitespace)
        return compact.length >= 16 && compact.length % 2 == 0 &&
            compact.any { it in 'a'..'f' || it in 'A'..'F' } &&
            compact.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    private fun pureTimeCoverage(rows: List<SmsRawSpreadsheetRow>, column: Int): Double {
        val values = rows.mapNotNull { it.cells.getOrNull(column)?.trim()?.takeIf(String::isNotEmpty) }
        if (values.isEmpty()) return 0.0
        return values.count(::isPureTimeCell).toDouble() / values.size
    }

    private fun isPureTimeCell(value: String): Boolean =
        Regex("""^\s*\d{1,2}:\d{2}(:\d{2})?\s*([AP]M|ص|م)?\s*(\(UTC[+-]\d{1,2}(:?\d{2})?\))?\s*$""", RegexOption.IGNORE_CASE)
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
