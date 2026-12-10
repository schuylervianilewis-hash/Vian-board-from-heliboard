// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * System-wide Android TextToSpeechService running in dedicated `android:process=":tts"`.
 * Completely isolated from LatinIME, Compose UI, and Whisper `:voice` worker.
 */
class VianboardTtsService : TextToSpeechService() {

    companion object {
        private const val TAG = "VianboardTtsService"
    }

    internal lateinit var engineManager: RhVoiceEngineManager
    private var unloadReceiverRegistered = false

    private val unloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == TtsPackageManager.ACTION_UNLOAD_ENGINE) {
                TtsDiagnostics.i(applicationContext, TAG, "Received package update unload request")
                engineManager.stopAndUnloadAsync("package_update")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        engineManager = RhVoiceEngineManager(applicationContext)
        runCatching {
            val filter = IntentFilter(TtsPackageManager.ACTION_UNLOAD_ENGINE)
            ContextCompat.registerReceiver(
                this,
                unloadReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            unloadReceiverRegistered = true
        }
        TtsPaths.ensureConfigDir(applicationContext)
        TtsDiagnostics.i(applicationContext, TAG, "VianboardTtsService created in :tts (pid=${android.os.Process.myPid()})")
        val summary = TtsPackageManager.getInstalledSummary(applicationContext)
        TtsDiagnostics.updateStatus(
            applicationContext,
            engineState = if (summary.isReady) "Ready (Lazy Idle)" else "Not Configured",
            activeVoice = TtsPrefsStore.read(applicationContext).defaultVoiceName
        )
    }

    override fun onDestroy() {
        if (unloadReceiverRegistered) {
            runCatching { unregisterReceiver(unloadReceiver) }
            unloadReceiverRegistered = false
        }
        if (::engineManager.isInitialized) {
            engineManager.shutdown()
        }
        TtsDiagnostics.i(applicationContext, TAG, "VianboardTtsService destroyed")
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::engineManager.isInitialized) {
            engineManager.handleTrimMemory(level)
        }
    }

    public override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        if (!isEnglishCode(lang)) {
            return TextToSpeech.LANG_NOT_SUPPORTED
        }
        val summary = TtsPackageManager.getInstalledSummary(applicationContext)
        if (!summary.isReady) {
            return TextToSpeech.LANG_MISSING_DATA
        }
        val normalizedCountry = normalizeCountry(country)
        if (normalizedCountry.isEmpty()) return TextToSpeech.LANG_AVAILABLE
        val countryVoices = summary.installedVoiceOptions.filter {
            it.locale.country.isNotBlank() && it.locale.getISO3Country().equals(normalizedCountry, ignoreCase = true)
        }
        if (countryVoices.isEmpty()) return TextToSpeech.LANG_AVAILABLE
        val requestedVariant = variant?.trim()?.takeIf { it.isNotEmpty() }
        if (requestedVariant != null) {
            val match = countryVoices.any {
                it.systemVoiceName.equals(requestedVariant, ignoreCase = true) ||
                    it.rhvoiceName.equals(requestedVariant, ignoreCase = true) ||
                    it.systemVoiceName.substringAfterLast('-').equals(requestedVariant, ignoreCase = true)
            }
            if (match) return TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
        }
        return TextToSpeech.LANG_COUNTRY_AVAILABLE
    }

    override fun onGetLanguage(): Array<String> {
        val voice = TtsPackageManager.resolvePreferredVoice(applicationContext)
        val country = runCatching { voice?.locale?.getISO3Country() }.getOrNull().orEmpty()
        return arrayOf("eng", country, voice?.rhvoiceName?.lowercase(Locale.US) ?: "")
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        return onIsLanguageAvailable(lang, country, variant)
    }

    override fun onGetVoices(): List<Voice> {
        val summary = TtsPackageManager.getInstalledSummary(applicationContext)
        if (!summary.isReady) return emptyList()
        return summary.installedVoiceOptions.map { option ->
            Voice(
                option.systemVoiceName,
                option.locale,
                Voice.QUALITY_NORMAL,
                Voice.LATENCY_NORMAL,
                false,
                emptySet()
            )
        }
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        val summary = TtsPackageManager.getInstalledSummary(applicationContext)
        if (!summary.isReady) return TextToSpeech.ERROR
        val requested = voiceName?.trim()?.takeIf { it.isNotEmpty() } ?: return TextToSpeech.ERROR
        return if (summary.installedVoiceOptions.any {
            it.systemVoiceName.equals(requested, ignoreCase = true) ||
                it.rhvoiceName.equals(requested, ignoreCase = true)
        }) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int {
        return onIsValidVoiceName(voiceName)
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        if (!isEnglishCode(lang)) return null
        val options = TtsPackageManager.getInstalledSummary(applicationContext).installedVoiceOptions
        val requestedCountry = normalizeCountry(country)
        val exactCountryOptions = if (requestedCountry.isEmpty()) emptyList() else options.filter {
            it.locale.country.isNotBlank() && it.locale.getISO3Country().equals(requestedCountry, ignoreCase = true)
        }
        val countryOptions = when {
            requestedCountry.isEmpty() -> options
            exactCountryOptions.isNotEmpty() -> exactCountryOptions
            else -> options.filter { it.locale.country.isBlank() }
        }
        val requestedVariant = variant?.trim()?.takeIf { it.isNotEmpty() }
        if (requestedVariant != null) {
            countryOptions.firstOrNull {
                it.systemVoiceName.equals(requestedVariant, ignoreCase = true) ||
                    it.rhvoiceName.equals(requestedVariant, ignoreCase = true) ||
                    it.systemVoiceName.substringAfterLast('-').equals(requestedVariant, ignoreCase = true)
            }?.let { return it.systemVoiceName }
        }
        val preferred = TtsPackageManager.resolvePreferredVoice(applicationContext)
        return countryOptions.firstOrNull {
            it.rhvoiceName.equals(preferred?.rhvoiceName, ignoreCase = true)
        }?.systemVoiceName ?: countryOptions.firstOrNull()?.systemVoiceName
    }

    override fun onStop() {
        if (::engineManager.isInitialized) {
            engineManager.stopActiveSynthesis()
        }
    }

    public override fun onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?) {
        if (callback == null) return
        if (request == null) {
            callback.error()
            return
        }

        val text = request.charSequenceText?.toString() ?: ""
        if (text.isBlank()) {
            if (callback.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1) == TextToSpeech.SUCCESS) {
                callback.done()
            } else {
                callback.error()
            }
            return
        }

        val voiceOption = TtsPackageManager.resolvePreferredVoice(applicationContext, request.voiceName)
        if (voiceOption == null) {
            TtsDiagnostics.w(applicationContext, TAG, "Synthesis rejected: TTS language/voice data missing")
            callback.error()
            return
        }

        val cfg = TtsPrefsStore.read(applicationContext)
        val systemRate = (request.speechRate.takeIf { it > 0 } ?: 100) / 100.0
        val systemPitch = (request.pitch.takeIf { it > 0 } ?: 100) / 100.0
        val effectiveRate = (systemRate * cfg.speechRate).coerceIn(0.25, 3.0)
        val effectivePitch = (systemPitch * cfg.pitch).coerceIn(0.5, 2.0)
        val isSsml = text.trimStart().startsWith("<speak", ignoreCase = true)

        engineManager.synthesizeBlocking(
            text = text,
            voiceName = voiceOption.rhvoiceName,
            relativeRate = effectiveRate,
            relativePitch = effectivePitch,
            isSsml = isSsml,
            callback = callback
        )
    }

    private fun isEnglishCode(lang: String?): Boolean {
        val code = lang?.trim()?.lowercase(Locale.US) ?: return false
        return code == "eng" || code == "en"
    }

    private fun normalizeCountry(country: String?): String {
        val normalized = country?.trim()?.uppercase(Locale.US) ?: return ""
        if (normalized.length == 2) {
            return runCatching { Locale("", normalized).getISO3Country() }.getOrDefault(normalized)
        }
        return normalized
    }
}
