/*
 * Copyright (c) 2025-2026 John Mears
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.batgizmo.app.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.batgizmo.app.Settings
import org.batgizmo.app.UIModel
import org.batgizmo.app.diagnosticLogger
import org.batgizmo.app.ml.ByomCommitException
import org.batgizmo.app.ml.LabelCatalogEntry
import org.batgizmo.app.ml.MlCatalog
import org.batgizmo.app.ml.MlModelDescriptor
import timber.log.Timber
import java.util.Locale

/**
 * How long leaving the settings screen may take before a progress dialog
 * is shown, so that the usual instant exit does not flash one.
 */
private const val PREPARE_DIALOG_DELAY_MS = 500L

/** Once the progress dialog is shown, the least time it stays up. */
private const val PREPARE_DIALOG_MIN_SHOWN_MS = 2000L

class SettingsUI(private val model: UIModel) {

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun Compose(onBack: () -> Unit) {
        val scope = rememberCoroutineScope()
        // True from the request to leave until newly enabled classifiers are compiled.
        var exiting by remember { mutableStateOf(false) }
        // True when that is taking long enough to need a progress dialog.
        var preparingClassifiers by remember { mutableStateOf(false) }

        // Record which classifiers are enabled now, to find those enabled here.
        LaunchedEffect(Unit) {
            model.beginSettingsSession()
        }

        // Compile any newly enabled classifiers before the settings screen is hidden,
        // so that their first use in the live display does not stutter.
        fun exitSettings() {
            if (exiting) return
            exiting = true
            scope.launch {
                // Nothing to compile is the usual case; only show the dialog if the
                // compile is slow.
                var shownAtMs = 0L
                val progressDialogJob = launch {
                    delay(PREPARE_DIALOG_DELAY_MS)
                    shownAtMs = SystemClock.elapsedRealtime()
                    preparingClassifiers = true
                }
                model.endSettingsSession()
                progressDialogJob.cancel()
                if (preparingClassifiers) {
                    // Once shown, keep it up long enough to be read rather than flash.
                    val shownForMs = SystemClock.elapsedRealtime() - shownAtMs
                    delay(PREPARE_DIALOG_MIN_SHOWN_MS - shownForMs)
                }
                preparingClassifiers = false
                exiting = false
                onBack()
            }
        }

        if (preparingClassifiers) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Preparing classifier(s)") },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator()
                        Text("Please wait…")
                    }
                },
                confirmButton = {},
            )
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    // Colours will be obtained from the enclosing theme, no need
                    // to specify theme here.

                    title = {
                        Text(
                            "Batgizmo Settings", maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },

                    navigationIcon = {
                        IconButton(onClick = { exitSettings() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back"
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            SettingsDetails(modifier = Modifier, innerPadding)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun SettingsDetails(
        modifier: Modifier,
        innerPadding: PaddingValues
    ) {
        // Get a main UI scope to use for coroutines:
        val scope = rememberCoroutineScope()
        val context = LocalContext.current

        var diagnosticsExist = rememberSaveable { mutableStateOf(diagnosticLogger.logFileExists(context)) }
        var loggingEnabled = rememberSaveable { mutableStateOf(model.settings.enableLogging) }
        // Track the live input source locally so the microphone selector can show/hide reactively
        // (model.settings is a plain var and does not trigger recomposition on its own):
        var liveInputSource by rememberSaveable { mutableStateOf(model.settings.liveInputSource) }
        var internalMicId by rememberSaveable { mutableStateOf(model.settings.internalMicId) }
        var unlimitedFileLength by rememberSaveable { mutableStateOf(model.settings.unlimitedFileLength) }
        var wavStorageVolume by rememberSaveable { mutableStateOf(model.settings.wavStorageVolume) }
        var autoTriggerMode by rememberSaveable { mutableStateOf(model.settings.autoTriggerMode) }
        var postTriggerTimeMs by rememberSaveable { mutableStateOf(model.settings.postTriggerTimeMs) }
        var showEnergyTriggerDialog by rememberSaveable { mutableStateOf(false) }
        // Local so Language / Suppressions / enable react when Auto ID settings change
        // (model.settings is a plain var and does not trigger recomposition on its own):
        var autoIdEnabled by rememberSaveable { mutableStateOf(model.settings.autoIdEnabled) }
        var autoIdModelId by rememberSaveable { mutableStateOf(model.settings.autoIdModelId) }
        var autoIdEnabledFamilyIds by remember {
            mutableStateOf(model.settings.autoIdEnabledFamilyIds.toList())
        }
        var autoIdFamilyPrefs by remember {
            mutableStateOf(model.settings.autoIdFamilyPrefs)
        }

        var classifierWindowSec by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(autoIdModelId, autoIdEnabledFamilyIds, autoIdFamilyPrefs) {
            classifierWindowSec = withContext(Dispatchers.IO) {
                try {
                    MlCatalog.ensureInitialized(context.applicationContext)
                    val desc = MlCatalog.resolveDescriptor(context.assets, autoIdModelId)
                    Settings.classifierWindowDurationSec(
                        desc.windowSamples,
                        desc.sampleRateHz,
                    )
                } catch (_: Exception) {
                    null
                }
            }
        }

        // Expand/collapse state for each collapsible section, indexed by SettingsSection.ordinal.
        // Held here (rather than inside the list items) so the LazyColumn can gate which sections'
        // rows are emitted, and saved so the open/closed state survives configuration changes.
        val expandedSections = rememberSaveable(
            saver = listSaver(
                save = { it.toList() },
                restore = { it.toMutableStateList() }
            )
        ) {
            SettingsSection.entries.map { false }.toMutableStateList()
        }

        val enableShareDiagnostics = remember { derivedStateOf { diagnosticsExist.value || loggingEnabled.value} }
        val enableClearDiagnostics = remember { derivedStateOf { diagnosticsExist.value && !loggingEnabled.value } }

        LazyColumn(
            modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(start = 20.dp, end = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // TODO review hard coded left margin

            settingsSection(SettingsSection.APPEARANCE, expandedSections) {
                item {
                    MyCheckbox(
                        "Dark theme", model.settings.useDarkTheme
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(useDarkTheme = value))
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.OverlayTextModeOptions>(
                            Settings.OverlayTextModeOptions.entries,
                            "Overlay text",
                            model.settings.overlayTextMode
                        ) { value: Int ->
                            scope.launch {
                                model.updateStoredSettings(
                                    model.settings.copy(overlayTextMode = value)
                                )
                            }
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Show grid", model.settings.showGrid
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(showGrid = value))
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.ColourMapOptions>(
                            Settings.ColourMapOptions.entries,
                            "Spectrogram colour map",
                            model.settings.colourMap
                        ) { value: Int ->
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(colourMap = value))
                            }
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Buttons on the left", model.settings.leftHandButtons
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(leftHandButtons = value))
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.VisibilityOptions>(
                            Settings.VisibilityOptions.entries,
                            "Display amplitude pane",
                            model.settings.amplitudePaneVisibility
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(amplitudePaneVisibility = value))
                            }
                        }
                    }
                }
            }

            settingsSection(SettingsSection.AUDIO_INPUT, expandedSections) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.LiveInputSourceOptions>(
                            Settings.LiveInputSourceOptions.entries,
                            "Live audio source",
                            model.settings.liveInputSource
                        ) { value: Int ->
                            liveInputSource = value
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(liveInputSource = value))
                            }
                        }
                    }
                }

                // Microphone selection is only relevant when the internal microphone is the
                // source, but the selector stays visible (greyed and disabled) otherwise.
                item {
                    val micEnabled = liveInputSource == Settings.LiveInputSourceOptions.PHONE_MIC.value
                    // Discover the available internal microphones for the selector.
                    val micOptions = remember {
                        model.availableInternalMics().map { it.id to it.label }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyDynamicSelector(
                            options = micOptions,
                            description = "Internal microphone",
                            selectedValue = internalMicId,
                            enabled = micEnabled
                        ) { value: String ->
                            internalMicId = value
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(internalMicId = value))
                            }
                        }
                    }
                }
            }

            settingsSection(SettingsSection.AUDIO_OUTPUT, expandedSections) {
                item {
                    MyCheckbox(
                        "Auto Gain Control", model.settings.audioAGCEnabled
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(audioAGCEnabled = value))
                        }
                    }
                }
                item {
                    MyCheckbox(
                        "Pitch shift HPF (reduces noise)",
                        model.settings.audioPitchHpfEnabled
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(audioPitchHpfEnabled = value)
                            )
                        }
                    }
                }
                item {
                    MyCheckbox(
                        "Show auto heterodyne reference",
                        model.settings.showHeterodyneReferenceLine
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(showHeterodyneReferenceLine = value)
                            )
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyIntRangeSlider(
                            "Auto heterodyne range",
                            model.settings.autoHeterodyneLoMinKhz,
                            model.settings.autoHeterodyneLoMaxKhz,
                            Settings.AUTO_HET_LO_LIMIT_MIN_KHZ..
                                Settings.AUTO_HET_LO_LIMIT_MAX_KHZ
                        ) { minKhz: Int, maxKhz: Int ->
                            scope.launch {
                                model.updateStoredSettings(
                                    model.settings.copy(
                                        autoHeterodyneLoMinKhz = minKhz,
                                        autoHeterodyneLoMaxKhz = maxKhz
                                    )
                                )
                            }
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.AutoHeterodyneModeOptions>(
                            Settings.AutoHeterodyneModeOptions.entries,
                            "Auto Heterodyne Optimisation",
                            model.settings.autoHeterodyneMode
                        ) { value: Int ->
                            scope.launch {
                                model.updateStoredSettings(
                                    model.settings.copy(autoHeterodyneMode = value)
                                )
                            }
                        }
                    }
                }
            }

            settingsSection(SettingsSection.AUTO_BNC, expandedSections) {
                item {
                    MyCheckbox(
                        "Viewer mode", model.settings.autoBnCEnabledViewer
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(autoBnCEnabledViewer = value))
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Live mode", model.settings.autoBnCEnabledLive
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(autoBnCEnabledLive = value))
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Noise profile correction", model.settings.autoBaselineEnabled
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(autoBaselineEnabled = value))
                        }
                    }
                }
            }

            settingsSection(SettingsSection.RENDERING, expandedSections) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.DefaultLiveTimeSpanOptions>(
                            Settings.DefaultLiveTimeSpanOptions.entries,
                            "Live acquisition time span",
                            model.settings.defaultLiveTimeSpanS
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(defaultLiveTimeSpanS = value))
                            }
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.PagingOverlapOptions>(
                            Settings.PagingOverlapOptions.entries,
                            "Large file paging overlap",
                            model.settings.pageOverlapPercent
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(pageOverlapPercent = value))
                            }
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.NFftOptions>(
                            Settings.NFftOptions.entries,
                            "FFT window size",
                            model.settings.pipelineParameters.nFft
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(
                                    pipelineParameters = model.settings.pipelineParameters.copy(nFft = value)))

                            }
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.FftOverlapOptions>(
                            Settings.FftOverlapOptions.entries,
                            "FFT window overlap",
                            model.settings.pipelineParameters.fftOverlapPercent
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(
                                    pipelineParameters = model.settings.pipelineParameters.copy(fftOverlapPercent = value)))
                            }
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.DataBufferTimeSpanOptions>(
                            Settings.DataBufferTimeSpanOptions.entries,
                            "Maximum viewable time span (higher values degrade time resolution, restart needed)",
                            model.settings.pipelineParameters.dataPageTimeSpanS
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(
                                    pipelineParameters = model.settings.pipelineParameters.copy(dataPageTimeSpanS = value)))
                            }
                        }
                    }
                }
            }

            settingsSection(SettingsSection.RECORDING, expandedSections) {
                item {
                    fun selectTriggerMode(value: Int) {
                        autoTriggerMode = value
                        if (value == Settings.AutoTriggerModeOptions.CLASSIFIER.value) {
                            autoIdEnabled = true
                        }
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(
                                    autoTriggerMode = value,
                                    autoIdEnabled = autoIdEnabled,
                                )
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Trigger method")
                        Settings.AutoTriggerModeOptions.entries.forEach { option ->
                            val selected = autoTriggerMode == option.value
                            val opensEnergyDialog =
                                option == Settings.AutoTriggerModeOptions.ENERGY
                            // Smart needs GenericBatNet, which may have failed to compile.
                            val optionEnabled =
                                option != Settings.AutoTriggerModeOptions.SMART ||
                                    Settings.isSmartAvailable()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { selectTriggerMode(option.value) },
                                    enabled = optionEnabled,
                                )
                                val minKhz = Settings.smartMinSampleRateKhz()
                                Text(
                                    if (option == Settings.AutoTriggerModeOptions.SMART &&
                                        minKhz != null
                                    )
                                        "${option.label} (requires sampling rate >= $minKhz kHz)"
                                    else
                                        option.label,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(
                                            enabled = optionEnabled,
                                            role = if (opensEnergyDialog) Role.Button
                                            else Role.RadioButton,
                                            onClickLabel = if (opensEnergyDialog)
                                                "Energy threshold options" else null,
                                            onClick = {
                                                if (opensEnergyDialog)
                                                    showEnergyTriggerDialog = true
                                                else
                                                    selectTriggerMode(option.value)
                                            },
                                        )
                                        .padding(vertical = 8.dp),
                                    color = if (opensEnergyDialog)
                                        MaterialTheme.colorScheme.primary
                                    else if (optionEnabled)
                                        MaterialTheme.colorScheme.onSurface
                                    else
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                    textDecoration = if (opensEnergyDialog)
                                        TextDecoration.Underline
                                    else
                                        TextDecoration.None,
                                )
                            }
                        }
                        if (autoTriggerMode == Settings.AutoTriggerModeOptions.SMART.value) {
                            Text(
                                "Warning: use of smart triggering mode may result in jerky " +
                                    "spectrogram updates on older and lower performance devices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.PreTriggerTimeOptions>(
                            Settings.PreTriggerTimeOptions.entries,
                            "Pre trigger",
                            model.settings.preTriggerTimeMs
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(preTriggerTimeMs = value))
                            }
                        }
                    }
                }

                item {
                    val classifierAuto =
                        autoTriggerMode == Settings.AutoTriggerModeOptions.CLASSIFIER.value
                    val windowSec = classifierWindowSec
                    val postHint = if (classifierAuto && windowSec != null) {
                        val ceiled = Settings.ceiledClassifierPostTrigger(
                            postTriggerTimeMs,
                            windowSec,
                        )
                        val windowWord =
                            if (ceiled.windowCount == 1) "window" else "windows"
                        "Records ${Settings.prettySeconds(ceiled.durationSec)} " +
                            "(${ceiled.windowCount} $windowWord)"
                    } else {
                        null
                    }
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MyListSelector<Settings.PostTriggerTimeOptions>(
                                Settings.PostTriggerTimeOptions.entries,
                                "Post trigger",
                                postTriggerTimeMs
                            ) { value: Int ->
                                postTriggerTimeMs = value
                                scope.launch {
                                    model.updateStoredSettings(
                                        model.settings.copy(postTriggerTimeMs = value)
                                    )
                                }
                            }
                        }
                        postHint?.let { hint ->
                            Text(
                                hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyListSelector<Settings.MaxFileTimeOptions>(
                            Settings.MaxFileTimeOptions.entries,
                            "Maximum file length",
                            model.settings.maxFileTimeMs,
                            enabled = !unlimitedFileLength
                        ) { value: Int ->
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(maxFileTimeMs = value))
                            }
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Unlimited file length", unlimitedFileLength
                    ) { value: Boolean ->
                        unlimitedFileLength = value
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(unlimitedFileLength = value)
                            )
                        }
                    }
                }

                item {
                    val wavVolumeOptions = remember(wavStorageVolume) {
                        wavStorageVolumeOptions(context, wavStorageVolume)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MyDynamicSelector(
                            options = wavVolumeOptions,
                            description = "WAV file storage location",
                            selectedValue = wavStorageVolume
                        ) { value: String ->
                            wavStorageVolume = value
                            scope.launch {
                                model.updateStoredSettings(
                                    model.settings.copy(wavStorageVolume = value)
                                )
                            }
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Include location in files", model.settings.includeLocationInFile
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(includeLocationInFile = value)
                            )
                        }
                    }
                }

            }

            settingsSection(SettingsSection.AUTO_ID, expandedSections) {
                item {
                    Text(
                        "Warning: on older and lower performance devices, selecting too many classifiers can result in jerky spectrogram updates. Select fewer classifiers and avoid \"smart\" features in that case.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                item {
                    key(autoIdEnabled) {
                        MyCheckbox(
                            "Enable auto classification", autoIdEnabled
                        ) { value: Boolean ->
                            autoIdEnabled = value
                            scope.launch {
                                model.updateStoredSettings(
                                    model.settings.copy(autoIdEnabled = value)
                                )
                            }
                        }
                    }
                }

                item {
                    data class AutoIdFamily(
                        val id: String,
                        val displayName: String,
                        val variants: List<MlModelDescriptor>,
                        val isByom: Boolean,
                    )
                    var catalogRevision by remember { mutableIntStateOf(0) }
                    var importBusy by remember { mutableStateOf(false) }
                    var importError by remember { mutableStateOf<String?>(null) }
                    var confirmRemoveFamilyId by remember { mutableStateOf<String?>(null) }
                    var optionsFamilyId by rememberSaveable { mutableStateOf<String?>(null) }
                    var suppressionsFamilyId by rememberSaveable { mutableStateOf<String?>(null) }
                    var pendingOverwrite by remember {
                        mutableStateOf<PendingByomOverwrite?>(null)
                    }

                    LaunchedEffect(Unit) {
                        withContext(Dispatchers.IO) {
                            MlCatalog.ensureInitialized(context)
                        }
                        catalogRevision++
                    }

                    val descriptors = remember(catalogRevision) {
                        MlCatalog.listDescriptors(context.assets)
                    }
                    val families = remember(descriptors) {
                        descriptors
                            // Live-system families (family.json "liveSystem") are internal and
                            // are not offered for selection.
                            .filter { !it.liveSystem }
                            .groupBy { it.familyId }
                            .map { (familyId, variants) ->
                                AutoIdFamily(
                                    id = familyId,
                                    displayName = variants.first().familyDisplayName,
                                    variants = variants.sortedWith(
                                        compareBy<MlModelDescriptor> {
                                            it.id != it.familyDefaultVariantId
                                        }.thenBy { it.displayName }
                                    ),
                                    isByom = variants.any { it.isByom },
                                )
                            }
                            .sortedWith(
                                compareBy<AutoIdFamily> { it.isByom }.thenBy { it.displayName }
                            )
                    }

                    fun versionLabel(version: String?): String =
                        version?.takeIf { it.isNotBlank() } ?: "unknown"

                    fun syncLocalFromSettings() {
                        autoIdModelId = model.settings.autoIdModelId
                        autoIdEnabledFamilyIds = model.settings.autoIdEnabledFamilyIds.toList()
                        autoIdFamilyPrefs = model.settings.autoIdFamilyPrefs
                    }

                    fun persistSettings(updated: Settings) {
                        model.viewModelScope.launch {
                            model.updateStoredSettings(updated)
                            syncLocalFromSettings()
                        }
                    }

                    fun defaultVariantFor(family: AutoIdFamily): MlModelDescriptor {
                        val pref = autoIdFamilyPrefs[family.id]
                        return pref?.variantId
                            ?.let { id -> family.variants.firstOrNull { it.id == id } }
                            ?: family.variants.first()
                    }

                    fun persistFamilyVariant(familyId: String, variantId: String) {
                        val desc = descriptors.firstOrNull { it.id == variantId } ?: return
                        val language = autoIdFamilyPrefs[familyId]?.language
                            ?: Settings.DEFAULT_AUTO_ID_LANGUAGE
                        val lang = language.coerceIn(
                            0,
                            (desc.languages.size - 1).coerceAtLeast(0),
                        )
                        val defaults = desc.labelCatalog
                            .filter { !it.discard }
                            .associate { it.key to it.disableByDefault }
                        val updated = model.settings.withAutoIdFamilySelection(
                            familyId = familyId,
                            modelId = desc.id,
                            language = lang,
                        )
                        updated.mergeAutoIdSuppressionDefaults(desc.id, defaults)
                        autoIdFamilyPrefs = updated.autoIdFamilyPrefs
                        autoIdEnabledFamilyIds = updated.autoIdEnabledFamilyIds
                        autoIdModelId = updated.autoIdModelId
                        persistSettings(updated)
                    }

                    fun persistFamilyLanguage(familyId: String, language: Int) {
                        val variantId = autoIdFamilyPrefs[familyId]?.variantId
                            ?: families.firstOrNull { it.id == familyId }
                                ?.let { defaultVariantFor(it).id }
                            ?: return
                        val desc = descriptors.firstOrNull { it.id == variantId } ?: return
                        val lang = language.coerceIn(
                            0,
                            (desc.languages.size - 1).coerceAtLeast(0),
                        )
                        val updated = model.settings.withAutoIdFamilySelection(
                            familyId = familyId,
                            modelId = desc.id,
                            language = lang,
                        )
                        autoIdFamilyPrefs = updated.autoIdFamilyPrefs
                        autoIdModelId = updated.autoIdModelId
                        persistSettings(updated)
                    }

                    fun setFamilyChecked(family: AutoIdFamily, checked: Boolean) {
                        val default = defaultVariantFor(family)
                        val language = autoIdFamilyPrefs[family.id]?.language
                            ?: Settings.DEFAULT_AUTO_ID_LANGUAGE.let { d ->
                                if (default.languages.isEmpty()) d
                                else d.coerceIn(0, default.languages.lastIndex)
                            }
                        val updated = model.settings.withAutoIdFamilyChecked(
                            familyId = family.id,
                            checked = checked,
                            defaultVariantId = default.id,
                            defaultLanguage = language,
                        )
                        if (checked) {
                            val defaults = default.labelCatalog
                                .filter { !it.discard }
                                .associate { it.key to it.disableByDefault }
                            updated.mergeAutoIdSuppressionDefaults(default.id, defaults)
                        }
                        autoIdEnabledFamilyIds = updated.autoIdEnabledFamilyIds
                        autoIdFamilyPrefs = updated.autoIdFamilyPrefs
                        autoIdModelId = updated.autoIdModelId
                        persistSettings(updated)
                    }

                    val appContext = context.applicationContext

                    fun runByomImport(uri: Uri, replaceExisting: Boolean) {
                        importBusy = true
                        importError = null
                        model.viewModelScope.launch {
                            try {
                                val installed = model.importByomClassifier(
                                    uri,
                                    replaceExisting = replaceExisting,
                                )
                                catalogRevision++
                                syncLocalFromSettings()
                                autoIdModelId = installed.id
                            } catch (e: Exception) {
                                Timber.e(e, "BYOM import failed")
                                importError = when (e) {
                                    is ByomCommitException ->
                                        e.message ?: "Failed to install classifier"
                                    else ->
                                        e.message ?: e.javaClass.simpleName
                                }
                            } finally {
                                importBusy = false
                            }
                        }
                    }

                    val importLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        if (uri == null) return@rememberLauncherForActivityResult
                        importBusy = true
                        importError = null
                        pendingOverwrite = null
                        model.viewModelScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    MlCatalog.ensureInitialized(appContext)
                                }
                                val summary = withContext(Dispatchers.IO) {
                                    MlCatalog.peekByomZip(appContext, uri)
                                }
                                val existing = MlCatalog.installedByomSummary(summary.familyId)
                                if (existing != null) {
                                    importBusy = false
                                    pendingOverwrite = PendingByomOverwrite(
                                        uri = uri,
                                        incoming = summary,
                                        existingVersionName = existing.versionName,
                                    )
                                } else {
                                    val installed = model.importByomClassifier(
                                        uri,
                                        replaceExisting = false,
                                    )
                                    catalogRevision++
                                    syncLocalFromSettings()
                                    autoIdModelId = installed.id
                                    importBusy = false
                                }
                            } catch (e: Exception) {
                                Timber.e(e, "BYOM import failed")
                                importError = when (e) {
                                    is ByomCommitException ->
                                        e.message ?: "Failed to install classifier"
                                    else ->
                                        e.message ?: e.javaClass.simpleName
                                }
                                importBusy = false
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        families.forEach { family ->
                            key(family.id) {
                                val checked = family.id in autoIdEnabledFamilyIds
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { setFamilyChecked(family, it) },
                                    )
                                    Text(
                                        family.displayName,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable(
                                                role = Role.Button,
                                                onClickLabel = "Classifier options",
                                                onClick = { optionsFamilyId = family.id },
                                            )
                                            .padding(vertical = 8.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        textDecoration = TextDecoration.Underline,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = {
                                    importLauncher.launch(
                                        arrayOf(
                                            "application/zip",
                                            "application/x-zip-compressed",
                                        )
                                    )
                                },
                                enabled = !importBusy,
                            ) {
                                Text("Import classifier…")
                            }
                        }
                    }

                    if (importBusy) {
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("Importing classifier") },
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    CircularProgressIndicator()
                                    Text("Please wait…")
                                }
                            },
                            confirmButton = {},
                        )
                    }

                    pendingOverwrite?.let { pending ->
                        AlertDialog(
                            onDismissRequest = { pendingOverwrite = null },
                            title = { Text("Replace classifier?") },
                            text = {
                                Text(
                                    "\"${pending.incoming.familyId}\" " +
                                        "(version ${versionLabel(pending.existingVersionName)}) " +
                                        "is already installed. Replace it with version " +
                                        "${versionLabel(pending.incoming.versionName)}?"
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        val uri = pending.uri
                                        pendingOverwrite = null
                                        runByomImport(uri, replaceExisting = true)
                                    }
                                ) {
                                    Text("Overwrite")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { pendingOverwrite = null }) {
                                    Text("Cancel")
                                }
                            },
                        )
                    }

                    val optionsFamily = optionsFamilyId
                        ?.let { id -> families.firstOrNull { it.id == id } }
                    if (optionsFamily != null) {
                        val selectedVariant = defaultVariantFor(optionsFamily)
                        val languages = selectedVariant.languages
                        val prefLanguage = autoIdFamilyPrefs[optionsFamily.id]?.language
                            ?: Settings.DEFAULT_AUTO_ID_LANGUAGE
                        val selectedLanguage =
                            if (prefLanguage in languages.indices) prefLanguage else 0
                        ClassifierOptionsDialog(
                            title = optionsFamily.displayName,
                            variantOptions =
                                optionsFamily.variants.map { it.id to it.displayName },
                            selectedVariantId = selectedVariant.id,
                            variantEnabled = optionsFamily.variants.size > 1,
                            onVariantSelected = { variantId ->
                                persistFamilyVariant(optionsFamily.id, variantId)
                            },
                            languageOptions = languages.mapIndexed { i, name ->
                                i.toString() to name
                            },
                            selectedLanguage = selectedLanguage.toString(),
                            languageEnabled = languages.size > 1,
                            onLanguageSelected = { value ->
                                val index = value.toIntOrNull()
                                    ?.takeIf { it in languages.indices }
                                    ?: 0
                                persistFamilyLanguage(optionsFamily.id, index)
                            },
                            showSuppressions = selectedVariant.enableSuppressionsButton,
                            suppressionsEnabled = true,
                            onSuppressions = { suppressionsFamilyId = optionsFamily.id },
                            showRemove = optionsFamily.isByom,
                            removeEnabled = !importBusy,
                            onRemove = { confirmRemoveFamilyId = optionsFamily.id },
                            onDismiss = { optionsFamilyId = null },
                        )
                    }

                    val suppressionsFamily = suppressionsFamilyId
                        ?.let { id -> families.firstOrNull { it.id == id } }
                    val suppressionsDescriptor = suppressionsFamily?.let { defaultVariantFor(it) }
                    if (suppressionsFamily != null &&
                        suppressionsDescriptor != null &&
                        suppressionsDescriptor.enableSuppressionsButton
                    ) {
                        val labelCatalog = suppressionsDescriptor.labelCatalog
                        val suppressible = remember(labelCatalog) {
                            labelCatalog.filter { !it.discard }
                        }
                        val languageIndex = autoIdFamilyPrefs[suppressionsFamily.id]?.language
                            ?: Settings.DEFAULT_AUTO_ID_LANGUAGE
                        MlSuppressionsDialog(
                            entries = suppressible,
                            languageIndex = languageIndex.coerceIn(
                                0,
                                (suppressionsDescriptor.languages.size - 1).coerceAtLeast(0),
                            ),
                            suppressions =
                                model.settings.suppressionsFor(suppressionsDescriptor.id),
                            onDismiss = { suppressionsFamilyId = null },
                            onConfirm = { updated ->
                                scope.launch {
                                    val nested = model.settings.autoIdSuppressions +
                                        (suppressionsDescriptor.id to updated)
                                    model.updateStoredSettings(
                                        model.settings.copy(autoIdSuppressions = nested)
                                    )
                                    suppressionsFamilyId = null
                                }
                            },
                        )
                    }

                    confirmRemoveFamilyId?.let { familyId ->
                        val family = families.firstOrNull { it.id == familyId }
                        val familyName = family?.displayName ?: familyId
                        AlertDialog(
                            onDismissRequest = { confirmRemoveFamilyId = null },
                            title = { Text("Remove classifier") },
                            text = {
                                Text(
                                    "Remove \"$familyName\"? This deletes the imported " +
                                        "classifier from the device."
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        confirmRemoveFamilyId = null
                                        model.viewModelScope.launch {
                                            val ok = model.removeByomClassifier(familyId)
                                            if (!ok) {
                                                importError = "Could not remove classifier"
                                                return@launch
                                            }
                                            if (optionsFamilyId == familyId) {
                                                optionsFamilyId = null
                                            }
                                            catalogRevision++
                                            syncLocalFromSettings()
                                        }
                                    }
                                ) {
                                    Text("Remove")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmRemoveFamilyId = null }) {
                                    Text("Cancel")
                                }
                            },
                        )
                    }

                    importError?.let { message ->
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("Import failed") },
                            text = { Text(message) },
                            confirmButton = {
                                TextButton(onClick = { importError = null }) {
                                    Text("OK")
                                }
                            },
                        )
                    }
                }
            }

            settingsSection(SettingsSection.WARNINGS, expandedSections) {
                item {
                    MyCheckbox(
                        "Suppress audio feedback warnings", model.settings.suppressAudioFeedbackWarning
                    ) { value: Boolean ->
                        // Signal the updated settings values:
                        scope.launch {
                            model.updateStoredSettings(model.settings.copy(suppressAudioFeedbackWarning = value))
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Suppress update info notification", model.settings.suppressUpdateNotification
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(suppressUpdateNotification = value)
                            )
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Suppress startup helper",
                        model.settings.suppressHighRateMicOffer
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(suppressHighRateMicOffer = value)
                            )
                        }
                    }
                }

                item {
                    MyCheckbox(
                        "Suppress ML overload warning",
                        model.settings.suppressMlOverloadWarning
                    ) { value: Boolean ->
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(suppressMlOverloadWarning = value)
                            )
                        }
                    }
                }
            }

            settingsSection(SettingsSection.DIAGNOSTICS, expandedSections) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {

                        MyCheckbox(
                            "Enable diagnostic logging", model.settings.enableLogging
                        ) { checked: Boolean ->
                            loggingEnabled.value = checked
                            // Signal the updated settings values:
                            scope.launch {
                                model.updateStoredSettings(model.settings.copy(enableLogging = checked))
                            }
                        }
                    }
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {

                        Button(
                            onClick = {
                                diagnosticLogger.shareDiagnosticsLog(context)
                                diagnosticsExist.value = diagnosticLogger.logFileExists(context)
                            },
                            enabled = enableShareDiagnostics.value
                        ) {
                            Text("Share Data")
                        }
                        Button(
                            onClick = {
                                diagnosticLogger.clearData(context)
                                diagnosticsExist.value = diagnosticLogger.logFileExists(context)
                            },
                            enabled = enableClearDiagnostics.value
                        ) {
                            Text("Clear Data")
                        }
                    }
                }
            }
        }

        if (showEnergyTriggerDialog) {
            EnergyTriggerDialog(
                thresholdDb = model.settings.autoTriggerThresholdDb,
                rangeMinKhz = model.settings.autoTriggerRangeMinkHz,
                rangeMaxKhz = model.settings.autoTriggerRangeMaxkHz,
                onThresholdDb = { value ->
                    scope.launch {
                        model.updateStoredSettings(
                            model.settings.copy(autoTriggerThresholdDb = value)
                        )
                    }
                },
                onRangeKhz = { range ->
                    scope.launch {
                        model.updateStoredSettings(
                            model.settings.copy(
                                autoTriggerRangeMinkHz = range.start,
                                autoTriggerRangeMaxkHz = range.endInclusive,
                            )
                        )
                    }
                },
                triggerEvents = model.triggerMonitorChannel,
                onDismiss = { showEnergyTriggerDialog = false },
            )
        }
    }
}

/**
 * Energy-threshold indicator, level, and frequency range. Changes are stored
 * as the sliders are released.
 */
@Composable
private fun EnergyTriggerDialog(
    thresholdDb: Float,
    rangeMinKhz: Float,
    rangeMaxKhz: Float,
    onThresholdDb: (Float) -> Job,
    onRangeKhz: (ClosedFloatingPointRange<Float>) -> Job,
    triggerEvents: Channel<Unit>,
    onDismiss: () -> Unit,
) {
    var color by remember { mutableStateOf(androidx.compose.ui.graphics.Color.DarkGray) }

    LaunchedEffect(triggerEvents) {
        var redTimeoutJob: Job? = null
        for (event in triggerEvents) {
            color = androidx.compose.ui.graphics.Color.Red
            redTimeoutJob?.cancel()
            redTimeoutJob = launch {
                delay(500)
                color = androidx.compose.ui.graphics.Color.DarkGray
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Energy threshold") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Trigger")
                    MyLamp2(20.dp, color)
                }
                MyFloatSlider(
                    "Trigger threshold (dB)",
                    "%.1f",
                    thresholdDb,
                    -25f..70f,
                    onChange = onThresholdDb,
                )
                MyFloatRangeSlider(
                    "Trigger range (kHz)",
                    "%.1f",
                    rangeMinKhz,
                    rangeMaxKhz,
                    10f..120f,
                    onChange = onRangeKhz,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

/**
 * Variant, language, class suppressions, and (for an imported pack) removal
 * for one classifier. Selections are stored as they change.
 */
@Composable
private fun ClassifierOptionsDialog(
    title: String,
    variantOptions: List<Pair<String, String>>,
    selectedVariantId: String,
    variantEnabled: Boolean,
    onVariantSelected: (String) -> Unit,
    languageOptions: List<Pair<String, String>>,
    selectedLanguage: String,
    languageEnabled: Boolean,
    onLanguageSelected: (String) -> Unit,
    showSuppressions: Boolean,
    suppressionsEnabled: Boolean,
    onSuppressions: () -> Unit,
    showRemove: Boolean,
    removeEnabled: Boolean,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MyDynamicSelector(
                    options = variantOptions,
                    description = "Variant",
                    selectedValue = selectedVariantId,
                    enabled = variantEnabled,
                    onChange = onVariantSelected,
                )
                if (languageOptions.isNotEmpty()) {
                    MyDynamicSelector(
                        options = languageOptions,
                        description = "Language",
                        selectedValue = selectedLanguage,
                        enabled = languageEnabled,
                        onChange = onLanguageSelected,
                    )
                }
                if (showSuppressions) {
                    Button(
                        onClick = onSuppressions,
                        enabled = suppressionsEnabled,
                    ) {
                        Text("Suppressions")
                    }
                }
                if (showRemove) {
                    TextButton(
                        onClick = onRemove,
                        enabled = removeEnabled,
                    ) {
                        Text("Remove")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

/** Held while the user decides whether to replace an installed BYOM pack. */
private data class PendingByomOverwrite(
    val uri: Uri,
    val incoming: MlCatalog.ByomManifestSummary,
    val existingVersionName: String?,
)

/**
 * Modal listing Auto Id classes that are not discarded. Checkboxes bind to
 * [suppressions] (settings per-model Auto Id suppressions); missing keys fall back
 * to each entry's `disable_by_default`.
 */
@Composable
private fun MlSuppressionsDialog(
    entries: List<LabelCatalogEntry>,
    languageIndex: Int,
    suppressions: Map<String, Boolean>,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, Boolean>) -> Unit,
) {
    val disabled = remember(entries, suppressions) {
        mutableStateMapOf<String, Boolean>().apply {
            entries.forEach { entry ->
                put(
                    entry.key,
                    suppressions[entry.key] ?: entry.disableByDefault,
                )
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Classes to ignore") },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                // Index in the key: some catalogs reuse the same Latin name for
                // distinct classes (e.g. Bavaria horseshoe echolocation vs social).
                itemsIndexed(
                    entries,
                    key = { index, entry -> "$index:${entry.key}" },
                ) { _, entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            entry.displayName(languageIndex),
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Checkbox(
                            checked = disabled[entry.key] == true,
                            onCheckedChange = { disabled[entry.key] = it }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(disabled.toMap()) }) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Dropdown options for WAV storage: Default, currently attached MediaStore volumes with
 * friendly labels, and an "Unavailable" entry if [selectedVolume] is set but missing.
 */
private fun wavStorageVolumeOptions(
    context: Context,
    selectedVolume: String
): List<Pair<String, String>> {
    val storageManager = context.getSystemService(StorageManager::class.java)
    val attachedVolumes = MediaStore.getExternalVolumeNames(context)

    val fromStorageVolumes = storageManager.storageVolumes.mapNotNull { volume ->
        val name = mediaStoreVolumeName(volume) ?: return@mapNotNull null
        if (name !in attachedVolumes) return@mapNotNull null
        name to friendlyVolumeLabel(context, volume, name)
    }

    val labelledNames = fromStorageVolumes.map { it.first }.toSet()
    // Attached MediaStore volumes with no matching StorageVolume entry:
    val unmatchedAttached = attachedVolumes
        .filter { it !in labelledNames }
        .sorted()
        .map { it to fallbackVolumeLabel(it) }

    val labelled = (fromStorageVolumes + unmatchedAttached)
        .sortedBy { it.first }
        .let { disambiguateDuplicateLabels(it) }

    return buildList {
        add("" to "Default")
        addAll(labelled)
        if (selectedVolume.isNotEmpty() && selectedVolume !in attachedVolumes) {
            add(selectedVolume to "Unavailable ($selectedVolume)")
        }
    }
}

/** Prefer [StorageVolume.getDescription], but replace UUID/hex-like OEM labels. */
private fun friendlyVolumeLabel(
    context: Context,
    volume: StorageVolume,
    volumeName: String
): String {
    val description = volume.getDescription(context).trim()
    if (description.isNotEmpty() && !looksLikeVolumeId(description, volumeName, volume.uuid)) {
        return description
    }
    return when {
        volume.isPrimary -> "Internal shared storage"
        volume.isRemovable -> "SD card"
        else -> "External storage"
    }
}

private fun fallbackVolumeLabel(volumeName: String): String {
    return if (volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
        "Internal shared storage"
    } else {
        "External storage"
    }
}

/** True when [text] is effectively a volume UUID / MediaStore id, not a human label. */
private fun looksLikeVolumeId(text: String, volumeName: String, uuid: String?): Boolean {
    if (text.equals(volumeName, ignoreCase = true)) return true
    if (uuid != null && text.equals(uuid, ignoreCase = true)) return true
    // FAT-style volume id (e.g. 12F7-270F) or other hex/UUID forms.
    if (text.matches(Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$"))) return true
    if (text.matches(Regex("^[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}$"))) return true
    if (text.matches(Regex("^[0-9A-Fa-f]{8,}$"))) return true
    return false
}

/** If several volumes share a label, append a short id so they stay distinguishable. */
private fun disambiguateDuplicateLabels(
    entries: List<Pair<String, String>>
): List<Pair<String, String>> {
    val counts = entries.groupingBy { it.second }.eachCount()
    return entries.map { (name, label) ->
        if ((counts[label] ?: 0) > 1) name to "$label ($name)" else name to label
    }
}

/** MediaStore volume id for [volume], or null if it is not indexed by MediaStore. */
private fun mediaStoreVolumeName(volume: StorageVolume): String? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        volume.mediaStoreVolumeName
    } else if (volume.isPrimary) {
        MediaStore.VOLUME_EXTERNAL_PRIMARY
    } else {
        volume.uuid?.uppercase(Locale.US)
    }
}

/** The collapsible sections shown in the settings screen, in display order. */
private enum class SettingsSection(val title: String) {
    APPEARANCE("Appearance"),
    AUDIO_INPUT("Audio Source"),
    AUDIO_OUTPUT("Audio Output & Playback"),
    AUTO_BNC("Auto Brightness/Contrast"),
    RENDERING("Rendering"),
    RECORDING("Recording"),
    AUTO_ID("Auto classification"),
    WARNINGS("Warnings"),
    DIAGNOSTICS("Diagnostics"),
}

/**
 * Emit a collapsible settings [section]: a clickable header row followed by [content]'s items,
 * the latter only while the section is expanded. [expandedState] holds one flag per section,
 * indexed by [SettingsSection.ordinal].
 */
private fun LazyListScope.settingsSection(
    section: SettingsSection,
    expandedState: SnapshotStateList<Boolean>,
    content: LazyListScope.() -> Unit
) {
    item(key = section.name) {
        SettingsSectionHeader(
            title = section.title,
            expanded = expandedState[section.ordinal]
        ) {
            // Accordion behaviour: expanding a section collapses all others; tapping the
            // currently-open section just closes it.
            val willExpand = !expandedState[section.ordinal]
            for (i in expandedState.indices) {
                expandedState[i] = i == section.ordinal && willExpand
            }
        }
    }
    if (expandedState[section.ordinal]) {
        content()
    }
}

/** A clickable section header with a chevron that rotates to indicate expanded/collapsed state. */
@Composable
private fun SettingsSectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    // Animate the chevron between pointing down (collapsed) and up (expanded).
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "chevronRotation"
    )
    Column {
        HorizontalDivider(thickness = 2.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                modifier = Modifier.rotate(chevronRotation)
            )
        }
    }
}