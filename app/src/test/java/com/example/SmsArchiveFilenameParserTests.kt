package com.example

import com.example.domain.importer.OwnerFolderIdentity
import com.example.domain.sms.SmsArchiveFilenameParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun keepsValidPhoneInAutomaticFilenameButDoesNotInventName() {
        val result = SmsArchiveFilenameParser.parse("SMS_2020_771234567.xlsx")
        assertEquals("+967771234567", result.ownerPhone)
        assertNull(result.ownerName)
    }

    @Test
    fun treatsCommonSmsBackupAndMessagesExportNamesAsAutomaticLabels() {
        val smsBackup = SmsArchiveFilenameParser.parse("SMS Backup 2020.xlsx")
        assertNull(smsBackup.ownerName)
        assertNull(smsBackup.ownerPhone)

        val messagesExport = SmsArchiveFilenameParser.parse("messages_export_2020.xlsx")
        assertNull(messagesExport.ownerName)
        assertNull(messagesExport.ownerPhone)
    }

    @Test
    fun usesOriginalFilenameAsFallbackDisplayName() {
        assertEquals(
            "SMS_٢٤-نوفمبر-٢٠٢١-١٢_٣٤",
            SmsArchiveFilenameParser.fallbackDisplayName("SMS_٢٤-نوفمبر-٢٠٢١-١٢_٣٤.xlsx")
        )
        assertEquals("تفريغ رسائل SMS", SmsArchiveFilenameParser.fallbackDisplayName(".xlsx"))
        assertEquals("Messages", SmsArchiveFilenameParser.fallbackDisplayName("Messages.xlsx"))
        val generic = SmsArchiveFilenameParser.parse("Messages.xlsx")
        assertNull(generic.ownerName)
        assertNull(generic.ownerPhone)
    }

    @Test
    fun supportsNameOnlyArchiveDisplayName() {
        assertEquals("حسين حسن", SmsArchiveFilenameParser.archiveDisplayName("حسين حسن", null))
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

    @Test
    fun acceptsPersonNameFromTextOnlyFilenameAndLeavesGenericSmsNamesUnassigned() {
        assertEquals("أحمد محمد", SmsArchiveFilenameParser.parse("أحمد_محمد.xlsx").ownerName)

        listOf("MessagesBackup.xlsx", "رسائل_صادر.xlsx", "رسائل_وارد.xlsx").forEach { fileName ->
            val result = SmsArchiveFilenameParser.parse(fileName)
            assertNull(result.ownerName)
            assertNull(result.ownerPhone)
        }
    }

    @Test
    fun genericExportAndBackupStemsAreNotOwnerNames() {
        listOf("export.xlsx", "backup.xlsx", "messages.xlsx", "file_2020.xlsx").forEach { name ->
            val result = SmsArchiveFilenameParser.parse(name)
            assertNull(result.ownerName)
            assertNull(result.ownerPhone)
        }
    }

    @Test
    fun filenamePhoneIsPrimaryWhileFolderNumbersRemainAliases() {
        val folder = OwnerFolderIdentity(
            ownerName = "حسين حسن",
            rawPhoneNumbers = listOf("771234567"),
            normalizedPhoneNumbers = listOf("+967771234567")
        )
        val result = SmsArchiveFilenameParser.mergeFolderIdentity("حسين حسن 781234567.xlsx", folder)
        assertEquals("+967781234567", result.ownerPhone)
        assertTrue(result.primaryPhoneFromFile)
        assertTrue(result.ownerPhones.contains("+967771234567"))
    }

    @Test
    fun extractsAttachedPhoneAndRemovesDashParenthesizedCopySuffix() {
        val result = SmsArchiveFilenameParser.parse("محمد احمد علي حمود967716150618- (3).xlsx")
        assertEquals("محمد احمد علي حمود", result.ownerName)
        assertEquals("+967716150618", result.ownerPhone)
        assertEquals("محمد احمد علي حمود967716150618", SmsArchiveFilenameParser.fallbackDisplayName("محمد احمد علي حمود967716150618- (3).xlsx"))
    }

    @Test
    fun extractsPhoneAndRemovesRepeatedDashParenthesizedCopySuffix() {
        val result = SmsArchiveFilenameParser.parse("سيف علي عيضه صبحان 967716333084---- (2).xlsx")
        assertEquals("سيف علي عيضه صبحان", result.ownerName)
        assertEquals("+967716333084", result.ownerPhone)
    }

    @Test
    fun stripsOtherNumberedDuplicateSuffixForms() {
        assertEquals("تفريغ", SmsArchiveFilenameParser.fallbackDisplayName("تفريغ_1.xlsx"))
        assertEquals("تفريغ", SmsArchiveFilenameParser.fallbackDisplayName("تفريغ (1).xlsx"))
        assertEquals("تفريغ", SmsArchiveFilenameParser.fallbackDisplayName("تفريغ--.xlsx"))
    }

    @Test
    fun excludesContactNamedWorkbooksBeforeSmsStaging() {
        listOf(
            "ContactList.xlsx",
            "monthly_CONTACTS.xlsm",
            "backup-contact-2026.xls",
            "جهات الاتصال.xlsx",
            "جهات_الاتصال_2026.xlsm"
        ).forEach { name ->
            assertTrue("$name must be excluded before SMS staging", SmsArchiveFilenameParser.isExcludedNonSmsFileName(name))
        }
    }

    @Test
    fun excludesCallHistoryWorkbookNamesBeforeSmsStaging() {
        listOf(
            "Call Histo.xlsx",
            "Call History.xlsx",
            "CallLog_2020.xls",
            "Call Records.csv",
            "سجل المكالمات.xlsx",
            "تاريخ المكالمات.csv"
        ).forEach { name ->
            assertTrue("$name must be excluded from SMS folder import", SmsArchiveFilenameParser.isExcludedNonSmsFileName(name))
        }
        listOf("SMS_Backup.xlsx", "Messages_Export.xlsx", "أرشيف أحمد.xlsx").forEach { name ->
            assertTrue("$name must remain eligible for content inspection", !SmsArchiveFilenameParser.isExcludedNonSmsFileName(name))
        }
    }
}
