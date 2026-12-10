// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.app.Activity
import android.os.Build
import androidx.annotation.RequiresApi
import android.app.KeyguardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.view.View
import android.view.autofill.AutofillId
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import helium314.keyboard.latin.R
import helium314.keyboard.security.VaultSessionManager
import helium314.keyboard.latin.utils.LogCatcher
import java.util.concurrent.Executors

/** Authentication hand-off for one selected dataset. It never starts a normal vault session. */
@RequiresApi(Build.VERSION_CODES.O)
class AutofillAuthActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var patternView: AutofillPatternView
    private lateinit var backupButton: Button
    private var resultDelivered = false
    private var checkingPattern = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(createContent())
        if (AutofillAuthorizationManager.isAuthorized(VaultSessionManager.getLockoutGeneration(this))) deliverDataset()
        else startPrimaryAuthentication()
    }

    private fun createContent(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.autofill_auth_title)
            textSize = 21f
            setTextColor(0xFF202124.toInt())
            gravity = android.view.Gravity.CENTER
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = getString(R.string.autofill_auth_subtitle)
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(12), 0, dp(20))
        }, matchWrap())

        statusView = TextView(this).apply {
            text = getString(R.string.pattern_draw_to_unlock)
            gravity = android.view.Gravity.CENTER
            textSize = 14f
        }
        root.addView(statusView, matchWrap())

        patternView = AutofillPatternView(this).apply {
            visibility = View.GONE
            onPatternCompleted = { pattern -> verifyPatternAsync(pattern) }
        }
        root.addView(patternView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(270)
        ).apply { topMargin = dp(12) })

        backupButton = Button(this).apply {
            text = getString(R.string.vault_auth_use_backup_method)
            visibility = View.GONE
            setOnClickListener { startBackupAuthentication() }
        }
        root.addView(backupButton, matchWrap())

        root.addView(Button(this).apply {
            text = getString(R.string.autofill_auth_cancel)
            setOnClickListener {
                AutofillAuthorizationManager.clear()
                setResult(RESULT_CANCELED)
                finish()
            }
        }, matchWrap())
        return ScrollView(this).apply { isFillViewport = true; addView(root) }
    }

    private fun startPrimaryAuthentication() {
        when (VaultSessionManager.getPrimaryUnlockMethod(this)) {
            VaultSessionManager.UnlockMethod.PATTERN -> showPatternPrompt()
            VaultSessionManager.UnlockMethod.DEVICE_PIN -> startDeviceCredential()
            VaultSessionManager.UnlockMethod.BIOMETRIC -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) startBiometricPrompt()
                else showBackupPrompt()
            }
        }
    }

    private fun startBackupAuthentication() {
        when (VaultSessionManager.getBackupUnlockMethod(this)) {
            VaultSessionManager.UnlockMethod.DEVICE_PIN -> startDeviceCredential()
            else -> showPatternPrompt(isBackup = true)
        }
    }

    private fun isBackupAvailable(): Boolean {
        val primary = VaultSessionManager.getPrimaryUnlockMethod(this)
        val backup = VaultSessionManager.getBackupUnlockMethod(this)
        return backup != primary && when (backup) {
            VaultSessionManager.UnlockMethod.DEVICE_PIN ->
                VaultSessionManager.isDevicePinSupported(this) && VaultSessionManager.isPhonePinEnabled(this)
            else -> hasSecurityPattern()
        }
    }

    private fun showBackupPrompt() {
        val available = isBackupAvailable()
        backupButton.visibility = if (available) View.VISIBLE else View.GONE
        statusView.text = if (available) getString(R.string.autofill_auth_use_backup)
            else getString(R.string.autofill_auth_no_backup)
        patternView.visibility = View.GONE
    }

    private fun showPatternPrompt(isBackup: Boolean = false) {
        if (!hasSecurityPattern()) {
            showBackupPrompt()
            if (backupButton.visibility != View.VISIBLE) {
                statusView.text = getString(R.string.autofill_auth_not_configured)
            }
            return
        }
        backupButton.visibility = if (!isBackup && isBackupAvailable()) View.VISIBLE else View.GONE
        statusView.text = getString(R.string.pattern_draw_to_unlock)
        patternView.visibility = View.VISIBLE
        patternView.clear()
    }

    private fun startBiometricPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            showBackupPrompt()
            return
        }
        try {
            val builder = BiometricPrompt.Builder(this)
                .setTitle(getString(R.string.vault_auth_biometric_prompt_title))
                .setSubtitle(getString(R.string.vault_auth_biometric_prompt_subtitle))
                .setNegativeButton(
                    getString(R.string.vault_auth_use_backup_method),
                    mainExecutor
                ) { _: DialogInterface, _: Int -> showBackupPrompt() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                )
            }
            builder.build().authenticate(
                android.os.CancellationSignal(),
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        super.onAuthenticationSucceeded(result)
                        if (!isFinishing) onAuthenticationConfirmed()
                    }

                    override fun onAuthenticationFailed() {
                        super.onAuthenticationFailed()
                        runOnUiThread { if (!isFinishing) statusView.text = getString(R.string.vault_auth_biometric_failed) }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        super.onAuthenticationError(errorCode, errString)
                        runOnUiThread { if (!isFinishing) showBackupPrompt() }
                    }
                }
            )
        } catch (t: Throwable) {
            LogCatcher.w(TAG, "Biometric prompt unavailable (" + t.javaClass.simpleName + ")")
            showBackupPrompt()
        }
    }

    private fun startDeviceCredential() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                BiometricPrompt.Builder(this)
                    .setTitle(getString(R.string.vault_auth_biometric_prompt_title))
                    .setSubtitle(getString(R.string.vault_auth_biometric_prompt_subtitle))
                    .setAllowedAuthenticators(
                        android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                    .build()
                    .authenticate(
                        android.os.CancellationSignal(),
                        mainExecutor,
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                                super.onAuthenticationSucceeded(result)
                                if (!isFinishing) onAuthenticationConfirmed()
                            }
                            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                                super.onAuthenticationError(errorCode, errString)
                                runOnUiThread { if (!isFinishing) showBackupPrompt() }
                            }
                        }
                    )
            } catch (t: Throwable) {
                LogCatcher.w(TAG, "Device credential prompt unavailable (" + t.javaClass.simpleName + ")")
                showBackupPrompt()
            }
            return
        }
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isDeviceSecure != true) {
            showBackupPrompt()
            return
        }
        val confirmIntent = keyguard.createConfirmDeviceCredentialIntent(
            getString(R.string.vault_auth_biometric_prompt_title),
            getString(R.string.vault_auth_biometric_prompt_subtitle)
        )
        if (confirmIntent == null) {
            showBackupPrompt()
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(confirmIntent, REQUEST_DEVICE_CREDENTIAL)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_DEVICE_CREDENTIAL) {
            if (resultCode == RESULT_OK) onAuthenticationConfirmed() else showBackupPrompt()
        }
    }

    private fun verifyPatternAsync(pattern: List<Int>) {
        if (checkingPattern) return
        checkingPattern = true
        statusView.text = getString(R.string.autofill_auth_checking)
        patternView.isEnabled = false
        executor.execute {
            val verified = runCatching {
                !VaultSessionManager.isLockedOut(this) &&
                    VaultSessionManager.verifySecurityPattern(this, pattern)
            }.getOrDefault(false)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                checkingPattern = false
                patternView.isEnabled = true
                if (verified) {
                    onAuthenticationConfirmed()
                } else if (VaultSessionManager.isLockedOut(this)) {
                    AutofillAuthorizationManager.clear()
                    val seconds = ((VaultSessionManager.getLockoutRemainingMs(this) + 999L) / 1000L).toInt().coerceAtLeast(1)
                    val lockedMessage = getString(R.string.pattern_locked_out, seconds)
                    patternView.visibility = View.GONE
                    showBackupPrompt()
                    statusView.text = lockedMessage
                } else {
                    statusView.text = getString(R.string.pattern_incorrect)
                    patternView.clear()
                }
            }
        }
    }

    private fun onAuthenticationConfirmed() {
        val generation = VaultSessionManager.getLockoutGeneration(this)
        if (!AutofillAuthorizationManager.grant(generation)) {
            statusView.text = getString(R.string.autofill_auth_failed)
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        deliverDataset()
    }

    private fun deliverDataset() {
        statusView.text = getString(R.string.autofill_auth_loading)
        executor.execute {
            val resultDataset = runCatching {
                val entryUuid = intent.getStringExtra(EXTRA_ENTRY_UUID) ?: return@runCatching null
                val targetPackage = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: return@runCatching null
                val targetDomain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
                if (!AutofillAuthorizationManager.isAuthorized(VaultSessionManager.getLockoutGeneration(this))) return@runCatching null
                val record = AutofillVaultReader.findEntry(
                    applicationContext, entryUuid, targetPackage, targetDomain
                ) ?: return@runCatching null
                try {
                    AutofillDatasetFactory.authenticatedDataset(
                        applicationContext,
                        record,
                        getAutofillId(EXTRA_USERNAME_ID),
                        getAutofillId(EXTRA_PASSWORD_ID)
                    )
                } finally {
                    record.passwordEncrypted?.fill(0)
                }
            }.getOrNull()

            runOnUiThread {
                if (isFinishing) { AutofillAuthorizationManager.clear(); return@runOnUiThread }
                if (resultDataset == null || !AutofillAuthorizationManager.isAuthorized(VaultSessionManager.getLockoutGeneration(this))) {
                    AutofillAuthorizationManager.clear()
                    statusView.text = getString(R.string.autofill_auth_failed)
                    setResult(RESULT_CANCELED)
                    finish()
                    return@runOnUiThread
                }
                val result = Intent().putExtra(
                    EXTRA_AUTHENTICATION_RESULT,
                    resultDataset
                )
                resultDelivered = true
                setResult(RESULT_OK, result)
                finish()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getAutofillId(key: String): android.view.autofill.AutofillId? =
        intent.getParcelableExtra(key)

    override fun onBackPressed() {
        AutofillAuthorizationManager.clear()
        setResult(RESULT_CANCELED)
        super.onBackPressed()
    }

    override fun onDestroy() {
        if (!resultDelivered && isFinishing) AutofillAuthorizationManager.clear()
        super.onDestroy()
    }

    private fun hasSecurityPattern(): Boolean =
        VaultSessionManager.isSecurityPatternSet(this) || VaultSessionManager.isPatternSet(this)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )
    companion object {
        private const val TAG = "VianAutofillAuth"
        private const val REQUEST_DEVICE_CREDENTIAL = 7421
        // Android platform AutofillManager.EXTRA_AUTHENTICATION_RESULT (API 26+).
        private const val EXTRA_AUTHENTICATION_RESULT = "android.view.autofill.extra.AUTHENTICATION_RESULT"
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "VianAutofillAuth").apply { isDaemon = true }
        }

        const val EXTRA_ENTRY_UUID = "autofill_entry_uuid"
        const val EXTRA_PACKAGE_NAME = "autofill_target_package"
        const val EXTRA_WEB_DOMAIN = "autofill_target_domain"
        const val EXTRA_USERNAME_ID = "autofill_username_id"
        const val EXTRA_PASSWORD_ID = "autofill_password_id"
    }
}
