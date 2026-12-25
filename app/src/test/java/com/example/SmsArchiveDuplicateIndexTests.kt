package com.example

import com.example.data.db.dao.SmsArchiveDuplicateIndex
import com.example.data.db.dao.SmsMessageDuplicateMetadata
import com.example.data.db.dao.smsContentIdentity
import com.example.data.db.entity.SmsMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsArchiveDuplicateIndexTests {

    @Test
    fun loadsOnlyCompactMetadataAndFetchesBodyForExactShortKeyCandidates() {
        val existing = listOf(
            SmsMessageDuplicateMetadata(
                id = 41L,
                senderNormalized = "+967771111111",
                receiverNormalized = "+967772222222",
                timestampMs = 1_800_000_000_000
            )
        )
        val index = SmsArchiveDuplicateIndex(archiveId = 7, ownerPhone = null, existing = existing)
        val identity = smsContentIdentity(
            sender = "+967771111111",
            receiver = "+967772222222",
            timestampMs = 1_800_000_000_000,
            body = "hello world",
            ownerPhone = null
        )

        assertEquals(listOf(41L), index.candidateMessageIds(listOf(identity)))
        assertTrue(index.contains(identity, mapOf(41L to "  Hello   WORLD ")))
        assertFalse(index.contains(identity, mapOf(41L to "different text")))
        assertTrue(index.candidateMessageIds(listOf(identity)).isEmpty().not())
    }

    @Test
    fun oppositeDirectionAndDifferentTimestampDoNotLoadMessageBodies() {
        val metadata = SmsMessageDuplicateMetadata(
            id = 9L,
            senderNormalized = "+967771111111",
            receiverNormalized = "+967772222222",
            timestampMs = 1_800_000_000_000
        )
        val index = SmsArchiveDuplicateIndex(
            archiveId = 9,
            ownerPhone = "+967771111111",
            existing = listOf(metadata)
        )
        val incoming = smsContentIdentity(
            sender = "+967772222222",
            receiver = "+967771111111",
            timestampMs = 1_800_000_000_000,
            body = "same body",
            ownerPhone = "+967771111111"
        )
        val later = smsContentIdentity(
            sender = "+967771111111",
            receiver = "+967772222222",
            timestampMs = 1_800_000_000_001,
            body = "same body",
            ownerPhone = "+967771111111"
        )

        assertTrue(index.candidateMessageIds(listOf(incoming)).isEmpty())
        assertTrue(index.candidateMessageIds(listOf(later)).isEmpty())
        assertFalse(index.contains(incoming, emptyMap()))
        assertFalse(index.contains(later, emptyMap()))
    }

    @Test
    fun addedRowsBecomeCandidateBodiesAndRebuildRemovesRolledBackRows() {
        val ownerPhone = "+967771111111"
        val index = SmsArchiveDuplicateIndex(archiveId = 12, ownerPhone = ownerPhone, existing = emptyList())
        val message = SmsMessageEntity(
            archiveId = 12,
            sourceFileId = 4,
            sheetName = "Messages",
            rowNumber = 1,
            senderRaw = ownerPhone,
            receiverRaw = "+967772222222",
            senderNormalized = ownerPhone,
            receiverNormalized = "+967772222222",
            body = "new message",
            timestampMs = 1_800_000_000_000,
            importedAt = 1_800_000_000_100
        )
        val identity = message.let {
            smsContentIdentity(it.senderNormalized, it.receiverNormalized, it.timestampMs, it.body, ownerPhone)
        }

        index.add(100L, message)
        val ids = index.candidateMessageIds(listOf(identity))
        assertEquals(listOf(100L), ids)
        assertTrue(index.contains(identity, mapOf(100L to message.body)))

        index.rebuild(emptyList())
        assertTrue(index.candidateMessageIds(listOf(identity)).isEmpty())
    }
}
