// SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
package helium314.keyboard.latin

import android.app.Application
import android.os.Build
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.upgradeToolbarPrefs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        appInstance = this
        val processName = currentProcessName(this)
        if (isAutofillWorkerProcessName(processName, packageName)) {
            helium314.keyboard.latin.utils.LogCatcher.init(this)
            android.util.Log.i("App", "Initialized lightweight :autofill provider process")
            return
        }
        if (!shouldInitializeKeyboardStack(processName, packageName)) {
            val workerName = if (isTtsWorkerProcessName(processName, packageName)) ":tts" else ":voice"
            android.util.Log.i("App", "Initialized lightweight $workerName worker process")
            return
        }
        helium314.keyboard.latin.utils.LogCatcher.init(this)
        DebugFlags.init(this)
        FoldableUtils.init(this)
        Settings.init(this)
        SubtypeSettings.init(this)

        val startupExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Log.w("startup", "Uncaught exception in background startup work", throwable)
            helium314.keyboard.latin.utils.LogCatcher.w("startup", "Uncaught exception in background startup work", throwable)
        }
        val scope = CoroutineScope(Dispatchers.Default + startupExceptionHandler)
        scope.launch { // do some uncritical work in background for faster startup
            runCatching { LayoutUtilsCustom.removeMissingLayouts(this@App) }
                .onFailure { Log.w("startup", "Failed to remove missing layouts", it) }
            runCatching {
                val packageInfo = packageManager.getPackageInfo(packageName, 0)
                @Suppress("DEPRECATION")
                Log.i(
                    "startup",
                    "Starting " + applicationInfo.processName + " version " + packageInfo.versionName +
                        " (" + packageInfo.versionCode + ") on Android " + Build.VERSION.RELEASE +
                        " (SDK " + Build.VERSION.SDK_INT + ")"
                )
            }.onFailure {
                Log.w("startup", "Failed to log package startup info", it)
            }
        }

        RichInputMethodManager.init(this)
        checkVersionUpgrade(this)
        if (BuildConfig.DEBUG) // do this on every debug apk start because we may work on adding a new toolbar key
            upgradeToolbarPrefs(prefs())
        transferOldPinnedClips(this) // todo: remove in a few months, maybe end 2026
        Defaults.initDynamicDefaults(this)
    }

    companion object {
        // used so JniUtils can access application once
        private var app: App? = null
        private var appInstance: App? = null
        fun getInstance(): App? = appInstance
        fun getApp(): App? {
            val application = app
            app = null
            return application
        }

        @JvmStatic
        fun currentProcessName(context: android.content.Context): String? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val name = getProcessName()
                if (!name.isNullOrBlank()) return name
            }
            return runCatching {
                java.io.File("/proc/self/cmdline").readText()
                    .substringBefore('\u0000')
                    .trim()
                    .takeIf { it.isNotEmpty() }
            }.getOrNull() ?: runCatching {
                val pid = android.os.Process.myPid()
                val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
            }.getOrNull()
        }

        @JvmStatic
        fun isVoiceWorkerProcess(context: android.content.Context): Boolean {
            return isVoiceWorkerProcessName(currentProcessName(context), context.packageName)
        }

        @JvmStatic
        internal fun isVoiceWorkerProcessName(processName: String?, packageName: String? = null): Boolean {
            if (processName.isNullOrBlank()) return false
            if (!packageName.isNullOrBlank() && processName == "$packageName:voice") return true
            return processName.endsWith(":voice")
        }

        // Detection helper only. The :tts startup lifecycle remains unchanged in this RHVoice repair.
        @JvmStatic
        fun isTtsWorkerProcess(context: android.content.Context): Boolean {
            return isTtsWorkerProcessName(currentProcessName(context), context.packageName)
        }

        @JvmStatic
        internal fun isTtsWorkerProcessName(processName: String?, packageName: String? = null): Boolean {
            if (processName.isNullOrBlank()) return false
            if (!packageName.isNullOrBlank() && processName == "$packageName:tts") return true
            return processName.endsWith(":tts")
        }

        @JvmStatic
        internal fun isAutofillWorkerProcessName(processName: String?, packageName: String? = null): Boolean {
            if (processName.isNullOrBlank()) return false
            if (!packageName.isNullOrBlank() && processName == "$packageName:autofill") return true
            return processName.endsWith(":autofill")
        }

        /**
         * Only the main application process may initialize the keyboard startup stack.
         * Worker processes must stay lightweight and initialize their own dependencies.
         */
        @JvmStatic
        internal fun shouldInitializeKeyboardStack(processName: String?, packageName: String? = null): Boolean {
            return !isVoiceWorkerProcessName(processName, packageName) &&
                !isTtsWorkerProcessName(processName, packageName) &&
                !isAutofillWorkerProcessName(processName, packageName)
        }
    }
}
