package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.security.AppUserRole
import com.example.security.MasterKeySealer
import com.example.security.OwnerPermission
import com.example.security.PinCheckResult
import com.example.security.StandardPinResult
import com.example.security.UserAccountManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UserAccountManagerTests {
    private class TestSealer : MasterKeySealer {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun seal(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plaintext)
        }
        override fun unseal(sealedData: ByteArray): ByteArray {
            val ivLength = sealedData[0].toInt() and 0xff
            val iv = sealedData.copyOfRange(1, 1 + ivLength)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(sealedData.copyOfRange(1 + ivLength, sealedData.size))
        }
    }

    private fun manager(sealer: MasterKeySealer = TestSealer()): UserAccountManager {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.filesDir.resolve("daleel_standard_user_vault.bin").delete()
        context.filesDir.resolve("daleel_active_role.bin").delete()
        return UserAccountManager(context, sealer)
    }

    @Test fun selectedOwnerRoleIsRestoredAndLogoutClearsIt() {
        val sealer = TestSealer()
        val first = manager(sealer)
        first.activateOwnerSession()
        assertEquals(AppUserRole.OWNER, first.currentRole())

        val restarted = UserAccountManager(ApplicationProvider.getApplicationContext(), sealer)
        assertEquals(AppUserRole.OWNER, restarted.currentRole())
        assertTrue(restarted.isAllowed(OwnerPermission.IMPORT_DATA))

        restarted.logout()
        val afterLogout = UserAccountManager(ApplicationProvider.getApplicationContext(), sealer)
        assertNull(afterLogout.currentRole())
    }

    @Test fun standardPinGrantsOnlyReadPermissions() {
        val sealer = TestSealer()
        val manager = manager(sealer)
        manager.activateOwnerSession()
        manager.configureStandardPin("4826")
        assertEquals(AppUserRole.OWNER, manager.currentRole())
        assertTrue(manager.isStandardUserConfigured())
        assertEquals(PinCheckResult.NoMatch, manager.checkStandardPin("1111"))
        assertEquals(PinCheckResult.Match, manager.checkStandardPin("4826"))
        assertTrue(manager.verifyStandardPin("1111") is StandardPinResult.WrongPin)
        assertTrue(manager.verifyStandardPin("4826") is StandardPinResult.Success)
        assertEquals(AppUserRole.STANDARD, manager.currentRole())
        val restarted = UserAccountManager(ApplicationProvider.getApplicationContext(), sealer)
        assertEquals(AppUserRole.STANDARD, restarted.currentRole())
        assertTrue(manager.isAllowed(OwnerPermission.SEARCH))
        assertTrue(manager.isAllowed(OwnerPermission.CALLER_ID))
        assertTrue(manager.isAllowed(OwnerPermission.IMPORT_EXTERNAL_DATABASE))
        assertFalse(manager.isAllowed(OwnerPermission.SEARCH_SMS_ARCHIVES))
        assertTrue(manager.isAllowed(OwnerPermission.SEARCH_SMS_ASSOCIATIONS))
        assertTrue(manager.isAllowed(OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES))
        assertFalse(manager.isAllowed(OwnerPermission.IMPORT_DATA))
        assertTrue(manager.isAllowed(OwnerPermission.BACKUP_RESTORE_DIRECTORY))
        assertFalse(manager.isAllowed(OwnerPermission.BACKUP_RESTORE))
        assertFalse(manager.isAllowed(OwnerPermission.BACKUP_EXPORT))
        assertFalse(manager.isAllowed(OwnerPermission.MANAGE_USERS))
        manager.logout()
        assertFalse(manager.isAllowed(OwnerPermission.IMPORT_EXTERNAL_DATABASE))
    }

    @Test fun ownerSessionHasAdministrativePermissionsAndLogoutClearsIt() {
        val manager = manager()
        manager.activateOwnerSession(1_000L)
        assertEquals(AppUserRole.OWNER, manager.currentRole(1_000L))
        assertTrue(manager.isAllowed(OwnerPermission.IMPORT_DATA, 1_000L))
        assertTrue(manager.isAllowed(OwnerPermission.SEARCH_SMS_ARCHIVES, 1_000L))
        assertTrue(manager.isAllowed(OwnerPermission.BACKUP_RESTORE, 1_000L))
        assertTrue(manager.isAllowed(OwnerPermission.BACKUP_EXPORT, 1_000L))
        manager.logout()
        assertNull(manager.currentRole())
        assertFalse(manager.isAllowed(OwnerPermission.IMPORT_DATA))
    }

    @Test fun standardUserLockoutIsPersistedAfterFiveFailures() {
        val manager = manager()
        manager.activateOwnerSession()
        manager.configureStandardPin("4826")
        repeat(4) { assertTrue(manager.verifyStandardPin("0000", 1_000L + it) is StandardPinResult.WrongPin) }
        assertTrue(manager.verifyStandardPin("0000", 2_000L) is StandardPinResult.LockedOut)
        assertTrue(manager.verifyStandardPin("4826", 2_001L) is StandardPinResult.LockedOut)
    }


    @Test
    fun malformedLegacySessionAndVaultFilesRecoverWithoutCrashingOrDeletingEvidence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sessionFile = context.filesDir.resolve("daleel_active_role.bin")
        val vaultFile = context.filesDir.resolve("daleel_standard_user_vault.bin")
        sessionFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
        vaultFile.writeBytes(byteArrayOf(0x7f, 0x00, 0x55))

        val recovered = UserAccountManager(context, TestSealer())

        assertNull("An unreadable legacy session must not be restored.", recovered.currentRole())
        assertFalse("An unreadable legacy vault must not grant a standard account.", recovered.isStandardUserConfigured())
        assertTrue("Recovery must not silently delete the legacy session file.", sessionFile.exists())
        assertTrue("Recovery must not silently delete the legacy vault file.", vaultFile.exists())
    }

    @Test fun standardUserCannotConfigureTheirOwnPin() {
        val manager = manager()
        manager.activateOwnerSession()
        manager.configureStandardPin("4826")
        assertTrue(manager.verifyStandardPin("4826") is StandardPinResult.Success)
        assertThrows(SecurityException::class.java) { manager.configureStandardPin("1234") }
    }
}
