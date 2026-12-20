// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill
import android.app.PendingIntent
import android.os.Build
import androidx.annotation.RequiresApi
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import helium314.keyboard.latin.utils.LogCatcher
import helium314.keyboard.security.VaultSessionManager
import java.util.concurrent.Executors
/** Event-driven provider; no polling, accessibility scraping, or credential save flow. */
@RequiresApi(Build.VERSION_CODES.O)
class VianboardAutofillService:AutofillService() {
    override fun onFillRequest(request:FillRequest,cancellationSignal:CancellationSignal,callback:FillCallback) {
        // A cancelled fill must revoke the short-lived process-local authorization grant.
        cancellationSignal.setOnCancelListener { AutofillAuthorizationManager.clear() }
        executor.execute {
            if(cancellationSignal.isCanceled){callback.onSuccess(null);return@execute}
            try {
                val structure=request.fillContexts.lastOrNull()?.structure
                if(structure==null){callback.onSuccess(null);return@execute}
                val target=AutofillStructureParser.parse(structure,packageName)
                if(target==null){callback.onSuccess(null);return@execute}
                val rows=AutofillVaultReader.findMatching(applicationContext,target.packageName,target.webDomain)
                if(rows.isEmpty()||cancellationSignal.isCanceled){rows.forEach{it.passwordEncrypted?.fill(0)};callback.onSuccess(null);return@execute}
                val response=FillResponse.Builder()
                val requestToken=java.util.UUID.randomUUID().toString()
                var added=0
                var addedAuthenticated=false
                try {
                    for(row in rows) {
                        if(cancellationSignal.isCanceled) break
                        val authorized=AutofillAuthorizationManager.isAuthorized(VaultSessionManager.getLockoutGeneration(this))
                        val dataset=if(authorized) {
                            val filled=AutofillDatasetFactory.authenticatedDataset(applicationContext,row,target.usernameId,target.passwordId)
                            if(filled==null && row.passwordEncrypted!=null && target.passwordId!=null) AutofillAuthorizationManager.clear()
                            if(AutofillAuthorizationManager.isAuthorized(VaultSessionManager.getLockoutGeneration(this))) filled else null
                        } else {
                            val auth=Intent(this,AutofillAuthActivity::class.java).apply {
                                data = Uri.Builder().scheme("vianboard-autofill").authority("entry")
                                    .appendPath(row.entryUuid).appendPath(target.packageName)
                                    .appendPath(target.webDomain ?: "_").appendPath(requestToken)
                                    .appendPath(target.usernameId?.toString() ?: "_")
                                    .appendPath(target.passwordId?.toString() ?: "_").build()
                                putExtra(AutofillAuthActivity.EXTRA_ENTRY_UUID,row.entryUuid)
                                putExtra(AutofillAuthActivity.EXTRA_PACKAGE_NAME,target.packageName)
                                putExtra(AutofillAuthActivity.EXTRA_WEB_DOMAIN,target.webDomain)
                                putExtra(AutofillAuthActivity.EXTRA_USERNAME_ID,target.usernameId)
                                putExtra(AutofillAuthActivity.EXTRA_PASSWORD_ID,target.passwordId)
                            }
                            val pi=PendingIntent.getActivity(this,row.entryUuid.hashCode(),auth,
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                            Dataset.Builder(AutofillDatasetFactory.presentation(this,
                                listOfNotNull(row.title,row.username?.takeIf{it.isNotBlank()}).joinToString(" · ")
                            )).setAuthentication(pi.intentSender).build()
                        }
                        if(dataset!=null){
                            response.addDataset(dataset)
                            added++
                            if(authorized) addedAuthenticated=true
                        }
                        if(added>=20) break
                    }
                } finally {
                    // Clear every encrypted blob, including rows not visited after cancellation.
                    rows.forEach{it.passwordEncrypted?.fill(0)}
                }
                if(cancellationSignal.isCanceled||added==0) callback.onSuccess(null)
                else if(addedAuthenticated && !AutofillAuthorizationManager.isAuthorized(VaultSessionManager.getLockoutGeneration(this))) {
                    callback.onSuccess(null)
                } else callback.onSuccess(response.build())
            } catch(t:Throwable) {
                LogCatcher.w(TAG, "Autofill request failed (" + t.javaClass.simpleName + ")")
                callback.onFailure("Vianboard Autofill could not prepare suggestions")
            }
        }
    }
    override fun onSaveRequest(request:SaveRequest,callback:SaveCallback) {
        callback.onSuccess()
    }
    companion object {
        private const val TAG="VianAutofill"
        private val executor=Executors.newSingleThreadExecutor{r->Thread(r,"VianAutofill").apply{isDaemon=true}}
    }
}
