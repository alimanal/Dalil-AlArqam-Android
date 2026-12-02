package com.example.caller

import android.Manifest
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

data class CallerPermissionsStatus(
    val hasCallScreeningRole: Boolean,
    val hasOverlayPermission: Boolean,
    val hasNotificationPermission: Boolean,
    val hasReadPhoneStatePermission: Boolean
)

object CallCapabilitiesHelper {
    private const val LEGACY_SCREENING_COMPONENT_SETTING = "call_screening_default_component"

    fun getStatus(context: Context): CallerPermissionsStatus {
        val hasRole = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.let {
                it.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) &&
                    it.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
            } == true
        } else {
            // Android 7-9 have no public RoleManager API for this role.
            isLegacyCallScreeningSelected(context)
        }

        val hasOverlay = Settings.canDrawOverlays(context)
        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        return CallerPermissionsStatus(
            hasCallScreeningRole = hasRole,
            hasOverlayPermission = hasOverlay,
            hasNotificationPermission = hasNotif,
            hasReadPhoneStatePermission = hasPhoneState
        )
    }

    /**
     * RoleManager selection is available on Android 10+. Android 7–9 have no public
     * RoleManager contract for this role, so offer the system default-app settings page.
     * The user must select this screening service only where the device firmware exposes it.
     * This never requests the default dialer role and never changes the phone application.
     */
    fun createSelectionIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = context.getSystemService(RoleManager::class.java)
            if (manager != null &&
                manager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)
            ) {
                return manager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
            }
        }
        val defaults = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        return if (defaults.resolveActivity(context.packageManager) != null) {
            defaults
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }
    }

    /** Read-only compatibility detection for AOSP-derived Android 7–9 builds. */
    private fun isLegacyCallScreeningSelected(context: Context): Boolean {
        val selected = runCatching {
            Settings.Secure.getString(context.contentResolver, LEGACY_SCREENING_COMPONENT_SETTING)
        }.getOrNull()?.trim().orEmpty()
        if (selected.isBlank()) return false

        val own = ComponentName(context, DaleelCallScreeningService::class.java)
        val component = ComponentName.unflattenFromString(selected)
        return component == own
    }
}
