// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import helium314.keyboard.latin.utils.LogCatcher
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * VaultSessionManager handles secure pattern storage (salted SHA-256 hash)
 * and in-memory session timers for Privacy Vault (4m) and Security Vault (3m).
 *
 * All telemetry sent to LogCatcher is strictly sanitized: zero PII, zero credentials,
 * zero pattern coordinates.
 */
object VaultSessionManager {
    private const val TAG = "VaultSessionManager"

    private const val PREF_PATTERN_SALT = "pref_vault_pattern_salt"
    private const val PREF_PATTERN_HASH = "pref_vault_pattern_hash"

    const val PREF_SEPARATE_PATTERNS = "pref_vault_separate_patterns"
    const val PREF_REQUIRE_GATEKEEPER = "pref_vault_require_gatekeeper"
    const val PREF_GATEKEEPER_PRIVACY_VAULT = "pref_vault_gatekeeper_privacy_vault"
    const val PREF_GATEKEEPER_SECURITY_VAULT = "pref_vault_gatekeeper_security_vault"
    const val PREF_BIOMETRIC_ENABLED = "pref_vault_biometric_enabled"
    const val PREF_PHONE_PIN_ENABLED = "pref_vault_phone_pin_enabled"
    const val PREF_PRIMARY_UNLOCK_METHOD = "pref_vault_primary_unlock_method"
    const val PREF_BACKUP_UNLOCK_METHOD = "pref_vault_backup_unlock_method"
    const val PREF_BLOCK_SCREENSHOTS = "pref_vault_block_screenshots"
    private const val PREF_SECURITY_PATTERN_SALT = "pref_vault_security_pattern_salt"
    private const val PREF_SECURITY_PATTERN_HASH = "pref_vault_security_pattern_hash"

    enum class UnlockMethod(val id: String) {
        PATTERN("pattern"),
        BIOMETRIC("biometric"),
        DEVICE_PIN("device_pin");

        companion object {
            fun fromId(id: String?): UnlockMethod = when (id) {
                BIOMETRIC.id -> BIOMETRIC
                DEVICE_PIN.id -> DEVICE_PIN
                else -> PATTERN
            }
        }
    }

    const val PREF_SECURITY_VAULT_TIMEOUT = "pref_security_vault_timeout"
    const val PREF_PRIVACY_VAULT_TIMEOUT = "pref_privacy_vault_timeout"

    // Default session durations
    const val DEFAULT_PRIVACY_SESSION_DURATION_MS = 4 * 60 * 1000L  // 4 minutes
    const val DEFAULT_SECURITY_SESSION_DURATION_MS = 3 * 60 * 1000L // 3 minutes
    const val SETTINGS_SESSION_DURATION_MS = 3 * 60 * 1000L         // 3 minutes (isolated to Security Settings UI)

    // Backward compatibility aliases
    const val PRIVACY_SESSION_DURATION_MS = DEFAULT_PRIVACY_SESSION_DURATION_MS
    const val SECURITY_SESSION_DURATION_MS = DEFAULT_SECURITY_SESSION_DURATION_MS

    private const val PREF_FAILED_ATTEMPTS = "pref_vault_failed_attempts"
    private const val PREF_LOCKOUT_UNTIL_MS = "pref_vault_lockout_until_ms"
    private const val LOCKOUT_STATE_FILE = "security_vault_lockout_state.bin"

    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 30_000L // 30 seconds

    @Volatile
    private var privacySessionExpiryMs: Long = 0L

    @Volatile
    private var securitySessionExpiryMs: Long = 0L

    @Volatile
    private var settingsSessionExpiryMs: Long = 0L

    private val lockoutLock = Any()
    private var cachedFailedAttempts: Int = -1
    private var cachedLockoutUntilMs: Long = -1L
    private var lockoutStateReadFailed: Boolean = false

    private data class LockoutState(val failedAttempts: Int, val lockoutUntilMs: Long)

    /**
     * Shared file locking is used because SharedPreferences caches are process-local and cannot
     * safely coordinate brute-force attempts between the main app and the :autofill process.
     * The legacy preference values are retained as a migration source and compatibility mirror.
     */
    private fun <T> withLockoutStateFile(context: Context, action: (RandomAccessFile) -> T): T {
        val file = File(context.noBackupFilesDir, LOCKOUT_STATE_FILE)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        return RandomAccessFile(file, "rw").use { raf ->
            raf.channel.lock().use {
                if (raf.length() < 12L) {
                    val prefs = context.prefs()
                    raf.setLength(0L)
                    raf.writeInt(prefs.getInt(PREF_FAILED_ATTEMPTS, 0).coerceAtLeast(0))
                    raf.writeLong(prefs.getLong(PREF_LOCKOUT_UNTIL_MS, 0L).coerceAtLeast(0L))
                    raf.fd.sync()
                }
                action(raf)
            }
        }
    }

    private fun readLockoutState(raf: RandomAccessFile): LockoutState {
        raf.seek(0L)
        return LockoutState(
            failedAttempts = raf.readInt().coerceAtLeast(0),
            lockoutUntilMs = raf.readLong().coerceAtLeast(0L)
        )
    }

    private fun writeLockoutState(raf: RandomAccessFile, state: LockoutState) {
        raf.setLength(0L)
        raf.seek(0L)
        raf.writeInt(state.failedAttempts.coerceAtLeast(0))
        raf.writeLong(state.lockoutUntilMs.coerceAtLeast(0L))
        raf.fd.sync()
    }

    private fun persistLockoutMirror(context: Context, state: LockoutState) {
        context.prefs().edit {
            putInt(PREF_FAILED_ATTEMPTS, state.failedAttempts)
            if (state.lockoutUntilMs > 0L) putLong(PREF_LOCKOUT_UNTIL_MS, state.lockoutUntilMs)
            else remove(PREF_LOCKOUT_UNTIL_MS)
        }
    }

    fun getLockoutRemainingMs(context: Context): Long = synchronized(lockoutLock) {
        try {
            withLockoutStateFile(context) { raf ->
                var state = readLockoutState(raf)
                val now = System.currentTimeMillis()
                if (state.lockoutUntilMs > 0L && now >= state.lockoutUntilMs) {
                    state = LockoutState(0, 0L)
                    writeLockoutState(raf, state)
                    context.prefs().edit {
                        remove(PREF_FAILED_ATTEMPTS)
                        remove(PREF_LOCKOUT_UNTIL_MS)
                    }
                } else if (state.lockoutUntilMs - now > LOCKOUT_DURATION_MS) {
                    state = state.copy(lockoutUntilMs = now + LOCKOUT_DURATION_MS)
                    writeLockoutState(raf, state)
                    persistLockoutMirror(context, state)
                }
                cachedFailedAttempts = state.failedAttempts
                cachedLockoutUntilMs = state.lockoutUntilMs
                lockoutStateReadFailed = false
                if (state.lockoutUntilMs <= 0L) 0L
                else (state.lockoutUntilMs - now).coerceIn(0L, LOCKOUT_DURATION_MS)
            }
        } catch (t: Throwable) {
            cachedFailedAttempts = MAX_FAILED_ATTEMPTS
            cachedLockoutUntilMs = System.currentTimeMillis() + LOCKOUT_DURATION_MS
            lockoutStateReadFailed = true
            LogCatcher.log('E', TAG, "Lockout state read failed (" + t.javaClass.simpleName + ")")
            LOCKOUT_DURATION_MS
        }
    }

    fun getLockoutUntilMs(context: Context): Long {
        getLockoutRemainingMs(context)
        return synchronized(lockoutLock) {
            if (lockoutStateReadFailed) Long.MAX_VALUE else cachedLockoutUntilMs.coerceAtLeast(0L)
        }
    }

    fun isLockedOut(context: Context): Boolean = getLockoutRemainingMs(context) > 0L

    fun getFailedAttemptCount(context: Context): Int {
        getLockoutRemainingMs(context)
        return synchronized(lockoutLock) { cachedFailedAttempts.coerceAtLeast(0) }
    }

    fun resetLockout(context: Context? = null) = synchronized(lockoutLock) {
        if (context == null) {
            cachedFailedAttempts = 0
            cachedLockoutUntilMs = 0L
            return
        }
        try {
            withLockoutStateFile(context) { raf ->
                val cleared = LockoutState(0, 0L)
                writeLockoutState(raf, cleared)
                context.prefs().edit {
                    remove(PREF_FAILED_ATTEMPTS)
                    remove(PREF_LOCKOUT_UNTIL_MS)
                }
                cachedFailedAttempts = 0
                cachedLockoutUntilMs = 0L
                lockoutStateReadFailed = false
            }
        } catch (t: Throwable) {
            cachedFailedAttempts = MAX_FAILED_ATTEMPTS
            cachedLockoutUntilMs = System.currentTimeMillis() + LOCKOUT_DURATION_MS
            lockoutStateReadFailed = true
            LogCatcher.log('E', TAG, "Lockout reset failed (" + t.javaClass.simpleName + ")")
        }
    }

    private fun recordFailedAttemptLocked(context: Context): Boolean = synchronized(lockoutLock) {
        try {
            withLockoutStateFile(context) { raf ->
                val now = System.currentTimeMillis()
                val current = readLockoutState(raf)
                if (current.lockoutUntilMs > now) {
                    cachedFailedAttempts = current.failedAttempts
                    cachedLockoutUntilMs = current.lockoutUntilMs
                    true
                } else {
                    val attempts = if (current.lockoutUntilMs > 0L) 1 else current.failedAttempts + 1
                    val triggered = attempts >= MAX_FAILED_ATTEMPTS
                    val updated = LockoutState(
                        failedAttempts = attempts,
                        lockoutUntilMs = if (triggered) now + LOCKOUT_DURATION_MS else 0L
                    )
                    writeLockoutState(raf, updated)
                    persistLockoutMirror(context, updated)
                    cachedFailedAttempts = updated.failedAttempts
                    cachedLockoutUntilMs = updated.lockoutUntilMs
                    lockoutStateReadFailed = false
                    triggered
                }
            }
        } catch (t: Throwable) {
            cachedFailedAttempts = MAX_FAILED_ATTEMPTS
            cachedLockoutUntilMs = System.currentTimeMillis() + LOCKOUT_DURATION_MS
            lockoutStateReadFailed = true
            LogCatcher.log('E', TAG, "Lockout update failed (" + t.javaClass.simpleName + ")")
            true
        }
    }

    /** Checks if a master pattern is currently configured */
    fun isPatternSet(context: Context): Boolean {
        val sp = context.prefs()
        return sp.contains(PREF_PATTERN_HASH) && sp.contains(PREF_PATTERN_SALT)
    }

    fun isSeparatePatternsEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_SEPARATE_PATTERNS, false)
    }

    fun setSeparatePatternsEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_SEPARATE_PATTERNS, enabled)
            if (!enabled) {
                remove(PREF_SECURITY_PATTERN_SALT)
                remove(PREF_SECURITY_PATTERN_HASH)
            }
        }
    }

    fun isGatekeeperEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_REQUIRE_GATEKEEPER, true)
    }

    fun setGatekeeperEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_REQUIRE_GATEKEEPER, enabled)
        }
    }

    fun isPrivacyVaultGatekeeperEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_GATEKEEPER_PRIVACY_VAULT, true)
    }

    fun setPrivacyVaultGatekeeperEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_GATEKEEPER_PRIVACY_VAULT, enabled)
        }
    }

    fun isSecurityVaultGatekeeperEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_GATEKEEPER_SECURITY_VAULT, true)
    }

    fun setSecurityVaultGatekeeperEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_GATEKEEPER_SECURITY_VAULT, enabled)
        }
    }

    fun isBlockScreenshotsEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_BLOCK_SCREENSHOTS, true)
    }

    fun setBlockScreenshotsEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_BLOCK_SCREENSHOTS, enabled)
        }
    }

    fun isBiometricsSupported(context: Context): Boolean {
        return context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_FINGERPRINT)
    }

    fun isBiometricEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_BIOMETRIC_ENABLED, false)
    }

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_BIOMETRIC_ENABLED, enabled)
        }
    }

    fun isDevicePinSupported(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        return km?.isDeviceSecure ?: false
    }

    fun isPhonePinEnabled(context: Context): Boolean {
        return context.prefs().getBoolean(PREF_PHONE_PIN_ENABLED, false)
    }

    fun setPhonePinEnabled(context: Context, enabled: Boolean) {
        context.prefs().edit {
            putBoolean(PREF_PHONE_PIN_ENABLED, enabled)
        }
    }

    fun getPrimaryUnlockMethod(context: Context): UnlockMethod {
        val raw = context.prefs().getString(PREF_PRIMARY_UNLOCK_METHOD, UnlockMethod.PATTERN.id)
        val method = UnlockMethod.fromId(raw)
        // Auto-validate hardware/enrollment capability; fallback to PATTERN if unavailable
        return when (method) {
            UnlockMethod.BIOMETRIC -> if (isBiometricsSupported(context) && isBiometricEnabled(context)) method else UnlockMethod.PATTERN
            UnlockMethod.DEVICE_PIN -> if (isDevicePinSupported(context) && isPhonePinEnabled(context)) method else UnlockMethod.PATTERN
            UnlockMethod.PATTERN -> UnlockMethod.PATTERN
        }
    }

    fun setPrimaryUnlockMethod(context: Context, method: UnlockMethod) {
        context.prefs().edit {
            putString(PREF_PRIMARY_UNLOCK_METHOD, method.id)
            if (method == UnlockMethod.BIOMETRIC) {
                putBoolean(PREF_BIOMETRIC_ENABLED, true)
            } else if (method == UnlockMethod.DEVICE_PIN) {
                putBoolean(PREF_PHONE_PIN_ENABLED, true)
            }
        }
    }

    fun getBackupUnlockMethod(context: Context): UnlockMethod {
        val raw = context.prefs().getString(PREF_BACKUP_UNLOCK_METHOD, UnlockMethod.PATTERN.id)
        val method = UnlockMethod.fromId(raw)
        return when (method) {
            UnlockMethod.DEVICE_PIN -> if (isDevicePinSupported(context) && isPhonePinEnabled(context)) method else UnlockMethod.PATTERN
            else -> UnlockMethod.PATTERN
        }
    }

    fun setBackupUnlockMethod(context: Context, method: UnlockMethod) {
        context.prefs().edit {
            putString(PREF_BACKUP_UNLOCK_METHOD, method.id)
            if (method == UnlockMethod.DEVICE_PIN) {
                putBoolean(PREF_PHONE_PIN_ENABLED, true)
            }
        }
    }

    fun isSecurityPatternSet(context: Context): Boolean {
        if (!isSeparatePatternsEnabled(context)) {
            return isPatternSet(context)
        }
        val sp = context.prefs()
        return sp.contains(PREF_SECURITY_PATTERN_HASH) && sp.contains(PREF_SECURITY_PATTERN_SALT)
    }

    fun saveSecurityPattern(context: Context, pattern: List<Int>): Boolean {
        if (pattern.size < 4) {
            LogCatcher.log('W', TAG, "saveSecurityPattern: Pattern too short")
            return false
        }
        try {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val hash = computePbkdf2Hash(pattern, salt)

            context.prefs().edit {
                putString(PREF_SECURITY_PATTERN_SALT, salt.toHexString())
                putString(PREF_SECURITY_PATTERN_HASH, HASH_PREFIX_PBKDF2 + hash.toHexString())
            }
            resetLockout(context)
            LogCatcher.log('I', TAG, "saveSecurityPattern: Dedicated security vault pattern configured (PBKDF2-HMAC-SHA256)")
            return true
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "saveSecurityPattern error: ${t.message}", t)
            return false
        }
    }

    fun verifySecurityPattern(context: Context, pattern: List<Int>): Boolean {
        if (isLockedOut(context)) {
            LogCatcher.log('W', TAG, "verifySecurityPattern: Blocked by 30s brute-force lockout")
            return false
        }
        if (!isSeparatePatternsEnabled(context) || !isSecurityPatternSet(context)) {
            return verifyPattern(context, pattern)
        }
        val sp = context.prefs()
        val saltHex = sp.getString(PREF_SECURITY_PATTERN_SALT, null)
        val storedHashHex = sp.getString(PREF_SECURITY_PATTERN_HASH, null)

        if (saltHex == null || storedHashHex == null) {
            return verifyPattern(context, pattern)
        }

        try {
            val salt = saltHex.hexToByteArray()
            val matches = if (storedHashHex.startsWith(HASH_PREFIX_PBKDF2)) {
                val rawStored = storedHashHex.removePrefix(HASH_PREFIX_PBKDF2)
                val inputHash = computePbkdf2Hash(pattern, salt).toHexString()
                MessageDigest.isEqual(inputHash.toByteArray(), rawStored.toByteArray())
            } else {
                // Legacy SHA-256 verification with automatic PBKDF2 upgrade
                val inputHash = computeLegacySha256(pattern, salt).toHexString()
                val legacyMatch = MessageDigest.isEqual(inputHash.toByteArray(), storedHashHex.toByteArray())
                if (legacyMatch) {
                    saveSecurityPattern(context, pattern) // In-place upgrade
                    LogCatcher.log('I', TAG, "verifySecurityPattern: Upgraded legacy pattern hash to PBKDF2-HMAC-SHA256")
                }
                legacyMatch
            }

            if (matches) {
                resetLockout(context)
                LogCatcher.log('I', TAG, "verifySecurityPattern: Security verification succeeded")
            } else {
                val lockedNow = recordFailedAttemptLocked(context)
                LogCatcher.log(
                    'W',
                    TAG,
                    if (lockedNow) "verifySecurityPattern: Security verification failed (30s lockout triggered)"
                    else "verifySecurityPattern: Security verification failed"
                )
            }
            return matches
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "verifySecurityPattern error: ${t.message}", t)
            return false
        }
    }

    /** Saves a new pattern using PBKDF2-HMAC-SHA256 (100,000 iterations) */
    fun savePattern(context: Context, pattern: List<Int>): Boolean {
        if (pattern.size < 4) {
            LogCatcher.log('W', TAG, "savePattern: Pattern too short (min 4 nodes required)")
            return false
        }
        try {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val hash = computePbkdf2Hash(pattern, salt)

            context.prefs().edit {
                putString(PREF_PATTERN_SALT, salt.toHexString())
                putString(PREF_PATTERN_HASH, HASH_PREFIX_PBKDF2 + hash.toHexString())
            }
            resetLockout(context)
            LogCatcher.log('I', TAG, "savePattern: Master unlock pattern successfully configured (PBKDF2-HMAC-SHA256)")
            return true
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "savePattern error: ${t.message}", t)
            return false
        }
    }

    /** Verifies an input pattern against the stored hash with automatic PBKDF2 upgrade */
    fun verifyPattern(context: Context, pattern: List<Int>): Boolean {
        if (isLockedOut(context)) {
            LogCatcher.log('W', TAG, "verifyPattern: Blocked by 30s brute-force lockout")
            return false
        }
        val sp = context.prefs()
        val saltHex = sp.getString(PREF_PATTERN_SALT, null)
        val storedHashHex = sp.getString(PREF_PATTERN_HASH, null)

        if (saltHex == null || storedHashHex == null) {
            LogCatcher.log('W', TAG, "verifyPattern: Attempted verification without configured pattern")
            return false
        }

        try {
            val salt = saltHex.hexToByteArray()
            val matches = if (storedHashHex.startsWith(HASH_PREFIX_PBKDF2)) {
                val rawStored = storedHashHex.removePrefix(HASH_PREFIX_PBKDF2)
                val inputHash = computePbkdf2Hash(pattern, salt).toHexString()
                MessageDigest.isEqual(inputHash.toByteArray(), rawStored.toByteArray())
            } else {
                // Legacy SHA-256 verification with automatic PBKDF2 upgrade
                val inputHash = computeLegacySha256(pattern, salt).toHexString()
                val legacyMatch = MessageDigest.isEqual(inputHash.toByteArray(), storedHashHex.toByteArray())
                if (legacyMatch) {
                    savePattern(context, pattern) // In-place upgrade
                    LogCatcher.log('I', TAG, "verifyPattern: Upgraded legacy pattern hash to PBKDF2-HMAC-SHA256")
                }
                legacyMatch
            }

            if (matches) {
                resetLockout(context)
                LogCatcher.log('I', TAG, "verifyPattern: Verification succeeded")
            } else {
                val lockedNow = recordFailedAttemptLocked(context)
                LogCatcher.log(
                    'W',
                    TAG,
                    if (lockedNow) "verifyPattern: Verification failed (30s lockout triggered)"
                    else "verifyPattern: Verification failed (mismatch)"
                )
            }
            return matches
        } catch (t: Throwable) {
            LogCatcher.log('E', TAG, "verifyPattern error: ${t.message}", t)
            return false
        }
    }


    /** Clears configured pattern and purges active sessions */
    fun clearPattern(context: Context) {
        context.prefs().edit {
            remove(PREF_PATTERN_SALT)
            remove(PREF_PATTERN_HASH)
        }
        resetLockout(context)
        lockAll()
        LogCatcher.log('I', TAG, "clearPattern: Master pattern removed, all sessions purged")
    }

    // --- Session Timeout Preferences ---

    fun getSecurityTimeoutMs(context: Context?): Long {
        if (context == null) return DEFAULT_SECURITY_SESSION_DURATION_MS
        return context.prefs().getLong(PREF_SECURITY_VAULT_TIMEOUT, DEFAULT_SECURITY_SESSION_DURATION_MS)
    }

    fun getPrivacyTimeoutMs(context: Context?): Long {
        if (context == null) return DEFAULT_PRIVACY_SESSION_DURATION_MS
        return context.prefs().getLong(PREF_PRIVACY_VAULT_TIMEOUT, DEFAULT_PRIVACY_SESSION_DURATION_MS)
    }

    fun setSecurityTimeoutMs(context: Context, timeoutMs: Long) {
        context.prefs().edit { putLong(PREF_SECURITY_VAULT_TIMEOUT, timeoutMs) }
        LogCatcher.log('I', TAG, "setSecurityTimeoutMs: Security timeout updated to ${timeoutMs / 60000}m")
    }

    fun setPrivacyTimeoutMs(context: Context, timeoutMs: Long) {
        context.prefs().edit { putLong(PREF_PRIVACY_VAULT_TIMEOUT, timeoutMs) }
        LogCatcher.log('I', TAG, "setPrivacyTimeoutMs: Privacy timeout updated to ${timeoutMs / 60000}m")
    }

    // --- Session Management ---

    fun isPrivacySessionValid(): Boolean = SystemClock.elapsedRealtime() < privacySessionExpiryMs

    fun isSecuritySessionValid(): Boolean = SystemClock.elapsedRealtime() < securitySessionExpiryMs

    fun isSettingsSessionValid(): Boolean = SystemClock.elapsedRealtime() < settingsSessionExpiryMs

    fun isAnySessionValid(): Boolean = isPrivacySessionValid() || isSecuritySessionValid() || isSettingsSessionValid()

    fun getSecuritySessionRemainingMs(): Long = maxOf(0L, securitySessionExpiryMs - SystemClock.elapsedRealtime())

    fun getPrivacySessionRemainingMs(): Long = maxOf(0L, privacySessionExpiryMs - SystemClock.elapsedRealtime())

    fun getSettingsSessionRemainingMs(): Long = maxOf(0L, settingsSessionExpiryMs - SystemClock.elapsedRealtime())

    @JvmOverloads
    fun startPrivacySession(context: Context? = null) {
        resetLockout(context)
        val duration = getPrivacyTimeoutMs(context)
        privacySessionExpiryMs = SystemClock.elapsedRealtime() + duration
        LogCatcher.markComponentActive("VaultSessionManager", "Security", "Privacy Active")
        LogCatcher.log('I', TAG, "startPrivacySession: ${duration / 60000}m session started")
    }

    @JvmOverloads
    fun startSecuritySession(context: Context? = null) {
        resetLockout(context)
        val duration = getSecurityTimeoutMs(context)
        securitySessionExpiryMs = SystemClock.elapsedRealtime() + duration
        LogCatcher.markComponentActive("VaultSessionManager", "Security", "Security Active")
        LogCatcher.log('I', TAG, "startSecuritySession: ${duration / 60000}m session started")
    }

    @JvmOverloads
    fun startSettingsSession(context: Context? = null) {
        resetLockout(context)
        settingsSessionExpiryMs = SystemClock.elapsedRealtime() + SETTINGS_SESSION_DURATION_MS
        LogCatcher.markComponentActive("VaultSessionManager", "Security", "Settings Active")
        LogCatcher.log('I', TAG, "startSettingsSession: 3-minute settings session started")
    }

    fun lockPrivacy() {
        if (privacySessionExpiryMs == 0L) return
        privacySessionExpiryMs = 0L
        checkAndMarkInactive()
        LogCatcher.log('I', TAG, "lockPrivacy: Privacy vault session locked")
    }

    fun lockSecurity() {
        if (securitySessionExpiryMs == 0L) return
        securitySessionExpiryMs = 0L
        checkAndMarkInactive()
        LogCatcher.log('I', TAG, "lockSecurity: Security vault session locked")
    }

    fun lockSettings() {
        if (settingsSessionExpiryMs == 0L) return
        settingsSessionExpiryMs = 0L
        checkAndMarkInactive()
        LogCatcher.log('I', TAG, "lockSettings: Security settings session locked")
    }

    fun lockVaults() {
        val wasActive = privacySessionExpiryMs != 0L || securitySessionExpiryMs != 0L
        lockPrivacy()
        lockSecurity()
        checkAndMarkInactive()
        if (wasActive) {
            LogCatcher.log('I', TAG, "lockVaults: Privacy and Security vault sessions locked")
        }
    }

    fun lockAll() {
        val wasActive = privacySessionExpiryMs != 0L || securitySessionExpiryMs != 0L || settingsSessionExpiryMs != 0L
        lockPrivacy()
        lockSecurity()
        lockSettings()
        checkAndMarkInactive()
        if (wasActive) {
            LogCatcher.log('I', TAG, "lockAll: All vault and settings sessions locked")
        }
    }

    private fun checkAndMarkInactive() {
        if (!isPrivacySessionValid() && !isSecuritySessionValid() && !isSettingsSessionValid()) {
            LogCatcher.markComponentInactive("VaultSessionManager", "Locked")
        }
    }

    // --- Crypto Helpers ---

    private const val PBKDF2_ITERATIONS = 100_000
    private const val PBKDF2_KEY_LENGTH = 256
    const val HASH_PREFIX_PBKDF2 = "pbkdf2:100000:"

    fun computePbkdf2Hash(pattern: List<Int>, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        val patternChars = pattern.joinToString("").toCharArray()
        val spec = PBEKeySpec(patternChars, salt, iterations, PBKDF2_KEY_LENGTH)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return skf.generateSecret(spec).encoded
    }

    fun computeLegacySha256(pattern: List<Int>, salt: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        val patternBytes = ByteArray(pattern.size) { i -> pattern[i].toByte() }
        return md.digest(patternBytes)
    }

    fun deriveKeyFromSaltAndHash(salt: ByteArray, hashBytes: ByteArray): ByteArray {
        val spec = PBEKeySpec(hashBytes.toHexString().toCharArray(), salt, 10_000, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return skf.generateSecret(spec).encoded
    }

    fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

    fun String.hexToByteArray(): ByteArray {
        val result = ByteArray(length / 2)
        for (i in indices step 2) {
            result[i / 2] = substring(i, i + 2).toInt(16).toByte()
        }
        return result
    }
}

