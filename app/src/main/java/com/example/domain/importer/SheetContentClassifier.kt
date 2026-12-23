package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.sms.SmsColumnDetector
import com.example.domain.sms.SmsRawSpreadsheetRow
import java.util.Locale

enum class SheetContentType { CONTACTS, SMS, CALL_LOG, UNCERTAIN }

data class SheetContentClassification(
    val type: SheetContentType,
    val confidencePercent: Int,
    val evidence: List<String>
)

/**
 * Classifies worksheets independently. Explicit SMS/CDR evidence always overrides
 * contact-like columns and filenames. Header comparisons are token-exact so short
 * aliases such as "to" can never match unrelated labels such as "Photo" or "Location".
 */
object SheetContentClassifier {
    private val smsExplicitHeaders = setOf("sends", "receives", "datesend", "datereceive", "messages")
    private val smsEdgeHeaders = setOf(
        "index", "msgid", "scno", "calling number", "called number", "submit time", "message data"
    )
    private val callLogHeaders = setOf(
        "called no", "calling no", "duration sec kb", "cell id", "cell name",
        "imei", "usage start time", "service type", "call type"
    )
    private val firstCallLogSignature = setOf(
        "date", "caller", "called no", "duration sec kb", "destination",
        "cell id", "cell name", "imei", "call type"
    )
    private val secondCallLogSignature = setOf(
        "service type", "call type", "calling no", "called no", "cell id",
        "cell name", "usage start time"
    )

    private val messageBodyHeaders = setOf(
        "message body", "message text", "text message", "sms body", "body", "text", "content",
        "نص الرسالة", "نص الرساله", "محتوى الرسالة", "محتوى الرساله", "رسالة نصية", "رساله نصيه"
    ).map(::normalizeHeader).toSet()
    private val messageHeaders = setOf(
        "message", "messages", "sms", "sent messages", "received messages", "inbox", "outbox",
        "الرسالة", "الرساله", "الرسائل", "رساله", "رسائل"
    ).map(::normalizeHeader).toSet()
    private val genericBodyHeaders = setOf("text", "content", "body", "نص", "محتوى")
        .map(::normalizeHeader).toSet()
    private val directionHeaders = setOf("sent", "received", "صادر", "وارد", "مرسل", "مستلم")
        .map(::normalizeHeader).toSet()
    private val senderHeaders = setOf(
        "sender", "from number", "from", "المرسل", "مرسل", "رقم المرسل", "من رقم"
    ).map(::normalizeHeader).toSet()
    private val recipientHeaders = setOf(
        "recipient", "receiver", "to number", "to", "المستلم", "المستقبل",
        "مستلم", "رقم المستلم", "الى رقم"
    ).map(::normalizeHeader).toSet()
    private val dateHeaders = setOf(
        "date", "التاريخ", "تاريخ", "تاريخ الرسالة", "تاريخ الإرسال"
    ).map(::normalizeHeader).toSet()
    private val timeHeaders = setOf("time", "الوقت", "وقت", "ساعة").map(::normalizeHeader).toSet()
    private val durationHeaders = setOf(
        "duration", "call duration", "مدة المكالمة", "مدة الاتصال", "زمن المكالمة"
    ).map(::normalizeHeader).toSet()
    private val callTypeHeaders = setOf(
        "call type", "type of call", "نوع المكالمة", "نوع الاتصال", "حالة المكالمة"
    ).map(::normalizeHeader).toSet()
    private val callDirectionHeaders = setOf(
        "missed", "incoming", "outgoing", "missed call", "incoming call", "outgoing call",
        "فائتة", "فائت", "واردة", "وارد", "صادرة", "صادر", "مكالمة فائتة"
    ).map(::normalizeHeader).toSet()
    private val neutralLongTextHeaders = setOf(
        "notes", "note", "description", "remarks", "comment", "comments",
        "ملاحظات", "ملاحظة", "وصف", "تعليق", "تاريخ الإضافة", "تاريخ الاضافة",
        "created at", "created date", "added date", "date added",
        "تاريخ الإنشاء", "تاريخ الانشاء"
    ).map(::normalizeHeader).toSet()
    private val mobileHeaders = setOf("mobile 1", "mobile 2", "mobile 3", "mobile 4")

    /**
     * Names that identify call-history or message exports are excluded before
     * preview selection. Removing separators first handles Call History,
     * CallHistory, Call_History and similar filename spellings uniformly.
     */
    fun isExcludedContactImportFileName(fileName: String): Boolean {
        val normalizedName = fileName.lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
        return EXCLUDED_CONTACT_IMPORT_FILENAME_MARKERS.any { marker ->
            normalizedName.contains(marker)
        }
    }

    /** Backward-compatible name retained for worker and import-filter call sites. */
    fun isSmsFileName(fileName: String): Boolean =
        isExcludedContactImportFileName(fileName)

    fun isContactFileName(fileName: String): Boolean =
        fileName.substringAfterLast('/').startsWith("contact", ignoreCase = true)

    fun suggestedNameColumn(sheet: ParsedSheetTable): Int? {
        val standardName = sheet.headers.indexOfFirst { normalizeHeader(it) == "full name" }
        if (standardName >= 0) return standardName
        return sheet.detectedNameColumn
    }

    fun suggestedPhoneColumns(sheet: ParsedSheetTable): List<Int> {
        val standardPhones = sheet.headers.mapIndexedNotNull { index, header ->
            index.takeIf { normalizeHeader(header) in mobileHeaders }
        }
        return standardPhones.ifEmpty { sheet.detectedPhoneColumns }
    }

    private val excludedSmsFileNameMarkers = setOf("contact", "phonebook", "callhistory", "calllog", "calldetail", "cdr", "networkrecord", "networkusage")

    /** Filename deny hints; worksheet inclusion still requires SMS content validation. */
    fun isExcludedSmsArchiveFileName(fileName: String): Boolean {
        val name = fileName.substringAfterLast('/').substringAfterLast(92.toChar())
            .lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        return name.endsWith("zip") || excludedSmsFileNameMarkers.any { marker -> name.contains(marker) }
    }

    /**
     * Strict SMS-only classifier for the dedicated archive importer. Each worksheet is
     * evaluated independently, allowing SMS sheets while suppressing contacts and CDR.
     */
    fun classifySmsSheet(
        rows: List<List<String>>,
        fileName: String? = null,
        sheetName: String? = null
    ): SheetContentClassification {
        if (fileName?.substringAfterLast('/')?.endsWith(".zip", ignoreCase = true) == true) {
            return SheetContentClassification(SheetContentType.UNCERTAIN, 0, listOf("ملفات ZIP مستبعدة من استيراد SMS."))
        }

        val names = listOfNotNull(fileName, sheetName)
        val excludedName = names.firstOrNull(::isExplicitNonSmsArchiveName)
        val excludedNameType = excludedName?.let { value ->
            val compact = normalizeNameSignal(value)
            if (compact.contains("call") || compact.contains("مكالم")) {
                SheetContentType.CALL_LOG
            } else {
                SheetContentType.CONTACTS
            }
        }
        // A filename explicitly describing call history is a hard exclusion. Contact-like
        // filenames remain hints because mixed workbooks may contain a genuine SMS sheet.
        if (excludedNameType == SheetContentType.CALL_LOG) {
            return SheetContentClassification(SheetContentType.CALL_LOG, 100, listOf("اسم الملف أو الورقة يحدد سجل مكالمات صراحةً."))
        }
        val explicitName = names.firstOrNull(::hasExplicitSmsName)
        if (rows.isEmpty()) {
            return when {
                explicitName != null && excludedNameType == null ->
                    SheetContentClassification(SheetContentType.SMS, 100, listOf("اسم الملف أو الورقة يتضمن تسمية SMS صريحة: $explicitName"))
                excludedNameType != null ->
                    SheetContentClassification(excludedNameType, 100, listOf("اسم الملف أو الورقة يشير إلى دفتر جهات اتصال."))
                else -> SheetContentClassification(SheetContentType.UNCERTAIN, 0, listOf("لا توجد صفوف للفحص."))
            }
        }

        // Use the same detector as the preview/import pipeline. It searches the
        // first 200 physical rows and skips report titles before resolving the table header.
        val sample = rows.take(200).mapIndexed { index, cells ->
            SmsRawSpreadsheetRow("SMS", index + 1L, cells)
        }
        val detection = SmsColumnDetector.detect(sample)
        val headers = detection.headers.map(::normalizeHeader).filter(String::isNotBlank).toSet()

        val firstTemplate = setOf("sends", "receives", "datesend", "datereceive", "messages").all(headers::contains)
        val secondTemplate = setOf("calling number", "called number", "submit time", "message data").all(headers::contains)
        val hasFullName = "full name" in headers || "fullname" in headers
        val hasMobile = headers.any { it.matches(Regex("mobile\\s*[1-4]")) }
        val callMarkers = setOf(
            "duration", "duration sec kb", "call duration", "cell id", "cell name",
            "imei", "usage start time", "service type", "call type", "calling no", "called no"
        ).intersect(headers)

        val explicitSmsHeader = SmsColumnDetector.isSmsHeaderRow(detection.headers)

        // [مُعدل] Keep explicit Contacts/CDR signatures ahead of heuristic mappings.
        // A successful SMS-shaped header overrides conversation metadata, but generic
        // contact tables must not become SMS merely because names, phones and dates exist.
        if (callMarkers.isNotEmpty() && !explicitSmsHeader) {
            return SheetContentClassification(
                SheetContentType.CALL_LOG,
                100,
                listOf("ترويسات سجل مكالمات/شبكة صريحة: " + callMarkers.sorted().joinToString("، "))
            )
        }
        if (hasFullName && hasMobile && !explicitSmsHeader) {
            return SheetContentClassification(
                SheetContentType.CONTACTS,
                100,
                listOf("ورقة دليل هاتف صريحة تحتوي الاسم وأعمدة الهاتف.")
            )
        }

        // Confirmed SMS worksheet content wins over a merely suggestive contact filename.
        if (explicitName != null && excludedNameType == null || explicitName != null && detection.mapping != null) {
            return SheetContentClassification(
                SheetContentType.SMS,
                100,
                listOf("اسم الملف أو الورقة يتضمن تسمية SMS صريحة: $explicitName")
            )
        }
        if (excludedNameType == SheetContentType.CONTACTS) {
            return SheetContentClassification(SheetContentType.CONTACTS, 100, listOf("اسم الملف أو الورقة يشير إلى دفتر جهات اتصال."))
        }

        // [مُضاف] A valid mapping is decisive when no explicit Contacts/CDR schema matched.
        // Conversation-level fields such as "Start Time: Date/Time" do not override
        // message endpoints, message body and a separate message timestamp.
        if (detection.hasHeaderRow && detection.mapping != null) {
            return SheetContentClassification(
                SheetContentType.SMS,
                100,
                listOf("نجح كاشف أعمدة الرسائل في تحديد الأطراف أو الطرف والاتجاه، والنص، والتاريخ.")
            )
        }
        if (firstTemplate || secondTemplate) {
            return SheetContentClassification(
                SheetContentType.SMS,
                100,
                listOf("تطابق قالب تفريغ SMS معروف.")
            )
        }
        return SheetContentClassification(
            SheetContentType.UNCERTAIN,
            0,
            listOf("لم ينجح كاشف أعمدة الرسائل ولم تظهر بصمة قالب SMS مؤكدة.")
        )
    }

    private fun normalizeNameSignal(value: String): String =
        ArabicNormalizer.normalize(value.substringAfterLast('/').substringAfterLast('\\'))
            .lowercase(Locale.ROOT)
            .filter(Char::isLetterOrDigit)

    private fun isExplicitNonSmsArchiveName(value: String): Boolean {
        val normalized = normalizeNameSignal(value)
        return listOf(
            "contact", "contacts", "phonebook", "addressbook", "callhistory",
            "calllog", "callrecord", "cdr", "networkrecord",
            "سجلالمكالمات", "سجلمكالمات", "دليل الهاتف", "دفترالعناوين"
        ).any { normalized.contains(normalizeNameSignal(it)) }
    }

    private fun hasExplicitSmsName(value: String): Boolean {
        val leaf = value.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.', value)
        val normalized = normalizeNameSignal(leaf)
        return listOf(
            "sms", "message", "messages", "رسائل", "الرسائل",
            "نصية", "رسائلفورية", "دردشة"
        ).any { normalized.contains(normalizeNameSignal(it)) }
    }

    fun classify(sheet: ParsedSheetTable, fileName: String? = null): SheetContentClassification {
        val sampleRows = distributedSample(sheet.rows, SAMPLE_LIMIT)
        val detected = ColumnDetector.detectColumns(buildList {
            add(sheet.headers)
            addAll(sampleRows)
        })
        val nameColumn = suggestedNameColumn(sheet) ?: detected.detectedNameColumn
        val phoneColumns = suggestedPhoneColumns(sheet).ifEmpty { detected.detectedPhoneColumns }
        val normalizedHeaders = sheet.headers.map(::normalizeHeader)
            .filter(String::isNotBlank).toSet()
        val topRows = sheet.sourceTopRows.take(5)
        val bottomRows = sheet.sourceBottomRows.takeLast(5)
        val edgeCells = (topRows + bottomRows).flatten()
            .map(::normalizeHeader).filter(String::isNotBlank)
        val allHeaderCells = normalizedHeaders + edgeCells

        if (topRows.flatten().any { normalize(it).contains("brief message export") }) {
            return SheetContentClassification(
                SheetContentType.SMS, 100,
                listOf("عُثر على عبارة Brief Message Export ضمن أول خمسة صفوف.")
            )
        }

        val smsPrimary = smsExplicitHeaders.intersect(allHeaderCells)
        val smsGeneralMarkers = setOf("msgid", "scno", "message data")
            .intersect(allHeaderCells)
        val smsEdge = smsEdgeHeaders.intersect(edgeCells)
        val callSignals = callLogHeaders.intersect(allHeaderCells)
        val fullFirstCallSignature = firstCallLogSignature.all { it in allHeaderCells }
        val fullSecondCallSignature = secondCallLogSignature.all { it in allHeaderCells }

        if (fullFirstCallSignature || fullSecondCallSignature || callSignals.isNotEmpty()) {
            val evidence = buildList {
                if (fullFirstCallSignature) add("تطابقت ترويسات سجل المكالمات الأول كاملة.")
                if (fullSecondCallSignature) add("تطابقت ترويسات سجل المكالمات الثاني كاملة.")
                if (callSignals.isNotEmpty()) {
                    add("عُثر على مؤشر شبكة/مكالمات حاسم: " +
                        callSignals.sorted().joinToString("، ") + ".")
                }
            }
            return SheetContentClassification(SheetContentType.CALL_LOG, 100, evidence.distinct())
        }

        if (smsPrimary.isNotEmpty() || smsGeneralMarkers.isNotEmpty() ||
            smsEdge.isNotEmpty()
        ) {
            val evidence = buildList {
                if (smsPrimary.isNotEmpty()) {
                    add("عُثر على ترويسات تفريغ رسائل: " +
                        smsPrimary.sorted().joinToString("، ") + ".")
                }
                if (smsGeneralMarkers.isNotEmpty()) {
                    add("عُثر على مؤشرات سجل رسائل/شبكة حاسمة: " +
                        smsGeneralMarkers.sorted().joinToString("، ") + ".")
                }
                if (smsEdge.isNotEmpty()) {
                    add("عُثر على مؤشرات سجل رسائل عند بداية/نهاية الجدول: " +
                        smsEdge.sorted().joinToString("، ") + ".")
                }
            }
            return SheetContentClassification(SheetContentType.SMS, 100, evidence)
        }

        val hasContactStructure = nameColumn != null && phoneColumns.isNotEmpty()
        val hasStandardContactsHeaders =
            "full name" in normalizedHeaders && normalizedHeaders.any { it in mobileHeaders }
        val hasSender = normalizedHeaders.any { it in senderHeaders }
        val hasRecipient = normalizedHeaders.any { it in recipientHeaders }
        val hasExplicitBody = normalizedHeaders.any { it in messageBodyHeaders }
        val hasGenericBody = normalizedHeaders.any { it in genericBodyHeaders }
        val hasBody = hasExplicitBody || hasGenericBody
        val hasDirection = normalizedHeaders.any { it in directionHeaders }
        val hasMessageHeader = normalizedHeaders.any { it in messageHeaders }
        val hasDate = normalizedHeaders.any { it in dateHeaders }
        val hasTime = normalizedHeaders.any { it in timeHeaders }
        val hasDuration = normalizedHeaders.any { it in durationHeaders }
        val hasCallType = normalizedHeaders.any { it in callTypeHeaders }
        val hasCallDirection = normalizedHeaders.any { it in callDirectionHeaders }
        val hasDateTime = hasDate && hasTime
        val hasPhoneHeader = normalizedHeaders.any { ColumnDetector.isPhoneColumnName(it) }
        val neutralColumns = normalizedHeaders.any { it in neutralLongTextHeaders }
        val longTextRatio = longTextRatio(sampleRows, sheet.headers.size)
        val hasUnlabelledLongPayload =
            !neutralColumns && longTextRatio >= LONG_TEXT_RATIO_THRESHOLD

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
        if (hasContactStructure || hasStandardContactsHeaders) {
            val count = phoneColumns.ifEmpty { suggestedPhoneColumns(sheet) }.size
            contactEvidence += "اكتُشف عمود اسم و$count عمود/أعمدة هاتف."
            if (neutralColumns) {
                contactEvidence += "أعمدة الملاحظات أو الوصف أو تاريخ الإضافة عوملت كبيانات وصفية."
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
            isContactFileName(fileName.orEmpty()) -> SheetContentClassification(
                SheetContentType.CONTACTS, 99,
                listOf("اسم الملف يبدأ بـ Contact ولم تُكتشف أي مؤشرات رسائل أو مكالمات/شبكة.")
            )
            (hasContactStructure || hasStandardContactsHeaders) &&
                smsEvidence.isEmpty() && callEvidence.isEmpty() ->
                SheetContentClassification(
                    SheetContentType.CONTACTS, 98,
                    contactEvidence.ifEmpty {
                        listOf("تطابقت ترويسات دليل الهاتف القياسية Full Name وMobile.")
                    }
                )
            hasContactStructure || hasStandardContactsHeaders ->
                SheetContentClassification(
                    SheetContentType.UNCERTAIN, 62,
                    contactEvidence + smsEvidence + callEvidence + "توجد مؤشرات متعارضة؛ يلزم تأكيد المستخدم."
                )
            else -> SheetContentClassification(
                SheetContentType.UNCERTAIN, 35,
                (smsEvidence + callEvidence +
                    listOf("لم تُكتشف بنية اسم ورقم هاتف كافية لتأكيد أنها ورقة دليل هاتف."))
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
            val offset = (((index + 0.5) * remaining) / tailCount).toInt()
                .coerceIn(0, remaining - 1)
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

    private fun normalizeHeader(value: String): String =
        normalize(value).replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim().replace(Regex("\\s+"), " ")

    private val EXCLUDED_CONTACT_IMPORT_FILENAME_MARKERS = listOf(
        "sms",
        "callhisto",
        "message",
        "رسائل"
    )

    private const val SAMPLE_LIMIT = 100
    private const val LONG_TEXT_LENGTH = 75
    private const val LONG_TEXT_RATIO_THRESHOLD = 0.15
}
