// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.database.VaultDao
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.security.VaultSessionManager
import helium314.keyboard.security.autofill.AutofillAuthorizationManager
import java.io.File
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class VaultLockoutTest {
    private lateinit var context: Context
    private val validPattern = listOf(0, 1, 2, 5, 8)
    private val wrongPattern = listOf(0, 3, 6, 7, 8)

    @BeforeTest
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.prefs().edit(commit = true) { clear() }
        VaultSessionManager.resetLockout(context)
        VaultSessionManager.lockAll()
        assertTrue(VaultSessionManager.savePattern(context, validPattern))
    }

    @Test
    fun fiveFailedAttempts_triggersThirtySecondLockout_andBlocksEvenValidPattern() {
        repeat(4) { attempt ->
            assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern))
            assertFalse(VaultSessionManager.isLockedOut(context), "Attempt ${attempt + 1} should not lock out")
            assertEquals(attempt + 1, VaultSessionManager.getFailedAttemptCount(context))
        }
        assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern))
        assertTrue(VaultSessionManager.isLockedOut(context))
        val remainingMs = VaultSessionManager.getLockoutRemainingMs(context)
        assertTrue(remainingMs in 1L..VaultSessionManager.LOCKOUT_DURATION_MS)
        assertEquals(VaultSessionManager.MAX_FAILED_ATTEMPTS, VaultSessionManager.getFailedAttemptCount(context))
        assertFalse(VaultSessionManager.verifyPattern(context, validPattern))
        assertTrue(VaultSessionManager.isLockedOut(context))
    }

    @Test
    fun validUnlockBeforeLockout_resetsFailedAttemptCounter() {
        repeat(3) { assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern)) }
        assertEquals(3, VaultSessionManager.getFailedAttemptCount(context))
        assertTrue(VaultSessionManager.verifyPattern(context, validPattern))
        assertEquals(0, VaultSessionManager.getFailedAttemptCount(context))
        assertFalse(VaultSessionManager.isLockedOut(context))
    }

    @Test
    fun separateSecurityPattern_sharesBruteForceCounterAndLockout() {
        val secPattern = listOf(2, 4, 6, 7, 8)
        VaultSessionManager.setSeparatePatternsEnabled(context, true)
        assertTrue(VaultSessionManager.saveSecurityPattern(context, secPattern))
        repeat(5) { assertFalse(VaultSessionManager.verifySecurityPattern(context, wrongPattern)) }
        assertTrue(VaultSessionManager.isLockedOut(context))
        assertFalse(VaultSessionManager.verifySecurityPattern(context, secPattern))
        VaultSessionManager.startSettingsSession(context)
        assertFalse(VaultSessionManager.isLockedOut(context))
        assertEquals(0, VaultSessionManager.getFailedAttemptCount(context))
        assertTrue(VaultSessionManager.verifySecurityPattern(context, secPattern))
    }

    @Test
    fun expiredLockoutTimestamp_resetsCleanly() {
        repeat(5) { assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern)) }
        assertTrue(VaultSessionManager.isLockedOut(context))
        // Simulate a fresh process migrating an expired legacy preference state.
        File(context.noBackupFilesDir, "security_vault_lockout.properties").delete()
        context.prefs().edit(commit = true) {
            putLong("pref_vault_lockout_until_ms", System.currentTimeMillis() - 1000L)
            putInt("pref_vault_failed_attempts", 5)
        }
        assertFalse(VaultSessionManager.isLockedOut(context))
        assertEquals(0L, VaultSessionManager.getLockoutRemainingMs(context))
        assertEquals(0, VaultSessionManager.getFailedAttemptCount(context))
        assertTrue(VaultSessionManager.verifyPattern(context, validPattern))
    }

    @Test
    fun lockoutGenerationChangesWhenLockoutStartsAndIsReset() {
        val initialGeneration = VaultSessionManager.getLockoutGeneration(context)
        repeat(5) { assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern)) }
        val lockedGeneration = VaultSessionManager.getLockoutGeneration(context)
        assertEquals(initialGeneration + 1L, lockedGeneration)
        VaultSessionManager.startSettingsSession(context)
        assertEquals(lockedGeneration + 1L, VaultSessionManager.getLockoutGeneration(context))
    }

    @Test
    fun authenticationCredentialChangesRevokeOutstandingAutofillGrants() {
        assertAutofillGrantRevokedAfter {
            assertTrue(VaultSessionManager.savePattern(context, listOf(0, 2, 4, 6, 8)))
        }
        assertAutofillGrantRevokedAfter {
            assertTrue(VaultSessionManager.saveSecurityPattern(context, listOf(1, 3, 5, 7, 8)))
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setSeparatePatternsEnabled(context, true)
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.clearPattern(context)
        }
    }

    @Test
    fun authenticationMethodAndGatekeeperChangesRevokeOutstandingAutofillGrants() {
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setBiometricEnabled(context, true)
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setPhonePinEnabled(context, true)
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setPrimaryUnlockMethod(
                context,
                VaultSessionManager.UnlockMethod.BIOMETRIC
            )
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setBackupUnlockMethod(
                context,
                VaultSessionManager.UnlockMethod.DEVICE_PIN
            )
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setGatekeeperEnabled(context, false)
        }
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setSecurityVaultGatekeeperEnabled(context, false)
        }
    }

    @Test
    fun authenticationSettingChangeIsBlockedWhenGrantRevocationCannotPersist() {
        val lockFile = File(context.noBackupFilesDir, "security_vault_lockout.lock")
        lockFile.deleteRecursively()
        assertTrue(lockFile.mkdir())
        try {
            VaultSessionManager.setBiometricEnabled(context, true)
            assertFalse(VaultSessionManager.isBiometricEnabled(context))
            assertEquals(-1L, VaultSessionManager.getLockoutGeneration(context))
        } finally {
            lockFile.deleteRecursively()
        }
        assertTrue(VaultSessionManager.getLockoutGeneration(context) >= 0L)
    }

    @Test
    fun changingAuthenticationConfigurationDoesNotResetFailedAttemptCounter() {
        repeat(2) { assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern)) }
        assertEquals(2, VaultSessionManager.getFailedAttemptCount(context))
        assertAutofillGrantRevokedAfter {
            VaultSessionManager.setSecurityVaultGatekeeperEnabled(context, false)
        }
        assertEquals(2, VaultSessionManager.getFailedAttemptCount(context))
    }

    private fun assertAutofillGrantRevokedAfter(change: () -> Unit) {
        val generation = VaultSessionManager.getLockoutGeneration(context)
        assertTrue(AutofillAuthorizationManager.grant(generation))
        assertTrue(AutofillAuthorizationManager.isAuthorized(generation))
        change()
        val updatedGeneration = VaultSessionManager.getLockoutGeneration(context)
        assertTrue(updatedGeneration > generation)
        assertFalse(AutofillAuthorizationManager.isAuthorized(updatedGeneration))
    }

    @Test
    fun persistedLockoutFileOverridesStaleSharedPreferences() {
        repeat(4) { assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern)) }
        context.prefs().edit(commit = true) {
            putInt("pref_vault_failed_attempts", 0)
            remove("pref_vault_lockout_until_ms")
        }
        assertEquals(4, VaultSessionManager.getFailedAttemptCount(context))
        assertFalse(VaultSessionManager.verifyPattern(context, wrongPattern))
        assertTrue(VaultSessionManager.isLockedOut(context))
        assertEquals(5, context.prefs().getInt("pref_vault_failed_attempts", -1))
    }

    @Test
    fun vaultDaoAddOrUpdate_failsClosedWithoutPlaintextWhenKeyStoreUnavailable() {
        val dao = VaultDao.getInstance(context)
        dao.clear()
        val result = dao.addOrUpdate(shortcut = "pin", phrase = "9942", notes = "secret")
        assertEquals(-1L, result)
        assertTrue(dao.getAll().isEmpty())
    }

    @Test
    fun defaultSessionTimeouts_areThreeMinutesSecurityAndFourMinutesPrivacy() {
        assertEquals(3 * 60 * 1000L, VaultSessionManager.DEFAULT_SECURITY_SESSION_DURATION_MS)
        assertEquals(4 * 60 * 1000L, VaultSessionManager.DEFAULT_PRIVACY_SESSION_DURATION_MS)
        assertEquals(3 * 60 * 1000L, VaultSessionManager.getSecurityTimeoutMs(context))
        assertEquals(4 * 60 * 1000L, VaultSessionManager.getPrivacyTimeoutMs(context))
        VaultSessionManager.startSecuritySession(context)
        VaultSessionManager.startPrivacySession(context)
        assertTrue(VaultSessionManager.isSecuritySessionValid())
        assertTrue(VaultSessionManager.isPrivacySessionValid())
        assertTrue(VaultSessionManager.getSecuritySessionRemainingMs() in (2 * 60 * 1000L)..(3 * 60 * 1000L))
        assertTrue(VaultSessionManager.getPrivacySessionRemainingMs() in (3 * 60 * 1000L)..(4 * 60 * 1000L))
    }

    @Test
    fun configuredTimeoutsAndLockVaults_respectPrefsAndIsolateSettingsSession() {
        VaultSessionManager.setSecurityTimeoutMs(context, 10 * 60 * 1000L)
        VaultSessionManager.setPrivacyTimeoutMs(context, 2 * 60 * 1000L)
        VaultSessionManager.startSecuritySession(context)
        VaultSessionManager.startPrivacySession(context)
        VaultSessionManager.startSettingsSession(context)
        assertTrue(VaultSessionManager.getSecuritySessionRemainingMs() > 5 * 60 * 1000L)
        assertTrue(VaultSessionManager.getPrivacySessionRemainingMs() <= 2 * 60 * 1000L)
        VaultSessionManager.lockVaults()
        assertFalse(VaultSessionManager.isSecuritySessionValid())
        assertFalse(VaultSessionManager.isPrivacySessionValid())
        assertEquals(0L, VaultSessionManager.getSecuritySessionRemainingMs())
        assertEquals(0L, VaultSessionManager.getPrivacySessionRemainingMs())
        assertTrue(VaultSessionManager.isSettingsSessionValid())
    }
}
