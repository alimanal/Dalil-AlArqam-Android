package com.example.security

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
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
    IMPORT_DATA, IMPORT_EXTERNAL_DATABASE, MANAGE_CATEGORIES, MANAGE_EXCEPTIONS, MANAGE_USERS,
    BACKUP_EXPORT, BACKUP_RESTORE, BACKUP_RESTORE_DIRECTORY, BACKUP_RESTORE_SMS_ARCHIVES,
    SECURITY_SETTINGS, SEARCH_SMS_ARCHIVES, SEARCH_SMS_ASSOCIATIONS
}
data class UserSession(val role: AppUserRole, val lastActivityElapsedRealtime: Long)

sealed class StandardPinResult {
    data object Success : StandardPinResult()
    data object NotConfigured : StandardPinResult()
    data object WrongPin : StandardPinResult()
    data class LockedOut(val remainingSeconds: Long) : StandardPinResult()
}

sealed class SessionPinLoginResult {
    data object Success : SessionPinLoginResult()
    data object WrongPin : SessionPinLoginResult()
    data object NotConfigured : SessionPinLoginResult()
    data class LockedOut(val remainingSeconds: Long) : SessionPinLoginResult()
}

private data class StandardAccountVault(
    val salt: String,
    val verifier: String,
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L,
    val lockoutTier: Int = 0
)

/**
 * The installation-selected role is encrypted by Android Keystore and restored on later launches.
 * The standard PIN verifier and lockout state are also AES-GCM sealed by the same Keystore key.
 */
class UserAccountManager(
    context: Context,
    private val sealer: MasterKeySealer = AndroidKeystoreSealer()
) {
    private val vaultFile = File(context.filesDir, VAULT_FILE_NAME)
    private val sessionFile = File(context.filesDir, SESSION_FILE_NAME)
    private val sessionAtomicFile = AtomicFile(sessionFile)
    private val random = SecureRandom()

    private val _session = MutableStateFlow(
        readPersistedRole()?.let { UserSession(it, SystemClock.elapsedRealtime()) }
    )
    val session: StateFlow<UserSession?> = _session.asStateFlow()

    @Synchronized
    fun configureStandardPin(pin: String) {
        if (currentRole() != AppUserRole.OWNER) {
            throw SecurityException("إنشاء حساب المستخدم أو تغيير رمزه متاح للمدير فقط")
        }
        configureStandardPinInternal(pin)
    }

    /**
     * First-install activation only. The caller must first validate the bundled installation code.
     * It stores the local verifier and persists the STANDARD role without granting owner access.
     */
    @Synchronized
    fun activateStandardUserFromInstallation(pin: String) {
        check(_session.value == null) { "تم تفعيل حساب على هذا الجهاز بالفعل" }
        configureStandardPinInternal(pin)
        persistRole(AppUserRole.STANDARD)
        _session.value = UserSession(AppUserRole.STANDARD, SystemClock.elapsedRealtime())
    }

    private fun configureStandardPinInternal(pin: String) {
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
        if (pin.length != STANDARD_PIN_LENGTH || !pin.all { it.isDigit() }) return StandardPinResult.WrongPin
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
            persistRole(AppUserRole.STANDARD)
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

    /** Non-mutating check used to route the shared PIN field without charging wrong attempts. */
    @Synchronized
    fun checkStandardPin(pin: String, nowMs: Long = System.currentTimeMillis()): PinCheckResult {
        val vault = readVaultOrNull() ?: return PinCheckResult.NotConfigured
        if (vault.lockedUntilEpochMs > nowMs) {
            return PinCheckResult.LockedOut(
                ((vault.lockedUntilEpochMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
            )
        }
        if (pin.length != STANDARD_PIN_LENGTH || !pin.all(Char::isDigit)) return PinCheckResult.NoMatch
        val salt = decode(vault.salt) ?: return PinCheckResult.NotConfigured
        val expected = decode(vault.verifier) ?: return PinCheckResult.NotConfigured
        val actual = SecurityManager.deriveKey(pin.toCharArray(), salt)
        return if (MessageDigest.isEqual(actual, expected)) PinCheckResult.Match else PinCheckResult.NoMatch
    }

    /** Must only be called after SecurityManager verifies the owner or installation code. */
    @Synchronized
    fun activateOwnerSession(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()) {
        persistRole(AppUserRole.OWNER)
        _session.value = UserSession(AppUserRole.OWNER, nowElapsedRealtime)
    }

    @Synchronized
    fun recordActivity(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): Boolean {
        val current = _session.value ?: return false
        _session.value = current.copy(lastActivityElapsedRealtime = nowElapsedRealtime)
        return true
    }

    @Synchronized
    fun currentRole(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): AppUserRole? = _session.value?.role

    @Synchronized
    fun logout() {
        _session.value = null
        sessionAtomicFile.delete()
    }

    fun isAllowed(
        permission: OwnerPermission,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val role = currentRole(nowElapsedRealtime) ?: return false
        return when (permission) {
            OwnerPermission.SEARCH, OwnerPermission.VIEW_DIRECTORY, OwnerPermission.CALLER_ID,
            OwnerPermission.IMPORT_EXTERNAL_DATABASE -> true
            OwnerPermission.SEARCH_SMS_ARCHIVES -> role == AppUserRole.OWNER
            OwnerPermission.SEARCH_SMS_ASSOCIATIONS,
            OwnerPermission.BACKUP_RESTORE_DIRECTORY,
            OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES -> role == AppUserRole.OWNER || role == AppUserRole.STANDARD
            else -> role == AppUserRole.OWNER
        }
    }

    private fun readPersistedRole(): AppUserRole? {
        if (!sessionFile.isFile) return null
        return runCatching {
            val role = String(sealer.unseal(sessionAtomicFile.openRead().use { it.readBytes() }), Charsets.UTF_8)
            AppUserRole.valueOf(role)
        }.getOrNull()
    }

    private fun persistRole(role: AppUserRole) {
        var stream: FileOutputStream? = null
        try {
            stream = sessionAtomicFile.startWrite()
            stream.write(sealer.seal(role.name.toByteArray(Charsets.UTF_8)))
            sessionAtomicFile.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) sessionAtomicFile.failWrite(stream)
            throw IllegalStateException("تعذر حفظ جلسة الحساب على الجهاز", error)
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
            .toString().toByteArray(Charsets.UTF_8)
        val temp = File(vaultFile.parentFile, "$VAULT_FILE_NAME.tmp")
        FileOutputStream(temp).use { stream ->
            stream.write(sealer.seal(plain))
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
        private const val MAX_LOCKOUT_TIER = 4
        private const val SALT_BYTES = 16
        private const val VAULT_FILE_NAME = "daleel_standard_user_vault.bin"
        private const val SESSION_FILE_NAME = "daleel_active_role.bin"
    }
}
