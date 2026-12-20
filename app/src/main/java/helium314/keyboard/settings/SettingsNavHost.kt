// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.app.Activity
import android.net.Uri
import android.view.WindowManager
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import helium314.keyboard.security.VaultSessionManager
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.settings.SettingsSubtype.Companion.toSettingsSubtype
import helium314.keyboard.latin.settings.getTransitionAnimationScale
import helium314.keyboard.settings.screens.AboutScreen
import helium314.keyboard.settings.screens.AudioSettingsScreen
import helium314.keyboard.settings.screens.AdvancedSettingsScreen
import helium314.keyboard.settings.screens.AppearanceScreen
import helium314.keyboard.settings.screens.BackupRestoreScreen
import helium314.keyboard.settings.screens.ColorsScreen
import helium314.keyboard.settings.screens.DebugScreen
import helium314.keyboard.settings.screens.DictionaryScreen
import helium314.keyboard.settings.screens.GestureTypingScreen
import helium314.keyboard.settings.screens.LanguageScreen
import helium314.keyboard.settings.screens.MainSettingsScreen
import helium314.keyboard.settings.screens.PersonalDictionariesScreen
import helium314.keyboard.settings.screens.PersonalDictionaryScreen
import helium314.keyboard.settings.screens.PreferencesScreen
import helium314.keyboard.settings.screens.PatternLockSettingsScreen
import helium314.keyboard.settings.screens.PrivacyVaultScreen
import helium314.keyboard.settings.screens.SecondaryLayoutScreen
import helium314.keyboard.settings.screens.SecurityScreen
import helium314.keyboard.settings.screens.SecurityVaultScreen
import helium314.keyboard.settings.screens.UnlockMethodsScreen
import helium314.keyboard.settings.screens.KdbxEntriesScreen
import helium314.keyboard.settings.screens.KdbxEntryEditorScreen
import helium314.keyboard.settings.screens.SubtypeScreen
import helium314.keyboard.settings.screens.TextCorrectionScreen
import helium314.keyboard.settings.screens.TextToSpeechScreen
import helium314.keyboard.settings.screens.ToolbarScreen
import helium314.keyboard.settings.screens.VoiceAdvancedSettingsScreen
import helium314.keyboard.settings.screens.VoiceInputScreen
import helium314.keyboard.settings.screens.WordEngineScreen
import helium314.keyboard.settings.screens.gesturedata.GestureDataScreen
import helium314.keyboard.settings.screens.gesturedata.ReviewScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@Composable
fun SettingsNavHost(
    onClickBack: () -> Unit,
    startDestination: String? = null,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val activity = context as? Activity
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val target = SettingsDestination.navTarget.collectAsState()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: startDestination ?: SettingsDestination.Settings
    val settingsActivity = activity as? SettingsActivity
    val prefChangeTick by settingsActivity?.prefChanged?.collectAsState() ?: remember { mutableIntStateOf(0) }
    val blockScreenshots = remember(prefChangeTick, context) {
        VaultSessionManager.isBlockScreenshotsEnabled(context)
    }
    val shouldSecureWindow = blockScreenshots && isSecurityDestinationRoute(currentRoute)

    LaunchedEffect(activity, shouldSecureWindow) {
        val window = activity?.window ?: return@LaunchedEffect
        if (shouldSecureWindow) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    DisposableEffect(activity) {
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    // duration does not change when system setting changes, but that's rare enough to not care
    val duration = (250 * getTransitionAnimationScale(context)).toInt()
    val animation = tween<IntOffset>(durationMillis = duration)

    fun goBack() {
        if (!navController.popBackStack()) onClickBack()
    }

    NavHost(
        navController = navController,
        startDestination = startDestination ?: SettingsDestination.Settings,
        enterTransition = { slideInHorizontally(initialOffsetX = { +it * dir }, animationSpec = animation) },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -it * dir }, animationSpec = animation) },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it * dir }, animationSpec = animation) },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { +it * dir }, animationSpec = animation) }
    ) {
        composable(SettingsDestination.Settings) {
            MainSettingsScreen(
                onClickAppearance = { navController.navigate(SettingsDestination.Appearance) },
                onClickWordEngine = { navController.navigate(SettingsDestination.WordEngine) },
                onClickSecurity = { navController.navigate(SettingsDestination.Security) },
                onClickAudio = { navController.navigate(SettingsDestination.Audio) },
                onClickAdvanced = { navController.navigate(SettingsDestination.Advanced) },
                onClickBack = ::goBack,
            )
        }
        composable(SettingsDestination.Audio) {
            AudioSettingsScreen(
                onClickVoiceInput = { navController.navigate(SettingsDestination.VoiceInput) },
                onClickTextToSpeech = { navController.navigate(SettingsDestination.TextToSpeech) },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.TextToSpeech) {
            TextToSpeechScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.VoiceInput) {
            VoiceInputScreen(
                onClickBack = ::goBack,
                onClickAdvanced = { navController.navigate(SettingsDestination.VoiceAdvanced) }
            )
        }
        composable(SettingsDestination.VoiceAdvanced) {
            VoiceAdvancedSettingsScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Security) {
            SecurityScreen(
                onClickUnlockMethods = { navController.navigate(SettingsDestination.UnlockMethods) },
                onClickPrivacyVault = { navController.navigate(SettingsDestination.PrivacyVault) },
                onClickSecurityVault = { navController.navigate(SettingsDestination.SecurityVault) },
                onClickKdbxEntries = { navController.navigate(SettingsDestination.KdbxEntries) },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.UnlockMethods) {
            UnlockMethodsScreen(
                onClickPatternLock = { navController.navigate(SettingsDestination.PatternLock) },
                onClickSecurityPatternLock = { navController.navigate(SettingsDestination.SecurityPatternLock) },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.PatternLock) {
            PatternLockSettingsScreen(onClickBack = ::goBack, forSecurityVault = false)
        }
        composable(SettingsDestination.SecurityPatternLock) {
            PatternLockSettingsScreen(onClickBack = ::goBack, forSecurityVault = true)
        }
        composable(SettingsDestination.PrivacyVault) {
            PrivacyVaultScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.SecurityVault) {
            SecurityVaultScreen(
                onClickBrowseEntries = { navController.navigate(SettingsDestination.KdbxEntries) },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.KdbxEntries) {
            KdbxEntriesScreen(
                onClickAddEntry = { groupUuid ->
                    val route = if (groupUuid.isNullOrBlank()) {
                        SettingsDestination.KdbxEntryEditor
                    } else {
                        "${SettingsDestination.KdbxEntryEditor}?groupUuid=${Uri.encode(groupUuid)}"
                    }
                    navController.navigate(route)
                },
                onClickEditEntry = { uuid ->
                    navController.navigate("${SettingsDestination.KdbxEntryEditor}?uuid=${Uri.encode(uuid)}")
                },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.KdbxEntryEditor) {
            KdbxEntryEditorScreen(
                entryUuid = null,
                initialGroupUuid = null,
                onClickBack = ::goBack
            )
        }
        composable(
            route = "${SettingsDestination.KdbxEntryEditor}?uuid={uuid}&groupUuid={groupUuid}",
            arguments = listOf(
                navArgument("uuid") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("groupUuid") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            KdbxEntryEditorScreen(
                entryUuid = backStackEntry.arguments?.getString("uuid"),
                initialGroupUuid = backStackEntry.arguments?.getString("groupUuid"),
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.WordEngine) {
            WordEngineScreen(
                onClickTextCorrection = { navController.navigate(SettingsDestination.TextCorrection) },
                onClickDictionaries = { navController.navigate(SettingsDestination.Dictionaries) },
                onClickGestureTyping = { navController.navigate(SettingsDestination.GestureTyping) },
                onClickBack = ::goBack,
            )
        }
        composable(SettingsDestination.About) {
            AboutScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.TextCorrection) {
            TextCorrectionScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Preferences) {
            PreferencesScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Toolbar) {
            ToolbarScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.GestureTyping) {
            GestureTypingScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.DataGathering) {
            GestureDataScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.DataReview) {
            ReviewScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Advanced) {
            AdvancedSettingsScreen(
                onClickBackupRestore = { navController.navigate(SettingsDestination.BackupRestore) },
                onClickAbout = { navController.navigate(SettingsDestination.About) },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.BackupRestore) {
            BackupRestoreScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Debug) {
            DebugScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Appearance) {
            AppearanceScreen(
                onClickToolbar = { navController.navigate(SettingsDestination.Toolbar) },
                onClickBack = ::goBack
            )
        }
        composable(SettingsDestination.PersonalDictionary + "{locale}") {
            val locale = it.arguments?.getString("locale")?.takeIf { loc -> loc.isNotBlank() }?.constructLocale()
            PersonalDictionaryScreen(
                onClickBack = ::goBack,
                locale = locale
            )
        }
        composable(SettingsDestination.PersonalDictionaries) {
            PersonalDictionariesScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Languages) {
            LanguageScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Dictionaries) {
            DictionaryScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Layouts) {
            SecondaryLayoutScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Colors + "{theme}") {
            ColorsScreen(isNight = false, theme = it.arguments?.getString("theme"), onClickBack = ::goBack)
        }
        composable(SettingsDestination.ColorsNight + "{theme}") {
            ColorsScreen(isNight = true, theme = it.arguments?.getString("theme"), onClickBack = ::goBack)
        }
        composable(SettingsDestination.Subtype + "{subtype}") {
            SubtypeScreen(initialSubtype = it.arguments?.getString("subtype")!!.toSettingsSubtype(), onClickBack = ::goBack)
        }
    }
    if (target.value != SettingsDestination.Settings/* && target.value != navController.currentBackStackEntry?.destination?.route*/)
        navController.navigate(route = target.value)
}

object SettingsDestination {
    const val Settings = "settings"
    const val About = "about"
    const val TextCorrection = "text_correction"
    const val WordEngine = "word_engine"
    const val Audio = "audio"
    const val VoiceInput = "voice_input"
    const val VoiceAdvanced = "voice_advanced"
    const val TextToSpeech = "text_to_speech"
    const val BackupRestore = "backup_restore"
    const val Preferences = "preferences"
    const val Toolbar = "toolbar"
    const val GestureTyping = "gesture_typing"
    const val DataGathering = "data_gathering" // remove when data gathering phase is done (end of 2026 latest)
    const val DataReview = "data_review" // remove when data gathering phase is done (end of 2026 latest)
    const val Advanced = "advanced"
    const val Debug = "debug"
    const val Security = "security"
    const val UnlockMethods = "unlock_methods"
    const val PatternLock = "pattern_lock"
    const val SecurityPatternLock = "security_pattern_lock"
    const val PrivacyVault = "privacy_vault"
    const val SecurityVault = "security_vault"
    const val KdbxEntries = "kdbx_entries"
    const val KdbxEntryEditor = "kdbx_entry_editor"
    const val Appearance = "appearance"
    const val Colors = "colors/"
    const val ColorsNight = "colors_night/"
    const val PersonalDictionaries = "personal_dictionaries"
    const val PersonalDictionary = "personal_dictionary/"
    const val Languages = "languages"
    const val Subtype = "subtype/"
    const val Layouts = "layouts"
    const val Dictionaries = "dictionaries"
    val navTarget = MutableStateFlow(Settings)

    private val navScope = CoroutineScope(Dispatchers.Default)
    fun navigateTo(target: String) {
        if (navTarget.value == target) {
            // triggers recompose twice, but that's ok as it's a rare event
            navTarget.value = Settings
            navScope.launch { delay(10); navTarget.value = target }
        } else
            navTarget.value = target
        navScope.launch { delay(50); navTarget.value = Settings }
    }
}

internal fun isSecurityDestinationRoute(route: String?): Boolean {
    if (route.isNullOrBlank()) return false
    if (route == SettingsDestination.Security ||
        route == SettingsDestination.UnlockMethods ||
        route == SettingsDestination.PatternLock ||
        route == SettingsDestination.SecurityPatternLock ||
        route == SettingsDestination.PrivacyVault ||
        route == SettingsDestination.SecurityVault ||
        route == SettingsDestination.KdbxEntries ||
        route == SettingsDestination.KdbxEntryEditor
    ) {
        return true
    }
    return route.startsWith(SettingsDestination.KdbxEntryEditor + "?")
}
