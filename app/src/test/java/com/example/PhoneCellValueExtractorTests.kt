package com.example

import com.example.domain.importer.PhoneCellValueExtractor
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCellValueExtractorTests {
    @Test
    fun ignoresSerialAndExtractsPhoneFromSameCell() {
        assertEquals(listOf("712345678"), PhoneCellValueExtractor.extractDistinctValid("11\n712345678"))
    }

    @Test
    fun removesDuplicateNumbersSeparatedBySpace() {
        assertEquals(listOf("712345678"), PhoneCellValueExtractor.extractDistinctValid("712345678 712345678"))
    }

    @Test
    fun splitsRepeatedConcatenatedPhone() {
        assertEquals(listOf("712345678"), PhoneCellValueExtractor.extractDistinctValid("712345678712345678"))
    }

    @Test
    fun extractsNumbersFromTextAndMixedCountries() {
        assertEquals(
            listOf("712345678", "+966 50 123 4567"),
            PhoneCellValueExtractor.extractDistinctValid("الهاتف: 712345678, +966 50 123 4567")
        )
    }

    @Test
    fun rejectsGarbageWithoutAValidPhone() {
        assertEquals(emptyList<String>(), PhoneCellValueExtractor.extractDistinctValid("رقم تسلسلي 11"))
    }
}