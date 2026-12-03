package com.example.caller

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.DaleelApplication
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class DaleelCallScreeningService : CallScreeningService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

        serviceScope.launch {
            try {
                val app = applicationContext as DaleelApplication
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
                        isOutgoing = isOutgoing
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
            }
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
                        runCatching { tm.unregisterTelephonyCallback(this) }
                    }
                }
            }
            runCatching { tm.registerTelephonyCallback(mainExecutor, callback) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    if (state == TelephonyManager.CALL_STATE_IDLE) {
                        CallerOverlayManager.dismissOverlay(applicationContext)
                        @Suppress("DEPRECATION")
                        runCatching { tm.listen(this, LISTEN_NONE) }
                    }
                }
            }
            @Suppress("DEPRECATION")
            runCatching { tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE) }
        }
    }

    companion object {
        private const val TAG = "DaleelCallScreening"
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
