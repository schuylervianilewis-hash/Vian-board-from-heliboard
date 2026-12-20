// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill
import android.os.SystemClock
/** Process-local grant bound to the cross-process vault lockout generation. */
internal object AutofillAuthorizationManager {
    private const val WINDOW_MS=30_000L
    @Volatile private var expiresAt=0L
    @Volatile private var generationAtGrant=-1L
    @Synchronized
    fun grant(lockoutGeneration:Long):Boolean =
        grantAt(lockoutGeneration, SystemClock.elapsedRealtime())

    @Synchronized
    internal fun grantAt(lockoutGeneration:Long, nowElapsedMs:Long):Boolean {
        if(lockoutGeneration<0L){clear();return false}
        generationAtGrant=lockoutGeneration
        expiresAt=nowElapsedMs+WINDOW_MS
        return true
    }

    @Synchronized
    fun isAuthorized(currentLockoutGeneration:Long):Boolean =
        isAuthorizedAt(currentLockoutGeneration, SystemClock.elapsedRealtime())

    @Synchronized
    internal fun isAuthorizedAt(currentLockoutGeneration:Long, nowElapsedMs:Long):Boolean {
        val expiry=expiresAt
        if(expiry==0L||currentLockoutGeneration<0L||currentLockoutGeneration!=generationAtGrant) {
            clear()
            return false
        }
        if(nowElapsedMs<expiry) return true
        clear()
        return false
    }
    @Synchronized
    fun clear(){expiresAt=0L;generationAtGrant=-1L}
}
