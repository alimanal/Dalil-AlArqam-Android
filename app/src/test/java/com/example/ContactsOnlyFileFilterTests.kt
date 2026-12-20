package com.example
import com.example.domain.importer.ContactsOnlyFileFilter
import com.example.domain.importer.ParsedSheetTable
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class ContactsOnlyFileFilterTests {
    private val contacts = listOf(ParsedSheetTable(
        name = "Sheet1", headers = listOf("الاسم", "رقم الهاتف"),
        rows = listOf(listOf("محمد صالح", "712345678")), hasHeaderRow = true,
        detectedNameColumn = 0, detectedPhoneColumns = listOf(1), firstDataRowNumber = 2))
    @Test fun excludesSmsNamedFiles() {
        assertTrue(ContactsOnlyFileFilter.isSmsLikeFile("SMS_١٨-يونيو-٢٠٢٢-٠٥_٤٨.xlsx"))
        assertFalse(ContactsOnlyFileFilter.isContactsOnlyCandidate("SMS_١٨-يونيو-٢٠٢٢-٠٥_٤٨.xlsx", contacts))
    }
    @Test fun acceptsRandomlyNamedContactFileWithNameAndPhoneColumns() {
        assertTrue(ContactsOnlyFileFilter.isContactsOnlyCandidate("export_001.xlsx", contacts))
    }
    @Test fun excludesMessageBodyColumns() {
        val messages = listOf(contacts.first().copy(headers = listOf("الاسم", "رقم الهاتف", "body")))
        assertFalse(ContactsOnlyFileFilter.isContactsOnlyCandidate("export.xlsx", messages))
    }
}
