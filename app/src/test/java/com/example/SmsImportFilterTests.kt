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
                sender = "PromoCenter",
                receiver = "777123456",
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
                sender = "ServiceCenter",
                receiver = "777123456",
                body = "تم تجديد الباقة بنجاح. رصيدك المتبقي 500"
            )
        )

        assertEquals(SmsImportFilter.Decision.EXCLUDE, result.decision)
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
                sender = "UnknownSender",
                receiver = "777123456",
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

        assertEquals(SmsImportFilter.Decision.KEEP, result.decision)
        assertEquals(SmsImportFilter.Reason.ALLOWLISTED_SENDER, result.reason)
    }

    @Test
    fun allowlistedPhraseOverridesAdvertisementFiltering() {
        val result = SmsImportFilter.classify(
            SmsImportFilter.Message(
                sender = "PromoCenter",
                receiver = "777123456",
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
            SmsImportFilter.Message("PromoCenter", "777123456", "عرض خاص لفترة محدودة"),
            SmsImportFilter.Settings(excludeAdvertisements = false)
        )

        assertEquals(SmsImportFilter.Decision.KEEP, carrier.decision)
        assertEquals(SmsImportFilter.Decision.KEEP, ad.decision)
    }
}
