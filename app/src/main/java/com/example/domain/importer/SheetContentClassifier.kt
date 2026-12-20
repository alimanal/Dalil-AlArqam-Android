package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import java.util.Locale

enum class SheetContentType {
    CONTACTS,
    SMS,
    CALL_LOG,
    UNCERTAIN
}

data class SheetContentClassification(
    val type: SheetContentType,
    val confidencePercent: Int,
    val evidence: List<String>
)

/**
 * Classifies each worksheet independently. Long notes/descriptions are never a
 * stand-alone reason to reject a contacts sheet.
 */
object SheetContentClassifier {
    private val messageBodyHeaders = listOf(
        "message body", "message text", "text message", "sms body", "body", "text", "content",
        "نص الرسالة", "نص الرساله", "محتوى الرسالة", "محتوى الرساله", "رسالة نصية", "رساله نصيه"
    ).map(::normalize)

    private val messageHeaders = listOf(
        "message", "messages", "sms", "sent messages", "received messages", "inbox", "outbox",
        "الرسالة", "الرساله", "الرسائل", "رساله", "رسائل"
    ).map(::normalize)

    private val genericBodyHeaders = listOf("text", "content", "body", "نص", "محتوى").map(::normalize)
    private val directionHeaders = listOf("sent", "received", "صادر", "وارد", "مرسل", "مستلم").map(::normalize)

    private val senderHeaders = listOf(
        "sender", "from number", "from", "المرسل", "مرسل", "رقم المرسل", "من رقم"
    ).map(::normalize)

    private val recipientHeaders = listOf(
        "recipient", "receiver", "to number", "to", "المستلم", "المستقبل", "مستلم", "رقم المستلم", "الى رقم"
    ).map(::normalize)

    private val dateHeaders = listOf("date", "التاريخ", "تاريخ", "تاريخ الرسالة", "تاريخ الإرسال").map(::normalize)
    private val timeHeaders = listOf("time", "الوقت", "وقت", "ساعة").map(::normalize)
    private val durationHeaders = listOf(
        "duration", "call duration", "مدة المكالمة", "مدة الاتصال", "زمن المكالمة"
    ).map(::normalize)
    private val callTypeHeaders = listOf(
        "call type", "type of call", "نوع المكالمة", "نوع الاتصال", "حالة المكالمة"
    ).map(::normalize)
    private val callDirectionHeaders = listOf(
        "missed", "incoming", "outgoing", "missed call", "incoming call", "outgoing call",
        "فائتة", "فائت", "واردة", "وارد", "صادرة", "صادر", "مكالمة فائتة"
    ).map(::normalize)
    private val neutralLongTextHeaders = listOf(
        "notes", "note", "description", "remarks", "comment", "comments",
        "ملاحظات", "ملاحظة", "وصف", "تعليق", "تاريخ الإضافة", "تاريخ الاضافة",
        "created at", "created date", "added date", "تاريخ الإنشاء", "تاريخ الانشاء"
    ).map(::normalize)

    fun classify(sheet: ParsedSheetTable): SheetContentClassification {
        val sampleRows = distributedSample(sheet.rows, SAMPLE_LIMIT)
        val detected = ColumnDetector.detectColumns(buildList {
            add(sheet.headers)
            addAll(sampleRows)
        })
        val nameColumn = sheet.detectedNameColumn ?: detected.detectedNameColumn
        val phoneColumns = sheet.detectedPhoneColumns.ifEmpty { detected.detectedPhoneColumns }
        val hasContactStructure = nameColumn != null && phoneColumns.isNotEmpty()

        val normalizedHeaders = sheet.headers.map(::normalize)
        fun containsAny(patterns: List<String>): Boolean =
            normalizedHeaders.any { header -> patterns.any { pattern -> pattern.isNotBlank() && header.contains(pattern) } }

        val hasSender = containsAny(senderHeaders)
        val hasRecipient = containsAny(recipientHeaders)
        val hasExplicitBody = containsAny(messageBodyHeaders)
        val hasGenericBody = normalizedHeaders.any { it in genericBodyHeaders }
        val hasBody = hasExplicitBody || hasGenericBody
        val hasDirection = normalizedHeaders.any { it in directionHeaders }
        val hasMessageHeader = containsAny(messageHeaders)
        val hasDate = containsAny(dateHeaders)
        val hasTime = containsAny(timeHeaders)
        val hasDuration = containsAny(durationHeaders)
        val hasCallType = containsAny(callTypeHeaders)
        val hasCallDirection = containsAny(callDirectionHeaders)
        val hasDateTime = hasDate && hasTime
        val hasPhoneHeader = normalizedHeaders.any { ColumnDetector.isPhoneColumnName(it) }

        val neutralColumns = normalizedHeaders.any { header ->
            neutralLongTextHeaders.any { it.isNotBlank() && header.contains(it) }
        }
        val longTextRatio = longTextRatio(sampleRows, sheet.headers.size)
        val hasUnlabelledLongPayload = !neutralColumns && longTextRatio >= LONG_TEXT_RATIO_THRESHOLD

        val smsEvidence = mutableListOf<String>()
        val callEvidence = mutableListOf<String>()
        val contactEvidence = mutableListOf<String>()

        if (hasSender && hasRecipient) smsEvidence += "وجود عمودي المرسل والمستلم."
        if (hasExplicitBody) smsEvidence += "وجود عمود مخصص لنص الرسالة أو محتواها."
        else if (hasGenericBody && (hasSender || hasRecipient || hasDirection)) {
            smsEvidence += "وجود عمود نصي مع مؤشرات أطراف الرسالة أو اتجاه الإرسال."
        } else if (hasMessageHeader) smsEvidence += "وجود ترويسة تشير صراحةً إلى الرسائل."
        if (hasDirection && (hasSender || hasRecipient || hasDateTime)) {
            smsEvidence += "وجود مؤشر لاتجاه الرسالة مع طرف إرسال أو بيانات زمنية."
        }
        if (hasDateTime && (hasSender || hasRecipient || hasBody || hasMessageHeader)) {
            smsEvidence += "اجتماع التاريخ والوقت مع مؤشرات أطراف الرسالة أو محتواها."
        }
        if (hasUnlabelledLongPayload && (hasDateTime || hasSender || hasRecipient)) {
            smsEvidence += "وجود نصوص طويلة متغيرة مرتبطة ببيانات زمنية أو أطراف إرسال."
        }

        if (hasDuration) callEvidence += "وجود عمود مدة المكالمة."
        if (hasCallType) callEvidence += "وجود عمود نوع المكالمة أو حالتها."
        if (hasCallDirection && (hasDateTime || hasPhoneHeader)) {
            callEvidence += "وجود اتجاه مكالمة (واردة أو صادرة أو فائتة) مع بيانات اتصال."
        }

        if (hasContactStructure) {
            contactEvidence += "اكتُشف عمود اسم و" + phoneColumns.size + " عمود/أعمدة هاتف."
            if (neutralColumns) {
                contactEvidence += "أعمدة الملاحظات أو الوصف أو تاريخ الإضافة عوملت كبيانات وصفية وليست دليلاً على الرسائل."
            }
        }

        val strongSms = (hasSender && hasRecipient) ||
            (hasExplicitBody && (hasSender || hasRecipient || hasMessageHeader || hasDateTime)) ||
            (hasGenericBody && (hasSender || hasRecipient) && (hasDate || hasTime || hasMessageHeader)) ||
            (hasGenericBody && hasDateTime && hasPhoneHeader) ||
            (hasMessageHeader && hasDate && (hasPhoneHeader || hasSender || hasRecipient)) ||
            (hasDirection && (hasSender || hasRecipient) && (hasDate || hasTime)) ||
            (hasUnlabelledLongPayload && hasDateTime && hasPhoneHeader && !neutralColumns)

        val strongCallLog = hasDuration || hasCallType ||
            (hasCallDirection && hasDateTime && hasPhoneHeader)

        return when {
            strongCallLog -> SheetContentClassification(
                SheetContentType.CALL_LOG,
                if (hasDuration || hasCallType) 98 else 92,
                callEvidence.ifEmpty { listOf("تتطابق بنية الورقة مع سجل مكالمات.") }
            )
            strongSms -> SheetContentClassification(
                SheetContentType.SMS,
                if ((hasSender && hasRecipient) || hasBody) 98 else 92,
                smsEvidence.ifEmpty { listOf("تتطابق بنية الورقة مع تفريغ رسائل.") }
            )
            hasContactStructure && smsEvidence.isEmpty() && callEvidence.isEmpty() ->
                SheetContentClassification(SheetContentType.CONTACTS, 96, contactEvidence)
            hasContactStructure -> SheetContentClassification(
                SheetContentType.UNCERTAIN,
                62,
                contactEvidence + smsEvidence + callEvidence + "توجد مؤشرات متعارضة؛ يلزم تأكيد المستخدم."
            )
            else -> SheetContentClassification(
                SheetContentType.UNCERTAIN,
                35,
                (smsEvidence + callEvidence + listOf("لم تُكتشف بنية اسم ورقم هاتف كافية لتأكيد أنها ورقة دليل هاتف."))
                    .distinct()
            )
        }
    }

    private fun distributedSample(rows: List<List<String>>, limit: Int): List<List<String>> {
        if (rows.size <= limit) return rows
        val headCount = limit / 2
        val tailCount = limit - headCount
        val sample = ArrayList<List<String>>(limit)
        sample.addAll(rows.take(headCount))
        val remaining = rows.size - headCount
        for (index in 0 until tailCount) {
            val offset = (((index + 0.5) * remaining) / tailCount).toInt().coerceIn(0, remaining - 1)
            sample.add(rows[headCount + offset])
        }
        return sample
    }

    private fun longTextRatio(rows: List<List<String>>, columnCount: Int): Double {
        if (rows.isEmpty() || columnCount == 0) return 0.0
        val nonEmptyRows = rows.filter { row -> row.any(String::isNotBlank) }
        if (nonEmptyRows.isEmpty()) return 0.0
        val longRows = nonEmptyRows.count { row ->
            row.take(columnCount).any { it.trim().length > LONG_TEXT_LENGTH }
        }
        return longRows.toDouble() / nonEmptyRows.size.toDouble()
    }

    private fun normalize(value: String): String =
        ArabicNormalizer.normalize(ArabicNormalizer.normalizeDigitsToAscii(value))
            .lowercase(Locale.ROOT).trim()

    private const val SAMPLE_LIMIT = 100
    private const val LONG_TEXT_LENGTH = 75
    private const val LONG_TEXT_RATIO_THRESHOLD = 0.15
}
