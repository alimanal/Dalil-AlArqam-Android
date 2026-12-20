package com.example
import com.example.domain.importer.OwnerFolderNameResolver
import org.junit.Assert.assertEquals
import org.junit.Test
class OwnerFolderNameResolverTests {
    @Test fun resolvesOwnerFromFullArchivePath() {
        assertEquals("محمد صالح الحداد", OwnerFolderNameResolver.resolve(
            listOf("تفريغات ٢٠٢٠", "شهر ٦", "محمد صالح الحداد"), "Contacts_١٣-يونيو-٢٠٢٢-٠٥_٢١.xlsx"))
    }
    @Test fun resolvesOwnerWhenMonthFolderWasSelectedAsRoot() {
        assertEquals("محمد صالح الحداد", OwnerFolderNameResolver.resolve(
            listOf("محمد صالح الحداد"), "Contacts_١٣-يونيو-٢٠٢٢-٠٥_٢١.xlsx"))
    }
    @Test fun fallsBackToCleanFilenameWhenNoPersonFolderExists() {
        assertEquals("contacts ١٣-يونيو-٢٠٢٢", OwnerFolderNameResolver.resolve(
            listOf("تفريغات ٢٠٢٠", "شهر ٦"), "contacts_١٣-يونيو-٢٠٢٢.xlsx"))
    }
}
