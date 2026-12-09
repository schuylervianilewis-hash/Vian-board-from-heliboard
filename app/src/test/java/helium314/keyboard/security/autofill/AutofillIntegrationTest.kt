// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.App
import helium314.keyboard.security.VaultSessionManager
import java.io.File
import java.io.RandomAccessFile
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutofillIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @AfterTest
    fun tearDown() {
        AutofillAuthorization.invalidate()
        VaultSessionManager.resetLockout(context)
    }

    @Test
    fun packageAssociationRequiresExactPackageMatch() {
        assertTrue(AutofillMatchUtils.matches("com.example.app", "com.example.app", null))
        assertFalse(AutofillMatchUtils.matches("com.example.app", "com.example.application", null))
        assertFalse(AutofillMatchUtils.matches("fakecom.example.app", "com.example.app", null))
        assertFalse(AutofillMatchUtils.matches("com.Example.app", "com.example.app", null))
    }

    @Test
    fun websiteAssociationMatchesExactHostAndSubdomainsOnly() {
        assertTrue(AutofillMatchUtils.matches("https://example.com/login", "com.browser", "example.com"))
        assertTrue(AutofillMatchUtils.matches("example.com", "com.browser", "accounts.example.com"))
        assertTrue(AutofillMatchUtils.matches("www.example.com", "com.browser", "example.com"))
        assertFalse(AutofillMatchUtils.matches("example.com", "com.browser", "fakeexample.com"))
        assertFalse(AutofillMatchUtils.matches("example.com", "com.browser", "example.co"))
    }

    @Test
    fun usernameAndPasswordFieldsMustBelongToTheSameWebsiteHost() {
        assertTrue(AutofillMatchUtils.domainsCompatible("www.example.com", "example.com"))
        assertTrue(AutofillMatchUtils.domainsCompatible(null, "login.example.com"))
        assertFalse(AutofillMatchUtils.domainsCompatible("example.com", "login.example.net"))
        assertFalse(AutofillMatchUtils.domainsCompatible("://malformed", null))
    }

    @Test
    fun authorizationExpiresAtThirtySecondsAndCanBeInvalidated() {
        AutofillAuthorization.invalidate()
        AutofillAuthorization.grantAt(1_000L)
        assertTrue(AutofillAuthorization.isValidAt(30_999L))
        assertFalse(AutofillAuthorization.isValidAt(31_000L))
        AutofillAuthorization.grantAt(50_000L)
        AutofillAuthorization.invalidate()
        assertFalse(AutofillAuthorization.isValidAt(50_001L))
    }

    @Test
    fun lockoutStateIsReadFromSharedNoBackupFile() {
        val stateFile = File(context.noBackupFilesDir, "security_vault_lockout_state.bin")
        stateFile.parentFile?.mkdirs()
        RandomAccessFile(stateFile, "rw").use { file ->
            file.setLength(0L)
            file.writeInt(VaultSessionManager.MAX_FAILED_ATTEMPTS)
            file.writeLong(System.currentTimeMillis() + 15_000L)
            file.fd.sync()
        }
        assertTrue(VaultSessionManager.getLockoutRemainingMs(context) > 0L)
        VaultSessionManager.resetLockout(context)
        assertEquals(0L, VaultSessionManager.getLockoutRemainingMs(context))
    }

    @Test
    fun appKeepsAutofillWorkerOutOfKeyboardStartupStack() {
        assertTrue(App.isAutofillWorkerProcessName("shura.keyboard:autofill", "shura.keyboard"))
        assertTrue(App.isAutofillWorkerProcessName("any.pkg:autofill", "other.pkg"))
        assertFalse(App.isAutofillWorkerProcessName("shura.keyboard:tts", "shura.keyboard"))
        assertFalse(App.shouldInitializeKeyboardStack("shura.keyboard:autofill", "shura.keyboard"))
        assertTrue(App.shouldInitializeKeyboardStack("shura.keyboard", "shura.keyboard"))
        assertTrue(App.shouldInitializeKeyboardStack(null, "shura.keyboard"))
    }

    @Test
    fun manifestRegistersProtectedAutofillProviderInDedicatedProcess() {
        val component = ComponentName(context.packageName, VianboardAutofillService::class.java.name)
        val info = context.packageManager.getServiceInfo(component, PackageManager.GET_META_DATA)
        assertTrue(info.exported)
        assertEquals("android.permission.BIND_AUTOFILL_SERVICE", info.permission)
        assertEquals(context.packageName + ":autofill", info.processName)
        assertTrue(info.metaData?.containsKey("android.autofill") == true)
    }
}
