// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.content.Context
import android.os.SystemClock
import helium314.keyboard.security.VaultSessionManager
import helium314.keyboard.security.vault.crypto.VaultCryptoManager

internal object AutofillAuthorization {
    const val DURATION_MS = 30_000L
    @Volatile private var expiresAtElapsedMs: Long = 0L

    @Synchronized
    fun grant(context: Context): Boolean {
        if (VaultSessionManager.getLockoutRemainingMs(context) > 0L ||
            !VaultCryptoManager.isKeyInitialized()
        ) {
            invalidate()
            return false
        }
        grantAt(SystemClock.elapsedRealtime())
        return true
    }

    @Synchronized
    fun isValid(context: Context): Boolean {
        if (!isValidAt(SystemClock.elapsedRealtime())) return false
        if (VaultSessionManager.getLockoutRemainingMs(context) > 0L ||
            !VaultCryptoManager.isKeyInitialized()
        ) {
            invalidate()
            return false
        }
        return true
    }

    @Synchronized fun invalidate() { expiresAtElapsedMs = 0L }

    @Synchronized
    internal fun grantAt(nowElapsedMs: Long) {
        expiresAtElapsedMs = nowElapsedMs + DURATION_MS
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
