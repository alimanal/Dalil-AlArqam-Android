package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.security.AppUserRole
import com.example.security.MasterKeySealer
import com.example.security.OwnerPermission
import com.example.security.FirstLaunchLoginResult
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
        context.filesDir.resolve("daleel_selected_role.bin").delete()
        return UserAccountManager(context, sealer)
    }

    @Test fun standardPinGrantsOnlyReadPermissions() {
        val manager = manager()
        manager.activateOwnerSession()
        manager.configureStandardPin("4826")
        assertEquals(AppUserRole.OWNER, manager.currentRole())
        assertTrue(manager.isStandardUserConfigured())
        assertTrue(manager.verifyStandardPin("1111") is StandardPinResult.WrongPin)
        assertTrue(manager.verifyStandardPin("4826") is StandardPinResult.Success)
        assertEquals(AppUserRole.STANDARD, manager.currentRole())
        assertTrue(manager.isAllowed(OwnerPermission.SEARCH))
        assertTrue(manager.isAllowed(OwnerPermission.CALLER_ID))
        assertFalse(manager.isAllowed(OwnerPermission.IMPORT_DATA))
        assertFalse(manager.isAllowed(OwnerPermission.MANAGE_USERS))
    }

    @Test fun ownerSessionHasAdministrativePermissionsAndLogoutClearsIt() {
        val manager = manager()
        manager.activateOwnerSession(1_000L)
        assertEquals(AppUserRole.OWNER, manager.currentRole(1_000L))
        assertTrue(manager.isAllowed(OwnerPermission.IMPORT_DATA, 1_000L))
        assertTrue(manager.isAllowed(OwnerPermission.BACKUP_RESTORE, 1_000L))
        manager.logout()
        assertNull(manager.currentRole())
    }

    @Test fun standardUserLockoutIsPersistedAfterFiveFailures() {
        val manager = manager()
        manager.activateOwnerSession()
        manager.configureStandardPin("4826")
        repeat(4) { assertTrue(manager.verifyStandardPin("0000", 1_000L + it) is StandardPinResult.WrongPin) }
        assertTrue(manager.verifyStandardPin("0000", 2_000L) is StandardPinResult.LockedOut)
        assertTrue(manager.verifyStandardPin("4826", 2_001L) is StandardPinResult.LockedOut)
    }

    @Test fun firstLaunchManagerRolePersistsAcrossProcessRestart() {
        val sealer = TestSealer()
        val first = manager(sealer)
        assertEquals(
            FirstLaunchLoginResult.Success(AppUserRole.OWNER),
            first.authenticateFirstLaunchPassword(UserAccountManager.MANAGER_LOGIN_CODE)
        )
        assertEquals(AppUserRole.OWNER, first.currentRole())

        val restarted = UserAccountManager(
            ApplicationProvider.getApplicationContext<Context>(),
            sealer
        )
        assertEquals(AppUserRole.OWNER, restarted.currentRole(Long.MAX_VALUE))
        assertEquals(
            FirstLaunchLoginResult.AlreadySelected(AppUserRole.OWNER),
            restarted.authenticateFirstLaunchPassword(UserAccountManager.STANDARD_LOGIN_CODE)
        )
        assertEquals(AppUserRole.OWNER, restarted.currentRole())
    }

    @Test fun firstLaunchStandardRolePersistsAndCannotBeElevatedByOwnerPinFlow() {
        val sealer = TestSealer()
        val first = manager(sealer)
        assertEquals(
            FirstLaunchLoginResult.Success(AppUserRole.STANDARD),
            first.authenticateFirstLaunchPassword(UserAccountManager.STANDARD_LOGIN_CODE)
        )
        first.activateOwnerSession()
        assertEquals(AppUserRole.STANDARD, first.currentRole())
        assertFalse(first.isAllowed(OwnerPermission.IMPORT_DATA))

        val restarted = UserAccountManager(
            ApplicationProvider.getApplicationContext<Context>(),
            sealer
        )
        assertEquals(AppUserRole.STANDARD, restarted.currentRole())
        assertTrue(restarted.isAllowed(OwnerPermission.SEARCH))
        assertFalse(restarted.isAllowed(OwnerPermission.BACKUP_RESTORE))
    }

    @Test fun wrongFirstLaunchPasswordDoesNotCreateRoleSelection() {
        val manager = manager()
        assertEquals(
            FirstLaunchLoginResult.WrongPassword,
            manager.authenticateFirstLaunchPassword("0000")
        )
        assertNull(manager.currentRole())
        assertEquals(
            FirstLaunchLoginResult.Success(AppUserRole.OWNER),
            manager.authenticateFirstLaunchPassword("0937")
        )
    }
}
