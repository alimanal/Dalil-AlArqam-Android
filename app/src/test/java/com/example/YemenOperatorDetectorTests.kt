package com.example

import com.example.domain.normalization.YemenLineType
import com.example.domain.normalization.YemenOperator
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenPrefixEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YemenOperatorDetectorTests {

    @Test
    fun detectsAllAgreedYemeniMobilePrefixes() {
        val cases = listOf(
            "707123456" to YemenOperator.Y_TELECOM,
            "711234567" to YemenOperator.SABAFON,
            "721234567" to YemenOperator.SABAFON,
            "731234567" to YemenOperator.YOU,
            "771234567" to YemenOperator.YEMEN_MOBILE,
            "781234567" to YemenOperator.YEMEN_MOBILE
        )

        cases.forEach { (number, expected) ->
            val result = YemenOperatorDetector.detect(number)
            assertEquals("Wrong operator for $number", expected, result.operator)
            assertEquals("Wrong line type for $number", YemenLineType.MOBILE, result.lineType)
        }
    }

    @Test
    fun acceptsInternationalAndArabicIndicMobileNumberFormats() {
        assertEquals(
            YemenOperator.SABAFON,
            YemenOperatorDetector.detect("+967 ٧١١ ٢٣٤ ٥٦٧").operator
        )
        assertEquals(
            YemenOperator.YEMEN_MOBILE,
            YemenOperatorDetector.detect("00967-77-123-4567").operator
        )
        assertEquals(
            YemenOperator.Y_TELECOM,
            YemenOperatorDetector.detect("0707123456").operator
        )
    }

    @Test
    fun identifiesReportedYemen4gFixedWirelessRangeSeparately() {
        listOf("101123456", "0101123456", "+967101123456", "00967101123456").forEach { number ->
            val result = YemenOperatorDetector.detect(number)
            assertEquals("Wrong operator for $number", YemenOperator.TELEYEMEN_4G, result.operator)
            assertEquals(YemenLineType.FIXED_WIRELESS_4G, result.lineType)
            assertEquals(YemenPrefixEvidence.LOCAL_REPORT, result.evidence)
        }
    }

    @Test
    fun keepsYemeniFixedLandlinesOutOfMobileRules() {
        listOf("01234567", "07234567", "1234567", "7234567").forEach { number ->
            val result = YemenOperatorDetector.detect(number)
            assertEquals("Wrong line type for fixed number $number", YemenLineType.FIXED_LANDLINE, result.lineType)
            assertEquals(YemenOperator.PUBLIC_TELECOM_FIXED, result.operator)
        }
    }

    @Test
    fun identifiesThurayaSharedInternationalCode() {
        listOf("+8821612345678", "008821612345678").forEach { number ->
            val result = YemenOperatorDetector.detect(number)
            assertEquals(YemenOperator.THURAYA, result.operator)
            assertEquals(YemenLineType.SATELLITE, result.lineType)
            assertEquals(YemenPrefixEvidence.ITU_E164_SHARED_CODE, result.evidence)
        }
    }

    @Test
    fun detectsCarrierAsSoonAsItsPrefixIsTyped() {
        val cases = listOf(
            "70" to YemenOperator.Y_TELECOM,
            "077" to YemenOperator.YEMEN_MOBILE,
            "71" to YemenOperator.SABAFON,
            "72" to YemenOperator.SABAFON,
            "73" to YemenOperator.YOU,
            "77" to YemenOperator.YEMEN_MOBILE,
            "78" to YemenOperator.YEMEN_MOBILE,
            "0101" to YemenOperator.TELEYEMEN_4G,
            "+96770" to YemenOperator.Y_TELECOM,
            "0096771" to YemenOperator.SABAFON,
            "+88216" to YemenOperator.THURAYA
        )
        cases.forEach { (prefix, expected) ->
            assertEquals("Wrong early carrier for $prefix", expected,
                YemenOperatorDetector.detectPrefix(prefix).operator)
        }
    }

    @Test
    fun doesNotGuessFromIncompleteOrUnknownPrefix() {
        listOf("", "0", "07", "9", "79", "+967", "00967").forEach { prefix ->
            assertEquals(YemenOperator.UNKNOWN,
                YemenOperatorDetector.detectPrefix(prefix).operator)
        }
    }

    @Test
    fun doesNotGuessUnknownPrefixes() {
        val result = YemenOperatorDetector.detect("799123456")
        assertEquals(YemenOperator.UNKNOWN, result.operator)
        assertEquals(YemenLineType.UNKNOWN, result.lineType)
        assertTrue(result.isPrefixBased)
    }
}
