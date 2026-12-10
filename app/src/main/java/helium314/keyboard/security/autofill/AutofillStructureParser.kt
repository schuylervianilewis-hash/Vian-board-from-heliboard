// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill
import android.app.assist.AssistStructure
import android.os.Build
import androidx.annotation.RequiresApi
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import java.util.Locale
@RequiresApi(Build.VERSION_CODES.O)
internal data class AutofillTarget(val packageName:String,val webDomain:String?,val usernameId:AutofillId?,val passwordId:AutofillId?)
@RequiresApi(Build.VERSION_CODES.O)
internal object AutofillStructureParser {
    fun parse(structure:AssistStructure,ownPackage:String):AutofillTarget? {
        val pkg=structure.activityComponent?.packageName?.takeIf{it.isNotBlank()&&it!=ownPackage} ?: return null
        val domains=LinkedHashSet<String>()
        val userIds=LinkedHashSet<AutofillId>()
        val passIds=LinkedHashSet<AutofillId>()
        fun visit(node:AssistStructure.ViewNode) {
            node.webDomain?.trim()?.takeIf{it.isNotEmpty()}?.let{domains.add(it)}
            val id=node.autofillId
            if(id!=null) {
                val hints=node.autofillHints.orEmpty().map{it.lowercase(Locale.ROOT)}
                val hint=node.hint?.toString()?.lowercase(Locale.ROOT).orEmpty()
                val type=node.inputType
                val cls=type and InputType.TYPE_MASK_CLASS
                val variation=type and InputType.TYPE_MASK_VARIATION
                val isNewPassword = hints.any{it.contains("newpassword")||it.contains("new-password")} ||
                    (hint.contains("password")&&(hint.contains("new")||hint.contains("confirm")))
                val password = !isNewPassword && (
                    hints.any{it==View.AUTOFILL_HINT_PASSWORD||it.contains("password")} ||
                    hint.contains("password") ||
                    (cls==InputType.TYPE_CLASS_TEXT&&variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
                    (cls==InputType.TYPE_CLASS_NUMBER&&variation==InputType.TYPE_NUMBER_VARIATION_PASSWORD)
                )
                val username=hints.any{it==View.AUTOFILL_HINT_USERNAME||it==View.AUTOFILL_HINT_EMAIL_ADDRESS||it.contains("username")||it=="email"||it=="login"} ||
                    (cls==InputType.TYPE_CLASS_TEXT&&variation==InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS) ||
                    (hint.isNotBlank()&&USERNAME_REGEX.containsMatchIn(hint))
                if(password) passIds.add(id) else if(username) userIds.add(id)
            }
            for(i in 0 until node.childCount) visit(node.getChildAt(i))
        }
        for(i in 0 until structure.windowNodeCount) visit(structure.getWindowNodeAt(i).rootViewNode)
        if(domains.size>1 || hasAmbiguousFieldCandidates(userIds.size,passIds.size) || (userIds.isEmpty()&&passIds.isEmpty())) return null
        return AutofillTarget(pkg,domains.firstOrNull(),userIds.singleOrNull(),passIds.singleOrNull())
    }
    internal fun hasAmbiguousFieldCandidates(usernameCount:Int,passwordCount:Int):Boolean =
        usernameCount>1 || passwordCount>1

    private val USERNAME_REGEX=Regex("\\b(user(name)?|e-?mail|login|account)\\b")
}
