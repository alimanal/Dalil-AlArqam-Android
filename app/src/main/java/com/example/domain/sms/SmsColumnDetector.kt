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
    private val FULL_DATETIME_UTC_SUFFIX_REGEX =
        Regex("""\s*\(UTC[+-]\d{1,2}(?::?\d{2})?\)\s*$""", RegexOption.IGNORE_CASE)
    private val FULL_DATETIME_PATTERN_REGEX =
        Regex("""(?:\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4})\s+\d{1,2}:\d{2}""", RegexOption.IGNORE_CASE)
    private val PURE_TIME_PATTERN_REGEX =
        Regex("""^\s*\d{1,2}:\d{2}(:\d{2})?\s*([AP]M|ص|م)?\s*(\(UTC[+-]\d{1,2}(:?\d{2})?\))?\s*$""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_UTC_OFFSET_REGEX =
        Regex("""\(UTC[+-]\d{1,2}(?::?\d{2})?\)""", RegexOption.IGNORE_CASE)

    private val senderHeaders = listOf(
        "المرسل", "رقم المرسل", "رقم المتصل", "من",
        "sender", "sender from", "sender phone", "sender number", "from", "from number", "sends", "calling number",
        "originator", "originating address"
    )
    private val receiverHeaders = listOf(
        "المستقبل", "المستلم", "رقم المستقبل", "رقم المستلم", "الى", "إلى",
        "to", "to number", "receiver", "receiver phone", "recipient", "recipient phone", "destination", "receives", "called number"
    )
    private val bodyHeaders = listOf(
        "المضمون", "نص الرسالة", "محتوى الرسالة", "محتوى نص الرسالة", "الرسالة", "نص", "message data",
        "message body", "message text", "sms text", "message content", "message data", "messages", "message", "body", "content", "text"
    )
    private val dateHeaders = listOf(
        "الختم الزمني-التاريخ", "الختم الزمني-الوقت", "التاريخ", "التاريخ والوقت",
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
        "phone", "number", "mobile", "رقم الهاتف", "الهاتف", "phone number", "phone no",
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
        val boundedRows = ordered.filter { it.rowNumber in 1L..200L }
        // A title or near-match row can look semantic without being one of the seven schemas.
        // Keep searching within the bounded header window until a complete approved mapping fits.
        for (candidateHeader in boundedRows) {
            if (!isSmsHeaderRow(candidateHeader.cells)) continue
            detectDeterministicTemplate(ordered, candidateHeader)?.let { return it }
        }
        // Unknown schemas never enter the heuristic mapper.
        return SmsColumnDetection(
            headers = emptyList(), hasHeaderRow = false, mapping = null,
            senderCandidates = emptyList(), receiverCandidates = emptyList(),
            bodyCandidates = emptyList(), dateCandidates = emptyList(), timeCandidates = emptyList()
        )
    }

    /**
     * Exact matcher for the seven stable Yemeni export layouts. It uses normalized
     * header identity and (for the laboratory template) its unique trailing blank
     * column to recognize the direction-role column without an extended row scan.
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
        fun preferredIndex(vararg names: String): Int? {
            for (name in names) {
                val normalized = normalizeHeader(name)
                val index = headers.indexOfFirst { normalizeHeader(it) == normalized }
                if (index >= 0) return index
            }
            return null
        }
        val dataRows = ordered.filter { it.rowNumber > headerRow.rowNumber }.take(30)
        if (dataRows.isEmpty()) return null

        val backupNumber = exactIndex("Phone", "Phone Number", "Number", "Mobile", "Phone No")
        val backupName = exactIndex("Name", "Contact Name")
        val backupBody = exactIndex("Body", "Message", "Messages")
        val backupDate = exactIndex("Date", "Date Time", "Date/Time", "DateTime", "Timestamp")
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
        val labReceiver = exactIndex("رقم المستقبل", "رقم المستلم", "المستلم", "Receiver Number")
        val labSender = exactIndex("المرسل", "رقم المرسل", "Sender Number")
        val labStatus = exactIndex("الحالة", "Status")
        val labSent = exactIndex("وقت الإرسال", "وقت الارسال", "Sent Time")
        // Prefer explicit Arabic message text over a secondary Message Data field;
        // real exports may place an encoded/hex payload in the latter.
        val labBody = preferredIndex(
            "الرسالة", "نص الرسالة", "محتوى الرسالة", "Message", "Messages", "Message Data"
        )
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
            val statusDirectionCoverage = dataRows.take(5).let { rows ->
                if (rows.isEmpty()) 0.0 else rows.count {
                    directionKind(it.cells.getOrNull(labStatus).orEmpty()) != null
                }.toDouble() / rows.size
            }
            // The approved laboratory export has one final blank-headed role column directly
            // after its named Message field. Its position is part of this exact schema, so
            // preview can resolve it without reading 20 message rows just to observe values.
            val trailingBlankRoleColumns = (labBody + 1 until headers.size).filter { column ->
                headers[column].isBlank() || headers[column] == "-"
            }
            val structuralRoleColumn = trailingBlankRoleColumns.singleOrNull()
                ?.takeIf { it == headers.lastIndex }
            val resolvedDirectionColumn = roleColumn
                ?: labStatus.takeIf { statusDirectionCoverage >= 0.5 }
                ?: structuralRoleColumn
            val receivedValues = dataRows.mapNotNull {
                it.cells.getOrNull(labReceived)?.trim()?.takeIf(String::isNotEmpty)
            }
            val receivedIsFullTimestamp = receivedValues.isNotEmpty() &&
                receivedValues.count { isTimestampCell(it) && !isPureTimeCell(it) }
                    .toDouble() / receivedValues.size >= 0.5
            val receivedTimestampColumn = labReceived.takeIf { receivedIsFullTimestamp }
            if (resolvedDirectionColumn != null) {
                val mapping = SmsColumnMapping(
                    senderColumn = labSender,
                    receiverColumn = labReceiver,
                    bodyColumn = labBody,
                    dateColumn = labSent,
                    directionColumn = resolvedDirectionColumn,
                    ownerPhoneRequired = false
                )
                return SmsColumnDetection(
                    headers = headers.withGenericEmptyHeaders(),
                    hasHeaderRow = true,
                    mapping = mapping,
                    senderCandidates = listOf(labSender),
                    receiverCandidates = listOf(labReceiver),
                    bodyCandidates = listOf(labBody),
                    dateCandidates = listOfNotNull(labSent, receivedTimestampColumn),
                    timeCandidates = emptyList(),
                    directionCandidates = listOf(resolvedDirectionColumn),
                    headerRowNumber = headerRow.rowNumber,
                    receivedTimestampCandidates = listOfNotNull(receivedTimestampColumn),
                    sentTimestampCandidates = listOf(labSent),
                    requiresOwnerPhone = false,
                    requiresOwnerPhoneForDirection = false,
                    requiresOwnerPhoneForTimestampSelection = false
                )
            }
        }

        fun directDetection(
            sender: Int, receiver: Int, body: Int, date: Int,
            time: Int? = null, direction: Int? = null,
            receivedDate: Int? = null, sentDate: Int? = null,
            receivedTime: Int? = null, sentTime: Int? = null,
            messageId: Int? = null, serviceCenter: Int? = null
        ): SmsColumnDetection {
            val missingEndpointWithoutOwnerMarker = dataRows.any { row ->
                val from = row.cells.getOrNull(sender).orEmpty()
                val to = row.cells.getOrNull(receiver).orEmpty()
                (from.isBlank() || to.isBlank()) && !isOwnerMarker(from) && !isOwnerMarker(to)
            }
            val ownerForDirection = direction == null && missingEndpointWithoutOwnerMarker
            val ownerForTimestamp = direction == null && receivedDate != null && sentDate != null
            val mapping = SmsColumnMapping(
                senderColumn = sender, receiverColumn = receiver, bodyColumn = body,
                dateColumn = sentDate ?: date, timeColumn = time, directionColumn = direction,
                receivedTimestampColumn = receivedDate, sentTimestampColumn = sentDate,
                receivedTimeColumn = receivedTime, sentTimeColumn = sentTime,
                ownerPhoneRequired = ownerForDirection || ownerForTimestamp,
                messageIdColumn = messageId, serviceCenterColumn = serviceCenter
            )
            return SmsColumnDetection(
                headers = headers.withGenericEmptyHeaders(), hasHeaderRow = true, mapping = mapping,
                senderCandidates = listOf(sender), receiverCandidates = listOf(receiver),
                bodyCandidates = listOf(body), dateCandidates = listOfNotNull(sentDate, receivedDate, date).distinct(),
                timeCandidates = listOfNotNull(time), directionCandidates = listOfNotNull(direction),
                headerRowNumber = headerRow.rowNumber,
                receivedTimestampCandidates = listOfNotNull(receivedDate),
                sentTimestampCandidates = listOfNotNull(sentDate),
                requiresOwnerPhone = ownerForDirection || ownerForTimestamp,
                requiresOwnerPhoneForDirection = ownerForDirection,
                requiresOwnerPhoneForTimestampSelection = ownerForTimestamp,
                messageIdCandidates = listOfNotNull(messageId),
                serviceCenterCandidates = listOfNotNull(serviceCenter)
            )
        }

        // Template 3: compact Arabic direct-endpoint Instant Messages export.
        val arabicSender = exactIndex("من", "المرسل", "رقم المرسل", "Sender", "Sender From")
        val arabicReceiver = exactIndex("إلى", "الى", "المستقبل", "المستلم", "رقم المستلم", "Receiver", "Recipient")
        val arabicBody = exactIndex("المضمون", "الرسالة", "نص الرسالة", "Message", "Message Data")
        val arabicSentDate = exactIndex("أرسل-التاريخ", "أرسل التاريخ", "تاريخ الإرسال")
        val arabicReadDate = exactIndex("مقروءة-التاريخ", "مقروءة التاريخ", "تاريخ القراءة")
        val arabicSentTime = exactIndex("أرسل-الوقت", "أرسل الوقت", "وقت الإرسال")
        val arabicReadTime = exactIndex("مقروءة-الوقت", "مقروءة الوقت", "وقت القراءة")
        val arabicDate = exactIndex("الختم الزمني: التاريخ", "الختم الزمني-التاريخ", "التاريخ", "التاريخ والوقت", "Date", "Date Time", "Date/Time", "DateTime")
            ?: arabicSentDate ?: arabicReadDate
        val arabicTime = exactIndex("الختم الزمني: الوقت", "الختم الزمني-الوقت")
        val messageFormat = exactIndex("نوع الرسالة", "Message Type")
        val explicitDirection = exactIndex("الاتجاه", "Direction")
        val folder = exactIndex("المجلد", "Folder")
        fun resolveDirectDirection(sender: Int, receiver: Int): Int? =
            listOfNotNull(explicitDirection, folder).distinct()
                .filter { directionCoverage(dataRows, it) >= 0.5 }
                .sortedWith(
                    compareByDescending<Int> { directionConsistency(dataRows, it, sender, receiver) }
                        .thenByDescending { directionHeaderPriority(headers[it]) }
                        .thenByDescending { directionCoverage(dataRows, it) }
                )
                .firstOrNull()
        val chatNumber = exactIndex("دردشة #", "Chat #", "Chat Number")
        val hasApprovedCellebriteChatStructure =
            exactIndex("#") != null && chatNumber != null && arabicTime != null
        val hasApprovedCellebriteMessageStructure =
            arabicTime != null &&
                (explicitDirection != null || folder != null) &&
                (messageFormat != null || exactIndex("نوع الرسالة") != null) &&
                (exactIndex("#") != null || folder != null)
        val hasApprovedCellebriteStructure =
            hasApprovedCellebriteMessageStructure || hasApprovedCellebriteChatStructure

        if (arabicSender != null && arabicReceiver != null && arabicBody != null &&
            arabicDate != null && hasApprovedCellebriteStructure
        ) {
            // Approved Cellebrite chat/message templates share the same message-column mapping.
            // Their required structure is enforced above; extra conversation metadata is optional.
            return directDetection(
                arabicSender, arabicReceiver, arabicBody, arabicSentDate ?: arabicDate,
                time = arabicTime,
                direction = resolveDirectDirection(arabicSender, arabicReceiver),
                receivedDate = arabicReadDate,
                sentDate = arabicSentDate,
                receivedTime = arabicReadTime,
                sentTime = arabicSentTime
            )
        }

        // Template 6: Brief Message Export with separate sent and received timestamps.
        val sends = exactIndex("Sends")
        val receives = exactIndex("Receives")
        val dateSend = exactIndex("DateSend")
        val dateReceive = exactIndex("DateReceive")
        val messages = exactIndex("Messages")
        if (sends != null && receives != null && dateSend != null &&
            dateReceive != null && messages != null
        ) {
            return directDetection(sends, receives, messages, dateSend,
                receivedDate = dateReceive, sentDate = dateSend)
        }

        // Template 7: message-data export with stable source metadata identifiers.
        val serial = exactIndex("Index")
        val messageId = exactIndex("MsgId")
        val serviceCenter = exactIndex("ScNo")
        val calling = exactIndex("Calling Number")
        val called = exactIndex("Called Number")
        val submitTime = exactIndex("Submit Time")
        val messageData = exactIndex("Message Data")
        if (calling != null && called != null && submitTime != null && messageData != null) {
            return directDetection(calling, called, messageData, submitTime,
                messageId = messageId, serviceCenter = serviceCenter)
        }
        return null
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

    private val normalizedSmsSenderHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        senderHeaders.map(::normalizeHeader).filter(String::isNotBlank)
    }
    private val normalizedSmsReceiverHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        receiverHeaders.map(::normalizeHeader).filter(String::isNotBlank)
    }
    private val normalizedSmsPeerPhoneHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        peerPhoneHeaders.map(::normalizeHeader).filter(String::isNotBlank)
    }
    private val normalizedSmsDirectionHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        directionHeaders.map(::normalizeHeader).filter(String::isNotBlank)
    }
    private val normalizedSmsBodyHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        bodyHeaders.map(::normalizeHeader).filter(String::isNotBlank)
    }
    private val normalizedSmsDateHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        (dateHeaders + receivedTimestampHeaders + sentTimestampHeaders)
            .map(::normalizeHeader)
            .filter(String::isNotBlank)
    }
    private val normalizedSmsExactOnlyHeaders by lazy(LazyThreadSafetyMode.PUBLICATION) {
        setOf("من", "إلى", "الى", "to").map(::normalizeHeader).toSet()
    }

    private fun matchesNormalizedSmsHeader(value: String, keywords: List<String>): Boolean =
        keywords.any { key ->
            if (key.isBlank()) false
            else if (key in normalizedSmsExactOnlyHeaders) value == key
            else value == key || value.contains(key)
        }

    internal fun isSmsHeaderRow(cells: List<String>): Boolean {
        if (cells.isEmpty()) return false
        // Normalize the row once and reuse the pre-normalized template aliases. The
        // old path normalized every alias again for every cell of every data row.
        val values = cells.map(::normalizeHeader)
        val hasSender = values.any { matchesNormalizedSmsHeader(it, normalizedSmsSenderHeaders) }
        val hasReceiver = values.any { matchesNormalizedSmsHeader(it, normalizedSmsReceiverHeaders) }
        val hasPeerPhone = values.any { matchesNormalizedSmsHeader(it, normalizedSmsPeerPhoneHeaders) }
        val hasDirection = values.any { matchesNormalizedSmsHeader(it, normalizedSmsDirectionHeaders) }
        val hasBody = values.any { matchesNormalizedSmsHeader(it, normalizedSmsBodyHeaders) }
        val hasDate = values.any { matchesNormalizedSmsHeader(it, normalizedSmsDateHeaders) }
        return hasBody && hasDate && ((hasSender && hasReceiver) || (hasPeerPhone && hasDirection))
    }

    fun isRepeatedHeaderRow(cells: List<String>): Boolean = isSmsHeaderRow(cells)

    /**
     * Import-time fast path: a repeated header must repeat one of the mapped endpoint
     * column labels. Ordinary phone values therefore avoid the full multi-keyword
     * header classifier on every SMS row.
     */
    fun isRepeatedHeaderRow(cells: List<String>, mapping: SmsColumnMapping): Boolean {
        val endpointColumns = listOfNotNull(
            mapping.peerPhoneColumn,
            mapping.senderColumn,
            mapping.receiverColumn
        )
        val hasMappedEndpointHeader = endpointColumns.any { column ->
            isMappedEndpointHeader(cells.getOrNull(column).orEmpty())
        }
        return hasMappedEndpointHeader && isSmsHeaderRow(cells)
    }

    private val normalizedEndpointHeaderLabels by lazy(LazyThreadSafetyMode.PUBLICATION) {
        (senderHeaders + receiverHeaders + peerPhoneHeaders)
            .map(::normalizeHeader)
            .filter(String::isNotBlank)
            .toSet()
    }

    private fun isMappedEndpointHeader(value: String): Boolean {
        if (value.isBlank() || value.length > 64) return false
        return normalizeHeader(value) in normalizedEndpointHeaderLabels
    }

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

    private val HEADER_SEPARATOR_REGEX = Regex("""[^\p{L}\p{N}]+""")
    private val HEADER_WHITESPACE_REGEX = Regex("""\s+""")

    private fun normalizeHeader(value: String): String =
        ArabicNormalizer.normalize(ArabicNormalizer.normalizeDigitsToAscii(value))
            .lowercase(Locale.ROOT)
            .replace(HEADER_SEPARATOR_REGEX, " ")
            .replace(HEADER_WHITESPACE_REGEX, " ")
            .trim()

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
        val populated = rows.count { !it.cells.getOrNull(column).orEmpty().isBlank() }
        return if (populated == 0) 0.0 else recognized.toDouble() / populated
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
            normalizeHeader("مستلمة"), normalizeHeader("مستلمه"), normalizeHeader("استلام") -> "IN"
            "outbox", "outgoing", "sent", "send", "sender", "out",
            normalizeHeader("صادر"), normalizeHeader("صادرة"), normalizeHeader("صادره"),
            normalizeHeader("مرسلة"), normalizeHeader("مرسله"),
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
.replace(FULL_DATETIME_UTC_SUFFIX_REGEX, "")
        return FULL_DATETIME_PATTERN_REGEX.containsMatchIn(normalized)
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
        PURE_TIME_PATTERN_REGEX.matches(ArabicNormalizer.normalizeDigitsToAscii(value))

    private fun hasExplicitUtcOffset(value: String): Boolean =
        EXPLICIT_UTC_OFFSET_REGEX.containsMatchIn(value)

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
