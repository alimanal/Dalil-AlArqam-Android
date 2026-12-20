package com.example.security

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
private data class SealedSecurityVault(
    val pinSaltB64: String,
    val pinVerifierB64: String,
    val recoverySaltB64: String,
    val recoveryVerifierB64: String,
    val dekB64: String,
    val dekWrappedByPinB64: String,
    val dekWrappedByRecoveryB64: String,
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L,
    val lockoutTier: Int = 0
)

sealed class PinVerificationResult {
    data object Success : PinVerificationResult()
    data class WrongPin(val remainingAttempts: Int) : PinVerificationResult()
    data class LockedOut(val remainingSeconds: Long) : PinVerificationResult()
    data object NotConfigured : PinVerificationResult()
}

sealed class PinCheckResult {
    data object Match : PinCheckResult()
    data object NoMatch : PinCheckResult()
    data object NotConfigured : PinCheckResult()
    data class LockedOut(val remainingSeconds: Long) : PinCheckResult()
}

data class SecurityUiState(
    val isOwnerConfigured: Boolean = false,
    val isAppManuallyLocked: Boolean = false,
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L
)

class DatabaseKeyUnavailableException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

class SecurityManager(
    context: Context,
    private val sealer: MasterKeySealer = AndroidKeystoreSealer()
) {
    private val vaultFile = File(context.filesDir, VAULT_FILE_NAME)
    private val pendingRecoveryFile = File(context.filesDir, PENDING_RECOVERY_FILE_NAME)
    private val rng = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    private val _securityState = MutableStateFlow(loadInitialUiState())
    val securityState: StateFlow<SecurityUiState> = _securityState.asStateFlow()

    init {
        // Upgrade installations that already received the old random recovery string.
        // The vault and database-encryption key remain intact; only the recovery wrapper changes.
        runCatching { migrateRecoveryCredentialToFixedCode() }.fold(onSuccess = {}, onFailure = {})
    }

    @Synchronized
    fun isOwnerConfigured(): Boolean = vaultFile.exists()

    @Synchronized
    fun getOrCreateDatabaseKey(): ByteArray {
        if (vaultFile.exists()) {
            val vault = readVaultOrNull()
                ?: throw DatabaseKeyUnavailableException(
                    "ملف مفاتيح قاعدة البيانات موجود لكنه غير قابل للقراءة؛ تم الاحتفاظ بقاعدة البيانات دون تعديل."
                )
            val dek = runCatching { Base64.decode(vault.dekB64, Base64.NO_WRAP) }
                .getOrElse { throw DatabaseKeyUnavailableException("تعذر فك مفتاح قاعدة البيانات المحفوظ.", it) }
            if (dek.size != 32) throw DatabaseKeyUnavailableException("طول مفتاح قاعدة البيانات المحفوظ غير صالح؛ لم يتم استبداله.")
            return dek
        }
        val tempFile = File(vaultFile.parentFile, TEMP_DEK_FILE_NAME)
        if (tempFile.exists()) {
            val dek = runCatching { sealer.unseal(tempFile.readBytes()) }
                .getOrElse { throw DatabaseKeyUnavailableException("تعذر استعادة مفتاح التهيئة المؤقت.", it) }
            if (dek.size != 32) throw DatabaseKeyUnavailableException("مفتاح التهيئة المؤقت غير صالح.")
            return dek
        }
        val existingDatabase = File(vaultFile.parentFile?.parentFile, "databases/daleel_alarqam_encrypted.db")
        if (existingDatabase.exists() && existingDatabase.length() > 0L) {
            throw DatabaseKeyUnavailableException(
                "قاعدة بيانات مشفرة موجودة دون ملف مفتاح قابل للاستعادة؛ تم الاحتفاظ بالملف الأصلي ولم يُنشأ مفتاح بديل."
            )
        }
        val freshDek = ByteArray(32).also { rng.nextBytes(it) }
        writeAtomically(
            tempFile,
            sealer.seal(freshDek),
            "تعذر حفظ مفتاح قاعدة البيانات المؤقت بأمان."
        )
        return freshDek
    }

    @Synchronized
    fun setupOwnerPinAndGenerateRecoveryKey(pin: String): String {
        require(pin.length >= MIN_PIN_LENGTH && pin.all { it.isDigit() }) {
            "يجب أن يتكون رمز المالك من $MIN_PIN_LENGTH أرقام على الأقل"
        }

        val dek = getOrCreateDatabaseKey()
        val recoveryKey = generateFormattedRecoveryKey()
        val normalizedRecovery = normalizeRecoveryKey(recoveryKey)

        val pinSalt = ByteArray(16).also { rng.nextBytes(it) }
        val recoverySalt = ByteArray(16).also { rng.nextBytes(it) }

        val pinKek = deriveKey(pin.toCharArray(), pinSalt)
        val recKek = deriveKey(normalizedRecovery.toCharArray(), recoverySalt)

        val pinVerifier = sha256(pinKek + "VERIFIER".toByteArray())
        val recVerifier = sha256(recKek + "VERIFIER".toByteArray())

        val dekWrappedPin = aesGcmEncrypt(pinKek, dek)
        val dekWrappedRec = aesGcmEncrypt(recKek, dek)

        val vault = SealedSecurityVault(
            pinSaltB64 = Base64.encodeToString(pinSalt, Base64.NO_WRAP),
            pinVerifierB64 = Base64.encodeToString(pinVerifier, Base64.NO_WRAP),
            recoverySaltB64 = Base64.encodeToString(recoverySalt, Base64.NO_WRAP),
            recoveryVerifierB64 = Base64.encodeToString(recVerifier, Base64.NO_WRAP),
            dekB64 = Base64.encodeToString(dek, Base64.NO_WRAP),
            dekWrappedByPinB64 = Base64.encodeToString(dekWrappedPin, Base64.NO_WRAP),
            dekWrappedByRecoveryB64 = Base64.encodeToString(dekWrappedRec, Base64.NO_WRAP),
            failedAttempts = 0,
            lockedUntilEpochMs = 0L,
            lockoutTier = 0
        )
        writeVault(vault)
        writePendingRecoveryKey(recoveryKey)
        File(vaultFile.parentFile, TEMP_DEK_FILE_NAME).delete()
        refreshUiState(isManuallyLocked = false)
        return recoveryKey
    }

    /**
     * Apply the fixed installation owner code while preserving the existing database DEK
     * and recovery-key wrapper. This changes credentials only; the database is untouched.
     */
    @Synchronized
    fun initializeOwnerPinFromInstallation(pin: String): String? {
        require(pin.length == 4 && pin.all { it.isDigit() }) {
            "رمز تفعيل المالك غير صالح"
        }
        val existing = readVaultOrNull()
        if (existing == null) return setupOwnerPinAndGenerateRecoveryKey(pin)

        val dek = Base64.decode(existing.dekB64, Base64.NO_WRAP)
        val newPinSalt = ByteArray(16).also { rng.nextBytes(it) }
        val newPinKek = deriveKey(pin.toCharArray(), newPinSalt)
        val newPinVerifier = sha256(newPinKek + "VERIFIER".toByteArray())
        val newDekWrappedPin = aesGcmEncrypt(newPinKek, dek)

        // Re-issue the recovery credential consistently for both new and existing installs.
        val recoverySalt = ByteArray(16).also { rng.nextBytes(it) }
        val recoveryKek = deriveKey(FIXED_RECOVERY_KEY.toCharArray(), recoverySalt)
        val recoveryVerifier = sha256(recoveryKek + "VERIFIER".toByteArray())
        val newDekWrappedRecovery = aesGcmEncrypt(recoveryKek, dek)

        writeVault(
            existing.copy(
                pinSaltB64 = Base64.encodeToString(newPinSalt, Base64.NO_WRAP),
                pinVerifierB64 = Base64.encodeToString(newPinVerifier, Base64.NO_WRAP),
                dekWrappedByPinB64 = Base64.encodeToString(newDekWrappedPin, Base64.NO_WRAP),
                recoverySaltB64 = Base64.encodeToString(recoverySalt, Base64.NO_WRAP),
                recoveryVerifierB64 = Base64.encodeToString(recoveryVerifier, Base64.NO_WRAP),
                dekWrappedByRecoveryB64 = Base64.encodeToString(newDekWrappedRecovery, Base64.NO_WRAP),
                failedAttempts = 0,
                lockedUntilEpochMs = 0L,
                lockoutTier = 0
            )
        )
        writePendingRecoveryKey(FIXED_RECOVERY_KEY)
        refreshUiState(isManuallyLocked = false)
        return FIXED_RECOVERY_KEY
    }

    @Synchronized
    private fun migrateRecoveryCredentialToFixedCode() {
        val existing = readVaultOrNull() ?: return
        val oldSalt = Base64.decode(existing.recoverySaltB64, Base64.NO_WRAP)
        val expectedVerifier = Base64.decode(existing.recoveryVerifierB64, Base64.NO_WRAP)
        val candidateKey = deriveKey(FIXED_RECOVERY_KEY.toCharArray(), oldSalt)
        val candidateVerifier = sha256(candidateKey + "VERIFIER".toByteArray())

        // Already migrated (or newly initialized): do not re-show a dismissed recovery code.
        if (MessageDigest.isEqual(candidateVerifier, expectedVerifier)) return

        val dek = Base64.decode(existing.dekB64, Base64.NO_WRAP)
        val newSalt = ByteArray(16).also { rng.nextBytes(it) }
        val recoveryKey = deriveKey(FIXED_RECOVERY_KEY.toCharArray(), newSalt)
        val verifier = sha256(recoveryKey + "VERIFIER".toByteArray())
        val wrappedDek = aesGcmEncrypt(recoveryKey, dek)

        writeVault(
            existing.copy(
                recoverySaltB64 = Base64.encodeToString(newSalt, Base64.NO_WRAP),
                recoveryVerifierB64 = Base64.encodeToString(verifier, Base64.NO_WRAP),
                dekWrappedByRecoveryB64 = Base64.encodeToString(wrappedDek, Base64.NO_WRAP)
            )
        )
        writePendingRecoveryKey(FIXED_RECOVERY_KEY)
        refreshUiState()
    }

    @Synchronized
    fun getPendingRecoveryKey(): String? {
        if (!pendingRecoveryFile.isFile) return null
        return runCatching {
            String(sealer.unseal(pendingRecoveryFile.readBytes()), Charsets.UTF_8)
        }.getOrNull()
    }

    @Synchronized
    fun acknowledgePendingRecoveryKey() {
        pendingRecoveryFile.delete()
    }

    private fun writePendingRecoveryKey(recoveryKey: String) {
        writeAtomically(
            pendingRecoveryFile,
            sealer.seal(recoveryKey.toByteArray(Charsets.UTF_8)),
            "تعذر حفظ مفتاح الاسترداد المؤقت بأمان"
        )
    }

    @Synchronized
    fun verifyOwnerPin(pin: String, nowMs: Long = System.currentTimeMillis()): PinVerificationResult {
        val vault = readVaultOrNull() ?: return PinVerificationResult.NotConfigured

        if (vault.lockedUntilEpochMs > nowMs) {
            val remaining = ((vault.lockedUntilEpochMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
            return PinVerificationResult.LockedOut(remaining)
        }

        val pinSalt = Base64.decode(vault.pinSaltB64, Base64.NO_WRAP)
        val expectedVerifier = Base64.decode(vault.pinVerifierB64, Base64.NO_WRAP)
        val candidateKek = deriveKey(pin.toCharArray(), pinSalt)
        val candidateVerifier = sha256(candidateKek + "VERIFIER".toByteArray())

        return if (MessageDigest.isEqual(candidateVerifier, expectedVerifier)) {
            val cleared = vault.copy(failedAttempts = 0, lockedUntilEpochMs = 0L, lockoutTier = 0)
            writeVault(cleared)
            refreshUiState(isManuallyLocked = false)
            PinVerificationResult.Success
        } else {
            val attempts = vault.failedAttempts + 1
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                val tier = (vault.lockoutTier + 1).coerceAtMost(4)
                val lockoutDurationMs = BASE_LOCKOUT_MS * (1L shl (tier - 1))
                val lockedUntil = nowMs + lockoutDurationMs
                writeVault(
                    vault.copy(
                        failedAttempts = 0,
                        lockedUntilEpochMs = lockedUntil,
                        lockoutTier = tier
                    )
                )
                refreshUiState()
                PinVerificationResult.LockedOut(lockoutDurationMs / 1000L)
            } else {
                writeVault(vault.copy(failedAttempts = attempts))
                refreshUiState()
                PinVerificationResult.WrongPin(MAX_FAILED_ATTEMPTS - attempts)
            }
        }
    }

    /** Checks the owner credential without incrementing failed-attempt counters. */
    @Synchronized
    fun checkOwnerPin(pin: String, nowMs: Long = System.currentTimeMillis()): PinCheckResult {
        val vault = readVaultOrNull() ?: return PinCheckResult.NotConfigured
        if (vault.lockedUntilEpochMs > nowMs) {
            return PinCheckResult.LockedOut(
                ((vault.lockedUntilEpochMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
            )
        }
        if (pin.length < MIN_PIN_LENGTH || !pin.all(Char::isDigit)) return PinCheckResult.NoMatch
        val salt = Base64.decode(vault.pinSaltB64, Base64.NO_WRAP)
        val expected = Base64.decode(vault.pinVerifierB64, Base64.NO_WRAP)
        val candidate = deriveKey(pin.toCharArray(), salt)
        val verifier = sha256(candidate + "VERIFIER".toByteArray())
        return if (MessageDigest.isEqual(verifier, expected)) PinCheckResult.Match else PinCheckResult.NoMatch
    }

    @Synchronized
    fun verifyRecoveryKeyAndResetPin(recoveryKey: String, newPin: String): Boolean {
        require(newPin.length >= MIN_PIN_LENGTH && newPin.all { it.isDigit() }) {
            "يجب أن يتكون رمز المالك الجديد من $MIN_PIN_LENGTH أرقام على الأقل"
        }
        val vault = readVaultOrNull() ?: return false
        val normalizedRecovery = normalizeRecoveryKey(recoveryKey)
        val recSalt = Base64.decode(vault.recoverySaltB64, Base64.NO_WRAP)
        val expectedVerifier = Base64.decode(vault.recoveryVerifierB64, Base64.NO_WRAP)
        val candidateKek = deriveKey(normalizedRecovery.toCharArray(), recSalt)
        val candidateVerifier = sha256(candidateKek + "VERIFIER".toByteArray())

        if (!MessageDigest.isEqual(candidateVerifier, expectedVerifier)) {
            return false
        }

        val dek = aesGcmDecrypt(candidateKek, Base64.decode(vault.dekWrappedByRecoveryB64, Base64.NO_WRAP))
        val newPinSalt = ByteArray(16).also { rng.nextBytes(it) }
        val newPinKek = deriveKey(newPin.toCharArray(), newPinSalt)
        val newPinVerifier = sha256(newPinKek + "VERIFIER".toByteArray())
        val newDekWrappedPin = aesGcmEncrypt(newPinKek, dek)

        writeVault(
            vault.copy(
                pinSaltB64 = Base64.encodeToString(newPinSalt, Base64.NO_WRAP),
                pinVerifierB64 = Base64.encodeToString(newPinVerifier, Base64.NO_WRAP),
                dekWrappedByPinB64 = Base64.encodeToString(newDekWrappedPin, Base64.NO_WRAP),
                failedAttempts = 0,
                lockedUntilEpochMs = 0L,
                lockoutTier = 0
            )
        )
        refreshUiState(isManuallyLocked = false)
        return true
    }

    @Synchronized
    fun changeOwnerPin(currentPin: String, newPin: String): PinVerificationResult {
        val check = verifyOwnerPin(currentPin)
        if (check !is PinVerificationResult.Success) return check

        require(newPin.length >= MIN_PIN_LENGTH && newPin.all { it.isDigit() }) {
            "يجب أن يتكون الرمز الجديد من $MIN_PIN_LENGTH أرقام على الأقل"
        }
        val vault = readVaultOrNull() ?: return PinVerificationResult.NotConfigured
        val dek = Base64.decode(vault.dekB64, Base64.NO_WRAP)
        val newPinSalt = ByteArray(16).also { rng.nextBytes(it) }
        val newPinKek = deriveKey(newPin.toCharArray(), newPinSalt)
        val newPinVerifier = sha256(newPinKek + "VERIFIER".toByteArray())
        val newDekWrappedPin = aesGcmEncrypt(newPinKek, dek)

        writeVault(
            vault.copy(
                pinSaltB64 = Base64.encodeToString(newPinSalt, Base64.NO_WRAP),
                pinVerifierB64 = Base64.encodeToString(newPinVerifier, Base64.NO_WRAP),
                dekWrappedByPinB64 = Base64.encodeToString(newDekWrappedPin, Base64.NO_WRAP)
            )
        )
        refreshUiState()
        return PinVerificationResult.Success
    }

    @Synchronized
    fun verifyRecoveryKeyMatches(recoveryKey: String): Boolean {
        val vault = readVaultOrNull() ?: return false
        val normalizedRecovery = normalizeRecoveryKey(recoveryKey)
        val recSalt = Base64.decode(vault.recoverySaltB64, Base64.NO_WRAP)
        val expectedVerifier = Base64.decode(vault.recoveryVerifierB64, Base64.NO_WRAP)
        val candidateKek = deriveKey(normalizedRecovery.toCharArray(), recSalt)
        val candidateVerifier = sha256(candidateKek + "VERIFIER".toByteArray())
        return MessageDigest.isEqual(candidateVerifier, expectedVerifier)
    }

    fun lockUiManually() {
        if (isOwnerConfigured()) {
            _securityState.value = _securityState.value.copy(isAppManuallyLocked = true)
        }
    }

    private fun loadInitialUiState(): SecurityUiState {
        val vault = readVaultOrNull()
        return SecurityUiState(
            isOwnerConfigured = vault != null,
            isAppManuallyLocked = false, // Manual lock only, never auto-locked on exit
            failedAttempts = vault?.failedAttempts ?: 0,
            lockedUntilEpochMs = vault?.lockedUntilEpochMs ?: 0L
        )
    }

    private fun refreshUiState(isManuallyLocked: Boolean = _securityState.value.isAppManuallyLocked) {
        val vault = readVaultOrNull()
        _securityState.value = SecurityUiState(
            isOwnerConfigured = vault != null,
            isAppManuallyLocked = isManuallyLocked,
            failedAttempts = vault?.failedAttempts ?: 0,
            lockedUntilEpochMs = vault?.lockedUntilEpochMs ?: 0L
        )
    }

    private fun readVaultOrNull(): SealedSecurityVault? {
        if (!vaultFile.exists()) return null
        return runCatching {
            val plainJson = String(sealer.unseal(vaultFile.readBytes()), Charsets.UTF_8)
            json.decodeFromString<SealedSecurityVault>(plainJson)
        }.getOrNull()
    }

    private fun writeVault(vault: SealedSecurityVault) {
        val serialized = json.encodeToString(vault).toByteArray(Charsets.UTF_8)
        writeAtomically(
            vaultFile,
            sealer.seal(serialized),
            "تعذر حفظ ملف الحماية بأمان."
        )
    }

    /**
     * App-private storage is normally created by Android, but startup and test contexts
     * may expose a not-yet-created files directory. Never write key material until the
     * directory is verified, and commit each sealed file through a synced sibling file.
     */
    private fun writeAtomically(destination: File, contents: ByteArray, errorMessage: String) {
        val directory = destination.parentFile
            ?: throw DatabaseKeyUnavailableException("مسار تخزين مفاتيح الحماية غير صالح.")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw DatabaseKeyUnavailableException(
                "تعذر إنشاء مجلد بيانات الحماية؛ لم يتم تغيير مفاتيح قاعدة البيانات."
            )
        }

        val temporary = File(directory, destination.name + ".tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(contents)
                output.fd.sync()
            }
            if (!temporary.renameTo(destination)) {
                throw DatabaseKeyUnavailableException(errorMessage)
            }
        } catch (failure: Throwable) {
            temporary.delete()
            throw failure
        }
    }

    private fun generateFormattedRecoveryKey(): String = FIXED_RECOVERY_KEY

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MAX_FAILED_ATTEMPTS = 5
        const val BASE_LOCKOUT_MS = 60_000L
        private const val PBKDF2_ITERATIONS = 100_000
        private const val VAULT_FILE_NAME = "daleel_security_vault.bin"
        private const val TEMP_DEK_FILE_NAME = "daleel_init_dek.bin"
        private const val PENDING_RECOVERY_FILE_NAME = "daleel_pending_recovery.bin"
        private const val FIXED_RECOVERY_KEY = "6644"

        fun normalizeRecoveryKey(input: String): String {
            return input.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        }

        fun deriveKey(secretChars: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
            val spec = PBEKeySpec(secretChars, salt, iterations, 256)
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        }

        fun aesGcmEncrypt(keyBytes: ByteArray, plaintext: ByteArray): ByteArray {
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext)
            return ByteArray(1 + iv.size + ct.size).apply {
                this[0] = iv.size.toByte()
                System.arraycopy(iv, 0, this, 1, iv.size)
                System.arraycopy(ct, 0, this, 1 + iv.size, ct.size)
            }
        }

        fun aesGcmDecrypt(keyBytes: ByteArray, encrypted: ByteArray): ByteArray {
            require(encrypted.size > 13) { "حزمة التشفير تالفة" }
            val ivLen = encrypted[0].toInt() and 0xFF
            val iv = encrypted.copyOfRange(1, 1 + ivLen)
            val ct = encrypted.copyOfRange(1 + ivLen, encrypted.size)
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(ct)
        }

        fun sha256(bytes: ByteArray): ByteArray {
            return MessageDigest.getInstance("SHA-256").digest(bytes)
        }
    }
}
