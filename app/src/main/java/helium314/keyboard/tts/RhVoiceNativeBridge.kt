// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

/**
 * JNI boundary for the app-specific RHVoice bridge in libRHVoice_jni.so.
 * The shared library is loaded only when synthesis is first requested.
 */
object RhVoiceNativeBridge : RhVoiceEngineBridge {
    const val SYNTH_OK = 0
    const val SYNTH_STOPPED = 1
    const val SYNTH_ERROR = -1

    interface SynthesisStreamCallback {
        fun onSampleRate(sampleRateHz: Int): Boolean
        fun onAudioSamples(pcm16LeBytes: ByteArray, byteCount: Int): Boolean
    }

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var libraryLoaded = false

    @Synchronized
    private fun loadNativeLibrary(): Boolean {
        if (loadAttempted) return libraryLoaded
        loadAttempted = true
        libraryLoaded = try {
            System.loadLibrary("RHVoice_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
        return libraryLoaded
    }

    override fun isNativeAvailable(): Boolean = loadNativeLibrary()

    override fun createEngine(dataPath: String, configPath: String): Long {
        if (!loadNativeLibrary()) return 0L
        return nativeCreateEngine(dataPath, configPath)
    }

    override fun destroyEngine(enginePtr: Long) {
        if (enginePtr != 0L && loadNativeLibrary()) nativeDestroyEngine(enginePtr)
    }

    override fun getVoices(enginePtr: Long): List<RhVoiceVoiceRecord> {
        if (enginePtr == 0L || !loadNativeLibrary()) return emptyList()
        return nativeGetVoices(enginePtr).mapNotNull { encoded ->
            val fields = encoded.split('|', limit = 4)
            if (fields.size != 4 || fields[0].isBlank()) {
                null
            } else {
                RhVoiceVoiceRecord(fields[0], fields[1], fields[2], fields[3])
            }
        }
    }

    override fun synthesize(
        enginePtr: Long,
        text: String,
        voiceProfile: String,
        relativeRate: Double,
        relativePitch: Double,
        isSsml: Boolean,
        callback: SynthesisStreamCallback
    ): Int {
        if (enginePtr == 0L || !loadNativeLibrary()) return SYNTH_ERROR
        return nativeSynthesize(
            enginePtr, text, voiceProfile, relativeRate, relativePitch, isSsml, callback
        )
    }

    private external fun nativeCreateEngine(dataPath: String, configPath: String): Long
    private external fun nativeDestroyEngine(enginePtr: Long)
    private external fun nativeGetVoices(enginePtr: Long): Array<String>
    private external fun nativeSynthesize(
        enginePtr: Long,
        text: String,
        voiceProfile: String,
        relativeRate: Double,
        relativePitch: Double,
        isSsml: Boolean,
        callback: SynthesisStreamCallback
    ): Int
}
