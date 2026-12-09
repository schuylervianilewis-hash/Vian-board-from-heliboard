// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.content.Context
import android.os.SystemClock
import helium314.keyboard.security.VaultSessionManager
import helium314.keyboard.security.vault.crypto.VaultCryptoManager

internal object AutofillAuthorization {
    const val DURATION_MS = 30_000L
    @Volatile private var expiresAtElapsedMs: Long = 0L
    @Volatile private var lockoutUntilAtGrantMs: Long = 0L

    @Synchronized
    fun grant(context: Context): Boolean {
        val lockoutSnapshot = VaultSessionManager.getLockoutUntilMs(context)
        if (lockoutSnapshot == Long.MAX_VALUE || !VaultCryptoManager.isKeyInitialized()) {
            invalidate()
            return false
        }
        grantAt(SystemClock.elapsedRealtime(), lockoutSnapshot)
        return true
    }

    @Synchronized
    fun isValid(context: Context): Boolean {
        if (!isValidAt(SystemClock.elapsedRealtime())) return false
        val currentLockoutUntil = VaultSessionManager.getLockoutUntilMs(context)
        if (currentLockoutUntil == Long.MAX_VALUE ||
            currentLockoutUntil > lockoutUntilAtGrantMs ||
            !VaultCryptoManager.isKeyInitialized()
        ) {
            invalidate()
            return false
        }
        return true
    }

    @Synchronized
    fun invalidate() {
        expiresAtElapsedMs = 0L
        lockoutUntilAtGrantMs = 0L
    }

    @Synchronized
    internal fun grantAt(nowElapsedMs: Long, lockoutUntilMs: Long = 0L) {
        expiresAtElapsedMs = nowElapsedMs + DURATION_MS
        lockoutUntilAtGrantMs = lockoutUntilMs
    }

    @Synchronized
    internal fun isValidAt(nowElapsedMs: Long): Boolean {
        if (expiresAtElapsedMs <= nowElapsedMs) {
            expiresAtElapsedMs = 0L
            return false
        }
        return true
    }
}
