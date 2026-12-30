package com.example.domain.sms

import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.importer.PhoneCellValueExtractor
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone

data class SmsColumnMapping(
    val senderColumn: Int? = null,
    val receiverColumn: Int? = null,
    val bodyColumn: Int,
    val dateColumn: Int,
    val timeColumn: Int? = null,
    val peerPhoneColumn: Int? = null,
    val directionColumn: Int? = null,
    val peerNameColumn: Int? = null,
    val ownerPhone: String? = null,
    val ownerName: String? = null,
    val receivedTimestampColumn: Int? = null,
    val sentTimestampColumn: Int? = null,
    val receivedTimeColumn: Int? = null,
    val sentTimeColumn: Int? = null,
    val ownerPhoneRequired: Boolean = false,
    val messageIdColumn: Int? = null,
    val serviceCenterColumn: Int? = null,
    val senderNameColumn: Int? = null,
    val receiverNameColumn: Int? = null
) {
    /** Normalized once per immutable sheet mapping, not once per imported row. */
    internal val normalizedOwnerPhone by lazy(LazyThreadSafetyMode.NONE) {
        PhoneNormalizer.normalize(ownerPhone.orEmpty(), "YE")
    }

    init {
        val direct = senderColumn != null && receiverColumn != null
        val handsetDump = peerPhoneColumn != null && directionColumn != null
        require(direct || handsetDump) { "حدد طرفي الرسالة أو رقم الطرف الآخر والاتجاه ورقم صاحب الهاتف." }
        require(listOfNotNull(senderColumn, receiverColumn, senderNameColumn, receiverNameColumn, bodyColumn, dateColumn, timeColumn, peerPhoneColumn, directionColumn, peerNameColumn, receivedTimestampColumn, sentTimestampColumn, receivedTimeColumn, sentTimeColumn, messageIdColumn, serviceCenterColumn).all { it >= 0 })
    }
}

data class SmsRawSpreadsheetRow(
    val sheetName: String,
    val rowNumber: Long,
    val cells: List<String>
)

data class SmsRowImportResult(
    val message: SmsMessageEntity?,
    val excluded: Boolean,
    val needsReview: Boolean,
    val reason: String?,
    val error: String? = null
)

/**
 * Converts mapped spreadsheet rows into archive messages. It never deduplicates rows:
 * identical messages on different source rows remain distinct archive records.
 */
object SmsImportPipeline {

    fun mapRow(
        row: SmsRawSpreadsheetRow,
        mapping: SmsColumnMapping,
        archiveId: Long,
        sourceFileId: Long,
        importedAt: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        filterSettings: SmsImportFilter.Settings = SmsImportFilter.Settings()
    ): SmsRowImportResult {
        fun cell(index: Int): String = row.cells.getOrNull(index).orEmpty()
            .replace("\u0000", "")
            .trim()

        val body = cleanMessageBody(cell(mapping.bodyColumn))
        if (body.isBlank()) return SmsRowImportResult(null, false, false, "EMPTY_BODY", "مضمون الرسالة فارغ في الصف " + row.rowNumber + ".")
        fun extractOnePhone(raw: String): String? =
            PhoneCellValueExtractor.extractDistinctValid(raw, "YE").singleOrNull()
        val ownerRaw = mapping.ownerPhone.orEmpty().trim()
        val ownerLabel = mapping.ownerName.orEmpty().trim().ifBlank { "صاحب الهاتف غير محدد" }
        val ownerPhone = mapping.normalizedOwnerPhone
        val ownerHasVerifiedPhone = ownerPhone.isValid
        val ownerEndpoint = if (ownerHasVerifiedPhone) ownerRaw else ownerLabel
        var inferredPeerName = ""
        var senderNameRaw = ""
        var receiverNameRaw = ""
        fun endpointMatchesOwner(raw: String): Boolean {
            if (!ownerHasVerifiedPhone) return false
            val peer = extractOnePhone(raw) ?: return false
            val normalized = PhoneNormalizer.normalize(peer, "YE")
            return normalized.isValid && normalized.normalizedPhone == ownerPhone.normalizedPhone
        }
        fun resolveEndpoint(raw: String): String {
            if (isOwnerMarker(raw)) return ownerEndpoint
            return extractOnePhone(raw) ?: raw.trim()
        }
        fun directionKind(raw: String): String? {
            val normalized = ArabicNormalizer.normalize(raw).lowercase(Locale.ROOT)
                .replace(DIRECTION_SEPARATOR_REGEX, "")
            return when (normalized) {
                "inbox", "incoming", "received", "receive", "reciever", "receiver", "in", "وارد", "واردة", "وارده", "مستلمة", "مستلمه", "استلام" -> "IN"
                "sent", "outbox", "outgoing", "send", "sender", "out", "صادر", "صادرة", "صادره", "مرسلة", "مرسله", "ارسال" -> "OUT"
                else -> null
            }
        }

        val sender: String
        val receiver: String
        var unknownOwnerIsSender = false
        var unknownOwnerIsReceiver = false
        var peerIsSenderForUnknownOwner: Boolean? = null
        var unverifiedPeerAddress: String? = null
        var unverifiedPeerIsSender = false
        var unverifiedPeerIsReceiver = false
        var rowDirection: String? = null
        if (mapping.peerPhoneColumn != null && mapping.directionColumn != null) {
            val peerCell = cell(mapping.peerPhoneColumn)
            inferredPeerName = mapping.peerNameColumn?.let(::cell).orEmpty().ifBlank { extractEmbeddedName(peerCell) }
            val direction = directionKind(cell(mapping.directionColumn))
                ?: return SmsRowImportResult(null, false, false, "UNKNOWN_DIRECTION", "قيمة اتجاه الرسالة غير معروفة: " + cell(mapping.directionColumn))
            rowDirection = direction
            val peerRaw = extractOnePhone(peerCell)
            val peerEndpoint = peerRaw ?: peerCell.trim().takeIf {
                it.isNotBlank() && !isOwnerMarker(it)
            } ?: return SmsRowImportResult(
                null, false, false, "INVALID_PEER_PHONE",
                "لا يوجد رقم أو معرّف طرف صالح في عمود Phone."
            )
            if (peerRaw == null) {
                // Preserve short codes and alpha sender IDs as unverified endpoints.
                // Keep them in the ordinary filter/decision path first, then store them
                // as REVIEW so carrier/advertising exclusions are not bypassed.
                unverifiedPeerAddress = normalizeUnverifiedPeerAddress(peerEndpoint)
                if (unverifiedPeerAddress.isNullOrBlank()) {
                    return SmsRowImportResult(
                        null, false, false, "INVALID_PEER_PHONE",
                        "تعذر حفظ معرّف الطرف غير الهاتفي."
                    )
                }
                unverifiedPeerIsSender = direction == "IN"
                unverifiedPeerIsReceiver = direction == "OUT"
            }
            when (direction) {
                "IN" -> {
                    sender = peerEndpoint
                    receiver = ownerEndpoint
                    unknownOwnerIsReceiver = !ownerHasVerifiedPhone
                    peerIsSenderForUnknownOwner = true
                    senderNameRaw = inferredPeerName
                }
                "OUT" -> {
                    sender = ownerEndpoint
                    receiver = peerEndpoint
                    unknownOwnerIsSender = !ownerHasVerifiedPhone
                    peerIsSenderForUnknownOwner = false
                    receiverNameRaw = inferredPeerName
                }
                else -> return SmsRowImportResult(null, false, false, "UNKNOWN_MESSAGE_DIRECTION", "قيمة اتجاه الرسالة غير معروفة؛ لم يتم تخمين اتجاهها.")
            }
        } else {
            val senderCell = mapping.senderColumn?.let(::cell).orEmpty()
            val receiverCell = mapping.receiverColumn?.let(::cell).orEmpty()
            senderNameRaw = mapping.senderNameColumn?.let(::cell).orEmpty().ifBlank { extractEmbeddedName(senderCell) }
            receiverNameRaw = mapping.receiverNameColumn?.let(::cell).orEmpty().ifBlank { extractEmbeddedName(receiverCell) }
            val senderIsOwner = isOwnerMarker(senderCell) || endpointMatchesOwner(senderCell)
            val receiverIsOwner = isOwnerMarker(receiverCell) || endpointMatchesOwner(receiverCell)
            inferredPeerName = when {
                senderIsOwner && !receiverIsOwner -> extractEmbeddedName(receiverCell)
                receiverIsOwner && !senderIsOwner -> extractEmbeddedName(senderCell)
                else -> extractEmbeddedName(receiverCell).ifBlank { extractEmbeddedName(senderCell) }
            }
            // Preserve service IDs until the filter has had a chance to exclude carrier messages.
            var resolvedSender = resolveEndpoint(senderCell)
            var resolvedReceiver = resolveEndpoint(receiverCell)
            val direction = mapping.directionColumn?.let { directionKind(cell(it)) }
            rowDirection = direction ?: when {
                senderIsOwner -> "OUT"
                receiverIsOwner -> "IN"
                senderCell.isBlank() && receiverCell.isNotBlank() -> "OUT"
                receiverCell.isBlank() && senderCell.isNotBlank() -> "IN"
                else -> null
            }
            if (ownerHasVerifiedPhone) {
                // When owner number is known, retain the existing endpoint resolution rules.
                val senderMissing = senderCell.isBlank() || isOwnerMarker(senderCell)
                val receiverMissing = receiverCell.isBlank() || isOwnerMarker(receiverCell)
                when {
                    senderMissing && !receiverMissing -> {
                        resolvedSender = ownerRaw
                        senderNameRaw = mapping.senderNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                    }
                    receiverMissing && !senderMissing -> {
                        resolvedReceiver = ownerRaw
                        receiverNameRaw = mapping.receiverNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                    }
                    else -> {
                        if (resolvedReceiver.isBlank() && direction == "IN") {
                            resolvedReceiver = ownerRaw
                            receiverNameRaw = mapping.receiverNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                        }
                        if (resolvedSender.isBlank() && direction == "OUT") {
                            resolvedSender = ownerRaw
                            senderNameRaw = mapping.senderNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                        }
                    }
                }
            } else {
                // Only a missing endpoint can safely be attributed to the owner by name.
                val senderMissing = senderCell.isBlank() || isOwnerMarker(senderCell)
                val receiverMissing = receiverCell.isBlank() || isOwnerMarker(receiverCell)
                when {
                    // [مُضاف] An explicit Cellebrite owner marker is authoritative even when
                    // the export has no separate direction column.
                    isOwnerMarker(senderCell) && !receiverMissing -> {
                        resolvedSender = ownerLabel
                        senderNameRaw = mapping.senderNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                        unknownOwnerIsSender = true
                        peerIsSenderForUnknownOwner = false
                    }
                    isOwnerMarker(receiverCell) && !senderMissing -> {
                        resolvedReceiver = ownerLabel
                        receiverNameRaw = mapping.receiverNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                        unknownOwnerIsReceiver = true
                        peerIsSenderForUnknownOwner = true
                    }
                    senderMissing && !receiverMissing && direction == "OUT" -> {
                        resolvedSender = ownerLabel
                        senderNameRaw = mapping.senderNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                        unknownOwnerIsSender = true
                        peerIsSenderForUnknownOwner = false
                    }
                    receiverMissing && !senderMissing && direction == "IN" -> {
                        resolvedReceiver = ownerLabel
                        receiverNameRaw = mapping.receiverNameColumn?.let(::cell).orEmpty().ifBlank { mapping.ownerName.orEmpty().trim() }
                        unknownOwnerIsReceiver = true
                        peerIsSenderForUnknownOwner = true
                    }
                    else -> Unit
                }
            }
            val mappedPeerName = when {
                senderIsOwner && !receiverIsOwner ->
                    receiverNameRaw.ifBlank { extractEmbeddedName(receiverCell) }
                receiverIsOwner && !senderIsOwner ->
                    senderNameRaw.ifBlank { extractEmbeddedName(senderCell) }
                direction == "IN" ->
                    senderNameRaw
                direction == "OUT" ->
                    receiverNameRaw
                else -> ""
            }
            if (mappedPeerName.isNotBlank()) inferredPeerName = mappedPeerName

            // Preserve Cellebrite alpha sender IDs and short codes in REVIEW. The other
            // endpoint is the handset owner when direction identifies the empty side.
            val peerCell = when (rowDirection) {
                "IN" -> senderCell.takeUnless { senderIsOwner }
                "OUT" -> receiverCell.takeUnless { receiverIsOwner }
                else -> null
            }.orEmpty()
            if (peerCell.isNotBlank() && extractOnePhone(peerCell) == null &&
                isReviewableUnverifiedEndpoint(peerCell)
            ) {
                unverifiedPeerAddress = normalizeUnverifiedPeerAddress(peerCell)
                unverifiedPeerIsSender = rowDirection == "IN"
                unverifiedPeerIsReceiver = rowDirection == "OUT"
            }
            sender = resolvedSender
            receiver = resolvedReceiver
        }
        if (sender.isBlank() || receiver.isBlank()) return SmsRowImportResult(null, false, false, "MISSING_ENDPOINT", "رقم المرسل أو المستقبل مفقود في الصف " + row.rowNumber + ".")
        val senderPhone = PhoneNormalizer.normalize(sender, "YE")
        val receiverPhone = PhoneNormalizer.normalize(receiver, "YE")
        val hasUnknownOwnerEndpoint = unknownOwnerIsSender || unknownOwnerIsReceiver
        val senderTokenForFilter = SmsImportFilter.normalizedSenderToken(sender)
        val normalizedBodyForFilter = SmsImportFilter.normalizedBodyForFiltering(body)
        val filterMessage = SmsImportFilter.Message(sender, receiver, body)
        val decision = when {
            unverifiedPeerAddress != null -> SmsImportFilter.classifyUnverifiedEndpointNormalized(
                message = filterMessage,
                senderToken = senderTokenForFilter,
                normalizedBody = normalizedBodyForFilter,
                settings = filterSettings
            )
            hasUnknownOwnerEndpoint && peerIsSenderForUnknownOwner != null -> {
                val peerPhone = if (peerIsSenderForUnknownOwner == true) senderPhone else receiverPhone
                val peerToken = if (peerIsSenderForUnknownOwner == true) senderTokenForFilter else ""
                SmsImportFilter.classifyWithUnknownOwnerNormalized(
                    peer = peerPhone,
                    peerIsSender = peerIsSenderForUnknownOwner == true,
                    senderToken = peerToken,
                    normalizedBody = normalizedBodyForFilter,
                    settings = filterSettings
                )
            }
            else -> SmsImportFilter.classifyNormalized(
                message = filterMessage,
                senderPhone = senderPhone,
                receiverPhone = receiverPhone,
                senderToken = senderTokenForFilter,
                normalizedBody = normalizedBodyForFilter,
                settings = filterSettings
            )
        }
        if (!decision.shouldImport) {
            return SmsRowImportResult(
                null, true, decision.decision == SmsImportFilter.Decision.REVIEW,
                decision.reason.name, decision.explanation
            )
        }
        if ((!senderPhone.isValid && !unknownOwnerIsSender && !unverifiedPeerIsSender) ||
            (!receiverPhone.isValid && !unknownOwnerIsReceiver && !unverifiedPeerIsReceiver)
        ) {
            return SmsRowImportResult(
                null, false, decision.decision == SmsImportFilter.Decision.REVIEW,
                "INVALID_PHONE",
                "رقم جهة الاتصال غير صالح: " + (if (!senderPhone.isValid && !unknownOwnerIsSender) sender else receiver) + "."
            )
        }

        val internationalCountries = listOfNotNull(senderPhone.takeIf { it.isValid }, receiverPhone.takeIf { it.isValid })
            .filter { it.isInternational }
            .map { it.countryName }
            .filter(String::isNotBlank)
            .distinct()
        val storedDecisionReason = buildString {
            append(decision.reason.name)
            if (internationalCountries.isNotEmpty()) {
                append(" • الدولة: ")
                append(internationalCountries.joinToString("، "))
            }
            if (unverifiedPeerAddress != null) {
                append(" • UNVERIFIED_PEER_ADDRESS")
            }
        }

        var timestampNeedsReview = false
        val mainTimestamp = mapping.dateColumn to mapping.timeColumn
        val receivedTimestamp = mapping.receivedTimestampColumn to
            (mapping.receivedTimeColumn ?: mapping.timeColumn)
        val sentTimestamp = mapping.sentTimestampColumn to
            (mapping.sentTimeColumn ?: mapping.timeColumn)
        val timestampCandidates = when (rowDirection) {
            "IN" -> listOf(receivedTimestamp, mainTimestamp, sentTimestamp)
            "OUT" -> listOf(sentTimestamp, mainTimestamp, receivedTimestamp)
            else -> {
                if (mapping.receivedTimestampColumn != null && mapping.sentTimestampColumn != null) {
                    timestampNeedsReview = true
                }
                listOf(mainTimestamp, receivedTimestamp, sentTimestamp)
            }
        }.distinct().filter { it.first != null }

        var timestamp: Long? = null
        var selectedDateValue = ""
        for ((dateColumn, timeColumn) in timestampCandidates) {
            val candidateDate = dateColumn?.let(::cell).orEmpty()
            if (candidateDate.isBlank()) continue
            selectedDateValue = candidateDate
            timestamp = SmsDateTimeParser.parseTimestamp(
                dateValue = candidateDate,
                timeValue = timeColumn?.let(::cell).orEmpty(),
                timeZone = timeZone
            )
            if (timestamp != null) break
        }
        if (timestamp == null) {
            return SmsRowImportResult(
                null,
                false,
                decision.decision == SmsImportFilter.Decision.REVIEW || timestampNeedsReview,
                "INVALID_TIMESTAMP",
                "تاريخ غير صالح: " + selectedDateValue.take(80) + "."
            )
        }

        return SmsRowImportResult(
            message = SmsMessageEntity(
                archiveId = archiveId,
                sourceFileId = sourceFileId,
                sheetName = row.sheetName,
                rowNumber = row.rowNumber,
                senderRaw = sender,
                receiverRaw = receiver,
                senderNameRaw = senderNameRaw,
                receiverNameRaw = receiverNameRaw,
                senderNormalized = unverifiedPeerAddress.takeIf { unverifiedPeerIsSender }
                    ?: senderPhone.normalizedPhone.takeIf { senderPhone.isValid }.orEmpty(),
                receiverNormalized = unverifiedPeerAddress.takeIf { unverifiedPeerIsReceiver }
                    ?: receiverPhone.normalizedPhone.takeIf { receiverPhone.isValid }.orEmpty(),
                body = body,
                timestampMs = timestamp,
                importDecision = if (
                    unverifiedPeerAddress != null || decision.decision == SmsImportFilter.Decision.REVIEW || timestampNeedsReview
                ) "REVIEW" else decision.decision.name,
                decisionReason = storedDecisionReason,
                importedAt = importedAt,
                peerNameRaw = mapping.peerNameColumn?.let(::cell).orEmpty().ifBlank { inferredPeerName },
                messageIdRaw = mapping.messageIdColumn?.let(::cell).orEmpty(),
                serviceCenterRaw = mapping.serviceCenterColumn?.let(::cell).orEmpty()
            ),
            excluded = false,
            needsReview = unverifiedPeerAddress != null ||
                decision.decision == SmsImportFilter.Decision.REVIEW || timestampNeedsReview,
            reason = if (unverifiedPeerAddress != null) "UNVERIFIED_PEER_ADDRESS" else decision.reason.name
        )
    }

    /**
     * Stable, non-phone endpoint key. The raw source value remains in senderRaw/receiverRaw;
     * the prefix keeps opaque sender IDs distinct from E.164 phone numbers for deduplication.
     */
    private fun isReviewableUnverifiedEndpoint(raw: String): Boolean {
        val normalized = ArabicNormalizer.normalizeDigitsToAscii(raw).trim()
        if (normalized.isBlank() || normalized.length > 120) return false
        if (normalized.any(Char::isLetter)) return true
        val digits = normalized.filter(Char::isDigit)
        return digits.length in 3..8
    }

    private fun normalizeUnverifiedPeerAddress(raw: String): String {
        val normalized = ArabicNormalizer.normalizeDigitsToAscii(raw)
            .replace("\u0000", "")
            .lowercase(Locale.ROOT)
            .replace(COLLAPSE_WHITESPACE_REGEX, " ")
            .trim()
            .take(256)
        return normalized.takeIf(String::isNotBlank)?.let { "raw:$it" }.orEmpty()
    }

    private val DIRECTION_SEPARATOR_REGEX = Regex("""[\s_\-]+""")
    private val DATE_OFFSET_SUFFIX_REGEX = Regex("""\s*\(UTC[+-]\d{1,2}(?::?\d{2})?\)\s*$""", RegexOption.IGNORE_CASE)
    private val WEEKDAY_PREFIX_REGEX = Regex("""^\s*[\p{L}]+\s+""")
    private val AT_SEPARATOR_REGEX = Regex("""\s+at\s+""", RegexOption.IGNORE_CASE)
    private val UTC_OFFSET_REGEX = Regex(
        """\(UTC([+-])(\d{1,2})(?::?(\d{2}))?\)""",
        RegexOption.IGNORE_CASE
    )
    private val EMBEDDED_PHONE_REGEX = Regex(
        """(?<![\p{L}\p{N}])\+?[0-9][0-9\s().,/-]*[0-9](?![\p{L}\p{N}])"""
    )
    private val PHONE_LABEL_REGEX = Regex(
        """(?iu)\b(?:رقم|هاتف|phone|number|mobile)\b"""
    )
    private val EMBEDDED_NAME_PUNCTUATION_REGEX = Regex("""[|,;:()\[\]{}]+""")
    private val COLLAPSE_WHITESPACE_REGEX = Regex("""\s+""")
    private val TIME_FRACTION_PATTERNS = listOf("H:mm:ss", "H:mm", "h:mm:ss a", "hh:mm:ss a", "h:mm a", "hh:mm a")
    private val ALL_DATE_PATTERNS: List<String> by lazy { (DATE_AND_TIME_PATTERNS + DATE_ONLY_OR_TIME_PATTERNS).distinct() }
    private val DATE_FORMATTERS: ThreadLocal<Map<String, SimpleDateFormat>> =
        object : ThreadLocal<Map<String, SimpleDateFormat>>() {
            override fun initialValue(): Map<String, SimpleDateFormat> =
                ALL_DATE_PATTERNS.associateWith { pattern ->
                    SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
                }
        }
    private val TIME_FORMATTERS: ThreadLocal<Map<String, SimpleDateFormat>> =
        object : ThreadLocal<Map<String, SimpleDateFormat>>() {
            override fun initialValue(): Map<String, SimpleDateFormat> =
                TIME_FRACTION_PATTERNS.associateWith { pattern ->
                    SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
                }
        }

    private fun dateFormatter(pattern: String, zone: TimeZone): SimpleDateFormat =
        requireNotNull(DATE_FORMATTERS.get()).getValue(pattern).apply { timeZone = zone }

    private fun timeFormatter(pattern: String): SimpleDateFormat =
        requireNotNull(TIME_FORMATTERS.get()).getValue(pattern)

    private data class TimestampCacheKey(
        val dateValue: String,
        val timeValue: String,
        val timeZoneId: String,
        val rawOffset: Int
    )

    // A workbook commonly repeats one exported timestamp across thousands of rows.
    // Keep a small per-producer cache: this avoids repeating regex normalization and
    // SimpleDateFormat parsing without introducing cross-thread contention or unbounded memory.
    private val parsedTimestampCache = ThreadLocal.withInitial {
        LinkedHashMap<TimestampCacheKey, Long>(128, 0.75f, true)
    }

    fun parseTimestamp(
        dateValue: String,
        timeValue: String = "",
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? = SmsDateTimeParser.parseTimestamp(dateValue, timeValue, timeZone)

    private fun parseTimestampUncached(
        dateValue: String,
        timeValue: String,
        effectiveTimeZone: TimeZone
    ): Long? {
        val offsetSuffix = DATE_OFFSET_SUFFIX_REGEX
        var date = ArabicNormalizer.normalizeDigitsToAscii(dateValue.trim())
        date = date.replace(offsetSuffix, "").trim()
        if (date.isEmpty()) return null
        // SMS Backup: "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص".
        date = date.replace(WEEKDAY_PREFIX_REGEX, "")
        date = date.replace(AT_SEPARATOR_REGEX, " ").trim()
        date = normalizeArabicTime(date)
        val time = normalizeArabicTime(
            ArabicNormalizer.normalizeDigitsToAscii(timeValue.trim().replace(offsetSuffix, "").trim())
        )

        // Excel's 1900 date system stores dates as day fractions. The 1899-12-30
        // epoch accounts for Excel's historical leap-year compatibility behavior.
        // Text timestamps are the common case. Avoid throwing/catching a
        // NumberFormatException on every row just to discover an ISO/DMY date is not
        // an Excel serial. Excel's serial representation contains only digits and
        // at most one decimal point.
        val isExcelSerialText = date.isNotEmpty() &&
            date.count { it == '.' } <= 1 &&
            date.all { it in '0'..'9' || it == '.' }
        val serial = if (isExcelSerialText) date.toDoubleOrNull() else null
        if (serial != null && serial in 1.0..2_958_465.0) {
            val excelUtcMillis = ((serial - 25_569.0) * MILLIS_PER_DAY).toLong()
            // Excel serials have no zone. Interpret them in the export/device zone so
            // their wall-clock time matches the textual timestamps in the same workbook.
            val millis = excelUtcMillis - effectiveTimeZone.getOffset(excelUtcMillis)
            val embeddedTime = serial % 1.0
            // A serial with a fractional day already contains its time. Several export
            // templates label a second full date-time string as the adjacent "time" field.
            if (embeddedTime > 0.0000001) return millis
            if (time.isBlank()) return millis
            parseCompleteDateTime(time, effectiveTimeZone)?.let { return it }
            val explicitTime = parseTimeFraction(time) ?: return null
            return millis + explicitTime
        }

        val combined = if (time.isBlank()) date else "$date $time"
        val patterns = if (time.isBlank()) DATE_ONLY_OR_TIME_PATTERNS else DATE_AND_TIME_PATTERNS
        for (pattern in patterns) {
            val formatter = dateFormatter(pattern, effectiveTimeZone)
            val position = ParsePosition(0)
            val parsed = formatter.parse(combined, position)
            if (parsed != null && position.index == combined.length) return parsed.time
        }
        return null
    }

    private fun normalizeArabicTime(value: String): String =
        value.replace("صباحا", "AM").replace("صباحًا", "AM")
            .replace("مساء", "PM").replace("مساءً", "PM")
            .replace("ص", "AM").replace("م", "PM").trim()

    private fun explicitUtcOffsetTimeZone(value: String): TimeZone? {
        val match = UTC_OFFSET_REGEX.find(value) ?: return null
        val hours = match.groupValues[2].toIntOrNull() ?: return null
        val minutes = match.groupValues[3].takeIf(String::isNotBlank)?.toIntOrNull() ?: 0
        if (hours > 14 || minutes > 59) return null
        val sign = match.groupValues[1]
        val zoneId = "GMT$sign${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
        return TimeZone.getTimeZone(zoneId)
    }

    private fun parseCompleteDateTime(value: String, timeZone: TimeZone): Long? {
        val cleaned = ArabicNormalizer.normalizeDigitsToAscii(value.trim())
            .replace(DATE_OFFSET_SUFFIX_REGEX, "")
            .replace(AT_SEPARATOR_REGEX, " ")
        val normalized = normalizeArabicTime(cleaned)
        for (pattern in DATE_AND_TIME_PATTERNS + DATE_ONLY_OR_TIME_PATTERNS) {
            val formatter = dateFormatter(pattern, timeZone)
            val position = ParsePosition(0)
            val parsed = formatter.parse(normalized, position)
            if (parsed != null && position.index == normalized.length) return parsed.time
        }
        return null
    }

    private fun cleanMessageBody(value: String): String = value
        .replace("_x000d_", "\n", ignoreCase = true)
        .replace("&#0;", "")
        .replace("\u0000", "")
        .trim()

    private fun extractEmbeddedName(value: String): String {
        if (value.isBlank()) return ""
        val withoutPhone = ArabicNormalizer.normalizeDigitsToAscii(value)
            .replace("_x000d_", " ", ignoreCase = true)
            .replace(EMBEDDED_PHONE_REGEX, " ")
            .replace(PHONE_LABEL_REGEX, " ")
            .replace(EMBEDDED_NAME_PUNCTUATION_REGEX, " ")
            .replace(COLLAPSE_WHITESPACE_REGEX, " ")
            .trim()
        return withoutPhone.takeIf { name ->
            name.length <= 120 && name.any(Char::isLetter) && name.none(Char::isDigit)
        }.orEmpty()
    }

    private fun isOwnerMarker(value: String): Boolean {
        val normalized = ArabicNormalizer.normalize(value).lowercase(Locale.ROOT)
        return normalized.contains("المالك") || normalized.contains("owner")
    }

    private fun parseTimeFraction(value: String): Long? {
        if (value.isBlank()) return 0L
        for (pattern in TIME_FRACTION_PATTERNS) {
            val formatter = timeFormatter(pattern)
            val position = ParsePosition(0)
            val parsed = formatter.parse(value, position)
            if (parsed != null && position.index == value.length) {
                val calendar = java.util.Calendar.getInstance().apply { time = parsed }
                return ((calendar.get(java.util.Calendar.HOUR_OF_DAY) * 3600L +
                    calendar.get(java.util.Calendar.MINUTE) * 60L +
                    calendar.get(java.util.Calendar.SECOND)) * 1000L)
            }
        }
        return null
    }

    private val DATE_ONLY_OR_TIME_PATTERNS = listOf(
        "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm",
        "dd/MM/yyyy HH:mm:ss", "dd/MM/yyyy HH:mm", "d/M/yyyy H:mm", "dd-MM-yyyy HH:mm:ss",
        "dd-MM-yyyy HH:mm", "MM/dd/yyyy HH:mm:ss", "MM/dd/yyyy HH:mm",
        "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "dd/MM/yyyy h:mm:ss a", "d/M/yyyy h:mm:ss a", "MM/dd/yyyy h:mm:ss a",
        "dd/MM/yyyy h:mm:ss a", "d/M/yyyy h:mm:ss a", "MM/dd/yyyy h:mm:ss a",
        "yyyy-MM-dd", "yyyy/MM/dd", "dd/MM/yyyy", "d/M/yyyy", "dd-MM-yyyy", "MM/dd/yyyy"
    )

    private val DATE_AND_TIME_PATTERNS = listOf(
        "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm",
        "dd/MM/yyyy HH:mm:ss", "dd/MM/yyyy HH:mm", "d/M/yyyy H:mm", "dd-MM-yyyy HH:mm:ss",
        "dd-MM-yyyy HH:mm", "MM/dd/yyyy HH:mm:ss", "MM/dd/yyyy HH:mm",
        "dd/MM/yyyy h:mm:ss a", "d/M/yyyy h:mm:ss a", "MM/dd/yyyy h:mm:ss a", "yyyy-MM-dd h:mm:ss a",
        "dd/MM/yyyy h:mm a", "MM/dd/yyyy h:mm a", "yyyy-MM-dd h:mm a"
    )

    private const val MILLIS_PER_DAY = 86_400_000.0
}
