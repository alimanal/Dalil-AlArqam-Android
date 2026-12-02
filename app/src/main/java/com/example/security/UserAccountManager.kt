package com.example.security

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom

enum class AppUserRole { OWNER, STANDARD }

enum class OwnerPermission {
    SEARCH, VIEW_DIRECTORY, CALLER_ID, ADD_RECORD, EDIT_RECORD, DELETE_RECORD,
    IMPORT_DATA, MANAGE_CATEGORIES, MANAGE_EXCEPTIONS, MANAGE_USERS,
    BACKUP_RESTORE, SECURITY_SETTINGS
}

data class UserSession(val role: AppUserRole, val lastActivityElapsedRealtime: Long)

sealed class StandardPinResult {
    data object Success : StandardPinResult()
    data object NotConfigured : StandardPinResult()
    data object WrongPin : StandardPinResult()
    data class LockedOut(val remainingSeconds: Long) : StandardPinResult()
}

sealed class FirstLaunchLoginResult {
    data class Success(val role: AppUserRole) : FirstLaunchLoginResult()
    data class AlreadySelected(val role: AppUserRole) : FirstLaunchLoginResult()
    data object WrongPassword : FirstLaunchLoginResult()
    data object StoredRoleCorrupt : FirstLaunchLoginResult()
}

private data class StandardAccountVault(
    val salt: String,
    val verifier: String,
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L,
    val lockoutTier: Int = 0
)

/**
 * Local account/session foundation. The account vault is AES-GCM sealed by
 * Android Keystore and contains only a salted PBKDF2 verifier, never a PIN.
 * The selected role is persisted as AES-GCM sealed data using Android Keystore, so reopening
 * the app restores the chosen role without requesting the first-launch password again.
 */
class UserAccountManager(
    context: Context,
    private val sealer: MasterKeySealer = AndroidKeystoreSealer()
) {
    private val vaultFile = File(context.filesDir, VAULT_FILE_NAME)
    private val selectedRoleFile = File(context.filesDir, SELECTED_ROLE_FILE_NAME)
    private val random = SecureRandom()
    // The selected role survives process death and device restarts. It is sealed by Android Keystore.
    private val _session = MutableStateFlow(loadPersistedSession())
    val session: StateFlow<UserSession?> = _session.asStateFlow()

    /**
     * First-launch role selection. The role is written once and retained across process/device
     * restarts. This is intentionally separate from the owner PIN used for backup cryptography.
     */
    @Synchronized
    fun authenticateFirstLaunchPassword(password: String): FirstLaunchLoginResult {
        val savedRole = readPersistedRole()
        if (selectedRoleFile.exists()) {
            if (savedRole == null) return FirstLaunchLoginResult.StoredRoleCorrupt
            _session.value = UserSession(savedRole, SystemClock.elapsedRealtime())
            return FirstLaunchLoginResult.AlreadySelected(savedRole)
        }

        val role = when (password) {
            MANAGER_LOGIN_CODE -> AppUserRole.OWNER
            STANDARD_LOGIN_CODE -> AppUserRole.STANDARD
            else -> return FirstLaunchLoginResult.WrongPassword
        }
        persistSelectedRole(role)
        _session.value = UserSession(role, SystemClock.elapsedRealtime())
        return FirstLaunchLoginResult.Success(role)
    }

    private fun loadPersistedSession(): UserSession? =
        readPersistedRole()?.let { UserSession(it, SystemClock.elapsedRealtime()) }

    private fun readPersistedRole(): AppUserRole? {
        if (!selectedRoleFile.isFile) return null
        return runCatching {
            val roleText = String(sealer.unseal(selectedRoleFile.readBytes()), Charsets.UTF_8)
            AppUserRole.valueOf(roleText)
        }.getOrNull()
    }

    private fun persistSelectedRole(role: AppUserRole) {
        val sealed = sealer.seal(role.name.toByteArray(Charsets.UTF_8))
        val temp = File(selectedRoleFile.parentFile, "$SELECTED_ROLE_FILE_NAME.tmp")
        FileOutputStream(temp).use { stream ->
            stream.write(sealed)
            stream.fd.sync()
        }
        if (!temp.renameTo(selectedRoleFile)) {
            temp.delete()
            throw IllegalStateException("تعذر حفظ نوع الحساب بأمان")
        }
    }

    @Synchronized
    fun configureStandardPin(pin: String) {
        if (currentRole() != AppUserRole.OWNER) {
            throw SecurityException("إنشاء حساب المستخدم أو تغيير رمزه متاح للمدير فقط")
        }
        require(pin.length == STANDARD_PIN_LENGTH && pin.all { it.isDigit() }) {
            "رمز المستخدم العادي يجب أن يتكون من أربعة أرقام"
        }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val verifier = SecurityManager.deriveKey(pin.toCharArray(), salt)
        writeVault(
            StandardAccountVault(
                salt = Base64.encodeToString(salt, Base64.NO_WRAP),
                verifier = Base64.encodeToString(verifier, Base64.NO_WRAP)
            )
        )
    }

    @Synchronized
    fun isStandardUserConfigured(): Boolean = readVaultOrNull() != null

    @Synchronized
    fun verifyStandardPin(pin: String, nowMs: Long = System.currentTimeMillis()): StandardPinResult {
        val vault = readVaultOrNull() ?: return StandardPinResult.NotConfigured
        if (vault.lockedUntilEpochMs > nowMs) {
            return StandardPinResult.LockedOut(
                ((vault.lockedUntilEpochMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
            )
        }

        val salt = decode(vault.salt) ?: return StandardPinResult.NotConfigured
        val expected = decode(vault.verifier) ?: return StandardPinResult.NotConfigured
        val actual = SecurityManager.deriveKey(pin.toCharArray(), salt)
        if (MessageDigest.isEqual(actual, expected)) {
            writeVault(vault.copy(failedAttempts = 0, lockedUntilEpochMs = 0L, lockoutTier = 0))
            _session.value = UserSession(AppUserRole.STANDARD, SystemClock.elapsedRealtime())
            return StandardPinResult.Success
        }

        val attempts = vault.failedAttempts + 1
        if (attempts >= MAX_FAILED_ATTEMPTS) {
            val tier = (vault.lockoutTier + 1).coerceAtMost(MAX_LOCKOUT_TIER)
            val duration = BASE_LOCKOUT_MS * (1L shl (tier - 1))
            writeVault(
                vault.copy(
                    failedAttempts = 0,
                    lockedUntilEpochMs = nowMs + duration,
                    lockoutTier = tier
                )
            )
            return StandardPinResult.LockedOut(duration / 1000L)
        }
        writeVault(vault.copy(failedAttempts = attempts))
        return StandardPinResult.WrongPin
    }

    /** Used by the legacy owner-PIN flow only when no role has been selected yet. */
    @Synchronized
    fun activateOwnerSession(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()) {
        val selected = readPersistedRole()
        if (selected == AppUserRole.STANDARD) return
        _session.value = UserSession(selected ?: AppUserRole.OWNER, nowElapsedRealtime)
    }

    @Synchronized
    fun recordActivity(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): Boolean {
        val current = _session.value ?: return false
        // Role selection is a one-time first-launch decision; inactivity does not log the user out.
        _session.value = current.copy(lastActivityElapsedRealtime = nowElapsedRealtime)
        return true
    }

    @Synchronized
    fun currentRole(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): AppUserRole? =
        _session.value?.role

    /** Do not erase the persisted role on ordinary app close/logout actions. */
    @Synchronized
    fun logout() {
        _session.value = loadPersistedSession()
    }

    fun isAllowed(
        permission: OwnerPermission,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val role = currentRole(nowElapsedRealtime) ?: return false
        return when (permission) {
            OwnerPermission.SEARCH, OwnerPermission.VIEW_DIRECTORY, OwnerPermission.CALLER_ID -> true
            else -> role == AppUserRole.OWNER
        }
    }

    private fun decode(value: String): ByteArray? =
        runCatching { Base64.decode(value, Base64.NO_WRAP) }.getOrNull()

    private fun readVaultOrNull(): StandardAccountVault? {
        if (!vaultFile.isFile) return null
        return runCatching {
            val json = JSONObject(String(sealer.unseal(vaultFile.readBytes()), Charsets.UTF_8))
            StandardAccountVault(
                salt = json.getString("salt"),
                verifier = json.getString("verifier"),
                failedAttempts = json.optInt("failedAttempts", 0),
                lockedUntilEpochMs = json.optLong("lockedUntilEpochMs", 0L),
                lockoutTier = json.optInt("lockoutTier", 0)
            )
        }.getOrNull()
    }

    private fun writeVault(vault: StandardAccountVault) {
        val plain = JSONObject()
            .put("salt", vault.salt)
            .put("verifier", vault.verifier)
            .put("failedAttempts", vault.failedAttempts)
            .put("lockedUntilEpochMs", vault.lockedUntilEpochMs)
            .put("lockoutTier", vault.lockoutTier)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val sealed = sealer.seal(plain)
        val temp = File(vaultFile.parentFile, "$VAULT_FILE_NAME.tmp")
        FileOutputStream(temp).use { stream ->
            stream.write(sealed)
            stream.fd.sync()
        }
        if (!temp.renameTo(vaultFile)) {
            temp.delete()
            throw IllegalStateException("تعذر حفظ ملف حساب المستخدم بأمان")
        }
    }

    companion object {
        const val STANDARD_PIN_LENGTH = 4
        const val MAX_FAILED_ATTEMPTS = 5
        const val BASE_LOCKOUT_MS = 60_000L
        const val SESSION_TIMEOUT_MS = 5 * 60_000L
        private const val MAX_LOCKOUT_TIER = 4
        private const val SALT_BYTES = 16
        private const val VAULT_FILE_NAME = "daleel_standard_user_vault.bin"
        private const val SELECTED_ROLE_FILE_NAME = "daleel_selected_role.bin"
        const val MANAGER_LOGIN_CODE = "0937"
        const val STANDARD_LOGIN_CODE = "0281"
    }
}
