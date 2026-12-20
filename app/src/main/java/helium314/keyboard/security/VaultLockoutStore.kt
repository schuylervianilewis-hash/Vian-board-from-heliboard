// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security

import android.content.Context
import androidx.core.content.edit
import helium314.keyboard.latin.utils.LogCatcher
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Properties

/**
 * Cross-process brute-force state for the existing vault pattern verifier.
 * The state file contains only attempt count and a lockout deadline, never secrets.
 */
internal object VaultLockoutStore {
    private const val STATE_FILE = "security_vault_lockout.properties"
    private const val LOCK_FILE = "security_vault_lockout.lock"
    private const val KEY_ATTEMPTS = "failed_attempts"
    private const val KEY_LOCKOUT_UNTIL = "lockout_until_ms"
    private const val KEY_LOCKOUT_GENERATION = "lockout_generation"
    private val localLock = Any()

    fun remainingMs(context: Context): Long =
        withLockedState(context, VaultSessionManager.LOCKOUT_DURATION_MS, persistChanges = false) { state ->
            (state.long(KEY_LOCKOUT_UNTIL) - System.currentTimeMillis())
                .coerceIn(0L, VaultSessionManager.LOCKOUT_DURATION_MS)
        }

    fun failedAttempts(context: Context): Int =
        withLockedState(context, VaultSessionManager.MAX_FAILED_ATTEMPTS, persistChanges = false) { state ->
            state.int(KEY_ATTEMPTS).coerceIn(0, VaultSessionManager.MAX_FAILED_ATTEMPTS)
        }

    fun lockoutGeneration(context: Context): Long =
        withLockedState(context, -1L, persistChanges = false) { state ->
            state.long(KEY_LOCKOUT_GENERATION).coerceAtLeast(0L)
        }

    fun reset(context: Context) {
        withLockedState(context, Unit) { state ->
            if (state.long(KEY_LOCKOUT_UNTIL) > System.currentTimeMillis()) {
                state.setProperty(KEY_LOCKOUT_GENERATION, (state.long(KEY_LOCKOUT_GENERATION) + 1L).toString())
            }
            state.setProperty(KEY_ATTEMPTS, "0")
            state.setProperty(KEY_LOCKOUT_UNTIL, "0")
        }
    }

    /**
     * Revokes every outstanding process-local Autofill grant without changing
     * the brute-force counter or an active lockout deadline.
     *
     * A failed state read/write returns false; callers must continue to fail closed.
     */
    fun invalidateAuthorization(context: Context): Boolean =
        withLockedState(context, false) { state ->
            val generation = state.long(KEY_LOCKOUT_GENERATION).coerceAtLeast(0L)
            state.setProperty(KEY_LOCKOUT_GENERATION, (generation + 1L).toString())
            true
        }

    /** Returns true when this failure triggered or encountered an active lockout. */
    fun recordFailure(context: Context): Boolean =
        withLockedState(context, true) { state ->
            val now = System.currentTimeMillis()
            if (state.long(KEY_LOCKOUT_UNTIL) > now) {
                true
            } else {
                val attempts = state.int(KEY_ATTEMPTS).coerceAtLeast(0) + 1
                state.setProperty(KEY_ATTEMPTS, attempts.toString())
                if (attempts >= VaultSessionManager.MAX_FAILED_ATTEMPTS) {
                    state.setProperty(
                        KEY_LOCKOUT_UNTIL,
                        (now + VaultSessionManager.LOCKOUT_DURATION_MS).toString()
                    )
                    state.setProperty(KEY_LOCKOUT_GENERATION, (state.long(KEY_LOCKOUT_GENERATION) + 1L).toString())
                    true
                } else {
                    state.setProperty(KEY_LOCKOUT_UNTIL, "0")
                    false
                }
            }
        }

    private inline fun <T> withLockedState(
        context: Context,
        failureValue: T,
        persistChanges: Boolean = true,
        block: (Properties) -> T
    ): T = try {
        synchronized(localLock) {
            val directory = context.noBackupFilesDir
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("Unable to access private lockout directory")
            }
            val stateFile = File(directory, STATE_FILE)
            val lockFile = File(directory, LOCK_FILE)
            RandomAccessFile(lockFile, "rw").use { lockHandle ->
                lockHandle.channel.lock().use {
                    val state = loadState(context, stateFile)
                    normalize(state)
                    val result = block(state)
                    if (persistChanges) {
                        persistState(stateFile, state)
                        mirrorPreferences(context, state)
                    }
                    result
                }
            }
        }
    } catch (_: Throwable) {
        LogCatcher.log('E', TAG, "Cross-process lockout state unavailable; failing closed")
        failureValue
    }

    private fun loadState(context: Context, stateFile: File): Properties {
        val state = Properties()
        if (stateFile.isFile) {
            try {
                FileInputStream(stateFile).use { state.load(it) }
                if (!state.containsKey(KEY_ATTEMPTS) || !state.containsKey(KEY_LOCKOUT_UNTIL)) {
                    throw IllegalStateException("Incomplete lockout state")
                }
                val attempts = state.getProperty(KEY_ATTEMPTS)?.toIntOrNull()
                    ?: throw IllegalStateException("Invalid lockout attempt counter")
                val until = state.getProperty(KEY_LOCKOUT_UNTIL)?.toLongOrNull()
                    ?: throw IllegalStateException("Invalid lockout deadline")
                val generationRaw = state.getProperty(KEY_LOCKOUT_GENERATION)
                val generation = if (generationRaw == null) 0L else generationRaw.toLongOrNull()
                    ?: throw IllegalStateException("Invalid lockout generation")
                if (attempts !in 0..VaultSessionManager.MAX_FAILED_ATTEMPTS || until < 0L || generation < 0L) {
                    throw IllegalStateException("Out-of-range lockout state")
                }
                state.setProperty(KEY_LOCKOUT_GENERATION, generation.toString())
                return state
            } catch (_: Throwable) {
                state.setProperty(KEY_ATTEMPTS, VaultSessionManager.MAX_FAILED_ATTEMPTS.toString())
                state.setProperty(
                    KEY_LOCKOUT_UNTIL,
                    (System.currentTimeMillis() + VaultSessionManager.LOCKOUT_DURATION_MS).toString()
                )
                state.setProperty(KEY_LOCKOUT_GENERATION, "1")
                persistState(stateFile, state)
                mirrorPreferences(context, state)
                return state
            }
        }

        // One-time migration from the existing preference keys.
        val prefs = context.prefs()
        state.setProperty(
            KEY_ATTEMPTS,
            prefs.getInt(VaultSessionManager.PREF_FAILED_ATTEMPTS, 0).coerceAtLeast(0).toString()
        )
        state.setProperty(
            KEY_LOCKOUT_UNTIL,
            prefs.getLong(VaultSessionManager.PREF_LOCKOUT_UNTIL_MS, 0L).coerceAtLeast(0L).toString()
        )
        state.setProperty(KEY_LOCKOUT_GENERATION, "0")
        return state
    }

    private fun normalize(state: Properties) {
        val now = System.currentTimeMillis()
        var attempts = state.int(KEY_ATTEMPTS).coerceIn(0, VaultSessionManager.MAX_FAILED_ATTEMPTS)
        var until = state.long(KEY_LOCKOUT_UNTIL).coerceAtLeast(0L)
        if (until > 0L && now >= until) {
            attempts = 0
            until = 0L
        } else if (until - now > VaultSessionManager.LOCKOUT_DURATION_MS) {
            until = now + VaultSessionManager.LOCKOUT_DURATION_MS
        }
        state.setProperty(KEY_ATTEMPTS, attempts.toString())
        state.setProperty(KEY_LOCKOUT_UNTIL, until.toString())
        state.setProperty(KEY_LOCKOUT_GENERATION, state.long(KEY_LOCKOUT_GENERATION).coerceAtLeast(0L).toString())
    }

    private fun persistState(file: File, state: Properties) {
        val temporary = File(file.parentFile, "$STATE_FILE.tmp")
        FileOutputStream(temporary).use { output ->
            state.store(output, "Vianboard Security Vault lockout state")
            output.fd.sync()
        }
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
    }

    private fun mirrorPreferences(context: Context, state: Properties) {
        val attempts = state.int(KEY_ATTEMPTS)
        val until = state.long(KEY_LOCKOUT_UNTIL)
        context.prefs().edit {
            putInt(VaultSessionManager.PREF_FAILED_ATTEMPTS, attempts)
            if (until > 0L) putLong(VaultSessionManager.PREF_LOCKOUT_UNTIL_MS, until)
            else remove(VaultSessionManager.PREF_LOCKOUT_UNTIL_MS)
        }
    }

    private fun Properties.int(key: String): Int = getProperty(key)?.toIntOrNull() ?: 0
    private fun Properties.long(key: String): Long = getProperty(key)?.toLongOrNull() ?: 0L

    private const val TAG = "VaultLockoutStore"
}
