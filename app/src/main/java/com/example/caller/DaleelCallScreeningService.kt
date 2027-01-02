package com.example.caller

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.DaleelApplication
import com.example.ui.theme.ThemeMode
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class DaleelCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val isOutgoing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            callDetails.callDirection == Call.Details.DIRECTION_OUTGOING
        } else {
            false
        }

        // respondToCall is required for incoming calls and is ignored by Android for outgoing calls.
        // Always allow incoming calls immediately; this app provides caller ID, not call blocking.
        if (!isOutgoing) {
            val response = CallResponse.Builder()
                .setDisallowCall(false)
                .setRejectCall(false)
                .setSkipCallLog(false)
                .setSkipNotification(false)
                .build()
            respondToCall(callDetails, response)
        }

        val rawNumber = callDetails.handle?.schemeSpecificPart?.trim().orEmpty()
        if (rawNumber.isEmpty()) return

        val simLabel = resolveSimLabel(callDetails.accountHandle)

        val app = applicationContext as DaleelApplication
        app.applicationScope.launch {
            try {
                val prefs = app.container.preferences.preferencesFlow.first()
                if (!prefs.callerIdEnabled) return@launch

                val result = app.container.searchEngine.lookupForCaller(
                    rawNumber = rawNumber,
                    defaultRegion = prefs.defaultRegionCode,
                    simLabel = simLabel,
                    respectExceptions = prefs.suppressExemptedNumbers
                )

                if (result.isExempted) return@launch

                val km = getSystemService(KeyguardManager::class.java)
                val isLocked = km?.isKeyguardLocked == true

                if (prefs.floatingOverlayEnabled && Settings.canDrawOverlays(applicationContext) && !isLocked) {
                    CallerOverlayManager.showOverlay(
                        context = applicationContext,
                        result = result,
                        isOutgoing = isOutgoing,
                        isDarkTheme = when (prefs.themeMode) {
                            ThemeMode.DARK -> true
                            ThemeMode.LIGHT -> false
                            ThemeMode.SYSTEM -> (
                                resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                            ) == Configuration.UI_MODE_NIGHT_YES
                        }
                    )
                    registerOneShotIdleDismiss()
                }

                CallerNotificationHelper.showCallerNotification(
                    context = applicationContext,
                    result = result,
                    isOutgoing = isOutgoing,
                    showOnLockScreen = prefs.showOnLockScreen
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A transient database/OEM notification error must never crash the phone process.
                Log.w(TAG, "Caller ID lookup failed", error)
            }
        }
    }

    private fun resolveSimLabel(handle: PhoneAccountHandle?): String? {
        if (handle == null) return null
        val hasPhoneState = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPhoneState) {
            runCatching {
                val tm = getSystemService(TelecomManager::class.java)
                val account = tm?.getPhoneAccount(handle)
                val label = account?.label?.toString()?.trim()
                if (!label.isNullOrBlank()) return label
            }.fold(onSuccess = {}, onFailure = {})
        }
        return handle.id?.takeIf { it.length in 1..12 }?.let { "شريحة $it" }
    }

    private fun registerOneShotIdleDismiss() {
        val hasPhoneState = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneState) return

        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    if (state == TelephonyManager.CALL_STATE_IDLE) {
                        CallerOverlayManager.dismissOverlay(applicationContext)
                        runCatching { tm.unregisterTelephonyCallback(this) }.fold(onSuccess = {}, onFailure = {})
                    }
                }
            }
            runCatching { tm.registerTelephonyCallback(mainExecutor, callback) }.fold(onSuccess = {}, onFailure = {})
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (
                        intent.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED &&
                        intent.getStringExtra(TelephonyManager.EXTRA_STATE) ==
                        TelephonyManager.EXTRA_STATE_IDLE
                    ) {
                        CallerOverlayManager.dismissOverlay(applicationContext)
                        runCatching { applicationContext.unregisterReceiver(this) }.fold(onSuccess = {}, onFailure = {})
                    }
                }
            }

            try {
                // PHONE_STATE is a framework-protected broadcast sent by the privileged telephony process.
                // EXPORTED is required because that sender may use a non-system privileged UID.
                ContextCompat.registerReceiver(
                    applicationContext,
                    receiver,
                    IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                    ContextCompat.RECEIVER_EXPORTED
                )
            } catch (error: RuntimeException) {
                Log.w(TAG, "Unable to register the legacy call-state broadcast receiver", error)
                return
            }

            // Close the race where the call ended before the one-shot receiver was registered.
            val callStillActive = runCatching {
                getSystemService(TelecomManager::class.java)?.isInCall
            }.getOrNull()
            if (callStillActive == false) {
                CallerOverlayManager.dismissOverlay(applicationContext)
                runCatching { applicationContext.unregisterReceiver(receiver) }.fold(onSuccess = {}, onFailure = {})
            }
        }
    }

    companion object {
        private const val TAG = "DaleelCallScreening"
    }

}
