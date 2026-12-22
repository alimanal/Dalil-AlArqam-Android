package com.example

import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.importer.FolderSelectionKind
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class OwnerFolderNameResolverTests {
    @Test fun resolvesOwnerFromFullArchivePath() {
        assertEquals(
            "محمد صالح الحداد",
            OwnerFolderNameResolver.resolve(
                listOf("تفريغات ٢٠٢٠", "شهر ٦", "محمد صالح الحداد"),
                "Contacts_١٣-يونيو-٢٠٢٢-٠٥_٢١.xlsx"
            )
        )
    }

    @Test fun resolvesOwnerWhenMonthFolderWasSelectedAsRoot() {
        assertEquals(
            "محمد صالح الحداد",
            OwnerFolderNameResolver.resolve(
                listOf("محمد صالح الحداد"),
                "Contacts_١٣-يونيو-٢٠٢٢-٠٥_٢١.xlsx"
            )
        )
    }

    @Test fun fallsBackToCleanFilenameWhenNoPersonFolderExists() {
        assertEquals(
            "contacts ١٣-يونيو-٢٠٢٢",
            OwnerFolderNameResolver.resolve(
                listOf("تفريغات ٢٠٢٠", "شهر ٦"),
                "contacts_١٣-يونيو-٢٠٢٢.xlsx"
            )
        )
    }

    @Test fun nearestPersonalFolderWinsOverGenericAndDateFolders() {
        assertEquals(
            "محمد صالح",
            OwnerFolderNameResolver.resolve(
                listOf("Downloads", "تفريغات", "2026", "محمد صالح"),
                "numbers.xlsx"
            )
        )
    }

    @Test fun genericStorageFoldersFallBackToCleanFilename() {
        assertEquals(
            "أحمد علي",
            OwnerFolderNameResolver.resolve(
                listOf("Documents", "Backups", "2026-12"),
                "أحمد_علي.xlsx"
            )
        )
    }
    @Test fun extractsThreeOwnerPhonesFromFolderName() {
        val identity = OwnerFolderNameResolver.parseIdentity(
            "يحيى محمد قاسم اليمني 771234567 - 712345678 - 777123456"
        )
        assertEquals("يحيى محمد قاسم اليمني", identity.ownerName)
        assertEquals(3, identity.normalizedPhoneNumbers.size)
        assertTrue(identity.normalizedPhoneNumbers.contains("+967771234567"))
        assertTrue(identity.normalizedPhoneNumbers.contains("+967712345678"))
        assertTrue(identity.normalizedPhoneNumbers.contains("+967777123456"))
    }

    @Test fun monthAndYearFoldersAreCollections() {
        assertEquals(FolderSelectionKind.COLLECTION,
            OwnerFolderNameResolver.analyzeSelection("تفريغات شهر 5", listOf("محمد حسن 734567890")).kind)
        assertEquals(FolderSelectionKind.COLLECTION,
            OwnerFolderNameResolver.analyzeSelection("تفريغات 2020", listOf("أحمد علي 771234567")).kind)
    }

    @Test fun directPersonFolderIsNotACollection() {
        val result = OwnerFolderNameResolver.analyzeSelection(
            "محمد حسن علي صالح اليمني 734567890", listOf("2020", "2021")
        )
        assertEquals(FolderSelectionKind.PERSONAL_ARCHIVE, result.kind)
        assertEquals("محمد حسن علي صالح اليمني", result.owner.ownerName)
        assertEquals("+967734567890", result.owner.primaryPhone)
    }

    @Test fun folderWithDifferentOwnerChildrenIsACollection() {
        assertEquals(FolderSelectionKind.COLLECTION,
            OwnerFolderNameResolver.analyzeSelection(
                "ملف الأعمال",
                listOf("محمد حسن 734567890", "يحيى قاسم 771234567")
            ).kind)
    }

    @Test fun fallsBackToTheCleanSourceFilenameWhenNoOwnerFolderOrPhoneExists() {
        assertEquals(
            "contacts ١٣-يونيو-٢٠٢٢",
            OwnerFolderNameResolver.resolve(
                listOf("تفريغات ٢٠٢٠", "شهر ٦"),
                "contacts_١٣-يونيو-٢٠٢٢.xlsx"
            )
        )
    }

    @Test fun parsesPhoneFromAutomaticSmsFilenameWithoutInventingAnOwnerName() {
        val identity = OwnerFolderNameResolver.parseIdentity("SMS_771234567.xlsx")
        assertEquals(null, identity.ownerName)
        assertEquals(listOf("+967771234567"), identity.normalizedPhoneNumbers)
    }

    @Test fun arabicNamedMonthFoldersAreCollections() {
        assertEquals(
            FolderSelectionKind.COLLECTION,
            OwnerFolderNameResolver.analyzeSelection("تفريغات مايو", listOf("يحيى محمد 771234567")).kind
        )
        assertEquals(
            FolderSelectionKind.COLLECTION,
            OwnerFolderNameResolver.analyzeSelection("تفريغات شهر مايو", listOf("يحيى محمد 771234567")).kind
        )
    }


    @Test fun recognizesGenericFolderNamesWithYearAndDateSuffixes() {
        assertTrue(OwnerFolderNameResolver.isGenericFolder("تفريغات عام 2020"))
        assertTrue(OwnerFolderNameResolver.isGenericFolder("Contacts_١٣-يونيو-٢٠٢٢"))
        assertTrue(OwnerFolderNameResolver.isGenericFolder("Backup_2026-12"))
    }
}
