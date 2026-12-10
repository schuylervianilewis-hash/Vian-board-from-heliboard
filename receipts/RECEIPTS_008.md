# Receipts Log 008

### Receipt 008-01
- **Timestamp**: 2026-11-17T01:52:00-08:00
- **Requested**:
  - Audit and fill R8/ProGuard and resource-shrinking gaps (`app/proguard-rules.pro`, dynamic resources), then fix the `JNI_OnLoad` `UnsatisfiedLinkError` regression where `libjni_latinime.so` failed to register natives in `minifiedDebug`, breaking dictionary/prediction while Privacy Vault pills kept working.
- **Exact files touched**:
  - `app/proguard-rules.pro`
  - `app/src/main/res/raw/keep.xml`
  - `app/src/main/res/values/strings.xml`
  - `.github/workflows/build-apk.yml` (extend the existing focused unit-test step to execute the new Autofill and lockout tests)
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md` (new; `RECEIPTS_007.md` closed at 456 lines under the 500-line cap)
- **What was actually done**:
  1. Updated `app/proguard-rules.pro`:
     - Kept `WordInputEventForPersonalization` (`{ *; }`) for JNI `GetFieldID` access in `com_android_inputmethod_latin_BinaryDictionary.cpp`.
     - Used `-keepclasseswithmembers,includedescriptorclasses class * { native <methods>; }` (fixing an intermediate `-keepclasseswithmembernames` regression that allowed R8 shrinking to strip 8 uncalled `native` methods from `BinaryDictionary` and `BinaryDictionaryUtils`, causing `JNI_OnLoad` `RegisterNatives` to fail on device).
     - Added explicit `$Companion` `serializer(...)`, `KeyTypeSerializer`, and defensive `enum` `values()`/`valueOf(String)` keep rules under `helium314.keyboard.**`.
  2. Added `app/src/main/res/raw/keep.xml` (`tools:shrinkMode="safe"`) to protect dynamically resolved string prefixes (`layout_*`, `theme_name_*`, `label_*`, `popup_keys_*`, `toolbar_mode_*`, `subtype_*`) and `@drawable/sym_keyboard_*` icons.
  3. Fixed the `tools:keep` typo on `layout_functional_keys_khipro` in `app/src/main/res/values/strings.xml:579`.
  4. Verified R8 mapping/seeds/usage outputs (`app/build/outputs/mapping/minifiedDebug/`) confirming `31/31` C++ `RegisterNatives` methods retained in `seeds.txt` and `0` stripped in `usage.txt`.
- **How it was verified**: Local Gradle R8/lint/unit verification only (`gradle :app:assembleMinifiedDebug :app:minifyReleaseWithR8 :app:lintVitalMinifiedDebug :app:lintVitalRelease --no-daemon` succeeded; `seeds.txt`/`usage.txt`/`resources.txt` verified; `gradle :app:assembleDebug :app:testDebugUnitTest --tests ... --no-daemon` passed 22/22 across `VaultLockoutTest` [7], `BackupCryptoTest` [5], `InputTest` [6], `SubtypeTest` [2], `LiteDictionaryDropTest` [1], `KdbxAttachmentTest` [1] with 0 failures/errors/skipped). `compile_applet` hit a 504 gateway timeout earlier in the session; physical device testing with a newly synced CI APK has not yet run.
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Sync `app/proguard-rules.pro`, `app/src/main/res/raw/keep.xml`, and `app/src/main/res/values/strings.xml` to GitHub and re-run the GitHub Actions APK pipeline so the `minifiedDebug` APK includes all 31 kept `native` methods, then verify predictions/autocorrect on device. Also previously flagged workspace security cleanup items (`/debug.keystore`, `/debug.keystore.base64`, `/.build-outputs/app-debug.apk`, and `signingConfigs` fallback literals in `app/build.gradle.kts`) remain untouched per surgical-edit scope.

### Receipt 008-02
- **Timestamp**: 2026-11-17T11:53:30-08:00
- **Requested**:
  - Enhance Voice Input Word Improvement so spaced/punctuated spoken letters (e.g. `"s k p"`) reliably become target words (`"skp"`), and implement a Desktop-Shortcuts-style 5-slot customizable Voice Actions system (with CRUD for choices, symbol-only toggles in a new row directly above the bottom 4 buttons in the voice modal, and editable triggers in Settings) defaulting to Next Line (`↵`, ON), Brackets (`( )`, ON), Star (`*`, OFF), Multiply (`×` -> `2x`, ON), and Spoken Numbers (`123`, ON).
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/latin/settings/Settings.java`
  - `app/src/main/java/helium314/keyboard/latin/settings/Defaults.kt`
  - `app/src/main/java/helium314/keyboard/latin/database/VoiceReplacementDao.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceActionCatalog.kt` (new)
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceActionProcessor.kt` (new)
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputService.kt`
  - `app/src/main/res/layout/voice_input_view.xml`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputView.kt`
  - `app/src/main/java/helium314/keyboard/settings/dialogs/VoiceActionsCustomizerDialog.kt` (new)
  - `app/src/main/java/helium314/keyboard/settings/screens/VoiceInputScreen.kt`
  - `app/src/main/res/values/strings.xml`
  - `app/src/test/java/helium314/keyboard/latin/voice/VoiceActionsTest.kt` (new)
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was actually done**:
  1. Upgraded `VoiceReplacementDao` (`applyReplacementsWithMask`) to sort rules longest-first, match multi-word whole-word phrases across optional Whisper punctuation/hyphens (`[,\.\-\s]+`), handle literal `$`/`\` safely without regex backreference crashes, and track replaced character spans in a `BooleanArray` mask so downstream Voice Actions do not overwrite custom Word Improvement outputs.
  2. Added `VoiceActionCatalog` (`Settings.PREF_VOICE_ACTIONS_CONFIG` JSON via `org.json`), defaulting to 5 slotted actions (`↵` Next Line [ON], `( )` Brackets [ON], `*` Star [OFF], `×` Multiply [ON], `123` Spoken Numbers [ON]) with custom `CUSTOM_SYMBOL` (Word/Tight/Attach-Left/Newline spacing) and `CUSTOM_WRAPPER` CRUD and strict `MAX_MODAL_SLOTS = 5` enforcement.
  3. Implemented `VoiceActionProcessor` and wired it into `VoiceInputService` (preview & final) to run Word Improvement followed by active slotted Voice Actions in deterministic order (Spoken Numbers -> Multiply `<n>x` -> Star -> Custom Symbols -> Brackets/Wrappers -> Next Line with pause-punctuation cleanup).
  4. Added `voice_actions_row` directly above `bottom_row_keyboard` in `voice_input_view.xml`, rendered the 5 symbol-only live toggle buttons in `VoiceInputView`, displayed ` ↵ ` visually in preview/streaming views for `\n`, and bumped `VoiceInputView.onMeasure()` compact height clamp to `175dp..195dp`.
  5. Added the `VoiceActionsSection` preview strip and `VoiceActionsCustomizerDialog` (drag-to-reorder, search, 5-slot cap, Create/Edit/Delete CRUD, Default reset) in `VoiceInputScreen`.
- **How it was verified**: Local Gradle builds and Robolectric/JVM unit tests (`gradle :app:assembleDebug`, `gradle :app:assembleMinifiedDebug` including `minifyMinifiedDebugWithR8` and `lintVitalMinifiedDebug`, `gradle :app:compileDebugKotlin`, and `VoiceActionsTest` [10/10 passed] alongside `InputTest`, `SubtypeTest`, `VaultLockoutTest`, `BackupCryptoTest`). Live microphone Whisper inference and modal UI layout have not yet been tested on a physical device.
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Verify Voice modal layout/sizing, live tap toggles, and Whisper spoken dictation on a physical device once exported/built via GitHub Actions.

### Receipt 008-03
- **Timestamp**: 2026-11-18T00:42:30-08:00
- **Requested**:
  - Implement all 5 finalized stabilization pillars: (1) Voice modal stability (`×`/`ABC` dismiss only; Space/Delete/Enter pause mic without closing), crisp ON/OFF pill contrast, full-width horizontal equalizer animation, greedy Whisper default (`1200ms`/96k rolling window) & gain-normalized VAD/RMS; (2) Desktop Shortcuts bottom system navigation bar inset clearance; (3) Privacy Vault backup/restore preserving unlock config + patterns without gibberish ciphertext import; (4) `applicationId = "shura.keyboard"` and `versionName = "1beta"`; (5) Locked HeliBoard 4.1–4.3 low-risk imports and normal-typing hide diagnostics/guards.
- **Exact files touched**:
  - `app/build.gradle.kts`
  - `app/src/main/java/helium314/keyboard/latin/settings/Defaults.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/EnergyVad.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/AudioRecordPipeline.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputService.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoicePulseView.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputView.kt`
  - `app/src/main/java/helium314/keyboard/keyboard/KeyboardSwitcher.java`
  - `app/src/main/java/helium314/keyboard/latin/LatinIME.java`
  - `app/src/main/java/helium314/keyboard/keyboard/desktop/DesktopShortcutsView.kt`
  - `app/src/main/java/helium314/keyboard/settings/backup/BackupManifest.kt`
  - `app/src/main/java/helium314/keyboard/settings/backup/ModularBackupEngine.kt`
  - `app/src/main/java/helium314/keyboard/latin/database/Database.kt`
  - `app/src/main/java/helium314/keyboard/settings/screens/BackupRestoreScreen.kt`
  - `app/src/main/java/helium314/keyboard/latin/DictionaryFacilitator.java`
  - `app/src/main/java/helium314/keyboard/latin/SingleDictionaryFacilitator.kt`
  - `app/src/main/java/helium314/keyboard/latin/DictionaryFacilitatorImpl.kt`
  - `app/src/main/java/helium314/keyboard/keyboard/Key.java`
  - `app/src/main/java/helium314/keyboard/keyboard/internal/keyboard_parser/floris/TextKeyData.kt`
  - `app/src/main/java/helium314/keyboard/latin/suggestions/SuggestionStripView.kt`
  - `app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java`
  - `app/src/test/java/helium314/keyboard/BackupCryptoTest.kt`
  - `app/src/test/java/helium314/keyboard/StabilizationRegressionTest.kt` (new)
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was actually done**:
  1. **Package & Version Identity (`app/build.gradle.kts`)**: Set `applicationId = "shura.keyboard"` and `versionName = "1beta"`, keeping `versionCode = 4100`, `namespace = "helium314.keyboard.latin"`, and existing `signingConfigs` untouched.
  2. **Voice Modal Stability, UI Contrast, Waveform & Whisper/VAD Pipeline**: Guarded `KeyboardSwitcher.setAlphabetKeyboard(ShiftMode)` when Voice Input is active and introduced `closeVoiceInput()` for explicit dismissal (`×`, `ABC`, OS Back, `onToggleKeyboard(VOICE)`, `reloadMainKeyboard`, IME hide/finish). Space/Delete/Enter in `VoiceInputView` now call `pauseVoiceInput()` and keep the modal open. Added crisp ON/OFF `GradientDrawable` pill borders/opacity on action toggles without changing the `175dp..195dp` compact vertical clamp. Upgraded `VoicePulseView` bar count dynamically (`21..96`) in `onSizeChanged` with a `postOnAnimation` fallback when animations are disabled. Normalized `EnergyVad` by `gainMultiplier`, switched `AudioRecordPipeline` RMS to a `sqrt` curve with gain-scaled ambient floor, defaulted `PREF_VOICE_USE_BEAM_SEARCH = false`, raised `INTERIM_INFERENCE_INTERVAL_MS` to `1200L`, capped interim samples to `96_000`, and avoided final inference on `onUnbind()`.
  3. **Desktop Shortcuts Nav Bar Insets (`DesktopShortcutsView.kt`)**: Enabled `fitsSystemWindows = true`, applied bottom `WindowInsets.Type.navigationBars()` (except in floating mode), and included padding in `onMeasure()`.
  4. **Privacy Vault Backup/Restore & Unlock Config (`BackupManifest.kt`, `ModularBackupEngine.kt`, `Database.kt`, `BackupRestoreScreen.kt`)**: Added full unlock settings and security pattern fields to `EncryptedVaultPayload`, restored them atomically + reset lockout/sessions, replaced blind prefix stripping with `unwrapVaultCiphertextOrNull` across both `ModularBackupEngine` and `Database.copyFromDb` (skipping undecryptable/gibberish entries and decrypting notes), and updated BackupRestoreScreen copy.
  5. **HeliBoard 4.1–4.3 Low-Risk Imports & Normal Typing Hardening**: Added sanitized `LogCatcher` window/hide breadcrumbs and zero-height `onComputeInsets` guards in `LatinIME.java`; removed unused `ValidSpellingWord*` caches across `DictionaryFacilitator*` (and fixed `synchronized(this@DictionaryFacilitatorImpl)` in `asyncReloadUninitializedMainDictionaries`); added empty popup-key length guard (`Key.java`), popup placeholder guard (`TextKeyData.kt`), more-suggestions dismissal on toolbar show (`SuggestionStripView.kt`), and deferred shift update after arrows (`InputLogic.java`).
- **How it was verified**: Local Gradle R8/lint/unit/Robolectric verification and `compile_applet`:
  - `gradle :app:testDebugUnitTest` (full run): 212 tests run, 19 pre-existing/sandbox failures (`XLinkTest` [3: offline/repo paths], `ParserTest` [6: fork INR currency vs `$` & `de_DE`], `SuggestTest` [7: fork caps/center-suggestion defaults], `InputLogicTest.insertLetterIntoWordHangulFails` [1], `StringUtilsTest.detectEmojisAtEndFails` [1]) + 1 new Robolectric test adjusted for missing Keyguard/Fingerprint hardware shadows (`StabilizationRegressionTest`).
  - After updating `StabilizationRegressionTest` shadows (`ShadowKeyguardManager.setIsDeviceSecure(true)`, `ShadowPackageManager.setSystemFeature(FEATURE_FINGERPRINT, true)`): `gradle :app:testDebugUnitTest --tests ... :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon` succeeded with **50/50 targeted tests passed** (`StabilizationRegressionTest` [6/6], `BackupCryptoTest` [7/7], `VoiceActionsTest` [10/10], `VaultLockoutTest` [7/7], `LiteDictionaryDropTest` [1/1], `KdbxAttachmentTest` [1/1], `InputTest` [6/6], `SubtypeTest` [2/2], `SpellCheckerTest` [2/2], `LayoutTest` [1/1], `KeySpecParserTest` [2/2], `SaveGestureDataTest` [3/3], `LocaleUtilsTest` [1/1], `ScriptUtilsTest` [1/1]). `output-metadata.json` verified `applicationId = "shura.keyboard"`, `versionName = "1beta"`, `versionCode = 4100`. `compile_applet` succeeded. On-device APK verification has not yet occurred.
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Because `applicationId` changed from `shura.keyboard.rbsdrd` to `shura.keyboard`, users must export an encrypted modular backup (`.zip` with passphrase for Privacy Vault and `.kdbx` for Security Vault) before uninstalling `shura.keyboard.rbsdrd` and clean-installing `shura.keyboard` via GitHub Actions CI.

### Receipt 008-04
- **Timestamp**: 2026-11-19T12:55:00-08:00
- **Requested**:
  - Sync Phase 114 (Desktop Shortcuts Option 2 code/text editor overhaul, 1–7 hard cap, CI `Runnable` Java interop fix) and implement Phase 115 (UI-neutral stabilization & hardening: optional scoped `FLAG_SECURE` for Security Settings + Security Vault / Pattern modals only, leak removal, monotonic session timers, fail-closed custom fields, VoiceInputService buffer race fix, lifecycle guards, silent `catch (_: Throwable)` cleanup, regression tests, and temp plan cleanup).
- **Exact files touched**:
  - Phase 114 (already synced in CI / on-device APK verified by user): `app/src/main/java/helium314/keyboard/keyboard/desktop/DesktopShortcut.kt`, `app/src/main/java/helium314/keyboard/keyboard/desktop/DesktopShortcutsView.kt`, `app/src/main/java/helium314/keyboard/settings/dialogs/DesktopShortcutsCustomizer.kt`, `app/src/main/java/helium314/keyboard/keyboard/KeyboardSwitcher.java`, `app/src/main/java/helium314/keyboard/latin/LatinIME.java`, `app/src/test/java/helium314/keyboard/DesktopShortcutsTest.kt`
  - Phase 115:
    - `app/src/main/res/values/strings.xml`
    - `app/src/main/java/helium314/keyboard/security/VaultSessionManager.kt`
    - `app/src/main/java/helium314/keyboard/settings/screens/SecurityScreen.kt`
    - `app/src/main/java/helium314/keyboard/settings/SettingsNavHost.kt`
    - `app/src/main/java/helium314/keyboard/keyboard/KeyboardSwitcher.java`
    - `app/src/main/java/helium314/keyboard/latin/LatinIME.java`
    - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputService.kt`
    - `app/src/main/java/helium314/keyboard/latin/database/VaultDao.kt`
    - `app/src/main/java/helium314/keyboard/security/vault/crypto/VaultCryptoManager.kt`
    - `app/src/main/java/helium314/keyboard/latin/SystemBroadcastReceiver.java`
    - `app/src/main/java/helium314/keyboard/latin/App.kt`
    - `app/src/main/java/helium314/keyboard/latin/utils/GestureDataGatheringSettings.kt`
    - `app/src/main/java/helium314/keyboard/latin/utils/LogCatcher.kt`
    - `app/src/main/java/helium314/keyboard/latin/utils/FloatingKeyboardUtils.kt`
    - `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDao.kt`
    - `app/src/main/java/helium314/keyboard/security/vault/engine/KdbxSyncManager.kt`
    - `app/src/main/java/helium314/keyboard/security/vault/engine/KdbxRepository.kt`
    - `app/src/main/java/helium314/keyboard/security/vault/ui/StealthPatternKeyboardOverlay.kt`
    - `app/src/test/java/helium314/keyboard/StabilizationHardeningTest.kt` (new)
    - `BLUEPRINT.md`
    - `receipts/RECEIPTS_008.md`
- **What was actually done**:
  1. Documented Phase 114 (Option 2 live `InputConnection`/`EditorInfo` Desktop Shortcuts dispatch, removal of 7 browser chrome keys, addition of `Save`/`Esc`/`Tab`/`Outdent`/`Ctrl+/`/`Select Next`/`Delete Line`/`Go to Line`, 1–7 hard cap with collapsing rows, and `Runnable` Java interop fix confirmed in CI APK).
  2. Implemented optional scoped `FLAG_SECURE` (`PREF_BLOCK_SCREENSHOTS`, default ON) with a single `"Block Screenshots"` Switch in `SecurityScreen.kt`, route-scoped enforcement in `SettingsNavHost.kt`, and modal-scoped `syncImeSecureFlag()` in `KeyboardSwitcher.java` + `LatinIME.java` (leaving `LogKeeperActivity`, non-security Settings, and regular keyboards screenshotable).
  3. Removed plaintext transcription and shortcut string logging from `VoiceInputService.kt` and `VaultDao.kt`; migrated `VaultSessionManager` in-memory session expiry timers to monotonic `SystemClock.elapsedRealtime()`; made `VaultCryptoManager.unpackCustomFieldsJson()` fail closed (`null`) on decryption failure while preserving legacy `{...}` JSON.
  4. Marked `VoiceInputService.currentState` `@Volatile` and prevented `onAudioChunkAvailable()` from allocating a `1.92 MB` `FloatArray` when not `RECORDING`.
  5. Added null `intent`/`context`/`imm` guards in `SystemBroadcastReceiver.java`, `CoroutineExceptionHandler` + `runCatching` in `App.kt`, `ExecutorUtils.getBackgroundExecutor` in `GestureDataGatheringSettings.kt`, immutable `ComponentInfo` snapshots + `RejectedExecutionException` guard in `LogCatcher.kt`, and narrowed silent `catch (_: Throwable)` blocks across `LogCatcher.kt`, `FloatingKeyboardUtils.kt`, `SecurityVaultDao.kt`, `KdbxSyncManager.kt`, `KdbxRepository.kt`, and `StealthPatternKeyboardOverlay.kt`.
  6. Added 7 unit/Robolectric tests in `StabilizationHardeningTest.kt` and removed temporary execution plan `TEMP_PHASE115_PLAN.md`.
- **How it was verified**:
  - Phase 114: Verified via `DesktopShortcutsTest` (6/6) and user-confirmed GitHub Actions APK install/test on device.
  - Phase 115: Local Gradle build, R8, lintVital, and Robolectric/JVM unit verification (`:app:assembleDebug` succeeded; `:app:assembleMinifiedDebug :app:lintVitalMinifiedDebug` exited 0; `61/61` targeted tests passed across 14 XML suites including `StabilizationHardeningTest` [7/7], `DesktopShortcutsTest` [6/6], `StabilizationRegressionTest` [6/6], `BackupCryptoTest` [7/7], `VoiceActionsTest` [10/10], `VaultLockoutTest` [7/7], `InputTest` [6/6], `SaveGestureDataTest` [3/3], `SubtypeTest` [2/2], `SpellCheckerTest` [2/2], `KeySpecParserTest` [2/2], `KdbxAttachmentTest` [1/1], `LayoutTest` [1/1], `LiteDictionaryDropTest` [1/1]) plus `compile_applet`. On-device verification of Phase 115 awaits GitHub Actions APK export.
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Verify Phase 115 APK on physical device after GitHub Actions export (specifically `"Block Screenshots"` toggle behavior on Security Settings and Security Vault / Pattern Unlock modals vs normal typing & LogKeeper).

### Receipt 008-05
- **Timestamp**: 2026-11-20T11:36:00-08:00
- **Requested**:
  - Implement Option A2 (LogCatcher/LogKeeper lightweight hardening + persisted pre-crash breadcrumbs), Option B1 (single-process Voice crash-to-pause modal recovery, drop-free preview/commit, and lower latency), Track C (Privacy Vault pill verification + separate Security/Privacy stealth unlock), delete `/debug.keystore`, run thorough checks, and sync blueprint/receipts/temp cleanup.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/keyboard/KeyboardSwitcher.java`
  - `app/src/main/java/helium314/keyboard/security/vault/context/SecurityVaultContextSniffer.kt`
  - `app/src/main/java/helium314/keyboard/security/PatternUnlockView.kt`
  - `app/src/main/java/helium314/keyboard/latin/utils/LogCatcher.kt`
  - `app/src/main/java/helium314/keyboard/settings/LogKeeperActivity.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/EnergyVad.kt`
  - `app/src/main/jni/whisper/jni_whisper.cpp`
  - `app/src/main/java/helium314/keyboard/latin/voice/WhisperEngine.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/AudioRecordPipeline.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceIpcProtocol.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputService.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputConnection.kt`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputView.kt`
  - `app/src/test/java/helium314/keyboard/PrivacyVaultPillTest.kt` (new)
  - `app/src/test/java/helium314/keyboard/StabilizationRegressionTest.kt`
  - `app/src/test/java/helium314/keyboard/StabilizationHardeningTest.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
  - Deleted: `TEMP_PHASE116_PLAN.md`, `debug.keystore`
- **What was actually done**:
  1. **Track C**: Verified Privacy Vault pill insertion (`InputLogic.commitPrivacyVaultEntry`) resets `WordComposer` cleanly (`PrivacyVaultPillTest`), separated Security vs Privacy session targets in `KeyboardSwitcher.showStealthPatternUnlock` and `SecurityVaultContextSniffer`, and moved `PatternUnlockView` unlock/lockout/error timers to `Handler(Looper.getMainLooper())` with cleanup in `stopPatternUnlock()`.
  2. **Option A2**: Gated `Suggest`/`getSuggestedWords` capture behind `LogCatcher.isSuggestionsLoggingEnabled` and reset it via `DisposableEffect` on exiting `LogKeeperActivity`; expanded ring buffer to 250; persisted sanitized `E`/`F`/`W` + Voice/Engine/Vault lifecycle breadcrumbs to `vianboard_active.log` and reloaded on `init()`; removed `System.gc()` and dead `rotateActiveLogToDownloads()`; unified `exportLogsToDownloads()` to include crash reports + logs.
  3. **Option B1**: Consolidated voice runtime/memory/mic errors into single-process `pauseEngineOnFailure(...)` (`ServiceState.PAUSED`, zero crash); added RAM headroom checks (`48MB`) and JNI thread/sample bounds (`1..4`, `<= 480_000`); guarded null `IBinder` in `VoiceInputConnection.onServiceConnected`; reduced VAD silence frames (`15 -> 8`), capped speech windows (`48k`/`240k`) with `utteranceGeneration`, added `EVENT_FINALIZATION_COMPLETE = 107`, committed final text immediately (`0ms`), deferred Space/Enter/Backspace/`ABC` flush across Lite Mode detach on `commitHandler`, and preserved `"Paused"` status on late finals.
  4. **Cleanup**: Deleted `TEMP_PHASE116_PLAN.md` and purged auto-regenerated `debug.keystore` after the final Gradle run.
- **How it was verified**:
  - Local unit/Robolectric tests, R8 build, lintVital, and applet compile: **74/74** tests passed (`0` failed/skipped) across 15 suites (`PrivacyVaultPillTest` [6], `StabilizationRegressionTest` [11], `StabilizationHardeningTest` [9], `VoiceActionsTest` [10], `VaultLockoutTest` [7], `BackupCryptoTest` [7], `DesktopShortcutsTest` [6], `InputTest` [6], `SaveGestureDataTest` [3], `SubtypeTest` [2], `SpellCheckerTest` [2], `KeySpecParserTest` [2], `KdbxAttachmentTest` [1], `LayoutTest` [1], `LiteDictionaryDropTest` [1]); `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon` passed; `compile_applet` succeeded. Native C++ (`jni_whisper.cpp`) and live mic/UI behavior remain **untested on device / NDK** pending GitHub Actions CI APK build.
- **Deviation from requested**: `debug.keystore.base64` and `.build-outputs/app-debug.apk` remain untouched outside explicit deletion scope and are flagged in the security scan report.
- **Known issue or follow-up needed**: Verify `jni_whisper.cpp` NDK compilation in GitHub Actions CI, remove pre-existing `debug.keystore.base64` and `.build-outputs/app-debug.apk` if not needed in git, and run on-device verification against live Whisper dictation, Voice pause recovery, LogKeeper breadcrumbs, and Privacy/Security Vault pills.

### Receipt 008-06
- **Timestamp**: 2026-11-22T06:56:00-08:00
- **Requested**:
  - Finalize Phase 117 (`w` `\` corner hint, fixed `1–0` number row in Shift/Caps Lock, thicker/bolder `V`/`D` app icon) and implement Phase 118 ("Option 1": strip unwanted Whisper pause `.`/`,` after `"open bracket"` / `"close bracket"` without breaking surrounding punctuation/spacing, and split native Whisper inference into an isolated `:voice` process while keeping mic capture, VAD, actions, and `LogCatcher` in Main IME).
- **Exact files touched**:
  - Phase 117 (UI/layout/icon + test):
    - `app/src/main/assets/layouts/main/qwerty.txt`
    - `app/src/main/java/helium314/keyboard/latin/utils/PopupKeysUtils.kt`
    - `app/src/main/assets/layouts/number_row/number_row.json`
    - `app/src/main/res/drawable/ic_launcher_foreground.xml`
    - `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png`
    - `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_round.png`
    - `app/src/test/java/helium314/keyboard/KeyboardHintsAndNumberRowTest.kt` (new)
  - Phase 118 (Voice bracket fix + asymmetric `:voice` worker split):
    - `app/src/main/java/helium314/keyboard/latin/voice/VoiceActionProcessor.kt`
    - `app/src/main/java/helium314/keyboard/latin/voice/WhisperEngine.kt`
    - `app/src/main/java/helium314/keyboard/latin/App.kt`
    - `app/src/main/java/helium314/keyboard/latin/utils/LogCatcher.kt`
    - `app/src/main/java/helium314/keyboard/latin/voice/VoiceIpcProtocol.kt`
    - `app/src/main/java/helium314/keyboard/latin/voice/AudioIpcTransport.kt` (new)
    - `app/src/main/java/helium314/keyboard/latin/voice/WhisperWorkerService.kt` (new)
    - `app/src/main/java/helium314/keyboard/latin/voice/WhisperWorkerClient.kt` (new)
    - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputService.kt`
    - `app/src/main/AndroidManifest.xml`
    - `app/src/test/java/helium314/keyboard/latin/voice/VoiceActionsTest.kt`
    - `app/src/test/java/helium314/keyboard/latin/voice/WhisperWorkerSplitTest.kt` (new)
  - Bookkeeping & cleanup:
    - `BLUEPRINT.md`
    - `receipts/RECEIPTS_008.md`
    - Deleted auto-generated `debug.keystore` after final Gradle/compile runs
- **What was actually done**:
  1. **Phase 117**: Set `w \` hint in `qwerty.txt` and `PopupKeysUtils.getHintText()` fallback priority so `w` shows `\` while keeping `/` and `\` in popups; fixed `number_row.json` so `1–0` remain digits across Shift/Caps Lock with superscript/fraction popups preserved; thickened `V` & `D` vector paths in `ic_launcher_foreground.xml` and regenerated `mdpi`–`xxxhdpi` mipmap PNGs; added `KeyboardHintsAndNumberRowTest` (4 tests).
  2. **Bracket Full-Stop Fix (`VoiceActionProcessor.kt`)**: Updated `applyWrapperAction()` so pause-induced `.`/`,` right after `"open bracket"` / `"close bracket"` (and custom wrappers) are stripped cleanly while preserving sentence periods before open brackets and re-inserting spacing when words follow a stripped post-close period (`VoiceActionsTest`: 11/11).
  3. **Asymmetric `:voice` Worker Split**: Isolated **only** `WhisperEngine` + `libwhisper.so` inside `WhisperWorkerService` (`android:process=":voice"`, `android:exported="false"`, `android:stopWithTask="false"`). `VoiceInputService` stays in Main IME holding `AudioRecordPipeline`, `EnergyVad`, `VoiceActionProcessor`, `VoiceReplacementDao`, `VoiceModelManager`, and single-writer `LogCatcher`, and uses pure-Kotlin `recommendedWorkerThreads()` so Main IME never loads `libwhisper.so`. `AudioIpcTransport` transfers PCM floats via `SharedMemory` (`API 27+` inside `@RequiresApi(27)` helpers) with `ParcelFileDescriptor` pipe fallback (`API 24–26`, `Bundle.classLoader = ParcelFileDescriptor::class.java.classLoader`) to bypass Binder's 1 MB limit. `WhisperWorkerClient` manages async bind queuing, `5000ms` connect timeout, payload cleanup, and `IBinder.DeathRecipient` so worker `lmkd` OOM kill or native crash transitions `VoiceInputService` to `PAUSED` without affecting `LatinIME`. Also fixed `VoiceInputService` `isTranscribing` clearing when older interim results finish while `pendingFinalCount > 0`.
  4. **Headroom & Process-Init Guard**: Enforced `availMem` check in `WhisperEngine.checkMemoryHeadroom()` even when `requireModelOverhead = false`, converted `WhisperEngine.ensureNativeLoaded()` to lazy initialization, and added `App.isVoiceWorkerProcess()` early return in `App.onCreate()` before `LogCatcher.init()` and keyboard/Settings singletons.
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only:
    - **84/84 tests PASSED** (`0` failures, `0` errors, `0` skipped) across **17 suites** (`BackupCryptoTest` [7], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [6], `SaveGestureDataTest` [3], `SpellCheckerTest` [2], `StabilizationHardeningTest` [9], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [5]). Note: Robolectric offline pipe test executed `createPipeOutgoing` directly under SDK 36 with `100ms` writer flush delay due to missing API 26 offline jar and file-backed `ShadowParcelFileDescriptor`.
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon` passed (`BUILD SUCCESSFUL`).
    - `compile_applet` passed (`Build succeeded - the applet is compiled`).
  - **Not tested locally**: Live on-device microphone recording, native C++ `libwhisper.so` inference in `:voice`, API 24–26 physical pipe IPC, and OS `lmkd` kill recovery on hardware (requires GitHub Actions APK export & device install).
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Pre-existing `debug.keystore.base64`, `.build-outputs/app-debug.apk`, and fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` remain untouched outside Phase 117–118 scope (already tracked in Security Findings). Verify live Whisper `:voice` dictation, worker kill-to-pause recovery, bracket dictation, and Phase 117 UI updates on physical device after GitHub Actions CI build.

### Receipt 008-07
- **Timestamp**: 2026-11-24T13:53:30-08:00
- **Requested**:
  - Finalize and verify the post-audit `:voice` worker hardening fixes (`VoiceInputService` `cancellationEpoch` / active-session `IDLE_AUTO_SHUTDOWN_MS` / `TRIM_MEMORY_UI_HIDDEN`, `WhisperWorkerClient` `sendNow`/handshake/thread-safe `handleConnectionLost`, `WhisperEngine` logcat & fallback logging, `LogCatcher` tag cleanup, expanded `WhisperWorkerSplitTest`), and implement **Phase 119** (long-press toolbar chevron `toolbarExpandKey` to toggle incognito ON when normal and remove incognito when incognito icon is shown, keep floating chevron drag intact, fix `TempIncognitoManager` exit via `TOGGLE_INCOGNITO_MODE`, guard app-enforced `mNoLearning`, and guard null `EditorInfo` in `LatinIME.setGestureDataGatheringMode`).
- **Exact files touched**:
  - Prior-turn `:voice` hardening finalized & verified here:
    - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputService.kt`
    - `app/src/main/java/helium314/keyboard/latin/voice/WhisperWorkerClient.kt`
    - `app/src/main/java/helium314/keyboard/latin/voice/WhisperWorkerService.kt`
    - `app/src/main/java/helium314/keyboard/latin/voice/WhisperEngine.kt`
    - `app/src/main/java/helium314/keyboard/latin/utils/LogCatcher.kt`
    - `app/src/test/java/helium314/keyboard/latin/voice/WhisperWorkerSplitTest.kt` (expanded to 10 tests)
  - Phase 119 (Chevron long-press incognito toggle):
    - `app/src/main/res/values/strings.xml`
    - `app/src/main/java/helium314/keyboard/keyboard/KeyboardActionListenerImpl.kt`
    - `app/src/main/java/helium314/keyboard/latin/suggestions/SuggestionStripView.kt`
    - `app/src/main/java/helium314/keyboard/latin/LatinIME.java`
    - `app/src/test/java/helium314/keyboard/ChevronIncognitoToggleTest.kt` (new, 5 tests)
  - Bookkeeping & cleanup:
    - `BLUEPRINT.md`
    - `receipts/RECEIPTS_008.md`
    - Deleted auto-generated `debug.keystore` after final Gradle/compile runs
- **What was actually done**:
  1. **`:voice` Worker Concurrency & Lifecycle Hardening**: Added `cancellationEpoch` guard in `VoiceInputService.triggerInference()` so stale queued executor tasks cannot re-bind `:voice` after worker death, failure pause, release, or `onDestroy`; excluded `TRIM_MEMORY_UI_HIDDEN` and active-session `IDLE_AUTO_SHUTDOWN_MS` exits; updated `WhisperWorkerClient.onServiceConnected` to break `opsToFlush` on first `sendNow` failure while closing remaining queued payloads, routed `sendNow` failures through `handleConnectionLost`, and ensured `listener.onWorkerDied` runs on `mainHandler`; updated `WhisperEngine` FUTO fallback catch blocks to `logI`; expanded `WhisperWorkerSplitTest` to 10 tests.
  2. **Toolbar Chevron Long-Press Incognito Toggle (`SuggestionStripView.kt`, `strings.xml`)**: Added `toolbarExpandKey` handling in `onLongClick()` / `onLongClickToolbarExpandKey()` and bound `setOnLongClickListener(if (toolbarExpandKey.isVisible) this else null)` with synced `isClickable` / `isLongClickable` flags in `updateKeys()`. Toggles persistent incognito ON when docked normal, removes persistent or 2-min temporary incognito when incognito icon is shown, preserves `FloatingKeyboardUtils.setupChevronDrag()` when floating mode is active, and displays `R.string.incognito_enforced_by_app` toast without flipping `PREF_ALWAYS_INCOGNITO_MODE` when incognito is required solely by `InputAttributes.mNoLearning` / `mIsPasswordField`.
  3. **`TempIncognitoManager` Toggle Fix & Null `EditorInfo` Guard (`KeyboardActionListenerImpl.kt`, `LatinIME.java`)**: Recorded `wasTempActive` before calling `TempIncognitoManager.onKeyboardClosed()` inside `KeyCode.TOGGLE_INCOGNITO_MODE` and skipped `settings.toggleAlwaysIncognitoMode()` when exiting temporary incognito (fixing a bug that flipped incognito back ON). Guarded `LatinIME.setGestureDataGatheringMode` when `editorInfo == null`.
  4. **Added `ChevronIncognitoToggleTest` (5 tests)**: Verified persistent toggle ON/OFF + icon swap, 2-min temp incognito exit, `mNoLearning` toast guard, non-expandable `TOOLBAR_KEYS` removal, and floating-mode touch interception vs docked long-click.
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only:
    - **94/94 tests PASSED** (`0` failures, `0` errors, `0` skipped) across **18 suites** (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [6], `SaveGestureDataTest` [3], `SpellCheckerTest` [2], `StabilizationHardeningTest` [9], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [10]).
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon` passed (`BUILD SUCCESSFUL`).
    - `compile_applet` passed (`Build succeeded - the applet is compiled`).
  - **Not tested locally**: Live on-device microphone Whisper `:voice` dictation, NDK C++ `libwhisper.so` compilation/execution, physical OS `lmkd` kill recovery, and touch-gestured floating chevron drag/long-press on hardware (requires GitHub Actions CI APK export & device install).
- **Deviation from requested**: Added a defensive `editorInfo == null` guard in `LatinIME.setGestureDataGatheringMode` (triggered by tests when `currentInputEditorInfo` is null, also preventing real-device NPE on 2-min `TempIncognitoManager` expiry after keyboard close).
- **Known issue or follow-up needed**: Pre-existing `debug.keystore.base64`, `.build-outputs/app-debug.apk`, and fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` remain in the workspace outside scope (tracked in Security Findings). Verify `:voice` dictation, chevron long-press incognito toggle, floating chevron drag, and Phase 117–119 changes on device once built via GitHub Actions CI.

### Receipt 008-08
- **Timestamp**: 2026-11-25T14:18:00-08:00
- **Requested**:
  - Implement **Phase 120** (KeePassDX-style Security Vault Entries browser with drill-down folders + auto-scrolling breadcrumbs, name-only Create/Rename Folder dialogs, Speed-Dial `+` FAB for New Entry / New Folder, pure long-press Selection Mode CAB with Select All / Rename / Move / Delete + 1-tap Move-up shortcut, Entry Editor Folder selector, and `SecurityVaultDao` canonical root + non-destructive `UPDATE`-then-`INSERT` + cycle/root-guarded move + recursive subfolder/`.bin` cleanup) and implement **Option A** for the `w` key (`/` corner hint with both `/` and `\` retained in long-press popups).
- **Exact files touched**:
  - Phase 120 (Security Vault Management):
    - `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDao.kt`
    - `app/src/main/java/helium314/keyboard/settings/dialogs/VaultFolderDialogs.kt` (new)
    - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesComponents.kt` (new)
    - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesScreen.kt`
    - `app/src/main/java/helium314/keyboard/settings/SettingsNavHost.kt`
    - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntryEditorScreen.kt`
    - `app/src/main/res/drawable/ic_drive_file_move.xml` (new)
    - `app/src/main/res/values/strings.xml`
    - `app/src/test/java/helium314/keyboard/SecurityVaultManagementTest.kt` (new, 5 tests)
  - Option A (`w` key `/` corner hint):
    - `app/src/main/assets/layouts/main/qwerty.txt`
    - `app/src/main/java/helium314/keyboard/latin/utils/PopupKeysUtils.kt`
    - `app/src/test/java/helium314/keyboard/KeyboardHintsAndNumberRowTest.kt`
  - Bookkeeping & cleanup:
    - `BLUEPRINT.md`
    - `receipts/RECEIPTS_008.md`
    - Deleted auto-generated `debug.keystore` after final Gradle/compile runs
- **What was actually done**:
  1. **`SecurityVaultDao.kt` Integrity & Bulk Ops**: Replaced `CONFLICT_REPLACE` in `insertOrUpdateGroup` and `insertOrUpdateEntry` with transactional `UPDATE`-then-`INSERT` to avoid SQLite `ON DELETE CASCADE` child loss; added `ensureRootGroup(DEFAULT_ROOT_NAME = "Vault")`, `createFolder`, `renameGroup`, `getDescendantGroupUuids`, cycle/root-guarded `moveItems`, and recursive transactional `deleteItems` / `deleteGroup` / `deleteEntry` cleanup including offloaded `vault_attachments/*.bin` files.
  2. **KeePassDX Vault Browser & Folder Dialogs (`KdbxEntriesScreen.kt`, `KdbxEntriesComponents.kt`, `VaultFolderDialogs.kt`, `strings.xml`, `ic_drive_file_move.xml`)**: Built single-scaffold browser with dual-mode `TopAppBar`, horizontal `VaultBreadcrumbBar`, folders-first list with recursive counts, dimmed Speed-Dial `+` FAB (`New Entry` / `New Folder`), pure long-press Selection Mode CAB (`Select All`, single-folder `Rename`, hierarchical `Move` dialog with `Move up` shortcut & cycle-disabled targets, recursive-impact `Delete` confirmation), vault-wide search with path badges, and `BackHandler` stack.
  3. **Navigation & Entry Editor (`SettingsNavHost.kt`, `KdbxEntryEditorScreen.kt`)**: Passed active `groupUuid` on New Entry (`KdbxEntryEditor?uuid={uuid}&groupUuid={groupUuid}`), added `entry_editor_folder_selector` + `VaultFolderPickerDialog`, added `ensureRootGroup()` save fallback, and checked `insertOrUpdateEntry` boolean return before closing.
  4. **`w` Key `/` Corner Hint — Option A (`qwerty.txt`, `PopupKeysUtils.kt`, `KeyboardHintsAndNumberRowTest.kt`)**: Changed `qwerty.txt:2` from `w \` to `w / \`, removed the Phase 117 `w -> \` override from `PopupKeysUtils.getHintText()`, and updated the 2 `w` key tests in `KeyboardHintsAndNumberRowTest` to verify `hintLabel == "/"` with `"/"` and `"\\"` preserved in popup keys.
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only:
    - **99/99 tests PASSED** (`0` failures, `0` errors, `0` skipped) across **19 suites** (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [6], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [5], `SpellCheckerTest` [2], `StabilizationHardeningTest` [9], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [10]).
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon` passed (`BUILD SUCCESSFUL`).
    - `compile_applet` passed (`Build succeeded - the applet is compiled`).
  - **Not tested locally**: Compose UI touch/long-press gestures, Speed-Dial scrim/FAB animations, and on-device keyboard `w` key rendering / popup selection (not executed on an emulator or physical device locally; requires GitHub Actions CI APK build & device install).
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Pre-existing `debug.keystore.base64`, `.build-outputs/app-debug.apk`, and fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` remain in the workspace outside scope (tracked in Security Findings). Verify Security Vault drill-down/folder CRUD/CAB flows and `w` key `/` hint + `/ \` popups on device once built via GitHub Actions CI.

### Receipt 008-09
- **Timestamp**: 2026-11-27T00:30:00-08:00
- **Requested**:
  - Fix the runtime crash when opening **Settings -> Security Vault -> KDBX Vault Entries** (`IllegalArgumentException: Only VectorDrawables and rasterized asset types are supported ex. PNG, JPG, WEBP` on `ic_arrow_right_rounded`) using **Option 1** (mirror `<vector>` `ic_arrow_left_rounded` via `Modifier.scale` in Compose instead of `RotateDrawable` `ic_arrow_right_rounded`, plus add a Robolectric drawable regression test).
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesComponents.kt`
  - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntryEditorScreen.kt`
  - `app/src/test/java/helium314/keyboard/SecurityVaultManagementTest.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
  - Deleted auto-generated `debug.keystore` after final Gradle/compile runs
- **What was actually done**:
  1. Replaced `painterResource(R.drawable.ic_arrow_right_rounded)` in `VaultBreadcrumbBar` and `VaultFolderCard` (`KdbxEntriesComponents.kt`) and in `entry_editor_folder_selector` (`KdbxEntryEditorScreen.kt`) with `painterResource(R.drawable.ic_arrow_left_rounded)` mirrored horizontally in LTR via `Modifier.scale(if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f, 1f)`, matching `NextScreenIcon()` in `Icons.kt`. Left `ic_arrow_right_rounded.xml` and `ic_arrow_right.xml` intact for View callers (`KeyboardIconsSet.kt`, `strip_container.xml`).
  2. Verified via repo-wide Python scan across all 64 non-vector XML drawables and every `.kt` `painterResource(...)` call in `app/src/main/java/` that `0` Compose `painterResource(...)` callers reference non-vector XMLs.
  3. Added `vaultComposeUiDrawables_areAllVectorOrBitmapForPainterResource()` in `SecurityVaultManagementTest.kt` asserting `ic_arrow_right_rounded` inflates as `RotateDrawable` and all 16 Security Vault UI drawables inflate as `VectorDrawable` or `BitmapDrawable`.
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only:
    - **100/100 tests PASSED** (`0` failures, `0` errors, `0` skipped) across **19 suites** (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [6], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [6], `SpellCheckerTest` [2], `StabilizationHardeningTest` [9], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [10]).
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon` built `app-minifiedDebug.apk` (6.5 MB) and completed `lintVitalMinifiedDebug` (`BUILD SUCCESSFUL`).
    - `compile_applet` passed (`Build succeeded - the applet is compiled`).
  - **Not tested locally**: Live Compose UI rendering of `KdbxEntriesScreen` / `KdbxEntryEditorScreen` on hardware or emulator (not executed locally; awaits GitHub Actions CI APK build & on-device install).
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Pre-existing `debug.keystore.base64`, `.build-outputs/app-debug.apk`, and fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` remain in the workspace outside scope (tracked in Security Findings). Verify Security Vault entries screen, subfolder breadcrumbs, and entry editor folder selector on physical device after GitHub Actions CI build.

### Receipt 008-10
- **Timestamp**: 2026-11-28T14:33:00-08:00
- **Requested**:
  - Fix KDBX Entries multi-select context bar colliding with the Android status bar by moving it to the bottom above the Android bottom navigation bar (**Option 2**), restore status-bar top insets, and complete Phase 122 verification (`testDebugUnitTest`, `:app:assembleMinifiedDebug`, `:app:lintVitalMinifiedDebug`, `BLUEPRINT.md`, `RECEIPTS_008.md`, and `debug.keystore` cleanup).
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesScreen.kt`
  - `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesComponents.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
  - Deleted auto-generated `debug.keystore` after final Gradle/compile runs
- **What was actually done**:
  1. Replaced `TopAppBar(..., windowInsets = WindowInsets(0))` in `KdbxEntriesScreen.kt` with `WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)` and removed the top multi-select CAB mode so the toolbar/search bar clears the Android status bar.
  2. Added `VaultSelectionBottomBar` in `KdbxEntriesComponents.kt` (`vault_cab_bottom_bar`) with `WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)` padding, `[X]` clear (`vault_cab_close`), `"N selected"` (`vault_cab_count`), `[Select All]` (`vault_cab_select_all`), conditional single-folder `[Rename]` (`vault_cab_rename`), `[Move]` (`vault_cab_move`), and `[Delete]` (`vault_cab_delete`).
  3. Wired `VaultSelectionBottomBar` into `Scaffold(bottomBar = ...)` with `AnimatedVisibility` + `lastSelectedCount` exit-animation guard, cleared search IME focus (`focusManager.clearFocus()` / `keyboardController?.hide()`) on item/folder `onLongClick`, and adjusted `LazyColumn` bottom `contentPadding` (`16.dp` in selection mode vs `96.dp` with Speed-Dial FAB).
  4. Verified all builds/tests and deleted auto-generated `debug.keystore`.
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only:
    - **100/100 tests PASSED** (`0` failures, `0` errors, `0` skipped) across **19 suites** (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [6], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [6], `SpellCheckerTest` [2], `StabilizationHardeningTest` [9], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [10]).
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon --console=plain` built `app-minifiedDebug.apk` (6.5 MB) and completed `lintVitalMinifiedDebug` (`BUILD SUCCESSFUL`).
    - `compile_applet` passed (`Build succeeded - the applet is compiled`), and Compose drawable audit confirmed `0` non-vector XML `painterResource` calls.
  - **Not tested locally**: Live edge-to-edge UI layout of `TopAppBar` below Android status bar and `VaultSelectionBottomBar` above 3-button / gesture bottom navigation bar on hardware or emulator (not executed locally; awaits GitHub Actions CI APK build & on-device install).
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Pre-existing `debug.keystore.base64` and fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` (`lines 34-36`) remain in the workspace outside scope (tracked in Security Findings). Verify status-bar clearance, bottom-bar inset clearance above system navigation, long-press selection actions, and search-to-long-press IME dismissal on physical device after GitHub Actions CI build.

### Receipt 008-11
- **Timestamp**: 2026-12-03T15:15:00-08:00
- **Requested**:
  - Fix false Privacy Vault pill appearing after typing `"the "` (`"hous..."` match via next-word prediction) while preserving current typing behavior and adding zero-PII display logging; fix cursor "jump back" glitches and `Slow InputConnection` IPC storms reported in on-device logs (`ANR(6)` / `GET_TEXT_AFTER_CURSOR` / `GET_WORD_RANGE_AT_CURSOR`). Also sync `BLUEPRINT.md` with prior on-disk Phases 123–124 and new Phase 125.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/latin/LatinIME.java`
  - `app/src/main/java/helium314/keyboard/latin/database/VaultDao.kt`
  - `app/src/main/java/helium314/keyboard/latin/RichInputConnection.java`
  - `app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java`
  - `app/src/test/java/helium314/keyboard/PrivacyVaultPillTest.kt`
  - `app/src/test/java/helium314/keyboard/latin/InputLogicTest.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was actually done**:
  1. **Privacy Vault Prediction & Boundary Fix (`LatinIME.java`, `VaultDao.kt`)**: Gated `suggestedWords` loops in `LatinIME.setSuggestedWords()` with `!suggestedWords.isPrediction()` so bigram next-word guesses (e.g., `"house"` after `"the "`) do not trigger Privacy Vault pills while keeping active typing (`INPUT_STYLE_TYPING`) intact. Enforced word-boundary checks (`isBoundary3`/`isBoundary4`) in `VaultDao.hasTriggerMatch()` and `VaultDao.findMatchForTextBeforeCursor()` Step 1 so mid-word suffixes cannot match trailing-space shortcuts. Added zero-PII `LogCatcher.i("PrivacyVault", ...)` display telemetry (`source`, `replaceLen`, `entryId`, `style`).
  2. **Cursor Jump-Back & Slow-IC Hardening (`LatinIME.java`, `RichInputConnection.java`, `InputLogic.java`)**: Fenced `MSG_RESUME_SUGGESTIONS` with `mSelectionUpdateGeneration` in `UIHandler` and cancelled pending resume-suggestions messages in `InputLogic.onTextInput`, `onCodeInput`, and `onStartBatchInput`. Extended `SLOW_INPUTCONNECTION_PERSIST_MS` from 1s to 5s without early fast-call reset in `detectLaggyConnection()`, skipped `restartSuggestionsOnWordTouchedByCursor()` IPC and `onStartInputViewInternal()` after-cursor IPC when `hasSlowInputConnection()` is true, and ignored slow-IC lagging mid-composing selection echoes in `isBelatedExpectedUpdate()` when `oldSelStart != mExpectedSelStart`.
  3. **Tests**: Added 2 tests in `PrivacyVaultPillTest` (8/8) and 3 tests in `InputLogicTest`.
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only:
    - **114/114 tests PASSED** (`0` failures, `0` errors, `0` skipped) across **20 suites** (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `InputLogicTest` [3 targeted], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [8], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [6], `SpellCheckerTest` [2], `StabilizationHardeningTest` [11], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [17]).
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon --console=plain` and `compile_applet` passed (`BUILD SUCCESSFUL`).
  - **Not tested locally**: Real-device typing after `"the "`, slow-editor lag simulation in target Android apps, and GitHub Actions CI APK installation.
- **Deviation from requested**: Recorded pre-existing on-disk Phases 123–124 in `BLUEPRINT.md` alongside Phase 125 so the blueprint ledger stays continuous.
- **Known issue or follow-up needed**: Unfiltered `:app:testDebugUnitTest` still has 18 pre-existing upstream HeliBoard failures (`ParserTest`, `XLinkTest`, `SuggestTest`, `StringUtilsTest`, `InputLogicTest.insertLetterIntoWordHangulFails`) due to pruned non-`en`/`fr` assets and missing `runTests` buildType. Auto-generated `debug.keystore`, pre-existing `debug.keystore.base64` (both gitignored in `.gitignore`), and fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` (`lines 34-36`) remain on disk outside scope (`delete_file` cannot decode binary `debug.keystore` and system guidelines restrict keystore modification). Verify `"the "` typing, `"hous"` active typing pill, and fast typing smoothness on physical device after GitHub Actions CI APK build.

### Receipt 008-12
- **Timestamp**: 2026-12-04T09:48:00-08:00
- **Requested**:
  - Implement Phase 126: Privacy Vault Option 1B-ii (trigger only on `shortcut` or start-of-`phrase` counting spaces, eliminating middle-word matches and unrelated dictionary-suggestion pills), Option 2B (prevent word repetition under RAM pressure / slow `InputConnection` via cache synchronization, non-wiping consistency guards, tuned timeouts, post-IPC slow checks, and post-commit echo tracking), and Voice preview-fallback late-final duplicate commit guard.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/latin/database/VaultDao.kt`
  - `app/src/main/java/helium314/keyboard/latin/LatinIME.java`
  - `app/src/main/java/helium314/keyboard/latin/RichInputConnection.java`
  - `app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java`
  - `app/src/main/java/helium314/keyboard/latin/voice/VoiceInputView.kt`
  - `app/src/test/java/helium314/keyboard/PrivacyVaultPillTest.kt`
  - `app/src/test/java/helium314/keyboard/latin/InputLogicTest.kt`
  - `app/src/test/java/helium314/keyboard/latin/voice/WhisperWorkerSplitTest.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was actually done**:
  1. **Privacy Vault Option 1B-ii (`VaultDao.kt`, `LatinIME.java`)**: Removed middle-word `p.split(...)` indexing in `rebuildTriggersLocked()` and removed `containsDelimitedTokenStartingWith` from `findMatchingEntryForWord()`; switched `hasTriggerMatch()`, `findMatchForTextBeforeCursor()`, and `findMatchingEntryForWord()` to word-boundary shortcut + start-of-phrase prefix matching (`>= 3` chars, spaces counted, preserving trailing whitespace via `word.trimStart()`); removed both `suggestedWords` loops from `LatinIME.setSuggestedWords()`.
  2. **Slow-IC & Cache-Race Word Repetition Fix — Option 2B (`RichInputConnection.java`, `InputLogic.java`, `LatinIME.java`)**: Added `mCacheLock` around `mCommittedTextBeforeComposingText`/`mComposingText` access (outside IPC calls) and skipped IPC in `getNgramContextFromNthPreviousWord()` during `hasSlowInputConnection()`; restricted `getTextBeforeCursorAndDetectLaggyConnection()` consistency reload to UI thread + `!hasSlowInputConnection()` + `mNestLevel == 0` + empty composing text; lowered `SLOW_INPUT_CONNECTION_ON_PARTIAL_RELOAD_MS` (`800 -> 450`), raised `isBatchEdit()` watchdog (`1000 -> 3000`); re-checked `hasSlowInputConnection()` immediately after `getWordRangeAtCursor()` in `InputLogic.restartSuggestionsOnWordTouchedByCursor()` and at entry to `restartSuggestions()`, and guarded `LatinIME.onTextInput()`; tracked `mLastCommitTimeMs`/`mPreCommitSelStart` in `RichInputConnection.commitText()` -> `isBelatedExpectedUpdate()`.
  3. **Voice Fallback Late-Final Guard (`VoiceInputView.kt`)**: Added `fallbackCommittedForUtterance` so late `onFinalTranscription()` after `commitUnfinalizedPreviewFallback()` (`onError` / `flush_timeout`) skips double-committing while keeping deferred key flush intact.
  4. **Regression Tests**: Added 2 tests in `PrivacyVaultPillTest` (10/10), 3 tests in `InputLogicTest` (14/14 targeted), and 1 test in `WhisperWorkerSplitTest` (18/18).
- **How it was verified**:
  - Local Gradle/Robolectric/JVM/R8/lintVital/applet verification only (run offline against cached `/home/appuser/.m2` Robolectric SDK 36 jar via `JAVA_TOOL_OPTIONS`):
    - **128/128** targeted tests PASSED (`0` failures, `0` errors, `0` skipped) across **20 suites** (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `InputLogicTest` [14 targeted], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [10], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [6], `SpellCheckerTest` [2], `StabilizationHardeningTest` [11], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [18]). Unfiltered `InputLogicTest` also ran (134/135 passed with only upstream intentional `insertLetterIntoWordHangulFails` failing).
    - `gradle :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon --console=plain` and `compile_applet` passed (`BUILD SUCCESSFUL`).
  - **Not tested locally**: Live typing with target Android apps under real device RAM/CPU pressure, physical Privacy Vault entries on-device, and live Voice engine timeout/late-final recovery on hardware (awaits GitHub Actions CI APK build & install).
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Pre-existing gitignored `debug.keystore`, `debug.keystore.base64`, `.build-outputs/app-debug.apk`, and fallback keystore literals in `app/build.gradle.kts` (`lines 34-36`) remain untouched outside scope per system keystore guidelines. Verify Privacy Vault start-of-phrase/shortcut triggers, typing under heavy load without word duplication, and Voice modal behavior on physical device after GitHub Actions CI APK build.

### Receipt 008-13
- **Timestamp**: 2026-12-08T12:12:00-08:00
- **Requested**:
  - Implement complete offline RHVoice-only Android Text-to-Speech integration in Vianboard (`:tts` isolated process, ARM64 + ARMv7 native build, SAF ZIP importer for English + CLB default + optional BDL, Settings UI, System TTS engine integration, Log Keeper diagnostics, CI build pipeline, BLUEPRINT, receipts, and tests).
- **Exact files touched**:
  - Native & Build/CI: `app/src/main/jni/rhvoice/` (`CMakeLists.txt`, `jni_rhvoice.cpp`, `THIRD_PARTY_NOTICES.txt`, pinned RHVoice `8a819d0b481bb40c4c62f5293d1997e5918625c9` core/hts_engine/utf8/rapidxml/traced Boost headers & licenses), `app/proguard-rules.pro`, `.github/workflows/build-apk.yml`.
  - Kotlin & Manifest/UI: `app/src/main/java/helium314/keyboard/latin/App.kt`, `app/src/main/java/helium314/keyboard/tts/` (`TtsPaths.kt`, `TtsPrefsStore.kt`, `TtsDiagnostics.kt`, `TtsPackageManager.kt`, `RhVoiceNativeBridge.kt`, `RhVoiceEngineManager.kt`, `VianboardTtsService.kt`, `TtsActivities.kt`), `app/src/main/java/helium314/keyboard/settings/screens/TextToSpeechScreen.kt`, `app/src/main/java/helium314/keyboard/settings/screens/MainSettingsScreen.kt`, `app/src/main/java/helium314/keyboard/settings/SettingsNavHost.kt`, `app/src/main/java/helium314/keyboard/latin/utils/LogCatcher.kt`, `app/src/main/java/helium314/keyboard/settings/LogKeeperActivity.kt`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/tts_engine.xml`, `app/src/main/res/drawable/ic_settings_tts.xml`, `app/src/main/res/values/strings.xml`.
  - Tests & Docs: `app/src/test/java/helium314/keyboard/tts/TtsIntegrationTest.kt`, `BLUEPRINT.md`, `receipts/RECEIPTS_008.md`.
- **What was actually done**:
  1. Built self-contained pinned RHVoice native C++ module (`8a819d0b481bb40c4c62f5293d1997e5918625c9`, static `c++_static`, no `-DHTS_EMBEDDED`, 16KB page-aligned ELF, zero bundled data) and verified `arm64-v8a` and `armeabi-v7a` `.so` outputs + JNI exports via NDK 25.2; added R8 keep rules and CI native build/verify steps.
  2. Implemented isolated `android:process=":tts"` `VianboardTtsService` (Direct Boot aware, no `INTERNET` permission), `App.kt` `:tts` short-circuit, exported System TTS activities (`CheckTtsDataActivity`, `GetTtsSampleTextActivity`, `TtsInstallDataActivity`, `TtsSettingsActivity`), lazy `RhVoiceEngineManager` (chunked `SynthesisCallback`, `onStop()` mid-stream abort, idle unload, `onTrimMemory`, non-empty `config/` dir), and strict SAF `.zip` `TtsPackageManager` (ZipSlip/size/format validation, atomic backup/rollback swap, cross-process `FileLock` + `ACTION_UNLOAD_ENGINE`).
  3. Added Compose M3 `TextToSpeechScreen` reachable from Main Settings and Android System TTS Settings, zero-PII `TtsDiagnostics` integrated into `LogCatcher` & `LogKeeperActivity` (`TTS` subsystem filter), and 10 Robolectric tests in `TtsIntegrationTest`.
- **How it was verified**:
  - Local Gradle/Robolectric/NDK/R8/lintVital/applet verification only (offline Robolectric SDK 36 jar via `JAVA_TOOL_OPTIONS`):
    - **124/124** tests PASSED (`0` failures, `0` errors, `0` skipped) across **20 suites** including all **10/10** tests in `TtsIntegrationTest` (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [10], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [6], `SpellCheckerTest` [2], `StabilizationHardeningTest` [11], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `TtsIntegrationTest` [10], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [18]).
    - Dual-ABI CMake/NDK verification (`libRHVoice_jni.so` for `arm64-v8a` and `armeabi-v7a`), `./gradlew :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon --console=plain`, and `compile_applet` all succeeded.
  - **Not tested locally**: Live on-device audio playback (`SynthesisCallback` -> `AudioTrack`), physical Android System TTS Engine selection, real RHVoice English+CLB/BDL ZIP archives downloaded externally, and `:tts` runtime RAM/latency on hardware (no emulator/ADB available).
- **Deviation from requested**: None.
- **Known issue or follow-up needed**: Test SAF ZIP import with real RHVoice English, CLB, and BDL ZIP packages and verify system TTS audio synthesis on device after GitHub Actions CI APK build.

### Receipt 008-14
- **Timestamp**: 2026-12-08T13:50:00-08:00
- **Requested**:
  - Final RHVoice Compliance Audit before export across all 12 conditions (verifying engine exclusivity, zero `INTERNET`/URLs/bundled data, SAF-only ZIP import, no `-DHTS_EMBEDDED` + valid `config_path`, `SynthesisCallback` playback/cancellation, `:tts` isolation, Voice Input/Whisper invariance, atomic ZIP staging/rollback, zero-PII/URI logging, dual ARM ABIs + CI build, docs/blueprint/receipts sync, and clean export credentials/packages).
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/tts/TtsDiagnostics.kt`
  - `app/src/main/java/helium314/keyboard/tts/TtsPackageManager.kt`
  - `app/src/test/java/helium314/keyboard/tts/TtsIntegrationTest.kt`
  - `README.md`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was actually done**:
  1. Inspected source, manifest, CMake/JNI, `.github/workflows/build-apk.yml`, `App.kt`, Voice/Whisper services, `.gitignore`, and workspace root against all 12 audit criteria.
  2. Closed a Condition 9 URI-leak gap on disk: added `URI_SCRUB_REGEX` scrubbing (`content://`, `file://`, `http://`, `https://` -> `<redacted-uri>`) in `TtsDiagnostics.kt` (`write()`, stack traces, and `updateStatus()`), stopped forwarding raw `Throwable` instances to `android.util.Log.e/w`, and updated `TtsPackageManager.kt` (`importPackage`, `importFromStream`, `deletePackage`) to log only exception class names or URI-scrubbed failure messages (`sanitizeFailureReason`).
  3. Extended `TtsIntegrationTest.kt` (`rhVoiceEngineManager_enforcesNonEmptyConfigStopsCleanlyUnloadsOnTrimAndLogsZeroPii`) to verify `content://...secret_voice.zip` URIs never enter `TtsDiagnostics` or `LogCatcher.getCombinedLogs()`.
  4. Updated `README.md` with Section 7 (`Offline Text-to-Speech (RHVoice)`) and updated `Diagnostics & Log Keeper` zero-PII scope; synced `BLUEPRINT.md` and `receipts/RECEIPTS_008.md`.
- **How it was verified**:
  - Local Gradle/Robolectric/R8/lintVital/applet verification only (offline Robolectric SDK 36 jar via `JAVA_TOOL_OPTIONS`):
    - **124/124** tests PASSED (`0` failures, `0` errors, `0` skipped) across **20 suites** including **10/10** in `TtsIntegrationTest` (`BackupCryptoTest` [7], `ChevronIncognitoToggleTest` [5], `DesktopShortcutsTest` [6], `InputTest` [6], `KdbxAttachmentTest` [1], `KeySpecParserTest` [2], `KeyboardHintsAndNumberRowTest` [4], `LayoutTest` [1], `LiteDictionaryDropTest` [1], `PrivacyVaultPillTest` [10], `SaveGestureDataTest` [3], `SecurityVaultManagementTest` [6], `SpellCheckerTest` [2], `StabilizationHardeningTest` [11], `StabilizationRegressionTest` [11], `SubtypeTest` [2], `TtsIntegrationTest` [10], `VaultLockoutTest` [7], `VoiceActionsTest` [11], `WhisperWorkerSplitTest` [18]).
    - `./gradlew :app:assembleMinifiedDebug :app:lintVitalMinifiedDebug --no-daemon --console=plain` and `compile_applet` both succeeded cleanly after all Kotlin/test/doc edits.
  - **Not tested locally**: GitHub Actions workflow execution, physical-device/emulator `libRHVoice_jni.so` loading, real SAF English/CLB/BDL ZIP imports, live Android System TTS playback, mid-utterance `Stop`, and idle RAM unloading.
- **Deviation from requested**: None.
- **Known issue or follow-up needed**:
  - Condition 11 finding: `MASTER_PLAN.md` does not exist at repo root (only historical notes in `receipts/RECEIPTS_001.md`/`002.md`); not created unprompted.
  - Condition 12 finding: Gitignored local container files `debug.keystore`, `debug.keystore.base64`, `.env` (0 bytes), and `.build-outputs/app-debug.apk`, plus fallback `"android"`/`"androiddebugkey"` strings in `app/build.gradle.kts` (`lines 34-36`) remain on disk (covered by `.gitignore` for Git push, left untouched per system keystore/signingConfig rules; verify excluded from ZIP archive if exporting via ZIP).

### Receipt 008-15
- **Timestamp**: 2026-12-10
- **Requested**:
  - Complete the deferred RHVoice `:tts` process startup isolation so Android's dedicated TTS process does not initialize the keyboard's general application startup stack.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/latin/App.kt`
  - `app/src/test/java/helium314/keyboard/tts/TtsIntegrationTest.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was changed**:
  1. Changed `App.onCreate()` to resolve the process name once and return before all keyboard/general startup initialization for both `:voice` and `:tts`.
  2. Preserved the existing `:voice` lightweight behavior and the main process's full startup path. The TTS service remains separately registered in the manifest and continues using its own context-based RHVoice storage, preferences, package state, diagnostics, and lazy engine manager.
  3. Added regression assertions proving `:voice` and `:tts` skip keyboard-stack initialization, the main process does not, and an unknown process name fails open.
  4. Updated the Phase 128 blueprint entry. No Autofill, manifest, package-import, native-engine, permission, or UI changes were made.
- **Verification status**:
  - Source-level dependency audit confirmed the service startup path uses Android `Context`, `TtsPaths`, `TtsPrefsStore`, `TtsPackageManager` read paths, `TtsDiagnostics`, and `RhVoiceEngineManager`; it does not require `Settings`, `SubtypeSettings`, `RichInputMethodManager`, or `Defaults` initialization.
  - `TtsPackageManager` uses `LogCatcher` only in import/delete operations initiated by the main-process settings UI; the TTS service's readiness/voice-resolution read paths do not call those logging methods. TTS runtime diagnostics remain in the dedicated TTS diagnostic files.
  - Automated verification is pending the GitHub Actions run for the new commit. No physical-device speech, memory, or process inspection has been performed.
- **Deviation / follow-up**:
  - None. Keep the PR draft and unmerged. On-device QA must confirm the service starts, reads imported packages/preferences, speaks on demand, stops/unloads, and does not start the IME stack in `:tts`.


### Receipt 008-16
- **Timestamp**: 2026-12-10
- **Requested**:
  - Group Voice Input and Text-to-Speech beneath a new Audio item on the main Settings page, with Audio and both child screens remaining separate pages.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/settings/screens/AudioSettingsScreen.kt` (new)
  - `app/src/main/java/helium314/keyboard/settings/screens/MainSettingsScreen.kt`
  - `app/src/main/java/helium314/keyboard/settings/SettingsNavHost.kt`
  - `app/src/main/res/values/strings.xml`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was changed**:
  1. Added an Audio landing screen with separate Voice Input and Text-to-Speech navigation rows.
  2. Replaced the two top-level main Settings rows with one Audio row.
  3. Added the Audio navigation destination while retaining the existing Voice Input and Text-to-Speech destinations.
  4. Left Android's `TtsSettingsActivity` routing untouched; its `screen` extra still targets Text-to-Speech directly.
  5. Did not modify either feature screen, Whisper/RHVoice engines, workers, manifests, permissions, or Autofill.
- **Verification status**:
  - Source edits were checked for exact route/callback anchors before writing.
  - Pending branch read-back, GitHub Actions build/test, and on-device navigation checks. No runtime verification is claimed by this receipt.
- **Deviation / follow-up**:
  - None. Keep PR #1 draft and unmerged. On device, verify Main Settings → Audio → Voice Input and Main Settings → Audio → Text-to-Speech, back navigation, and Android System TTS Settings opening directly on Text-to-Speech.


### Receipt 008-17
- **Timestamp**: 2026-12-10
- **Requested**:
  - Implement the agreed native Android Autofill integration using the existing Security Vault, strict app/domain matching, configured authentication, and a 30-second authorization window. Keep the change limited to required files.
- **Exact files touched**:
  - `app/src/main/AndroidManifest.xml`
  - `app/src/main/java/helium314/keyboard/latin/App.kt`
  - `app/src/main/java/helium314/keyboard/security/VaultSessionManager.kt`
  - `app/src/main/java/helium314/keyboard/security/VaultLockoutStore.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillAuthActivity.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillAuthorizationManager.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillDatasetFactory.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillMatchPolicy.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillPatternView.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillStructureParser.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillVaultReader.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/autofill/VianboardAutofillService.kt` (new)
  - `app/src/main/java/helium314/keyboard/security/vault/crypto/VaultCryptoManager.kt`
  - `app/src/main/res/values/strings.xml`
  - `app/src/main/res/xml/autofill_service.xml` (new)
  - `app/src/test/java/helium314/keyboard/VaultLockoutTest.kt`
  - `app/src/test/java/helium314/keyboard/latin/AutofillProcessIsolationTest.kt` (new)
  - `app/src/test/java/helium314/keyboard/security/autofill/AutofillAuthorizationManagerTest.kt` (new)
  - `app/src/test/java/helium314/keyboard/security/autofill/AutofillMatchPolicyTest.kt` (new)
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was changed**:
  1. Registered the native Autofill provider and authentication activity in a dedicated `:autofill` process, excluded from keyboard-stack initialization.
  2. Added read-only access to existing vault rows and strict package/domain matching; ambiguous structures and cross-origin forms fail closed. New-password and confirmation fields are not selected as login-password targets.
  3. Added username/password dataset construction with per-dataset authentication. Account labels show only title and username; passwords are decrypted only after successful authentication. Pattern entry preserves the existing default stealth rendering.
  4. Added a 30-second process-local Autofill authorization that does not modify the normal Security Vault session. The grant is tied to a cross-process lockout generation; a new lockout or an explicit lockout reset invalidates it, and process death/cancellation/expiry clears it.
  5. Added a no-key-generation decryption path so missing Android Keystore material cannot be silently replaced by a new empty key during Autofill.
  6. Moved the existing brute-force attempt/lockout state to a private cross-process lock-protected metadata file, with migration/mirroring of existing preference values. This prevents the isolated Autofill process and main process from maintaining stale independent lockout counters. The file contains only counters/deadlines/generation, not credentials.
  7. Kept save/update prompts, TOTP, AccessibilityService, and continuous scanning out of scope. API 24–25 continue to use manual vault access.
  8. Added focused tests for package/domain matching, authorization-generation invalidation, Autofill process isolation, and lockout state consistency.
- **Verification status**:
  - Repository source and current branch were inspected before editing.
  - Code and focused tests have been committed and read back from the branch. The existing APK workflow was extended to execute the new focused tests as well as the existing TTS integration test; the resulting GitHub Actions run is pending.
  - No local Gradle build, emulator run, or physical-device Autofill test has been performed in this environment. Do not treat this receipt as runtime verification.
- **Deviation / follow-up**:
  - The cross-process lockout metadata change was added because a dedicated `:autofill` process would otherwise have a separate stale in-memory brute-force counter. A monotonic lockout generation is included so an active 30-second Autofill grant is invalidated when a new lockout begins or is explicitly reset.
  - Keep PR #1 draft and unmerged. On-device QA must verify enabling Vianboard under Android Settings → Passwords & accounts (Autofill service), app and website matches, primary and backup authentication methods, 30-second expiry, lockout invalidation, cancellation, process death, and API 24–25 manual fallback.


### Receipt 008-18
- **Timestamp**: 2026-12-10
- **Requested**:
  - Continue the Security Vault Autofill implementation, fix the observed Kotlin compilation failure, and close security-review gaps without expanding feature scope.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillAuthActivity.kt`
  - `app/src/main/java/helium314/keyboard/security/VaultLockoutStore.kt`
  - `app/src/main/java/helium314/keyboard/security/autofill/AutofillStructureParser.kt`
  - `app/src/test/java/helium314/keyboard/security/autofill/AutofillStructureParserTest.kt` (new)
  - `.github/workflows/build-apk.yml`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What was changed**:
  1. Replaced the unresolved AutofillManager.EXTRA_AUTHENTICATION_RESULT SDK reference with the documented API 26+ platform intent-extra key. No SDK, dependency, or build-tool version was changed.
  2. Changed cross-process lockout-generation read failure to return -1, which the Autofill authorization manager already rejects. This prevents an unavailable/corrupt lockout state from being mistaken for a valid authorization generation.
  3. Changed the AssistStructure parser to collect distinct candidate Autofill IDs and fail closed when more than one username or password target exists. It no longer silently selects the first of multiple candidate fields.
  4. Added parser ambiguity regression tests and wired the suite into the existing GitHub Actions unit-test task.
- **Verification status**:
  - Source changes are prepared for commit on fix/rhvoice-native-build, the head branch of draft PR #1. The PR targets main, so its existing pull-request workflow should run on the push.
  - No successful build, test run, APK artifact, or device QA is claimed until GitHub Actions completes and its artifacts/results are inspected.
- **Deviation / follow-up**:
  - No new Autofill feature was added. Save/update prompts, TOTP, AccessibilityService, and continuous scanning remain out of scope.
  - Device QA remains required for provider enablement, strict package/domain matching, primary and backup authentication, account selection, cancellation, lockout invalidation, 30-second expiry, process death, actual field filling, and API 24–25 manual fallback.


### Receipt 008-19
- **Timestamp**: 2026-12-10
- **Requested**:
  - Close the audit finding where changing Security Vault authentication credentials or settings could leave a previously issued 30-second Autofill authorization valid.
- **Exact files touched**:
  - `app/src/main/java/helium314/keyboard/security/VaultLockoutStore.kt`
  - `app/src/main/java/helium314/keyboard/security/VaultSessionManager.kt`
  - `app/src/test/java/helium314/keyboard/VaultLockoutTest.kt`
  - `BLUEPRINT.md`
  - `receipts/RECEIPTS_008.md`
- **What changed**:
  1. Added `VaultLockoutStore.invalidateAuthorization()`, which always increments the cross-process generation under the existing file lock, without resetting failed attempts or extending/clearing an active lockout.
  2. Exposed the operation through `VaultSessionManager.invalidateAutofillAuthorization()`.
  3. Wired revocation after master/Security Vault pattern saves and clearing, separate-pattern mode changes, primary/backup unlock-method changes, biometric/device-PIN enablement changes, and global/Security Vault gatekeeper changes.
  4. Made revocation a prerequisite for authentication-setting mutation. If the cross-process generation cannot be durably advanced, the setting/pattern change is blocked; subsequent generation reads also return the invalid sentinel and Autofill rejects the grant.
  5. Added a regression test proving a biometric-setting change is blocked when the cross-process lock file cannot be acquired, and that the lockout state recovers after the simulated failure is removed.
  5. Added regression tests covering pattern changes, authentication method and gatekeeper changes, and preservation of failed-attempt counters.
- **Verification status**:
  - Source files and exact branch were inspected before editing.
  - Changes were committed sequentially to `fix/rhvoice-native-build`; branch read-back and GitHub Actions verification are pending.
  - No emulator or physical-device test has been performed. No device QA is claimed.
- **Deviation / follow-up**:
  - No change to the 30-second authorization duration or its process-wide scope.
  - Keep PR #1 draft and unmerged. After CI passes, perform the physical-device Autofill checklist: provider enablement, app/site matching, primary and backup authentication, immediate grant invalidation after authentication-setting changes, cancellation, lockout, expiry, process death, and actual username/password filling.


### Receipt 008-20
- **Timestamp**: 2026-12-10
- **Requested**:
  - Generalise the existing RHVoice English voice-package importer only. Keep the working app and English language support; do not add languages, bundle voice models, or introduce network downloads.
- **Exact files touched**:
  - app/src/main/java/helium314/keyboard/tts/TtsVoiceOption.kt
  - app/src/main/java/helium314/keyboard/tts/TtsPaths.kt
  - app/src/main/java/helium314/keyboard/tts/TtsPackageManager.kt
  - app/src/main/java/helium314/keyboard/tts/TtsPrefsStore.kt
  - app/src/main/java/helium314/keyboard/tts/VianboardTtsService.kt
  - app/src/main/java/helium314/keyboard/tts/TtsSystemActivities.kt
  - app/src/main/java/helium314/keyboard/settings/screens/TextToSpeechScreen.kt
  - app/src/main/res/values/strings.xml
  - app/src/test/java/helium314/keyboard/tts/TtsIntegrationTest.kt
  - BLUEPRINT.md
  - receipts/RECEIPTS_008.md
- **What changed**:
  1. Added a generic additional-English-voice package type while preserving the existing CLB and BDL package types and storage locations.
  2. Package validation now accepts a bounded safe voice identifier from voice.info instead of an allowlist of only CLB/BDL. It still requires language=English, valid voice data at the supported 16 kHz or 24 kHz sample-rate layouts, and the existing archive safety limits.
  3. Additional voices are stored independently below the existing RHVoice data/voices directory. Installed voice discovery scans and validates those individual package directories.
  4. Voice options derive Android TTS identifiers, optional locale/country, and display labels from package metadata. When country is absent from voice.info, the option uses a language-only English locale rather than assuming US English. The service dynamically enumerates installed English voices and resolves requested/default voices by installed package identity. Android CHECK_TTS_DATA reports dynamic installed voices and retains legacy CLB/BDL unavailable entries.
  5. Settings now exposes import, replace, remove, and default selection for additional English voice packages. The persisted default voice setting accepts a validated dynamic voice name while retaining legacy CLB/BDL canonicalization.
  6. Package replacement retains staging, cross-process lock, backup/rollback, generation bump, and native engine unload. No network permission or download code was added.
  7. Added integration tests for importing a synthetic SLT package, retaining CLB compatibility, dynamic selection/fallback/removal, an English voice with a non-US locale, and an upstream-style voice.info without country metadata.
- **Verification status**:
  - Changes are committed on fix/rhvoice-native-build, the head branch of existing draft PR #1; main is unchanged and PR #1 remains unmerged.
  - GitHub Actions for the final documentation commit must complete successfully before claiming CI verification. No local Gradle build or device test was performed by the assistant.
  - Synthetic package tests do not prove compatibility with a real upstream SLT/Alan/Ksp archive. The first real package import and actual synthesis must be tested on device.
- **Boundaries / follow-up**:
  - English only. No new voice model, no non-English language support, no model training, no network catalog/downloader, and no APK voice assets.
  - Keep existing voice ZIP format and supported sample-rate validation; archives using another layout/rate remain rejected until separately verified.
  - Preserve PR #1 as draft and unmerged. Device QA: import an actual compatible English voice ZIP, confirm it appears in Android TTS voice selection, synthesize a sample, replace/remove it, and verify CLB/BDL still work.
