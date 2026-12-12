package com.example

import com.example.domain.sms.SmsArchiveFilenameParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsArchiveFilenameParserTests {
    @Test
    fun extractsOwnerNameAndYemeniMobileFromRenamedWorkbook() {
        val result = SmsArchiveFilenameParser.parse("حسين حسن محسن اليمني 771234567.xlsx")
        assertEquals("حسين حسن محسن اليمني", result.ownerName)
        assertEquals("+967771234567", result.ownerPhone)
    }

    @Test
    fun recognizesAutomaticSmsBackupNameWithoutInventingOwner() {
        val result = SmsArchiveFilenameParser.parse("SMS_٢٤-نوفمبر-٢٠٢١-١٢_٣٤.xlsx")
        assertNull(result.ownerName)
        assertNull(result.ownerPhone)
    }

    @Test
    fun acceptsNameOnlyButDoesNotInventPhoneNumber() {
        val result = SmsArchiveFilenameParser.parse("حسين حسن محسن اليمني.xlsx")
        assertEquals("حسين حسن محسن اليمني", result.ownerName)
        assertNull(result.ownerPhone)
    }

    @Test
    fun acceptsArabicDigitsInOwnerPhone() {
        val result = SmsArchiveFilenameParser.parse("حسين حسن ٧٧١٢٣٤٥٦٧.xlsx")
        assertEquals("حسين حسن", result.ownerName)
        assertEquals("+967771234567", result.ownerPhone)
    }

    @Test
    fun extractsInternationalIdentityFromTheSharedFilenameConvention() {
        val result = SmsArchiveFilenameParser.parse("محمد حسن حسين +966 50 123 4567.xlsx")
        assertEquals("محمد حسن حسين", result.ownerName)
        assertEquals("+966501234567", result.ownerPhone)
    }

    @Test
    fun archiveDisplayNameKeepsOwnerAndNumberTogether() {
        assertEquals("حسين حسن — +967771234567", SmsArchiveFilenameParser.archiveDisplayName(" حسين حسن ", "+967771234567"))
        assertEquals("+966501234567", SmsArchiveFilenameParser.archiveDisplayName(null, "+966501234567"))
    }

    @Test
    fun acceptsPersianDigitsInOwnerPhone() {
        val result = SmsArchiveFilenameParser.parse("حسين حسن ۷۷۱۲۳۴۵۶۷.xlsx")
        assertEquals("حسين حسن", result.ownerName)
        assertEquals("+967771234567", result.ownerPhone)
    }
}
