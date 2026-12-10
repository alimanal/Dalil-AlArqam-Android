package com.example

import com.example.domain.normalization.ArabicNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicNameMatchingTests {
    @Test
    fun exactNameOrderScoresAboveReversedFtsCandidate() {
        val exact = ArabicNormalizer.computeNameMatchScore("محمد حسن", "محمد حسن")
        val reversed = ArabicNormalizer.computeNameMatchScore("محمد حسن", "حسن محمد")

        assertEquals(1.0, exact, 0.0)
        assertTrue("An FTS candidate with reversed words must be rejected.", reversed < 0.42)
        assertTrue(exact > reversed)
    }

    @Test
    fun partialOrderedNameMatchesWhenCandidateHasTrailingName() {
        val score = ArabicNormalizer.computeNameMatchScore("محمد حسن", "محمد حسن علي")
        assertTrue(score >= 0.85)
    }

    @Test
    fun normalizedArabicVariantsKeepTheirOrderedMatch() {
        val score = ArabicNormalizer.computeNameMatchScore("أحمد محمد", "احمد مُحَمَّد")
        assertTrue(score >= 0.97)
    }

    @Test
    fun namesWithAllWordsButDifferentThreePartOrderAreRejected() {
        val score = ArabicNormalizer.computeNameMatchScore("محمد حسن علي", "حسن محمد علي")
        assertTrue("A reordered three-part name must not pass the direct-match threshold.", score < 0.42)
    }
}
