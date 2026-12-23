package com.example

import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.importer.FolderSelectionKind
import org.junit.Assert.assertNull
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

    @Test fun technicalContactToExcelFolderDoesNotOverrideHumanOwnerFolder() {
        assertEquals(
            "يحيى محمد قاسم اليمني",
            OwnerFolderNameResolver.resolve(
                listOf("تفريغات شهر 11", "يحيى محمد قاسم اليمني", "Contact To Excel"),
                "file.xlsx"
            )
        )
    }

    @Test fun resolveIdentityPrefersHumanOwnerAboveContactToExcelFolder() {
        val identity = OwnerFolderNameResolver.resolveIdentity(
            listOf("تفريغات شهر 11", "يحيى محمد قاسم اليمني", "Contact To Excel"),
            "contacts.xlsx"
        )
        assertEquals("يحيى محمد قاسم اليمني", identity.ownerName)
        assertTrue(identity.normalizedPhoneNumbers.isEmpty())
    }

    @Test fun commonExportAndBackupApplicationFoldersAreGeneric() {
        listOf(
            "Contact To Excel", "Contacts To Excel", "Excel Contacts", "VCF To Excel",
            "SMS Backup and Restore", "Super Backup", "All Backup", "Export Contacts",
            "Phone Contacts", "SIM Contacts", "SIM", "Phone", "Device",
            "WhatsApp", "WhatsApp Images", "Telegram", "Telegram Documents", "Viber", "Viber Media"
        ).forEach { folder -> assertTrue("$folder should be treated as a technical folder", OwnerFolderNameResolver.isGenericFolder(folder)) }
    }


    @Test fun exportAndBackupPatternsAreGenericWithPrefixesAndSuffixes() {
        listOf(
            "My Contacts To Excel 2026", "VCF-to-Excel", "Contact.to.Excel",
            "ContactsBackup", "Daily Backup Folder", "Exported Contacts 2025", "SMS Backup 2",
            "WhatsApp Business Media", "Telegram Documents", "Viber Received Files"
        ).forEach { folder ->
            assertTrue("$folder should be treated as a technical folder", OwnerFolderNameResolver.isGenericFolder(folder))
        }
    }

    @Test fun ownerResolverSkipsUnrecognizedIntermediateFoldersAndNumericLeaves() {
        val path = listOf(
            "تفريغات شهر 11",
            "يحيى محمد قاسم اليمني 771234567",
            "Contact To Excel",
            "misc",
            "123"
        )
        assertEquals(
            "يحيى محمد قاسم اليمني",
            OwnerFolderNameResolver.resolve(path, "contacts.xlsx")
        )
        val identity = OwnerFolderNameResolver.resolveIdentity(path, "contacts.xlsx")
        assertEquals("يحيى محمد قاسم اليمني", identity.ownerName)
        assertEquals(listOf("+967771234567"), identity.normalizedPhoneNumbers)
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

    @Test fun nestedDifferentOwnerUnderYearTurnsPersonRootIntoCollection() {
        val result = OwnerFolderNameResolver.analyzeSelection(
            "محمد حسن 734567890",
            listOf("2020", "شهر 6", "أحمد علي 771234567")
        )
        assertEquals(FolderSelectionKind.COLLECTION, result.kind)
    }

    @Test fun resolveIdentityUsesNearestPersonalFolderForSameNameSubfolder() {
        val result = OwnerFolderNameResolver.resolveIdentity(
            listOf("محمد حسن 734567890", "2020", "محمد حسن 771234567"),
            "SMS_2020.xlsx"
        )
        assertEquals("محمد حسن", result.ownerName)
        assertEquals(listOf("+967771234567"), result.normalizedPhoneNumbers)
    }

    @Test fun folderIdentityKeyIsStableAcrossDatedChildrenButScopedByCollectionPath() {
        val personRoot2020 = OwnerFolderNameResolver.identityFolderKey(listOf("أحمد علي", "2020", "يونيو"), "collection-a")
        val personRoot2021 = OwnerFolderNameResolver.identityFolderKey(listOf("أحمد علي", "2021", "يوليو"), "collection-a")
        val yearRoot2020 = OwnerFolderNameResolver.identityFolderKey(listOf("2020", "أحمد علي"), "collection-a")
        val yearRoot2021 = OwnerFolderNameResolver.identityFolderKey(listOf("2021", "أحمد علي"), "collection-a")
        val nestedSameName = OwnerFolderNameResolver.identityFolderKey(listOf("أحمد علي", "2020", "أحمد علي"), "collection-a")
        val rootOwner = OwnerFolderNameResolver.identityFolderKey(listOf("أحمد علي"), "collection-a")
        val punctuatedOwner = OwnerFolderNameResolver.identityFolderKey(listOf("أحمد+علي"), "collection-a")
        assertEquals(personRoot2020, personRoot2021)
        assertTrue(yearRoot2020 != yearRoot2021)
        assertTrue(nestedSameName != rootOwner)
        assertTrue(punctuatedOwner != rootOwner)
    }


    @Test fun phoneOnlyChildWithDifferentNumberMakesPersonRootACollection() {
        val result = OwnerFolderNameResolver.analyzeSelection(
            "محمد حسن",
            listOf("2020", "771234567")
        )
        assertEquals(FolderSelectionKind.COLLECTION, result.kind)
    }

    @Test fun nearestPhoneOnlyFolderIsUsedWhenItHasNoOwnerName() {
        val result = OwnerFolderNameResolver.resolveIdentity(
            listOf("محمد حسن 734567890", "2020", "771234567"),
            "SMS.xlsx"
        )
        assertNull(result.ownerName)
        assertEquals(listOf("+967771234567"), result.normalizedPhoneNumbers)
    }

    @Test fun resolvesSingleTokenLatinOwnerFolderWithoutPhone() {
        val identity = OwnerFolderNameResolver.resolveIdentity(
            listOf("Downloads", "Ahmed", "2026"),
            "SMS_Backup.xlsx"
        )
        assertEquals("Ahmed", identity.ownerName)
        assertTrue(identity.normalizedPhoneNumbers.isEmpty())
        assertEquals(
            "Ahmed",
            OwnerFolderNameResolver.resolve(listOf("Downloads", "Ahmed", "2026"), "SMS_Backup.xlsx")
        )
    }


    @Test fun extractsAttachedPhoneAndIgnoresRepeatedCopySuffixInFolderNames() {
        val first = OwnerFolderNameResolver.parseIdentity("محمد احمد علي حمود967716150618- (3)")
        assertEquals("محمد احمد علي حمود", first.ownerName)
        assertEquals(listOf("+967716150618"), first.normalizedPhoneNumbers)

        val second = OwnerFolderNameResolver.parseIdentity("سيف علي عيضه صبحان 967716333084---- (2)")
        assertEquals("سيف علي عيضه صبحان", second.ownerName)
        assertEquals(listOf("+967716333084"), second.normalizedPhoneNumbers)
    }

    @Test fun explicitLevelOneUsesTheDirectChildForEveryNestedFile() {
        val first = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات شهر 3", "أحمد صالح محمد", "جوال 1", "رسائل"),
            "SMS.xlsx",
            1
        )
        val second = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات شهر 3", "أحمد صالح محمد", "جوال 2", "رسائل"),
            "SMS_2.xlsx",
            1
        )
        assertEquals("أحمد صالح محمد", first.ownerName)
        assertEquals(listOf("تفريغات شهر 3", "أحمد صالح محمد"), first.folderSegments)
        assertEquals(first.key, second.key)
    }

    @Test fun explicitLevelTwoUsesSecondLevelPersonFolderUnderYearAndMonth() {
        val result = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات 2023", "شهر 3", "أحمد صالح محمد", "جوال 1", "رسائل"),
            "Messages.xlsx",
            2
        )
        assertEquals("أحمد صالح محمد", result.ownerName)
        assertEquals(listOf("تفريغات 2023", "شهر 3", "أحمد صالح محمد"), result.folderSegments)
        assertEquals(2, result.folderDepth)
    }


    @Test fun explicitLevelsKeepDifferentDirectChildFoldersAsSeparateOwners() {
        val first = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات 2023", "أحمد صالح", "جوال 1", "SMS"),
            "a.xlsx",
            1
        )
        val second = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات 2023", "محمد علي", "جوال 1", "SMS"),
            "b.xlsx",
            1
        )
        assertEquals("أحمد صالح", first.ownerName)
        assertEquals("محمد علي", second.ownerName)
        assertTrue(first.key != second.key)
    }


    @Test fun fallbackKeysIncludeFolderPathToAvoidRepeatedFileNameCollisions() {
        val march = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات", "شهر 3"),
            "contacts.xlsx",
            2
        )
        val april = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات", "شهر 4"),
            "contacts.xlsx",
            2
        )
        assertTrue(march.key != april.key)
    }

    @Test fun autoLevelSkipsChatAndConversationFolders() {
        val result = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات شهر 3", "أحمد صالح محمد", "دردشة", "محادثات"),
            "Messages.xlsx",
            0
        )
        assertEquals("أحمد صالح محمد", result.ownerName)
        assertEquals(listOf("تفريغات شهر 3", "أحمد صالح محمد"), result.folderSegments)
    }

    @Test fun autoLevelSkipsDeviceAndMessageFoldersAndUsesPersonAncestor() {
        val result = OwnerFolderNameResolver.resolveAtLevel(
            listOf("تفريغات شهر 3", "أحمد صالح محمد", "جوال 1", "رسائل"),
            "SMS.xlsx",
            0
        )
        assertEquals("أحمد صالح محمد", result.ownerName)
        assertEquals(listOf("تفريغات شهر 3", "أحمد صالح محمد"), result.folderSegments)
    }

    @Test fun technicalIntermediateFolderNamesAreNotMistakenForOwners() {
        listOf("misc", "other", "unknown", "owner", "user").forEach { folder ->
            assertTrue(OwnerFolderNameResolver.isGenericFolder(folder))
        }
    }
}
