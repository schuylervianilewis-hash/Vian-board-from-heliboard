// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

data class RhVoiceVoiceRecord(
    val name: String,
    val language: String,
    val country: String,
    val gender: String
)

interface RhVoiceEngineBridge {
    fun isNativeAvailable(): Boolean
    fun createEngine(dataPath: String, configPath: String): Long
    fun destroyEngine(enginePtr: Long)
    fun getVoices(enginePtr: Long): List<RhVoiceVoiceRecord>
    fun synthesize(
        enginePtr: Long,
        text: String,
        voiceProfile: String,
        relativeRate: Double,
        relativePitch: Double,
        isSsml: Boolean,
        callback: RhVoiceNativeBridge.SynthesisStreamCallback
    ): Int
}
