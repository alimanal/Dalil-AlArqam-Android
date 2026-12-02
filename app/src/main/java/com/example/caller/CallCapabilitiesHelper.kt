package com.example.caller

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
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
    fun getStatus(context: Context): CallerPermissionsStatus {
        val hasRole = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            rm?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true
        } else {
            false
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
}
