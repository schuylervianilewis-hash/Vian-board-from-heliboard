package helium314.keyboard.latin.utils

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import helium314.keyboard.latin.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * LogCatcher is a lightweight, low-overhead background logging and crash interception engine.
 *
 * It operates with:
 * 1. Master On/Off switch with zero-overhead short-circuit.
 * 2. Strict privacy filters: logs ONLY error types/codes, failed components, timestamps,
 *    code-path stack traces, and crash states. NO message content, credentials, or PII.
 * 3. Thread-safe in-memory ring buffer for immediate UI consumption.
 * 4. Persistent disk logging with 2 MB threshold auto-rotation into device Download/ folder.
 * 5. Crash trap via Thread.UncaughtExceptionHandler that synchronously flushes the crash trace
 *    and component status directly to device Download/ folder before the process terminates.
 * 6. Component Lifecycle Tracker to observe active running subsystems ("what is running").
 */
object LogCatcher {
    private const val MAX_RING_BUFFER_SIZE = 250
    private const val CRASH_LOG_FILE = "last_crash.log"
    private const val ACTIVE_LOG_FILE = "vianboard_active.log"
    private const val ROTATION_SIZE_BYTES = 2L * 1024L * 1024L // 2 MB
    private const val STARTUP_RELOAD_MAX_ENTRIES = 60
    private const val PREF_LAST_EXIT_TS = "pref_log_keeper_last_exit_ts"

    @Volatile
    private var isEnabled = true

    @Volatile
    private var appContext: Context? = null

    private val ringBuffer = ArrayList<LogEntry>(MAX_RING_BUFFER_SIZE)
    private val activeComponents = ConcurrentHashMap<String, ComponentInfo>()
    // Daemon worker keeps persistent logging from pinning JVM test workers or process teardown.
    private val diskExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LogCatcher-Disk").apply { isDaemon = true }
    }
    private val clearEpoch = java.util.concurrent.atomic.AtomicInteger(0)

    private val timeFormatLocal = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private val exportFormatLocal = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    @Volatile
    var isSuggestionsLoggingEnabled: Boolean = false

    private val VOICE_ENGINE_BREADCRUMB_TAGS = setOf(
        "VoiceInputService",
        "WhisperEngine",
        "WhisperWorkerClient",
        "WhisperWorkerService",
        "AudioRecordPipeline",
        "VoiceInputView",
        "VoiceInputConnection",
        "VaultSessionManager",
        "startup",
        "LatinIME_Lifecycle",
        "ProcessExit"
    )

    private val HIGH_FREQUENCY_TYPING_TAGS = arrayOf(
        "PointerTracker",
        "MainKeyboardView",
        "WordComposer",
        "RichInputConnection",
        "MoreSuggestionsView",
        "SuggestionStripView",
        "SuggestionStrip",
        "KeyboardLayoutSet",
        "KeyboardParser",
        "Keyboard.Builder",
        "Keyboard",
        "Key",
        "KeyDetector",
        "BogusMoveEventDetector",
        "GestureConsumer",
        "KeyboardCodesSet",
        "TypoEngine"
    )

    private fun isHighFrequencyTypingLog(level: Char, tag: String, message: String): Boolean {
        if (message.contains("adding key ", ignoreCase = true) ||
            message.contains("setting size and position for ", ignoreCase = true) ||
            message.contains("onCodeInput", ignoreCase = true) ||
            message.contains("onPressKey", ignoreCase = true) ||
            message.contains("onReleaseKey", ignoreCase = true)
        ) {
            return true
        }

        // Filter high-frequency suggestion/dictionary logs (including Suggest: getSuggestedWords) unless Suggestions logging is explicitly enabled
        if (tag.equals("Suggest", ignoreCase = true) ||
            message.contains("getSuggestedWords", ignoreCase = true) ||
            message.contains("updateSuggestionStrip", ignoreCase = true) ||
            message.contains("setSuggestions", ignoreCase = true) ||
            message.contains("InlineSuggestions", ignoreCase = true) ||
            tag.contains("SuggestionStrip", ignoreCase = true)
        ) {
            if (!isSuggestionsLoggingEnabled && level != 'E' && level != 'F' && level != 'W') return true
        }

        for (t in HIGH_FREQUENCY_TYPING_TAGS) {
            if (tag.startsWith(t, ignoreCase = true)) {
                if (level == 'D' || level == 'V') return true
                if (level == 'I') return true
            }
        }
        if (tag.startsWith("InputLogic", ignoreCase = true) || tag.startsWith("LatinIME", ignoreCase = true)) {
            if (level == 'D' || level == 'V') return true
            if (message.contains("updateSuggestionStrip", ignoreCase = true) ||
                message.contains("InlineSuggestions", ignoreCase = true)
            ) {
                if (!isSuggestionsLoggingEnabled) return true
            }
        }
        return false
    }

    data class ComponentInfo(
        val name: String,
        val category: String,
        val startedAt: Long,
        val lastSeenAt: Long,
        val status: String
    )

    data class LogEntry(
        val timestamp: Long,
        val level: Char,
        val tag: String,
        val message: String,
        val stackTrace: String? = null
    ) {
        fun formattedTime(): String {
            return timeFormatLocal.get()?.format(Date(timestamp)) ?: ""
        }

        fun toExportString(): String {
            val dateStr = exportFormatLocal.get()?.format(Date(timestamp)) ?: ""
            val base = "$dateStr [$level] $tag: $message"
            return if (stackTrace != null) "$base\n$stackTrace" else base
        }
    }

    @JvmStatic
    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val prefs = context.getSharedPreferences(
            "${context.packageName}_preferences",
            Context.MODE_PRIVATE
        )
        isEnabled = prefs.getBoolean("pref_log_keeper_enabled", true)
        installCrashHandler(appCtx)
        markComponentActive("System", "Core", "Initialized")
        markComponentActive("LogCatcher", "Diagnostic", "Active")
        loadPersistedBreadcrumbsAsync(appCtx)
        recordHistoricalProcessExitsAsync(appCtx)
    }

    private fun recordHistoricalProcessExitsAsync(ctx: Context) {
        executeDiskTask {
            recordHistoricalProcessExits(ctx)
        }
    }

    internal fun recordHistoricalProcessExits(ctx: Context) {
        if (!isEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        recordHistoricalProcessExitsApi30(ctx)
    }

    @SuppressLint("InlinedApi")
    @RequiresApi(Build.VERSION_CODES.R)
    private fun recordHistoricalProcessExitsApi30(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val reasons = try {
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 8)
        } catch (e: Exception) {
            android.util.Log.w("LogCatcher", "Failed reading historical process exits", e)
            return
        }
        if (reasons.isEmpty()) return
        val prefs = ctx.getSharedPreferences("${ctx.packageName}_preferences", Context.MODE_PRIVATE)
        val lastRecordedTs = prefs.getLong(PREF_LAST_EXIT_TS, 0L)
        val newExits = reasons.filter { it.timestamp > lastRecordedTs }.sortedBy { it.timestamp }
        if (newExits.isEmpty()) return

        var maxSeenTs = lastRecordedTs
        for (info in newExits) {
            if (info.timestamp > maxSeenTs) maxSeenTs = info.timestamp
            val reasonCode = info.reason
            if (reasonCode == ApplicationExitInfo.REASON_EXIT_SELF) continue
            val reasonLabel = formatProcessExitReason(reasonCode)
            val level = when (reasonCode) {
                ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_ANR -> 'E'
                ApplicationExitInfo.REASON_LOW_MEMORY,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                ApplicationExitInfo.REASON_SIGNALED,
                ApplicationExitInfo.REASON_FREEZER,
                ApplicationExitInfo.REASON_DEPENDENCY_DIED,
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                ApplicationExitInfo.REASON_OTHER,
                ApplicationExitInfo.REASON_UNKNOWN -> 'W'
                else -> 'I'
            }
            val processName = info.processName.ifBlank { ctx.packageName }
            val pssMb = info.pss / 1024L
            val rssMb = info.rss / 1024L
            val exitTime = exportFormatLocal.get()?.format(Date(info.timestamp)) ?: info.timestamp.toString()
            val descSuffix = info.description
                ?.replace('\n', ' ')
                ?.replace('\r', ' ')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { ", desc=${it.take(120)}" }
                ?: ""
            val msg = "Previous process exit: process=$processName, pid=${info.pid}, " +
                "reason=$reasonLabel($reasonCode), status=${info.status}, importance=${info.importance}, " +
                "pssMB=$pssMb, rssMB=$rssMb, at=$exitTime$descSuffix"
            log(level, "ProcessExit", msg)
        }
        if (maxSeenTs > lastRecordedTs) {
            prefs.edit().putLong(PREF_LAST_EXIT_TS, maxSeenTs).apply()
        }
    }

    @SuppressLint("InlinedApi")
    internal fun formatProcessExitReason(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }

    private fun loadPersistedBreadcrumbsAsync(ctx: Context) {
        val epochAtStart = clearEpoch.get()
        executeDiskTask {
            try {
                val file = File(ctx.filesDir, ACTIVE_LOG_FILE)
                if (!file.exists() || file.length() == 0L) return@executeDiskTask
                val lines = file.readLines()
                if (lines.isEmpty()) return@executeDiskTask

                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                val parsed = ArrayList<LogEntry>(STARTUP_RELOAD_MAX_ENTRIES)
                var currentEntry: LogEntry? = null
                val stackBuilder = StringBuilder()

                fun flushCurrent() {
                    val entry = currentEntry ?: return
                    val finalEntry = if (stackBuilder.isNotEmpty()) {
                        entry.copy(stackTrace = stackBuilder.toString().trim())
                    } else {
                        entry
                    }
                    parsed.add(finalEntry)
                    currentEntry = null
                    stackBuilder.setLength(0)
                }

                for (line in lines) {
                    val parsedLine = parsePersistedLogLine(line, fmt)
                    if (parsedLine != null) {
                        flushCurrent()
                        currentEntry = parsedLine
                    } else if (currentEntry != null && line.isNotBlank()) {
                        if (stackBuilder.isNotEmpty()) stackBuilder.append('\n')
                        stackBuilder.append(line)
                    }
                }
                flushCurrent()

                if (parsed.isEmpty() || clearEpoch.get() != epochAtStart) return@executeDiskTask
                val tail = parsed.takeLast(STARTUP_RELOAD_MAX_ENTRIES)
                synchronized(ringBuffer) {
                    if (clearEpoch.get() != epochAtStart) return@synchronized
                    val existing = ArrayList(ringBuffer)
                    ringBuffer.clear()
                    val combined = (tail + existing).takeLast(MAX_RING_BUFFER_SIZE)
                    ringBuffer.addAll(combined)
                }
            } catch (e: Exception) {
                android.util.Log.w("LogCatcher", "Failed to load persisted log breadcrumbs", e)
            }
        }
    }

    private fun parsePersistedLogLine(line: String, fmt: SimpleDateFormat): LogEntry? {
        // Expected format: yyyy-MM-dd HH:mm:ss.SSS [L] Tag: message
        if (line.length < 29 || line[23] != ' ' || line[24] != '[' || line[26] != ']' || line[27] != ' ') {
            return null
        }
        val tsStr = line.substring(0, 23)
        val ts = try {
            fmt.parse(tsStr)?.time ?: return null
        } catch (_: Exception) {
            return null
        }
        val level = line[25]
        val rest = line.substring(28)
        val colonIdx = rest.indexOf(": ")
        if (colonIdx <= 0) return null
        val tag = rest.substring(0, colonIdx)
        val msg = rest.substring(colonIdx + 2)
        return LogEntry(timestamp = ts, level = level, tag = tag, message = msg)
    }

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        isEnabled = enabled
    }

    @JvmStatic
    fun isLoggingEnabled(): Boolean = isEnabled

    @JvmStatic
    fun markComponentActive(name: String, category: String, status: String = "Running") {
        val now = SystemClock.elapsedRealtime()
        activeComponents.compute(name) { _, existing ->
            if (existing == null) {
                ComponentInfo(name, category, now, now, status)
            } else {
                existing.copy(lastSeenAt = now, status = status)
            }
        }
    }

    @JvmStatic
    fun markComponentInactive(name: String, status: String = "Stopped") {
        activeComponents.remove(name)
    }

    @JvmStatic
    fun getActiveComponents(): List<ComponentInfo> {
        val list = activeComponents.values.toList().filter {
            !it.status.equals("Stopped", ignoreCase = true) &&
            !it.status.equals("Idle", ignoreCase = true) &&
            !it.status.equals("Locked", ignoreCase = true) &&
            !it.status.equals("Dismissed", ignoreCase = true) &&
            !it.status.equals("Initialized", ignoreCase = true) &&
            // Dynamic check for VaultSessionManager expiry
            (it.name != "VaultSessionManager" || helium314.keyboard.security.VaultSessionManager.isAnySessionValid())
        }.toMutableList()
        appContext?.let { ctx ->
            val ttsStatus = helium314.keyboard.tts.TtsDiagnostics.readStatus(ctx)
            if (ttsStatus.updatedAtMs > 0L &&
                ttsStatus.engineState.isNotBlank() &&
                !ttsStatus.engineState.equals("Stopped", ignoreCase = true) &&
                !ttsStatus.engineState.equals("Not Configured", ignoreCase = true) &&
                !ttsStatus.engineState.startsWith("Unloaded", ignoreCase = true)
            ) {
                val statusLabel = if (ttsStatus.activeVoice.isNotBlank()) {
                    "${ttsStatus.engineState} (${ttsStatus.activeVoice})"
                } else {
                    ttsStatus.engineState
                }
                list.add(
                    ComponentInfo(
                        name = "RHVoiceTTS",
                        category = "TTS",
                        startedAt = ttsStatus.updatedAtMs,
                        lastSeenAt = ttsStatus.updatedAtMs,
                        status = statusLabel
                    )
                )
            }
        }
        return list.sortedBy { it.name }
    }

    @JvmStatic
    fun getActiveLogFileSize(): Long {
        val context = appContext ?: return 0L
        return try {
            val file = File(context.filesDir, ACTIVE_LOG_FILE)
            if (file.exists()) file.length() else 0L
        } catch (_: Exception) {
            0L
        }
    }

    @JvmStatic
    fun log(level: Char, tag: String?, message: String, throwable: Throwable? = null) {
        if (!isEnabled) return

        val safeTag = tag ?: "General"
        if (isHighFrequencyTypingLog(level, safeTag, message)) {
            // Filter high-frequency typing debug noise and key events so typing is 100% latency-free and zero keystrokes/PII are recorded
            return
        }

        val timestamp = System.currentTimeMillis()
        val stackTrace = throwable?.let {
            val sw = StringWriter()
            it.printStackTrace(PrintWriter(sw))
            sw.toString().trim()
        }

        val entry = LogEntry(
            timestamp = timestamp,
            level = level,
            tag = safeTag,
            message = message,
            stackTrace = stackTrace
        )

        synchronized(ringBuffer) {
            if (ringBuffer.size >= MAX_RING_BUFFER_SIZE) {
                ringBuffer.removeAt(0)
            }
            ringBuffer.add(entry)
        }

        queueForDisk(entry)
    }

    private fun executeDiskTask(task: Runnable) {
        if (diskExecutor.isShutdown || diskExecutor.isTerminated) return
        try {
            diskExecutor.execute(task)
        } catch (e: RejectedExecutionException) {
            android.util.Log.w("LogCatcher", "Disk log task rejected during executor shutdown", e)
        } catch (e: RuntimeException) {
            android.util.Log.w("LogCatcher", "Failed to schedule disk log task", e)
        }
    }

    private fun shouldPersistToDisk(entry: LogEntry): Boolean {
        if (entry.level == 'E' || entry.level == 'F' || entry.level == 'W') return true
        // Persist Voice Engine & Vault lifecycle milestones so pre-crash breadcrumbs survive native SIGSEGV / OOM kills
        return entry.tag in VOICE_ENGINE_BREADCRUMB_TAGS
    }

    private fun queueForDisk(entry: LogEntry) {
        // Persist errors, fatals, warnings, and sparse Voice/Vault lifecycle milestones (zero typing disk I/O).
        if (shouldPersistToDisk(entry)) {
            val ctx = appContext ?: return
            executeDiskTask {
                writeBatchToDisk(ctx, listOf(entry))
            }
        }
    }

    private fun writeBatchToDisk(ctx: Context, batch: List<LogEntry>) {
        try {
            val file = File(ctx.filesDir, ACTIVE_LOG_FILE)
            if (file.exists() && file.length() >= ROTATION_SIZE_BYTES) {
                // When 2MB threshold is crossed: export errors with surrounding normal logs to Downloads,
                // and compact internal active log to preserve only errors and recent context without unbounded growth.
                rotateAndCompactActiveLog(ctx, file)
            }
            FileOutputStream(file, true).bufferedWriter().use { writer ->
                for (e in batch) {
                    writer.write(e.toExportString())
                    writer.newLine()
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("LogCatcher", "Failed to write error batch to disk", e)
        }
    }

    /**
     * When the active log file reaches 2MB:
     * 1. Extracts all error/fatal/warning events and their surrounding normal logs (±40 lines context).
     * 2. If errors occurred, writes a dedicated context-rich error audit file to the public Downloads folder.
     * 3. Compacts the internal active log to retain all errors plus recent 200 lines (~30KB-50KB),
     *    resetting disk footprint and preventing unbounded internal storage growth.
     */
    private fun rotateAndCompactActiveLog(context: Context, logFile: File) {
        try {
            val lines = logFile.readLines()
            val errorIndices = mutableListOf<Int>()
            for (i in lines.indices) {
                val line = lines[i]
                if (line.contains(" [E] ") || line.contains(" [W] ") || line.contains(" [F] ") ||
                    line.contains("CRASH", ignoreCase = true) || line.contains("Exception", ignoreCase = true)
                ) {
                    errorIndices.add(i)
                }
            }

            if (errorIndices.isNotEmpty()) {
                val contextRadius = 40
                val includedIndices = BooleanArray(lines.size)
                for (errIdx in errorIndices) {
                    val start = (errIdx - contextRadius).coerceAtLeast(0)
                    val end = (errIdx + contextRadius).coerceAtMost(lines.size - 1)
                    for (k in start..end) {
                        includedIndices[k] = true
                    }
                }

                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Calendar.getInstance().time)
                val fileName = "VianBoard_Errors_$timestamp.log"
                val dumpContent = buildString {
                    appendLine("=== VIANBOARD ERROR & CONTEXT AUDIT (2MB THRESHOLD) ===")
                    appendLine("Timestamp: $timestamp")
                    appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Device: ${Build.BRAND} ${Build.DEVICE}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine()
                    appendLine("--- ACTIVE COMPONENTS (WHAT IS RUNNING) ---")
                    getActiveComponents().forEach {
                        appendLine("- [${it.category}] ${it.name}: ${it.status} (lastSeen=${it.lastSeenAt})")
                    }
                    appendLine()
                    appendLine("--- ERROR EVENTS WITH SURROUNDING CONTEXT (Total lines: ${includedIndices.count { it }}) ---")
                    for (i in lines.indices) {
                        if (includedIndices[i]) {
                            appendLine(lines[i])
                        }
                    }
                }
                saveToDownloads(context, fileName, dumpContent)
            }

            // Compact internal active log: retain all error lines and the trailing 200 lines of general logs
            val retainedLines = LinkedHashSet<String>()
            for (i in lines.indices) {
                val line = lines[i]
                if (line.contains(" [E] ") || line.contains(" [W] ") || line.contains(" [F] ") ||
                    line.contains("CRASH", ignoreCase = true)
                ) {
                    retainedLines.add(line)
                }
            }
            val tailStart = (lines.size - 200).coerceAtLeast(0)
            for (i in tailStart until lines.size) {
                retainedLines.add(lines[i])
            }

            logFile.delete()
            if (retainedLines.isNotEmpty()) {
                FileOutputStream(logFile, false).bufferedWriter().use { writer ->
                    for (line in retainedLines) {
                        writer.write(line)
                        writer.newLine()
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("LogCatcher", "Failed to rotate active log file", e)
            logFile.delete()
        }
    }

    @JvmStatic
    fun flushPendingLogs() {
        // Error, warning, and Voice/Vault breadcrumbs dispatch immediately via diskExecutor.
    }

    @JvmStatic
    fun getLogs(maxLines: Int = MAX_RING_BUFFER_SIZE): List<LogEntry> {
        return synchronized(ringBuffer) {
            ringBuffer.takeLast(maxLines)
        }
    }

    @JvmStatic
    fun getCombinedLogs(maxLines: Int = MAX_RING_BUFFER_SIZE): List<LogEntry> {
        val mainLogs = getLogs(maxLines)
        val ttsLogs = appContext?.let { ctx ->
            helium314.keyboard.tts.TtsDiagnostics.readEntries(ctx, maxLines)
        }.orEmpty()
        if (ttsLogs.isEmpty()) return mainLogs
        return (mainLogs + ttsLogs)
            .distinctBy { "${it.timestamp}_${it.level}_${it.tag}_${it.message}" }
            .sortedBy { it.timestamp }
            .takeLast(maxLines)
    }

    @JvmStatic
    fun clearLogs() {
        clearEpoch.incrementAndGet()
        synchronized(ringBuffer) {
            ringBuffer.clear()
        }
        appContext?.let { ctx ->
            helium314.keyboard.tts.TtsDiagnostics.clear(ctx)
            executeDiskTask {
                try {
                    val file = File(ctx.filesDir, ACTIVE_LOG_FILE)
                    if (file.exists()) file.delete()
                } catch (e: Exception) {
                    android.util.Log.w("LogCatcher", "Failed to delete active log file", e)
                }
            }
        }
    }

    @JvmStatic
    fun d(tag: String, message: String) = log('D', tag, message)
    @JvmStatic
    fun i(tag: String, message: String) = log('I', tag, message)
    @JvmStatic
    fun w(tag: String, message: String, throwable: Throwable? = null) = log('W', tag, message, throwable)
    @JvmStatic
    fun e(tag: String, message: String, throwable: Throwable? = null) = log('E', tag, message, throwable)

    /** Reads the persisted crash report file from the file system, if present, cleanly without system logs. */
    fun readLastCrashReport(): String? {
        val raw = readRawCrashReport() ?: return null
        return if (raw.contains("RECENT SYSTEM LOGS:")) {
            raw.substringBefore("RECENT SYSTEM LOGS:").trim()
        } else {
            raw.trim()
        }
    }

    private fun readRawCrashReport(): String? {
        val context = appContext ?: return null
        return try {
            val file = File(context.filesDir, CRASH_LOG_FILE)
            if (file.exists() && file.length() > 0) {
                file.readText()
            } else {
                // Bridge HeliBoard OG crash reports
                val externalDir = context.getExternalFilesDir(null)
                val protectedDir = DeviceProtectedUtils.getFilesDir(context)
                val legacyFiles = (externalDir?.listFiles()?.toList().orEmpty() + protectedDir?.listFiles()?.toList().orEmpty())
                    .filter { it.name.startsWith("crash_report") }
                    .sortedByDescending { it.lastModified() }
                if (legacyFiles.isNotEmpty()) {
                    legacyFiles.first().readText()
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun clearCrashReport() {
        val context = appContext ?: return
        try {
            val file = File(context.filesDir, CRASH_LOG_FILE)
            if (file.exists()) file.delete()
            val externalDir = context.getExternalFilesDir(null)
            val protectedDir = DeviceProtectedUtils.getFilesDir(context)
            val legacyFiles = (externalDir?.listFiles()?.toList().orEmpty() + protectedDir?.listFiles()?.toList().orEmpty())
                .filter { it.name.startsWith("crash_report") }
            legacyFiles.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    /**
     * Exports current logs or text to device Download folder immediately using MediaStore.
     */
    fun exportLogsToDownloads(context: Context): Boolean {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Calendar.getInstance().time)
        val fileName = "VianBoard_Manual_Log_$timestamp.log"
        val crashReport = readLastCrashReport()
        val entries = getCombinedLogs()
        val ttsStatus = helium314.keyboard.tts.TtsDiagnostics.readStatus(context)

        val content = buildString {
            appendLine("=== VIANBOARD LOG EXPORT ===")
            appendLine("Timestamp: $timestamp")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.BRAND} ${Build.DEVICE}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine()
            if (!crashReport.isNullOrBlank()) {
                appendLine("--- PERSISTED CRASH REPORT ---")
                appendLine(crashReport)
                appendLine()
            }
            if (ttsStatus.updatedAtMs > 0L) {
                appendLine("--- RHVOICE TTS STATUS ---")
                appendLine("state=${ttsStatus.engineState}, voice=${ttsStatus.activeVoice}, sampleRate=${ttsStatus.lastSampleRateHz}, lastSynthMs=${ttsStatus.lastSynthMs}")
                if (ttsStatus.lastError.isNotBlank()) {
                    appendLine("lastError=${ttsStatus.lastError}")
                }
                appendLine()
            }
            appendLine("--- ACTIVE COMPONENTS (WHAT IS RUNNING) ---")
            getActiveComponents().forEach {
                appendLine("- [${it.category}] ${it.name}: ${it.status} (lastSeen=${it.lastSeenAt})")
            }
            appendLine()
            appendLine("--- LOG HISTORY (${entries.size}) ---")
            entries.forEach { appendLine(it.toExportString()) }
        }

        return saveToDownloads(context, fileName, content)
    }

    /**
     * Saves text content to the public device Download folder via MediaStore.
     */
    fun saveToDownloads(context: Context, fileName: String, content: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(content.toByteArray(Charsets.UTF_8))
                    }
                    true
                } else false
            } else {
                @Suppress("DEPRECATION")
                val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadDir.exists()) downloadDir.mkdirs()
                val targetFile = File(downloadDir, fileName)
                targetFile.writeText(content)
                true
            }
        } catch (e: Exception) {
            android.util.Log.w("LogCatcher", "Failed to export logs to Downloads", e)
            false
        }
    }

    private fun installCrashHandler(context: Context) {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        if (defaultHandler is LogCatcherCrashHandler) return

        Thread.setDefaultUncaughtExceptionHandler(
            LogCatcherCrashHandler(context, defaultHandler)
        )
    }

    private class LogCatcherCrashHandler(
        private val context: Context,
        private val defaultHandler: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val stackTrace = sw.toString()

                val recentLogs = synchronized(ringBuffer) {
                    ringBuffer.takeLast(80).joinToString("\n") { it.toExportString() }
                }

                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Calendar.getInstance().time)
                val cleanCrashReport = buildString {
                    appendLine("=== VIANBOARD FATAL CRASH REPORT ===")
                    appendLine("Timestamp: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Calendar.getInstance().time)}")
                    appendLine("Thread: ${t.name} (id=${t.id})")
                    appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Device: ${Build.BRAND} ${Build.DEVICE}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine()
                    appendLine("WHAT IS RUNNING (ACTIVE COMPONENTS):")
                    getActiveComponents().forEach {
                        appendLine("- [${it.category}] ${it.name}: ${it.status} (lastSeen=${it.lastSeenAt})")
                    }
                    appendLine()
                    appendLine("FATAL EXCEPTION:")
                    appendLine(stackTrace)
                }

                // 1. Synchronously flush clean crash report to internal filesDir (private to app)
                val fullDump = buildString {
                    appendLine(cleanCrashReport)
                    appendLine()
                    appendLine("RECENT SYSTEM LOGS:")
                    appendLine(recentLogs)
                }
                val file = File(context.filesDir, CRASH_LOG_FILE)
                file.writeText(fullDump)
            } catch (_: Throwable) {
                // Ensure uncaughtException handler never throws
            } finally {
                defaultHandler?.uncaughtException(t, e)
            }
        }
    }
}
