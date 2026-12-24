package com.example

import com.example.data.db.dao.SmsArchiveDuplicateIndex
import com.example.data.db.dao.SmsMessageDuplicateKey
import com.example.data.db.dao.smsContentIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsArchiveDuplicateIndexTests {

    @Test
    fun loadsArchiveIdentitiesOnceAndRecognizesExistingMessages() {
        val existing = listOf(
            SmsMessageDuplicateKey(
                senderNormalized = "+967771111111",
                receiverNormalized = "+967772222222",
                timestampMs = 1_800_000_000_000,
                body = "  Hello   WORLD "
            )
        )
        val index = SmsArchiveDuplicateIndex(archiveId = 7, ownerPhone = null, existing = existing)

        assertTrue(
            index.contains(
                smsContentIdentity(
                    sender = "+967771111111",
                    receiver = "+967772222222",
                    timestampMs = 1_800_000_000_000,
                    body = "hello world",
                    ownerPhone = null
                )
            )
        )
        assertFalse(
            index.contains(
                smsContentIdentity(
                    sender = "+967771111111",
                    receiver = "+967772222222",
                    timestampMs = 1_800_000_000_001,
                    body = "hello world",
                    ownerPhone = null
                )
            )
        )
    }

    @Test
    fun addsNewIdentityAndDoesNotCollapseOppositeDirection() {
        val index = SmsArchiveDuplicateIndex(archiveId = 9, ownerPhone = "+967771111111", existing = emptyList())
        val outgoing = smsContentIdentity(
            sender = "+967771111111",
            receiver = "+967772222222",
            timestampMs = 1_800_000_000_000,
            body = "same body",
            ownerPhone = "+967771111111"
        )
        val incoming = smsContentIdentity(
            sender = "+967772222222",
            receiver = "+967771111111",
            timestampMs = 1_800_000_000_000,
            body = "same body",
            ownerPhone = "+967771111111"
        )

        assertFalse(index.contains(outgoing))
        index.add(outgoing)
        assertTrue(index.contains(outgoing))
        assertFalse(index.contains(incoming))
    }

    @Test
    fun rebuildRemovesIdentitiesDeletedDuringSourceRecovery() {
        val deletedKey = SmsMessageDuplicateKey(
            senderNormalized = "+967771111111",
            receiverNormalized = "+967772222222",
            timestampMs = 1_800_000_000_000,
            body = "partial row"
        )
        val retainedKey = SmsMessageDuplicateKey(
            senderNormalized = "+967771111111",
            receiverNormalized = "+967773333333",
            timestampMs = 1_800_000_000_100,
            body = "retained row"
        )
        val index = SmsArchiveDuplicateIndex(
            archiveId = 12,
            ownerPhone = null,
            existing = listOf(deletedKey, retainedKey)
        )

        index.rebuild(listOf(retainedKey))

        assertFalse(
            index.contains(
                smsContentIdentity(
                    deletedKey.senderNormalized,
                    deletedKey.receiverNormalized,
                    deletedKey.timestampMs,
                    deletedKey.body,
                    null
                )
            )
        )
        assertTrue(
            index.contains(
                smsContentIdentity(
                    retainedKey.senderNormalized,
                    retainedKey.receiverNormalized,
                    retainedKey.timestampMs,
                    retainedKey.body,
                    null
                )
            )
        )
    }

}
