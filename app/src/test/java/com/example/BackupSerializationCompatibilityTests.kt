package com.example

import com.example.security.BackupCompactNameDto
import com.example.security.BackupCompactNameOnlyDto
import com.example.security.BackupCompactPhoneDto
import com.example.security.BackupExternalSqliteChunkDto
import com.example.security.BackupManifest
import com.example.security.BackupPayload
import com.example.security.BackupSmsArchiveDto
import com.example.security.BackupSmsMessageDto
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Compatibility fixtures for JSON records embedded in encrypted backups.
 *
 * These tests do not replace the BackupEngine encrypted V6 round-trip test. They
 * pin legacy V1 manifest/payload and SMS archive shapes, plus V6 compact-directory
 * and external-SQLite record shapes.
 */
class BackupSerializationCompatibilityTests {

    private val backupJson = Json { ignoreUnknownKeys = true }

    @Test
    fun decodesLegacyV1ManifestWithDefaultsForFieldsAddedInLaterFormats() {
        val legacyManifest = """
            {
              "formatVersion": 1,
              "createdAt": 1700000000000,
              "sourcesCount": 2,
              "entriesCount": 37,
              "categoriesCount": 4,
              "exceptionsCount": 1,
              "payloadSha256Hex": "legacy-v1-payload-digest"
            }
        """.trimIndent()

        val decoded = backupJson.decodeFromString<BackupManifest>(legacyManifest)

        assertEquals(1, decoded.formatVersion)
        assertEquals(37L, decoded.entriesCount)
        assertEquals("DIRECTORY", decoded.backupType)
        assertEquals(0L, decoded.externalSqliteSourcesCount)
        assertEquals(0L, decoded.compactPhonesCount)
        assertEquals(0L, decoded.smsArchivesCount)
        assertEquals(0L, decoded.smsMessagesCount)
    }

    @Test
    fun decodesLegacyV1PayloadEnvelope() {
        val legacyPayload = """
            {
              "sources": [],
              "categories": [],
              "entries": [],
              "exceptions": []
            }
        """.trimIndent()

        val decoded = backupJson.decodeFromString<BackupPayload>(legacyPayload)

        assertTrue(decoded.sources.isEmpty())
        assertTrue(decoded.categories.isEmpty())
        assertTrue(decoded.entries.isEmpty())
        assertTrue(decoded.exceptions.isEmpty())
    }

    @Test
    fun decodesLegacySmsArchiveRecordWithoutCollectionName() {
        val legacyArchiveRecord = """
            {
              "id": 12,
              "name": "أرشيف هاتف تجريبي",
              "folderUri": "content://archive/12",
              "ownerName": "مالك الهاتف",
              "ownerPhone": "777123456",
              "createdAt": 1700000000000,
              "updatedAt": 1700000001000,
              "archiveYear": 2020,
              "archiveMonth": 4,
              "archiveNote": "تصنيف قديم بلا حاوية سنة",
              "fieldFromNewerBackup": "must be ignored"
            }
        """.trimIndent()

        val decoded = backupJson.decodeFromString<BackupSmsArchiveDto>(legacyArchiveRecord)

        assertEquals(12L, decoded.id)
        assertEquals("مالك الهاتف", decoded.ownerName)
        assertEquals("777123456", decoded.ownerPhone)
        assertNull(decoded.collectionName)
        assertEquals(false, decoded.isPeriodContainer)
        assertEquals(2020, decoded.archiveYear)
        assertEquals(4, decoded.archiveMonth)
        assertEquals("تصنيف قديم بلا حاوية سنة", decoded.archiveNote)
    }

    @Test
    fun roundTripsCurrentSmsArchiveCollectionName() {
        val current = BackupSmsArchiveDto(
            id = 15L,
            name = "تفريغات عام 2026",
            folderUri = "content://archive/15",
            ownerName = "اسم المالك",
            ownerPhone = "711234567",
            createdAt = 1700000000000L,
            updatedAt = 1700000002000L,
            collectionName = "تفريغات عام 2026",
            collectionId = "collection-2026",
            ownerPhoneAliases = "|+967711111111|",
            isPeriodContainer = true,
            archiveYear = 2026,
            archiveMonth = 4,
            archiveNote = "نسخة تصنيف زمني"
        )

        val encoded = backupJson.encodeToString(current)
        val decoded = backupJson.decodeFromString<BackupSmsArchiveDto>(encoded)

        listOf(
            "\"collectionName\"",
            "\"collectionId\"",
            "\"ownerPhoneAliases\"",
            "\"isPeriodContainer\"",
            "\"archiveYear\"",
            "\"archiveMonth\"",
            "\"archiveNote\""
        ).forEach { field -> assertTrue("Missing required backup field $field", encoded.contains(field)) }
        assertTrue(encoded.contains("\"archiveYear\":2026"))
        assertTrue(encoded.contains("\"archiveMonth\":4"))
        assertEquals(current, decoded)
    }

    @Test
    fun decodesLegacySmsMessageWithoutSeparatePartyNameFields() {
        val legacyMessage = """
            {
              "id": 1,
              "archiveId": 2,
              "sourceFileId": 3,
              "sheetName": "Messages",
              "rowNumber": 4,
              "senderRaw": "771234567",
              "receiverRaw": "712345678",
              "senderNormalized": "+967771234567",
              "receiverNormalized": "+967712345678",
              "body": "hello",
              "timestampMs": 1700000000000,
              "importDecision": "KEEP",
              "decisionReason": "PERSONAL_OR_UNCLASSIFIED",
              "importedAt": 1700000001000,
              "peerNameRaw": "جهة الاتصال",
              "messageIdRaw": "mid",
              "serviceCenterRaw": "967700000001"
            }
        """.trimIndent()
        val decoded = backupJson.decodeFromString<BackupSmsMessageDto>(legacyMessage)
        assertEquals("", decoded.senderNameRaw)
        assertEquals("", decoded.receiverNameRaw)
    }

    @Test
    fun roundTripsSeparateSmsSenderAndReceiverNames() {
        val message = BackupSmsMessageDto(
            id = 7L,
            archiveId = 8L,
            sourceFileId = 9L,
            sheetName = "Messages",
            rowNumber = 10L,
            senderRaw = "771234567",
            receiverRaw = "712345678",
            senderNormalized = "+967771234567",
            receiverNormalized = "+967712345678",
            body = "مرحبا",
            timestampMs = 1700000000000L,
            importDecision = "KEEP",
            decisionReason = "PERSONAL_OR_UNCLASSIFIED",
            importedAt = 1700000001000L,
            peerNameRaw = "",
            senderNameRaw = "يوسف",
            receiverNameRaw = "محمد"
        )
        val decoded = backupJson.decodeFromString<BackupSmsMessageDto>(backupJson.encodeToString(message))
        assertEquals(message, decoded)
    }

    @Test
    fun roundTripsCompactDirectoryPhoneAndNameRecords() {
        val phone = BackupCompactPhoneDto(
            phoneKey = "+967771234567",
            rawPhone = "0771234567",
            nationalDigits = "771234567",
            countryCode = "YE",
            isValid = true,
            createdAt = 1700000000000L
        )
        val name = BackupCompactNameDto(
            id = 91L,
            phoneKey = phone.phoneKey,
            rawName = "اسم محفوظ",
            normalizedName = "اسم محفوظ",
            condensedName = "اسممحفوظ"
        )
        val nameOnly = BackupCompactNameOnlyDto(
            id = 92L,
            sourceId = 4L,
            rawName = "اسم بلا رقم",
            normalizedName = "اسم بلا رقم",
            condensedName = "اسملابلا"
        )

        assertEquals(phone, backupJson.decodeFromString<BackupCompactPhoneDto>(backupJson.encodeToString(phone)))
        assertEquals(name, backupJson.decodeFromString<BackupCompactNameDto>(backupJson.encodeToString(name)))
        assertEquals(nameOnly, backupJson.decodeFromString<BackupCompactNameOnlyDto>(backupJson.encodeToString(nameOnly)))
    }

    @Test
    fun roundTripsExternalSqliteChunkRecord() {
        val chunk = BackupExternalSqliteChunkDto(
            sourceId = 18L,
            chunkIndex = 3L,
            dataBase64 = "AAECAwQ="
        )

        val decoded = backupJson.decodeFromString<BackupExternalSqliteChunkDto>(
            backupJson.encodeToString(chunk)
        )

        assertEquals(chunk, decoded)
    }
}
