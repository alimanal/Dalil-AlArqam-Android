package com.example

import android.os.Build
import android.os.SystemClock
import android.view.ViewGroup
import java.io.File
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.security.AppUserRole
import com.example.security.PinVerificationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [مُضاف] Regression smoke test for the authenticated startup path on Android 16.
 *
 * This intentionally launches the real MainActivity and allows the production
 * Application, SQLCipher/Room startup, WorkManager, ViewModels and Compose root
 * to initialize together. It does not replace a Samsung/One UI hardware test.
 */
@RunWith(AndroidJUnit4::class)
class Android15PlusStartupSmokeTest {

    @Test
    fun authenticatedMainActivityStartsAndKeepsItsComposeWindowOnAndroid15OrLater() {
        assertTrue(
            "This smoke test must run on Android 16 (API 35 or later).",
            Build.VERSION.SDK_INT >= 35
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext.applicationContext
        val app = appContext as? DaleelApplication
            ?: throw AssertionError("The target application is not DaleelApplication.")

        // [مُضاف] Reproduce the Android 16 first-write edge case on the real platform:
        // remove only the fresh install's files/ directory, then require SecurityManager
        // to recreate it atomically before persisting the owner key and vault.
        val appFilesDirectory = appContext.filesDir
        appFilesDirectory.deleteRecursively()
        assertFalse(
            "The startup regression test must begin with no app files directory.",
            appFilesDirectory.exists()
        )

        app.container.securityManager.initializeOwnerPinFromInstallation("6644")
        assertTrue(
            "SecurityManager must recreate the missing app files directory.",
            appFilesDirectory.isDirectory
        )
        assertTrue(
            "The encrypted owner vault must be written after directory recreation.",
            File(appFilesDirectory, "daleel_security_vault.bin").isFile
        )
        assertTrue(
            "The pending recovery credential must be written after directory recreation.",
            File(appFilesDirectory, "daleel_pending_recovery.bin").isFile
        )
        assertEquals(
            "The test owner PIN must be verified through the production security path.",
            PinVerificationResult.Success,
            app.container.securityManager.verifyOwnerPin("6644")
        )
        app.container.userAccounts.activateOwnerSession()
        assertEquals(AppUserRole.OWNER, app.container.userAccounts.currentRole())

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val startupDeadline = SystemClock.elapsedRealtime() + STARTUP_TIMEOUT_MS
            while (
                app.databaseStartupState.value.isChecking &&
                SystemClock.elapsedRealtime() < startupDeadline
            ) {
                SystemClock.sleep(100)
            }

            assertFalse(
                "Database startup did not finish within ${STARTUP_TIMEOUT_MS} ms.",
                app.databaseStartupState.value.isChecking
            )
            assertNull(
                "The app entered its database recovery path: ${app.databaseStartupState.value.errorMessage}",
                app.databaseStartupState.value.errorMessage
            )

            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertFalse("MainActivity is finishing.", activity.isFinishing)
                assertFalse("MainActivity was destroyed during startup.", activity.isDestroyed)

                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertNotNull("The activity content container is missing.", content)
                assertTrue("Compose did not attach an activity content view.", content.childCount > 0)

                val composeContent = content.getChildAt(0)
                assertTrue(
                    "The Compose content view has no laid-out size: " +
                        "${composeContent.width}x${composeContent.height}.",
                    composeContent.width > 0 && composeContent.height > 0
                )
                assertEquals(AppUserRole.OWNER, app.container.userAccounts.currentRole())
            }
        }
    }

    private companion object {
        const val STARTUP_TIMEOUT_MS = 90_000L
    }
}
