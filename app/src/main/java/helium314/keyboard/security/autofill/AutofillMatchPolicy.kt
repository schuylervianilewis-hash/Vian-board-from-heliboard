// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill
import java.net.IDN
import java.net.URI
import java.util.Locale
internal object AutofillMatchPolicy {
    private val PACKAGE_PATTERN=Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")
    private val PUBLIC_SUFFIX_BLOCKLIST=setOf("co.uk","org.uk","ac.uk","gov.uk","com.au","net.au","org.au","co.nz","com.br","com.cn","com.sg","com.mx","co.in","co.jp","co.za","com.tr","com.tw","com.hk","com.ar","com.pl","github.io","appspot.com","blogspot.com","pages.dev","vercel.app","netlify.app","cloudfront.net","herokuapp.com","azurewebsites.net","web.app","firebaseapp.com","workers.dev","onrender.com","fly.dev","wordpress.com","wixsite.com","weebly.com","myshopify.com")
    fun matches(binding:String?,packageName:String,webDomain:String?):Boolean {
        if(binding.isNullOrBlank()||packageName.isBlank()) return false
        if(!webDomain.isNullOrBlank()) {
            val raw=binding.trim()
            // A bare multi-label value is ambiguous with an Android package name.
            // Require an explicit URL for that ambiguous shape rather than risk cross-app filling.
            if(!raw.contains("://") && raw.count{it=='.'}>=2 && PACKAGE_PATTERN.matches(raw)) return false
            val saved=normalizeHost(raw) ?: return false
            val target=normalizeHost(webDomain) ?: return false
            if(saved.count{it=='.'}<1 || saved in PUBLIC_SUFFIX_BLOCKLIST) return false
            if(saved==target) return true
            if(isIp(saved)||isIp(target)) return false
            return target.endsWith(".$saved")
        }
        val saved=binding.trim()
        val target=packageName.trim()
        return PACKAGE_PATTERN.matches(saved)&&saved==target
    }
    internal fun normalizeHost(value:String):String? {
        val raw=value.trim()
        if(raw.isEmpty()||raw.any{it.isWhitespace()}) return null
        return runCatching {
            val candidate=if(raw.contains("://")) raw else "https://$raw"
            val uri=URI(candidate)
            if(uri.userInfo!=null) return null
            val host=uri.host ?: return null
            IDN.toASCII(host.trimEnd('.')).lowercase(Locale.ROOT).takeIf{it.isNotBlank()}
        }.getOrNull()
    }
    private fun isIp(host:String)=host.matches(Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$"))||host.contains(':')
}
