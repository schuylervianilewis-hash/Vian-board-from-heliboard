// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.BackButton
import helium314.keyboard.tts.InstalledTtsPackageInfo
import helium314.keyboard.tts.InstalledTtsSummary
import helium314.keyboard.tts.TtsConfig
import helium314.keyboard.tts.TtsDiagnostics
import helium314.keyboard.tts.TtsPackageManager
import helium314.keyboard.tts.TtsPackageType
import helium314.keyboard.tts.TtsPrefsStore
import helium314.keyboard.tts.TtsStatusSnapshot
import helium314.keyboard.tts.TtsVoiceOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TextToSpeechScreen(
    onClickBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var summary by remember { mutableStateOf(TtsPackageManager.getInstalledSummary(context)) }
    var config by remember { mutableStateOf(TtsPrefsStore.read(context)) }
    var status by remember { mutableStateOf(TtsDiagnostics.readStatus(context)) }

    var pendingImportType by remember { mutableStateOf<TtsPackageType?>(null) }
    var importingType by remember { mutableStateOf<TtsPackageType?>(null) }
    var packageToDelete by remember { mutableStateOf<InstalledTtsPackageInfo?>(null) }
    var showNoticesDialog by remember { mutableStateOf(false) }

    var sliderRate by remember(config.speechRate) { mutableFloatStateOf(config.speechRate) }
    var sliderPitch by remember(config.pitch) { mutableFloatStateOf(config.pitch) }

    var isTestingSpeech by remember { mutableStateOf(false) }
    var activeTestTts by remember { mutableStateOf<TextToSpeech?>(null) }

    fun refreshState() {
        summary = TtsPackageManager.getInstalledSummary(context)
        config = TtsPrefsStore.read(context)
        status = TtsDiagnostics.readStatus(context)
    }

    LaunchedEffect(Unit) {
        refreshState()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeTestTts?.let { tts ->
                runCatching {
                    tts.stop()
                    tts.shutdown()
                }
            }
            activeTestTts = null
        }
    }

    BackHandler(onBack = onClickBack)

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val expected = pendingImportType
        pendingImportType = null
        if (uri == null || expected == null) return@rememberLauncherForActivityResult

        importingType = expected
        scope.launch(Dispatchers.IO) {
            val result = TtsPackageManager.importPackage(context, uri, expected)
            withContext(Dispatchers.Main) {
                importingType = null
                refreshState()
                result.onSuccess { info ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.tts_pkg_import_success, info.type.displayName, info.formattedSize),
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.tts_pkg_import_error, err.message ?: err.javaClass.simpleName),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    fun startOfflineVoiceTest() {
        if (!summary.isReady) {
            Toast.makeText(context, context.getString(R.string.tts_test_not_ready), Toast.LENGTH_SHORT).show()
            return
        }
        activeTestTts?.let { existing ->
            runCatching {
                existing.stop()
                existing.shutdown()
            }
            activeTestTts = null
        }
        isTestingSpeech = true
        val sampleText = context.getString(R.string.tts_sample_phrase)
        var createdTts: TextToSpeech? = null
        createdTts = TextToSpeech(
            context.applicationContext,
            { initStatus ->
                val instance = createdTts
                if (initStatus != TextToSpeech.SUCCESS || instance == null) {
                    scope.launch(Dispatchers.Main) {
                        isTestingSpeech = false
                        activeTestTts = null
                        refreshState()
                        Toast.makeText(
                            context,
                            context.getString(R.string.tts_test_failed, "init=$initStatus"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    runCatching { instance?.shutdown() }
                    return@TextToSpeech
                }
                instance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        scope.launch(Dispatchers.Main) { refreshState() }
                    }

                    override fun onDone(utteranceId: String?) {
                        scope.launch(Dispatchers.Main) {
                            isTestingSpeech = false
                            refreshState()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        scope.launch(Dispatchers.Main) {
                            isTestingSpeech = false
                            refreshState()
                            Toast.makeText(
                                context,
                                context.getString(R.string.tts_test_failed, "utterance_error"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        scope.launch(Dispatchers.Main) {
                            isTestingSpeech = false
                            refreshState()
                            Toast.makeText(
                                context,
                                context.getString(R.string.tts_test_failed, "code=$errorCode"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        scope.launch(Dispatchers.Main) {
                            isTestingSpeech = false
                            refreshState()
                        }
                    }
                })
                instance.language = Locale.US
                val params = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "vianboard_tts_sample")
                }
                val speakRc = instance.speak(sampleText, TextToSpeech.QUEUE_FLUSH, params, "vianboard_tts_sample")
                if (speakRc != TextToSpeech.SUCCESS) {
                    scope.launch(Dispatchers.Main) {
                        isTestingSpeech = false
                        refreshState()
                        Toast.makeText(
                            context,
                            context.getString(R.string.tts_test_failed, "speak=$speakRc"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            },
            context.packageName
        )
        activeTestTts = createdTts
    }

    fun stopOfflineVoiceTest() {
        activeTestTts?.let { tts ->
            runCatching { tts.stop() }
        }
        isTestingSpeech = false
        refreshState()
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tts_title)) },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    BackButton(onClick = onClickBack)
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Offline isolation notice
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.tts_privacy_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                // Engine readiness card
                TtsReadinessCard(
                    summary = summary,
                    config = config,
                    status = status
                )

                // Offline package imports
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.tts_packages_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.tts_packages_section_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    PackageImportCard(
                        title = stringResource(R.string.tts_pkg_english_title),
                        hint = stringResource(R.string.tts_pkg_english_hint),
                        info = summary.english,
                        isImporting = importingType == TtsPackageType.ENGLISH_LANGUAGE,
                        importDisabled = importingType != null,
                        importButtonTag = "tts_import_english_btn",
                        deleteButtonTag = "tts_delete_english_btn",
                        onImportClick = {
                            pendingImportType = TtsPackageType.ENGLISH_LANGUAGE
                            zipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                        },
                        onDeleteClick = { packageToDelete = summary.english }
                    )

                    PackageImportCard(
                        title = stringResource(R.string.tts_pkg_clb_title),
                        hint = stringResource(R.string.tts_pkg_clb_hint),
                        info = summary.clb,
                        isImporting = importingType == TtsPackageType.VOICE_CLB,
                        importDisabled = importingType != null,
                        importButtonTag = "tts_import_clb_btn",
                        deleteButtonTag = "tts_delete_clb_btn",
                        onImportClick = {
                            pendingImportType = TtsPackageType.VOICE_CLB
                            zipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                        },
                        onDeleteClick = { packageToDelete = summary.clb }
                    )

                    PackageImportCard(
                        title = stringResource(R.string.tts_pkg_bdl_title),
                        hint = stringResource(R.string.tts_pkg_bdl_hint),
                        info = summary.bdl,
                        isImporting = importingType == TtsPackageType.VOICE_BDL,
                        importDisabled = importingType != null,
                        importButtonTag = "tts_import_bdl_btn",
                        deleteButtonTag = "tts_delete_bdl_btn",
                        onImportClick = {
                            pendingImportType = TtsPackageType.VOICE_BDL
                            zipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                        },
                        onDeleteClick = { packageToDelete = summary.bdl }
                    )

                    summary.otherVoices.forEach { voiceInfo ->
                        PackageImportCard(
                            title = voiceInfo.voiceOption?.displayLabel ?: voiceInfo.packageName,
                            hint = "Additional English RHVoice voice package",
                            info = voiceInfo,
                            isImporting = importingType == TtsPackageType.VOICE_OTHER,
                            importDisabled = importingType != null,
                            importButtonTag = "tts_import_voice_${voiceInfo.voiceName.lowercase()}",
                            deleteButtonTag = "tts_delete_voice_${voiceInfo.voiceName.lowercase()}",
                            onImportClick = {
                                pendingImportType = TtsPackageType.VOICE_OTHER
                                zipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                            },
                            onDeleteClick = { packageToDelete = voiceInfo }
                        )
                    }

                    PackageImportCard(
                        title = "Import another English voice",
                        hint = "Import an RHVoice voice ZIP. The package name is detected from voice.info.",
                        info = null,
                        isImporting = importingType == TtsPackageType.VOICE_OTHER,
                        importDisabled = importingType != null,
                        importButtonTag = "tts_import_additional_voice_btn",
                        deleteButtonTag = "tts_delete_additional_voice_btn",
                        onImportClick = {
                            pendingImportType = TtsPackageType.VOICE_OTHER
                            zipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                        },
                        onDeleteClick = {}
                    )
                }

                HorizontalDivider()

                // Default voice selection
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.tts_voice_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.tts_voice_section_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    summary.installedVoiceOptions.forEach { voice ->
                        val tagId = voice.rhvoiceName.lowercase().replace(Regex("[^a-z0-9]+"), "_")
                        VoiceSelectorRow(
                            label = voice.displayLabel,
                            selected = config.defaultVoiceName.equals(voice.rhvoiceName, ignoreCase = true),
                            installed = true,
                            tag = "tts_voice_${tagId}_option",
                            onSelect = {
                                config = TtsPrefsStore.setDefaultVoice(context, voice)
                            }
                        )
                    }
                }

                HorizontalDivider()

                // Speech tuning & idle unload timeout
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.tts_speech_controls_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Text(
                        text = stringResource(R.string.tts_rate_label, sliderRate),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = sliderRate,
                        onValueChange = { sliderRate = it },
                        onValueChangeFinished = {
                            config = TtsPrefsStore.setSpeechRate(context, sliderRate)
                        },
                        valueRange = 0.5f..2.5f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tts_rate_slider")
                    )

                    Text(
                        text = stringResource(R.string.tts_pitch_label, sliderPitch),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = sliderPitch,
                        onValueChange = { sliderPitch = it },
                        onValueChangeFinished = {
                            config = TtsPrefsStore.setPitch(context, sliderPitch)
                        },
                        valueRange = 0.5f..2.0f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tts_pitch_slider")
                    )

                    OutlinedButton(
                        onClick = {
                            sliderRate = 1.0f
                            sliderPitch = 1.0f
                            config = TtsPrefsStore.update(context) {
                                it.copy(speechRate = 1.0f, pitch = 1.0f)
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("tts_reset_tuning_btn")
                    ) {
                        Text(stringResource(R.string.tts_reset_tuning))
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.tts_idle_unload_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.tts_idle_unload_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val timeouts = listOf(
                            0 to R.string.tts_idle_immediate,
                            30 to R.string.tts_idle_30s,
                            45 to R.string.tts_idle_45s,
                            120 to R.string.tts_idle_120s
                        )
                        timeouts.forEach { (sec, labelRes) ->
                            FilterChip(
                                selected = config.idleUnloadSec == sec,
                                onClick = {
                                    config = TtsPrefsStore.setIdleTimeoutSec(context, sec)
                                },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("tts_idle_timeout_$sec")
                            )
                        }
                    }
                }

                HorizontalDivider()

                // Testing, System Settings & Notices
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.tts_test_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { startOfflineVoiceTest() },
                            enabled = summary.isReady && !isTestingSpeech,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("tts_test_speak_btn")
                        ) {
                            Text(
                                if (isTestingSpeech) stringResource(R.string.tts_test_speaking)
                                else stringResource(R.string.tts_test_speak_btn)
                            )
                        }
                        if (isTestingSpeech) {
                            OutlinedButton(
                                onClick = { stopOfflineVoiceTest() },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("tts_test_stop_btn")
                            ) {
                                Text(stringResource(R.string.tts_test_stop_btn))
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            val intent = Intent(TtsPackageManager.ACTION_UNLOAD_ENGINE).apply {
                                setPackage(context.packageName)
                            }
                            context.sendBroadcast(intent)
                            TtsDiagnostics.updateStatus(
                                context,
                                engineState = if (summary.isReady) "Ready (Idle)" else "Not Configured",
                                activeVoice = config.defaultVoiceName
                            )
                            refreshState()
                            Toast.makeText(context, context.getString(R.string.tts_unloaded_toast), Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("tts_unload_btn")
                    ) {
                        Text(stringResource(R.string.tts_test_unload_btn))
                    }

                    OutlinedButton(
                        onClick = { openSystemTtsSettings(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("tts_open_system_settings_btn")
                    ) {
                        Text(stringResource(R.string.tts_system_settings_btn))
                    }
                    Text(
                        text = stringResource(R.string.tts_system_settings_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    TextButton(
                        onClick = { showNoticesDialog = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("tts_notices_btn")
                    ) {
                        Text(stringResource(R.string.tts_notices_btn))
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    packageToDelete?.let { info ->
        val displayName = info.voiceOption?.displayLabel ?: info.packageName
        AlertDialog(
            onDismissRequest = { packageToDelete = null },
            title = { Text(stringResource(R.string.tts_pkg_delete_confirm_title, displayName)) },
            text = { Text(stringResource(R.string.tts_pkg_delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        packageToDelete = null
                        TtsPackageManager.deletePackage(context, info)
                        refreshState()
                        Toast.makeText(
                            context,
                            context.getString(R.string.tts_pkg_deleted, displayName),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                ) {
                    Text(stringResource(R.string.tts_pkg_delete_btn), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { packageToDelete = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    if (showNoticesDialog) {
        AlertDialog(
            onDismissRequest = { showNoticesDialog = false },
            title = { Text(stringResource(R.string.tts_notices_title)) },
            text = { Text(stringResource(R.string.tts_notices_body), style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(onClick = { showNoticesDialog = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            }
        )
    }
}

@Composable
private fun TtsReadinessCard(
    summary: InstalledTtsSummary,
    config: TtsConfig,
    status: TtsStatusSnapshot
) {
    val containerColor = when {
        summary.isReady -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        summary.english != null -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val dotColor = when {
        summary.isReady -> MaterialTheme.colorScheme.primary
        summary.english != null -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.outline
    }
    val headline = when {
        summary.isReady -> stringResource(R.string.tts_status_ready)
        summary.english != null -> stringResource(R.string.tts_status_incomplete)
        else -> stringResource(R.string.tts_status_not_configured)
    }
    val detail = when {
        summary.isReady -> {
            val rateInfo = if (status.lastSampleRateHz > 0) " • ${status.lastSampleRateHz / 1000} kHz" else ""
            stringResource(R.string.tts_status_ready_detail, config.defaultVoiceName, status.engineState) + rateInfo
        }
        summary.english != null -> stringResource(R.string.tts_status_missing_voice)
        else -> stringResource(R.string.tts_status_missing_english)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tts_readiness_card"),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (status.lastError.isNotBlank()) {
                Text(
                    text = "Last error: ${status.lastError}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun PackageImportCard(
    title: String,
    hint: String,
    info: InstalledTtsPackageInfo?,
    isImporting: Boolean,
    importDisabled: Boolean,
    importButtonTag: String,
    deleteButtonTag: String,
    onImportClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (info != null) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Text(
                        text = if (info != null) stringResource(R.string.tts_pkg_installed_badge)
                        else stringResource(R.string.tts_pkg_missing_badge),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (info != null) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = if (info != null) {
                    val rateLabel = if (info.sampleRates.isNotEmpty()) {
                        " • ${info.sampleRates.joinToString("/") { "${it / 1000} kHz" }}"
                    } else ""
                    "${info.formattedSize} • fmt ${info.formatVersion} rev ${info.dataRevision}$rateLabel"
                } else {
                    hint
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isImporting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (info != null) {
                    OutlinedButton(
                        onClick = onDeleteClick,
                        enabled = !importDisabled,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag(deleteButtonTag)
                    ) {
                        Text(stringResource(R.string.tts_pkg_delete_btn))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Button(
                    onClick = onImportClick,
                    enabled = !importDisabled,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag(importButtonTag)
                ) {
                    Text(
                        when {
                            isImporting -> stringResource(R.string.tts_pkg_importing)
                            info != null -> stringResource(R.string.tts_pkg_replace_btn)
                            else -> stringResource(R.string.tts_pkg_import_btn)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceSelectorRow(
    label: String,
    selected: Boolean,
    installed: Boolean,
    tag: String,
    onSelect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = installed) { onSelect() }
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selected,
                onClick = if (installed) onSelect else null,
                enabled = installed
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (installed) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
                if (!installed) {
                    Text(
                        text = stringResource(R.string.tts_pkg_missing_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}

private fun openSystemTtsSettings(context: Context) {
    val opened = runCatching {
        val intent = Intent("com.android.settings.TTS_SETTINGS").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
    if (!opened) {
        Toast.makeText(context, context.getString(R.string.tts_system_settings_unavailable), Toast.LENGTH_SHORT).show()
    }
}
