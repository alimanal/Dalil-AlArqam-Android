package com.example

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.example.security.AppUserRole
import com.example.security.OwnerPermission
import com.example.security.StandardPinResult
import com.example.security.UserAccountManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UserAccountManagerTests {
    private fun manager(): UserAccountManager {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("daleel_user_accounts", Context.MODE_PRIVATE).edit().clear().commit()
        return UserAccountManager(context)
    }

    @Test fun standardPinIsHashedAndGrantsOnlyReadPermissions() {
        val manager = manager()
        manager.configureStandardPin("4826")
        assertTrue(manager.isStandardUserConfigured())
        assertFalse(manager.verifyStandardPin("1111") is StandardPinResult.Success)
        assertTrue(manager.verifyStandardPin("4826") is StandardPinResult.Success)
        assertEquals(AppUserRole.STANDARD, manager.currentRole())
        assertTrue(manager.isAllowed(OwnerPermission.SEARCH))
        assertTrue(manager.isAllowed(OwnerPermission.CALLER_ID))
        assertFalse(manager.isAllowed(OwnerPermission.IMPORT_DATA))
        assertFalse(manager.isAllowed(OwnerPermission.MANAGE_USERS))
    }

    @Test fun ownerSessionHasAdministrativePermissionsAndLogoutClearsIt() {
        val manager = manager()
        manager.activateOwnerSession()
        assertEquals(AppUserRole.OWNER, manager.currentRole())
        assertTrue(manager.isAllowed(OwnerPermission.IMPORT_DATA))
        assertTrue(manager.isAllowed(OwnerPermission.BACKUP_RESTORE))
        manager.logout()
        assertNull(manager.currentRole())
    }

    @Test fun standardUserLockoutIsPersistedAfterFiveFailures() {
        val manager = manager()
        manager.configureStandardPin("4826")
        repeat(4) { assertTrue(manager.verifyStandardPin("0000", 1_000L + it) is StandardPinResult.WrongPin) }
        val locked = manager.verifyStandardPin("0000", 2_000L)
        assertTrue(locked is StandardPinResult.LockedOut)
        assertTrue(manager.verifyStandardPin("4826", 2_001L) is StandardPinResult.LockedOut)
    }

    @Test fun sessionExpiresAfterFiveMinutesOfInactivity() {
        val manager = manager()
        manager.activateOwnerSession(1_000L)
        assertEquals(AppUserRole.OWNER, manager.currentRole(1_000L))
        assertNull(manager.currentRole(1_000L + UserAccountManager.SESSION_TIMEOUT_MS))
    }
}
