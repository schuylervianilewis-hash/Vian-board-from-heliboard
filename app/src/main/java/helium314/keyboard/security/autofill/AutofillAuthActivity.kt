// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt as FrameworkBiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.latin.R
import helium314.keyboard.security.PatternGridView
import helium314.keyboard.security.VaultSessionManager
import helium314.keyboard.security.VaultSessionManager.UnlockMethod
import helium314.keyboard.security.vault.data.SecurityVaultDao
import helium314.keyboard.security.vault.data.VaultEntryEntity

class AutofillAuthActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var statusView: TextView
    private var patternGrid: PatternGridView? = null
    private var cancellationSignal: CancellationSignal? = null
    private var resultDelivered = false
    private val primaryMethod by lazy { VaultSessionManager.getPrimaryUnlockMethod(this) }
    private val backupMethod by lazy { VaultSessionManager.getBackupUnlockMethod(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        buildContent()
        val lockoutMs = VaultSessionManager.getLockoutRemainingMs(this)
        if (lockoutMs > 0L && primaryMethod == UnlockMethod.PATTERN) {
            showLockout(lockoutMs)
            return
        }
        when (primaryMethod) {
            UnlockMethod.PATTERN -> showPatternEntry()
            UnlockMethod.BIOMETRIC -> startBiometricPrompt()
            UnlockMethod.DEVICE_PIN -> startDeviceCredential()
        }
    }

    private fun buildContent() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
        }
        val title = TextView(this).apply {
            text = getString(R.string.vault_autofill_auth_title)
            textSize = 22f
            gravity = android.view.Gravity.CENTER
        }
        statusView = TextView(this).apply {
            text = getString(R.string.vault_autofill_auth_message)
            textSize = 15f
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(statusView, LinearLayout.LayoutParams(-1, -2))
        if (backupMethod != primaryMethod) {
            root.addView(Button(this).apply {
                text = getString(R.string.vault_autofill_use_backup)
                setOnClickListener { startBackupMethod() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(Button(this).apply {
            text = getString(R.string.vault_autofill_cancel)
            setOnClickListener { cancelAndFinish() }
        }, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun showPatternEntry() {
        patternGrid?.let { root.removeView(it) }
        if (!VaultSessionManager.isSecurityPatternSet(this)) {
            statusView.text = getString(R.string.vault_autofill_pattern_not_configured)
            return
        }
        val remaining = VaultSessionManager.getLockoutRemainingMs(this)
        if (remaining > 0L) {
            showLockout(remaining)
            return
        }
        statusView.text = getString(R.string.vault_autofill_pattern_prompt)
        val grid = PatternGridView(this).apply {
            isStealthMode = false
            contentDescription = getString(R.string.vault_autofill_pattern_prompt)
            onPatternCompleted = { pattern ->
                if (VaultSessionManager.verifySecurityPattern(this@AutofillAuthActivity, pattern)) {
                    if (AutofillAuthorization.grant(this@AutofillAuthActivity)) finishAuthentication()
                    else cancelAndFinish()
                } else {
                    AutofillAuthorization.invalidate()
                    val lockoutMs = VaultSessionManager.getLockoutRemainingMs(this@AutofillAuthActivity)
                    if (lockoutMs > 0L) showLockout(lockoutMs)
                    else {
                        statusView.text = getString(R.string.vault_autofill_pattern_incorrect)
                        grid.setErrorState()
                        grid.postDelayed({ grid.clearPattern() }, 650L)
                    }
                }
            }
        }
        patternGrid = grid
        root.addView(grid, 0, LinearLayout.LayoutParams(dp(280), dp(280)))
    }

    private fun showLockout(remainingMs: Long) {
        patternGrid?.isEnabled = false
        val seconds = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        statusView.text = getString(R.string.vault_autofill_locked_out, seconds)
        AutofillAuthorization.invalidate()
    }

    private fun startBackupMethod() {
        when (backupMethod) {
            UnlockMethod.PATTERN -> showPatternEntry()
            UnlockMethod.DEVICE_PIN -> startDeviceCredential()
            UnlockMethod.BIOMETRIC -> startBiometricPrompt()
        }
    }

    private fun startBiometricPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            statusView.text = getString(R.string.vault_autofill_biometric_unavailable)
            return
        }
        try {
            val builder = FrameworkBiometricPrompt.Builder(this)
                .setTitle(getString(R.string.vault_auth_biometric_prompt_title))
                .setSubtitle(getString(R.string.vault_auth_biometric_prompt_subtitle))
                .setNegativeButton(getString(R.string.vault_autofill_use_backup), mainExecutor) { _, _ -> }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                )
            }
            cancellationSignal = CancellationSignal()
            builder.build().authenticate(
                cancellationSignal!!,
                mainExecutor,
                object : FrameworkBiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: FrameworkBiometricPrompt.AuthenticationResult?) {
                        super.onAuthenticationSucceeded(result)
                        if (AutofillAuthorization.grant(this@AutofillAuthActivity)) finishAuthentication()
                        else cancelAndFinish()
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        super.onAuthenticationError(errorCode, errString)
                        if (errorCode == FrameworkBiometricPrompt.BIOMETRIC_ERROR_NEGATIVE_BUTTON) startBackupMethod()
                        else statusView.text = getString(R.string.vault_autofill_auth_retry)
                    }
                    override fun onAuthenticationFailed() {
                        super.onAuthenticationFailed()
                        statusView.text = getString(R.string.vault_auth_biometric_failed)
                    }
                }
            )
        } catch (t: Throwable) {
            statusView.text = getString(R.string.vault_autofill_biometric_unavailable)
            helium314.keyboard.latin.utils.LogCatcher.log(
                'W', TAG, "Biometric prompt unavailable (" + t.javaClass.simpleName + ")"
            )
        }
    }

    private fun startDeviceCredential() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val builder = FrameworkBiometricPrompt.Builder(this)
                    .setTitle(getString(R.string.vault_auth_biometric_prompt_title))
                    .setSubtitle(getString(R.string.vault_auth_biometric_prompt_subtitle))
                    .setAllowedAuthenticators(
                        android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                cancellationSignal = CancellationSignal()
                builder.build().authenticate(
                    cancellationSignal!!,
                    mainExecutor,
                    object : FrameworkBiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: FrameworkBiometricPrompt.AuthenticationResult?) {
                            super.onAuthenticationSucceeded(result)
                            if (AutofillAuthorization.grant(this@AutofillAuthActivity)) finishAuthentication()
                            else cancelAndFinish()
                        }
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            super.onAuthenticationError(errorCode, errString)
                            statusView.text = getString(R.string.vault_autofill_auth_retry)
                        }
                    }
                )
            } catch (_: Throwable) {
                statusView.text = getString(R.string.vault_autofill_device_lock_unavailable)
            }
            return
        }
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isDeviceSecure != true) {
            statusView.text = getString(R.string.vault_autofill_device_lock_unavailable)
            return
        }
        val credentialIntent = keyguard.createConfirmDeviceCredentialIntent(
            getString(R.string.vault_auth_biometric_prompt_title),
            getString(R.string.vault_auth_biometric_prompt_subtitle)
        )
        if (credentialIntent == null) {
            statusView.text = getString(R.string.vault_autofill_device_lock_unavailable)
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(credentialIntent, REQUEST_CODE_DEVICE_CREDENTIAL)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_DEVICE_CREDENTIAL) {
            if (resultCode == RESULT_OK) {
                if (AutofillAuthorization.grant(this)) finishAuthentication()
                else cancelAndFinish()
            } else statusView.text = getString(R.string.vault_autofill_auth_retry)
        }
    }

    private fun finishAuthentication() {
        if (!AutofillAuthorization.isValid(this)) {
            cancelAndFinish()
            return
        }
        val entryIds = intent.getStringArrayListExtra(EXTRA_ENTRY_UUIDS).orEmpty()
        val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        val webDomain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
        val usernameId = intent.getParcelableExtra<AutofillId>(EXTRA_USERNAME_ID)
        val passwordId = intent.getParcelableExtra<AutofillId>(EXTRA_PASSWORD_ID)
        val dao = SecurityVaultDao.getInstance(this)
        val entries = entryIds.mapNotNull { dao.getEntry(it) }.filter {
            AutofillMatchUtils.matches(it.urlOrPackage, packageName, webDomain)
        }
        if (entries.isEmpty()) {
            cancelAndFinish()
            return
        }
        if (entries.size == 1) {
            deliverDataset(entries.first(), usernameId, passwordId)
            return
        }
        val labels = entries.map {
            val username = it.username?.takeIf { value -> value.isNotBlank() }
            if (username == null) it.title else it.title + " · " + username
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_autofill_select_account)
            .setItems(labels) { _, which -> deliverDataset(entries[which], usernameId, passwordId) }
            .setOnCancelListener { cancelAndFinish() }
            .show()
    }

    private fun deliverDataset(entry: VaultEntryEntity, usernameId: AutofillId?, passwordId: AutofillId?) {
        if (!AutofillAuthorization.isValid(this)) {
            cancelAndFinish()
            return
        }
        val dataset = AutofillCredentialDataset.create(this, entry, usernameId, passwordId)
        if (dataset == null) {
            cancelAndFinish()
            return
        }
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
        resultDelivered = true
        finish()
    }

    private fun cancelAndFinish() {
        AutofillAuthorization.invalidate()
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        cancellationSignal?.cancel()
        cancellationSignal = null
        if (!resultDelivered) AutofillAuthorization.invalidate()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AutofillAuth"
        private const val REQUEST_CODE_DEVICE_CREDENTIAL = 904
        const val EXTRA_ENTRY_UUIDS = "autofill_entry_uuids"
        const val EXTRA_PACKAGE_NAME = "autofill_package_name"
        const val EXTRA_WEB_DOMAIN = "autofill_web_domain"
        const val EXTRA_USERNAME_ID = "autofill_username_id"
        const val EXTRA_PASSWORD_ID = "autofill_password_id"
    }
}
