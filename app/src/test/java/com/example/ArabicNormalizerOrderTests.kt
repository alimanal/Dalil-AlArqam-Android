package com.example

import com.example.domain.normalization.ArabicNormalizer
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class ArabicNormalizerOrderTests {
    @Test
    fun exactNameOrderRanksAboveReversedName() {
        val query = "محمد حسن"
        val (normalized, condensed) = ArabicNormalizer.normalizeAndCondense(query)
        val (exact, exactCondensed) = ArabicNormalizer.normalizeAndCondense("محمد حسن")
        val (reversed, reversedCondensed) = ArabicNormalizer.normalizeAndCondense("حسن محمد")

        val exactScore = ArabicNormalizer.computeSimilarity(normalized, condensed, exact, exactCondensed)
        val reversedScore = ArabicNormalizer.computeSimilarity(normalized, condensed, reversed, reversedCondensed)

        assertEquals(1.0, exactScore, 0.0)
        assertTrue("Reversed word order must not qualify as a normal name match.", reversedScore < 0.42)
        assertTrue("Exact order must rank above reversed order.", exactScore > reversedScore)
    }

    @Test
    fun orderedPartialNameStillMatchesWithAdditionalTrailingName() {
        val (query, compactQuery) = ArabicNormalizer.normalizeAndCondense("محمد حسن")
        val (target, compactTarget) = ArabicNormalizer.normalizeAndCondense("محمد حسن علي")
        assertTrue(
            ArabicNormalizer.computeSimilarity(query, compactQuery, target, compactTarget) >= 0.85
        )
    }
}
