// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillMatchPolicyTest {
    @Test fun appBindingRequiresExactPackageMatch() {
        assertTrue(AutofillMatchPolicy.matches("com.example.app", "com.example.app", null))
        assertFalse(AutofillMatchPolicy.matches("com.example", "com.example.app", null))
        assertFalse(AutofillMatchPolicy.matches("com.example.app.evil", "com.example.app", null))
        assertFalse(AutofillMatchPolicy.matches("Com.Example.App", "com.example.app", null))
        assertFalse(AutofillMatchPolicy.matches("Example App", "com.example.app", null))
    }

    @Test fun websiteBindingMatchesExactHostOrSubdomainBoundary() {
        assertTrue(AutofillMatchPolicy.matches("https://example.com/login", "org.browser", "example.com"))
        assertTrue(AutofillMatchPolicy.matches("https://example.com", "org.browser", "login.example.com"))
        assertFalse(AutofillMatchPolicy.matches("https://example.com", "org.browser", "fakeexample.com"))
        assertFalse(AutofillMatchPolicy.matches("https://example.com", "org.browser", "example.com.attacker.test"))
        assertFalse(AutofillMatchPolicy.matches("https://example.com", "org.browser", "attacker.test"))
    }

    @Test fun ambiguousBarePackageLikeBindingIsNotTreatedAsWebsite() {
        assertFalse(AutofillMatchPolicy.matches("com.example.app", "org.browser", "login.com.example.app"))
        assertFalse(AutofillMatchPolicy.matches("co.uk", "org.browser", "login.co.uk"))
        assertFalse(AutofillMatchPolicy.matches("github.io", "org.browser", "tenant.github.io"))
        assertFalse(AutofillMatchPolicy.matches("github.io", "org.browser", "tenant.github.io"))
    }

    @Test fun websiteBindingDoesNotFallBackToBrowserPackage() {
        assertFalse(AutofillMatchPolicy.matches("com.example.app", "com.example.app", "different.example"))
    }
}
