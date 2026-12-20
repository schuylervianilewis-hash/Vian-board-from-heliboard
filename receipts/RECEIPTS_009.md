# RECEIPTS_009.md

> Append-only implementation receipts for the Vianboard Android keyboard repository.
> Started 2026-12-20 after RECEIPTS_008.md. RECEIPTS_008.md is left untouched; it is already beyond its stated 500-line target, so all new receipts begin here.
> Source branch: `fix/rhvoice-native-build`
> Base before this implementation: `c0f6c49443a6827f6457447ff515239fed1cd520`
> Verified code commit: `95c9618d8514328c820f9dc361de051551ec6af6`
> PR: [#1 — fix/rhvoice-native-build → main](https://github.com/schuylervianilewis-hash/Vian-board-from-heliboard/pull/1) (remains draft; not merged).

## Receipt 009-01 — TTS, worker-process isolation & Autofill authorization

**Scope**
- Preserve on-demand TTS, STT, and Autofill. Android reclaiming idle cached processes is expected; no permanent service residency or anti-reclamation behavior was introduced.
- Fix the TTS integration test compilation error without widening production API visibility.
- Compare the older Autofill feature branch with the current development branch and reconcile only justified behavior.

**Changes**
- Updated `TtsIntegrationTest.kt` to use the public service contract.
- Added `AutofillProcessIsolationTest.kt` coverage for the dedicated `:tts` and `:voice` worker process startup path.
- Added Autofill authorization clear/expiry regression coverage and immediate authorization-grant revocation when an Autofill request is cancelled.
- Kept `fix/rhvoice-native-build` as the candidate baseline. The older `feature/security-vault-autofill` branch was compared, not merged wholesale; the current branch's process isolation and lockout-generation revocation remain authoritative.
- Sanitized VaultSessionManager diagnostics to avoid dynamic session data and exception messages.

**Files**
- `app/src/main/java/helium314/keyboard/security/VaultSessionManager.kt`
- `app/src/main/java/helium314/keyboard/security/autofill/AutofillAuthorizationManager.kt`
- `app/src/main/java/helium314/keyboard/security/autofill/VianboardAutofillService.kt`
- `app/src/test/java/helium314/keyboard/latin/AutofillProcessIsolationTest.kt`
- `app/src/test/java/helium314/keyboard/security/autofill/AutofillAuthorizationManagerTest.kt`
- `app/src/test/java/helium314/keyboard/tts/TtsIntegrationTest.kt`

## Receipt 009-02 — Favorites and local bookmark metadata

**Changes**
- Added a separate local bookmark metadata table keyed by entry UUID, independent of KDBX content.
- Favorites is the default Security Vault Explorer filter; All, Recent, and Folders remain.
- Favorites contains bookmarked entries only and has its own empty state.
- Added a bookmark toggle beside entry information without hijacking card edit/select/long-press interactions.
- Matching UUIDs preserve bookmarks across successful imports; orphan bookmarks are pruned only after successful replacement.

**Files**
- `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDao.kt`
- `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDatabase.kt`
- `app/src/main/java/helium314/keyboard/security/vault/ui/AccordionFolderAdapter.kt`
- `app/src/main/java/helium314/keyboard/security/vault/ui/SecurityVaultExplorerView.kt`
- `app/src/main/res/layout/security_vault_explorer_view.xml`
- `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesComponents.kt`
- `app/src/main/java/helium314/keyboard/settings/screens/KdbxEntriesScreen.kt`

## Receipt 009-03 — Vault read safety, Keystore failure handling & transactional KDBX recovery

**Changes**
- Replaced silent empty-list/zero-count fallbacks with strict read results consumed by the Vault UI.
- Added an app-private initialization marker to distinguish a missing previously initialized database from a genuinely new empty Vault.
- Made decryption require the existing Keystore key; missing key aliases fail closed and the UI surfaces a warning.
- Added KDBX import preview counts and explicit replacement confirmation for populated local Vaults.
- Added insert-result checks for bulk group, entry, and attachment writes. SQLite `insert()` can return `-1` without throwing; replacement now treats that as failure.
- Added validated pre-import snapshots containing database/WAL/attachments, a restore action, transaction rollback, and snapshot restoration after failed replacement. The rollback regression deliberately overwrites an attachment UUID before provoking an invalid attachment reference, then verifies the original file is restored.
- Failed imports into a previously empty Vault clean newly staged attachment files.
- Export/read failures are surfaced rather than silently producing an empty KDBX.

**Files**
- `app/src/main/java/helium314/keyboard/security/vault/crypto/VaultCryptoManager.kt`
- `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDao.kt`
- `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDatabase.kt`
- `app/src/main/java/helium314/keyboard/security/vault/engine/KdbxRepository.kt`
- `app/src/main/java/helium314/keyboard/settings/screens/SecurityVaultScreen.kt`
- `app/src/test/java/helium314/keyboard/SecurityVaultManagementTest.kt`

**Safety boundary**
- The local snapshot is not a portable backup, does not contain the Android Keystore key, and cannot survive app-data clearing or uninstall.
- Standard modular backup archives still exclude the Security Vault database and credentials. Users need a separate external KDBX export for recovery.
- No four-week TTL or scheduled cleanup was found; the original device incident's cause remains unknown.

## Receipt 009-04 — Backup/Restore UI, README, Log Keeper hygiene & CI verification

**Changes**
- Updated both KDBX import entry points to share the preview/confirmation flow.
- Backup & Restore now explicitly says standard app archives exclude Security Vault credentials.
- Added minimal README descriptions for RHVoice offline TTS and Android Security Vault Autofill, plus the agreed AI-assistance attribution.
- Sanitized Log Keeper diagnostics in touched Vault/KDBX/authentication paths: no credentials, entry UUIDs, filenames, file URIs, dynamic counts, or exception messages.
- Expanded the CI focused-test command to include Security Vault management tests and worker-process/Autofill authorization tests.

**Files**
- `.github/workflows/build-apk.yml`
- `README.md`
- `app/src/main/java/helium314/keyboard/security/VaultSessionManager.kt`
- `app/src/main/java/helium314/keyboard/security/vault/crypto/VaultCryptoManager.kt`
- `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDao.kt`
- `app/src/main/java/helium314/keyboard/security/vault/data/SecurityVaultDatabase.kt`
- `app/src/main/java/helium314/keyboard/security/vault/engine/KdbxRepository.kt`
- `app/src/main/java/helium314/keyboard/settings/screens/BackupRestoreScreen.kt`
- `app/src/main/java/helium314/keyboard/settings/screens/SecurityVaultScreen.kt`

**Verification — GitHub Actions run 50661965659**
- Workflow conclusion: **success**.
- Native LatinIME, Whisper, and RHVoice build: passed.
- Whisper ABI checks: `arm64-v8a` and `armeabi-v7a`: passed.
- RHVoice ABI checks: `arm64-v8a` and `armeabi-v7a`: passed.
- Focused TTS, Autofill, Vault lockout, process-isolation, and Security Vault management test task: passed (`testDebugUnitTest` completed successfully).
- Debug APK: built and uploaded; 23,481,692 bytes.
- Minified Debug APK: built and uploaded; 10,153,799 bytes.
- Release signing: intentionally skipped because signing secrets are absent. The Release artifact upload step tolerated the missing file; no Release APK exists in this run.
- Existing deprecation/unchecked-operation warnings remain; they were not expanded into unrelated cleanup.
- No physical Android device was available for installation or on-device QA.

**Artifacts**
- [Debug APK artifact](https://github.com/schuylervianilewis-hash/Vian-board-from-heliboard/actions/runs/50661965659/artifacts/17380324718) — SHA-256 `b0859f8665ad9fdc4438fa5bdb15b8651810ab9ffcffccb148cc12f8379c5baf`.
- [Minified Debug APK artifact](https://github.com/schuylervianilewis-hash/Vian-board-from-heliboard/actions/runs/50661965659/artifacts/17381225326) — SHA-256 `04ff0b21b16516fe6aeb6a4f62fb43a00960f6e2a2fd98030ab364cb22bcba76`.
- Both artifacts expire 2027-01-03.

**Outstanding**
- Physical-device QA for Favorites/bookmarks, KDBX preview/cancel/confirm/restore, attachment rollback, missing-database/key warnings, Autofill auth/cancellation/expiry, and TTS/STT process startup/recovery.
- Configure release-signing secrets before expecting a signed Release APK.
- Review the draft PR; do not merge to main until device QA and user approval.
