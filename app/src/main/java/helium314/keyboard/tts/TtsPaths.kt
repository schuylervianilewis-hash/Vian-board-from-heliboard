// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Single source of truth for RHVoice storage shared by the main and :tts processes.
 * The application uses device-protected storage for direct-boot availability.
 */
object TtsPaths {
    private const val ROOT_NAME = "rhvoice_tts"
    private val packageJvmLock = ReentrantLock()
    private val settingsJvmLock = ReentrantLock()

    fun rootDir(context: Context): File = File(context.createDeviceProtectedStorageContext().filesDir, ROOT_NAME).apply {
        if (!exists() && !mkdirs()) {
            throw IllegalStateException("Unable to create RHVoice storage directory")
        }
    }

    /** RHVoice data root: data/languages/English and data/voices/{clb,bdl}. */
    fun dataDir(context: Context): File = File(rootDir(context), "data")

    fun englishLanguageDir(context: Context): File =
        File(dataDir(context), "languages/English")

    fun clbVoiceDir(context: Context): File =
        File(dataDir(context), "voices/clb")

    fun bdlVoiceDir(context: Context): File =
        File(dataDir(context), "voices/bdl")

    fun voicesDir(context: Context): File =
        File(dataDir(context), "voices").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Unable to create RHVoice voices directory")
        }

    fun voiceDir(context: Context, voiceName: String): File {
        val id = voiceName.trim().lowercase(java.util.Locale.US)
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]{0,63}"))) { "Invalid RHVoice voice identifier" }
        return File(voicesDir(context), id)
    }

    fun configDir(context: Context): File =
        File(rootDir(context), "config")

    fun ensureConfigDir(context: Context): File {
        val dir = configDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Unable to create RHVoice config directory")
        }
        val dictionaries = File(dir, "dicts")
        if (!dictionaries.exists() && !dictionaries.mkdirs()) {
            throw IllegalStateException("Unable to create RHVoice dictionaries directory")
        }
        val configFile = File(dir, "RHVoice.conf")
        if (!configFile.exists()) {
            configFile.writeText("; VianBoard RHVoice user configuration\n", Charsets.UTF_8)
        }
        return dir
    }

    fun stagingBaseDir(context: Context): File =
        File(rootDir(context), "staging").apply {
            if (!exists() && !mkdirs()) {
                throw IllegalStateException("Unable to create RHVoice staging directory")
            }
        }

    fun backupBaseDir(context: Context): File =
        File(rootDir(context), "backups").apply {
            if (!exists() && !mkdirs()) {
                throw IllegalStateException("Unable to create RHVoice backup directory")
            }
        }

    fun settingsFile(context: Context): File =
        File(rootDir(context), "tts_settings.properties")

    fun statusFile(context: Context): File =
        File(rootDir(context), "tts_status.properties")

    fun diagnosticsFile(context: Context): File =
        File(rootDir(context), "tts_diagnostics.log")

    /** Package swaps are serialized across threads and Android processes. */
    fun <T> withCrossProcessLock(context: Context, block: () -> T): T =
        packageJvmLock.withLock {
            val lockFile = File(rootDir(context), "tts_packages.lock")
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.lock().use { block() }
            }
        }

    /** Separate from the package lock: package operations update preferences while locked. */
    internal fun <T> withSettingsLock(context: Context, block: () -> T): T =
        settingsJvmLock.withLock {
            val lockFile = File(rootDir(context), "tts_settings.lock")
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.lock().use { block() }
            }
        }
}
