package com.example

import com.example.domain.importer.InternalNameIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InternalNameIdentityTests {
    @Test
    fun trimsOnlyLeadingAndTrailingWhitespace() {
        assertEquals("حسن", InternalNameIdentity.canonicalize("  حسن \t"))
        assertTrue(InternalNameIdentity.isDuplicate("حسن", "  حسن "))
    }

    @Test
    fun preservesInternalWhitespaceAndTextDifferences() {
        assertFalse(InternalNameIdentity.isDuplicate("عبدالرحمن", "عبد الرحمن"))
        assertFalse(InternalNameIdentity.isDuplicate("حسن", "الحسن"))
    }

    @Test
    fun preservesDigitsSymbolsAndEmoji() {
        assertFalse(InternalNameIdentity.isDuplicate("حسن", "حسن 123"))
        assertFalse(InternalNameIdentity.isDuplicate("حسن", "حسن ❤️"))
        assertFalse(InternalNameIdentity.isDuplicate("حسن ⭐", "حسن"))
        assertFalse(InternalNameIdentity.isDuplicate("حسن_", "حسن"))
    }

    @Test
    fun emptyNamesAreNotAddedAsDuplicates() {
        assertFalse(InternalNameIdentity.isDuplicate("", "   "))
        assertEquals("", InternalNameIdentity.canonicalize("   "))
    }
}
