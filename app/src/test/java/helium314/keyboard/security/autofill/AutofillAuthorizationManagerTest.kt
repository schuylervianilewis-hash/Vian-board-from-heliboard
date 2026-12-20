// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AutofillAuthorizationManagerTest {
    @Test fun authorizationIsBoundToTheLockoutGeneration() {
        AutofillAuthorizationManager.clear()
        assertTrue(AutofillAuthorizationManager.grant(7L))
        assertTrue(AutofillAuthorizationManager.isAuthorized(7L))
        assertFalse(AutofillAuthorizationManager.isAuthorized(8L))
        assertFalse(AutofillAuthorizationManager.isAuthorized(7L))
        AutofillAuthorizationManager.clear()
    }

    @Test fun authorizationExpiresAfterThirtySeconds() {
        AutofillAuthorizationManager.clear()
        assertTrue(AutofillAuthorizationManager.grantAt(7L, 1_000L))
        assertTrue(AutofillAuthorizationManager.isAuthorizedAt(7L, 30_999L))
        assertFalse(AutofillAuthorizationManager.isAuthorizedAt(7L, 31_000L))
        AutofillAuthorizationManager.clear()
    }

    @Test fun clearImmediatelyRevokesAnExistingGrant() {
        AutofillAuthorizationManager.clear()
        assertTrue(AutofillAuthorizationManager.grantAt(7L, 1_000L))
        AutofillAuthorizationManager.clear()
        assertFalse(AutofillAuthorizationManager.isAuthorizedAt(7L, 1_001L))
    }

    @Test fun invalidLockoutStateCannotGrantAuthorization() {
        AutofillAuthorizationManager.clear()
        assertFalse(AutofillAuthorizationManager.grant(-1L))
        assertFalse(AutofillAuthorizationManager.isAuthorized(0L))
    }
}
