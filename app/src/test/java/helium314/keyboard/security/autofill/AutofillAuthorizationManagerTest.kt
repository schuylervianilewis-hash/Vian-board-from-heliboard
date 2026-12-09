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

    @Test fun invalidLockoutStateCannotGrantAuthorization() {
        AutofillAuthorizationManager.clear()
        assertFalse(AutofillAuthorizationManager.grant(-1L))
        assertFalse(AutofillAuthorizationManager.isAuthorized(0L))
    }
}
