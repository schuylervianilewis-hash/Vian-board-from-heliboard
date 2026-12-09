// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import java.net.IDN
import java.net.URI
import java.util.Locale

internal object AutofillMatchUtils {
    fun matches(association: String?, packageName: String?, webDomain: String?): Boolean {
        val stored = association?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (!packageName.isNullOrBlank() && stored == packageName.trim()) return true
        val storedHost = normalizeHost(stored) ?: return false
        val requestedHost = normalizeHost(webDomain) ?: return false
        return requestedHost == storedHost || requestedHost.endsWith(".$storedHost")
    }

    internal fun domainsCompatible(first: String?, second: String?): Boolean {
        val firstHost = normalizeHost(first) ?: return true
        val secondHost = normalizeHost(second) ?: return true
        return firstHost == secondHost
    }

    internal fun normalizeHost(value: String?): String? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val uriText = if (raw.contains("://")) raw else "https://$raw"
            val host = URI(uriText).host ?: return null
            IDN.toASCII(host.lowercase(Locale.ROOT).trimEnd('.'))
                .removePrefix("www.")
                .takeIf { it.isNotBlank() && !it.contains("..") }
        }.getOrNull()
    }
}
