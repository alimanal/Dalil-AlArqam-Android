package com.example.domain.sms

import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.importer.PhoneCellValueExtractor
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.NormalizedPhoneResult
import java.text.ParsePosition
import java.text.SimpleDateFormat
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
    val ownerPhoneRequired: Boolean = false,
    val messageIdColumn: Int? = null,
    val serviceCenterColumn: Int? = null
) {
    init {
        val direct = senderColumn != null && receiverColumn != null
        val handsetDump = peerPhoneColumn != null && directionColumn != null
        require(direct || handsetDump) { "حدد طرفي الرسالة أو رقم الطرف الآخر والاتجاه ورقم صاحب الهاتف." }
        require(listOfNotNull(senderColumn, receiverColumn, bodyColumn, dateColumn, timeColumn, peerPhoneColumn, directionColumn, peerNameColumn, receivedTimestampColumn, sentTimestampColumn, messageIdColumn, serviceCenterColumn).all { it >= 0 })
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

    // [مُضاف] إعادة استخدام Regex وSimpleDateFormat بدلاً من إنشائها لكل رسالة.
    private val OFFSET_SUFFIX_REGEX = Regex("""\s*\(UTC[+-]\d{1,2}(?::?\d{2})?\)\s*$""", RegexOption.IGNORE_CASE)
    private val WEEKDAY_PREFIX_REGEX = Regex("""^\s*[\p{L}]+\s+""")
    private val AT_SEPARATOR_REGEX = Regex("""\s+at\s+""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_UTC_OFFSET_REGEX = Regex("""\(UTC([+-])(\d{1,2})(?::?(\d{2}))?\)""", RegexOption.IGNORE_CASE)
    private val DIRECTION_SEPARATOR_REGEX = Regex("""[\s_\-]+""")
    private val EMBEDDED_PHONE_REGEX = Regex("""(?<![\p{L}\p{N}])\+?[0-9][0-9\s().,/-]*[0-9](?![\p{L}\p{N}])""")
    private val EMBEDDED_LABEL_REGEX = Regex("""(?iu)\b(?:رقم|هاتف|phone|number|mobile)\b""")
    private val EMBEDDED_PUNCTUATION_REGEX = Regex("""[|,;:()\[\]{}]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val FORMATTERS = ThreadLocal.withInitial { HashMap<String, SimpleDateFormat>() }

    private fun formatter(pattern: String, timeZone: TimeZone): SimpleDateFormat {
        val key = timeZone.id + "|" + pattern
        return FORMATTERS.get().getOrPut(key) {
            SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                this.timeZone = timeZone
            }
        }
    }

    fun mapRow(
        row: SmsRawSpreadsheetRow,
        mapping: SmsColumnMapping,
        archiveId: Long,
        sourceFileId: Long,
        importedAt: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        filterSettings: SmsImportFilter.Settings = SmsImportFilter.Settings(),
        preNormalizedOwnerPhone: NormalizedPhoneResult? = null
    ): SmsRowImportResult {
        fun cell(index: Int): String = row.cells.getOrNull(index).orEmpty()
            .replace("\u0000", "")
            .trim()

        val body = cleanMessageBody(cell(mapping.bodyColumn))
        if (body.isBlank()) return SmsRowImportResult(null, false, false, null, "نص الرسالة فارغ.")
        // [مُعدل] تجنب إعادة استخراج الرقم نفسه وتطبيعه داخل صف الرسالة.
        val extractedPhoneCache = HashMap<String, String?>()
        fun extractOnePhone(raw: String): String? {
            if (extractedPhoneCache.containsKey(raw)) return extractedPhoneCache[raw]
            return PhoneCellValueExtractor.extractDistinctValid(raw, "YE").singleOrNull()
                .also { extractedPhoneCache[raw] = it }
        }
        val normalizedPhoneCache = HashMap<String, NormalizedPhoneResult>()
        fun normalizePhone(raw: String): NormalizedPhoneResult =
            normalizedPhoneCache.getOrPut(raw) { PhoneNormalizer.normalize(raw, "YE") }
        val ownerRaw = mapping.ownerPhone.orEmpty().trim()
        val ownerLabel = mapping.ownerName.orEmpty().trim().ifBlank { "صاحب الهاتف غير محدد" }
        val ownerPhone = preNormalizedOwnerPhone ?: normalizePhone(ownerRaw)
        val ownerHasVerifiedPhone = ownerPhone.isValid
        val ownerEndpoint = if (ownerHasVerifiedPhone) ownerRaw else ownerLabel
        var inferredPeerName = ""
        fun endpointMatchesOwner(raw: String): Boolean {
            if (!ownerHasVerifiedPhone) return false
            val peer = extractOnePhone(raw) ?: return false
            val normalized = normalizePhone(peer)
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
                "inbox", "incoming", "received", "receive", "in", "reciever", "receiver", "وارد", "واردة", "وارده", "استلام" -> "IN"
                "sent", "outbox", "outgoing", "send", "out", "sender", "صادر", "صادرة", "صادره", "ارسال" -> "OUT"
                else -> null
            }
        }

        val sender: String
        val receiver: String
        var unknownOwnerIsSender = false
        var unknownOwnerIsReceiver = false
        var peerIsSenderForUnknownOwner: Boolean? = null
        if (mapping.peerPhoneColumn != null && mapping.directionColumn != null) {
            val peerCell = cell(mapping.peerPhoneColumn)
            inferredPeerName = extractEmbeddedName(peerCell)
            val peerRaw = extractOnePhone(peerCell)
                ?: if (directionKind(cell(mapping.directionColumn)) == "IN" && isServiceSenderId(peerCell)) {
                    // [مُعدل] بعض قوالب الهاتف تضع اسم خدمة أو رمزاً قصيراً في Phone للرسائل الواردة.
                    peerCell.trim()
                } else {
                    return SmsRowImportResult(null, false, false, "INVALID_PEER_PHONE", "رقم جهة الاتصال في عمود Phone غير صالح.")
                }
            when (directionKind(cell(mapping.directionColumn))) {
                "IN" -> {
                    sender = peerRaw
                    receiver = ownerEndpoint
                    unknownOwnerIsReceiver = !ownerHasVerifiedPhone
                    peerIsSenderForUnknownOwner = true
                }
                "OUT" -> {
                    sender = ownerEndpoint
                    receiver = peerRaw
                    unknownOwnerIsSender = !ownerHasVerifiedPhone
                    peerIsSenderForUnknownOwner = false
                }
                else -> return SmsRowImportResult(null, false, false, "UNKNOWN_MESSAGE_DIRECTION", "قيمة اتجاه الرسالة غير معروفة؛ لم يتم تخمين اتجاهها.")
            }
        } else {
            val senderCell = mapping.senderColumn?.let(::cell).orEmpty()
            val receiverCell = mapping.receiverColumn?.let(::cell).orEmpty()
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
            if (ownerHasVerifiedPhone) {
                // When owner number is known, retain the existing endpoint resolution rules.
                val senderMissing = senderCell.isBlank() || isOwnerMarker(senderCell)
                val receiverMissing = receiverCell.isBlank() || isOwnerMarker(receiverCell)
                when {
                    senderMissing && !receiverMissing -> resolvedSender = ownerRaw
                    receiverMissing && !senderMissing -> resolvedReceiver = ownerRaw
                    else -> {
                        if (resolvedReceiver.isBlank() && direction == "IN") resolvedReceiver = ownerRaw
                        if (resolvedSender.isBlank() && direction == "OUT") resolvedSender = ownerRaw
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
                        unknownOwnerIsSender = true
                        peerIsSenderForUnknownOwner = false
                    }
                    isOwnerMarker(receiverCell) && !senderMissing -> {
                        resolvedReceiver = ownerLabel
                        unknownOwnerIsReceiver = true
                        peerIsSenderForUnknownOwner = true
                    }
                    senderMissing && !receiverMissing && direction == "OUT" -> {
                        resolvedSender = ownerLabel
                        unknownOwnerIsSender = true
                        peerIsSenderForUnknownOwner = false
                    }
                    receiverMissing && !senderMissing && direction == "IN" -> {
                        resolvedReceiver = ownerLabel
                        unknownOwnerIsReceiver = true
                        peerIsSenderForUnknownOwner = true
                    }
                    else -> Unit
                }
            }
            sender = resolvedSender
            receiver = resolvedReceiver
        }
        if (sender.isBlank() || receiver.isBlank()) return SmsRowImportResult(null, false, false, null, "رقم المرسل أو المستقبل فارغ.")
        val senderPhone = normalizePhone(sender)
        val receiverPhone = normalizePhone(receiver)
        val hasUnknownOwnerEndpoint = unknownOwnerIsSender || unknownOwnerIsReceiver
        val decision = if (hasUnknownOwnerEndpoint && peerIsSenderForUnknownOwner != null) {
            val peerRaw = if (peerIsSenderForUnknownOwner == true) sender else receiver
            SmsImportFilter.classifyWithUnknownOwner(
                peerPhone = peerRaw,
                body = body,
                peerIsSender = peerIsSenderForUnknownOwner == true,
                settings = filterSettings,
                validatedPeerPhone = if (peerIsSenderForUnknownOwner == true) senderPhone else receiverPhone
            )
        } else {
            SmsImportFilter.classify(
                SmsImportFilter.Message(sender, receiver, body),
                filterSettings,
                validatedSenderPhone = senderPhone,
                validatedReceiverPhone = receiverPhone
            )
        }
        if (!decision.shouldImport) {
            return SmsRowImportResult(
                null, true, decision.decision == SmsImportFilter.Decision.REVIEW,
                decision.reason.name, decision.explanation
            )
        }
        val senderIsServiceId = !senderPhone.isValid && isServiceSenderId(sender)
        if ((!senderPhone.isValid && !unknownOwnerIsSender && !senderIsServiceId) ||
            (!receiverPhone.isValid && !unknownOwnerIsReceiver)
        ) {
            return SmsRowImportResult(
                null, false, decision.decision == SmsImportFilter.Decision.REVIEW,
                decision.reason.name,
                "تعذر التحقق من رقم جهة الاتصال. راجع عمود Phone وتأكد من رقم الدولة."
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
        }

        var timestampNeedsReview = false
        val receivedColumn = mapping.receivedTimestampColumn
        val sentColumn = mapping.sentTimestampColumn
        val selectedDateValue = if (receivedColumn != null && sentColumn != null) {
            // [مُعدل] استخدم نتائج التطبيع المحسوبة لهذا الصف بدلاً من تكرارها.
            val owner = ownerPhone
            val senderNormalized = senderPhone
            val receiverNormalized = receiverPhone
            when {
                owner.isValid && senderNormalized.isValid && senderNormalized.normalizedPhone == owner.normalizedPhone -> cell(sentColumn)
                owner.isValid && receiverNormalized.isValid && receiverNormalized.normalizedPhone == owner.normalizedPhone -> cell(receivedColumn)
                directionKind(mapping.directionColumn?.let(::cell).orEmpty()) == "IN" -> cell(receivedColumn)
                directionKind(mapping.directionColumn?.let(::cell).orEmpty()) == "OUT" -> cell(sentColumn)
                else -> {
                    timestampNeedsReview = true
                    cell(receivedColumn)
                }
            }
        } else cell(mapping.dateColumn)
        val timestamp = parseTimestamp(
            dateValue = selectedDateValue,
            timeValue = mapping.timeColumn?.let(::cell).orEmpty(),
            timeZone = timeZone
        ) ?: return SmsRowImportResult(
            null,
            false,
            decision.decision == SmsImportFilter.Decision.REVIEW || timestampNeedsReview,
            decision.reason.name,
            "صيغة التاريخ أو الوقت غير مفهومة."
        )

        return SmsRowImportResult(
            message = SmsMessageEntity(
                archiveId = archiveId,
                sourceFileId = sourceFileId,
                sheetName = row.sheetName,
                rowNumber = row.rowNumber,
                senderRaw = sender,
                receiverRaw = receiver,
                senderNormalized = senderPhone.normalizedPhone.takeIf { senderPhone.isValid }.orEmpty(),
                receiverNormalized = receiverPhone.normalizedPhone.takeIf { receiverPhone.isValid }.orEmpty(),
                body = body,
                timestampMs = timestamp,
                importDecision = decision.decision.name,
                decisionReason = storedDecisionReason,
                importedAt = importedAt,
                peerNameRaw = mapping.peerNameColumn?.let(::cell).orEmpty().ifBlank { inferredPeerName },
                messageIdRaw = mapping.messageIdColumn?.let(::cell).orEmpty(),
                serviceCenterRaw = mapping.serviceCenterColumn?.let(::cell).orEmpty()
            ),
            excluded = false,
            needsReview = decision.decision == SmsImportFilter.Decision.REVIEW || timestampNeedsReview,
            reason = decision.reason.name
        )
    }

    fun parseTimestamp(
        dateValue: String,
        timeValue: String = "",
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val effectiveTimeZone = explicitUtcOffsetTimeZone(dateValue)
            ?: explicitUtcOffsetTimeZone(timeValue)
            ?: timeZone
        var date = ArabicNormalizer.normalizeDigitsToAscii(dateValue.trim())
        date = date.replace(OFFSET_SUFFIX_REGEX, "").trim()
        if (date.isEmpty()) return null
        // SMS Backup: "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص".
        date = date.replace(WEEKDAY_PREFIX_REGEX, "")
        date = date.replace(AT_SEPARATOR_REGEX, " ").trim()
        date = normalizeArabicTime(date)
        val time = normalizeArabicTime(
            ArabicNormalizer.normalizeDigitsToAscii(timeValue.trim().replace(OFFSET_SUFFIX_REGEX, "").trim())
        )

        // Excel's 1900 date system stores dates as day fractions. The 1899-12-30
        // epoch accounts for Excel's historical leap-year compatibility behavior.
        val serial = date.toDoubleOrNull()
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
            val explicitTime = parseTimeFraction(time, effectiveTimeZone) ?: return null
            return millis + explicitTime
        }

        val combined = if (time.isBlank()) date else "$date $time"
        val patterns = if (time.isBlank()) DATE_ONLY_OR_TIME_PATTERNS else DATE_AND_TIME_PATTERNS
        for (pattern in patterns) {
            val dateFormatter = formatter(pattern, effectiveTimeZone)
            val position = ParsePosition(0)
            val parsed = dateFormatter.parse(combined, position)
            if (parsed != null && position.index == combined.length) return parsed.time
        }
        return null
    }

    private fun normalizeArabicTime(value: String): String =
        value.replace("صباحا", "AM").replace("صباحًا", "AM")
            .replace("مساء", "PM").replace("مساءً", "PM")
            .replace("ص", "AM").replace("م", "PM").trim()

    private fun explicitUtcOffsetTimeZone(value: String): TimeZone? {
        val match = EXPLICIT_UTC_OFFSET_REGEX.find(value) ?: return null
        val hours = match.groupValues[2].toIntOrNull() ?: return null
        val minutes = match.groupValues[3].takeIf(String::isNotBlank)?.toIntOrNull() ?: 0
        if (hours > 14 || minutes > 59) return null
        val sign = match.groupValues[1]
        val zoneId = "GMT$sign${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
        return TimeZone.getTimeZone(zoneId)
    }

    private fun parseCompleteDateTime(value: String, timeZone: TimeZone): Long? {
        val cleaned = ArabicNormalizer.normalizeDigitsToAscii(value.trim())
            .replace(OFFSET_SUFFIX_REGEX, "")
            .replace(AT_SEPARATOR_REGEX, " ")
        val normalized = normalizeArabicTime(cleaned)
        for (pattern in DATE_AND_TIME_PATTERNS + DATE_ONLY_OR_TIME_PATTERNS) {
            val dateFormatter = formatter(pattern, timeZone)
            val position = ParsePosition(0)
            val parsed = dateFormatter.parse(normalized, position)
            if (parsed != null && position.index == normalized.length) return parsed.time
        }
        return null
    }

    // [مُضاف] معرّفات المرسل الخدمية والرموز القصيرة ليست أرقام هواتف شخصية.
    // تُقبل فقط في موضع المرسل؛ أما المستقبل فيظل بحاجة إلى رقم/طرف موثوق.
    private fun isServiceSenderId(value: String): Boolean {
        val token = value.trim()
        if (token.isEmpty()) return false
        if (token.any(Char::isLetter)) return true
        val digits = ArabicNormalizer.normalizeDigitsToAscii(token).filter(Char::isDigit)
        return digits.length in 3..6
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
            .replace(
                Regex("""(?<![\p{L}\p{N}])\+?[0-9][0-9\s().,/-]*[0-9](?![\p{L}\p{N}])"""),
                " "
            )
            .replace(Regex("""(?iu)\b(?:رقم|هاتف|phone|number|mobile)\b"""), " ")
            .replace(Regex("""[|,;:()\[\]{}]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return withoutPhone.takeIf { name ->
            name.length <= 120 && name.any(Char::isLetter) && name.none(Char::isDigit)
        }.orEmpty()
    }

    private fun isOwnerMarker(value: String): Boolean {
        val normalized = ArabicNormalizer.normalize(value).lowercase(Locale.ROOT)
        return normalized.contains("المالك") || normalized.contains("owner")
    }

    private fun parseTimeFraction(value: String, timeZone: TimeZone): Long? {
        if (value.isBlank()) return 0L
        val formats = listOf("H:mm:ss", "H:mm", "h:mm:ss a", "hh:mm:ss a", "h:mm a", "hh:mm a")
        for (pattern in formats) {
            val dateFormatter = formatter(pattern, timeZone)
            val position = ParsePosition(0)
            val parsed = dateFormatter.parse(value, position)
            if (parsed != null && position.index == value.length) {
                val calendar = java.util.Calendar.getInstance(timeZone).apply { time = parsed }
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
