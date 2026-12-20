// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.net.Uri
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.App
import helium314.keyboard.latin.utils.LogCatcher
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsIntegrationTest {

    private lateinit var context: Context

    @BeforeTest
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LogCatcher.init(context)
        LogCatcher.setEnabled(true)
        LogCatcher.clearLogs()
        TtsPackageManager.clearAllPackages(context)
        TtsPaths.settingsFile(context).delete()
        TtsPaths.statusFile(context).delete()
        TtsDiagnostics.clear(context)
    }

    @AfterTest
    fun tearDown() {
        TtsPackageManager.clearAllPackages(context)
        TtsPaths.settingsFile(context).delete()
        TtsPaths.statusFile(context).delete()
        TtsDiagnostics.clear(context)
        LogCatcher.clearLogs()
    }

    @Test
    fun app_identifiesTtsWorkerProcessNameSafely() {
        assertFalse(App.isTtsWorkerProcess(context))
        assertTrue(App.isTtsWorkerProcessName("shura.keyboard:tts", "shura.keyboard"))
        assertTrue(App.isTtsWorkerProcessName("any.pkg:tts", "other.pkg"))
        assertFalse(App.isTtsWorkerProcessName("shura.keyboard:voice", "shura.keyboard"))
        assertFalse(App.isTtsWorkerProcessName("shura.keyboard", "shura.keyboard"))
        assertFalse(App.isTtsWorkerProcessName(null, "shura.keyboard"))
        assertFalse(App.shouldInitializeKeyboardStack("shura.keyboard:tts", "shura.keyboard"))
        assertFalse(App.shouldInitializeKeyboardStack("shura.keyboard:voice", "shura.keyboard"))
        assertTrue(App.shouldInitializeKeyboardStack("shura.keyboard", "shura.keyboard"))
        // Unknown process names fail open to preserve normal application startup.
        assertTrue(App.shouldInitializeKeyboardStack(null, "shura.keyboard"))
    }

    @Test
    fun manifest_declaresIsolatedTtsServiceActivitiesAndZeroInternetPermission() {
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES
        )
        val permissions = pkgInfo.requestedPermissions.orEmpty().toList()
        assertFalse(
            "android.permission.INTERNET" in permissions,
            "Offline TTS must not add INTERNET permission"
        )

        val ttsComponent = ComponentName(context.packageName, VianboardTtsService::class.java.name)
        val serviceInfo = pm.getServiceInfo(ttsComponent, PackageManager.GET_META_DATA)
        assertTrue(serviceInfo.exported)
        assertEquals("${context.packageName}:tts", serviceInfo.processName)
        assertNotNull(serviceInfo.metaData)
        assertTrue(serviceInfo.metaData.containsKey("android.speech.tts"))

        val ttsServices = pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        assertTrue(ttsServices.any { it.serviceInfo.name == VianboardTtsService::class.java.name })

        val checkResolve = pm.queryIntentActivities(Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA), 0)
        assertTrue(checkResolve.any { it.activityInfo.name == CheckTtsDataActivity::class.java.name })

        val sampleResolve = pm.queryIntentActivities(Intent(TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT), 0)
        assertTrue(sampleResolve.any { it.activityInfo.name == GetTtsSampleTextActivity::class.java.name })

        val installResolve = pm.queryIntentActivities(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA), 0)
        assertTrue(installResolve.any { it.activityInfo.name == TtsInstallDataActivity::class.java.name })
    }

    @Test
    fun ttsPackageManager_importsValidArchivesUnwrapsFoldersAndReportsReady() {
        assertFalse(TtsPackageManager.getInstalledSummary(context).isReady)

        val englishZip = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=3\n",
            "tok.fst" to "fst-binary",
            "g2p.dt" to "dt-binary"
        )
        val clbZip = createZipBytes(
            "rhvoice-clb/voice.info" to "name=Clb\nlanguage=English\nformat=4\nrevision=5\n",
            "rhvoice-clb/24000/voice.data" to "hts-voice-data",
            "rhvoice-clb/24000/bpf.txt" to "bpf-data",
            "rhvoice-clb/16000/voice.data" to "hts-voice-data-16k",
            "rhvoice-clb/16000/bpf.txt" to "bpf-data-16k"
        )
        val bdlZip = createZipBytes(
            "voice.info" to "name=Bdl\nlanguage=English\nformat=4\nrevision=2\n",
            "16000/voice.data" to "bdl-hts-data",
            "16000/bpf.txt" to "bdl-bpf"
        )

        val enRes = TtsPackageManager.importFromStream(context, ByteArrayInputStream(englishZip), TtsPackageType.ENGLISH_LANGUAGE)
        assertTrue(enRes.isSuccess)
        assertFalse(TtsPackageManager.getInstalledSummary(context).isReady)

        val clbRes = TtsPackageManager.importFromStream(context, ByteArrayInputStream(clbZip), TtsPackageType.VOICE_CLB)
        assertTrue(clbRes.isSuccess)
        val clbInfo = clbRes.getOrThrow()
        assertEquals(listOf(16000, 24000), clbInfo.sampleRates)
        assertEquals("5", clbInfo.dataRevision)

        val bdlRes = TtsPackageManager.importFromStream(context, ByteArrayInputStream(bdlZip), TtsPackageType.VOICE_BDL)
        assertTrue(bdlRes.isSuccess)

        val summary = TtsPackageManager.getInstalledSummary(context)
        assertTrue(summary.isReady)
        assertEquals(listOf(TtsVoiceOption.CLB, TtsVoiceOption.BDL), summary.installedVoiceOptions)
        assertEquals(TtsVoiceOption.CLB, TtsPackageManager.resolvePreferredVoice(context))
    }

    @Test
    fun ttsPackageManager_importsArbitraryEnglishVoiceAndPreservesLegacyVoices() {
        val englishZip = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=1\n",
            "tok.fst" to "fst"
        )
        val clbZip = createZipBytes(
            "voice.info" to "name=Clb\nlanguage=English\ncountry=USA\ngender=female\nformat=4\nrevision=1\n",
            "24000/voice.data" to "clb-data",
            "24000/bpf.txt" to "clb-bpf"
        )
        val sltZip = createZipBytes(
            "rhvoice-slt/voice.info" to "name=SLT\nlanguage=English\ncountry=USA\ngender=female\nformat=4\nrevision=7\n",
            "rhvoice-slt/24000/voice.data" to "slt-data",
            "rhvoice-slt/24000/bpf.txt" to "slt-bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(englishZip)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(clbZip), TtsPackageType.VOICE_CLB).isSuccess)

        val imported = TtsPackageManager.importFromStream(
            context,
            ByteArrayInputStream(sltZip),
            TtsPackageType.VOICE_OTHER
        )
        assertTrue(imported.isSuccess)
        val slt = imported.getOrThrow()
        assertEquals("SLT", slt.voiceName)
        assertEquals("eng-USA-slt", slt.voiceOption?.systemVoiceName)
        assertEquals("7", slt.dataRevision)
        assertTrue(File(slt.path).isDirectory)

        val summary = TtsPackageManager.getInstalledSummary(context)
        assertTrue(summary.isReady)
        assertEquals(listOf("Clb", "SLT"), summary.voices.map { it.voiceName }.sorted())
        assertTrue(summary.installedVoiceOptions.any { it.rhvoiceName == "SLT" })

        TtsPrefsStore.setDefaultVoiceName(context, "SLT")
        assertEquals("SLT", TtsPackageManager.resolvePreferredVoice(context)?.rhvoiceName)
        assertTrue(TtsPackageManager.deletePackage(context, slt))
        assertEquals("Clb", TtsPrefsStore.read(context).defaultVoiceName)
        assertEquals(listOf("Clb"), TtsPackageManager.getInstalledSummary(context).voices.map { it.voiceName })
    }

    @Test
    fun vianboardTtsService_enumeratesEnglishVoicesUsingPackageLocaleMetadata() {
        val englishZip = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=1\n",
            "tok.fst" to "fst"
        )
        val clbZip = createZipBytes(
            "voice.info" to "name=Clb\nlanguage=English\ncountry=USA\ngender=female\nformat=4\nrevision=1\n",
            "24000/voice.data" to "clb-data",
            "24000/bpf.txt" to "clb-bpf"
        )
        val alanZip = createZipBytes(
            "voice.info" to "name=Alan\nlanguage=English\ncountry=GBR\ngender=male\nformat=4\nrevision=2\n",
            "24000/voice.data" to "alan-data",
            "24000/bpf.txt" to "alan-bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(englishZip)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(clbZip)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(alanZip), TtsPackageType.VOICE_OTHER).isSuccess)

        val service = Robolectric.buildService(VianboardTtsService::class.java).create().get()
        assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, service.onIsLanguageAvailable("en", "GB", null))
        assertEquals(TextToSpeech.SUCCESS, service.onIsValidVoiceName("eng-GBR-alan"))
        assertEquals("eng-GBR-alan", service.onGetDefaultVoiceNameFor("en", "GBR", null))
        assertTrue(service.onGetVoices().any { it.name == "eng-GBR-alan" && it.locale.country == "GB" })
        service.onDestroy()
    }

    @Test
    fun vianboardTtsService_doesNotInventCountryForStandardVoiceInfo() {
        val englishZip = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=1\n",
            "tok.fst" to "fst"
        )
        // Standard upstream voice.info files often omit country; the importer must not label these voices US.
        val voiceZip = createZipBytes(
            "voice.info" to "name=Evgeniy-Eng\nlanguage=English\ngender=male\nformat=4\nrevision=0\n",
            "16000/voice.data" to "voice-data",
            "16000/bpf.txt" to "voice-bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(englishZip)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(voiceZip), TtsPackageType.VOICE_OTHER).isSuccess)

        val option = TtsPackageManager.getInstalledSummary(context).installedVoiceOptions.single()
        assertEquals("eng-evgeniy-eng", option.systemVoiceName)
        assertEquals("", option.locale.country)

        val service = Robolectric.buildService(VianboardTtsService::class.java).create().get()
        assertEquals(TextToSpeech.LANG_AVAILABLE, service.onIsLanguageAvailable("en", "US", null))
        assertEquals(TextToSpeech.SUCCESS, service.onIsValidVoiceName("eng-evgeniy-eng"))
        assertEquals("eng-evgeniy-eng", service.onGetDefaultVoiceNameFor("en", "US", null))
        // Verify the public voice metadata instead of calling TextToSpeechService.onGetLanguage(),
        // which is protected and intentionally unavailable to this test class.
        assertTrue(service.onGetVoices().any { it.name == "eng-evgeniy-eng" && it.locale.country.isBlank() })
        service.onDestroy()
    }

    @Test
    fun ttsPackageManager_rejectsZipSlipEmptyAndMismatchedArchives() {
        val traversalZip = createZipBytes(
            "../../evil.txt" to "pwned",
            "voice.info" to "name=Clb\nlanguage=English\n"
        )
        val traversalRes = TtsPackageManager.importFromStream(context, ByteArrayInputStream(traversalZip), TtsPackageType.VOICE_CLB)
        assertTrue(traversalRes.isFailure)
        assertNull(TtsPackageManager.getInstalledSummary(context).clb)

        val emptyZip = createEmptyZipBytes()
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(emptyZip)).isFailure)

        val foreignVoiceZip = createZipBytes(
            "voice.info" to "name=Aleksandr\nlanguage=Russian\nformat=4\nrevision=1\n",
            "24000/voice.data" to "data",
            "24000/bpf.txt" to "bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(foreignVoiceZip)).isFailure)

        val englishZip = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=1\n",
            "tok.fst" to "fst"
        )
        val wrongSlotRes = TtsPackageManager.importFromStream(context, ByteArrayInputStream(englishZip), TtsPackageType.VOICE_CLB)
        assertTrue(wrongSlotRes.isFailure)
    }

    @Test
    fun ttsPackageManager_atomicReplaceRollsBackOnMidSwapFailure() {
        val clbV1 = createZipBytes(
            "voice.info" to "name=Clb\nlanguage=English\nformat=4\nrevision=1\n",
            "24000/voice.data" to "v1-data",
            "24000/bpf.txt" to "v1-bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(clbV1), TtsPackageType.VOICE_CLB).isSuccess)

        val clbV2 = createZipBytes(
            "voice.info" to "name=Clb\nlanguage=English\nformat=4\nrevision=9\n",
            "24000/voice.data" to "v2-data",
            "24000/bpf.txt" to "v2-bpf"
        )
        val failedSwap = TtsPackageManager.importFromStream(
            context = context,
            inputStream = ByteArrayInputStream(clbV2),
            expectedType = TtsPackageType.VOICE_CLB,
            beforeSwapHook = { throw IllegalStateException("Simulated disk error during swap") }
        )
        assertTrue(failedSwap.isFailure)

        val preserved = TtsPackageManager.getInstalledSummary(context).clb
        assertNotNull(preserved)
        assertEquals("1", preserved.dataRevision)
    }

    @Test
    fun ttsPackageManager_deletePackageUpdatesFallbackVoice() {
        importFullEnglishClbBdl()
        TtsPrefsStore.setDefaultVoice(context, TtsVoiceOption.BDL)
        assertEquals(TtsVoiceOption.BDL, TtsPackageManager.resolvePreferredVoice(context))

        assertTrue(TtsPackageManager.deletePackage(context, TtsPackageType.VOICE_BDL))
        assertEquals("Clb", TtsPrefsStore.read(context).defaultVoiceName)
        assertEquals(TtsVoiceOption.CLB, TtsPackageManager.resolvePreferredVoice(context))

        assertTrue(TtsPackageManager.deletePackage(context, TtsPackageType.ENGLISH_LANGUAGE))
        assertFalse(TtsPackageManager.getInstalledSummary(context).isReady)
    }

    @Test
    fun checkTtsDataAndSampleTextActivities_reportAccurateAvailability() {
        val emptyController = Robolectric.buildActivity(CheckTtsDataActivity::class.java).create()
        val emptyResult = org.robolectric.Shadows.shadowOf(emptyController.get())
        assertEquals(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, emptyResult.resultCode)
        val emptyAvail = emptyResult.resultIntent.getStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES)
        val emptyUnavail = emptyResult.resultIntent.getStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES)
        assertTrue(emptyAvail.orEmpty().isEmpty())
        assertTrue("eng-USA" in emptyUnavail.orEmpty())

        val englishZip = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=1\n",
            "tok.fst" to "fst"
        )
        val clbZip = createZipBytes(
            "voice.info" to "name=Clb\nlanguage=English\nformat=4\nrevision=1\n",
            "24000/voice.data" to "data",
            "24000/bpf.txt" to "bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(englishZip)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(clbZip)).isSuccess)

        val readyController = Robolectric.buildActivity(CheckTtsDataActivity::class.java).create()
        val readyResult = org.robolectric.Shadows.shadowOf(readyController.get())
        val avail = readyResult.resultIntent.getStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES).orEmpty()
        val unavail = readyResult.resultIntent.getStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES).orEmpty()
        assertTrue("eng-USA" in avail)
        assertTrue(TtsVoiceOption.CLB.systemVoiceName in avail)
        assertTrue(TtsVoiceOption.BDL.systemVoiceName in unavail)

        val engSample = Robolectric.buildActivity(
            GetTtsSampleTextActivity::class.java,
            Intent(TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT).putExtra("language", "eng")
        ).create()
        val engShadow = org.robolectric.Shadows.shadowOf(engSample.get())
        assertEquals(TextToSpeech.LANG_AVAILABLE, engShadow.resultCode)
        assertFalse(engShadow.resultIntent.getStringExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT).isNullOrBlank())

        val unsupportedSample = Robolectric.buildActivity(
            GetTtsSampleTextActivity::class.java,
            Intent(TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT).putExtra("language", "fra")
        ).create()
        assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, org.robolectric.Shadows.shadowOf(unsupportedSample.get()).resultCode)
    }

    @Test
    fun ttsPrefsStore_clampsValuesAndPersistsAcrossReads() {
        val updated = TtsPrefsStore.update(context) {
            it.copy(defaultVoiceName = "eng-USA-bdl", speechRate = 9.0f, pitch = 0.1f, idleUnloadSec = 999)
        }
        assertEquals("Bdl", updated.defaultVoiceName)
        assertEquals(2.5f, updated.speechRate)
        assertEquals(0.5f, updated.pitch)
        assertEquals(300, updated.idleUnloadSec)

        val reread = TtsPrefsStore.read(context)
        assertEquals(updated, reread)
        val bumped = TtsPrefsStore.bumpPackageGeneration(context)
        assertEquals(reread.packageGeneration + 1L, bumped.packageGeneration)
    }

    @Test
    fun vianboardTtsService_usesLazyInitAndMapsVoicesCorrectly() {
        importFullEnglishClbBdl()
        val bridge = FakeRhVoiceBridge()
        val service = Robolectric.buildService(VianboardTtsService::class.java).create().get()
        service.engineManager.shutdown()
        service.engineManager = RhVoiceEngineManager(context, bridge)

        // Strict lazy init: creating the service must NOT allocate native RHVoice engine yet
        assertEquals(0, bridge.createCount.get())
        assertFalse(service.engineManager.isEngineLoaded)

        assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, service.onIsLanguageAvailable("eng", "USA", null))
        assertEquals(TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE, service.onIsLanguageAvailable("en", "US", "bdl"))
        assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, service.onIsLanguageAvailable("deu", "DEU", null))

        assertEquals(TextToSpeech.SUCCESS, service.onIsValidVoiceName("eng-USA-clb"))
        assertEquals(TextToSpeech.SUCCESS, service.onLoadVoice("eng-USA-bdl"))
        assertEquals(TextToSpeech.ERROR, service.onIsValidVoiceName("eng-USA-unknown"))
        assertEquals("eng-USA-clb", service.onGetDefaultVoiceNameFor("en", "US", null))
        assertEquals(2, service.onGetVoices().size)
        assertEquals(0, bridge.createCount.get())

        val callback = RecordingSynthesisCallback(maxBuf = 1024)
        val req = SynthesisRequest("Hello from VianBoard", android.os.Bundle())
        service.onSynthesizeText(req, callback)

        assertEquals(1, bridge.createCount.get())
        assertTrue(callback.started)
        assertEquals(24000, callback.sampleRateHz)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, callback.audioFormat)
        assertEquals(1, callback.channelCount)
        assertTrue(callback.doneCalled)
        assertFalse(callback.errorCalled)
        assertEquals(6000, callback.totalBytesReceived)

        service.onDestroy()
        assertEquals(1, bridge.destroyCount.get())
        assertFalse(service.engineManager.isEngineLoaded)
    }

    @Test
    fun rhVoiceEngineManager_enforcesNonEmptyConfigStopsCleanlyUnloadsOnTrimAndLogsZeroPii() {
        importFullEnglishClbBdl()
        TtsPrefsStore.setIdleTimeoutSec(context, 45)
        val bridge = FakeRhVoiceBridge()
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        val manager = RhVoiceEngineManager(context, bridge, scheduler = scheduler)

        val secretUtterance = "CONFIDENTIAL_PASSPHRASE_987654"

        // 1. Complete synthesis & assert non-empty config_path and zero PII logs
        val cb = RecordingSynthesisCallback(maxBuf = 512)
        val rc = manager.synthesizeBlocking(
            text = secretUtterance,
            voiceName = "Clb",
            relativeRate = 1.0,
            relativePitch = 1.0,
            isSsml = false,
            callback = cb
        )
        assertEquals(RhVoiceNativeBridge.SYNTH_OK, rc)
        assertNotNull(bridge.lastConfigPath)
        assertTrue(bridge.lastConfigPath!!.isNotBlank())
        assertTrue(File(bridge.lastConfigPath!!, "dicts").isDirectory)

        // Verify SAF document URIs and raw URI exceptions are never leaked to LogCatcher or TtsDiagnostics
        val secretUriString = "content://com.android.externalstorage.documents/document/primary%3Asecret_voice.zip"
        val badUriResult = TtsPackageManager.importPackage(
            context,
            Uri.parse(secretUriString),
            TtsPackageType.VOICE_CLB
        )
        assertTrue(badUriResult.isFailure)
        TtsDiagnostics.w(
            context,
            "RHVoiceTTS",
            "Failure opening $secretUriString",
            IllegalStateException("Cannot open $secretUriString")
        )

        val ttsEntries = TtsDiagnostics.readEntries(context)
        assertTrue(ttsEntries.isNotEmpty())
        assertTrue(ttsEntries.none { it.message.contains(secretUtterance) || (it.stackTrace?.contains(secretUtterance) == true) })
        assertTrue(ttsEntries.none { it.message.contains("secret_voice.zip") || it.message.contains("content://") })
        assertTrue(ttsEntries.none { (it.stackTrace?.contains("secret_voice.zip") == true) || (it.stackTrace?.contains("content://") == true) })
        val combinedLogs = LogCatcher.getCombinedLogs()
        assertTrue(combinedLogs.none { it.message.contains(secretUtterance) })
        assertTrue(combinedLogs.none { it.message.contains("secret_voice.zip") || it.message.contains("content://") })
        assertTrue(combinedLogs.none { (it.stackTrace?.contains("secret_voice.zip") == true) || (it.stackTrace?.contains("content://") == true) })
        assertTrue(LogCatcher.getActiveComponents().any { it.name == "RHVoiceTTS" && it.category == "TTS" })

        // 2. Test mid-stream cancellation via stopActiveSynthesis()
        val stopBridge = FakeRhVoiceBridge(abortAfterChunks = 2)
        val stopScheduler = Executors.newSingleThreadScheduledExecutor()
        val stopManager = RhVoiceEngineManager(context, stopBridge, scheduler = stopScheduler)
        stopBridge.triggerStopManager = stopManager
        val stopCb = RecordingSynthesisCallback(maxBuf = 512)
        val stopRc = stopManager.synthesizeBlocking(
            text = "Cancel me mid sentence",
            voiceName = "Clb",
            relativeRate = 1.0,
            relativePitch = 1.0,
            isSsml = false,
            callback = stopCb
        )
        assertEquals(RhVoiceNativeBridge.SYNTH_STOPPED, stopRc)
        assertTrue(stopCb.doneCalled)
        assertFalse(stopCb.errorCalled)
        assertEquals(2000, stopCb.totalBytesReceived)

        // 3. Critical memory trim unloads engine
        @Suppress("DEPRECATION")
        stopManager.handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        waitUntil(1500) { !stopManager.isEngineLoaded }
        assertEquals(1, stopBridge.destroyCount.get())

        // 4. Package generation change triggers clean engine reload on next synthesis
        TtsPrefsStore.bumpPackageGeneration(context)
        val reloadCb = RecordingSynthesisCallback(maxBuf = 1024)
        manager.synthesizeBlocking("Second phrase", "Clb", 1.0, 1.0, false, reloadCb)
        assertEquals(2, bridge.createCount.get())
        assertEquals(1, bridge.destroyCount.get())

        // 5. Idle timeout (0s immediate) unloads automatically
        TtsPrefsStore.setIdleTimeoutSec(context, 0)
        val idleCb = RecordingSynthesisCallback(maxBuf = 1024)
        manager.synthesizeBlocking("Immediate unload", "Clb", 1.0, 1.0, false, idleCb)
        waitUntil(1500) { !manager.isEngineLoaded }
        assertEquals(2, bridge.destroyCount.get())

        manager.shutdown()
        stopManager.shutdown()
    }

    private fun importFullEnglishClbBdl() {
        val en = createZipBytes(
            "language.info" to "name=English\nformat=4\nrevision=1\n",
            "tok.fst" to "fst"
        )
        val clb = createZipBytes(
            "voice.info" to "name=Clb\nlanguage=English\nformat=4\nrevision=1\n",
            "24000/voice.data" to "data",
            "24000/bpf.txt" to "bpf"
        )
        val bdl = createZipBytes(
            "voice.info" to "name=Bdl\nlanguage=English\nformat=4\nrevision=1\n",
            "24000/voice.data" to "data",
            "24000/bpf.txt" to "bpf"
        )
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(en)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(clb)).isSuccess)
        assertTrue(TtsPackageManager.importFromStream(context, ByteArrayInputStream(bdl)).isSuccess)
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue(predicate(), "Timed out waiting for condition after ${timeoutMs}ms")
    }

    private fun createZipBytes(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun createEmptyZipBytes(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { }
        return baos.toByteArray()
    }

    private class FakeRhVoiceBridge(
        private val abortAfterChunks: Int = -1,
        @Volatile var triggerStopManager: RhVoiceEngineManager? = null
    ) : RhVoiceEngineBridge {
        val createCount = AtomicInteger(0)
        val destroyCount = AtomicInteger(0)
        @Volatile
        var lastConfigPath: String? = null

        override fun isNativeAvailable(): Boolean = true

        override fun createEngine(dataPath: String, configPath: String): Long {
            lastConfigPath = configPath
            createCount.incrementAndGet()
            return 100L + createCount.get()
        }

        override fun destroyEngine(enginePtr: Long) {
            destroyCount.incrementAndGet()
        }

        override fun getVoices(enginePtr: Long): List<RhVoiceVoiceRecord> = listOf(
            RhVoiceVoiceRecord("Clb", "English", "USA", "female"),
            RhVoiceVoiceRecord("Bdl", "English", "USA", "male")
        )

        override fun synthesize(
            enginePtr: Long,
            text: String,
            voiceProfile: String,
            relativeRate: Double,
            relativePitch: Double,
            isSsml: Boolean,
            callback: RhVoiceNativeBridge.SynthesisStreamCallback
        ): Int {
            if (!callback.onSampleRate(24000)) return RhVoiceNativeBridge.SYNTH_STOPPED
            val chunk = ByteArray(1000) { 42 }
            for (i in 1..6) {
                if (!callback.onAudioSamples(chunk, chunk.size)) {
                    return RhVoiceNativeBridge.SYNTH_STOPPED
                }
                if (abortAfterChunks > 0 && i == abortAfterChunks) {
                    triggerStopManager?.stopActiveSynthesis()
                }
            }
            return RhVoiceNativeBridge.SYNTH_OK
        }
    }

    private class RecordingSynthesisCallback(private val maxBuf: Int) : SynthesisCallback {
        var started = false
        var sampleRateHz = 0
        var audioFormat = 0
        var channelCount = 0
        var totalBytesReceived = 0
        var doneCalled = false
        var errorCalled = false

        override fun getMaxBufferSize(): Int = maxBuf

        override fun start(sampleRateInHz: Int, audioFormat: Int, channelCount: Int): Int {
            started = true
            this.sampleRateHz = sampleRateInHz
            this.audioFormat = audioFormat
            this.channelCount = channelCount
            return TextToSpeech.SUCCESS
        }

        override fun audioAvailable(buffer: ByteArray?, offset: Int, length: Int): Int {
            if (buffer != null && length > 0) {
                totalBytesReceived += length
            }
            return TextToSpeech.SUCCESS
        }

        override fun done(): Int {
            doneCalled = true
            return TextToSpeech.SUCCESS
        }

        override fun error() {
            errorCalled = true
        }

        override fun error(errorCode: Int) {
            errorCalled = true
        }

        override fun hasStarted(): Boolean = started

        override fun hasFinished(): Boolean = doneCalled || errorCalled

        override fun rangeStart(markerInFrames: Int, start: Int, end: Int) = Unit
    }
}
