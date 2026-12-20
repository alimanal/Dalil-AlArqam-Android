package com.example

import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.sms.SmsPhoneLookupTokens
import com.example.domain.sms.SmsPhoneReferenceMatcher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsPhoneReferenceMatcherTests {
    private val tokens = SmsPhoneLookupTokens.from(
        PhoneNormalizer.normalize("+967771234567", "YE")
    )

    @Test
    fun matchesNationalInternationalAndInternational00Formats() {
        assertTrue(SmsPhoneReferenceMatcher.containsReference("الرقم 771234567", tokens))
        assertTrue(SmsPhoneReferenceMatcher.containsReference("اتصل على +967771234567", tokens))
        assertTrue(SmsPhoneReferenceMatcher.containsReference("اتصل على 00967771234567", tokens))
        assertTrue(SmsPhoneReferenceMatcher.containsReference("0771 234 567", tokens))
        assertTrue(SmsPhoneReferenceMatcher.containsReference("0771-234-567", tokens))
    }

    @Test
    fun matchesArabicIndicAndEasternArabicDigits() {
        assertTrue(SmsPhoneReferenceMatcher.containsReference("الرقم ٠٧٧١٢٣٤٥٦٧", tokens))
        assertTrue(SmsPhoneReferenceMatcher.containsReference("الرقم ۰۷۷۱۲۳۴۵۶۷", tokens))
    }

    @Test
    fun doesNotMatchAsSubstringOfLongerNumber() {
        assertFalse(SmsPhoneReferenceMatcher.containsReference("97712345678", tokens))
        assertFalse(SmsPhoneReferenceMatcher.containsReference("7712345678", tokens))
    }
}
