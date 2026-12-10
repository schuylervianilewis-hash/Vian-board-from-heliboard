// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import java.util.Locale

data class TtsVoiceOption(
    val rhvoiceName: String,
    val systemVoiceName: String,
    val displayLabel: String,
    val locale: Locale = Locale.US
) {
    companion object {
        val CLB = TtsVoiceOption("Clb", "eng-USA-clb", "CLB — US English (Female)")
        val BDL = TtsVoiceOption("Bdl", "eng-USA-bdl", "BDL — US English (Male)")

        fun fromAnyName(value: String?): TtsVoiceOption? {
            val normalized = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized.lowercase(Locale.US).replace('_', '-')) {
                "clb", "eng-usa-clb", "en-us-clb", "english-us-clb" -> CLB
                "bdl", "eng-usa-bdl", "en-us-bdl", "english-us-bdl" -> BDL
                else -> create(normalized, "USA", null)
            }
        }

        fun fromPackage(
            name: String,
            country: String?,
            gender: String?
        ): TtsVoiceOption {
            if (name.equals("Clb", ignoreCase = true)) return CLB
            if (name.equals("Bdl", ignoreCase = true)) return BDL
            val normalizedCountry = country?.trim()?.uppercase(Locale.US)
                ?.takeIf { it.matches(Regex("[A-Z]{3}")) } ?: "USA"
            val id = name.lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "-")
                .trim('-').ifBlank { "voice" }
            val locale = localeForIso3(normalizedCountry)
            val genderLabel = when (gender?.trim()?.lowercase(Locale.US)) {
                "female" -> "Female"
                "male" -> "Male"
                else -> null
            }
            val region = when (normalizedCountry) {
                "USA" -> "US"
                "GBR" -> "UK"
                "IND" -> "India"
                else -> locale.displayCountry.ifBlank { normalizedCountry }
            }
            val suffix = genderLabel?.let { " ($it)" } ?: ""
            return TtsVoiceOption(
                rhvoiceName = name,
                systemVoiceName = "eng-$normalizedCountry-$id",
                displayLabel = "$name — $region English$suffix",
                locale = locale
            )
        }

        private fun create(name: String, country: String, gender: String?): TtsVoiceOption =
            fromPackage(name, country, gender)

        fun localeForIso3(country: String): Locale {
            val iso2 = Locale.getISOCountries().firstOrNull {
                runCatching { Locale("", it).getISO3Country().equals(country, ignoreCase = true) }.getOrDefault(false)
            } ?: "US"
            return Locale.Builder().setLanguage("en").setRegion(iso2).build()
        }
    }
}
