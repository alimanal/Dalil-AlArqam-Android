package com.example.security

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

enum class AppUserRole { OWNER, STANDARD }

enum class OwnerPermission {
    SEARCH,
    VIEW_DIRECTORY,
    CALLER_ID,
    ADD_RECORD,
    EDIT_RECORD,
    DELETE_RECORD,
    IMPORT_DATA,
    MANAGE_CATEGORIES,
    MANAGE_EXCEPTIONS,
    MANAGE_USERS,
    BACKUP_RESTORE,
    SECURITY_SETTINGS
}

data class UserSession(
    val role: AppUserRole,
    val lastActivityElapsedRealtime: Long
)

sealed class StandardPinResult {
    data object Success : StandardPinResult()
    data object NotConfigured : StandardPinResult()
    data object WrongPin : StandardPinResult()
    data class LockedOut(val remainingSeconds: Long) : StandardPinResult()
}

/**
 * Local account/session foundation. It stores only a salted PBKDF2 verifier,
 * never a PIN. Authentication sessions are intentionally memory-only so a
 * process restart always returns to the login gate.
 */
class UserAccountManager(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val random = SecureRandom()
    private val _session = MutableStateFlow<UserSession?>(null)
    val session: StateFlow<UserSession?> = _session.asStateFlow()

    @Synchronized
    fun configureStandardPin(pin: String) {
        require(pin.length == STANDARD_PIN_LENGTH && pin.all(Char::isDigit)) {
            "رمز المستخدم العادي يجب أن يتكون من أربعة أرقام"
        }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val verifier = SecurityManager.deriveKey(pin.toCharArray(), salt)
        val saved = prefs.edit()
            .putString(KEY_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_VERIFIER, Base64.encodeToString(verifier, Base64.NO_WRAP))
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKED_UNTIL, 0L)
            .putInt(KEY_LOCKOUT_TIER, 0)
            .commit()
        check(saved) { "تعذر حفظ إعدادات المستخدم" }
        _session.value = null
    }

    fun isStandardUserConfigured(): Boolean =
        prefs.contains(KEY_SALT) && prefs.contains(KEY_VERIFIER)

    @Synchronized
    fun verifyStandardPin(pin: String, nowMs: Long = System.currentTimeMillis()): StandardPinResult {
        if (!isStandardUserConfigured()) return StandardPinResult.NotConfigured
        val lockedUntil = prefs.getLong(KEY_LOCKED_UNTIL, 0L)
        if (lockedUntil > nowMs) {
            return StandardPinResult.LockedOut(((lockedUntil - nowMs + 999L) / 1000L).coerceAtLeast(1L))
        }
        val salt = decode(KEY_SALT) ?: return StandardPinResult.NotConfigured
        val expected = decode(KEY_VERIFIER) ?: return StandardPinResult.NotConfigured
        val actual = SecurityManager.deriveKey(pin.toCharArray(), salt)
        if (MessageDigest.isEqual(actual, expected)) {
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKED_UNTIL, 0L)
                .putInt(KEY_LOCKOUT_TIER, 0)
                .commit()
            _session.value = UserSession(AppUserRole.STANDARD, SystemClock.elapsedRealtime())
            return StandardPinResult.Success
        }

        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        if (attempts >= MAX_FAILED_ATTEMPTS) {
            val tier = (prefs.getInt(KEY_LOCKOUT_TIER, 0) + 1).coerceAtMost(MAX_LOCKOUT_TIER)
            val duration = BASE_LOCKOUT_MS * (1L shl (tier - 1))
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putInt(KEY_LOCKOUT_TIER, tier)
                .putLong(KEY_LOCKED_UNTIL, nowMs + duration)
                .commit()
            return StandardPinResult.LockedOut(duration / 1000L)
        }
        prefs.edit().putInt(KEY_FAILED_ATTEMPTS, attempts).commit()
        return StandardPinResult.WrongPin
    }

    /** Call only after SecurityManager has returned PinVerificationResult.Success. */
    @Synchronized
    fun activateOwnerSession(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()) {
        _session.value = UserSession(AppUserRole.OWNER, nowElapsedRealtime)
    }

    @Synchronized
    fun recordActivity(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): Boolean {
        val current = _session.value ?: return false
        if (nowElapsedRealtime - current.lastActivityElapsedRealtime >= SESSION_TIMEOUT_MS) {
            _session.value = null
            return false
        }
        _session.value = current.copy(lastActivityElapsedRealtime = nowElapsedRealtime)
        return true
    }

    @Synchronized
    fun currentRole(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): AppUserRole? {
        val current = _session.value ?: return null
        if (nowElapsedRealtime - current.lastActivityElapsedRealtime >= SESSION_TIMEOUT_MS) {
            _session.value = null
            return null
        }
        return current.role
    }

    fun logout() {
        _session.value = null
    }

    fun isAllowed(permission: OwnerPermission, nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): Boolean {
        val role = currentRole(nowElapsedRealtime) ?: return false
        return when (permission) {
            OwnerPermission.SEARCH,
            OwnerPermission.VIEW_DIRECTORY,
            OwnerPermission.CALLER_ID -> true
            else -> role == AppUserRole.OWNER
        }
    }

    private fun decode(key: String): ByteArray? =
        prefs.getString(key, null)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }

    companion object {
        const val STANDARD_PIN_LENGTH = 4
        const val MAX_FAILED_ATTEMPTS = 5
        const val BASE_LOCKOUT_MS = 60_000L
        const val SESSION_TIMEOUT_MS = 5 * 60_000L
        private const val MAX_LOCKOUT_TIER = 4
        private const val SALT_BYTES = 16
        private const val PREFS_NAME = "daleel_user_accounts"
        private const val KEY_SALT = "standard_pin_salt"
        private const val KEY_VERIFIER = "standard_pin_verifier"
        private const val KEY_FAILED_ATTEMPTS = "standard_failed_attempts"
        private const val KEY_LOCKED_UNTIL = "standard_locked_until"
        private const val KEY_LOCKOUT_TIER = "standard_lockout_tier"
    }
}
