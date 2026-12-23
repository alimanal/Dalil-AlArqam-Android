package com.example

import com.example.domain.normalization.PhoneNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNormalizerInternationalTests {

    @Test
    fun repeatedNormalizationOfSameInputReturnsStableResult() {
        val first = PhoneNormalizer.normalize("0771234567", "YE")
        val second = PhoneNormalizer.normalize("0771234567", "YE")
        assertEquals(first, second)
        assertEquals("+967771234567", second.normalizedPhone)
    }

    @Test
    fun resolvesSaudiCallingCodeAndArabicCountryName() {
        val normalized = PhoneNormalizer.normalize("+966501234567", "YE")

        assertTrue(normalized.isValid)
        assertTrue(normalized.isInternational)
        assertFalse(normalized.isYemeni)
        assertEquals("+966501234567", normalized.normalizedPhone)
        assertEquals("SA", normalized.countryCode)
        assertTrue(normalized.countryName.contains("السعودية"))
    }

    @Test
    fun recognizesInternationalDigitsWhenExportOmitsLeadingPlus() {
        val normalized = PhoneNormalizer.normalize("966501234567", "YE")

        assertTrue(normalized.isValid)
        assertTrue(normalized.isInternational)
        assertEquals("+966501234567", normalized.normalizedPhone)
        assertTrue(normalized.countryName.contains("السعودية"))
    }

    @Test
    fun keepsYemeniNationalNumberClassifiedAsYemeni() {
        val normalized = PhoneNormalizer.normalize("0771234567", "YE")

        assertTrue(normalized.isValid)
        assertTrue(normalized.isYemeni)
        assertFalse(normalized.isInternational)
        assertEquals("اليمن", normalized.countryName)
    }

    @Test
    fun recognizesInternationalNumbersFromSeveralRegions() {
        val examples = listOf(
            "+447911123456" to "GG",
            "+201001234567" to "EG",
            "+971501234567" to "AE",
            "+919876543210" to "IN"
        )

        examples.forEach { (number, expectedRegion) ->
            val normalized = PhoneNormalizer.normalize(number, "YE")
            assertTrue("Expected valid international number: $number", normalized.isValid)
            assertTrue("Expected international classification: $number", normalized.isInternational)
            assertEquals(expectedRegion, normalized.countryCode)
            assertTrue("Expected country display name: $number", normalized.countryName.isNotBlank())
        }
    }

    @Test
    fun resolvesCountryNameForYemeniLandlineFallback() {
        val normalized = PhoneNormalizer.normalize("01345678", "YE")

        assertTrue(normalized.isValid)
        assertTrue(normalized.isYemeni)
        assertEquals("اليمن", normalized.countryName)
    }

    @Test
    fun normalizesEveryYemeniMobileAllocationInNationalAndInternationalForms() {
        val examples = listOf(
            "0707123456" to "+967707123456",
            "0711234567" to "+967711234567",
            "0721234567" to "+967721234567",
            "0731234567" to "+967731234567",
            "0771234567" to "+967771234567",
            "0781234567" to "+967781234567",
            "+967707123456" to "+967707123456",
            "+967781234567" to "+967781234567",
            "00967711234567" to "+967711234567"
        )

        examples.forEach { (rawNumber, expectedE164) ->
            val normalized = PhoneNormalizer.normalize(rawNumber, "YE")
            assertTrue("Expected Yemeni mobile to be valid: $rawNumber", normalized.isValid)
            assertEquals("Wrong E.164 result for $rawNumber", expectedE164, normalized.normalizedPhone)
            assertEquals("YE", normalized.countryCode)
            assertTrue("Expected Yemeni classification for $rawNumber", normalized.isYemeni)
            assertFalse("Yemeni number must not be classified as international: $rawNumber", normalized.isInternational)
            assertEquals("اليمن", normalized.countryName)
        }
    }

    @Test
    fun malformedForeignLikeValueRemainsInvalidInsteadOfGuessingCountry() {
        val normalized = PhoneNormalizer.normalize("123456", "YE")

        assertFalse(normalized.isValid)
        assertTrue(normalized.countryName.isBlank())
    }
}
