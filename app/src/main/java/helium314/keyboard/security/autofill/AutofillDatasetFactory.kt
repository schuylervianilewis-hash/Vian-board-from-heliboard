// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import android.service.autofill.Dataset
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import helium314.keyboard.security.vault.crypto.VaultCryptoManager
@RequiresApi(Build.VERSION_CODES.O)
internal object AutofillDatasetFactory {
    fun presentation(context:Context,label:String)=RemoteViews(context.packageName,android.R.layout.simple_list_item_1).apply { setTextViewText(android.R.id.text1,label.take(100)) }
    fun authenticatedDataset(context:Context,row:AutofillCredentialRecord,userId:AutofillId?,passId:AutofillId?):Dataset? {
        val builder=Dataset.Builder(presentation(context,row.title))
        var hasValue=false
        row.username?.takeIf{it.isNotBlank()}?.let { username -> if(userId!=null){builder.setValue(userId,AutofillValue.forText(username));hasValue=true} }
        val encrypted=row.passwordEncrypted
        if(passId!=null&&encrypted!=null) {
            val chars=VaultCryptoManager.decryptExistingToCharArray(encrypted) ?: return null
            try { if(chars.isNotEmpty()){builder.setValue(passId,AutofillValue.forText(String(chars)));hasValue=true} }
            finally { VaultCryptoManager.zeroize(chars) }
        }
        return if(hasValue) builder.build() else null
    }
}
