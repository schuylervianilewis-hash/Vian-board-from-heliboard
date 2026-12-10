// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import java.util.Locale

data class TtsVoiceOption(
    val rhvoiceName: String,
    val systemVoiceName: String,
    val displayLabel: String,
    val locale: Locale = Locale.ENGLISH
) {
    companion object {
        val CLB = TtsVoiceOption("Clb", "eng-USA-clb", "CLB — US English (Female)", Locale.US)
        val BDL = TtsVoiceOption("Bdl", "eng-USA-bdl", "BDL — US English (Male)", Locale.US)

        /** Legacy aliases only. Arbitrary installed voices are created from their package metadata. */
        fun fromAnyName(value: String?): TtsVoiceOption? {
            val normalized = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized.lowercase(Locale.US).replace('_', '-')) {
                "clb", "eng-usa-clb", "en-us-clb", "english-us-clb" -> CLB
                "bdl", "eng-usa-bdl", "en-us-bdl", "english-us-bdl" -> BDL
                else -> null
            }
        }

        fun fromPackage(
            name: String,
            country: String?,
            gender: String?
        ): TtsVoiceOption {
            if (name.equals("Clb", ignoreCase = true)) return CLB
            if (name.equals("Bdl", ignoreCase = true)) return BDL

            // Standard RHVoice voice.info files commonly contain only name/language/gender.
            // Do not invent a US locale for voices whose country is not declared.
            val normalizedCountry = normalizeCountryCode(country)
            val locale = normalizedCountry?.let(::localeForIso3) ?: Locale.ENGLISH
            val id = name.lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "-")
                .trim('-').ifBlank { "voice" }
            val systemName = if (normalizedCountry == null) "eng-$id" else "eng-$normalizedCountry-$id"
            val genderLabel = when (gender?.trim()?.lowercase(Locale.US)) {
                "female", "f" -> "Female"
                "male", "m" -> "Male"
                else -> null
            }
            val regionLabel = when (normalizedCountry) {
                "USA" -> "US English"
                "GBR" -> "UK English"
                "IND" -> "Indian English"
                null -> "English"
                else -> "${locale.displayCountry.ifBlank { normalizedCountry }} English"
            }
            val suffix = genderLabel?.let { " ($it)" } ?: ""
            return TtsVoiceOption(name, systemName, "$name — $regionLabel$suffix", locale)
        }

        private fun normalizeCountryCode(value: String?): String? {
            val raw = value?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
            if (raw.matches(Regex("[A-Z]{3}"))) return raw
            if (raw.matches(Regex("[A-Z]{2}"))) {
                return runCatching { Locale("", raw).getISO3Country() }
                    .getOrNull()
                    ?.takeIf { it.matches(Regex("[A-Z]{3}")) }
            }
            return null
        }

        private fun localeForIso3(country: String): Locale {
            val iso2 = Locale.getISOCountries().firstOrNull {
                runCatching { Locale("", it).getISO3Country().equals(country, ignoreCase = true) }
                    .getOrDefault(false)
            } ?: return Locale.ENGLISH
            return Locale.Builder().setLanguage("en").setRegion(iso2).build()
        }
    }
}
