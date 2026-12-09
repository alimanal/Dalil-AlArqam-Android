package com.example.domain.sms

import com.example.data.db.entity.SmsMessageEntity
import com.example.domain.importer.PhoneCellValueExtractor
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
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
    val ownerPhone: String? = null
) {
    init {
        val direct = senderColumn != null && receiverColumn != null
        val handsetDump = peerPhoneColumn != null && directionColumn != null
        require(direct || handsetDump) { "حدد طرفي الرسالة أو رقم الطرف الآخر والاتجاه ورقم صاحب الهاتف." }
        require(listOfNotNull(senderColumn, receiverColumn, bodyColumn, dateColumn, timeColumn, peerPhoneColumn, directionColumn, peerNameColumn).all { it >= 0 })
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
        fun cell(index: Int): String = row.cells.getOrNull(index)?.trim().orEmpty()

        val body = cell(mapping.bodyColumn)
        if (body.isBlank()) return SmsRowImportResult(null, false, false, null, "نص الرسالة فارغ.")
        val peerName = mapping.peerNameColumn?.let(::cell).orEmpty()
        fun extractOnePhone(raw: String): String? =
            PhoneCellValueExtractor.extractDistinctValid(raw, "YE").singleOrNull()

        val sender: String
        val receiver: String
        if (mapping.peerPhoneColumn != null && mapping.directionColumn != null) {
            val ownerRaw = mapping.ownerPhone.orEmpty().trim()
            val peerCell = cell(mapping.peerPhoneColumn)
            val peerRaw = extractOnePhone(peerCell).orEmpty()
            val owner = PhoneNormalizer.normalize(ownerRaw, "YE")
            val peer = PhoneNormalizer.normalize(peerRaw, "YE")
            if (!owner.isValid || !peer.isValid) {
                return SmsRowImportResult(
                    null, false, false, "INVALID_HANDSET_OR_PEER_PHONE",
                    "رقم صاحب الهاتف أو الطرف الآخر غير صالح. للأرقام الدولية أدرج رمز الدولة مثل +966 أو +971."
                )
            }
            when (ArabicNormalizer.normalize(cell(mapping.directionColumn)).lowercase(Locale.ROOT)) {
                "inbox", "incoming", "received", "receive", "وارد", "استلام" -> { sender = peerRaw; receiver = ownerRaw }
                "sent", "outbox", "outgoing", "ارسال", "إرسال", "صادر" -> { sender = ownerRaw; receiver = peerRaw }
                else -> return SmsRowImportResult(null, false, false, "UNKNOWN_MESSAGE_DIRECTION", "قيمة اتجاه الرسالة غير معروفة؛ لم يتم تخمين اتجاهها.")
            }
        } else {
            val senderCell = mapping.senderColumn?.let(::cell).orEmpty()
            val receiverCell = mapping.receiverColumn?.let(::cell).orEmpty()
            // Keep non-phone sender IDs temporarily so carrier/ad rules can exclude
            // them before personal-message phone validation. Valid mixed cells are cleaned.
            sender = extractOnePhone(senderCell) ?: senderCell
            receiver = extractOnePhone(receiverCell) ?: receiverCell
        }
        if (sender.isBlank() || receiver.isBlank()) return SmsRowImportResult(null, false, false, null, "رقم المرسل أو المستقبل فارغ.")
        val decision = SmsImportFilter.classify(SmsImportFilter.Message(sender, receiver, body), filterSettings)
        if (!decision.shouldImport) return SmsRowImportResult(null, true, false, decision.reason.name)
        val senderPhone = PhoneNormalizer.normalize(sender, "YE")
        val receiverPhone = PhoneNormalizer.normalize(receiver, "YE")
        if (!senderPhone.isValid || !receiverPhone.isValid) {
            return SmsRowImportResult(
                null, false, decision.decision == SmsImportFilter.Decision.REVIEW,
                decision.reason.name,
                "تعذر التحقق من رقم المرسل أو المستقبل. للأرقام الدولية أدرج رمز الدولة مثل +966 أو +971."
            )
        }

        val internationalCountries = listOf(senderPhone, receiverPhone)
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

        val timestamp = parseTimestamp(
            dateValue = cell(mapping.dateColumn),
            timeValue = mapping.timeColumn?.let(::cell).orEmpty(),
            timeZone = timeZone
        ) ?: return SmsRowImportResult(
            null,
            false,
            decision.decision == SmsImportFilter.Decision.REVIEW,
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
                senderNormalized = senderPhone.normalizedPhone,
                receiverNormalized = receiverPhone.normalizedPhone,
                body = body,
                timestampMs = timestamp,
                importDecision = decision.decision.name,
                decisionReason = storedDecisionReason,
                importedAt = importedAt,
                peerNameRaw = peerName
            ),
            excluded = false,
            needsReview = decision.decision == SmsImportFilter.Decision.REVIEW,
            reason = decision.reason.name
        )
    }

    fun parseTimestamp(
        dateValue: String,
        timeValue: String = "",
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        var date = ArabicNormalizer.normalizeDigitsToAscii(dateValue.trim())
        if (date.isEmpty()) return null
        // SMS Backup: "الأحد ٣١/١٠/٢٠٢١ at ٠٩:٥٩:٣٥ ص".
        date = date.replace(Regex("""^\s*[\p{L}]+\s+"""), "")
        date = date.replace(Regex("""\s+at\s+""", RegexOption.IGNORE_CASE), " ").trim()
        date = normalizeArabicTime(date)
        val time = normalizeArabicTime(ArabicNormalizer.normalizeDigitsToAscii(timeValue.trim()))

        // Excel's 1900 date system stores dates as day fractions. The 1899-12-30
        // epoch accounts for Excel's historical leap-year compatibility behavior.
        val serial = date.toDoubleOrNull()
        if (serial != null && serial in 1.0..2_958_465.0) {
            val millis = ((serial - 25_569.0) * MILLIS_PER_DAY).toLong()
            val embeddedTime = serial % 1.0
            val explicitTime = if (time.isNotBlank()) parseTimeFraction(time) ?: return null else 0L
            return millis + if (embeddedTime > 0.0000001) 0L else explicitTime
        }

        val combined = if (time.isBlank()) date else "$date $time"
        val patterns = if (time.isBlank()) DATE_ONLY_OR_TIME_PATTERNS else DATE_AND_TIME_PATTERNS
        for (pattern in patterns) {
            val formatter = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                this.timeZone = timeZone
            }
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

    private fun parseTimeFraction(value: String): Long? {
        if (value.isBlank()) return 0L
        val formats = listOf("H:mm:ss", "H:mm", "h:mm a", "hh:mm a")
        for (pattern in formats) {
            val formatter = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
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
        "dd/MM/yyyy h:mm a", "MM/dd/yyyy h:mm a", "yyyy-MM-dd h:mm a"
    )

    private const val MILLIS_PER_DAY = 86_400_000.0
}
