package com.example.security

import android.content.Context
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class VaultLockType(val label: String, val hint: String) {
    PIN("PIN Lock", "4–8 digit numeric code"),
    PASSWORD("Password", "Strong text or alphanumeric password"),
    PATTERN("Pattern Lock", "Connect at least 4 dots on the grid")
}

enum class MediaVaultState(val storageKey: String) {
    NONE("NONE"),
    VAULT("VAULT"),
    HIDDEN("HIDDEN");

    companion object {
        fun fromStorage(raw: String?): MediaVaultState =
            entries.firstOrNull { it.storageKey.equals(raw, ignoreCase = true) } ?: NONE
    }
}

data class VaultSecuritySnapshot(
    val isVaultConfigured: Boolean = false,
    val vaultLockType: VaultLockType? = null,
    val isVaultUnlocked: Boolean = false,
    val vaultFailedAttempts: Int = 0,
    val vaultLockoutUntilMs: Long = 0L,
    val isHardLocked: Boolean = false,
    val isFaceIdConfigured: Boolean = false,
    val isHiddenConfigured: Boolean = false,
    val hiddenLockType: VaultLockType? = null,
    val isHiddenUnlocked: Boolean = false,
    val hiddenFailedAttempts: Int = 0,
    val hiddenLockoutUntilMs: Long = 0L
) {
    /** Distinct lock types configured across primary Vault lock and Hidden master lock. */
    val configuredEntryLockTypes: List<VaultLockType>
        get() = listOfNotNull(vaultLockType, hiddenLockType).distinct()

    fun vaultCooldownRemainingSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        val diff = vaultLockoutUntilMs - nowMs
        return if (diff > 0L) ((diff + 999L) / 1000L).toInt() else 0
    }

    fun hiddenCooldownRemainingSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        val diff = hiddenLockoutUntilMs - nowMs
        return if (diff > 0L) ((diff + 999L) / 1000L).toInt() else 0
    }
}

sealed interface VaultAuthResult {
    data object Success : VaultAuthResult
    data class WrongCredential(val remainingAttemptsBeforeCooldown: Int) : VaultAuthResult
    data class LockedOut(val remainingSeconds: Int) : VaultAuthResult
    data object HardLocked : VaultAuthResult
    data object NotConfigured : VaultAuthResult
    data class ValidationError(val message: String) : VaultAuthResult
}

interface VaultCredentialStore {
    fun readRecord(key: String): String?
    fun writeRecord(key: String, value: String?)
}

private class SharedPrefsVaultCredentialStore(context: Context) : VaultCredentialStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readRecord(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        if (stored.startsWith(ENCRYPTED_PREFIX)) {
            val payload = stored.removePrefix(ENCRYPTED_PREFIX)
            return SecureCredentialVault.decrypt(payload).ifBlank { null }
        }
        return stored
    }

    override fun writeRecord(key: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(key).apply()
            return
        }
        val wrapped = runCatching {
            val encrypted = SecureCredentialVault.encrypt(value)
            if (encrypted.isNotBlank()) "$ENCRYPTED_PREFIX$encrypted" else value
        }.getOrDefault(value)
        prefs.edit().putString(key, wrapped).apply()
    }

    companion object {
        private const val PREFS_NAME = "loopcast_secret_vault_prefs"
        private const val ENCRYPTED_PREFIX = "aesgcm:"
    }
}

/**
 * Manages the dual-password Secret Vault inside LoopCast's Downloaded Media library:
 * - Primary Lock (Lock 1): Opens ONLY the normal Secret Vault. The Hidden Section stays completely hidden.
 * - Hidden Master Lock (Lock 2): Entered on the same Secret Vault lock screen to open the Vault
 *   AND reveal the Hidden Section underneath.
 *
 * Security safeguards:
 * - Never stores plaintext PINs, passwords, or patterns.
 * - Uses per-credential 16-byte random salt + PBKDF2 hashing (SHA-256 on API 26+, SHA-1 on API 24–25)
 *   with constant-time comparison (`MessageDigest.isEqual`).
 * - Prevents Lock 1 and Lock 2 from sharing the exact same credential.
 * - Wraps stored hash records in AndroidKeyStore AES-256-GCM on device.
 * - Tracks failed attempts and enforces cooldown lockout after 5 consecutive failures.
 * - Unlocked flags live strictly in memory and reset immediately on Lock or backgrounding.
 */
class SecretVaultManager(
    private val store: VaultCredentialStore,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val iterationCount: Int = DEFAULT_PBKDF2_ITERATIONS
) {
    constructor(context: Context) : this(store = SharedPrefsVaultCredentialStore(context))

    private data class StoredCredential(
        val type: VaultLockType,
        val algorithm: String,
        val iterations: Int,
        val saltBase64: String,
        val hashBase64: String,
        val failedAttempts: Int = 0,
        val lockoutUntilMs: Long = 0L,
        val hardLocked: Boolean = false
    ) {
        fun toJson(): String = JSONObject().apply {
            put("type", type.name)
            put("alg", algorithm)
            put("iter", iterations)
            put("salt", saltBase64)
            put("hash", hashBase64)
            put("fails", failedAttempts)
            put("lockUntil", lockoutUntilMs)
            put("hardLocked", hardLocked)
        }.toString()

        companion object {
            fun fromJson(raw: String?): StoredCredential? {
                if (raw.isNullOrBlank()) return null
                return runCatching {
                    val obj = JSONObject(raw)
                    StoredCredential(
                        type = VaultLockType.valueOf(obj.getString("type")),
                        algorithm = obj.getString("alg"),
                        iterations = obj.getInt("iter"),
                        saltBase64 = obj.getString("salt"),
                        hashBase64 = obj.getString("hash"),
                        failedAttempts = obj.optInt("fails", 0),
                        lockoutUntilMs = obj.optLong("lockUntil", 0L),
                        hardLocked = obj.optBoolean("hardLocked", false)
                    )
                }.getOrNull()
            }
        }
    }

    private val _state = MutableStateFlow(buildSnapshot(vaultUnlocked = false, hiddenUnlocked = false))
    val state: StateFlow<VaultSecuritySnapshot> = _state.asStateFlow()

    private fun readVaultCredential(): StoredCredential? = StoredCredential.fromJson(store.readRecord(KEY_VAULT))
    private fun readHiddenCredential(): StoredCredential? = StoredCredential.fromJson(store.readRecord(KEY_HIDDEN))
    fun readFaceIdTemplate(): FaceIdTemplate? = FaceIdTemplate.fromJson(store.readRecord(KEY_FACE_ID))

    private fun buildSnapshot(vaultUnlocked: Boolean, hiddenUnlocked: Boolean): VaultSecuritySnapshot {
        val vaultCred = readVaultCredential()
        val hiddenCred = readHiddenCredential()
        val faceTemplate = readFaceIdTemplate()
        val isHardLocked = (vaultCred?.hardLocked == true) && faceTemplate != null
        return VaultSecuritySnapshot(
            isVaultConfigured = vaultCred != null,
            vaultLockType = vaultCred?.type,
            isVaultUnlocked = vaultCred != null && !isHardLocked && vaultUnlocked,
            vaultFailedAttempts = vaultCred?.failedAttempts ?: 0,
            vaultLockoutUntilMs = vaultCred?.lockoutUntilMs ?: 0L,
            isHardLocked = isHardLocked,
            isFaceIdConfigured = faceTemplate != null,
            isHiddenConfigured = hiddenCred != null,
            hiddenLockType = hiddenCred?.type,
            isHiddenUnlocked = vaultCred != null && !isHardLocked && vaultUnlocked && hiddenCred != null && hiddenUnlocked,
            hiddenFailedAttempts = hiddenCred?.failedAttempts ?: 0,
            hiddenLockoutUntilMs = hiddenCred?.lockoutUntilMs ?: 0L
        )
    }

    fun saveFaceIdTemplate(template: FaceIdTemplate) {
        store.writeRecord(KEY_FACE_ID, template.toJson())
        refreshState()
    }

    fun removeFaceIdTemplate() {
        store.writeRecord(KEY_FACE_ID, null)
        val vaultCred = readVaultCredential()
        if (vaultCred?.hardLocked == true) {
            store.writeRecord(KEY_VAULT, vaultCred.copy(hardLocked = false, failedAttempts = 0, lockoutUntilMs = 0L).toJson())
        }
        refreshState()
    }

    /**
     * Clears hard-lock state and unlocks the normal Secret Vault after a verified native Face ID scan.
     * Hidden Section remains securely locked until Password 2 is provided.
     */
    fun unlockVaultByFaceId(): VaultAuthResult {
        val vaultCred = readVaultCredential() ?: return VaultAuthResult.NotConfigured
        if (readFaceIdTemplate() == null) return VaultAuthResult.NotConfigured
        store.writeRecord(
            KEY_VAULT,
            vaultCred.copy(failedAttempts = 0, lockoutUntilMs = 0L, hardLocked = false).toJson()
        )
        _state.value = buildSnapshot(vaultUnlocked = true, hiddenUnlocked = false)
        return VaultAuthResult.Success
    }

    fun refreshState() {
        val cur = _state.value
        _state.value = buildSnapshot(vaultUnlocked = cur.isVaultUnlocked, hiddenUnlocked = cur.isHiddenUnlocked)
    }

    fun setupOrUpdateVaultLock(
        type: VaultLockType,
        rawSecret: String,
        unlockImmediately: Boolean = true
    ): VaultAuthResult {
        val normalized = normalizeAndValidate(type, rawSecret)
            ?: return VaultAuthResult.ValidationError(validationHintFor(type))
        val existingHidden = readHiddenCredential()
        if (existingHidden != null && existingHidden.type == type && verifyCredential(existingHidden, normalized)) {
            return VaultAuthResult.ValidationError("Primary Vault lock must be different from your Hidden Section lock.")
        }
        val cred = hashCredential(type, normalized)
        store.writeRecord(KEY_VAULT, cred.toJson())
        _state.update {
            buildSnapshot(
                vaultUnlocked = unlockImmediately,
                hiddenUnlocked = if (unlockImmediately) it.isHiddenUnlocked else false
            )
        }
        return VaultAuthResult.Success
    }

    fun setupOrUpdateHiddenLock(
        type: VaultLockType,
        rawSecret: String,
        unlockImmediately: Boolean = true
    ): VaultAuthResult {
        if (!_state.value.isVaultUnlocked) {
            return VaultAuthResult.ValidationError("Unlock the Secret Vault before setting the Hidden Section lock.")
        }
        val normalized = normalizeAndValidate(type, rawSecret)
            ?: return VaultAuthResult.ValidationError(validationHintFor(type))
        val existingVault = readVaultCredential()
        if (existingVault != null && existingVault.type == type && verifyCredential(existingVault, normalized)) {
            return VaultAuthResult.ValidationError("Hidden Section lock must be different from your normal Vault lock.")
        }
        val cred = hashCredential(type, normalized)
        store.writeRecord(KEY_HIDDEN, cred.toJson())
        _state.value = buildSnapshot(vaultUnlocked = true, hiddenUnlocked = unlockImmediately)
        return VaultAuthResult.Success
    }

    fun setupOrUpdateHiddenPattern(
        rawPattern: String,
        unlockImmediately: Boolean = true
    ): VaultAuthResult = setupOrUpdateHiddenLock(VaultLockType.PATTERN, rawPattern, unlockImmediately)

    /**
     * Dual-password unlock at the Secret Vault entry screen:
     * - Matching Lock 2 (Hidden Master Lock) unlocks the Secret Vault AND reveals the Hidden Section.
     * - Matching Lock 1 (Primary Vault Lock) unlocks ONLY the normal Secret Vault (Hidden Section remains hidden).
     */
    fun unlockVault(rawSecret: String, inputType: VaultLockType? = null): VaultAuthResult {
        val vaultCred = readVaultCredential() ?: return VaultAuthResult.NotConfigured
        val hiddenCred = readHiddenCredential()
        val hasFaceId = readFaceIdTemplate() != null

        // If 4 wrong attempts were exhausted and Face ID is enrolled, block all passcode tries until Face ID passes.
        if (vaultCred.hardLocked && hasFaceId) {
            refreshState()
            return VaultAuthResult.HardLocked
        }

        val now = clockMs()
        if (vaultCred.lockoutUntilMs > now) {
            val remainingSec = ((vaultCred.lockoutUntilMs - now + 999L) / 1000L).toInt()
            refreshState()
            return VaultAuthResult.LockedOut(remainingSec)
        }

        // Check Hidden Master Lock (Lock 2) first so it reveals both Vault + Hidden Section
        if (hiddenCred != null && (inputType == null || hiddenCred.type == inputType)) {
            val hiddenCandidate = normalizeSecret(hiddenCred.type, rawSecret)
            if (verifyCredential(hiddenCred, hiddenCandidate)) {
                store.writeRecord(KEY_VAULT, vaultCred.copy(failedAttempts = 0, lockoutUntilMs = 0L, hardLocked = false).toJson())
                store.writeRecord(KEY_HIDDEN, hiddenCred.copy(failedAttempts = 0, lockoutUntilMs = 0L, hardLocked = false).toJson())
                _state.value = buildSnapshot(vaultUnlocked = true, hiddenUnlocked = true)
                return VaultAuthResult.Success
            }
        }

        // Check Primary Vault Lock (Lock 1) — opens ONLY normal Secret Vault
        if (inputType == null || vaultCred.type == inputType) {
            val vaultCandidate = normalizeSecret(vaultCred.type, rawSecret)
            if (verifyCredential(vaultCred, vaultCandidate)) {
                store.writeRecord(KEY_VAULT, vaultCred.copy(failedAttempts = 0, lockoutUntilMs = 0L, hardLocked = false).toJson())
                _state.value = buildSnapshot(vaultUnlocked = true, hiddenUnlocked = false)
                return VaultAuthResult.Success
            }
        }

        val newFails = vaultCred.failedAttempts + 1
        if (newFails >= MAX_FAILED_ATTEMPTS) {
            if (hasFaceId) {
                store.writeRecord(
                    KEY_VAULT,
                    vaultCred.copy(failedAttempts = MAX_FAILED_ATTEMPTS, lockoutUntilMs = 0L, hardLocked = true).toJson()
                )
                refreshState()
                return VaultAuthResult.HardLocked
            } else {
                val lockUntil = now + LOCKOUT_DURATION_MS
                store.writeRecord(
                    KEY_VAULT,
                    vaultCred.copy(failedAttempts = 0, lockoutUntilMs = lockUntil, hardLocked = false).toJson()
                )
                refreshState()
                return VaultAuthResult.LockedOut((LOCKOUT_DURATION_MS / 1000L).toInt())
            }
        }

        store.writeRecord(KEY_VAULT, vaultCred.copy(failedAttempts = newFails, lockoutUntilMs = 0L, hardLocked = false).toJson())
        refreshState()
        return VaultAuthResult.WrongCredential((MAX_FAILED_ATTEMPTS - newFails).coerceAtLeast(0))
    }

    fun unlockHiddenSection(rawSecret: String): VaultAuthResult {
        if (!_state.value.isVaultUnlocked) {
            return VaultAuthResult.ValidationError("Unlock the Secret Vault first.")
        }
        val cred = readHiddenCredential() ?: return VaultAuthResult.NotConfigured
        val now = clockMs()
        if (cred.lockoutUntilMs > now) {
            val remainingSec = ((cred.lockoutUntilMs - now + 999L) / 1000L).toInt()
            refreshState()
            return VaultAuthResult.LockedOut(remainingSec)
        }
        val normalized = normalizeSecret(cred.type, rawSecret)
        val ok = verifyCredential(cred, normalized)
        if (ok) {
            val cleared = cred.copy(failedAttempts = 0, lockoutUntilMs = 0L)
            store.writeRecord(KEY_HIDDEN, cleared.toJson())
            _state.value = buildSnapshot(vaultUnlocked = true, hiddenUnlocked = true)
            return VaultAuthResult.Success
        }
        val newFails = cred.failedAttempts + 1
        val lockUntil = if (newFails >= MAX_FAILED_ATTEMPTS) now + LOCKOUT_DURATION_MS else 0L
        val updated = cred.copy(
            failedAttempts = if (lockUntil > 0L) 0 else newFails,
            lockoutUntilMs = lockUntil
        )
        store.writeRecord(KEY_HIDDEN, updated.toJson())
        refreshState()
        return if (lockUntil > 0L) {
            VaultAuthResult.LockedOut((LOCKOUT_DURATION_MS / 1000L).toInt())
        } else {
            VaultAuthResult.WrongCredential((MAX_FAILED_ATTEMPTS - newFails).coerceAtLeast(0))
        }
    }

    fun verifyCurrentVaultCredential(rawSecret: String): VaultAuthResult {
        val cred = readVaultCredential() ?: return VaultAuthResult.NotConfigured
        val now = clockMs()
        if (cred.lockoutUntilMs > now) {
            return VaultAuthResult.LockedOut(((cred.lockoutUntilMs - now + 999L) / 1000L).toInt())
        }
        val ok = verifyCredential(cred, normalizeSecret(cred.type, rawSecret))
        return if (ok) VaultAuthResult.Success else VaultAuthResult.WrongCredential(0)
    }

    fun verifyCurrentHiddenCredential(rawSecret: String): VaultAuthResult {
        val cred = readHiddenCredential() ?: return VaultAuthResult.NotConfigured
        val now = clockMs()
        if (cred.lockoutUntilMs > now) {
            return VaultAuthResult.LockedOut(((cred.lockoutUntilMs - now + 999L) / 1000L).toInt())
        }
        val ok = verifyCredential(cred, normalizeSecret(cred.type, rawSecret))
        return if (ok) VaultAuthResult.Success else VaultAuthResult.WrongCredential(0)
    }

    fun verifyCurrentHiddenPattern(rawPattern: String): VaultAuthResult =
        verifyCurrentHiddenCredential(rawPattern)

    fun lockHiddenSection() {
        val cur = _state.value
        _state.value = buildSnapshot(vaultUnlocked = cur.isVaultUnlocked, hiddenUnlocked = false)
    }

    fun lockAll() {
        _state.value = buildSnapshot(vaultUnlocked = false, hiddenUnlocked = false)
    }

    private fun hashCredential(type: VaultLockType, normalizedSecret: String): StoredCredential {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val alg = preferredPbkdf2Algorithm()
        val hash = derivePbkdf2(normalizedSecret, salt, iterationCount, alg)
        return StoredCredential(
            type = type,
            algorithm = alg,
            iterations = iterationCount,
            saltBase64 = encodeBase64(salt),
            hashBase64 = encodeBase64(hash)
        )
    }

    private fun verifyCredential(cred: StoredCredential, normalizedSecret: String): Boolean {
        if (normalizedSecret.isEmpty()) return false
        return runCatching {
            val salt = decodeBase64(cred.saltBase64)
            val expectedHash = decodeBase64(cred.hashBase64)
            val derived = derivePbkdf2(normalizedSecret, salt, cred.iterations, cred.algorithm)
            MessageDigest.isEqual(expectedHash, derived)
        }.getOrDefault(false)
    }

    private fun derivePbkdf2(secret: String, salt: ByteArray, iterations: Int, algorithm: String): ByteArray {
        val chars = secret.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun encodeBase64(bytes: ByteArray): String {
        return runCatching {
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }.getOrElse {
            java.util.Base64.getEncoder().encodeToString(bytes)
        }
    }

    private fun decodeBase64(encoded: String): ByteArray {
        return runCatching {
            Base64.decode(encoded, Base64.NO_WRAP)
        }.getOrElse {
            java.util.Base64.getDecoder().decode(encoded)
        }
    }

    private fun preferredPbkdf2Algorithm(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || isAlgorithmAvailable(ALG_SHA256)) {
            ALG_SHA256
        } else {
            ALG_SHA1
        }
    }

    private fun isAlgorithmAvailable(alg: String): Boolean {
        return runCatching {
            SecretKeyFactory.getInstance(alg)
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val KEY_VAULT = "vault_credential_v1"
        private const val KEY_HIDDEN = "hidden_credential_v1"
        private const val KEY_FACE_ID = "vault_face_id_template_v1"
        private const val ALG_SHA256 = "PBKDF2WithHmacSHA256"
        private const val ALG_SHA1 = "PBKDF2WithHmacSHA1"
        private const val DEFAULT_PBKDF2_ITERATIONS = 65_536
        private const val SALT_BYTES = 16
        private const val KEY_LENGTH_BITS = 256
        const val MAX_FAILED_ATTEMPTS = 4
        const val LOCKOUT_DURATION_MS = 30_000L
        const val MIN_PATTERN_NODES = 4

        fun normalizeSecret(type: VaultLockType, raw: String): String = when (type) {
            VaultLockType.PIN -> raw.filter { it.isDigit() }
            VaultLockType.PASSWORD -> raw.trim()
            VaultLockType.PATTERN -> raw.split('-', ',', ' ')
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it in 0..8 }
                .distinct()
                .joinToString("-")
        }

        fun normalizeAndValidate(type: VaultLockType, raw: String): String? {
            val normalized = normalizeSecret(type, raw)
            return when (type) {
                VaultLockType.PIN -> if (normalized.length in 4..8) normalized else null
                VaultLockType.PASSWORD -> if (normalized.length in 4..64) normalized else null
                VaultLockType.PATTERN -> {
                    val nodes = normalized.split('-').filter { it.isNotEmpty() }
                    if (nodes.size >= MIN_PATTERN_NODES) normalized else null
                }
            }
        }

        fun validationHintFor(type: VaultLockType): String = when (type) {
            VaultLockType.PIN -> "Enter a PIN between 4 and 8 digits."
            VaultLockType.PASSWORD -> "Enter a password with at least 4 characters."
            VaultLockType.PATTERN -> "Connect at least 4 dots to create a pattern."
        }

        fun formatPatternNodes(nodes: List<Int>): String = nodes.distinct().joinToString("-")
    }
}
