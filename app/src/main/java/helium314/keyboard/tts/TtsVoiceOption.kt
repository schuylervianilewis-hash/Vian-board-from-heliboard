// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

enum class TtsVoiceOption(
    val rhvoiceName: String,
    val systemVoiceName: String,
    val displayLabel: String
) {
    CLB("Clb", "eng-USA-clb", "CLB — US English (Female)"),
    BDL("Bdl", "eng-USA-bdl", "BDL — US English (Male)");

    companion object {
        fun fromAnyName(value: String?): TtsVoiceOption? {
            val normalized = value?.trim()?.lowercase()
                ?.replace('_', '-')
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return when (normalized) {
                "clb", "eng-usa-clb", "en-us-clb", "english-us-clb" -> CLB
                "bdl", "eng-usa-bdl", "en-us-bdl", "english-us-bdl" -> BDL
                else -> when (normalized.substringAfterLast('-')) {
                    "clb" -> CLB
                    "bdl" -> BDL
                    else -> null
                }
            }
        }
    }
}
