// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.CancellationSignal
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.service.autofill.AutofillService
import android.widget.RemoteViews
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.LogCatcher
import helium314.keyboard.security.vault.crypto.VaultCryptoManager
import helium314.keyboard.security.vault.data.SecurityVaultDao
import java.util.ArrayList
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class VianboardAutofillService : AutofillService() {
    private val executor = Executors.newSingleThreadExecutor()
    private val requestCodes = AtomicInteger(41000)

    override fun onCreate() {
        super.onCreate()
        LogCatcher.init(this)
        LogCatcher.log('I', TAG, "Autofill service started")
    }

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        cancellationSignal.setOnCancelListener { AutofillAuthorization.invalidate() }
        executor.execute {
            if (cancellationSignal.isCanceled) {
                callback.onSuccess(null)
                return@execute
            }
            try {
                val structure = request.fillContexts.lastOrNull()?.structure
                val target = structure?.let { extractTarget(it) }
                if (target == null || target.fieldIds.isEmpty()) {
                    callback.onSuccess(null)
                    return@execute
                }
                if (!VaultCryptoManager.isKeyInitialized()) {
                    LogCatcher.log('W', TAG, "Autofill unavailable: vault key is not initialized")
                    callback.onSuccess(null)
                    return@execute
                }

                val entries = SecurityVaultDao.getInstance(this).findAutofillCandidates().filter { entry ->
                    (entry.username?.isNotBlank() == true || entry.passwordEncrypted != null) &&
                        AutofillMatchUtils.matches(entry.urlOrPackage, target.packageName, target.webDomain)
                }
                if (entries.isEmpty()) {
                    LogCatcher.log('I', TAG, "No associated Autofill entries")
                    callback.onSuccess(null)
                    return@execute
                }
                if (cancellationSignal.isCanceled) {
                    AutofillAuthorization.invalidate()
                    callback.onSuccess(null)
                    return@execute
                }

                if (AutofillAuthorization.isValid(this)) {
                    val builder = FillResponse.Builder()
                    var count = 0
                    for (entry in entries) {
                        if (cancellationSignal.isCanceled) {
                            AutofillAuthorization.invalidate()
                            callback.onSuccess(null)
                            return@execute
                        }
                        val dataset = AutofillCredentialDataset.create(this, entry, target.usernameId, target.passwordId)
                        if (dataset != null) {
                            builder.addDataset(dataset)
                            count++
                        }
                    }
                    if (cancellationSignal.isCanceled || !AutofillAuthorization.isValid(this)) {
                        if (cancellationSignal.isCanceled) AutofillAuthorization.invalidate()
                        callback.onSuccess(null)
                        return@execute
                    }
                    callback.onSuccess(if (count > 0) builder.build() else null)
                    return@execute
                }

                val authIntent = Intent(this, AutofillAuthActivity::class.java).apply {
                    putStringArrayListExtra(AutofillAuthActivity.EXTRA_ENTRY_UUIDS, ArrayList(entries.map { it.entryUuid }))
                    putExtra(AutofillAuthActivity.EXTRA_PACKAGE_NAME, target.packageName)
                    putExtra(AutofillAuthActivity.EXTRA_WEB_DOMAIN, target.webDomain)
                    putExtra(AutofillAuthActivity.EXTRA_USERNAME_ID, target.usernameId)
                    putExtra(AutofillAuthActivity.EXTRA_PASSWORD_ID, target.passwordId)
                }
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    requestCodes.incrementAndGet(),
                    authIntent,
                    PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val presentation = RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                    setTextViewText(android.R.id.text1, getString(R.string.vault_autofill_auth_title))
                }
                val response = FillResponse.Builder()
                    .setAuthentication(target.fieldIds.toTypedArray(), pendingIntent.intentSender, presentation)
                    .build()
                LogCatcher.log('I', TAG, "Autofill authentication challenge prepared")
                callback.onSuccess(response)
            } catch (t: Throwable) {
                LogCatcher.log('E', TAG, "Autofill request failed (" + t.javaClass.simpleName + ")")
                callback.onFailure("Autofill is temporarily unavailable")
            }
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        callback.onSuccess()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun extractTarget(structure: AssistStructure): FillTarget? {
        val packageName = structure.activityComponent?.packageName?.takeIf { it.isNotBlank() } ?: return null
        val root = structure.getWindowNodeAt(0).rootViewNode
        val rootDomain = root.webDomain?.takeIf { it.isNotBlank() }
        var explicitUsername: Pair<AutofillId, String?>? = null
        val passwordCandidates = ArrayList<Pair<AutofillId, String?>>()
        val currentPasswordCandidates = ArrayList<Pair<AutofillId, String?>>()
        val fallbackTextIds = ArrayList<Pair<AutofillId, String?>>()

        fun visit(node: AssistStructure.ViewNode, inheritedDomain: String?) {
            val nodeDomain = node.webDomain?.takeIf { it.isNotBlank() } ?: inheritedDomain
            val id = node.autofillId
            if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) {
                val hints = node.autofillHints.orEmpty().map { it.lowercase(Locale.ROOT) }
                val inputType = node.inputType
                val resourceName = node.idEntry.orEmpty().lowercase(Locale.ROOT)
                val isNewPassword = hints.any { it == "newpassword" || it == "new_password" } ||
                    resourceName.contains("new_password") || resourceName.contains("newpassword") ||
                    resourceName.contains("confirm_password") || resourceName.contains("confirmpassword")
                val isCurrentPassword = hints.any { it == "currentpassword" }
                val isPassword = !isNewPassword && (
                    hints.any { it == "password" || it == "currentpassword" } ||
                        isPasswordInputType(inputType)
                    )
                if (isNewPassword) {
                    // Never offer an existing credential into a new/confirmation password field.
                } else if (isPassword) {
                    val candidate = id to nodeDomain
                    passwordCandidates.add(candidate)
                    if (isCurrentPassword) currentPasswordCandidates.add(candidate)
                } else if (
                    hints.any { it == "username" || it == "emailaddress" || it == "email" || it == "login" } ||
                    (isTextInputType(inputType) &&
                        (resourceName.contains("username") || resourceName.contains("email") || resourceName.contains("login")))
                ) {
                    if (explicitUsername == null) explicitUsername = id to nodeDomain
                } else if (isTextInputType(inputType)) {
                    fallbackTextIds.add(id to nodeDomain)
                }
            }
            for (index in 0 until node.childCount) visit(node.getChildAt(index), nodeDomain)
        }
        visit(root, rootDomain)

        // Prefer an explicit current-password hint. If several password fields are ambiguous,
        // do not guess which one is the login field.
        val selectedPassword = when {
            currentPasswordCandidates.size == 1 -> currentPasswordCandidates.single()
            currentPasswordCandidates.isNotEmpty() -> null
            else -> passwordCandidates.singleOrNull()
        }
        val selectedUsername = explicitUsername ?: if (selectedPassword != null) fallbackTextIds.singleOrNull() else null
        val usernameId = selectedUsername?.first
        val passwordId = selectedPassword?.first
        val usernameDomain = selectedUsername?.second
        val passwordDomain = selectedPassword?.second
        if (!AutofillMatchUtils.domainsCompatible(usernameDomain, passwordDomain)) return null

        if (usernameId == null && passwordId == null) return null
        val webDomain = passwordDomain ?: usernameDomain ?: rootDomain
        return FillTarget(packageName, webDomain, usernameId, passwordId)
    }

    private fun isPasswordInputType(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val textPassword = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        val numberPassword = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return textPassword || numberPassword
    }

    private fun isTextInputType(inputType: Int): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT

    private data class FillTarget(
        val packageName: String,
        val webDomain: String?,
        val usernameId: AutofillId?,
        val passwordId: AutofillId?
    ) {
        val fieldIds: List<AutofillId> get() = listOfNotNull(usernameId, passwordId).distinct()
    }

    companion object { private const val TAG = "VianboardAutofill" }
}
