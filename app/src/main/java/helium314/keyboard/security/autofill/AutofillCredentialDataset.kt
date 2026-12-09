// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.content.Context
import android.service.autofill.Dataset
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import helium314.keyboard.security.vault.crypto.VaultCryptoManager
import helium314.keyboard.security.vault.data.VaultEntryEntity

internal object AutofillCredentialDataset {
    fun create(context: Context, entry: VaultEntryEntity, usernameId: AutofillId?, passwordId: AutofillId?): Dataset? {
        if (!AutofillAuthorization.isValid(context)) return null
        val username = entry.username?.takeIf { it.isNotBlank() }
        var passwordChars: CharArray? = null
        try {
            if (passwordId != null && entry.passwordEncrypted != null) {
                if (!VaultCryptoManager.isKeyInitialized()) return null
                passwordChars = VaultCryptoManager.decryptToCharArray(entry.passwordEncrypted) ?: return null
                if (passwordChars.isEmpty()) return null
            }
            val hasUsername = usernameId != null && username != null
            val hasPassword = passwordId != null && passwordChars != null
            if (!hasUsername && !hasPassword) return null

            val label = if (username.isNullOrBlank()) entry.title else entry.title + " · " + username
            val presentation = RemoteViews(context.packageName, android.R.layout.simple_list_item_1).apply {
                setTextViewText(android.R.id.text1, label)
            }
            val builder = Dataset.Builder(presentation)
            if (hasUsername) builder.setValue(usernameId, AutofillValue.forText(username))
            if (hasPassword) builder.setValue(passwordId, AutofillValue.forText(String(passwordChars!!)))
            return builder.build()
        } catch (t: Throwable) {
            helium314.keyboard.latin.utils.LogCatcher.log('W', TAG, "Dataset creation failed (" + t.javaClass.simpleName + ")")
            return null
        } finally {
            VaultCryptoManager.zeroize(passwordChars)
        }
    }
    private const val TAG = "AutofillDataset"
}
