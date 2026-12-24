package com.example

import com.example.domain.sms.SmsImportFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsImportFilterTests {

    @Test
    fun knownYemeniCarrierSenderIsExcluded() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "سبأفون",
                receiver = "777123456",
                body = "تم تحديث خدماتك"
            )
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.KNOWN_CARRIER_SENDER, result.reason)
        assertFalse(result.shouldImport)
    }

    @Test
    fun carrierSenderWithServiceSuffixIsExcluded() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message("YOU Service", "777123456", "تم تفعيل الخدمة")
        )
        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
    }

    @Test
    fun carrierAliasMatchingIgnoresArabicDiacriticsAndSpacing() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message("Yemen Mobile", "777123456", "تنبيه من الشبكة")
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
    }

    @Test
    fun clearArabicAdvertisementIsExcluded() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "777123456",
                receiver = "711234567",
                body = "عرض خاص لفترة محدودة! اشترك الآن واحصل على هدية مجانية"
            )
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.CLEAR_ADVERTISEMENT, result.reason)
    }

    @Test
    fun automatedBundleRenewalNoticeIsExcluded() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "777123456",
                receiver = "711234567",
                body = "تم تجديد الباقة بنجاح. رصيدك المتبقي 500"
            )
        )

        assertEquals(SmsImportFilter.Decision.REVIEW, result.decision)
    }

    @Test
    fun ordinaryPersonalConversationIsKept() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "777123456",
                receiver = "711234567",
                body = "وصلت البيت، هل أنت قريب؟"
            )
        )

        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
        assertTrue(result.shouldImport)
    }

    @Test
    fun ambiguousMentionOfOfferIsKeptForReview() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "777123456",
                receiver = "711234567",
                body = "شفت العرض الذي أرسلته لك؟"
            )
        )

        assertEquals(SmsImportFilter.Decision.REVIEW, result.decision)
        assertTrue(result.shouldImport)
    }

    @Test
    fun verificationCodeIsNeverDroppedAsAnAdvertisement() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "777123456",
                receiver = "711234567",
                body = "Your verification code is 123456"
            )
        )

        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
    }

    @Test
    fun explicitAllowlistOverridesCarrierFiltering() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message("YOU", "777123456", "رسالة أريد الاحتفاظ بها"),
            SmsImportFilter.Settings(allowedSenders = setOf("you"))
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.KNOWN_CARRIER_SENDER, result.reason)
    }

    @Test
    fun allowlistedPhraseOverridesAdvertisementFiltering() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "777123456",
                receiver = "711234567",
                body = "عرض خاص لفترة محدودة - احتفظ بهذه الرسالة المهمة"
            ),
            SmsImportFilter.Settings(allowedPhrases = setOf("هذه الرسالة المهمة"))
        )

        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
        assertEquals(SmsImportFilter.Reason.ALLOWLISTED_CONTENT, result.reason)
    }

    @Test
    fun carrierAndAdvertisementFiltersCanBeDisabledIndependently() {
        val carrier = SmsImportFilter.classify(
            SmsImportFilter.Message("YOU", "777123456", "رسالة شبكة"),
            SmsImportFilter.Settings(excludeKnownCarriers = false)
        )
        val ad = SmsImportFilter.classify(
            SmsImportFilter.Message("777123456", "711234567", "عرض خاص لفترة محدودة"),
            SmsImportFilter.Settings(excludeAdvertisements = false)
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, carrier.decision)
        assertEquals(SmsImportFilter.Reason.NON_PERSONAL_ENDPOINT, carrier.reason)
        assertEquals(SmsImportFilter.Decision.KEEP, ad.decision)
    }
    @Test
    fun acceptsValidYemeniLandlineAndInternationalNumbersButRejectsShortServiceIds() {
        val yemeniMobile = SmsImportFilter.classify(
            SmsImportFilter.Message("+967771234567", "00967711234567", "مرحبا")
        )
        val yemeniLandline = SmsImportFilter.classify(
            SmsImportFilter.Message("01345678", "777123456", "رسالة")
        )
        val mixedInternational = SmsImportFilter.classify(
            SmsImportFilter.Message("777123456", "+966501234567", "رسالة")
        )
        val shortServiceId = SmsImportFilter.classify(
            SmsImportFilter.Message("101", "777123456", "رسالة خدمة")
        )

        assertEquals(SmsImportFilter.Decision.KEEP, yemeniMobile.decision)
        assertEquals(SmsImportFilter.Decision.KEEP, yemeniLandline.decision)
        assertEquals(SmsImportFilter.Decision.KEEP, mixedInternational.decision)
        assertEquals(SmsImportFilter.Reason.INTERNATIONAL_PERSONAL_ENDPOINT, mixedInternational.reason)
        assertTrue(mixedInternational.explanation.contains("السعودية"))
        assertEquals(SmsImportFilter.Reason.NON_PERSONAL_ENDPOINT, shortServiceId.reason)
    }

    @Test
    fun internationalConversationIsRetainedAndCountryIsReportedInArabic() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "+966501234567",
                receiver = "+966551234567",
                body = "سأصل بعد عشر دقائق"
            )
        )

        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
        assertEquals(SmsImportFilter.Reason.INTERNATIONAL_PERSONAL_ENDPOINT, result.reason)
        assertTrue(result.explanation.contains("السعودية"))
    }

    @Test fun excludesSabafonMissedCallNoticeEvenWhenSenderIsNumeric() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "+967712598216",
                receiver = "777123456",
                body = "لديك (1) مكالمة فائتة من +967712598216 في 03/11 01:32 PM"
            )
        )
        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.MISSED_CALL_NOTIFICATION, result.reason)
    }

    @Test fun excludesYemenMobileMissedCallNoticeWithArabicDigits() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "779849372",
                receiver = "777123456",
                body = "لديك مكالمة مفقودة من ٧٧٩٨٤٩٣٧٢ في ٢٠٢٢.٠٤.٠٣ الساعة ٢٠:٠٣:١٥"
            )
        )
        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.MISSED_CALL_NOTIFICATION, result.reason)
    }

    @Test fun missedCallNotificationRuleCanBeDisabled() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message("779849372", "777123456", "لديك مكالمة مفقودة من 779849372"),
            SmsImportFilter.Settings(excludeMissedCallNotifications = false)
        )
        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
    }


    @Test
    fun excludesYouMtnMissedCallNoticeWithNumericSenderAndRepeatedCallCount() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "779849372",
                receiver = "777123456",
                body = "779849372 اتصل بك في 03/11/2026 عدد المرات 2"
            )
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
        assertEquals(SmsImportFilter.Reason.MISSED_CALL_NOTIFICATION, result.reason)
    }

    @Test
    fun hotPathNormalizationRemainsStableAcrossRepeatedMessages() {
        repeat(200) {
            val personal = SmsImportFilter.classify(
                SmsImportFilter.Message("777123456", "711234567", "وصلت البيت، هل أنت قريب؟")
            )
            val otp = SmsImportFilter.classify(
                SmsImportFilter.Message("777123456", "711234567", "Your verification code is 123456")
            )
            assertEquals(SmsImportFilter.Decision.KEEP, personal.decision)
            assertEquals(SmsImportFilter.Decision.KEEP, otp.decision)
        }
    }


}
