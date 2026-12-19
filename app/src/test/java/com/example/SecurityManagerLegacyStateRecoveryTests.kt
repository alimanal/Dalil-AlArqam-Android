package com.example

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.example.security.DatabaseKeyUnavailableException
import com.example.security.MasterKeySealer
import com.example.security.PinVerificationResult
import com.example.security.SecurityManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecurityManagerLegacyStateRecoveryTests {
    private class TestSealer : MasterKeySealer {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun seal(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(plaintext)
        }
        override fun unseal(sealedData: ByteArray): ByteArray {
            require(sealedData.size > 13)
            val ivLength = sealedData[0].toInt() and 0xff
            val iv = sealedData.copyOfRange(1, 1 + ivLength)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(sealedData.copyOfRange(1 + ivLength, sealedData.size))
        }
    }

    private fun clearFiles(context: Context) {
        listOf("daleel_security_vault.bin", "daleel_init_dek.bin").forEach { context.filesDir.resolve(it).delete() }
        context.getDatabasePath("daleel_alarqam_encrypted.db").delete()
    }

    @Test
    fun missingFilesDirectoryIsCreatedBeforeOwnerKeyInitialization() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val isolatedFilesDir = File(baseContext.cacheDir, "security-files-" + System.nanoTime())
        isolatedFilesDir.deleteRecursively()
        val isolatedContext = object : ContextWrapper(baseContext) {
            override fun getFilesDir(): File = isolatedFilesDir
        }

        try {
            val manager = SecurityManager(isolatedContext, TestSealer())
            manager.initializeOwnerPinFromInstallation("6644")

            assertTrue("The private files directory must be created before key writes.", isolatedFilesDir.isDirectory)
            assertTrue("The encrypted security vault must be persisted.", File(isolatedFilesDir, "daleel_security_vault.bin").isFile)
            assertTrue("The pending recovery key must be persisted.", File(isolatedFilesDir, "daleel_pending_recovery.bin").isFile)
            assertEquals(PinVerificationResult.Success, manager.verifyOwnerPin("6644"))
        } finally {
            isolatedFilesDir.deleteRecursively()
        }
    }

    @Test
    fun unreadableLegacyVaultNeverReplacesKeyForExistingEncryptedDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearFiles(context)
        val database = context.getDatabasePath("daleel_alarqam_encrypted.db")
        database.parentFile?.mkdirs()
        database.writeBytes(byteArrayOf(0x53, 0x51, 0x4c))
        val vault = context.filesDir.resolve("daleel_security_vault.bin")
        vault.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
        try {
            SecurityManager(context, TestSealer()).getOrCreateDatabaseKey()
            fail("An unreadable legacy vault must not generate a new key for an existing encrypted database.")
        } catch (_: DatabaseKeyUnavailableException) {
            assertTrue(database.exists())
            assertTrue(vault.exists())
            assertArrayEquals(byteArrayOf(0x53, 0x51, 0x4c), database.readBytes())
        } finally {
            clearFiles(context)
        }
    }

    @Test
    fun unreadableTemporaryKeyNeverReplacesKeyForExistingEncryptedDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearFiles(context)
        val database = context.getDatabasePath("daleel_alarqam_encrypted.db")
        database.parentFile?.mkdirs()
        database.writeBytes(byteArrayOf(0x44, 0x42))
        val temporaryKey = context.filesDir.resolve("daleel_init_dek.bin")
        temporaryKey.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
        try {
            SecurityManager(context, TestSealer()).getOrCreateDatabaseKey()
            fail("An unreadable temporary key must not generate a new key for an existing encrypted database.")
        } catch (_: DatabaseKeyUnavailableException) {
            assertTrue(database.exists())
            assertTrue(temporaryKey.exists())
            assertArrayEquals(byteArrayOf(0x44, 0x42), database.readBytes())
        } finally {
            clearFiles(context)
        }
    }
}
