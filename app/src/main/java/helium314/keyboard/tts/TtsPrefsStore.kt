// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

data class TtsConfig(
    val defaultVoiceName: String = TtsVoiceOption.CLB.rhvoiceName,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val idleUnloadSec: Int = 45,
    val packageGeneration: Long = 0L
)

/**
 * File-backed settings avoid relying on SharedPreferences cache coherence between
 * the main process and the isolated :tts process.
 */
object TtsPrefsStore {
    fun read(context: Context): TtsConfig = TtsPaths.withSettingsLock(context) {
        normalize(readUnlocked(TtsPaths.settingsFile(context)))
    }

    fun update(context: Context, transform: (TtsConfig) -> TtsConfig): TtsConfig =
        TtsPaths.withSettingsLock(context) {
            val target = TtsPaths.settingsFile(context)
            val updated = normalize(transform(readUnlocked(target)))
            writeUnlocked(target, updated)
            updated
        }

    fun setDefaultVoice(context: Context, voice: TtsVoiceOption): TtsConfig =
        setDefaultVoiceName(context, voice.rhvoiceName)

    fun setDefaultVoiceName(context: Context, voiceName: String): TtsConfig =
        update(context) { it.copy(defaultVoiceName = voiceName.trim()) }

    fun setSpeechRate(context: Context, rate: Float): TtsConfig =
        update(context) { it.copy(speechRate = rate) }

    fun setPitch(context: Context, pitch: Float): TtsConfig =
        update(context) { it.copy(pitch = pitch) }

    fun setIdleTimeoutSec(context: Context, seconds: Int): TtsConfig =
        update(context) { it.copy(idleUnloadSec = seconds) }

    fun bumpPackageGeneration(context: Context): TtsConfig =
        update(context) { it.copy(packageGeneration = it.packageGeneration + 1L) }

    private fun readUnlocked(file: File): TtsConfig {
        if (!file.isFile) return TtsConfig()
        return runCatching {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            TtsConfig(
                defaultVoiceName = props.getProperty("default_voice", TtsVoiceOption.CLB.rhvoiceName),
                speechRate = props.getProperty("speech_rate", "1.0").toFloatOrNull() ?: 1.0f,
                pitch = props.getProperty("pitch", "1.0").toFloatOrNull() ?: 1.0f,
                idleUnloadSec = props.getProperty("idle_unload_sec", "45").toIntOrNull() ?: 45,
                packageGeneration = props.getProperty("package_generation", "0").toLongOrNull() ?: 0L
            )
        }.getOrDefault(TtsConfig())
    }

    private fun writeUnlocked(file: File, config: TtsConfig) {
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Unable to create RHVoice settings directory")
        }
        val props = Properties().apply {
            setProperty("default_voice", config.defaultVoiceName)
            setProperty("speech_rate", config.speechRate.toString())
            setProperty("pitch", config.pitch.toString())
            setProperty("idle_unload_sec", config.idleUnloadSec.toString())
            setProperty("package_generation", config.packageGeneration.toString())
        }
        val temp = File(parent, file.name + ".tmp")
        FileOutputStream(temp).use { output ->
            props.store(output, "VianBoard RHVoice settings")
            output.fd.sync()
        }
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    private fun normalize(config: TtsConfig): TtsConfig {
        val rawVoice = config.defaultVoiceName.trim()
        val legacyVoice = TtsVoiceOption.fromAnyName(rawVoice)?.rhvoiceName
            ?.takeIf { it.equals("Clb", ignoreCase = true) || it.equals("Bdl", ignoreCase = true) }
        val voice = legacyVoice ?: rawVoice.takeIf {
            it.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}"))
        } ?: TtsVoiceOption.CLB.rhvoiceName
        val rate = config.speechRate.takeIf { it.isFinite() } ?: 1.0f
        val pitch = config.pitch.takeIf { it.isFinite() } ?: 1.0f
        return config.copy(
            defaultVoiceName = voice,
            speechRate = rate.coerceIn(0.5f, 2.5f),
            pitch = pitch.coerceIn(0.5f, 2.0f),
            idleUnloadSec = config.idleUnloadSec.coerceIn(0, 300),
            packageGeneration = config.packageGeneration.coerceAtLeast(0L)
        )
    }
}
