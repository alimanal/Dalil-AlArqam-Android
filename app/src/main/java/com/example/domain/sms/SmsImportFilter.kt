package com.example.domain.sms

import java.util.Locale
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.NormalizedPhoneResult
import com.example.domain.normalization.ArabicNormalizer

/**
 * Conservative import-time SMS archive filter.
 *
 * Only high-confidence carrier/advertising messages are excluded. Ambiguous messages
 * remain importable so that personal conversations are never silently lost.
 */
object SmsImportFilter {

    private val excludedFileNameMarkers = listOf("logs", "gmail", "report")

    /**
     * Fast filename-only exclusion for known non-SMS exports.
     * Partial matching is intentional and case-insensitive: legacy exports commonly append
     * years or other text directly to these markers (for example Logs2025 or MonthlyReport).
     * Always use ROOT locale so device language cannot change the exclusion decision.
     */
    fun isExcludedFileName(fileName: String): Boolean {
        val leafName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val normalizedName = leafName.lowercase(Locale.ROOT)
        return excludedFileNameMarkers.any { marker -> normalizedName.contains(marker) }
    }

    private val MISSED_CALL_NUMBER_REGEX = Regex("""(?<!\d)\d{7,15}(?!\d)""")
    private val YOU_MTN_NOTICE_REGEX = Regex("""^\d{7,15}\s+اتصل بك في\b""")
    private val BODY_WHITESPACE_REGEX = Regex("""\s+""")
    private val ARABIC_DIACRITICS_REGEX = Regex("""[\u064B-\u065F\u0670]""")
    private val TOKEN_SEPARATOR_REGEX = Regex("""[\p{Punct}\p{Z}\s]+""")


    enum class Decision {
        KEEP,
        EXCLUDE,
        REVIEW
    }

    enum class Reason {
        ALLOWLISTED_SENDER,
        ALLOWLISTED_CONTENT,
        KNOWN_CARRIER_SENDER,
        NON_PERSONAL_ENDPOINT,
        INTERNATIONAL_PERSONAL_ENDPOINT,
        CLEAR_ADVERTISEMENT,
        POSSIBLE_ADVERTISEMENT,
        MISSED_CALL_NOTIFICATION,
        PERSONAL_OR_UNCLASSIFIED
    }

    data class Message(
        val sender: String,
        val receiver: String,
        val body: String
    )

    data class Settings(
        /** Exact sender IDs that must always be kept, even if they match a carrier alias. */
        val allowedSenders: Set<String> = emptySet(),
        /** Phrases whose presence explicitly overrides all automatic exclusion rules. */
        val allowedPhrases: Set<String> = emptySet(),
        /** Set false to retain carrier-originated messages in the archive. */
        val excludeKnownCarriers: Boolean = true,
        /** Set false to retain messages classified as clear advertisements. */
        val excludeAdvertisements: Boolean = true,
        val excludeMissedCallNotifications: Boolean = true
    ) {
        // Settings are immutable for one import task; normalize their allowlists once.
        internal val normalizedAllowedSenders: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
            allowedSenders.map { SmsImportFilter.normalizeToken(it) }.filter(String::isNotEmpty).toSet()
        }
        internal val normalizedAllowedPhrases: List<String> by lazy(LazyThreadSafetyMode.NONE) {
            allowedPhrases.map {
                SmsImportFilter.normalizeBody(ArabicNormalizer.normalize(it))
            }.filter(String::isNotEmpty)
        }
    }

    data class Result(
        val decision: Decision,
        val reason: Reason,
        val explanation: String
    ) {
        val shouldImport: Boolean
            get() = decision != Decision.EXCLUDE
    }

    private val carrierSenderAliases = setOf(
        "you", "you telecom", "youtel", "you tel", "يو", "يو تيليكوم",
        "سبأفون", "سبافون", "saba", "sabafon", "saba fon",
        "يمن موبايل", "yemen mobile", "yemenmobile", "ymobile",
        "y telecom", "ytelecom", "y telecom company", "تيليكوم",
        "يمن 4g", "yemen 4g", "yemen4g", "tele yemen", "teleyemen", "تليمن"
    ).map(::normalizeToken).toSet()

    private val otpOrSecurityPatterns = listOf(
        Regex("""(?iu)\b(?:otp|one[ -]?time password|verification code|security code)\b"""),
        Regex("""(?iu)(رمز|كود)\s*(التحقق|التاكيد|الدخول|الامان)"""),
        Regex("""(?iu)(رمزك|كودك)\s*(هو|:)""")
    )

    private val promotionalSignals = listOf(
        Regex("""(?iu)(عرض حصري|عروضنا|عرض خاص|لفترة محدودة|خصم يصل|تخفيضات|تسوق الان|اشترك الان|اطلب الان|اربح معنا|اربح جائزة|فرصة للفوز|هدية مجانية|مجانا لفترة|كود خصم)"""),
        Regex("""(?iu)\b(?:special offer|limited time|exclusive offer|discount|sale|buy now|subscribe now|claim your|free gift|win a prize|promo code)\b"""),
        Regex("""(?iu)(للاشتراك|للتفعيل|للطلب|للاستفادة)\s*(ارسل|ارسل|اضغط|اتصل|زر|ادخل|ادخل)"""),
        Regex("""(?iu)(ارسل|ارسل)\s+\d{1,5}\s+(الي|الى|لـ|على)"""),
        Regex("""(?iu)(اضغط هنا|الرابط التالي|زوروا موقع|تابع العرض|سارع بالحجز|لا تفوت الفرصة|خصم\s*(?:حتى|يصل الي)?\s*\d+\s*%|خصم\s*\d+)""")
    )

    private val weakPromotionalSignals = listOf(
        Regex("""(?iu)(رصيدك|باقتك|اشترك|اشتراك|باقة|خصم|عرض|تخفيض|إعلان|اعلان|تسويق)"""),
        Regex("""(?iu)\b(?:offer|subscribe|promotion|advertisement|bundle|package)\b""")
    )

    private val clearServiceNoticePatterns = listOf(
        Regex("""(?iu)(تم تفعيل|تم تجديد|تم ايقاف|تم ايقاف|تم خصم|تم اضافة|تم اضافة)\s*.{0,35}(الباقة|الخدمة|الاشتراك|الرصيد)"""),
        Regex("""(?iu)(استهلاكك|المتبقي من رصيدك|رصيدك المتبقي|صلاحية باقتك|موعد تجديد باقتك)"""),
        Regex("""(?iu)(فاتورتك المستحقة|تم استلام طلبك|رقم طلبك|تم تنفيذ العملية بنجاح)""")
    )

    /**
     * Applies the same high-confidence exclusions to messages whose peer is a short code
     * or alpha sender ID rather than a dialable phone number. Those endpoints remain
     * reviewable, but known carrier/advertising/missed-call notices must still be excluded.
     */
    internal fun classifyUnverifiedEndpointNormalized(
        message: Message,
        senderToken: String,
        normalizedBody: String,
        settings: Settings = Settings()
    ): Result {
        if (senderToken.isNotEmpty() && senderToken in settings.normalizedAllowedSenders) {
            return Result(Decision.KEEP, Reason.ALLOWLISTED_SENDER, "المرسل موجود في قائمة الاحتفاظ.")
        }
        if (settings.normalizedAllowedPhrases.any(normalizedBody::contains)) {
            return Result(Decision.KEEP, Reason.ALLOWLISTED_CONTENT, "الرسالة تحتوي على عبارة موجودة في قائمة الاحتفاظ.")
        }
        if (settings.excludeKnownCarriers && isKnownCarrierSender(senderToken)) {
            return Result(Decision.EXCLUDE, Reason.KNOWN_CARRIER_SENDER, "رسالة واردة من معرّف معروف لشركة اتصالات.")
        }
        if (otpOrSecurityPatterns.any { it.containsMatchIn(normalizedBody) }) {
            return Result(Decision.KEEP, Reason.PERSONAL_OR_UNCLASSIFIED, "رسالة تحقق أو رمز أمان؛ تم الاحتفاظ بها.")
        }
        if (settings.excludeMissedCallNotifications && isMissedCallNotificationNormalized(normalizedBody)) {
            return Result(Decision.EXCLUDE, Reason.MISSED_CALL_NOTIFICATION, "إشعار آلي بمكالمة فائتة أو مفقودة.")
        }

        val strongSignals = promotionalSignals.count { it.containsMatchIn(normalizedBody) }
        val hasWeakSignal = weakPromotionalSignals.any { it.containsMatchIn(normalizedBody) }
        val hasClearServiceNotice = clearServiceNoticePatterns.any { it.containsMatchIn(normalizedBody) }
        val senderIsAlphaId = !looksLikePhoneNumber(message.sender)
        if (settings.excludeAdvertisements &&
            (strongSignals >= 1 || (hasWeakSignal && senderIsAlphaId && hasClearServiceNotice))
        ) {
            return Result(Decision.EXCLUDE, Reason.CLEAR_ADVERTISEMENT, "محتوى ترويجي أو إشعار خدمة آلي واضح.")
        }
        if (strongSignals == 0 && hasWeakSignal) {
            return Result(Decision.REVIEW, Reason.POSSIBLE_ADVERTISEMENT, "توجد كلمة قد تكون ترويجية؛ احتُفظ بالرسالة لتجنب حذف رسالة شخصية.")
        }
        return Result(
            Decision.REVIEW,
            Reason.NON_PERSONAL_ENDPOINT,
            "معرّف الطرف ليس رقماً هاتفياً قابلاً للتحقق؛ تم الاحتفاظ بالرسالة للمراجعة."
        )
    }

    /**
     * Conservative classifier for a handset export where the handset owner is known
     * by name but no verified phone number is available. The contact endpoint must
     * still be a valid phone; no synthetic number is introduced for the owner.
     */
    fun classifyWithUnknownOwner(
        peerPhone: String,
        body: String,
        peerIsSender: Boolean,
        settings: Settings = Settings()
    ): Result {
        val peer = PhoneNormalizer.normalize(peerPhone, "YE")
        val senderToken = if (peerIsSender) normalizeToken(peerPhone) else ""
        val normalizedBody = normalizeBody(ArabicNormalizer.normalize(body))
        return classifyWithUnknownOwnerNormalized(
            peer = peer,
            peerIsSender = peerIsSender,
            senderToken = senderToken,
            normalizedBody = normalizedBody,
            settings = settings
        )
    }

    internal fun classifyWithUnknownOwnerNormalized(
        peer: NormalizedPhoneResult,
        peerIsSender: Boolean,
        senderToken: String,
        normalizedBody: String,
        settings: Settings = Settings()
    ): Result {
        if (!peer.isValid) {
            return Result(
                Decision.EXCLUDE,
                Reason.NON_PERSONAL_ENDPOINT,
                "رقم جهة الاتصال غير صالح؛ لا يمكن حفظ طرف الرسالة بأمان."
            )
        }

        if (settings.excludeKnownCarriers && peerIsSender && isKnownCarrierSender(senderToken)) {
            return Result(Decision.EXCLUDE, Reason.KNOWN_CARRIER_SENDER, "رسالة واردة من معرّف معروف لشركة اتصالات.")
        }
        if (peerIsSender && senderToken in settings.normalizedAllowedSenders) {
            return Result(Decision.KEEP, Reason.ALLOWLISTED_SENDER, "المرسل موجود في قائمة الاحتفاظ.")
        }
        if (settings.normalizedAllowedPhrases.any(normalizedBody::contains)
        ) {
            return Result(Decision.KEEP, Reason.ALLOWLISTED_CONTENT, "الرسالة تحتوي على عبارة موجودة في قائمة الاحتفاظ.")
        }
        if (otpOrSecurityPatterns.any { it.containsMatchIn(normalizedBody) }) {
            return Result(Decision.KEEP, Reason.PERSONAL_OR_UNCLASSIFIED, "رسالة تحقق أو رمز أمان؛ تم الاحتفاظ بها.")
        }

        if (settings.excludeMissedCallNotifications && isMissedCallNotificationNormalized(normalizedBody)) {
            return Result(Decision.EXCLUDE, Reason.MISSED_CALL_NOTIFICATION, "إشعار آلي بمكالمة فائتة أو مفقودة.")
        }

        val strongSignals = promotionalSignals.count { it.containsMatchIn(normalizedBody) }
        val hasWeakSignal = weakPromotionalSignals.any { it.containsMatchIn(normalizedBody) }
        val hasClearServiceNotice = clearServiceNoticePatterns.any { it.containsMatchIn(normalizedBody) }
        // The unknown endpoint is the handset owner, not an inferred service sender.
        val senderIsAlphaId = false

        if (settings.excludeAdvertisements &&
            (strongSignals >= 1 || (hasWeakSignal && senderIsAlphaId && hasClearServiceNotice))
        ) {
            return Result(Decision.EXCLUDE, Reason.CLEAR_ADVERTISEMENT, "محتوى ترويجي أو إشعار خدمة آلي واضح.")
        }
        if (strongSignals == 0 && hasWeakSignal) {
            return Result(Decision.REVIEW, Reason.POSSIBLE_ADVERTISEMENT, "توجد كلمة قد تكون ترويجية؛ احتُفظ بالرسالة لتجنب حذف رسالة شخصية.")
        }

        return if (peer.isInternational) {
            Result(
                Decision.KEEP,
                Reason.INTERNATIONAL_PERSONAL_ENDPOINT,
                "تم التحقق من رقم جهة الاتصال الدولي والاحتفاظ بالرسالة. الدولة: ${peer.countryName}."
            )
        } else {
            Result(Decision.KEEP, Reason.PERSONAL_OR_UNCLASSIFIED, "تم التحقق من رقم جهة الاتصال؛ رقم صاحب الهاتف غير متاح.")
        }
    }

    fun classify(message: Message, settings: Settings = Settings()): Result {
        val senderToken = normalizeToken(message.sender)
        val normalizedBody = normalizeBody(ArabicNormalizer.normalize(message.body))
        val senderPhone = PhoneNormalizer.normalize(message.sender, "YE")
        val receiverPhone = PhoneNormalizer.normalize(message.receiver, "YE")
        return classifyNormalized(
            message = message,
            senderPhone = senderPhone,
            receiverPhone = receiverPhone,
            senderToken = senderToken,
            normalizedBody = normalizedBody,
            settings = settings
        )
    }

    internal fun normalizedSenderToken(value: String): String = normalizeToken(value)

    internal fun normalizedBodyForFiltering(value: String): String =
        normalizeBody(ArabicNormalizer.normalize(value))

    /** Reuses phone and text normalization already performed by the spreadsheet row mapper. */
    internal fun classifyNormalized(
        message: Message,
        senderPhone: NormalizedPhoneResult,
        receiverPhone: NormalizedPhoneResult,
        senderToken: String,
        normalizedBody: String,
        settings: Settings = Settings()
    ): Result {
        val sender = senderToken
        val body = normalizedBody
        if (settings.excludeKnownCarriers && isKnownCarrierSender(sender)) {
            return Result(Decision.EXCLUDE, Reason.KNOWN_CARRIER_SENDER, "رسالة واردة من معرّف معروف لشركة اتصالات.")
        }

        if (!senderPhone.isValid || !receiverPhone.isValid) {
            return Result(
                Decision.EXCLUDE,
                Reason.NON_PERSONAL_ENDPOINT,
                "تعذر التحقق من أحد طرفي الرسالة كرقم هاتف صالح. استخدم رمز الدولة للأرقام الدولية."
            )
        }
        val internationalCountries = listOf(senderPhone, receiverPhone)
            .filter { it.isInternational }
            .map { it.countryName }
            .filter(String::isNotBlank)
            .distinct()

        if (sender.isNotEmpty() && sender in settings.normalizedAllowedSenders) {
            return Result(Decision.KEEP, Reason.ALLOWLISTED_SENDER, "المرسل موجود في قائمة الاحتفاظ.")
        }

        if (settings.normalizedAllowedPhrases.any(body::contains)) {
            return Result(Decision.KEEP, Reason.ALLOWLISTED_CONTENT, "الرسالة تحتوي على عبارة موجودة في قائمة الاحتفاظ.")
        }

        // Security codes are not advertisements. Preserve them even when the body contains
        // generic marketing vocabulary or a link.
        if (otpOrSecurityPatterns.any { it.containsMatchIn(body) }) {
            return Result(Decision.KEEP, Reason.PERSONAL_OR_UNCLASSIFIED, "رسالة تحقق أو رمز أمان؛ تم الاحتفاظ بها.")
        }

        if (settings.excludeMissedCallNotifications && isMissedCallNotificationNormalized(body)) {
            return Result(Decision.EXCLUDE, Reason.MISSED_CALL_NOTIFICATION, "إشعار آلي بمكالمة فائتة أو مفقودة.")
        }

        val strongSignals = promotionalSignals.count { it.containsMatchIn(body) }
        val hasWeakSignal = weakPromotionalSignals.any { it.containsMatchIn(body) }
        val hasClearServiceNotice = clearServiceNoticePatterns.any { it.containsMatchIn(body) }
        val senderIsAlphaId = !looksLikePhoneNumber(message.sender)

        if (settings.excludeAdvertisements && (strongSignals >= 1 || (hasWeakSignal && senderIsAlphaId && hasClearServiceNotice))) {
            return Result(Decision.EXCLUDE, Reason.CLEAR_ADVERTISEMENT, "محتوى ترويجي أو إشعار خدمة آلي واضح.")
        }

        if (strongSignals == 0 && hasWeakSignal) {
            return Result(Decision.REVIEW, Reason.POSSIBLE_ADVERTISEMENT, "توجد كلمة قد تكون ترويجية؛ احتُفظ بالرسالة لتجنب حذف رسالة شخصية.")
        }

        return if (internationalCountries.isNotEmpty()) {
            Result(
                Decision.KEEP,
                Reason.INTERNATIONAL_PERSONAL_ENDPOINT,
                "تم التحقق من الرقم الدولي والاحتفاظ بالرسالة. الدولة: ${internationalCountries.joinToString("، ")}."
            )
        } else {
            Result(Decision.KEEP, Reason.PERSONAL_OR_UNCLASSIFIED, "لا توجد مؤشرات كافية للاستبعاد؛ تم الاحتفاظ بالرسالة.")
        }
    }

    internal fun isMissedCallNotification(body: String): Boolean =
        isMissedCallNotificationNormalized(normalizeBody(ArabicNormalizer.normalize(body)))

    private fun isMissedCallNotificationNormalized(normalized: String): Boolean {
        // normalized input avoids running Arabic/whitespace normalization a second time per row.
        val hasMissedCallPhrase = MISSED_CALL_PHRASES.any(normalized::contains)
        val hasFromMarker = normalized.split(' ').contains("من")
        val hasCallerNumber = MISSED_CALL_NUMBER_REGEX
            .containsMatchIn(ArabicNormalizer.normalizeDigitsToAscii(normalized))
        val youMtnNotice = YOU_MTN_NOTICE_REGEX
            .containsMatchIn(normalized) &&
            (normalized.contains("عددالمرات") || normalized.contains("عدد المرات"))
        val mawjoodNotice = normalized.contains("missed call s") &&
            normalized.contains("mawjood service")
        return youMtnNotice || mawjoodNotice ||
            (hasMissedCallPhrase && hasFromMarker && hasCallerNumber)
    }

    private val MISSED_CALL_PHRASES = listOf(
        "مكالمة فائتة",
        "مكالمة مفقودة",
        "مكالمات فائتة",
        "مكالمات مفقودة"
    ).map(ArabicNormalizer::normalize).map(::normalizeBody)

    private fun isKnownCarrierSender(sender: String): Boolean =
        carrierSenderAliases.any { alias ->
            sender == alias || sender.startsWith("$alias ") || sender.endsWith(" $alias")
        }

    fun shouldImport(message: Message, settings: Settings = Settings()): Boolean =
        classify(message, settings).shouldImport

    private fun normalizeBody(value: String): String =
        normalizeToken(value).replace(BODY_WHITESPACE_REGEX, " ")

    private fun normalizeToken(value: String): String {
        val asciiDigits = value.map { ch ->
            when (ch) {
                in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
                in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
                else -> ch
            }
        }.joinToString("")
        return asciiDigits
            .lowercase(Locale.ROOT)
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ى', 'ي')
            .replace(ARABIC_DIACRITICS_REGEX, "")
            .replace(TOKEN_SEPARATOR_REGEX, " ")
            .trim()
    }

    fun isYemeniMobileNumber(value: String): Boolean {
        val ascii = value.map { ch ->
            when (ch) {
                in '٠'..'٩' -> ('0'.code + ch.code - '٠'.code).toChar()
                in '۰'..'۹' -> ('0'.code + ch.code - '۰'.code).toChar()
                else -> ch
            }
        }.joinToString("")
        var digits = ascii.filter(Char::isDigit)
        if (digits.startsWith("00967")) digits = digits.removePrefix("00967")
        else if (digits.startsWith("967") && digits.length == 12) digits = digits.removePrefix("967")
        if (digits.length == 10 && digits.startsWith("0")) digits = digits.drop(1)
        return digits.length == 9 && listOf("70", "71", "72", "73", "77", "78").any(digits::startsWith)
    }

    private fun looksLikePhoneNumber(value: String): Boolean {
        val compact = value.filterNot { it.isWhitespace() || it in "+()-./" }
        return compact.length in 6..16 && compact.all(Char::isDigit)
    }
}
