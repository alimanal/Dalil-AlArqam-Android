package com.example

import com.example.domain.normalization.PhoneNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNormalizerInternationalTests {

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
    fun malformedForeignLikeValueRemainsInvalidInsteadOfGuessingCountry() {
        val normalized = PhoneNormalizer.normalize("123456", "YE")

        assertFalse(normalized.isValid)
        assertTrue(normalized.countryName.isBlank())
    }
}
