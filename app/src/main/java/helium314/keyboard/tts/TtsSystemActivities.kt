// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination

/**
 * Android's CHECK_TTS_DATA contract. The engine itself is present even when the
 * user has not imported voice data; available/unavailable voice lists describe
 * that state without initiating any network or package download.
 */
class CheckTtsDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val summary = TtsPackageManager.getInstalledSummary(applicationContext)
        val available = ArrayList<String>()
        val unavailable = ArrayList<String>()

        val builtInEnglishVoices = listOf(TtsVoiceOption.CLB, TtsVoiceOption.BDL)
        if (summary.isReady) {
            if (summary.installedVoiceOptions.any { it.locale.country.equals("US", ignoreCase = true) }) {
                available.add("eng-USA")
            }
            summary.installedVoiceOptions.forEach { available.add(it.systemVoiceName) }
            builtInEnglishVoices
                .filterNot { known -> summary.installedVoiceOptions.any { it.rhvoiceName.equals(known.rhvoiceName, true) } }
                .forEach { unavailable.add(it.systemVoiceName) }
        } else {
            unavailable.add("eng-USA")
            summary.installedVoiceOptions.forEach { unavailable.add(it.systemVoiceName) }
            builtInEnglishVoices
                .filterNot { known -> summary.installedVoiceOptions.any { it.rhvoiceName.equals(known.rhvoiceName, true) } }
                .forEach { unavailable.add(it.systemVoiceName) }
        }

        val result = Intent().apply {
            putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available)
            putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, unavailable)
        }
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, result)
        finish()
    }
}

/** Returns a short sample sentence for the requested supported language. */
class GetTtsSampleTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val language = intent?.getStringExtra("language")
        val normalized = language?.trim()?.lowercase()
        val resultCode = when (normalized) {
            "eng", "en" -> {
                if (TtsPackageManager.getInstalledSummary(applicationContext).isReady) {
                    TextToSpeech.LANG_AVAILABLE
                } else {
                    TextToSpeech.LANG_MISSING_DATA
                }
            }
            else -> TextToSpeech.LANG_NOT_SUPPORTED
        }

        val result = Intent()
        if (resultCode == TextToSpeech.LANG_AVAILABLE) {
            result.putExtra(
                TextToSpeech.Engine.EXTRA_SAMPLE_TEXT,
                getString(R.string.tts_sample_phrase)
            )
        }
        setResult(resultCode, result)
        finish()
    }
}

/**
 * RHVoice data is intentionally installed only through the app's local ZIP
 * import flow. The Android engine install action therefore opens that screen
 * instead of attempting a network download.
 */
class TtsInstallDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TtsPackageManager.getInstalledSummary(applicationContext).isReady) {
            runCatching {
                startActivity(
                    Intent(this, TtsSettingsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            setResult(RESULT_CANCELED)
        } else {
            setResult(RESULT_OK)
        }
        finish()
    }
}

/** Android TTS settings entry point, routed directly to VianBoard's RHVoice page. */
class TtsSettingsActivity : SettingsActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        intent = Intent(intent).putExtra("screen", SettingsDestination.TextToSpeech)
        super.onCreate(savedInstanceState)
    }
}
